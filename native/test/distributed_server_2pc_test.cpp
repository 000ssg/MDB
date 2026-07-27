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
#include <thread>
#include <chrono>

namespace fs = std::filesystem;

// Command IDs
static constexpr int CMD_PREPARE_TX         = 22;
static constexpr int CMD_COMMIT_PREPARED    = 23;
static constexpr int CMD_ABORT_PREPARED     = 24;
static constexpr int CMD_VACUUM_NOTIFY      = 25;
static constexpr int CMD_SYNC_NOTIFY        = 29;

// Wire helpers (duplicated from distributed_server_test.cpp for clarity)
static bool writeAll2pc(int fd, const void* buf, size_t n) {
    size_t done = 0;
    while (done < n) {
        ssize_t w = ::send(fd, static_cast<const char*>(buf)+done, n-done, 0);
        if (w <= 0) return false;
        done += w;
    }
    return true;
}

static bool readAll2pc(int fd, void* buf, size_t n) {
    size_t done = 0;
    while (done < n) {
        ssize_t r = ::recv(fd, static_cast<char*>(buf)+done, n-done, 0);
        if (r <= 0) return false;
        done += r;
    }
    return true;
}

static void writeBE32_2pc(uint8_t* p, int32_t v) {
    auto u = static_cast<uint32_t>(v);
    p[0]=(u>>24)&0xFF; p[1]=(u>>16)&0xFF; p[2]=(u>>8)&0xFF; p[3]=u&0xFF;
}

static int32_t readBE32_2pc(const uint8_t* p) {
    return static_cast<int32_t>(
        (static_cast<uint32_t>(p[0])<<24) | (static_cast<uint32_t>(p[1])<<16) |
        (static_cast<uint32_t>(p[2])<<8)  |  static_cast<uint32_t>(p[3]));
}

static bool writeFrame2pc(int fd, int cmd, const std::string& json) {
    uint8_t hdr[8];
    writeBE32_2pc(hdr,   static_cast<int32_t>(cmd));
    writeBE32_2pc(hdr+4, static_cast<int32_t>(json.size()));
    return writeAll2pc(fd, hdr, 8) && (json.empty() || writeAll2pc(fd, json.data(), json.size()));
}

static bool readFrame2pc(int fd, int& cmd, std::string& json) {
    uint8_t hdr[8];
    if (!readAll2pc(fd, hdr, 8)) return false;
    cmd = static_cast<int>(readBE32_2pc(hdr));
    int32_t len = readBE32_2pc(hdr + 4);
    if (len < 0 || len > 4*1024*1024) return false;
    json.resize(len);
    return len == 0 || readAll2pc(fd, json.data(), len);
}

