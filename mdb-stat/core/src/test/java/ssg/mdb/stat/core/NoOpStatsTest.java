package ssg.mdb.stat.core;

import org.junit.jupiter.api.Test;
import ssg.mdb.stat.api.OpType;
import ssg.mdb.stat.api.StatsLevel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

class NoOpStatsTest {

    @Test
    void allMethodsReturnNonNull() {
        NoOpStatsRegistry reg = new NoOpStatsRegistry();

        assertThat(reg.level()).isNotNull();
        assertThat(reg.serverStats()).isNotNull();
        assertThat(reg.txStats("x")).isNotNull();
        assertThat(reg.nodeStats("n")).isNotNull();
        assertThat(reg.snapshot()).isNotNull();
        assertThat(reg.snapshot().counters()).isNotNull();
    }

    @Test
    void recordOpDoesNotThrow() {
        NoOpStatsRegistry reg = new NoOpStatsRegistry();
        assertThatCode(() -> reg.serverStats().recordOp(OpType.LOAD, 1000, 1))
                .doesNotThrowAnyException();
    }

    @Test
    void txStatsIncrementDoesNotThrow() {
        NoOpStatsRegistry reg = new NoOpStatsRegistry();
        assertThatCode(() -> reg.txStats("x").rowsInserted().incrementAndGet())
                .doesNotThrowAnyException();
    }

    @Test
    void snapshotCountersIsEmpty() {
        NoOpStatsRegistry reg = new NoOpStatsRegistry();
        assertThat(reg.snapshot().counters()).isEmpty();
    }

    @Test
    void levelIsMinimal() {
        NoOpStatsRegistry reg = new NoOpStatsRegistry();
        assertThat(reg.level()).isEqualTo(StatsLevel.MINIMAL);
    }

    @Test
    void resetDoesNotThrow() {
        NoOpStatsRegistry reg = new NoOpStatsRegistry();
        assertThatCode(reg::reset).doesNotThrowAnyException();
    }
}
