package ssg.mdb.api;

import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class FragmentIdTest {

    @Test
    void testToPathLive() {
        var id = new FragmentId("", "home", "calendar", "startDate", 0);
        assertThat(id.toPath()).isEqualTo("_live/home/calendar/startDate/0.frag");
    }

    @Test
    void testToPathSnapshot() {
        var id = new FragmentId("snap1", "work", "contacts", "email", 3);
        assertThat(id.toPath()).isEqualTo("snap1/work/contacts/email/3.frag");
    }

    @Test
    void testNullSnapshotThrows() {
        assertThatThrownBy(() -> new FragmentId(null, "ns", "tbl", "col", 0))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
