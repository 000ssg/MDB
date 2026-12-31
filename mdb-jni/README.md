# mdb-jni — JNI In-Process C++ Bridge

![Java 25](https://img.shields.io/badge/Java-25-blue?logo=openjdk)
![Version 0.2.0-SNAPSHOT](https://img.shields.io/badge/version-0.2.0-SNAPSHOT-orange)
![Tests 0](https://img.shields.io/badge/tests-0-brightgreen)
![License MIT](https://img.shields.io/badge/license-MIT-green)

[![Java](https://img.shields.io/badge/Java-25+-orange.svg)]()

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

Property-gated — excluded from the normal run in both build systems.
Requires a native build (`native/build/libmdb_jni.dylib`):

```bash
mvn test -pl mdb-jni -Dmdb.integration=true \
    -Dmdb.native.path=/path/to/native/build/libmdb_jni.dylib
./gradlew :mdb-jni:test -Pmdb.integration=true \
    -Pmdb.native.path=/path/to/native/build/libmdb_jni.dylib
```

Tests cover: DB creation (3 namespaces × 5 tables × 5–50 columns), snapshot, scan, deletion,
and both SERVER_SIDE and CLIENT_SIDE compression round-trips with 65535 rows/fragment.
