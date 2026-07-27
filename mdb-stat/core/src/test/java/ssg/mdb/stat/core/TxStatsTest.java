package ssg.mdb.stat.core;

import org.junit.jupiter.api.Test;
import ssg.mdb.stat.api.StatsLevel;
import ssg.mdb.stat.api.TxStats;

import static org.assertj.core.api.Assertions.assertThat;

class TxStatsTest {

    @Test
    void txStatsAtTransactionLevelIsRealImpl() {
        DefaultStatsRegistry reg = new DefaultStatsRegistry(StatsLevel.TRANSACTION);
        TxStats tx = reg.txStats("tx1");

        assertThat(tx).isNotNull();
        assertThat(tx).isInstanceOf(DefaultStatsRegistry.TxStatsImpl.class);
    }

    @Test
    void rowsInsertedIncrements() {
        DefaultStatsRegistry reg = new DefaultStatsRegistry(StatsLevel.TRANSACTION);
        TxStats tx = reg.txStats("tx1");
        tx.rowsInserted().addAndGet(5);

        assertThat(tx.rowsInserted().get()).isEqualTo(5);
    }

    @Test
    void sameTxIdReturnsSameInstance() {
        DefaultStatsRegistry reg = new DefaultStatsRegistry(StatsLevel.TRANSACTION);
        TxStats a = reg.txStats("tx1");
        TxStats b = reg.txStats("tx1");

        assertThat(a).isSameAs(b);
    }

    @Test
    void differentTxIdReturnsDifferentInstance() {
        DefaultStatsRegistry reg = new DefaultStatsRegistry(StatsLevel.TRANSACTION);
        TxStats a = reg.txStats("tx1");
        TxStats b = reg.txStats("tx2");

        assertThat(a).isNotSameAs(b);
    }

    @Test
    void minimalLevelReturnNoOpTxStats() {
        DefaultStatsRegistry reg = new DefaultStatsRegistry(StatsLevel.MINIMAL);
        TxStats tx = reg.txStats("tx1");

        assertThat(tx).isNotNull();
        // must not throw
        tx.rowsInserted().incrementAndGet();
    }

    @Test
    void tableRowsInsertedCreatesPerTableCounter() {
        DefaultStatsRegistry reg = new DefaultStatsRegistry(StatsLevel.TRANSACTION);
        TxStats tx = reg.txStats("txA");
        tx.tableRowsInserted("live/ns/orders").addAndGet(10);

        assertThat(tx.tableRowsInserted("live/ns/orders").get()).isEqualTo(10);
    }
}
