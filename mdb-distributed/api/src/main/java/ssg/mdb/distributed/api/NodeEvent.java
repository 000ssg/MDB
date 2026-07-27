package ssg.mdb.distributed.api;

/**
 * An event emitted by a distributed node.
 *
 * @param timestamp  epoch millis when the event occurred
 * @param nodeId     the node that produced this event
 * @param eventType  type of event
 */
public record NodeEvent(long timestamp, String nodeId, NodeEventType eventType) {

    public static NodeEvent of(String nodeId, NodeEventType type) {
        return new NodeEvent(System.currentTimeMillis(), nodeId, type);
    }
}
