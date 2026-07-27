#include "compressor.h"
#include <gtest/gtest.h>
#include <vector>
#include <cstdint>

static std::vector<uint8_t> makeData(size_t size) {
    std::vector<uint8_t> v(size);
    for (size_t i = 0; i < size; i++) v[i] = static_cast<uint8_t>(i % 256);
    return v;
}

TEST(CompressorTest, IdentityFallbackRoundTrip) {
    auto data = makeData(1024);
    // Use SNAPPY which may fall back to identity
    auto compressed = mdb::Compressor::compress(data.data(), data.size(), mdb::Algorithm::SNAPPY);
    auto decompressed = mdb::Compressor::decompress(compressed.data(), compressed.size(), mdb::Algorithm::SNAPPY);
    EXPECT_EQ(data, decompressed);
}

#ifdef MDB_HAVE_LZ4
TEST(CompressorTest, Lz4RoundTrip) {
    auto data = makeData(64 * 1024);
    auto compressed = mdb::Compressor::compress(data.data(), data.size(), mdb::Algorithm::LZ4);
    auto decompressed = mdb::Compressor::decompress(compressed.data(), compressed.size(), mdb::Algorithm::LZ4);
    EXPECT_EQ(data, decompressed);
}

TEST(CompressorTest, Lz4CompressReducesZeroData) {
    std::vector<uint8_t> zeros(64 * 1024, 0);
    auto compressed = mdb::Compressor::compress(zeros.data(), zeros.size(), mdb::Algorithm::LZ4);
    EXPECT_LT(compressed.size(), zeros.size());
}
#endif

#ifdef MDB_HAVE_ZSTD
TEST(CompressorTest, ZstdRoundTrip) {
    auto data = makeData(64 * 1024);
    auto compressed = mdb::Compressor::compress(data.data(), data.size(), mdb::Algorithm::ZSTD);
    auto decompressed = mdb::Compressor::decompress(compressed.data(), compressed.size(), mdb::Algorithm::ZSTD);
    EXPECT_EQ(data, decompressed);
}
#endif
