# mdb-api Architecture

## Purpose
Zero-dependency contract module. Defines the `FragmentStore` and `CompressionCodec` interfaces
that all other modules depend on, plus value types and configuration.

## Key Design Decisions

- `FragmentId` is a record with a compact `toPath()` for file naming.
- `Fragment` carries a `compressed` flag so higher layers can distinguish raw from compressed payloads.
- `MdbConfig` uses the record `with*` pattern for immutable reconfiguration.
- All exceptions extend `MdbException` for uniform catch handling.
