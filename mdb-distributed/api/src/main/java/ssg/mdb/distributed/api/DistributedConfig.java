package ssg.mdb.distributed.api;

import java.util.List;

/**
 * Immutable record implementation of {@link ClusterConfig}.
 *
 * @param localNode       the node that owns this config instance
 * @param allNodes        all cluster nodes (must contain localNode and exactly one MASTER)
 * @param commitProtocol  protocol used for delta pushes
 * @param connectionMode  node discovery mode
 */
public record DistributedConfig(
        NodeDescriptor localNode,
        List<NodeDescriptor> allNodes,
        CommitProtocol commitProtocol,
        ConnectionMode connectionMode) implements ClusterConfig {

    public DistributedConfig {
        allNodes = List.copyOf(allNodes);
    }

    /** Convenience factory for a simple DIRECT/OPTIMISTIC cluster. */
    public static DistributedConfig of(NodeDescriptor localNode, List<NodeDescriptor> allNodes) {
        return new DistributedConfig(localNode, allNodes,
                CommitProtocol.OPTIMISTIC_DELTA, ConnectionMode.DIRECT);
    }
}
