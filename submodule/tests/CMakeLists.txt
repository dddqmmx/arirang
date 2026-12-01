# Host-side unit tests for the native module.
#
# The Android build in ../CMakeLists.txt cross-compiles for arm64 and cannot run
# anything. Everything worth unit-testing in this module is pure -- config
# parsing, the rule engines, the AArch64 encoders, the companion wire format --
# so those translation units are compiled here for the host and driven by the
# small harness in harness.cpp.
#
#   cmake -S submodule/tests -B build/host-tests -G Ninja
#   cmake --build build/host-tests
#   ctest --test-dir build/host-tests --output-on-failure
cmake_minimum_required(VERSION 3.22)
project(arirang_native_tests LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

if(NOT CMAKE_BUILD_TYPE AND NOT CMAKE_CONFIGURATION_TYPES)
    set(CMAKE_BUILD_TYPE Debug CACHE STRING "Host test build type" FORCE)
endif()

enable_testing()

set(ARIRANG_NATIVE_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../src/main/cpp")

# The production sources include <arirang_build_config.hpp>; the pure units
# under test do not read it, but generate one so a future test can.
configure_file(
    "${ARIRANG_NATIVE_DIR}/core/arirang_build_config.hpp.in"
    "${CMAKE_CURRENT_BINARY_DIR}/generated/arirang_build_config.hpp"
    @ONLY
)

# Exactly the translation units that carry no Android dependency. Keeping this
# list explicit is the point: if a "pure" file starts demanding JNI or bionic,
# the host build breaks here instead of silently drifting from the tested code.
add_library(arirang_pure STATIC
    "${ARIRANG_NATIVE_DIR}/config/companion_protocol.cpp"
    "${ARIRANG_NATIVE_DIR}/config/companion_response.cpp"
    "${ARIRANG_NATIVE_DIR}/config/config_parser.cpp"
    "${ARIRANG_NATIVE_DIR}/config/timezone_view.cpp"
    "${ARIRANG_NATIVE_DIR}/core/process_role.cpp"
    "${ARIRANG_NATIVE_DIR}/hook/aarch64.cpp"
    "${ARIRANG_NATIVE_DIR}/status/status_document.cpp"
    "${ARIRANG_NATIVE_DIR}/status/status_policy.cpp"
    "${ARIRANG_NATIVE_DIR}/status/install_status.cpp"
    "${ARIRANG_NATIVE_DIR}/spoofer/getprop_exec.cpp"
    "${ARIRANG_NATIVE_DIR}/spoofer/property_policy.cpp"
    "${ARIRANG_NATIVE_DIR}/spoofer/sensor_policy.cpp"
    "${ARIRANG_NATIVE_DIR}/spoofer/timezone_policy.cpp"
    "${ARIRANG_NATIVE_DIR}/utils/hex_codec.cpp"
    "${ARIRANG_NATIVE_DIR}/utils/io_utils.cpp"
    "${ARIRANG_NATIVE_DIR}/utils/path_utils.cpp"
    "${ARIRANG_NATIVE_DIR}/utils/proc_maps.cpp"
)

target_include_directories(arirang_pure PUBLIC
    "${ARIRANG_NATIVE_DIR}"
    "${ARIRANG_NATIVE_DIR}/api"
    "${ARIRANG_NATIVE_DIR}/config"
    "${ARIRANG_NATIVE_DIR}/core"
    "${ARIRANG_NATIVE_DIR}/hook"
    "${ARIRANG_NATIVE_DIR}/status"
    "${ARIRANG_NATIVE_DIR}/spoofer"
    "${ARIRANG_NATIVE_DIR}/utils"
    "${CMAKE_CURRENT_BINARY_DIR}/generated"
)

target_compile_options(arirang_pure PRIVATE -Wall -Wextra -Werror)

add_executable(arirang_native_tests
    harness.cpp
    aarch64_test.cpp
    companion_response_test.cpp
    companion_wire_test.cpp
    config_parser_test.cpp
    getprop_exec_test.cpp
    hex_codec_test.cpp
    injector_policy_test.cpp
    io_utils_test.cpp
    maps_parsing_test.cpp
    path_utils_test.cpp
    process_role_test.cpp
    property_policy_test.cpp
    sensor_policy_test.cpp
    status_document_test.cpp
    status_policy_test.cpp
    install_status_test.cpp
    timezone_policy_test.cpp
)
target_link_libraries(arirang_native_tests PRIVATE arirang_pure)
target_compile_options(arirang_native_tests PRIVATE -Wall -Wextra -Werror)

add_test(NAME arirang_native_tests COMMAND arirang_native_tests)

find_package(Python3 COMPONENTS Interpreter REQUIRED)
add_test(NAME arirang_shell_status_tests
    COMMAND ${Python3_EXECUTABLE} "${CMAKE_CURRENT_SOURCE_DIR}/shell/status_test.py")
