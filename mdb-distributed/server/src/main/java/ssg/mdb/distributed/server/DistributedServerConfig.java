package ssg.mdb.distributed.server;

import ssg.mdb.distributed.api.*;
import ssg.mdb.distributed.core.StaticClusterConfig;

import java.io.*;
import java.nio.file.*;
import java.util.*;

/**
 * Reads distributed configuration from {@code mdb-distributed.json} or system properties.
 *
 * <p>JSON format:
 * <pre>{@code
 * {
 *   "localNodeId": "master-1",
 *   "commitProtocol": "OPTIMISTIC_DELTA",
 *   "connectionMode": "DIRECT",
 *   "statsPort": 9901,
 *   "nodes": [
 *     { "nodeId": "master-1", "host": "localhost", "port": 19001, "role": "MASTER" },
 *     { "nodeId": "remote-1", "host": "localhost", "port": 19002, "role": "REMOTE" }
 *   ]
 * }
 * }</pre>
 *
 * <p>If no config file is found and no system properties are set, returns {@code null}
 * (standalone mode).
 */
public final class DistributedServerConfig {

    private static final String CONFIG_FILE   = "mdb-distributed.json";
    private static final String PROP_LOCAL_ID = "mdb.distributed.localNodeId";

    private DistributedServerConfig() {}

    /**
     * Load configuration from the current directory or system properties.
     *
     * @return a validated {@link StaticClusterConfig}, or {@code null} if no config present
     */
    public static ClusterConfig load() {
        return load(Path.of(".").toAbsolutePath());
    }

    /**
     * Load configuration from {@code baseDir/mdb-distributed.json} or system properties.
     */
    public static ClusterConfig load(Path baseDir) {
        // System property shortcut
        String localId = System.getProperty(PROP_LOCAL_ID);
        if (localId == null) {
            Path cfgFile = baseDir.resolve(CONFIG_FILE);
            if (!Files.exists(cfgFile)) return null;
            try {
                String json = Files.readString(cfgFile);
                return parse(json);
            } catch (IOException e) {
                System.err.println("[DistributedServerConfig] Failed to read " + cfgFile + ": " + e.getMessage());
                return null;
            }
        }
        // Minimal sys-prop based config (not full implementation — mainly for tests)
        return null;
    }

    /** Parse a JSON string into a {@link StaticClusterConfig}. */
    public static ClusterConfig parse(String json) {
        String localNodeId = jsonString(json, "localNodeId");
        String protocolStr = jsonString(json, "commitProtocol");
        String modeStr     = jsonString(json, "connectionMode");

        CommitProtocol protocol = CommitProtocol.OPTIMISTIC_DELTA;
        if ("TWO_PHASE_COMMIT".equalsIgnoreCase(protocolStr)) {
            protocol = CommitProtocol.TWO_PHASE_COMMIT;
        }

        ConnectionMode mode = ConnectionMode.DIRECT;
        if ("CLUSTER".equalsIgnoreCase(modeStr)) mode = ConnectionMode.CLUSTER;
        if ("UDP_COORDINATED".equalsIgnoreCase(modeStr)) mode = ConnectionMode.UDP_COORDINATED;

        List<NodeDescriptor> nodes = parseNodes(json);

        NodeDescriptor localNode = nodes.stream()
                .filter(n -> n.nodeId().equals(localNodeId))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException(
                        "localNodeId '" + localNodeId + "' not found in nodes list"));

        DistributedConfig cfg = new DistributedConfig(localNode, nodes, protocol, mode);
        return new StaticClusterConfig(cfg);
    }

    // ── minimal JSON parsing ────────────────────────────────────────────────

    private static String jsonString(String json, String key) {
        String search = "\"" + key + "\":\"";
        int idx = json.indexOf(search);
        if (idx < 0) return null;
        int start = idx + search.length();
        int end = json.indexOf('"', start);
        return end < 0 ? null : json.substring(start, end);
    }

    private static List<NodeDescriptor> parseNodes(String json) {
        List<NodeDescriptor> result = new ArrayList<>();
        int nodesIdx = json.indexOf("\"nodes\"");
        if (nodesIdx < 0) return result;
        int arrStart = json.indexOf('[', nodesIdx);
        int arrEnd   = json.indexOf(']', arrStart);
        if (arrStart < 0 || arrEnd < 0) return result;

        String arr = json.substring(arrStart + 1, arrEnd);
        // Split by object boundaries
        int depth = 0;
        int start = 0;
        for (int i = 0; i < arr.length(); i++) {
            char c = arr.charAt(i);
            if (c == '{') { if (depth++ == 0) start = i; }
            else if (c == '}') {
                if (--depth == 0) {
                    result.add(parseNode(arr.substring(start, i + 1)));
                }
            }
        }
        return result;
    }

    private static NodeDescriptor parseNode(String obj) {
        String nodeId = jsonString(obj, "nodeId");
        String host   = jsonString(obj, "host");
        String portS  = jsonString(obj, "port");
        String roleS  = jsonString(obj, "role");

        // port might be unquoted
        int port = 0;
        if (portS == null) {
            String search = "\"port\":";
            int idx = obj.indexOf(search);
            if (idx >= 0) {
                int s = idx + search.length();
                int e = s;
                while (e < obj.length() && (Character.isDigit(obj.charAt(e)))) e++;
                try { port = Integer.parseInt(obj.substring(s, e)); } catch (NumberFormatException ignored) {}
            }
        } else {
            try { port = Integer.parseInt(portS); } catch (NumberFormatException ignored) {}
        }

        NodeRole role = "MASTER".equalsIgnoreCase(roleS) ? NodeRole.MASTER : NodeRole.REMOTE;
        return new NodeDescriptor(nodeId, host, port, role, NodeStatus.STARTING);
    }
}
