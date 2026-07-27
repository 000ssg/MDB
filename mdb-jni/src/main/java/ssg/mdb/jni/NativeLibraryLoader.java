package ssg.mdb.jni;

/** Loads libmdb_jni from java.library.path or the path given by -Dmdb.native.path. */
public final class NativeLibraryLoader {

    private static volatile boolean loaded = false;

    private NativeLibraryLoader() {}

    public static void load() {
        if (loaded) return;
        synchronized (NativeLibraryLoader.class) {
            if (loaded) return;
            String override = System.getProperty("mdb.native.path");
            if (override != null) {
                System.load(override);
            } else {
                try {
                    System.loadLibrary("mdb_jni");
                } catch (UnsatisfiedLinkError e) {
                    throw new UnsatisfiedLinkError(
                            "Cannot load libmdb_jni. Set -Dmdb.native.path or add to java.library.path. " +
                            "Build native/ with CMake first. Error: " + e.getMessage());
                }
            }
            loaded = true;
        }
    }
}
