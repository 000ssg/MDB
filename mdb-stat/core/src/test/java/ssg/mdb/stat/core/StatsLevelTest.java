package ssg.mdb.stat.core;

import org.junit.jupiter.api.Test;
import ssg.mdb.stat.api.NodeStats;
import ssg.mdb.stat.api.StatsLevel;
import ssg.mdb.stat.api.TxStats;

import static org.assertj.core.api.Assertions.assertThat;

class StatsLevelTest {

    @Test
    void minimalLevelTxStatsIsNoOp() {
        DefaultStatsRegistry reg = new DefaultStatsRegistry(StatsLevel.MINIMAL);
        TxStats tx = reg.txStats("t");

        // Should be a no-op, not a real TxStatsImpl
        assertThat(tx).isNotInstanceOf(DefaultStatsRegistry.TxStatsImpl.class);
    }

    @Test
    void transactionLevelTxStatsIsRealImpl() {
        DefaultStatsRegistry reg = new DefaultStatsRegistry(StatsLevel.TRANSACTION);
        TxStats tx = reg.txStats("t");

        assertThat(tx).isInstanceOf(DefaultStatsRegistry.TxStatsImpl.class);
    }

    @Test
    void transactionLevelNodeStatsIsNoOp() {
        DefaultStatsRegistry reg = new DefaultStatsRegistry(StatsLevel.TRANSACTION);
        NodeStats node = reg.nodeStats("n");

        assertThat(node).isNotInstanceOf(DefaultStatsRegistry.NodeStatsImpl.class);
    }

    @Test
    void nodeLevelNodeStatsIsRealImpl() {
        DefaultStatsRegistry reg = new DefaultStatsRegistry(StatsLevel.NODE);
        NodeStats node = reg.nodeStats("n");

        assertThat(node).isInstanceOf(DefaultStatsRegistry.NodeStatsImpl.class);
    }

    @Test
    void nodeLevelTxStatsIsRealImpl() {
        DefaultStatsRegistry reg = new DefaultStatsRegistry(StatsLevel.NODE);
        TxStats tx = reg.txStats("t");

        assertThat(tx).isInstanceOf(DefaultStatsRegistry.TxStatsImpl.class);
    }
}
