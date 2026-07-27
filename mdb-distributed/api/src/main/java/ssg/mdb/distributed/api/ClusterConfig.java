package ssg.mdb.distributed.api;

import java.util.List;

/** Read-only view of the cluster configuration. */
public interface ClusterConfig {

    /** The descriptor for the node that owns this configuration instance. */
    NodeDescriptor localNode();

    /** All known nodes in the cluster, including the local node. */
    List<NodeDescriptor> allNodes();

    /** Shortcut: all nodes whose role is {@link NodeRole#REMOTE}. */
    default List<NodeDescriptor> remoteNodes() {
        return allNodes().stream().filter(n -> n.role() == NodeRole.REMOTE).toList();
    }

    /** Shortcut: the master node descriptor (there is exactly one). */
    default NodeDescriptor masterNode() {
        return allNodes().stream()
                .filter(n -> n.role() == NodeRole.MASTER)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("No MASTER node in cluster config"));
    }

    /** The commit protocol to use for delta pushes. */
    CommitProtocol commitProtocol();

    /** How nodes discover each other. */
    ConnectionMode connectionMode();
}
