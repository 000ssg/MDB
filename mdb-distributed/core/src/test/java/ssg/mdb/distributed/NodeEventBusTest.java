package ssg.mdb.distributed;

import org.junit.jupiter.api.Test;
import ssg.mdb.distributed.api.NodeEvent;
import ssg.mdb.distributed.api.NodeEventType;
import ssg.mdb.distributed.core.NodeEventBus;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.*;

/**
 * Tests for NodeEventBus: subscribe, publish, unsubscribe, exception isolation.
 */
class NodeEventBusTest {

    @Test
    void subscribedListenerReceivesEvent() {
        NodeEventBus bus = new NodeEventBus();
        List<NodeEvent> received = new ArrayList<>();
        bus.subscribe(received::add);

        bus.publish("node1", NodeEventType.JOINED);

        assertThat(received).hasSize(1);
        assertThat(received.get(0).nodeId()).isEqualTo("node1");
        assertThat(received.get(0).eventType()).isEqualTo(NodeEventType.JOINED);
    }

    @Test
    void multipleListenersAllReceiveEvent() {
        NodeEventBus bus = new NodeEventBus();
        List<NodeEvent> r1 = new ArrayList<>(), r2 = new ArrayList<>();
        bus.subscribe(r1::add);
        bus.subscribe(r2::add);

        bus.publish("n1", NodeEventType.LEFT);

        assertThat(r1).hasSize(1);
        assertThat(r2).hasSize(1);
    }

    @Test
    void unsubscribedListenerNoLongerReceives() {
        NodeEventBus bus = new NodeEventBus();
        List<NodeEvent> received = new ArrayList<>();
        // Use a stable reference to be able to unsubscribe it
        java.util.function.Consumer<NodeEvent> listener = received::add;
        bus.subscribe(listener);
        bus.unsubscribe(listener);

        bus.publish("n1", NodeEventType.JOINED);

        assertThat(received).isEmpty();
    }

    @Test
    void publishWithNodeEventObject() {
        NodeEventBus bus = new NodeEventBus();
        List<NodeEvent> received = new ArrayList<>();
        bus.subscribe(received::add);

        NodeEvent event = NodeEvent.of("master-1", NodeEventType.COMMIT);
        bus.publish(event);

        assertThat(received).hasSize(1);
        assertThat(received.get(0)).isSameAs(event);
    }

    @Test
    void listenerExceptionDoesNotStopOtherListeners() {
        NodeEventBus bus = new NodeEventBus();
        List<NodeEvent> received = new ArrayList<>();
        // First listener throws
        bus.subscribe(e -> { throw new RuntimeException("kaboom"); });
        // Second listener should still run
        bus.subscribe(received::add);

        assertThatCode(() -> bus.publish("n1", NodeEventType.JOINED))
            .doesNotThrowAnyException();

        assertThat(received).hasSize(1);
    }

    @Test
    void noListenersPublishIsNoop() {
        NodeEventBus bus = new NodeEventBus();
        assertThatCode(() -> bus.publish("n1", NodeEventType.JOINED))
            .doesNotThrowAnyException();
    }
}
