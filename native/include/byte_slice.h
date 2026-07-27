#pragma once
#include <cstdint>
#include <cstring>
#include <stdexcept>

namespace mdb {

/**
 * Read-only sliding window over a byte buffer.
 * Zero-copy — does not allocate; caller must ensure buf lifetime.
 */
struct ByteSlice {
    const uint8_t* buf;
    size_t         offset;
    size_t         end;

    ByteSlice(const uint8_t* buf, size_t offset, size_t length)
        : buf(buf), offset(offset), end(offset+length) {}
    explicit ByteSlice(const uint8_t* buf, size_t size) : ByteSlice(buf, 0, size) {}

    size_t remaining() const { return end - offset; }
    bool   hasRemaining() const { return offset < end; }

    uint8_t  readU8()  { return buf[offset++]; }
    int8_t   readI8()  { return (int8_t)buf[offset++]; }
    uint16_t readU16BE() {
        uint16_t v = ((uint16_t)buf[offset] << 8) | buf[offset+1];
        offset += 2; return v;
    }
    uint32_t readU32BE() {
        uint32_t v = ((uint32_t)buf[offset]<<24)|((uint32_t)buf[offset+1]<<16)
                    |((uint32_t)buf[offset+2]<<8)|buf[offset+3];
        offset += 4; return v;
    }
    int32_t  readI32BE() { return (int32_t)readU32BE(); }
    uint64_t readU64BE() { uint64_t h = readU32BE(); return (h<<32)|readU32BE(); }
    int64_t  readI64BE() { return (int64_t)readU64BE(); }
    uint32_t readU32LE() {
        uint32_t v = buf[offset]|((uint32_t)buf[offset+1]<<8)
                    |((uint32_t)buf[offset+2]<<16)|((uint32_t)buf[offset+3]<<24);
        offset += 4; return v;
    }
    int64_t  readI64LE() {
        uint64_t lo = readU32LE(); uint64_t hi = readU32LE();
        return (int64_t)(lo | (hi << 32));
    }
    void     readBytes(uint8_t* dst, size_t n) { memcpy(dst, buf+offset, n); offset += n; }
    ByteSlice slice(size_t n) { ByteSlice s(buf, offset, n); offset += n; return s; }
    void advance(size_t n) { offset += n; }
};

/**
 * Mutable (write) sliding window over a byte buffer.
 * Zero-copy — does not allocate; caller must ensure buf lifetime.
 */
struct MutableByteSlice {
    uint8_t* buf;
    size_t   offset;
    size_t   end;

    MutableByteSlice(uint8_t* buf, size_t offset, size_t length)
        : buf(buf), offset(offset), end(offset+length) {}
    explicit MutableByteSlice(uint8_t* buf, size_t size) : MutableByteSlice(buf, 0, size) {}

    size_t remaining() const { return end - offset; }
    bool   hasRemaining() const { return offset < end; }

    void writeU8(uint8_t v)  { buf[offset++] = v; }
    void writeI8(int8_t v)   { buf[offset++] = (uint8_t)v; }
    void writeU16BE(uint16_t v) {
        buf[offset] = (uint8_t)(v>>8); buf[offset+1] = (uint8_t)v; offset += 2;
    }
    void writeU32BE(uint32_t v) {
        buf[offset]   = (uint8_t)(v>>24); buf[offset+1] = (uint8_t)(v>>16);
        buf[offset+2] = (uint8_t)(v>>8);  buf[offset+3] = (uint8_t)v;
        offset += 4;
    }
    void writeI32BE(int32_t v)  { writeU32BE((uint32_t)v); }
    void writeU64BE(uint64_t v) { writeU32BE((uint32_t)(v>>32)); writeU32BE((uint32_t)v); }
    void writeI64BE(int64_t v)  { writeU64BE((uint64_t)v); }
    void writeU32LE(uint32_t v) {
        buf[offset]   = (uint8_t)v;       buf[offset+1] = (uint8_t)(v>>8);
        buf[offset+2] = (uint8_t)(v>>16); buf[offset+3] = (uint8_t)(v>>24);
        offset += 4;
    }
    void writeBytes(const uint8_t* src, size_t n) { memcpy(buf+offset, src, n); offset += n; }
    void advance(size_t n) { offset += n; }
};

} // namespace mdb
