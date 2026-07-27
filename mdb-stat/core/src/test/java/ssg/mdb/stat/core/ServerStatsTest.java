package ssg.mdb.stat.core;

import org.junit.jupiter.api.Test;
import ssg.mdb.stat.api.OpType;
import ssg.mdb.stat.api.StatsLevel;
import ssg.mdb.stat.api.StatsSnapshot;

import static org.assertj.core.api.Assertions.assertThat;

class ServerStatsTest {

    @Test
    void loadRecordsBytesAndFragmentsRead() {
        DefaultStatsRegistry reg = new DefaultStatsRegistry(StatsLevel.TRANSACTION);
        reg.serverStats().recordOp(OpType.LOAD, 1024, 1);

        assertThat(reg.serverStats().bytesRead().get()).isEqualTo(1024);
        assertThat(reg.serverStats().fragmentsRead().get()).isEqualTo(1);
        assertThat(reg.serverStats().opsTotal().get()).isEqualTo(1);
    }

    @Test
    void saveRecordsBytesAndFragmentsWritten() {
        DefaultStatsRegistry reg = new DefaultStatsRegistry(StatsLevel.TRANSACTION);
        reg.serverStats().recordOp(OpType.SAVE, 2048, 2);

        assertThat(reg.serverStats().bytesWritten().get()).isEqualTo(2048);
        assertThat(reg.serverStats().fragmentsWritten().get()).isEqualTo(2);
        assertThat(reg.serverStats().opsTotal().get()).isEqualTo(1);
    }

    @Test
    void vacuumIncrementsVacuumCount() {
        DefaultStatsRegistry reg = new DefaultStatsRegistry(StatsLevel.TRANSACTION);
        reg.serverStats().recordOp(OpType.VACUUM, 0, 0);

        assertThat(reg.serverStats().vacuumCount().get()).isEqualTo(1);
        assertThat(reg.serverStats().opsTotal().get()).isEqualTo(1);
    }

    @Test
    void snapshotContainsAllServerKeys() {
        DefaultStatsRegistry reg = new DefaultStatsRegistry(StatsLevel.TRANSACTION);
        reg.serverStats().recordOp(OpType.LOAD, 512, 1);
        reg.serverStats().recordOp(OpType.SAVE, 256, 1);

        StatsSnapshot snap = reg.snapshot();
        assertThat(snap.counters()).containsKey("server.opsTotal");
        assertThat(snap.counters()).containsKey("server.bytesRead");
        assertThat(snap.counters()).containsKey("server.bytesWritten");
        assertThat(snap.counters()).containsKey("server.fragmentsRead");
        assertThat(snap.counters()).containsKey("server.fragmentsWritten");
        assertThat(snap.get("server.bytesRead")).isEqualTo(512);
        assertThat(snap.get("server.bytesWritten")).isEqualTo(256);
        assertThat(snap.get("server.opsTotal")).isEqualTo(2);
    }

    @Test
    void multipleOpsAccumulate() {
        DefaultStatsRegistry reg = new DefaultStatsRegistry(StatsLevel.TRANSACTION);
        reg.serverStats().recordOp(OpType.LOAD, 100, 1);
        reg.serverStats().recordOp(OpType.LOAD, 200, 2);

        assertThat(reg.serverStats().bytesRead().get()).isEqualTo(300);
        assertThat(reg.serverStats().fragmentsRead().get()).isEqualTo(3);
        assertThat(reg.serverStats().opsTotal().get()).isEqualTo(2);
    }
}
