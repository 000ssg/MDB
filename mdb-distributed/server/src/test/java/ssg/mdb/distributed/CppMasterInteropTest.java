package ssg.mdb.distributed;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.DisabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import ssg.mdb.api.Fragment;
import ssg.mdb.api.FragmentId;
import ssg.mdb.distributed.core.MasterChannel;
import ssg.mdb.distributed.core.RemoteFragmentStore;
import ssg.mdb.server.FileFragmentStore;

import java.io.IOException;
import java.net.ServerSocket;
import java.nio.file.*;

import static org.assertj.core.api.Assertions.*;

/**
 * Integration test: Java remote node connects to a C++ mdb-server acting as master.
 *
 * Disabled by default. Run with:
 *   mvn test -pl mdb-distributed/server -Dmdb.integration=true \
 *       -Dmdb.server.path=/path/to/native/build/mdb-server
 */
@Disabled("requires C++ build: mvn test -Dmdb.integration=true -Dmdb.server.path=...")
@DisabledIfSystemProperty(named = "mdb.integration", matches = "true", disabledReason = "requires explicit opt-in")
@Tag("integration")
class CppMasterInteropTest {

    @TempDir Path tmpDir;

    Process cppServer;
    int coordPort;

    @BeforeEach
    void startCppServer() throws Exception {
        String serverPath = System.getProperty("mdb.server.path",
                "native/build/mdb-server");

        // Find a free port for coordination
        try (ServerSocket ss = new ServerSocket(0)) {
            coordPort = ss.getLocalPort();
        }

        cppServer = new ProcessBuilder(
                serverPath,
                "--base", tmpDir.toString(),
                "--no-shmem",
                "--coord-port", String.valueOf(coordPort)
        ).redirectErrorStream(true).start();

        // Wait for server to start
        Thread.sleep(300);
    }

    @AfterEach
    void stopCppServer() {
        if (cppServer != null && cppServer.isAlive()) {
            cppServer.destroy();
            try { cppServer.waitFor(); } catch (InterruptedException ignored) {}
        }
    }

    @Test
    void testHandshakeWithCppMaster() throws Exception {
        MasterChannel channel = new MasterChannel("localhost", coordPort, "java-remote-1");
        channel.connect();
        try {
            String snapshot = channel.handshake("_live");
            assertThat(snapshot).isNotBlank();
        } finally {
            channel.close();
        }
    }

    @Test
    void testDeltaPushToCppMaster(@TempDir Path remoteDir) throws Exception {
        MasterChannel channel = new MasterChannel("localhost", coordPort, "java-remote-2");
        channel.connect();
        try {
            channel.handshake("_live");

            RemoteFragmentStore store = new RemoteFragmentStore(remoteDir, channel);

            // Write a fragment in a tx snapshot
            String txSnap = "_tx_interop_v0";
            FragmentId fid = new FragmentId(txSnap, "public", "events", "ts", 1L);
            store.save(Fragment.uncompressed(fid, new byte[]{1, 2, 3}));

            // Commit delta to C++ master
            String merged = store.commitDelta(txSnap, "_live");
            assertThat(merged).isNotNull();

            // Verify fragment exists on C++ master's disk
            FileFragmentStore masterStore = new FileFragmentStore(tmpDir);
            FragmentId masterFid = new FragmentId(merged, "public", "events", "ts", 1L);
            assertThat(masterStore.exists(masterFid)).isTrue();
        } finally {
            channel.close();
        }
    }
}
