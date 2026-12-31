# native (C++) — Requirements

Append-only, commit-based history. Current state lives in README.md and
doc/ARCHITECTURE.md.

---

## Commit: unify_0_2_0 Phase 6 — requirements doc seeded (2026-12-31)

### Changes
- `doc/REQUIREMENTS.md` created — the standard module structure requires the
  append-only requirements doc in every leaf module
  (doc/DOCUMENTATION_PRINCIPLES.md). The AGENTS.md / CLAUDE.md symlink /
  doc/ARCHITECTURE.md pair for this module landed in unify_0_2_0 Phase 1.
- Scope record: the C++ tree (CMake + GoogleTest) is outside both Java
  reactors and out of scope for the Java coverage floor (D-2); its tests run
  via CMake + `ctest` (see README). `ShmemLayout.java` and
  `include/shmem_layout.h` must remain identical (root AGENTS.md → Critical
  Layout Constraint).
