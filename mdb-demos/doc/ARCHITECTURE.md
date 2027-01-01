# mdb-demos — Architecture

## Purpose

Demo applications demonstrating end-to-end MDB usage (server startup, shmem
client, save/load, transactions). The module exists so example code is built
and tested in the reactor; it is not a dependency of any other module.

```mermaid
graph TD
    DEMO[mdb-demos<br/>demo apps]
    SRV[mdb-server-java]
    IPC[mdb-ipc]
    CORE[mdb-core]

    DEMO --> SRV
    DEMO --> IPC
    DEMO --> CORE
```

## Scope Decisions

- **Demo scope** — built and tested with the reactor, but excluded from the
  coverage gate (no LINE floor) and from publishing (`nonPublishedProjects` in
  the Gradle build; not deployed by Maven).
- Runnable tutorial programs (Level 1-5) are standalone `.java` files under
  [doc/samples/](../../doc/samples/README.md), not part of this module — they
  compile against the published jars rather than reactor sources.
