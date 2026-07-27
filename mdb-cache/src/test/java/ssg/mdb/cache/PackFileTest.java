package ssg.mdb.cache;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ssg.mdb.api.Fragment;
import ssg.mdb.api.FragmentId;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.*;

class PackFileTest {

    static FragmentId id(int n) {
        return new FragmentId("snap1", "ns", "tbl", "col", n);
    }

    @Test
    void writeAndReadAll(@TempDir Path tmp) throws Exception {
        Path packFile = tmp.resolve("test.pack");
        List<Fragment> fragments = List.of(
            Fragment.uncompressed(id(0), new byte[]{10, 20}),
            Fragment.uncompressed(id(1), new byte[]{30, 40, 50}),
            Fragment.uncompressed(id(2), new byte[]{60})
        );

        PackFileWriter.write(packFile, fragments);

        PackFileReader reader = new PackFileReader(packFile);
        Map<String, Fragment> loaded = reader.loadAll();
        assertThat(loaded).hasSize(3);
        assertThat(loaded.get(id(0).toPath()).data()).isEqualTo(new byte[]{10, 20});
        assertThat(loaded.get(id(1).toPath()).data()).isEqualTo(new byte[]{30, 40, 50});
        assertThat(loaded.get(id(2).toPath()).data()).isEqualTo(new byte[]{60});
    }

    @Test
    void readIndividualById(@TempDir Path tmp) throws Exception {
        Path packFile = tmp.resolve("test.pack");
        List<Fragment> fragments = List.of(
            Fragment.uncompressed(id(0), new byte[]{1}),
            Fragment.uncompressed(id(1), new byte[]{2, 3})
        );

        PackFileWriter.write(packFile, fragments);

        PackFileReader reader = new PackFileReader(packFile);
        Fragment f = reader.load(id(1));
        assertThat(f).isNotNull();
        assertThat(f.data()).isEqualTo(new byte[]{2, 3});
    }

    @Test
    void loadMissingIdReturnsNull(@TempDir Path tmp) throws Exception {
        Path packFile = tmp.resolve("test.pack");
        PackFileWriter.write(packFile, List.of(Fragment.uncompressed(id(0), new byte[]{1})));
        assertThat(new PackFileReader(packFile).load(id(99))).isNull();
    }

    @Test
    void writeEmptyPackFile(@TempDir Path tmp) throws Exception {
        Path packFile = tmp.resolve("empty.pack");
        PackFileWriter.write(packFile, List.of());
        Map<String, Fragment> loaded = new PackFileReader(packFile).loadAll();
        assertThat(loaded).isEmpty();
    }
}
