#include "install_status.hpp"

namespace arirang::status {

StatusState installation_state(const InstallEvidence &evidence) {
    if (!evidence.applicable || !evidence.requested) return StatusState::kSkipped;
    if (evidence.expected <= 0) return StatusState::kUnknown;
    if (evidence.installed <= 0) return StatusState::kFailed;
    if (evidence.installed < evidence.expected || evidence.coverage_gap) return StatusState::kDegraded;
    return StatusState::kOk;
}

std::string installation_detail(const InstallEvidence &evidence) {
    if (!evidence.applicable) return "not-applicable";
    if (!evidence.requested) return "disabled-or-no-rules";
    return "installed=" + std::to_string(evidence.installed) + "/" +
        std::to_string(evidence.expected) + (evidence.coverage_gap ? " coverage-gap" : "");
}

} // namespace arirang::status
