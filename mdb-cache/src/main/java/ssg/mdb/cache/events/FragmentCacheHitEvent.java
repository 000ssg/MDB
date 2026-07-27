package ssg.mdb.cache.events;

import jdk.jfr.*;

@Name("ssg.mdb.cache.CacheHit")
@Label("Fragment Cache Hit")
@Category({"MDB", "Cache"})
@StackTrace(false)
public class FragmentCacheHitEvent extends jdk.jfr.Event {
    @Label("Fragment Path") public String fragmentPath;
    @Label("Data Size (bytes)") public long dataSizeBytes;
}
