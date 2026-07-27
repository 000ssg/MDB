#include <gtest/gtest.h>
#include "distributed_server.h"
#include "fragment_store.h"
#include <sys/socket.h>
#include <netinet/in.h>
#include <arpa/inet.h>
#include <unistd.h>
#include <filesystem>
#include <fstream>
#include <cstring>
#include <memory>

namespace fs = std::filesystem;

// Command IDs
static constexpr int CMD_PUSH_DELTA         = 20;
static constexpr int CMD_COMMIT_DISTRIBUTED = 21;
static constexpr int CMD_NODE_READY         = 26;
static constexpr int CMD_SYNC_SNAPSHOT      = 27;
static constexpr int CMD_HEARTBEAT          = 28;

// Wire helpers
static bool writeAll(int fd, const void* buf, size_t n) {
    size_t done = 0;
    while (done < n) {
        ssize_t w = ::send(fd, static_cast<const char*>(buf)+done, n-done, 0);
        if (w <= 0) return false;
        done += w;
    }
    return true;
}

static bool readAll(int fd, void* buf, size_t n) {
    size_t done = 0;
    while (done < n) {
        ssize_t r = ::recv(fd, static_cast<char*>(buf)+done, n-done, 0);
        if (r <= 0) return false;
        done += r;
    }
    return true;
}

static void writeBE32(uint8_t* p, int32_t v) {
    auto u = static_cast<uint32_t>(v);
    p[0]=(u>>24)&0xFF; p[1]=(u>>16)&0xFF; p[2]=(u>>8)&0xFF; p[3]=u&0xFF;
}

static int32_t readBE32(const uint8_t* p) {
    return static_cast<int32_t>(
        (static_cast<uint32_t>(p[0])<<24) | (static_cast<uint32_t>(p[1])<<16) |
        (static_cast<uint32_t>(p[2])<<8)  |  static_cast<uint32_t>(p[3]));
}

static bool writeFrame(int fd, int cmd, const std::string& json) {
    uint8_t hdr[8];
    writeBE32(hdr,   static_cast<int32_t>(cmd));
    writeBE32(hdr+4, static_cast<int32_t>(json.size()));
    return writeAll(fd, hdr, 8) && (json.empty() || writeAll(fd, json.data(), json.size()));
}

static bool readFrame(int fd, int& cmd, std::string& json) {
    uint8_t hdr[8];
    if (!readAll(fd, hdr, 8)) return false;
    cmd = static_cast<int>(readBE32(hdr));
    int32_t len = readBE32(hdr + 4);
    if (len < 0 || len > 4*1024*1024) return false;
    json.resize(len);
    return len == 0 || readAll(fd, json.data(), len);
}

// Write delta frame: [4 BE: count] {[4 BE: metaLen][meta][4 BE: dataLen][data]}*
static bool writeDelta(int fd, const std::vector<std::pair<std::string,std::vector<uint8_t>>>& frags) {
    uint8_t buf4[4];
    writeBE32(buf4, static_cast<int32_t>(frags.size()));
    if (!writeAll(fd, buf4, 4)) return false;
    for (auto& [meta, data] : frags) {
        writeBE32(buf4, static_cast<int32_t>(meta.size()));
        if (!writeAll(fd, buf4, 4)) return false;
        if (!meta.empty() && !writeAll(fd, meta.data(), meta.size())) return false;
        writeBE32(buf4, static_cast<int32_t>(data.size()));
        if (!writeAll(fd, buf4, 4)) return false;
        if (!data.empty() && !writeAll(fd, data.data(), data.size())) return false;
    }
    return true;
}

static int connectTo(int port) {
    int fd = ::socket(AF_INET, SOCK_STREAM, 0);
    if (fd < 0) return -1;
    struct timeval tv{5, 0};
    ::setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof(tv));
    struct sockaddr_in addr{};
    addr.sin_family = AF_INET;
    addr.sin_addr.s_addr = ::inet_addr("127.0.0.1");
    addr.sin_port = htons(static_cast<uint16_t>(port));
    if (::connect(fd, reinterpret_cast<struct sockaddr*>(&addr), sizeof(addr)) < 0) {
        ::close(fd); return -1;
    }
    return fd;
}

class DistributedServerTest : public ::testing::Test {
protected:
    fs::path tmpDir;
    std::unique_ptr<mdb::DistributedServer> server;

