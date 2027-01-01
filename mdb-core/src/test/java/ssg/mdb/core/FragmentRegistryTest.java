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

    @Test
    void testUnregisterAll() {
        var reg = new FragmentRegistry();
        reg.register(new FragmentId("s1", "home", "calendar", "startDate", 0));
        reg.register(new FragmentId("s1", "home", "calendar", "startDate", 1));
        reg.register(new FragmentId("s1", "home", "calendar", "endDate", 0));

        reg.unregisterAll("s1", "home", "calendar", "startDate");

        assertThat(reg.fragmentIndices("s1", "home", "calendar", "startDate")).isEmpty();
        // sibling column untouched
        assertThat(reg.fragmentCount("s1", "home", "calendar", "endDate")).isEqualTo(1);
    }
}
