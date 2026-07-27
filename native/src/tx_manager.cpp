#include "tx_manager.h"
#include "column_descriptor.h"
#include "type_validator.h"
#include "fragment_store.h"
#include "fragment_flags.h"
#include <fstream>
#include <iostream>
namespace fs = std::filesystem;

namespace mdb {

std::vector<TxManager::TxFragment>
TxManager::listTxFragments(const std::string& basePath,
                           const std::string& txSnapshot,
                           const std::string& targetSnapshot) {
    std::vector<TxFragment> result;
    fs::path txRoot = fs::path(basePath) / txSnapshot;
    if (!fs::exists(txRoot)) return result;
    for (auto& entry : fs::recursive_directory_iterator(txRoot)) {
        if (!entry.is_regular_file()) continue;
        auto rel = fs::relative(entry.path(), txRoot);
        auto relStr = rel.string();
        // Skip temporary namespace fragments — they are never committed to live
        if (relStr.size() >= 6 && (relStr.substr(0, 6) == "_temp/" || relStr.substr(0, 6) == "_temp\\")) {
            continue;
        }
        // Only process known fragment extensions
        auto ext = entry.path().extension().string();
        if (ext != ".frag" && ext != ".sfrag" && ext != ".pfrag") continue;

        // For .pfrag, the target is .sfrag (partial gets merged into full)
        fs::path targetRel = rel;
        if (ext == ".pfrag") {
            // Replace .pfrag extension with .sfrag for the target path
            fs::path stem = rel.parent_path() / rel.stem();
            targetRel = fs::path(stem.string() + ".sfrag");
        }
        fs::path targetPath = fs::path(basePath) / targetSnapshot / targetRel;

        // Canonical key: strip extension, use the logical path for conflict detection
        fs::path stemRel = rel.parent_path() / rel.stem();
        std::string key = stemRel.string();
        result.push_back({entry.path(), targetPath, key});
    }
    return result;
}

int TxManager::commitTx(const std::string& basePath,
                        const std::string& txSnapshot,
                        const std::string& targetSnapshot) {
    std::lock_guard<std::mutex> lk(mu_);

    auto fragments = listTxFragments(basePath, txSnapshot, targetSnapshot);
    if (fragments.empty()) return 0;  // nothing to commit

    // Extract startVersion from snapshot name: "_tx_<id>_v<startVersion>"
    int64_t startVersion = 0;
    auto vpos = txSnapshot.find("_v");
    if (vpos != std::string::npos) {
        try { startVersion = std::stoll(txSnapshot.substr(vpos + 2)); }
        catch (...) {}
    }

    // Check conflicts
    for (auto& f : fragments) {
        auto it = fragmentVersions_.find(f.canonicalKey);
        if (it != fragmentVersions_.end() && it->second > startVersion) {
            return -1;  // conflict
        }
    }

    // Type validation: for each .sfrag file, check schema (skip .pfrag — they'll be merged)
    TypeValidator typeVal;
    for (auto& f : fragments) {
        if (f.txPath.extension() != ".sfrag") continue;
        // Parse path to extract ns/table/column from: basePath/txSnap/ns/table/col/fragId.sfrag
        // rel = ns/table/col/fragId.sfrag
        fs::path rel = fs::relative(f.txPath, fs::path(basePath) / txSnapshot);
        if (rel.has_parent_path() && std::distance(rel.begin(), rel.end()) >= 4) {
            auto it2 = rel.begin();
            std::string ns    = it2++->string();
            std::string tbl   = it2++->string();
            std::string col   = it2++->string();

            TableDescriptor td;
            if (TableDescriptor::tryLoad(basePath, txSnapshot, ns, tbl, td)) {
                const ColumnDescriptor* cd = td.column(col);
                if (cd) {
                    // Read file data
                    std::ifstream file(f.txPath, std::ios::binary);
                    if (file.is_open()) {
                        std::vector<uint8_t> raw(
                            (std::istreambuf_iterator<char>(file)),
                            std::istreambuf_iterator<char>());
                        // Find data portion after structured header
                        const uint8_t* data = raw.data();
                        size_t size = raw.size();
                        // Skip structured header if present
                        if (size >= 12) {
                            uint64_t magic; std::memcpy(&magic, data, 8);
                            static constexpr uint64_t STRUCT_MAGIC = 0x4642445F42444D53ULL;
                            if (magic == STRUCT_MAGIC) {
                                uint32_t hdrSize; std::memcpy(&hdrSize, data + 8, 4);
                                size_t hdrEnd = 12 + hdrSize;
                                if (hdrEnd <= size) {
                                    data = data + hdrEnd;
                                    size = size - hdrEnd;
                                }
                            }
                        }
                        auto report = typeVal.validateFragment(data, size, *cd, nullptr, 0, false);
                        if (!report.passed) {
                            return -3; // type validation failure
                        }
                    }
                }
            }
        }
    }

    // Merge
    int64_t commitVer = globalVersion_.fetch_add(1) + 1;
    for (auto& f : fragments) {
        try {
            fs::create_directories(f.targetPath.parent_path());
            if (f.txPath.extension() == ".pfrag") {
                // Partial fragment: merge into existing full fragment at targetPath
                std::ifstream txFile(f.txPath, std::ios::binary);
                if (!txFile) { return -2; }
                std::vector<uint8_t> pfragData(
                    (std::istreambuf_iterator<char>(txFile)),
                    std::istreambuf_iterator<char>());

                PartialFragmentHeader ph;
                size_t dataOffset = 0;
                if (!parsePartialHeader(pfragData.data(), pfragData.size(), ph, dataOffset)) {
                    std::cerr << "[tx] invalid pfrag: " << f.txPath << "\n";
                    return -2;
                }
                const uint8_t* partialColData = pfragData.data() + dataOffset;
                size_t partialColLen = pfragData.size() > dataOffset ? pfragData.size() - dataOffset : 0;

                // Load existing full fragment at target
                std::vector<uint8_t> existingFull;
                if (fs::exists(f.targetPath)) {
                    std::ifstream ef(f.targetPath, std::ios::binary);
                    existingFull.assign(
                        (std::istreambuf_iterator<char>(ef)),
                        std::istreambuf_iterator<char>());
                }

                // Strip existing sfrag header for col data
                std::vector<uint8_t> existingColData;
                size_t existingColOffset = 0;
                if (existingFull.size() >= 12) {
                    uint64_t magic; std::memcpy(&magic, existingFull.data(), 8);
                    static constexpr uint64_t STRUCT_MAGIC = 0x4642445F42444D53ULL;
                    if (magic == STRUCT_MAGIC) {
                        uint32_t hdrSize; std::memcpy(&hdrSize, existingFull.data() + 8, 4);
                        existingColOffset = 12 + hdrSize;
                    }
                }
                if (existingColOffset < existingFull.size()) {
                    existingColData.assign(existingFull.begin() + existingColOffset, existingFull.end());
                }

                ColumnDescriptor cd; cd.type = ColumnType::LONG;
                auto mergedColData = mergePartialIntoFull(ph, partialColData, partialColLen,
                                                          existingColData, cd);

                // Rebuild .sfrag
                std::vector<uint8_t> toWrite;
                if (existingColOffset > 0) {
                    toWrite.resize(existingColOffset + mergedColData.size());
                    std::memcpy(toWrite.data(), existingFull.data(), existingColOffset);
                    std::memcpy(toWrite.data() + existingColOffset,
                                mergedColData.data(), mergedColData.size());
                } else {
                    constexpr uint32_t kHdrSize = 72;
                    toWrite.resize(12 + kHdrSize + mergedColData.size(), 0);
                    uint64_t magic = 0x4642445F42444D53ULL;
                    std::memcpy(toWrite.data(), &magic, 8);
                    uint32_t hs = kHdrSize;
                    std::memcpy(toWrite.data() + 8, &hs, 4);
                    int32_t state = ph.state;
                    std::memcpy(toWrite.data() + 12 + 48, &state, 4);
                    std::memcpy(toWrite.data() + 64, &ph.lastChangeMs, 8);
                    std::memcpy(toWrite.data() + 12 + kHdrSize,
                                mergedColData.data(), mergedColData.size());
                }

                std::string tmpPath = f.targetPath.string() + ".tmp";
                std::ofstream out(tmpPath, std::ios::binary | std::ios::trunc);
                if (!out) { return -2; }
                out.write(reinterpret_cast<const char*>(toWrite.data()),
                          static_cast<std::streamsize>(toWrite.size()));
                out.close();
                std::error_code ec2;
                fs::rename(tmpPath, f.targetPath, ec2);
                if (ec2) { return -2; }
            } else {
                fs::copy_file(f.txPath, f.targetPath,
                              fs::copy_options::overwrite_existing);
            }
            fragmentVersions_[f.canonicalKey] = commitVer;
        } catch (const std::exception& e) {
            std::cerr << "[tx] copy error: " << e.what() << "\n";
            return -2;
        }
    }

    // Cleanup tx snapshot (inline to avoid re-locking)
    fs::path txRoot = fs::path(basePath) / txSnapshot;
    try { fs::remove_all(txRoot); } catch (...) {}

    return 0;
}

void TxManager::rollbackTx(const std::string& basePath,
                           const std::string& txSnapshot) {
    std::lock_guard<std::mutex> lk(mu_);
    fs::path txRoot = fs::path(basePath) / txSnapshot;
    try { fs::remove_all(txRoot); } catch (...) {}
}

} // namespace mdb
