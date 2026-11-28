#include "harness.hpp"
#include "install_status.hpp"

using arirang::StatusState;
using arirang::status::InstallEvidence;
using arirang::status::installation_state;

ARIRANG_TEST(install_evidence_distinguishes_disabled_failed_partial_and_complete) {
    EXPECT_EQ(static_cast<int>(installation_state({true, false, 5, 0, false})), static_cast<int>(StatusState::kSkipped));
    EXPECT_EQ(static_cast<int>(installation_state({true, true, 5, 0, false})), static_cast<int>(StatusState::kFailed));
    EXPECT_EQ(static_cast<int>(installation_state({true, true, 5, 3, false})), static_cast<int>(StatusState::kDegraded));
    EXPECT_EQ(static_cast<int>(installation_state({true, true, 5, 5, false})), static_cast<int>(StatusState::kOk));
    EXPECT_EQ(static_cast<int>(installation_state({true, true, 0, 0, false})), static_cast<int>(StatusState::kUnknown));
}

ARIRANG_TEST(installed_hooks_cannot_hide_a_known_coverage_gap) {
    EXPECT_EQ(static_cast<int>(installation_state({true, true, 5, 5, true})), static_cast<int>(StatusState::kDegraded));
    EXPECT_EQ(static_cast<int>(installation_state({true, true, 5, 0, true})), static_cast<int>(StatusState::kFailed));
    EXPECT_EQ(arirang::status::installation_detail({true, true, 5, 5, true}), std::string("installed=5/5 coverage-gap"));
}
