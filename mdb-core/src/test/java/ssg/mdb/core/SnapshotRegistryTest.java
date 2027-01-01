package ssg.mdb.core;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests for {@link SnapshotRegistry} — snapshot-name tracking.
 */
@DisplayName("SnapshotRegistry")
class SnapshotRegistryTest {

    @Test
    @DisplayName("add deduplicates, remove works, hasSnapshot reflects state")
    void addRemoveHas() {
        var reg = new SnapshotRegistry();
        reg.addSnapshot("s1");
        reg.addSnapshot("s1");
        reg.addSnapshot("s2");

        assertThat(reg.hasSnapshot("s1")).isTrue();
        assertThat(reg.hasSnapshot("s2")).isTrue();
        assertThat(reg.hasSnapshot("nope")).isFalse();
        assertThat(reg.snapshots()).containsExactly("s1", "s2");

        reg.removeSnapshot("s1");
        assertThat(reg.hasSnapshot("s1")).isFalse();
        assertThat(reg.snapshots()).containsExactly("s2");
    }

    @Test
    @DisplayName("snapshots() returns an unmodifiable view")
    void unmodifiableView() {
        var reg = new SnapshotRegistry();
        reg.addSnapshot("s1");
        assertThatThrownBy(() -> reg.snapshots().add("s2"))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    @DisplayName("a fresh registry is empty")
    void emptyStartsEmpty() {
        var reg = new SnapshotRegistry();
        assertThat(reg.snapshots()).isEmpty();
        assertThat(reg.hasSnapshot("s1")).isFalse();
        reg.removeSnapshot("s1"); // removing an unknown name is a no-op
        assertThat(reg.snapshots()).isEmpty();
    }
}
