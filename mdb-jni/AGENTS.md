# mdb-jni — Module Notes

> **Project-wide conventions**: See [root AGENTS.md](../AGENTS.md) for requirements documentation, architecture practices, git commit rules, coding conventions, testing discipline, and the verification protocol.
>
> This file covers module-specific details not covered by the root guide.

## Module Purpose

JNI bridge: `JniFragmentStore` (in-process C++ via `MdbNative` static native
methods) and `NativeLibraryLoader`.

## Module Invariants

- If `MdbNative.java` changes, regenerate the JNI header
  (`javac -h native/include mdb-jni/src/main/java/ssg/mdb/jni/MdbNative.java`)
  and rebuild the native library in the same change.
- Integration tests are tag-gated: run with
  `mvn test -pl mdb-jni -Dmdb.integration=true -Dmdb.native.path=...`.
- Loading the JNI library emits a restricted-method warning on Java 21+;
  suppress with `--enable-native-access=ALL-UNNAMED` (not an error).
