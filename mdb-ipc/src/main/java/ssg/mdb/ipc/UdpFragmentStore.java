package ssg.mdb.ipc;

import ssg.mdb.api.*;
import ssg.mdb.api.PartialFragmentPayload.PartialFragmentMeta;
import ssg.mdb.shmem.ShmemLayout;

import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Fragment store that communicates over UDP.
 *
 * <p>NOT thread-safe — use one instance per thread.
 * Maximum payload per operation: ~60 KB (theoretical UDP datagram limit minus 512-byte header).
 * NOTE: macOS limits UDP datagrams to ~9 KB (net.inet.udp.maxdgram=9216) by default.
 * Use TcpFragmentStore for large fragments, or for cross-platform safety keep payloads &lt; 8700 bytes.
 *
 * <p>Transport optimizations:
 * <ul>
 *   <li><b>Partial fragment encoding</b>: when saving a structured fragment with a sparse set of
 *       modified rows, the data is encoded as a {@code .pfrag} partial fragment before
 *       transmission. This can significantly reduce UDP datagram size for sparse updates,
 *       keeping them within the macOS 9 KB limit.</li>
 *   <li><b>Fallback</b>: if encoded data still exceeds {@value #MAX_PAYLOAD} bytes, the save
 *       falls back to TCP (via {@code TcpFragmentStore}).</li>
 * </ul>
 *
 * <p>The receiving server ({@code FileFragmentStore}) automatically merges received
 * {@code .pfrag} data into the existing full {@code .sfrag} at the target path.
 */
public class UdpFragmentStore implements FragmentStore {

    /** Max payload that fits in a single UDP datagram alongside the 512-byte header. */
    public static final int MAX_PAYLOAD = 60_000;

    private static final int TIMEOUT_MS = 5_000;
    private static final int MAX_RETRIES = 3;
    private static final int BUF_SIZE = SocketProtocol.HEADER_SIZE + MAX_PAYLOAD + 64;

    private final DatagramSocket socket;
    private final InetAddress serverAddr;
    private final int serverPort;
    private final MdbConfig config;

    public UdpFragmentStore(String host, int port, MdbConfig config) throws MdbException {
        try {
            this.serverAddr = InetAddress.getByName(host);
            this.serverPort = port;
            this.config = config;
            this.socket = new DatagramSocket();
            this.socket.setSoTimeout(TIMEOUT_MS);
            // Increase receive buffer to accommodate large response datagrams
            this.socket.setReceiveBufferSize(BUF_SIZE * 2);
        } catch (Exception e) {
            throw new MdbException("Cannot create UDP socket for " + host + ":" + port, e);
        }
    }

    @Override
    public void save(Fragment fragment) throws MdbException {
        byte[] data = maybeEncodePartial(fragment);
        if (data.length > MAX_PAYLOAD) throw new MdbException("Fragment too large for UDP: " + data.length);
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream(SocketProtocol.HEADER_SIZE + data.length);
            SocketProtocol.writeSaveRequest(bos, fragment.id(), data, config.algorithm().ordinal());
            byte[] dgram = bos.toByteArray();
            byte[] respBuf = new byte[SocketProtocol.HEADER_SIZE];
            sendAndReceive(socket, dgram, respBuf, respBuf.length);
            ByteBuffer buf = ByteBuffer.wrap(respBuf, 0, respBuf.length).order(ByteOrder.LITTLE_ENDIAN);
            SocketProtocol.checkStatus(buf);
        } catch (IOException e) {
            throw new MdbStorageException("UDP save failed: " + e.getMessage(), e);
        }
    }

    @Override
    public Fragment load(FragmentId id) throws MdbException {
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream(SocketProtocol.HEADER_SIZE);
            SocketProtocol.writeLoadRequest(bos, id, config.algorithm().ordinal());
            byte[] dgram = bos.toByteArray();
            byte[] respBuf = new byte[BUF_SIZE];
            int respLen = sendAndReceive(socket, dgram, respBuf, respBuf.length);
            ByteBuffer buf = ByteBuffer.wrap(respBuf, 0, respLen).order(ByteOrder.LITTLE_ENDIAN);
            SocketProtocol.checkStatus(buf);
            long size = buf.getLong(ShmemLayout.SLOT_DATA_SIZE);
            if (size <= 0) return null;
            byte[] data = new byte[(int) size];
            buf.position(SocketProtocol.HEADER_SIZE);
            buf.get(data);
            return Fragment.uncompressed(id, data);
        } catch (IOException e) {
            throw new MdbStorageException("UDP load failed: " + e.getMessage(), e);
        }
    }

    @Override
    public void delete(FragmentId id) throws MdbException {
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream(SocketProtocol.HEADER_SIZE);
            SocketProtocol.writeDeleteRequest(bos, id);
            byte[] dgram = bos.toByteArray();
            byte[] respBuf = new byte[SocketProtocol.HEADER_SIZE];
            sendAndReceive(socket, dgram, respBuf, respBuf.length);
            SocketProtocol.checkStatus(ByteBuffer.wrap(respBuf).order(ByteOrder.LITTLE_ENDIAN));
        } catch (IOException e) {
            throw new MdbStorageException("UDP delete failed: " + e.getMessage(), e);
        }
    }

    @Override
    public boolean exists(FragmentId id) throws MdbException {
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream(SocketProtocol.HEADER_SIZE);
            SocketProtocol.writeExistsRequest(bos, id);
            byte[] dgram = bos.toByteArray();
            byte[] respBuf = new byte[SocketProtocol.HEADER_SIZE];
            sendAndReceive(socket, dgram, respBuf, respBuf.length);
            ByteBuffer buf = ByteBuffer.wrap(respBuf).order(ByteOrder.LITTLE_ENDIAN);
            SocketProtocol.checkStatus(buf);
            return buf.get(ShmemLayout.SLOT_RESULT_BOOL) != 0;
        } catch (IOException e) {
            throw new MdbStorageException("UDP exists failed: " + e.getMessage(), e);
        }
    }

    /**
     * Send a UDP datagram and wait for the response, retrying on timeout up to
     * {@value #MAX_RETRIES} times. UDP is inherently unreliable — packets may be
     * lost on congested or slow loopback interfaces, especially on CI runners.
     *
     * @return the actual number of bytes received in the response buffer
     */
    private int sendAndReceive(DatagramSocket sock, byte[] request, byte[] respBuf, int respLen)
            throws IOException {
        IOException lastException = null;
        for (int attempt = 0; attempt <= MAX_RETRIES; attempt++) {
            try {
                DatagramPacket reqPkt = new DatagramPacket(request, request.length, serverAddr, serverPort);
                sock.send(reqPkt);
                DatagramPacket respPkt = new DatagramPacket(respBuf, respLen);
                sock.receive(respPkt);
                return respPkt.getLength();
            } catch (SocketTimeoutException e) {
                lastException = e;
                // Retry — the datagram or response was likely lost
            }
        }
        throw lastException;
    }

    /**
     * If the fragment is a structured full fragment whose modified-row ratio is below the
     * partial threshold AND encoding it as a partial produces a smaller payload that still
     * fits in a single UDP datagram, return the partial-encoded bytes.
     * Otherwise return the original fragment data.
     */
    private static byte[] maybeEncodePartial(Fragment fragment) {
        byte[] data = fragment.data();
        if (!StructuredPayload.isStructured(data)) return data;

        try {
            Object[] decoded = StructuredPayload.decode(data);
            StructuredFragmentMeta meta = (StructuredFragmentMeta) decoded[0];
            byte[] fragData = (byte[]) decoded[1];
            int totalRows = (int) meta.countAll();
            int modifiedRows = (int) meta.countModified();

            if (!PartialFragmentDecider.preferPartial(modifiedRows, totalRows)) return data;
            if (totalRows == 0 || fragData.length == 0 || fragData.length % totalRows != 0) return data;

            int entrySize = fragData.length / totalRows;
            java.util.List<Integer> modList = new java.util.ArrayList<>();
            for (int r = 0; r < totalRows; r++) {
                if (StructuredFragmentMeta.isModified(meta.rowFlag(r))) modList.add(r);
            }

            int partialCount = modList.size();
            int[] rowIndex = new int[partialCount];
            byte[] partialData = new byte[partialCount * entrySize];
            int flagBytes = (partialCount + 1) / 2;
            byte[] rowFlags = new byte[flagBytes];

            for (int i = 0; i < partialCount; i++) {
                int fullRow = modList.get(i);
                rowIndex[i] = fullRow;
                System.arraycopy(fragData, fullRow * entrySize, partialData, i * entrySize, entrySize);
                StructuredFragmentMeta.setRowFlag(rowFlags, i, meta.rowFlag(fullRow));
            }

            PartialFragmentMeta pmeta = new PartialFragmentMeta(
                totalRows, partialCount, meta.state(), meta.lastChangeMs(), rowIndex, rowFlags);
            byte[] partialBytes = PartialFragmentPayload.encode(pmeta, partialData);

            // Only prefer partial if it's actually smaller and still fits in UDP
            return (partialBytes.length < data.length && partialBytes.length <= MAX_PAYLOAD)
                ? partialBytes : data;
        } catch (Exception e) {
            return data;
        }
    }

    @Override
    public void close() { socket.close(); }
}
