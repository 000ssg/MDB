package ssg.mdb.cache.events;

import jdk.jfr.*;

@Name("ssg.mdb.cache.CacheMiss")
@Label("Fragment Cache Miss")
@Category({"MDB", "Cache"})
@StackTrace(false)
public class FragmentCacheMissEvent extends jdk.jfr.Event {
    @Label("Fragment Path") public String fragmentPath;
}
