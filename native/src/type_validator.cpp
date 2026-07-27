#include "type_validator.h"
#include "fragment_flags.h"
#include <cstring>
#include <cmath>
#include <algorithm>
#include <sstream>
#include <regex>

namespace mdb {

// ─── helpers ──────────────────────────────────────────────────────────────────

int TypeValidator::fixedValueSize(ColumnType type) const {
    switch (type) {
        case ColumnType::BOOLEAN: return 1;
        case ColumnType::BYTE:    return 1;
        case ColumnType::CHAR:    return 2;
        case ColumnType::INT:     return 4;
        case ColumnType::LONG:
        case ColumnType::DOUBLE:
        case ColumnType::REFERENCE: return 8;
        default: return 8;
    }
}

bool TypeValidator::isVariable(ColumnType type) const {
    return type == ColumnType::TEXT || type == ColumnType::BYTE_ARRAY;
}

// Read LE int32
static int32_t readLE32(const uint8_t* p) {
    int32_t v;
    std::memcpy(&v, p, 4);
    // On big-endian systems this would need byte-swapping; assume LE host.
    return v;
}

// Decode comparable INT value (XOR 0x80000000, big-endian)
static int32_t decodeInt(const uint8_t* enc) {
    uint32_t v = ((uint32_t)enc[0] << 24) | ((uint32_t)enc[1] << 16)
               | ((uint32_t)enc[2] << 8)  |  (uint32_t)enc[3];
    return static_cast<int32_t>(v ^ 0x80000000u);
}

// Decode comparable LONG value
static int64_t decodeLong(const uint8_t* enc) {
    uint64_t v = 0;
    for (int i = 0; i < 8; i++) v = (v << 8) | enc[i];
    return static_cast<int64_t>(v ^ 0x8000000000000000ULL);
}

// Decode comparable DOUBLE value
static double decodeDouble(const uint8_t* enc) {
    uint64_t bits = 0;
    for (int i = 0; i < 8; i++) bits = (bits << 8) | enc[i];
    if (bits & (1ULL << 63)) {
        bits ^= (1ULL << 63);
    } else {
        bits = ~bits;
    }
    double v;
    std::memcpy(&v, &bits, 8);
    return v;
}

// ─── value-level validation ────────────────────────────────────────────────────

std::vector<std::string> TypeValidator::validateValue(const uint8_t* valueBytes, size_t valueSize,
                                                       const ColumnDescriptor& desc) {
    std::vector<std::string> errors;
    switch (desc.type) {
        case ColumnType::INT: {
            if (valueSize < 4) break;
            int32_t v = decodeInt(valueBytes);
            if (v < desc.minNumValue) {
                errors.push_back("Value " + std::to_string(v) + " is below minValue=" + std::to_string(desc.minNumValue));
            }
            if (v > desc.maxNumValue) {
                errors.push_back("Value " + std::to_string(v) + " is above maxValue=" + std::to_string(desc.maxNumValue));
            }
            break;
        }
        case ColumnType::LONG: {
            if (valueSize < 8) break;
            int64_t v = decodeLong(valueBytes);
            if (v < static_cast<int64_t>(desc.minNumValue)) {
                errors.push_back("Value " + std::to_string(v) + " is below minValue");
            }
            if (v > static_cast<int64_t>(desc.maxNumValue)) {
                errors.push_back("Value " + std::to_string(v) + " is above maxValue");
            }
            break;
        }
        case ColumnType::DOUBLE: {
            if (valueSize < 8) break;
            double v = decodeDouble(valueBytes);
            if (v < desc.minNumValue) {
                errors.push_back("Value out of range (below minValue)");
            }
            if (v > desc.maxNumValue) {
                errors.push_back("Value out of range (above maxValue)");
            }
            break;
        }
        case ColumnType::TEXT: {
            std::string s(reinterpret_cast<const char*>(valueBytes), valueSize);
            if (desc.maxLength >= 0 && static_cast<int>(s.size()) > desc.maxLength) {
                errors.push_back("TEXT value length " + std::to_string(s.size())
                    + " exceeds maxLength=" + std::to_string(desc.maxLength));
            }
            break;
        }
        case ColumnType::BYTE_ARRAY: {
            if (desc.maxBytes >= 0 && static_cast<int>(valueSize) > desc.maxBytes) {
                errors.push_back("BYTE_ARRAY length " + std::to_string(valueSize)
                    + " exceeds maxBytes=" + std::to_string(desc.maxBytes));
            }
            break;
        }
        case ColumnType::REFERENCE: {
            if (valueSize < 8) break;
            int64_t ref = decodeLong(valueBytes);
            if (!desc.isValidReference(ref)) {
                errors.push_back("Invalid reference value: " + std::to_string(ref));
            }
            break;
        }
        default: break;
    }
    return errors;
}

// ─── fixed-row validation ──────────────────────────────────────────────────────

void TypeValidator::validateFixedRows(const uint8_t* data, size_t size,
                                       const ColumnDescriptor& desc,
                                       bool failFast,
                                       std::vector<ValidationError>& errors) {
    int entrySize = 1 + fixedValueSize(desc.type);
    size_t count = size / (size_t)entrySize;

    for (size_t i = 0; i < count; i++) {
        const uint8_t* entry = data + i * (size_t)entrySize;
        uint8_t flag = entry[0];
        uint8_t state = valueState(flag);
        if (state == FLAG_NO_VALUE) continue;
        if (state == FLAG_NULL) {
            if (!desc.nullable) {
                errors.push_back({(int64_t)i, desc.name,
                    "null not allowed in non-nullable column '" + desc.name + "'"});
                if (failFast) return;
            }
            continue;
        }
        if (state == FLAG_DEFAULT) continue; // DEFAULT defers to schema; no byte-level validation
        auto valErrors = validateValue(entry + 1, (size_t)fixedValueSize(desc.type), desc);
        for (auto& msg : valErrors) {
            errors.push_back({(int64_t)i, desc.name, msg});
            if (failFast) return;
        }
    }
}

// ─── variable-row validation ───────────────────────────────────────────────────

void TypeValidator::validateVariableRows(const uint8_t* data, size_t size,
                                          const ColumnDescriptor& desc,
                                          bool failFast,
                                          std::vector<ValidationError>& errors) {
    if (size < 4) return;
    int32_t n;
    std::memcpy(&n, data, 4);
    if (n < 0 || (size_t)n * 4 + 4 > size) return;

    int entriesBase = 4 + n * 4;
    for (int i = 0; i < n; i++) {
        int32_t entryOff;
        std::memcpy(&entryOff, data + 4 + i * 4, 4);
        size_t absOff = (size_t)entriesBase + (size_t)entryOff;
        if (absOff >= size) continue;
        uint8_t flag = data[absOff];
        uint8_t state = valueState(flag);
        if (state == FLAG_NO_VALUE) continue;
        if (state == FLAG_NULL) {
            if (!desc.nullable) {
                errors.push_back({(int64_t)i, desc.name,
                    "null not allowed in non-nullable column '" + desc.name + "'"});
                if (failFast) return;
            }
            continue;
        }
        if (state == FLAG_DEFAULT) continue; // DEFAULT: nothing to validate in data bytes
        if (absOff + 5 > size) continue;
        int32_t len;
        std::memcpy(&len, data + absOff + 1, 4);
        if (len < 0 || absOff + 5 + (size_t)len > size) continue;
        auto valErrors = validateValue(data + absOff + 5, (size_t)len, desc);
        for (auto& msg : valErrors) {
            errors.push_back({(int64_t)i, desc.name, msg});
            if (failFast) return;
        }
    }
}

// ─── public interface ──────────────────────────────────────────────────────────

ValidationReport TypeValidator::validateFragment(
    const uint8_t* data, size_t size,
    const ColumnDescriptor& descriptor,
    const uint8_t* baseData, size_t baseSize,
    bool failFast) {

    if (!data || size == 0) return ValidationReport::ok();

    std::vector<ValidationError> errors;
    if (isVariable(descriptor.type)) {
        validateVariableRows(data, size, descriptor, failFast, errors);
    } else {
        validateFixedRows(data, size, descriptor, failFast, errors);
    }

    if (errors.empty()) return ValidationReport::ok();
    return ValidationReport::fail(std::move(errors));
}

ValidationReport TypeValidator::validateReferences(
    const uint8_t* data, size_t size,
    const ColumnDescriptor& descriptor,
    FragmentStore& store,
    const std::string& basePath,
    const std::string& targetSnapshot) {

    if (!data || size == 0) return ValidationReport::ok();
    if (descriptor.type != ColumnType::REFERENCE) return ValidationReport::ok();

    std::vector<ValidationError> errors;
    int entrySize = 1 + 8;
    size_t count = size / (size_t)entrySize;

    for (size_t i = 0; i < count; i++) {
        const uint8_t* entry = data + i * (size_t)entrySize;
        if (valueState(entry[0]) != FLAG_HAS_VALUE) continue;
        int64_t ref = decodeLong(entry + 1);
        if (!descriptor.isValidReference(ref)) {
            errors.push_back({(int64_t)i, descriptor.name,
                "Invalid reference value: " + std::to_string(ref)});
        }
    }

    if (errors.empty()) return ValidationReport::ok();
    return ValidationReport::fail(std::move(errors));
}

} // namespace mdb
