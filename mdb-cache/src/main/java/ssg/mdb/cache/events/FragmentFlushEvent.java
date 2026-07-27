package ssg.mdb.cache.events;

import jdk.jfr.*;

@Name("ssg.mdb.cache.Flush")
@Label("Fragment Flush")
@Category({"MDB", "Cache"})
@StackTrace(false)
public class FragmentFlushEvent extends jdk.jfr.Event {
    @Label("Fragment Count") public int fragmentCount;
    @Label("Total Data Bytes") public long totalBytes;
    @Label("Packed") public boolean packed;
    @Label("Pack File") public String packFile;
    @Label("Trigger") public String trigger; // "SIZE" or "TIMEOUT"
}
