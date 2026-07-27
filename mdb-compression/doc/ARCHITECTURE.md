# mdb-compression Architecture

## Purpose
Provides Java-side compression for `CLIENT_SIDE` compression mode. In `SERVER_SIDE` mode
this module is not used for fragment I/O (though it may still be used independently).

## Wire Format
All codecs use the same wire format:
```
[0..3]  original size (big-endian uint32)
[4..]   compressed payload
```
`decompress()` reads the original size from the header when `originalSize=-1` is passed.

## Algorithm Availability
- LZ4: always available (pure Java fallback in lz4-java)
- Snappy: always available (snappy-java bundles native for major platforms)
- ZSTD: always available (zstd-jni bundles native for major platforms)
