#include "harness.hpp"
#include "config/companion_protocol.hpp"
#include "utils/io_utils.hpp"

#include <cstdint>
#include <cstring>
#include <string>
#include <sys/socket.h>
#include <unistd.h>

using namespace arirang;

namespace {

// A connected AF_UNIX socket pair, the same transport Zygisk uses for the
// companion. Writing the frame on one end and reading it on the other exercises
// the real read_exact/write_exact path rather than an in-memory fake.
struct SocketPair {
    int reader = -1;
    int writer = -1;

    SocketPair() {
        int fds[2] = {-1, -1};
        if (socketpair(AF_UNIX, SOCK_STREAM, 0, fds) != 0) return;
        reader = fds[0];
        writer = fds[1];
    }

    ~SocketPair() {
        if (reader >= 0) close(reader);
        if (writer >= 0) close(writer);
    }

    SocketPair(const SocketPair &) = delete;
    SocketPair &operator=(const SocketPair &) = delete;

    bool valid() const { return reader >= 0 && writer >= 0; }
};

} // namespace

ARIRANG_TEST(companion_frame_round_trips) {
    SocketPair pair;
    ASSERT_TRUE(pair.valid());

    const std::string payload = R"({"enabled":true,"timeZoneGlobal":"Asia/Shanghai"})";
    ASSERT_TRUE(companion::write_frame(pair.writer, payload));
    shutdown(pair.writer, SHUT_WR);

    std::string received;
    ASSERT_TRUE(companion::read_frame(pair.reader, 65536, &received));
    EXPECT_EQ(received, payload);
}

ARIRANG_TEST(companion_frame_zero_length_is_a_valid_no_config_answer) {
    SocketPair pair;
    ASSERT_TRUE(pair.valid());

    ASSERT_TRUE(companion::write_frame(pair.writer, ""));
    shutdown(pair.writer, SHUT_WR);

    std::string received = "stale";
    ASSERT_TRUE(companion::read_frame(pair.reader, 65536, &received));
    // A zero-length frame is the protocol's "no config": the caller falls back
    // to defaults instead of waiting for more bytes.
    EXPECT_EQ(received, std::string(""));
}

ARIRANG_TEST(companion_frame_rejects_an_oversized_declaration) {
    SocketPair pair;
    ASSERT_TRUE(pair.valid());

    const uint32_t declared = 65537;
    ASSERT_TRUE(write_exact(pair.writer, &declared, sizeof(declared)));
    shutdown(pair.writer, SHUT_WR);

    std::string received;
    // The declared size is checked before any allocation, so a hostile peer
    // cannot ask the hooked process to reserve an arbitrary buffer.
    EXPECT_FALSE(companion::read_frame(pair.reader, 65536, &received));
}

ARIRANG_TEST(companion_frame_rejects_a_truncated_body) {
    SocketPair pair;
    ASSERT_TRUE(pair.valid());

    const uint32_t declared = 10;
    ASSERT_TRUE(write_exact(pair.writer, &declared, sizeof(declared)));
    ASSERT_TRUE(write_exact(pair.writer, "abc", 3));
    shutdown(pair.writer, SHUT_WR);

    std::string received;
    EXPECT_FALSE(companion::read_frame(pair.reader, 65536, &received));
}

ARIRANG_TEST(companion_frame_reports_a_closed_peer) {
    SocketPair pair;
    ASSERT_TRUE(pair.valid());
    close(pair.writer);
    pair.writer = -1;

    std::string received;
    EXPECT_FALSE(companion::read_frame(pair.reader, 65536, &received));
}

ARIRANG_TEST(companion_frame_needs_an_output_buffer) {
    SocketPair pair;
    ASSERT_TRUE(pair.valid());
    ASSERT_TRUE(companion::write_frame(pair.writer, "x"));
    shutdown(pair.writer, SHUT_WR);
    EXPECT_FALSE(companion::read_frame(pair.reader, 65536, nullptr));
}
