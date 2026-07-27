cmake_minimum_required(VERSION 3.20)
project(mdb_native VERSION 1.0.0 LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# Find Java/JNI
find_package(Java REQUIRED)
find_package(JNI REQUIRED)

# Optional: find LZ4, fall back to bundled
find_package(PkgConfig QUIET)
if(PkgConfig_FOUND)
    pkg_check_modules(LZ4 QUIET liblz4)
    pkg_check_modules(ZSTD QUIET libzstd)
endif()

# Try find_package for LZ4
if(NOT LZ4_FOUND)
    find_library(LZ4_LIBRARIES NAMES lz4 liblz4)
    find_path(LZ4_INCLUDE_DIRS NAMES lz4.h)
    if(LZ4_LIBRARIES AND LZ4_INCLUDE_DIRS)
        set(LZ4_FOUND TRUE)
    endif()
endif()

if(NOT ZSTD_FOUND)
    find_library(ZSTD_LIBRARIES NAMES zstd libzstd)
    find_path(ZSTD_INCLUDE_DIRS NAMES zstd.h)
    if(ZSTD_LIBRARIES AND ZSTD_INCLUDE_DIRS)
        set(ZSTD_FOUND TRUE)
    endif()
endif()

# Sources shared between JNI library and IPC server
set(COMMON_SOURCES
    src/fragment_store.cpp
    src/fragment_cache.cpp
    src/compressor.cpp
    src/tx_manager.cpp
    src/type_validator.cpp
)

# ── JNI shared library ────────────────────────────────────────────────────────
add_library(mdb_jni SHARED
    ${COMMON_SOURCES}
    src/jni_bridge.cpp
)

target_include_directories(mdb_jni PRIVATE
    include
    ${JNI_INCLUDE_DIRS}
)

if(LZ4_FOUND)
    target_include_directories(mdb_jni PRIVATE ${LZ4_INCLUDE_DIRS})
    target_link_libraries(mdb_jni PRIVATE ${LZ4_LIBRARIES})
    target_compile_definitions(mdb_jni PRIVATE MDB_HAVE_LZ4)
endif()

if(ZSTD_FOUND)
    target_include_directories(mdb_jni PRIVATE ${ZSTD_INCLUDE_DIRS})
    target_link_libraries(mdb_jni PRIVATE ${ZSTD_LIBRARIES})
    target_compile_definitions(mdb_jni PRIVATE MDB_HAVE_ZSTD)
endif()

# ── IPC server binary ─────────────────────────────────────────────────────────
add_executable(mdb-server
    ${COMMON_SOURCES}
    src/shmem_server.cpp
    src/socket_server.cpp
    src/distributed_server.cpp
    src/main_server.cpp
)

target_include_directories(mdb-server PRIVATE include)

if(LZ4_FOUND)
    target_include_directories(mdb-server PRIVATE ${LZ4_INCLUDE_DIRS})
    target_link_libraries(mdb-server PRIVATE ${LZ4_LIBRARIES})
    target_compile_definitions(mdb-server PRIVATE MDB_HAVE_LZ4)
endif()

if(ZSTD_FOUND)
    target_include_directories(mdb-server PRIVATE ${ZSTD_INCLUDE_DIRS})
    target_link_libraries(mdb-server PRIVATE ${ZSTD_LIBRARIES})
    target_compile_definitions(mdb-server PRIVATE MDB_HAVE_ZSTD)
endif()

if(UNIX AND NOT APPLE)
    target_link_libraries(mdb-server PRIVATE rt)  # POSIX shared memory on Linux
endif()

# ── nlohmann/json (header-only, bundled at include/nlohmann/json.hpp) ─────────
# json.hpp is bundled in include/nlohmann/json.hpp (v3.11.3)

# ── GoogleTest (optional) ──────────────────────────────────────────────────────
include(FetchContent)
FetchContent_Declare(
    googletest
    URL https://github.com/google/googletest/archive/refs/tags/v1.14.0.tar.gz
    DOWNLOAD_EXTRACT_TIMESTAMP TRUE
)
FetchContent_MakeAvailable(googletest)

enable_testing()

add_executable(mdb_tests
    ${COMMON_SOURCES}
    src/distributed_server.cpp
    src/socket_server.cpp
    test/fragment_store_test.cpp
    test/compressor_test.cpp
    test/structured_fragment_test.cpp
    test/type_validation_test.cpp
    test/distributed_server_test.cpp
    test/distributed_server_2pc_test.cpp
    test/socket_server_distributed_stub_test.cpp
    test/tx_manager_temp_test.cpp
    test/fragment_flags_test.cpp
    test/partial_fragment_test.cpp
)

target_include_directories(mdb_tests PRIVATE include)
target_link_libraries(mdb_tests PRIVATE GTest::gtest_main)

if(LZ4_FOUND)
    target_include_directories(mdb_tests PRIVATE ${LZ4_INCLUDE_DIRS})
    target_link_libraries(mdb_tests PRIVATE ${LZ4_LIBRARIES})
    target_compile_definitions(mdb_tests PRIVATE MDB_HAVE_LZ4)
endif()

if(ZSTD_FOUND)
    target_include_directories(mdb_tests PRIVATE ${ZSTD_INCLUDE_DIRS})
    target_link_libraries(mdb_tests PRIVATE ${ZSTD_LIBRARIES})
    target_compile_definitions(mdb_tests PRIVATE MDB_HAVE_ZSTD)
endif()

include(GoogleTest)
gtest_discover_tests(mdb_tests)

message(STATUS "MDB native build config:")
message(STATUS "  LZ4  found: ${LZ4_FOUND}")
message(STATUS "  ZSTD found: ${ZSTD_FOUND}")
