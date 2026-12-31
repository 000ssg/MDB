# mdb-compression — Module Notes

> **Project-wide conventions**: See [root AGENTS.md](../AGENTS.md) for requirements documentation, architecture practices, git commit rules, coding conventions, testing discipline, and the verification protocol.
>
> This file covers module-specific details not covered by the root guide.

## Module Purpose

Java-side compression codecs: LZ4, Snappy, ZSTD with `CompressionCodecFactory`.

## Module Invariants

- Wire format: 4-byte little-endian original-size prefix + compressed payload —
  identical to the C++ `Compressor`, so either side can decompress what the other
  compressed.
- Compression is excluded from `mdb-api`/`mdb-core`; all compression runs at the
  integration boundary (JNI, IPC, Java server).
- Structured fragments: only the data portion is compressed; the fixed header
  stays uncompressed (see root doc/ARCHITECTURE.md → Structured-Aware Compression).
