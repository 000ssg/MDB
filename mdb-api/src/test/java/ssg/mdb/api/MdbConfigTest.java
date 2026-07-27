package ssg.mdb.api;

import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class MdbConfigTest {

    @Test
    void testDefaults() {
        var cfg = MdbConfig.defaults("/tmp/mdb");
        assertThat(cfg.rowsPerFragment()).isEqualTo(MdbConfig.DEFAULT_ROWS_PER_FRAGMENT);
        assertThat(cfg.compressionMode()).isEqualTo(CompressionMode.SERVER_SIDE);
        assertThat(cfg.integrationMode()).isEqualTo(IntegrationMode.JNI);
    }

    @Test
    void testWithCompressionMode() {
        var cfg = MdbConfig.defaults("/tmp/mdb").withCompressionMode(CompressionMode.CLIENT_SIDE);
        assertThat(cfg.compressionMode()).isEqualTo(CompressionMode.CLIENT_SIDE);
    }

    @Test
    void testWithRowsPerFragment() {
        var cfg = MdbConfig.defaults("/tmp/mdb").withRowsPerFragment(1000);
        assertThat(cfg.rowsPerFragment()).isEqualTo(1000);
    }
}
