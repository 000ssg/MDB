#pragma once
#include "mdb_types.h"
#include <vector>
#include <cstdint>

namespace mdb {

/**
 * Fragment data compression. The compressed format prepends a 4-byte little-endian
 * original size to the compressed payload to enable decompression without side-channel info.
 */
class Compressor {
public:
    /**
     * Compress data using the specified algorithm.
     * Returns compressed bytes with a 4-byte original-size prefix.
     * Falls back to identity (uncompressed) if the library is not available.
     */
    static std::vector<uint8_t> compress(const uint8_t* data, size_t size, Algorithm algo);

    /**
     * Decompress data previously compressed by compress().
     * Reads original size from the 4-byte prefix.
     */
    static std::vector<uint8_t> decompress(const uint8_t* data, size_t size, Algorithm algo);

    /** Returns true if the given algorithm is available at runtime. */
    static bool isAvailable(Algorithm algo);
};

} // namespace mdb
