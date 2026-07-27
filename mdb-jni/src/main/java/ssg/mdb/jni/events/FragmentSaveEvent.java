package ssg.mdb.jni.events;

import jdk.jfr.*;

@Name("ssg.mdb.FragmentSave")
@Label("Fragment Save")
@Category({"MDB", "Storage"})
@Description("Records a fragment save operation")
@StackTrace(false)
public class FragmentSaveEvent extends Event {
    @Label("Mode") public String mode;
    @Label("Fragment Path") public String fragmentPath;
    @Label("Data Size (bytes)") public long dataBytes;
    @Label("Compressed") public boolean compressed;
}
