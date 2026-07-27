# mdb-jni Architecture

## Purpose
Bridges Java's `FragmentStore` interface to C++ fragment I/O via JNI. The C++ fragment
store and optional compression run inside the JVM's process space.

## Call Flow

```mermaid
sequenceDiagram
    participant JFS as JniFragmentStore
    participant JNI as MdbNative
    participant JB  as jni_bridge.cpp
    participant FS  as FragmentStore (C++)

    JFS->>JNI: save(basePath, ..., data, compressionMode=0)
    JNI->>JB: native save call
    JB->>FS: compress + save to file
    JB-->>JNI: rc=0
    JNI-->>JFS: 0
```

## JNI Header Regeneration
If `MdbNative.java` changes signatures, run:
```bash
javac -h native/include mdb-jni/src/main/java/ssg/mdb/jni/MdbNative.java
```
Then recompile `jni_bridge.cpp`.

## Memory Model
JNI data transfer uses `GetByteArrayElements` / `SetByteArrayRegion`. Data is copied between
JVM heap and C++ heap per call. For large fragments this is the dominant cost.
