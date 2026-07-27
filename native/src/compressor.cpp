#include "compressor.h"
#include <cstring>
#include <stdexcept>

#ifdef MDB_HAVE_LZ4
#  include <lz4.h>
#endif
#ifdef MDB_HAVE_ZSTD
#  include <zstd.h>
#endif

namespace mdb {

static uint32_t readU32LE(const uint8_t* p) {
    return static_cast<uint32_t>(p[0])
         | (static_cast<uint32_t>(p[1]) << 8)
         | (static_cast<uint32_t>(p[2]) << 16)
         | (static_cast<uint32_t>(p[3]) << 24);
}

bool Compressor::isAvailable(Algorithm algo) {
    switch (algo) {
#ifdef MDB_HAVE_LZ4
        case Algorithm::LZ4:  return true;
#endif
#ifdef MDB_HAVE_ZSTD
        case Algorithm::ZSTD: return true;
#endif
        default: return false;
    }
}

std::vector<uint8_t> Compressor::compress(const uint8_t* data, size_t size, Algorithm algo) {
    std::vector<uint8_t> result;

#ifdef MDB_HAVE_LZ4
    if (algo == Algorithm::LZ4) {
        int maxDst = LZ4_compressBound(static_cast<int>(size));
        result.resize(4 + maxDst);
        result[0] = static_cast<uint8_t>(size);
        result[1] = static_cast<uint8_t>(size >> 8);
        result[2] = static_cast<uint8_t>(size >> 16);
        result[3] = static_cast<uint8_t>(size >> 24);
        int compLen = LZ4_compress_default(
            reinterpret_cast<const char*>(data),
            reinterpret_cast<char*>(result.data() + 4),
            static_cast<int>(size),
            maxDst
        );
        if (compLen <= 0) throw std::runtime_error("LZ4 compress failed");
        result.resize(4 + compLen);
        return result;
    }
#endif

#ifdef MDB_HAVE_ZSTD
    if (algo == Algorithm::ZSTD) {
        size_t bound = ZSTD_compressBound(size);
        result.resize(4 + bound);
        result[0] = static_cast<uint8_t>(size);
        result[1] = static_cast<uint8_t>(size >> 8);
        result[2] = static_cast<uint8_t>(size >> 16);
        result[3] = static_cast<uint8_t>(size >> 24);
        size_t compLen = ZSTD_compress(result.data() + 4, bound, data, size, 3);
        if (ZSTD_isError(compLen)) throw std::runtime_error(std::string("ZSTD compress: ") + ZSTD_getErrorName(compLen));
        result.resize(4 + compLen);
        return result;
    }
#endif

    // Identity fallback: prepend original size then copy
    result.resize(4 + size);
    result[0] = static_cast<uint8_t>(size);
    result[1] = static_cast<uint8_t>(size >> 8);
    result[2] = static_cast<uint8_t>(size >> 16);
    result[3] = static_cast<uint8_t>(size >> 24);
    std::memcpy(result.data() + 4, data, size);
    return result;
}

std::vector<uint8_t> Compressor::decompress(const uint8_t* data, size_t size, Algorithm algo) {
    if (size < 4) throw std::runtime_error("Compressed data too short");
    uint32_t origSize = readU32LE(data);
    const uint8_t* payload = data + 4;
    size_t payloadSize = size - 4;

#ifdef MDB_HAVE_LZ4
    if (algo == Algorithm::LZ4) {
        std::vector<uint8_t> result(origSize);
        int decompLen = LZ4_decompress_safe(
            reinterpret_cast<const char*>(payload),
            reinterpret_cast<char*>(result.data()),
            static_cast<int>(payloadSize),
            static_cast<int>(origSize)
        );
        if (decompLen < 0) throw std::runtime_error("LZ4 decompress failed");
        return result;
    }
#endif

#ifdef MDB_HAVE_ZSTD
    if (algo == Algorithm::ZSTD) {
        std::vector<uint8_t> result(origSize);
        size_t decompLen = ZSTD_decompress(result.data(), origSize, payload, payloadSize);
        if (ZSTD_isError(decompLen)) throw std::runtime_error(std::string("ZSTD decompress: ") + ZSTD_getErrorName(decompLen));
        return result;
    }
#endif

    // Identity: just copy payload
    return std::vector<uint8_t>(payload, payload + payloadSize);
}

} // namespace mdb
