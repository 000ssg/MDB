package ssg.mdb.jni.events;

import jdk.jfr.*;

@Name("ssg.mdb.FragmentLoad")
@Label("Fragment Load")
@Category({"MDB", "Storage"})
@Description("Records a fragment load operation")
@StackTrace(false)
public class FragmentLoadEvent extends Event {
    @Label("Mode") public String mode;
    @Label("Fragment Path") public String fragmentPath;
    @Label("Data Size (bytes)") public long dataBytes;
    @Label("Found") public boolean found;
}