    void SetUp() override {
        tmpDir = fs::temp_directory_path() / ("mdb_dstest_" + std::to_string(::getpid()) + "_" + std::to_string(rand()));
        fs::create_directories(tmpDir);
        auto store = std::make_shared<mdb::FileFragmentStore>(tmpDir.string());
        server = std::make_unique<mdb::DistributedServer>(tmpDir.string(), 0, store);
        ASSERT_EQ(0, server->start());
        // Give server a moment to bind
        usleep(10000);
    }

    void TearDown() override {
        server->stop();
        fs::remove_all(tmpDir);
    }
};

// ── 1. Handshake: NODE_READY → SYNC_SNAPSHOT ─────────────────────────────────

TEST_F(DistributedServerTest, test_handshake) {
    int fd = connectTo(server->boundPort());
    ASSERT_GE(fd, 0);

    bool ok = writeFrame(fd, CMD_NODE_READY,
        R"({"nodeId":"node1","localSnapshot":"_live"})");
    ASSERT_TRUE(ok);

    int cmd; std::string json;
    ASSERT_TRUE(readFrame(fd, cmd, json));
    EXPECT_EQ(cmd, CMD_SYNC_SNAPSHOT);
    EXPECT_NE(json.find("currentSnapshot"), std::string::npos);
    EXPECT_NE(json.find("_live"), std::string::npos);

    ::close(fd);
}

// ── 2. Push delta with 0 fragments → success ─────────────────────────────────

TEST_F(DistributedServerTest, test_push_delta_empty) {
    int fd = connectTo(server->boundPort());
    ASSERT_GE(fd, 0);

    bool ok = writeFrame(fd, CMD_PUSH_DELTA,
        R"({"nodeId":"node1","targetSnapshot":"_live"})");
    ASSERT_TRUE(ok);

    // Write 0-fragment delta
    uint8_t buf4[4]; writeBE32(buf4, 0);
    ASSERT_TRUE(writeAll(fd, buf4, 4));

    int cmd; std::string json;
    ASSERT_TRUE(readFrame(fd, cmd, json));
    EXPECT_EQ(cmd, CMD_COMMIT_DISTRIBUTED);
    EXPECT_NE(json.find("\"success\":true"), std::string::npos);

    ::close(fd);
}

// ── 3. _temp fragment is skipped, public fragment lands on disk ───────────────

TEST_F(DistributedServerTest, test_push_delta_skips_temp) {
    int fd = connectTo(server->boundPort());
    ASSERT_GE(fd, 0);

    std::string header = R"({"nodeId":"node1","targetSnapshot":"_live"})";
    ASSERT_TRUE(writeFrame(fd, CMD_PUSH_DELTA, header));

    std::string metaPublic = R"({"snapshot":"_live","ns":"public","table":"t","col":"v","id":1,"sfrag":false})";
    std::string metaTemp   = R"({"snapshot":"_live","ns":"_temp","table":"scratch","col":"v","id":2,"sfrag":false})";
    std::vector<uint8_t> data1{1,2,3};
    std::vector<uint8_t> data2{9,8,7};

    std::vector<std::pair<std::string,std::vector<uint8_t>>> frags = {
        {metaPublic, data1},
        {metaTemp,   data2},
    };
    ASSERT_TRUE(writeDelta(fd, frags));

    int cmd; std::string json;
    ASSERT_TRUE(readFrame(fd, cmd, json));
    EXPECT_EQ(cmd, CMD_COMMIT_DISTRIBUTED);
    EXPECT_NE(json.find("\"success\":true"), std::string::npos);

    // public fragment should be in _live
    EXPECT_TRUE(fs::exists(tmpDir / "_live" / "public" / "t" / "v" / "1.frag"));
    // _temp fragment should NOT be in _live
    EXPECT_FALSE(fs::exists(tmpDir / "_live" / "_temp" / "scratch" / "v" / "2.frag"));

    ::close(fd);
}

// ── 4. Heartbeat echo ─────────────────────────────────────────────────────────

TEST_F(DistributedServerTest, test_heartbeat) {
    int fd = connectTo(server->boundPort());
    ASSERT_GE(fd, 0);

    ASSERT_TRUE(writeFrame(fd, CMD_HEARTBEAT, R"({"nodeId":"node1"})"));

    int cmd; std::string json;
    ASSERT_TRUE(readFrame(fd, cmd, json));
    EXPECT_EQ(cmd, CMD_HEARTBEAT);

    ::close(fd);
}
