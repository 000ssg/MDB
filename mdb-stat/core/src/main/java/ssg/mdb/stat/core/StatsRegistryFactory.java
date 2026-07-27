package ssg.mdb.stat.core;

import ssg.mdb.stat.api.StatsLevel;
import ssg.mdb.stat.api.StatsRegistry;

/**
 * Factory for creating {@link StatsRegistry} instances.
 *
 * <ul>
 *   <li>{@link StatsLevel#MINIMAL} → {@link NoOpStatsRegistry} (zero overhead)</li>
 *   <li>{@link StatsLevel#TRANSACTION} or {@link StatsLevel#NODE} → {@link DefaultStatsRegistry}</li>
 * </ul>
 */
public final class StatsRegistryFactory {

    private StatsRegistryFactory() {}

    /**
     * Create a registry at the given level.
     *
     * @param level the desired statistics granularity
     * @return an appropriate {@link StatsRegistry} implementation
     */
    public static StatsRegistry create(StatsLevel level) {
        return level == StatsLevel.MINIMAL
                ? new NoOpStatsRegistry()
                : new DefaultStatsRegistry(level);
    }
}
