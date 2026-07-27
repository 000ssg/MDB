package ssg.mdb.server;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ssg.mdb.api.*;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.*;

/**
 * Tests for structured fragment save/load/search/delete via FileFragmentStore.
 */
class StructuredFragmentTest {

    @TempDir
    Path tmp;

    @Test
    void saveAndLoad_structuredFragment_roundTrips() throws Exception {
        FileFragmentStore store = new FileFragmentStore(tmp);
        byte[] minVal = {0x00};
        byte[] maxVal = {0x0F};
        byte[] rawData = {1, 2, 3, 4, 5};
        StructuredFragmentMeta meta = new StructuredFragmentMeta(
            minVal, maxVal, 5L, 0L, 0L, 0L, 0L,
            StructuredFragmentMeta.FragmentState.NEW, 1000L, null);

        FragmentId id = new FragmentId("", "ns", "tbl", "col", 1L);
        Fragment f = Fragment.structured(id, rawData, meta);
        store.save(f);

        Fragment loaded = store.load(id);
        assertThat(loaded).isNotNull();
        assertThat(loaded.isStructured()).isTrue();
        assertThat(loaded.data()).isEqualTo(rawData);
        assertThat(loaded.meta().minValue()).isEqualTo(minVal);
        assertThat(loaded.meta().maxValue()).isEqualTo(maxVal);
        assertThat(loaded.meta().countAll()).isEqualTo(5L);
        assertThat(loaded.meta().lastChangeMs()).isEqualTo(1000L);
    }

    @Test
    void searchContaining_returnsMatchingIds() throws Exception {
        FileFragmentStore store = new FileFragmentStore(tmp);
        // Save 5 fragments with ascending min/max values [i, i+10]
        for (int i = 0; i < 5; i++) {
            byte[] min = {(byte) (i * 10)};
            byte[] max = {(byte) (i * 10 + 10)};
            StructuredFragmentMeta meta = new StructuredFragmentMeta(
                min, max, 10L, 0L, 0L, 0L, 0L,
                StructuredFragmentMeta.FragmentState.NEW, 0L, null);
            FragmentId id = new FragmentId("", "ns", "tbl", "col", (long) i);
            store.save(Fragment.structured(id, new byte[]{(byte) i}, meta));
        }

        // Search CONTAINING value 25 → only fragment 2 (min=20, max=30)
        FragmentSearchRequest req = new FragmentSearchRequest(
            "", "ns", "tbl", List.of("col"),
            FragmentSearchOp.CONTAINING, new byte[]{25}, null);
        List<Long> ids = store.searchFragments(req);
        assertThat(ids).containsExactly(2L);
    }

    @Test
    void searchBelow_returnsCorrectIds() throws Exception {
        FileFragmentStore store = new FileFragmentStore(tmp);
        for (int i = 0; i < 4; i++) {
            byte[] min = {(byte) (i * 10)};
            byte[] max = {(byte) (i * 10 + 9)};
            StructuredFragmentMeta meta = new StructuredFragmentMeta(
                min, max, 10L, 0L, 0L, 0L, 0L,
                StructuredFragmentMeta.FragmentState.NEW, 0L, null);
            FragmentId id = new FragmentId("", "ns", "tbl", "col", (long) i);
            store.save(Fragment.structured(id, new byte[]{(byte) i}, meta));
        }
        // BELOW 20: fragments 0 (max=9) and 1 (max=19) → both < 20
        FragmentSearchRequest req = new FragmentSearchRequest(
            "", "ns", "tbl", List.of("col"),
            FragmentSearchOp.BELOW, new byte[]{20}, null);
        List<Long> ids = store.searchFragments(req);
        assertThat(ids).containsExactlyInAnyOrder(0L, 1L);
    }

    @Test
    void searchInRange_multiColumn_intersects() throws Exception {
        FileFragmentStore store = new FileFragmentStore(tmp);
        // Column A: all 10 fragments with ID 0-9
        for (int i = 0; i < 10; i++) {
            byte[] min = {(byte) (i * 10)};
            byte[] max = {(byte) (i * 10 + 9)};
            StructuredFragmentMeta meta = new StructuredFragmentMeta(
                min, max, 10L, 0L, 0L, 0L, 0L,
                StructuredFragmentMeta.FragmentState.NEW, 0L, null);
            store.save(Fragment.structured(new FragmentId("", "ns", "tbl", "colA", (long) i),
                new byte[]{(byte) i}, meta));
        }
        // Column B: only fragments 3-7
        for (int i = 3; i <= 7; i++) {
            byte[] min = {(byte) (i * 10)};
            byte[] max = {(byte) (i * 10 + 9)};
            StructuredFragmentMeta meta = new StructuredFragmentMeta(
                min, max, 10L, 0L, 0L, 0L, 0L,
                StructuredFragmentMeta.FragmentState.NEW, 0L, null);
            store.save(Fragment.structured(new FragmentId("", "ns", "tbl", "colB", (long) i),
                new byte[]{(byte) i}, meta));
        }

        // IN_RANGE [40, 60] → fragments overlapping with 40-60
        // Frag 4: min=40,max=49; Frag 5: min=50,max=59; Frag 6: min=60,max=69
        FragmentSearchRequest req = new FragmentSearchRequest(
            "", "ns", "tbl", List.of("colA", "colB"),
            FragmentSearchOp.IN_RANGE, new byte[]{40}, new byte[]{60});
        List<Long> ids = store.searchFragments(req);
        assertThat(ids).containsExactlyInAnyOrder(4L, 5L, 6L);
    }

    @Test
    void deleteStructuredFragment_removesFromExists() throws Exception {
        FileFragmentStore store = new FileFragmentStore(tmp);
        byte[] min = {0};
        byte[] max = {100};
        StructuredFragmentMeta meta = new StructuredFragmentMeta(
            min, max, 1L, 0L, 0L, 0L, 0L,
            StructuredFragmentMeta.FragmentState.NEW, 0L, null);
        FragmentId id = new FragmentId("", "ns", "tbl", "col", 99L);
        store.save(Fragment.structured(id, new byte[]{1}, meta));
        assertThat(store.exists(id)).isTrue();

        store.delete(id);
        assertThat(store.exists(id)).isFalse();

        // Search should no longer return it
        FragmentSearchRequest req = new FragmentSearchRequest(
            "", "ns", "tbl", List.of("col"),
            FragmentSearchOp.CONTAINING, new byte[]{50}, null);
        List<Long> ids = store.searchFragments(req);
        assertThat(ids).isEmpty();
    }

    @Test
    void commitValidation_modifiedFlagThrows() throws Exception {
        FileFragmentStore store = new FileFragmentStore(tmp);
        // row0 has the MODIFIED bit set (bit 3 of the nibble = 0x08); validator should reject
        byte[] flags = new byte[]{(byte) StructuredFragmentMeta.MODIFIED_BIT_NIBBLE};
        StructuredFragmentMeta meta = new StructuredFragmentMeta(
            new byte[]{0}, new byte[]{10}, 2L, 0L, 0L, 0L, 0L,
            StructuredFragmentMeta.FragmentState.NEW, 0L, flags);

        assertThatThrownBy(() -> StructuredFragmentValidator.validateForCommit(meta))
            .isInstanceOf(MdbException.class)
            .hasMessageContaining("MODIFIED");
    }
}
