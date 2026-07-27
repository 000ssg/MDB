#pragma once
#include "column_descriptor.h"
#include "fragment_store.h"
#include <string>
#include <vector>
#include <cstdint>

namespace mdb {

struct ValidationError {
    int64_t     rowIndex;
    std::string columnName;
    std::string message;
};

struct ValidationReport {
    bool                         passed;
    std::vector<ValidationError> errors;

    static ValidationReport ok()      { return {true,  {}}; }
    static ValidationReport fail(std::vector<ValidationError> errs) { return {false, std::move(errs)}; }
};

/**
 * Validates typed fragment data against ColumnDescriptor constraints.
 * Used in TxManager::commitTx before merging fragments.
 */
class TypeValidator {
public:
    /**
     * Validate all values in a fragment's data bytes.
     *
     * @param data       raw fragment data bytes (typed layout)
     * @param size       byte count
     * @param descriptor column descriptor
     * @param baseData   base snapshot fragment data (for deleted-row check); may be null
     * @param baseSize   byte count of baseData
     * @param failFast   stop at first error
     */
    ValidationReport validateFragment(
        const uint8_t* data, size_t size,
        const ColumnDescriptor& descriptor,
        const uint8_t* baseData, size_t baseSize,
        bool failFast = true);

    /**
     * Validate reference integrity.
     * For each non-null REFERENCE value, check that the referenced fragment exists.
     */
    ValidationReport validateReferences(
        const uint8_t* data, size_t size,
        const ColumnDescriptor& descriptor,
        FragmentStore& store,
        const std::string& basePath,
        const std::string& targetSnapshot);

private:
    int fixedValueSize(ColumnType type) const;
    bool isVariable(ColumnType type) const;
    void validateFixedRows(const uint8_t* data, size_t size,
                            const ColumnDescriptor& desc,
                            bool failFast,
                            std::vector<ValidationError>& errors);
    void validateVariableRows(const uint8_t* data, size_t size,
                               const ColumnDescriptor& desc,
                               bool failFast,
                               std::vector<ValidationError>& errors);
    std::vector<std::string> validateValue(const uint8_t* valueBytes, size_t valueSize,
                                            const ColumnDescriptor& desc);
};

} // namespace mdb
