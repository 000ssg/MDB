# MDB — Release Procedure

This document describes the step-by-step process for releasing a new version of the MDB column-store DBMS to GitHub Packages and creating a GitHub Release.

---

## Pre-Release Checklist

### 1. Verify Code State
- [ ] Java tests pass: `./gradlew clean test --rerun-tasks`
- [ ] Maven build succeeds: `mvn clean install -DskipTests`
- [ ] Root `pom.xml` version reflects the target release version
- [ ] `gradle.properties` `version` property matches the target release version
- [ ] Child module `pom.xml` files inherit version from parent correctly
- [ ] C++ native code compiles: `cd native && mkdir -p build && cd build && cmake .. && make -j$(nproc)`

### 2. Prepare Version
- [ ] Update root `pom.xml` `<version>` to the release version
- [ ] Update `gradle.properties` `version` to the release version
- [ ] Verify all child `pom.xml` files use `${project.version}`
- [ ] Update `README.md` version badge to match
- [ ] Update `README.md` test counts if changed

### 3. Verify Release Workflow
- [ ] `.github/workflows/release.yml` has `permissions: contents: write` and `packages: write`
- [ ] Workflow uses `PACKAGE_PAT` secret for publishing
- [ ] No YAML multi-line command folding bugs

### 4. Pre-Release Build
```bash
# Java modules only (native requires local toolchain)
./gradlew clean build --parallel --no-daemon

# Verify publish works locally
./gradlew publishToMavenLocal --parallel --no-daemon
```

---

## Release Steps

### Step 1: Tag and Push
```bash
git tag -a v0.1.0 -m "Release v0.1.0"
git push origin v0.1.0
```

### Step 2: Monitor GitHub Actions
- Watch the "Build & Publish" workflow at `https://github.com/000ssg/MDB/actions`
- Verify: Checkout → JDK 25 → Build & test → Publish → Create Release

### Step 3: Verify Published Artifacts
```bash
mvn dependency:get -Dartifact=ssg:mdb-api:0.1.0 \
  -DremoteRepositories=https://maven.pkg.github.com/000ssg/MDB
```

### Step 4: Bump to Next Development Version
```bash
# Update pom.xml: 0.1.0 → 0.2.0-SNAPSHOT
# Update gradle.properties: version=0.1.0 → version=0.2.0-SNAPSHOT
# Update README.md badge
git add pom.xml gradle.properties README.md
git commit -m "Bump version to 0.2.0-SNAPSHOT post-release"
git push origin master
```

---

## Known Issues & Findings

### Native C++ Components Are Not Published
The C++ native library (`libmdb_jni`) and server binary (`mdb-server`) are **not**
published to GitHub Packages. They must be built from source. The `mdb-jni` and `mdb-ipc`
Java modules reference the native library at runtime via system properties.

### Shared Memory Layout Consistency
`ShmemLayout.java` (Java) and `native/include/shmem_layout.h` (C++) must remain
identical. Any change to slot offsets, field sizes, or magic values requires updating
both files simultaneously.

### Integration Tests Are Excluded from CI
Integration tests are gated via `@EnabledIfSystemProperty` annotations and
`excludeTags("integration")` in Gradle. They never run in CI without explicit opt-in.

### Aggregator Modules
`mdb-distributed`, `mdb-sql`, and `mdb-stat` are parent aggregator modules (pom packaging).
They publish as POM-only artifacts. Ensure `build.gradle.kts` `aggregatorNames` set matches.

### macOS Shared Memory
On macOS, shared memory uses file-backed `mmap` (not POSIX `shm_open`). Integration tests
use a pid-suffixed path in `/tmp`. This affects local testing but not the release artifacts.

---

## Troubleshooting

### Native library not found at runtime
→ Set `-Dmdb.native.path=/path/to/libmdb_jni.dylib` (macOS) or `.so` (Linux).

### 401/403 on publish
→ Check `PACKAGE_PAT` secret and `packages: write` permission.

### Child module versions don't match
→ Verify child `pom.xml` files use `${project.version}` via parent inheritance.

### YAML folding bug
→ Never use backslash continuations in GitHub Actions `run:` blocks.

---

## Release Order (Multi-Project)

MDB has no external project dependencies. It can be released independently.

If MDB-SQL depends on MDB artifacts, ensure MDB is released **before** MDB-SQL.

---

**Last Updated**: 2026-08-11
