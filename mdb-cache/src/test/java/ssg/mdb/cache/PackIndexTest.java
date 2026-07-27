package ssg.mdb.cache;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ssg.mdb.api.Fragment;
import ssg.mdb.api.FragmentId;

import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.*;

class PackIndexTest {

    @Test
    void registerAndLookup(@TempDir Path tmp) {
        PackIndex index = new PackIndex();
        Path packFile = tmp.resolve("test.pack");
        index.register("ns/tbl/col/0.frag", packFile, 16, 100);
        PackIndex.Entry e = index.lookup("ns/tbl/col/0.frag");
        assertThat(e).isNotNull();
        assertThat(e.packFile()).isEqualTo(packFile);
        assertThat(e.dataOffset()).isEqualTo(16);
        assertThat(e.dataSize()).isEqualTo(100);
    }

    @Test
    void lookupMissingReturnsNull() {
        PackIndex index = new PackIndex();
        assertThat(index.lookup("nonexistent")).isNull();
    }

    @Test
    void remove(@TempDir Path tmp) {
        PackIndex index = new PackIndex();
        index.register("x", tmp.resolve("a.pack"), 0, 10);
        index.remove("x");
        assertThat(index.lookup("x")).isNull();
    }

    @Test
    void scanAndBuild(@TempDir Path tmp) throws Exception {
        // Write a pack file into tmp
        FragmentId id = new FragmentId("", "ns", "tbl", "col", 0);
        Fragment frag = Fragment.uncompressed(id, new byte[]{1, 2, 3});
        Path packFile = tmp.resolve("test.pack");
        PackFileWriter.write(packFile, List.of(frag));

        PackIndex index = new PackIndex();
        index.scanAndBuild(tmp);
        assertThat(index.lookup(id.toPath())).isNotNull();
    }
}
