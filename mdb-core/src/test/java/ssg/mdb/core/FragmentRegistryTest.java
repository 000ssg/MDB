package ssg.mdb.core;

import ssg.mdb.api.FragmentId;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class FragmentRegistryTest {

    @Test
    void testRegisterAndQuery() {
        var reg = new FragmentRegistry();
        var id = new FragmentId("", "home", "calendar", "startDate", 0);
        reg.register(id);
        assertThat(reg.hasFragment(id)).isTrue();
        assertThat(reg.fragmentCount("", "home", "calendar", "startDate")).isEqualTo(1);
    }

    @Test
    void testUnregister() {
        var reg = new FragmentRegistry();
        var id = new FragmentId("", "home", "calendar", "startDate", 0);
        reg.register(id);
        reg.unregister(id);
        assertThat(reg.hasFragment(id)).isFalse();
    }

    @Test
    void testMultipleFragments() {
        var reg = new FragmentRegistry();
        for (int i = 0; i < 5; i++) reg.register(new FragmentId("", "work", "contacts", "email", i));
        assertThat(reg.fragmentCount("", "work", "contacts", "email")).isEqualTo(5);
    }
}
