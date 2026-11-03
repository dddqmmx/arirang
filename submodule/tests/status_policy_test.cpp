#include "harness.hpp"
#include "status/status_policy.hpp"

#include <string>

using namespace arirang;

ARIRANG_TEST(status_names_round_trip) {
    const StatusState states[] = {StatusState::kOk, StatusState::kDegraded, StatusState::kFailed,
                                  StatusState::kSkipped, StatusState::kUnknown};
    for (StatusState state : states) {
        StatusState parsed = StatusState::kUnknown;
        ASSERT_TRUE(status::parse_state(status::state_name(state), &parsed));
        EXPECT_EQ(static_cast<int>(parsed), static_cast<int>(state));
    }
    StatusState ignored = StatusState::kOk;
    EXPECT_FALSE(status::parse_state("healthy", &ignored));
    EXPECT_EQ(static_cast<int>(ignored), static_cast<int>(StatusState::kOk));
}

ARIRANG_TEST(status_worst_orders_failed_first) {
    // The order is the contract: aggregating components is min() over it.
    EXPECT_EQ(static_cast<int>(status::worst(StatusState::kOk, StatusState::kDegraded)),
              static_cast<int>(StatusState::kDegraded));
    EXPECT_EQ(static_cast<int>(status::worst(StatusState::kFailed, StatusState::kOk)),
              static_cast<int>(StatusState::kFailed));
    // A degraded hook outranks a skip: the user believes the feature covers
    // this process, and a partial install is the case worth surfacing.
    EXPECT_EQ(static_cast<int>(status::worst(StatusState::kDegraded, StatusState::kSkipped)),
              static_cast<int>(StatusState::kDegraded));
    EXPECT_EQ(static_cast<int>(status::worst(StatusState::kUnknown, StatusState::kOk)),
              static_cast<int>(StatusState::kUnknown));
    // A skip outranks an unknown: skipped is a decision this layer made, while
    // unknown is only the absence of a report.
    EXPECT_EQ(static_cast<int>(status::worst(StatusState::kSkipped, StatusState::kUnknown)),
              static_cast<int>(StatusState::kSkipped));
}

ARIRANG_TEST(status_state_from_counts_never_calls_an_untried_component_ok) {
    EXPECT_EQ(static_cast<int>(status::state_from_counts(0, 0, 0)),
              static_cast<int>(StatusState::kSkipped));
    EXPECT_EQ(static_cast<int>(status::state_from_counts(3, 0, 0)),
              static_cast<int>(StatusState::kOk));
    EXPECT_EQ(static_cast<int>(status::state_from_counts(3, 0, 1)),
              static_cast<int>(StatusState::kDegraded));
    EXPECT_EQ(static_cast<int>(status::state_from_counts(3, 1, 1)),
              static_cast<int>(StatusState::kFailed));
    // A negative attempt count is nonsense; treat it as nothing attempted.
    EXPECT_EQ(static_cast<int>(status::state_from_counts(-1, 0, 0)),
              static_cast<int>(StatusState::kSkipped));
}

ARIRANG_TEST(status_feature_allowlist_is_closed) {
    EXPECT_TRUE(status::is_known_feature("core"));
    EXPECT_TRUE(status::is_known_feature("device_info"));
    EXPECT_TRUE(status::is_known_feature("unique_identifier"));
    EXPECT_FALSE(status::is_known_feature(""));
    EXPECT_FALSE(status::is_known_feature("deviceInfo"));
    EXPECT_FALSE(status::is_known_feature("made_up"));
}

ARIRANG_TEST(status_component_allowlist_rejects_unknown_pairs) {
    EXPECT_TRUE(status::is_known_component("device_info", "build_fields"));
    EXPECT_TRUE(status::is_known_component("sensor", "sensor_precision"));
    // A known component name under the wrong feature is not allowed: the pair
    // is what the UI renders.
    EXPECT_FALSE(status::is_known_component("sensor", "build_fields"));
    EXPECT_FALSE(status::is_known_component("device_info", "typo_field"));
    EXPECT_FALSE(status::is_known_component("made_up", "build_fields"));
}

ARIRANG_TEST(status_producer_name_is_a_safe_filename) {
    EXPECT_TRUE(status::is_valid_producer("app"));
    EXPECT_TRUE(status::is_valid_producer("system_server"));
    EXPECT_TRUE(status::is_valid_producer("a.b-c_1"));
    EXPECT_FALSE(status::is_valid_producer(""));
    EXPECT_FALSE(status::is_valid_producer("App"));
    EXPECT_FALSE(status::is_valid_producer("1app"));
    EXPECT_FALSE(status::is_valid_producer("../escape"));
    EXPECT_FALSE(status::is_valid_producer("has space"));
    EXPECT_FALSE(status::is_valid_producer("has/slash"));
    EXPECT_FALSE(status::is_valid_producer(std::string(33, 'a')));
}

ARIRANG_TEST(status_boot_identity_prefers_the_kernel_id) {
    const StatusBoot boot = status::boot_identity("b6f1c0a4-dead-beef", 5000, 1000);
    EXPECT_TRUE(boot.from_boot_id);
    EXPECT_EQ(boot.id, std::string("b6f1c0a4-dead-beef"));
}

ARIRANG_TEST(status_boot_identity_falls_back_to_the_clock) {
    // Same boot, two processes sampling 400 ms apart: same second, same id.
    const StatusBoot first = status::boot_identity("", 1'760'000'000'400, 400);
    const StatusBoot second = status::boot_identity("", 1'760'000'000'900, 900);
    EXPECT_FALSE(first.from_boot_id);
    EXPECT_FALSE(second.from_boot_id);
    EXPECT_EQ(first.id, second.id);
    EXPECT_EQ(first.id, std::string("clock-29333333"));
}

ARIRANG_TEST(status_boot_identity_clock_fallback_never_goes_negative) {
    const StatusBoot boot = status::boot_identity("", 100, 5000);
    EXPECT_EQ(boot.id, std::string("clock-0"));
}

ARIRANG_TEST(status_sanitize_text_keeps_utf8_whole) {
    // "机" is three bytes; a 2-byte budget must drop it rather than split it.
    EXPECT_EQ(status::sanitize_text("ab机", 2), std::string("ab"));
    EXPECT_EQ(status::sanitize_text("ab机", 5), std::string("ab机"));
    EXPECT_EQ(status::sanitize_text("a\nb", 8), std::string("a b"));
    // Invalid UTF-8 becomes a single '?' so the result is always valid.
    EXPECT_EQ(status::sanitize_text(std::string("a\xff" "b"), 8), std::string("a?b"));
}

ARIRANG_TEST(status_sanitize_tail_keeps_the_distinguishing_end) {
    EXPECT_EQ(status::sanitize_tail("0123456789", 4), std::string("6789"));
    // Tail truncation must not start mid-sequence either.
    EXPECT_EQ(status::sanitize_tail("ab机", 3), std::string("机"));
}

ARIRANG_TEST(status_layer_names_round_trip) {
    const StatusLayer layers[] = {StatusLayer::kNative, StatusLayer::kXposed, StatusLayer::kShell,
                                  StatusLayer::kDrm};
    for (StatusLayer layer : layers) {
        StatusLayer parsed = StatusLayer::kNative;
        ASSERT_TRUE(status::parse_layer(status::layer_name(layer), &parsed));
        EXPECT_EQ(static_cast<int>(parsed), static_cast<int>(layer));
    }
    StatusLayer ignored = StatusLayer::kNative;
    EXPECT_FALSE(status::parse_layer("bogus", &ignored));
}
