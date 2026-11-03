#include "harness.hpp"
#include "utils/io_utils.hpp"

#include <cstdio>
#include <cstring>
#include <fcntl.h>
#include <string>
#include <sys/stat.h>
#include <unistd.h>

using namespace arirang;

namespace {

// A scratch directory under the build tree. read_file_checked() rejects
// symlinked path components, so tests must use real directories.
std::string test_root() {
    char buffer[256];
    std::snprintf(buffer, sizeof(buffer), "/tmp/arirang-io-test-%d", static_cast<int>(getpid()));
    mkdir(buffer, 0700);
    return buffer;
}

std::string write_file(const std::string &path, const char *content, mode_t mode = 0600) {
    const int fd = open(path.c_str(), O_WRONLY | O_CREAT | O_TRUNC, mode);
    if (fd < 0) return {};
    if (*content != '\0') {
        const ssize_t written = write(fd, content, std::strlen(content));
        (void)written;
    }
    close(fd);
    // The open() mode is filtered through the process umask (077 here), so the
    // test must set the final permissions explicitly to exercise the checks.
    chmod(path.c_str(), mode);
    return path;
}

} // namespace

ARIRANG_TEST(io_read_file_returns_the_content) {
    const std::string root = test_root();
    const std::string path = write_file(root + "/config.json", "{\"enabled\":true}");

    std::string content;
    EXPECT_EQ(read_file_checked(path.c_str(), 1024, &content), FileReadStatus::kOk);
    EXPECT_EQ(content, std::string("{\"enabled\":true}"));

    // The convenience wrapper agrees with the status form.
    EXPECT_EQ(read_file(path.c_str(), 1024), std::string("{\"enabled\":true}"));
    unlink(path.c_str());
    rmdir(root.c_str());
}

ARIRANG_TEST(io_read_file_reports_missing_paths) {
    std::string content;
    EXPECT_EQ(read_file_checked("/nonexistent/arirang/config.json", 1024, &content),
              FileReadStatus::kMissing);
    EXPECT_EQ(read_file_checked("relative/path", 1024, &content), FileReadStatus::kMissing);
    EXPECT_EQ(read_file_checked(nullptr, 1024, &content), FileReadStatus::kMissing);
    EXPECT_EQ(read_file_checked("/tmp/arirang-config", 1024, nullptr),
              FileReadStatus::kMissing);
}

ARIRANG_TEST(io_read_file_refuses_oversized_files) {
    const std::string root = test_root();
    const std::string path = write_file(root + "/big.json", "0123456789");

    std::string content;
    // The size is checked from stat before allocation, so a hostile config
    // cannot make a hooked process reserve an arbitrary buffer.
    EXPECT_EQ(read_file_checked(path.c_str(), 4, &content), FileReadStatus::kTooLarge);
    EXPECT_EQ(read_file(path.c_str(), 4), std::string(""));

    // Exactly at the budget is accepted; the bound is inclusive.
    EXPECT_EQ(read_file_checked(path.c_str(), 10, &content), FileReadStatus::kOk);
    unlink(path.c_str());
    rmdir(root.c_str());
}

ARIRANG_TEST(io_read_file_refuses_group_or_world_writable_files) {
    const std::string root = test_root();

    std::string content;
    const std::string group_writable = write_file(root + "/group.json", "x", 0620);
    EXPECT_EQ(read_file_checked(group_writable.c_str(), 1024, &content),
              FileReadStatus::kUnsafe);

    const std::string world_writable = write_file(root + "/world.json", "x", 0602);
    EXPECT_EQ(read_file_checked(world_writable.c_str(), 1024, &content),
              FileReadStatus::kUnsafe);

    // Another uid's writable bit is the real hazard, but the private mode the
    // manager app uses must be accepted.
    const std::string private_file = write_file(root + "/private.json", "x", 0600);
    EXPECT_EQ(read_file_checked(private_file.c_str(), 1024, &content), FileReadStatus::kOk);

    unlink(group_writable.c_str());
    unlink(world_writable.c_str());
    unlink(private_file.c_str());
    rmdir(root.c_str());
}

