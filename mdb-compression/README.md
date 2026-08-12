# mdb-compression — Java-Side Compression Codecs

[![Java](https://img.shields.io/badge/Java-25+-orange.svg)]()

Provides LZ4, Snappy, and ZSTD `CompressionCodec` implementations for use in `CLIENT_SIDE`
compression mode where Java compresses fragment data before passing it to C++.

## Codecs

| Class | Algorithm | Library |
|-------|-----------|---------|
| `Lz4CompressionCodec` | LZ4 fast | `lz4-java` |
| `SnappyCompressionCodec` | Snappy | `snappy-java` |
| `ZstdCompressionCodec` | ZSTD level 3 | `zstd-jni` |
| `CompressionCodecFactory` | Factory | — |

## Wire Format

Each codec prepends a 4-byte big-endian original size to the compressed payload.
This matches the C++ `Compressor` format (which uses 4-byte little-endian) — note the
endianness difference: if Java and C++ share a compressed file, ensure one side is used
consistently for a given column.

## Usage

```java
CompressionCodec codec = CompressionCodecFactory.forAlgorithm(CompressionAlgorithm.LZ4);
byte[] compressed = codec.compress(rawData);
byte[] restored   = codec.decompress(compressed, rawData.length);
```
