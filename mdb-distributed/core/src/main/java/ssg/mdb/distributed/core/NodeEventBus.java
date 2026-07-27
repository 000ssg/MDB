package ssg.mdb.distributed.core;

import ssg.mdb.distributed.api.NodeEvent;
import ssg.mdb.distributed.api.NodeEventType;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * In-process event bus for distributed node events.
 *
 * <p>Subscribers are called synchronously on the publishing thread.
 * Exceptions thrown by subscribers are caught and printed to stderr.
 */
public final class NodeEventBus {

    private final List<Consumer<NodeEvent>> listeners = new CopyOnWriteArrayList<>();

    /** Register a listener. Returns the same instance for chaining. */
    public NodeEventBus subscribe(Consumer<NodeEvent> listener) {
        listeners.add(listener);
        return this;
    }

    /** Remove a previously registered listener. */
    public void unsubscribe(Consumer<NodeEvent> listener) {
        listeners.remove(listener);
    }

    /** Publish an event to all registered listeners. */
    public void publish(NodeEvent event) {
        for (Consumer<NodeEvent> listener : listeners) {
            try {
                listener.accept(event);
            } catch (Exception e) {
                System.err.println("[NodeEventBus] Listener error: " + e.getMessage());
            }
        }
    }

    /** Convenience publish. */
    public void publish(String nodeId, NodeEventType type) {
        publish(NodeEvent.of(nodeId, type));
    }
}