static int connectTo2pc(int port) {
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

class DistributedServer2pcTest : public ::testing::Test {
protected:
    fs::path tmpDir;
    std::unique_ptr<mdb::DistributedServer> server;

    void SetUp() override {
        tmpDir = fs::temp_directory_path() / ("mdb_2pc_" + std::to_string(::getpid())
                                              + "_" + std::to_string(rand()));
        fs::create_directories(tmpDir);
        auto store = std::make_shared<mdb::FileFragmentStore>(tmpDir.string());
        server = std::make_unique<mdb::DistributedServer>(tmpDir.string(), 0, store);
        ASSERT_EQ(0, server->start());
        usleep(10000);
    }

    void TearDown() override {
        server->stop();
        fs::remove_all(tmpDir);
    }

    // Create a minimal tx snapshot directory with one fragment file
    std::string createTxSnapshot(const std::string& name) {
        fs::path txDir = tmpDir / name;
        fs::create_directories(txDir / "myns" / "mytable" / "mycol");
        std::ofstream f(txDir / "myns" / "mytable" / "mycol" / "0.frag", std::ios::binary);
        f << "FRAGDATA";
        return name;
    }
};

// ── 1. Prepare TX — success ───────────────────────────────────────────────────

TEST_F(DistributedServer2pcTest, test_prepare_tx) {
    std::string txSnap = createTxSnapshot("_tx_prepare_test");

    int fd = connectTo2pc(server->boundPort());
    ASSERT_GE(fd, 0);

    std::string req = R"({"txSnapshot":")" + txSnap + R"(","targetSnapshot":"_live"})";
    ASSERT_TRUE(writeFrame2pc(fd, CMD_PREPARE_TX, req));

    int cmd; std::string json;
    ASSERT_TRUE(readFrame2pc(fd, cmd, json));
    EXPECT_EQ(cmd, CMD_PREPARE_TX);
    EXPECT_NE(json.find("\"prepared\":true"), std::string::npos) << "Response: " << json;

    ::close(fd);
}

// ── 2. Commit prepared TX ─────────────────────────────────────────────────────

TEST_F(DistributedServer2pcTest, test_commit_prepared) {
    std::string txSnap = createTxSnapshot("_tx_commit_test");

    int fd = connectTo2pc(server->boundPort());
    ASSERT_GE(fd, 0);

    // First prepare
    std::string req = R"({"txSnapshot":")" + txSnap + R"(","targetSnapshot":"_live"})";
    ASSERT_TRUE(writeFrame2pc(fd, CMD_PREPARE_TX, req));
    int cmd; std::string json;
    ASSERT_TRUE(readFrame2pc(fd, cmd, json));
    EXPECT_EQ(cmd, CMD_PREPARE_TX);
    ASSERT_NE(json.find("\"prepared\":true"), std::string::npos) << "Prepare failed: " << json;

    // Then commit
    std::string commitReq = R"({"txSnapshot":")" + txSnap + R"(","targetSnapshot":"_live"})";
    ASSERT_TRUE(writeFrame2pc(fd, CMD_COMMIT_PREPARED, commitReq));
    ASSERT_TRUE(readFrame2pc(fd, cmd, json));
    EXPECT_EQ(cmd, CMD_COMMIT_PREPARED);
    EXPECT_NE(json.find("\"committed\":true"), std::string::npos) << "Response: " << json;

    ::close(fd);
}

// ── 3. Abort prepared TX ──────────────────────────────────────────────────────

TEST_F(DistributedServer2pcTest, test_abort_prepared) {
    std::string txSnap = createTxSnapshot("_tx_abort_test");

    int fd = connectTo2pc(server->boundPort());
    ASSERT_GE(fd, 0);

    // Prepare
    std::string req = R"({"txSnapshot":")" + txSnap + R"(","targetSnapshot":"_live"})";
    ASSERT_TRUE(writeFrame2pc(fd, CMD_PREPARE_TX, req));
    int cmd; std::string json;
    ASSERT_TRUE(readFrame2pc(fd, cmd, json));
    ASSERT_NE(json.find("\"prepared\":true"), std::string::npos) << "Prepare failed: " << json;

    // Abort
    std::string abortReq = R"({"txSnapshot":")" + txSnap + R"("})";
    ASSERT_TRUE(writeFrame2pc(fd, CMD_ABORT_PREPARED, abortReq));
    ASSERT_TRUE(readFrame2pc(fd, cmd, json));
    EXPECT_EQ(cmd, CMD_ABORT_PREPARED);
    EXPECT_NE(json.find("\"aborted\":true"), std::string::npos) << "Response: " << json;

    // The tx directory should be removed after rollback
    fs::path txDir = tmpDir / txSnap;
    EXPECT_FALSE(fs::exists(txDir)) << "TX dir should be removed after abort";

    ::close(fd);
}

// ── 4. Commit without prepare returns error ───────────────────────────────────

TEST_F(DistributedServer2pcTest, test_commit_without_prepare_returns_error) {
    int fd = connectTo2pc(server->boundPort());
    ASSERT_GE(fd, 0);

    // Send commit for a tx that was never prepared
    std::string req = R"({"txSnapshot":"_tx_never_prepared","targetSnapshot":"_live"})";
    ASSERT_TRUE(writeFrame2pc(fd, CMD_COMMIT_PREPARED, req));

    int cmd; std::string json;
    ASSERT_TRUE(readFrame2pc(fd, cmd, json));
    EXPECT_EQ(cmd, CMD_COMMIT_PREPARED);
    EXPECT_NE(json.find("\"committed\":false"), std::string::npos) << "Response: " << json;
    EXPECT_NE(json.find("not prepared"), std::string::npos) << "Response: " << json;

    ::close(fd);
}

// ── 5. CMD_SYNC_NOTIFY broadcast ─────────────────────────────────────────────

TEST_F(DistributedServer2pcTest, test_sync_notify_broadcast) {
    int fd1 = connectTo2pc(server->boundPort());
    ASSERT_GE(fd1, 0);
    int fd2 = connectTo2pc(server->boundPort());
    ASSERT_GE(fd2, 0);

    // Give server time to register both clients
    usleep(20000);

    // Set a short receive timeout on fd2 so we don't block forever if broadcast is missing
    struct timeval tv{2, 0};
    ::setsockopt(fd2, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof(tv));

    // fd1 sends CMD_SYNC_NOTIFY
    ASSERT_TRUE(writeFrame2pc(fd1, CMD_SYNC_NOTIFY, R"({"snapshot":"_live"})"));

    // fd1 should get {} ack
    int cmd; std::string json;
    ASSERT_TRUE(readFrame2pc(fd1, cmd, json));
    EXPECT_EQ(cmd, CMD_SYNC_NOTIFY);

    // fd2 should receive the broadcast
    ASSERT_TRUE(readFrame2pc(fd2, cmd, json));
    EXPECT_EQ(cmd, CMD_SYNC_NOTIFY);
    EXPECT_NE(json.find("_live"), std::string::npos) << "Broadcast payload: " << json;

    ::close(fd1);
    ::close(fd2);
}

// ── 6. VACUUM_NOTIFY is a no-op ───────────────────────────────────────────────

TEST_F(DistributedServer2pcTest, test_vacuum_notify_noop) {
    int fd = connectTo2pc(server->boundPort());
    ASSERT_GE(fd, 0);

    std::string req = R"({"snapshot":"_live","ns":"myns","table":"mytable"})";
    ASSERT_TRUE(writeFrame2pc(fd, CMD_VACUUM_NOTIFY, req));

    int cmd; std::string json;
    ASSERT_TRUE(readFrame2pc(fd, cmd, json));
    EXPECT_EQ(cmd, CMD_VACUUM_NOTIFY);
    // Response must be {} (empty JSON object)
    EXPECT_NE(json.find("{}"), std::string::npos) << "Response: " << json;

    ::close(fd);
}
