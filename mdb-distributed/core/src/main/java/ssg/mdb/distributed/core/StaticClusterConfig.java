package ssg.mdb.distributed.core;

import ssg.mdb.distributed.api.*;

import java.util.List;

/**
 * Validates and wraps a {@link DistributedConfig}.
 *
 * <p>Rules:
 * <ul>
 *   <li>Exactly one node must have role {@link NodeRole#MASTER}.</li>
 *   <li>All node IDs must be unique.</li>
 *   <li>The local node must be present in the node list.</li>
 * </ul>
 */
public final class StaticClusterConfig implements ClusterConfig {

    private final DistributedConfig delegate;

    public StaticClusterConfig(DistributedConfig config) {
        validate(config);
        this.delegate = config;
    }

    @Override public NodeDescriptor localNode()        { return delegate.localNode(); }
    @Override public List<NodeDescriptor> allNodes()   { return delegate.allNodes(); }
    @Override public CommitProtocol commitProtocol()   { return delegate.commitProtocol(); }
    @Override public ConnectionMode connectionMode()   { return delegate.connectionMode(); }

    // ── validation ──────────────────────────────────────────────────────────

    private static void validate(DistributedConfig cfg) {
        List<NodeDescriptor> nodes = cfg.allNodes();

        long masterCount = nodes.stream().filter(n -> n.role() == NodeRole.MASTER).count();
        if (masterCount != 1) {
            throw new IllegalArgumentException(
                    "ClusterConfig must have exactly 1 MASTER node; found " + masterCount);
        }

        long uniqueIds = nodes.stream().map(NodeDescriptor::nodeId).distinct().count();
        if (uniqueIds != nodes.size()) {
            throw new IllegalArgumentException("ClusterConfig contains duplicate nodeIds");
        }

        boolean localPresent = nodes.stream()
                .anyMatch(n -> n.nodeId().equals(cfg.localNode().nodeId()));
        if (!localPresent) {
            throw new IllegalArgumentException(
                    "localNode '" + cfg.localNode().nodeId() + "' is not in the node list");
        }
    }
}
