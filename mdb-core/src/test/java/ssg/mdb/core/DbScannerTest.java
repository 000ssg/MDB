package ssg.mdb.core;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ssg.mdb.api.FragmentId;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests for {@link DbScanner} — the full DB-structure walk producing a
 * {@link DbScanResult}.
 */
@DisplayName("DbScanner")
class DbScannerTest {

    private NamespaceRegistry namespaces;
    private SnapshotRegistry snapshots;
    private FragmentRegistry fragments;
    private DbScanner scanner;

    @BeforeEach
    void setUp() {
        namespaces = new NamespaceRegistry();
        snapshots = new SnapshotRegistry();
        fragments = new FragmentRegistry();
        scanner = new DbScanner(namespaces, snapshots, fragments);
    }

    @Test
    @DisplayName("scan() walks the live structure and counts live fragments")
    void scanLive() {
        snapshots.addSnapshot("s1");
        namespaces.addNamespace("home");
        namespaces.addTable("home", "calendar");
        namespaces.addColumn("home", "calendar", "startDate");
        namespaces.addColumn("home", "calendar", "endDate");
        namespaces.addTable("home", "contacts");
        fragments.register(new FragmentId("", "home", "calendar", "startDate", 0));
        fragments.register(new FragmentId("", "home", "calendar", "startDate", 1));

        DbScanResult result = scanner.scan();

        assertThat(result.snapshots()).containsExactly("s1");
        assertThat(result.namespaces()).hasSize(1);
        var home = result.namespaces().get(0);
        assertThat(home.name()).isEqualTo("home");
        assertThat(home.tables()).extracting(DbScanResult.TableScan::name)
                .containsExactly("calendar", "contacts");
        var calendar = home.tables().get(0);
        assertThat(calendar.columns()).extracting(DbScanResult.ColumnScan::name)
                .containsExactly("startDate", "endDate");
        assertThat(calendar.columns().get(0).fragmentCount()).isEqualTo(2);
        assertThat(calendar.columns().get(1).fragmentCount()).isZero();
        assertThat(home.tables().get(1).columns()).isEmpty();
    }

    @Test
    @DisplayName("scan(snapshot) counts that snapshot's fragments")
    void scanSnapshot() {
        namespaces.addNamespace("home");
        namespaces.addTable("home", "calendar");
        namespaces.addColumn("home", "calendar", "startDate");
        fragments.register(new FragmentId("s1", "home", "calendar", "startDate", 0));
        fragments.register(new FragmentId("", "home", "calendar", "startDate", 0));

        DbScanResult result = scanner.scan("s1");
        assertThat(result.namespaces().get(0).tables().get(0).columns().get(0).fragmentCount())
                .isEqualTo(1);
    }

    @Test
    @DisplayName("scan of an empty database yields empty lists")
    void scanEmpty() {
        DbScanResult result = scanner.scan();
        assertThat(result.snapshots()).isEmpty();
        assertThat(result.namespaces()).isEmpty();
    }
}
