#include "harness.hpp"
#include "config/companion_response.hpp"

#include <string>

using namespace arirang;

namespace {

const char *const kFullConfig = R"({
    "enabled": true,
    "deviceInfoEnabled": true,
    "buildModel": "Pixel 8 Pro",
    "uniqueIdentifierEnabled": true,
    "androidId": "0123456789abcdef",
    "gaid": "11111111-2222-3333-4444-555555555555",
    "gsfId": "gsf-value",
    "widevineDrmId": "00112233445566778899aabbccddeeff",
    "serial": "SN0000000001",
    "perAppTimeZoneEnabled": true,
    "systemSettingEnabled": true,
    "timeZoneGlobal": "Asia/Shanghai",
    "timeZoneByPackage": {"com.example.app": "America/New_York"},
    "systemSettingConfigVersion": 7
})";

// Looks for an identity secret anywhere in the response, in raw or JSON-escaped
// form, so a leaking field cannot slip through by being re-serialized.
bool contains(const std::string &haystack, const std::string &needle) {
    return haystack.find(needle) != std::string::npos;
}

} // namespace

ARIRANG_TEST(companion_response_privileged_peers_receive_the_document_unchanged) {
    const CompanionResponse response =
        build_companion_response(PeerClass::kPrivileged, kFullConfig);

    EXPECT_EQ(response.error, ConfigError::kNone);
    // Byte-for-byte: any re-serialization here would be a second interpreter of
    // the app's schema, and the two could drift.
    EXPECT_EQ(response.bytes, std::string(kFullConfig));
}

ARIRANG_TEST(companion_response_untrusted_peers_never_see_identity_secrets) {
    const CompanionResponse response =
        build_companion_response(PeerClass::kUntrusted, kFullConfig);
    ASSERT_EQ(response.error, ConfigError::kNone);

    const char *const secrets[] = {
        "0123456789abcdef", "11111111-2222-3333-4444-555555555555",
        "gsf-value", "00112233445566778899aabbccddeeff", "SN0000000001",
        "androidId", "gaid", "gsfId", "widevineDrmId", "serial",
        "buildModel", "Pixel 8 Pro",
    };
    for (const char *secret : secrets) {
        EXPECT_FALSE(contains(response.bytes, secret));
    }
}

ARIRANG_TEST(companion_response_untrusted_peers_still_get_the_timezone_view) {
    const CompanionResponse response =
        build_companion_response(PeerClass::kUntrusted, kFullConfig);
    ASSERT_EQ(response.error, ConfigError::kNone);

    EXPECT_TRUE(contains(response.bytes, "Asia/Shanghai"));
    EXPECT_TRUE(contains(response.bytes, "America/New_York"));
    EXPECT_TRUE(contains(response.bytes, "com.example.app"));
    EXPECT_TRUE(contains(response.bytes, "\"enabled\":true"));
    EXPECT_TRUE(contains(response.bytes, "\"perAppTimeZoneEnabled\":true"));
    EXPECT_TRUE(contains(response.bytes, "\"systemSettingConfigVersion\":7"));
}

ARIRANG_TEST(companion_response_untrusted_peer_gets_nothing_from_a_rejected_document) {
    // A document the parser refuses must not be forwarded to any peer: the
    // trimmed view is derived from the parsed model, so there is nothing to
    // derive and the answer is the protocol's "no config".
    const CompanionResponse response =
        build_companion_response(PeerClass::kUntrusted, "{\"enabled\": true,");
    EXPECT_TRUE(response.bytes.empty());
    EXPECT_EQ(response.error, ConfigError::kSyntax);
}

ARIRANG_TEST(companion_response_missing_config_yields_no_config) {
    const CompanionResponse response = build_companion_response(PeerClass::kPrivileged, "");
    EXPECT_TRUE(response.bytes.empty());
    EXPECT_EQ(response.error, ConfigError::kNoSource);
}

ARIRANG_TEST(companion_response_reports_the_parse_failure_class) {
    EXPECT_EQ(build_companion_response(PeerClass::kUntrusted, "[]").error,
              ConfigError::kNotObject);
    EXPECT_EQ(build_companion_response(PeerClass::kUntrusted,
                                       std::string(ConfigLimits::kMaxConfigBytes + 1, ' '))
                  .error,
              ConfigError::kTooLarge);
}

ARIRANG_TEST(companion_peer_classification_uses_privileged_aids) {
    const unsigned own_uid = 2000;
    EXPECT_EQ(classify_peer_uid(0, own_uid), PeerClass::kPrivileged);    // root
    EXPECT_EQ(classify_peer_uid(1000, own_uid), PeerClass::kPrivileged); // system
    EXPECT_EQ(classify_peer_uid(1001, own_uid), PeerClass::kPrivileged); // radio/phone
    EXPECT_EQ(classify_peer_uid(own_uid, own_uid), PeerClass::kPrivileged);

    EXPECT_EQ(classify_peer_uid(10123, own_uid), PeerClass::kUntrusted);
    EXPECT_EQ(classify_peer_uid(1002, own_uid), PeerClass::kUntrusted);
}
