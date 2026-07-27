#include <gtest/gtest.h>
#include "socket_server.h"
#include "shmem_layout.h"
#include "mdb_types.h"
#include <sys/socket.h>
#include <netinet/in.h>
#include <arpa/inet.h>
#include <unistd.h>
#include <filesystem>
#include <cstring>
#include <memory>

namespace fs = std::filesystem;
using namespace mdb::shmem;

// Helper: write int32 LE into a buffer at offset
static void writeI32(uint8_t* buf, size_t off, int32_t v) {
    std::memcpy(buf + off, &v, 4);
}

// Helper: read int32 LE from a buffer at offset
static int32_t readI32(const uint8_t* buf, size_t off) {
    int32_t v; std::memcpy(&v, buf + off, 4); return v;
}

static bool writeAllSock(int fd, const void* buf, size_t n) {
    size_t done = 0;
    while (done < n) {
        ssize_t w = ::send(fd, static_cast<const char*>(buf)+done, n-done, 0);
        if (w <= 0) return false;
        done += w;
    }
    return true;
}

static bool readAllSock(int fd, void* buf, size_t n) {
    size_t done = 0;
    while (done < n) {
        ssize_t r = ::recv(fd, static_cast<char*>(buf)+done, n-done, 0);
        if (r <= 0) return false;
        done += r;
    }
    return true;
}

class SocketServerDistStubTest : public ::testing::Test {
protected:
    fs::path tmpDir;
    std::unique_ptr<mdb::SocketServer> server;

    void SetUp() override {
        tmpDir = fs::temp_directory_path() / ("mdb_sockdist_" + std::to_string(::getpid())
                                              + "_" + std::to_string(rand()));
        fs::create_directories(tmpDir);

        mdb::SocketServer::Config cfg;
        cfg.basePath  = tmpDir.string();
        cfg.tcpPort   = 0;   // OS-assigned
        cfg.udpPort   = -1;  // disabled

        server = std::make_unique<mdb::SocketServer>(std::move(cfg));
        ASSERT_EQ(0, server->start());
        usleep(10000);
    }

    void TearDown() override {
        server->stop();
        fs::remove_all(tmpDir);
    }

    int connectToServer() {
        int fd = ::socket(AF_INET, SOCK_STREAM, 0);
        if (fd < 0) return -1;
        struct timeval tv{5, 0};
        ::setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof(tv));
        struct sockaddr_in addr{};
        addr.sin_family = AF_INET;
        addr.sin_addr.s_addr = ::inet_addr("127.0.0.1");
        addr.sin_port = htons(static_cast<uint16_t>(server->boundTcpPort()));
        if (::connect(fd, reinterpret_cast<struct sockaddr*>(&addr), sizeof(addr)) < 0) {
            ::close(fd); return -1;
        }
        return fd;
    }

    // Send a minimal request header with the given command code and read back the response header.
    // Returns the error code from the response.
    int sendDistributedCmd(int rawCmdCode) {
        int fd = connectToServer();
        if (fd < 0) return -9999;

        // Build minimal SLOT_SIZE request header
        uint8_t reqHdr[SLOT_SIZE] = {};
        writeI32(reqHdr, SLOT_COMMAND_TYPE, rawCmdCode);
        // SLOT_DATA_SIZE = 0 (no payload)

        writeAllSock(fd, reqHdr, SLOT_SIZE);

        uint8_t respHdr[SLOT_SIZE] = {};
        bool ok = readAllSock(fd, respHdr, SLOT_SIZE);
        ::close(fd);

        if (!ok) return -9999;
        return readI32(respHdr, SLOT_ERROR_CODE);
    }
};

// ── Distributed commands must return error code 99 on the TCP port ───────────

TEST_F(SocketServerDistStubTest, test_distributed_cmd_on_tcp_port_returns_99) {
    // CMD_NODE_READY = 26
    int errCode = sendDistributedCmd(mdb::CMD_NODE_READY);
    EXPECT_EQ(99, errCode)
        << "CMD_NODE_READY(26) sent to SocketServer TCP port should return error code 99";
}

TEST_F(SocketServerDistStubTest, test_push_delta_on_tcp_port_returns_99) {
    int errCode = sendDistributedCmd(mdb::CMD_PUSH_DELTA);
    EXPECT_EQ(99, errCode)
        << "CMD_PUSH_DELTA(20) sent to SocketServer TCP port should return error code 99";
}

TEST_F(SocketServerDistStubTest, test_prepare_tx_on_tcp_port_returns_99) {
    int errCode = sendDistributedCmd(mdb::CMD_PREPARE_TX);
    EXPECT_EQ(99, errCode)
        << "CMD_PREPARE_TX(22) sent to SocketServer TCP port should return error code 99";
}

TEST_F(SocketServerDistStubTest, test_commit_prepared_on_tcp_port_returns_99) {
    int errCode = sendDistributedCmd(mdb::CMD_COMMIT_PREPARED);
    EXPECT_EQ(99, errCode)
        << "CMD_COMMIT_PREPARED(23) sent to SocketServer TCP port should return error code 99";
}

TEST_F(SocketServerDistStubTest, test_sync_notify_on_tcp_port_returns_99) {
    int errCode = sendDistributedCmd(mdb::CMD_SYNC_NOTIFY);
    EXPECT_EQ(99, errCode)
        << "CMD_SYNC_NOTIFY(29) sent to SocketServer TCP port should return error code 99";
}
