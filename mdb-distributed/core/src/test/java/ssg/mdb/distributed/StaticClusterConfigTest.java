package ssg.mdb.distributed;

import org.junit.jupiter.api.Test;
import ssg.mdb.distributed.api.*;
import ssg.mdb.distributed.core.StaticClusterConfig;

import java.util.List;

import static org.assertj.core.api.Assertions.*;

/**
 * Tests for StaticClusterConfig validation logic.
 */
class StaticClusterConfigTest {

    static NodeDescriptor master(String id) {
        return new NodeDescriptor(id, "localhost", 9000, NodeRole.MASTER, NodeStatus.READY);
    }

    static NodeDescriptor remote(String id, int port) {
        return new NodeDescriptor(id, "localhost", port, NodeRole.REMOTE, NodeStatus.READY);
    }

    @Test
    void validConfigCreatedSuccessfully() {
        NodeDescriptor m = master("m1");
        NodeDescriptor r = remote("r1", 9001);
        DistributedConfig cfg = DistributedConfig.of(m, List.of(m, r));
        assertThatCode(() -> new StaticClusterConfig(cfg)).doesNotThrowAnyException();
    }

    @Test
    void noMasterThrows() {
        NodeDescriptor r1 = remote("r1", 9001);
        NodeDescriptor r2 = remote("r2", 9002);
        DistributedConfig cfg = DistributedConfig.of(r1, List.of(r1, r2));
        assertThatThrownBy(() -> new StaticClusterConfig(cfg))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("MASTER");
    }

    @Test
    void twoMastersThrows() {
        NodeDescriptor m1 = master("m1");
        NodeDescriptor m2 = master("m2");
        DistributedConfig cfg = DistributedConfig.of(m1, List.of(m1, m2));
        assertThatThrownBy(() -> new StaticClusterConfig(cfg))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("MASTER");
    }

    @Test
    void duplicateNodeIdsThrows() {
        NodeDescriptor m = master("node1");
        NodeDescriptor dup = remote("node1", 9001); // same id as master
        DistributedConfig cfg = DistributedConfig.of(m, List.of(m, dup));
        assertThatThrownBy(() -> new StaticClusterConfig(cfg))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("duplicate");
    }

    @Test
    void localNodeNotInListThrows() {
        NodeDescriptor m = master("m1");
        NodeDescriptor outsider = remote("outsider", 9099);
        // local = outsider, but list only has m1
        DistributedConfig cfg = new DistributedConfig(outsider, List.of(m),
            CommitProtocol.OPTIMISTIC_DELTA, ConnectionMode.DIRECT);
        assertThatThrownBy(() -> new StaticClusterConfig(cfg))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("outsider");
    }

    @Test
    void delegatesLocalNodeAndAllNodes() {
        NodeDescriptor m = master("m1");
        NodeDescriptor r = remote("r1", 9001);
        DistributedConfig cfg = DistributedConfig.of(m, List.of(m, r));
        StaticClusterConfig scc = new StaticClusterConfig(cfg);
        assertThat(scc.localNode()).isEqualTo(m);
        assertThat(scc.allNodes()).containsExactlyInAnyOrder(m, r);
        assertThat(scc.commitProtocol()).isEqualTo(CommitProtocol.OPTIMISTIC_DELTA);
        assertThat(scc.connectionMode()).isEqualTo(ConnectionMode.DIRECT);
    }
}
