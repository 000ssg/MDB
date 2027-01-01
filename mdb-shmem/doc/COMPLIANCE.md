# mdb-shmem — Shared Memory Layout Compliance

The authoritative specification of the shared memory segment is the pair
`ShmemLayout.java` (this module) and `native/include/shmem_layout.h` (C++).
**The two must remain byte-for-byte identical**; `ShmemLayoutTest` is the
canonical guard that pins every constant.

## Segment Header (256 bytes)

| Field | Offset | Status | Test ref |
|-------|--------|--------|----------|
| Magic `0x4D44425F5348454D` | 0 | ✓ | ShmemLayoutTest |
| Version (=1) | 8 | ✓ | ShmemLayoutTest |
| CompressionMode | 12 | ✓ | ShmemLayoutTest |
| RowsPerFragment | 16 | ✓ | ShmemLayoutTest |
| CommandSlots | 20 | ✓ | ShmemLayoutTest |
| ArenaSize | 24 | ✓ | ShmemLayoutTest |
| ArenaOffset | 32 | ✓ | ShmemLayoutTest |
| StructuredSupport | 40 | ✓ | ShmemLayoutTest |
| DataTypesSupport | 48 | ✓ | ShmemLayoutTest |
| Reserved | 52–255 | ✓ (zeroed) | ShmemLayoutTest |

## Command Slot (512 bytes)

| Field | Offset | Status | Test ref |
|-------|--------|--------|----------|
| status | +0 | ✓ | CommandSlotTest |
| commandType (0-9) | +4 | ✓ | CommandSlotTest |
| dataOffset | +8 | ✓ | CommandSlotTest |
| dataSize | +16 | ✓ | CommandSlotTest |
| originalSize | +24 | ✓ | CommandSlotTest |
| errorCode | +32 | ✓ | CommandSlotTest |
| resultBool | +36 | ✓ | CommandSlotTest |
| snapshot / namespace / table / column | +40 … +295 | ✓ | CommandSlotTest |
| fragmentId | +296 | ✓ | CommandSlotTest |
| algorithm (0-2) | +300 | ✓ | CommandSlotTest |
| padding (→ 512) | +304 | ✓ | CommandSlotTest |

Full offset tables: [doc/ARCHITECTURE.md](../../doc/ARCHITECTURE.md) → Shared Memory Layout.

## Known Limitations

- The layout constants are **duplicated** in Java and C++ rather than generated
  from a shared source (build-simplicity decision, root `doc/ARCHITECTURE.md` →
  Key Design Decisions). Drift is prevented only by `ShmemLayoutTest` — when
  changing the layout, update both files in the same commit (root `AGENTS.md` →
  Critical Layout Constraint).
- The slot `fragmentId` field is 4 bytes (`int`), while Java `FragmentId` uses
  `long`; fragment indices above `Integer.MAX_VALUE` cannot be carried in a slot.
