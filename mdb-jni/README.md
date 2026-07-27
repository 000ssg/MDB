# mdb-jni — JNI In-Process C++ Bridge

[![Java](https://img.shields.io/badge/Java-21+-orange.svg)]()

Connects Java fragment operations to C++ via JNI. The C++ code runs in the same JVM process.

## Key Classes

| Class | Description |
|-------|-------------|
| `JniFragmentStore` | `FragmentStore` implementation backed by JNI calls |
| `MdbNative` | Static native method declarations mapped to `jni_bridge.cpp` |
| `NativeLibraryLoader` | Loads `libmdb_jni` from `java.library.path` or `-Dmdb.native.path` |

## Requirements

1. Build `native/` with CMake (produces `libmdb_jni.dylib` or `libmdb_jni.so`).
2. Pass `-Dmdb.native.path=/path/to/libmdb_jni.dylib` or add to `java.library.path`.

## Integration Test

```bash
mvn test -pl mdb-jni -Dmdb.integration=true \
    -Dmdb.native.path=/path/to/native/build/libmdb_jni.dylib
```

Tests cover: DB creation (3 namespaces × 5 tables × 5–50 columns), snapshot, scan, deletion,
and both SERVER_SIDE and CLIENT_SIDE compression round-trips with 65535 rows/fragment.
