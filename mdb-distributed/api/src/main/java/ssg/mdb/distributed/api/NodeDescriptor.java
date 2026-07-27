package ssg.mdb.distributed.api;

/**
 * Identifies a single node in the cluster.
 *
 * @param nodeId  unique node identifier (e.g. "master-1", "remote-us-east-1")
 * @param host    hostname or IP address
 * @param port    TCP port the node listens on
 * @param role    {@link NodeRole#MASTER} or {@link NodeRole#REMOTE}
 * @param status  current lifecycle status
 */
public record NodeDescriptor(
        String nodeId,
        String host,
        int port,
        NodeRole role,
        NodeStatus status) {

    /** Returns a copy of this descriptor with a different status. */
    public NodeDescriptor withStatus(NodeStatus newStatus) {
        return new NodeDescriptor(nodeId, host, port, role, newStatus);
    }
}
