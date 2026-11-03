#pragma once

// A minimal, dependency-free test harness for the native module.
//
// The native code targets Android, but everything worth unit-testing here is
// pure: config parsing, the rule engines, and the AArch64 encoders. Those
// pieces are compiled for the host and exercised with this harness instead of
// GoogleTest so the suite runs anywhere with a C++17 compiler and CMake --
// including CI runners that have no test library installed.
//
// Usage:
//     ARIRANG_TEST(name) { EXPECT_EQ(actual, expected); }
//
// ASSERT_* aborts the current test; EXPECT_* records a failure and continues.

#include <cstdint>
#include <exception>
#include <functional>
#include <sstream>
#include <string>
#include <type_traits>
#include <vector>

namespace arirang_test {

struct TestCase {
    const char *name;
    void (*function)();
};

// Registration point used by the ARIRANG_RUN_TEST macro below.
std::vector<TestCase> &registry();

// Thrown by ASSERT_* to abort the current test.
class Aborted : public std::exception {
public:
    const char *what() const noexcept override { return "test aborted"; }
};

// Records one failure of the currently running test.
void record_failure(const char *file, int line, const std::string &message);

// Runs every registered test whose name contains `filter` (all when null).
// Returns the number of failed tests.
int run_tests(const char *filter);

// --- value formatting ------------------------------------------------------
// Streams when the type supports it, and falls back to a placeholder otherwise
// so comparing arbitrary types still compiles.

template <typename T, typename = void>
struct is_streamable : std::false_type {};

template <typename T>
struct is_streamable<T, std::void_t<decltype(std::declval<std::ostream &>()
                                             << std::declval<const T &>())>>
    : std::true_type {};

template <typename T>
std::string describe(const T &value) {
    if constexpr (is_streamable<T>::value) {
        std::ostringstream stream;
        stream << value;
        return stream.str();
    } else if constexpr (std::is_enum<T>::value) {
        return std::to_string(static_cast<long long>(value));
    } else {
        return "<unprintable>";
    }
}

inline std::string describe(const std::string &value) { return "\"" + value + "\""; }
inline std::string describe(const char *value) {
    return value == nullptr ? "(null)" : std::string("\"") + value + "\"";
}

// Describes one side of a comparison, with pointers shown as addresses so a
// mismatched-but-similar value is still diagnosable.
template <typename T>
std::string describe_for_comparison(const T &value) {
    if constexpr (std::is_pointer<T>::value) {
        std::ostringstream stream;
        stream << static_cast<const void *>(value);
        return stream.str();
    } else {
        return describe(value);
    }
}

namespace detail {

template <typename A, typename B>
void expect_eq(const char *file, int line, const char *expression,
               const A &actual, const B &expected) {
    if (actual == expected) return;
    record_failure(file, line,
                   std::string(expression) + " expected " +
                       describe_for_comparison(expected) + " but got " +
                       describe_for_comparison(actual));
}

template <typename A, typename B>
bool expect_cmp(const char *file, int line, const char *expression, const A &lhs,
                const B &rhs, bool holds) {
    if (holds) return true;
    record_failure(file, line,
                   std::string(expression) + " (lhs " + describe_for_comparison(lhs) +
                       ", rhs " + describe_for_comparison(rhs) + ")");
    return false;
}

} // namespace detail

} // namespace arirang_test

#define ARIRANG_TEST(name)                                                       \
    static void name();                                                          \
    [[maybe_unused]] static const bool name##_registered =                       \
        (arirang_test::registry().push_back({#name, &name}), true);              \
    static void name()

#define ARIRANG_TEST_FAILURE(file, line, message)                                \
    arirang_test::record_failure((file), (line), (message))

#define EXPECT_TRUE(expression)                                                  \
    do {                                                                         \
        if (!(expression)) {                                                     \
            ARIRANG_TEST_FAILURE(__FILE__, __LINE__,                             \
                                 std::string("EXPECT_TRUE(" #expression ")"));   \
        }                                                                        \
    } while (false)

#define EXPECT_FALSE(expression)                                                 \
    do {                                                                         \
        if (expression) {                                                        \
            ARIRANG_TEST_FAILURE(__FILE__, __LINE__,                             \
                                 std::string("EXPECT_FALSE(" #expression ")"));  \
        }                                                                        \
    } while (false)

#define EXPECT_EQ(actual, expected)                                              \
    arirang_test::detail::expect_eq(__FILE__, __LINE__, #actual " == " #expected, \
                                    (actual), (expected))

#define EXPECT_NE(actual, expected)                                              \
    arirang_test::detail::expect_cmp(__FILE__, __LINE__, #actual " != " #expected, \
                                     (actual), (expected), (actual) != (expected))

#define EXPECT_LT(lhs, rhs)                                                      \
    arirang_test::detail::expect_cmp(__FILE__, __LINE__, #lhs " < " #rhs, (lhs),  \
                                     (rhs), (lhs) < (rhs))
#define EXPECT_LE(lhs, rhs)                                                      \
    arirang_test::detail::expect_cmp(__FILE__, __LINE__, #lhs " <= " #rhs, (lhs), \
                                     (rhs), (lhs) <= (rhs))
#define EXPECT_GT(lhs, rhs)                                                      \
    arirang_test::detail::expect_cmp(__FILE__, __LINE__, #lhs " > " #rhs, (lhs),  \
                                     (rhs), (lhs) > (rhs))
#define EXPECT_GE(lhs, rhs)                                                      \
    arirang_test::detail::expect_cmp(__FILE__, __LINE__, #lhs " >= " #rhs, (lhs), \
                                     (rhs), (lhs) >= (rhs))

#define EXPECT_STREQ(actual, expected)                                           \
    arirang_test::detail::expect_eq(__FILE__, __LINE__, #actual " strcmp " #expected, \
                                    std::string(actual == nullptr ? "" : actual), \
                                    std::string(expected == nullptr ? "" : expected))

#define ASSERT_TRUE(expression)                                                  \
    do {                                                                         \
        if (!(expression)) {                                                     \
            ARIRANG_TEST_FAILURE(__FILE__, __LINE__,                             \
                                 std::string("ASSERT_TRUE(" #expression ")"));   \
            throw arirang_test::Aborted();                                       \
        }                                                                        \
    } while (false)

#define ASSERT_EQ(actual, expected)                                              \
    do {                                                                         \
        arirang_test::detail::expect_eq(__FILE__, __LINE__,                      \
                                        #actual " == " #expected, (actual),      \
                                        (expected));                             \
        if (!((actual) == (expected))) throw arirang_test::Aborted();            \
    } while (false)

#define ASSERT_FALSE(expression) ASSERT_TRUE(!(expression))
