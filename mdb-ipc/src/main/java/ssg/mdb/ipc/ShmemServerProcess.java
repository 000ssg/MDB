package ssg.mdb.ipc;

import ssg.mdb.api.MdbConfig;
import ssg.mdb.api.MdbException;

import java.io.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Manages the lifecycle of the external C++ mdb-server process.
 * Set system property {@code mdb.server.path} to the built binary.
 *
 * Optional TCP/UDP socket ports can be enabled via {@link #withTcpPort(int)} /
 * {@link #withUdpPort(int)}. After {@link #start()}, the actual bound ports are
 * available via {@link #getBoundTcpPort()} / {@link #getBoundUdpPort()}.
 */
public class ShmemServerProcess implements AutoCloseable {

    private static final String TCP_PREFIX = "[mdb-server] TCP listening on port ";
    private static final String UDP_PREFIX = "[mdb-server] UDP listening on port ";

    private final MdbConfig config;
    private Process process;

    private int tcpPort = -1;   // -1 = disabled
    private int udpPort = -1;   // -1 = disabled
    private volatile int boundTcpPort = -1;
    private volatile int boundUdpPort = -1;

    public ShmemServerProcess(MdbConfig config) {
        this.config = config;
    }

    public ShmemServerProcess withTcpPort(int port) { this.tcpPort = port; return this; }
    public ShmemServerProcess withUdpPort(int port) { this.udpPort = port; return this; }
    public int getBoundTcpPort() { return boundTcpPort; }
    public int getBoundUdpPort() { return boundUdpPort; }

    public void start() throws MdbException {
        String serverPath = System.getProperty("mdb.server.path");
        if (serverPath == null) {
            throw new MdbException("mdb.server.path not set. Build native/ and set -Dmdb.server.path=...");
        }
        if (!Files.exists(Path.of(serverPath))) {
            throw new MdbException("mdb-server not found at: " + serverPath);
        }
        try {
            List<String> cmd = new ArrayList<>();
            cmd.add(serverPath);
            cmd.add("--shmem");         cmd.add(config.shmemName());
            cmd.add("--base");          cmd.add(config.baseDirectory());
            cmd.add("--slots");         cmd.add(String.valueOf(config.commandSlots()));
            cmd.add("--arena");         cmd.add(String.valueOf(config.arenaSize()));
            cmd.add("--rows-per-fragment"); cmd.add(String.valueOf(config.rowsPerFragment()));
            cmd.add("--compression");   cmd.add(config.compressionMode().name().toLowerCase());
            if (tcpPort >= 0) { cmd.add("--tcp-port"); cmd.add(String.valueOf(tcpPort)); }
            if (udpPort >= 0) { cmd.add("--udp-port"); cmd.add(String.valueOf(udpPort)); }

            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(true);
            process = pb.start();

            // Required ports to be announced
            boolean needTcp = tcpPort >= 0;
            boolean needUdp = udpPort >= 0;

            // Read stdout in background to capture port announcements
            Object portLock = new Object();
            AtomicInteger tcpReady = new AtomicInteger(needTcp ? 0 : 1);
            AtomicInteger udpReady = new AtomicInteger(needUdp ? 0 : 1);

            Thread stdoutReader = new Thread(() -> {
                try (BufferedReader reader = new BufferedReader(
                        new InputStreamReader(process.getInputStream()))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        System.out.println("[mdb-server stdout] " + line);
                        if (line.startsWith(TCP_PREFIX)) {
                            try {
                                boundTcpPort = Integer.parseInt(line.substring(TCP_PREFIX.length()).trim());
                                tcpReady.set(1);
                                synchronized (portLock) { portLock.notifyAll(); }
                            } catch (NumberFormatException ignored) {}
                        } else if (line.startsWith(UDP_PREFIX)) {
                            try {
                                boundUdpPort = Integer.parseInt(line.substring(UDP_PREFIX.length()).trim());
                                udpReady.set(1);
                                synchronized (portLock) { portLock.notifyAll(); }
                            } catch (NumberFormatException ignored) {}
                        }
                    }
                } catch (IOException ignored) {}
            }, "mdb-stdout-reader");
            stdoutReader.setDaemon(true);
            stdoutReader.start();

            // Wait for shmem file and socket port announcements
            String shmPath = config.shmemName();
            long deadline = System.currentTimeMillis() + 5000;
            while (System.currentTimeMillis() < deadline) {
                if (!process.isAlive()) {
                    throw new MdbException("mdb-server exited immediately.");
                }
                boolean shmOk = Files.exists(Path.of(shmPath));
                boolean portsOk = tcpReady.get() == 1 && udpReady.get() == 1;
                if (shmOk && portsOk) break;
                synchronized (portLock) {
                    portLock.wait(50);
                }
            }
            if (!process.isAlive()) {
                throw new MdbException("mdb-server exited during startup.");
            }
        } catch (IOException | InterruptedException e) {
            throw new MdbException("Failed to start mdb-server", e);
        }
    }

    public boolean isRunning() { return process != null && process.isAlive(); }

    @Override
    public void close() throws Exception {
        if (process != null && process.isAlive()) {
            process.destroy();
            process.waitFor(5, TimeUnit.SECONDS);
            if (process.isAlive()) process.destroyForcibly();
        }
    }
}
