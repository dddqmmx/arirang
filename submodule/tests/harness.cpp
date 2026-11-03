#include "harness.hpp"

#include <algorithm>
#include <chrono>
#include <cstdio>
#include <cstring>

namespace arirang_test {
namespace {

// Failures recorded by the test currently on the stack.
int g_current_failures = 0;

} // namespace

std::vector<TestCase> &registry() {
    static std::vector<TestCase> tests;
    return tests;
}

void record_failure(const char *file, int line, const std::string &message) {
    ++g_current_failures;
    std::fprintf(stderr, "    %s:%d: %s\n", file, line, message.c_str());
}

int run_tests(const char *filter) {
    int failed_tests = 0;
    int run = 0;

    for (const TestCase &test : registry()) {
        if (filter != nullptr && std::strstr(test.name, filter) == nullptr) continue;

        ++run;
        g_current_failures = 0;
        std::printf("[ RUN      ] %s\n", test.name);
        std::fflush(stdout);

        const auto started = std::chrono::steady_clock::now();
        try {
            test.function();
        } catch (const Aborted &) {
            // ASSERT_* already recorded the reason.
        } catch (const std::exception &error) {
            record_failure("<test>", 0,
                           std::string("uncaught std::exception: ") + error.what());
        } catch (...) {
            record_failure("<test>", 0, "uncaught non-std exception");
        }
        const auto elapsed = std::chrono::duration_cast<std::chrono::milliseconds>(
            std::chrono::steady_clock::now() - started);

        if (g_current_failures == 0) {
            std::printf("[       OK ] %s (%lld ms)\n", test.name,
                        static_cast<long long>(elapsed.count()));
            continue;
        }
        std::printf("[  FAILED  ] %s (%d check(s) failed)\n", test.name,
                    g_current_failures);
        ++failed_tests;
    }

    std::printf("\n%s %d test(s), %d failed\n", failed_tests == 0 ? "PASSED:" : "FAILED:",
                run, failed_tests);
    return failed_tests;
}

} // namespace arirang_test

int main(int argc, char **argv) {
    const char *filter = argc > 1 ? argv[1] : nullptr;
    return arirang_test::run_tests(filter) == 0 ? 0 : 1;
}