ARIRANG_TEST(io_read_file_refuses_non_regular_files_and_hardlinks) {
    const std::string root = test_root();

    std::string content;
    // A directive is not a config file, however it got to that path.
    EXPECT_EQ(read_file_checked(root.c_str(), 1024, &content), FileReadStatus::kUnsafe);

    // A second hardlink means another name can swap the content underneath the
    // check; the app only ever writes one link.
    const std::string original = write_file(root + "/linked.json", "x", 0600);
    const std::string alias = root + "/alias.json";
    ASSERT_EQ(link(original.c_str(), alias.c_str()), 0);
    EXPECT_EQ(read_file_checked(original.c_str(), 1024, &content), FileReadStatus::kUnsafe);

    unlink(alias.c_str());
    unlink(original.c_str());
    rmdir(root.c_str());
}

ARIRANG_TEST(io_read_file_refuses_a_symlinked_file) {
    const std::string root = test_root();
    const std::string target = write_file(root + "/real.json", "x", 0600);
    const std::string link_path = root + "/link.json";
    ASSERT_EQ(symlink(target.c_str(), link_path.c_str()), 0);

    std::string content;
    EXPECT_NE(read_file_checked(link_path.c_str(), 1024, &content), FileReadStatus::kOk);

    unlink(link_path.c_str());
    unlink(target.c_str());
    rmdir(root.c_str());
}

ARIRANG_TEST(io_read_file_refuses_a_symlinked_directory_component) {
    const std::string root = test_root();
    const std::string inner = root + "/inner";
    ASSERT_EQ(mkdir(inner.c_str(), 0700), 0);
    const std::string file = write_file(inner + "/config.json", "x", 0600);

    const std::string link_dir = root + "/linkdir";
    ASSERT_EQ(symlink(inner.c_str(), link_dir.c_str()), 0);

    std::string content;
    // Every component is opened with O_NOFOLLOW, so the symlink itself is the
    // failure point, not just the final file.
    EXPECT_NE(read_file_checked((link_dir + "/config.json").c_str(), 1024, &content),
              FileReadStatus::kOk);
    EXPECT_EQ(read_file_checked(file.c_str(), 1024, &content), FileReadStatus::kOk);

    unlink(link_dir.c_str());
    unlink(file.c_str());
    rmdir(inner.c_str());
    rmdir(root.c_str());
}

ARIRANG_TEST(io_read_file_rejects_dot_dot_components) {
    // ".." could point anywhere; the component walk refuses it outright rather
    // than resolving it, so a path cannot escape the directory it names.
    std::string content;
    EXPECT_EQ(read_file_checked("/tmp/../etc/hostname", 1024, &content),
              FileReadStatus::kMissing);
}

ARIRANG_TEST(io_exact_io_round_trips_through_a_pipe) {
    int fds[2] = {-1, -1};
    ASSERT_EQ(pipe(fds), 0);

    const char payload[] = "arirang";
    ASSERT_TRUE(write_exact(fds[1], payload, sizeof(payload) - 1));

    char buffer[sizeof(payload)] = {};
    ASSERT_TRUE(read_exact(fds[0], buffer, sizeof(payload) - 1));
    EXPECT_EQ(std::string(buffer), std::string(payload));

    // A peer that closed without sending the promised bytes is an error, not
    // a short read. The writer must be closed first or this read would block
    // waiting for a byte that is never sent.
    close(fds[1]);
    EXPECT_FALSE(read_exact(fds[0], buffer, 1));
    close(fds[0]);
}

ARIRANG_TEST(io_exact_io_rejects_bad_arguments) {
    char buffer[4] = {};
    EXPECT_FALSE(read_exact(-1, buffer, sizeof(buffer)));
    EXPECT_FALSE(read_exact(0, nullptr, 1));
    EXPECT_FALSE(write_exact(-1, buffer, sizeof(buffer)));
    EXPECT_FALSE(write_exact(0, nullptr, 1));
}
