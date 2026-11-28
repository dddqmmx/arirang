#pragma once

#include "status_document.hpp"

#include <cstdint>
#include <string>

namespace arirang::status {

// Installation evidence only. This policy never installs or controls a hook.
struct InstallEvidence {
    bool applicable = true;
    bool requested = true;
    int32_t expected = 0;
    int32_t installed = 0;
    bool coverage_gap = false;
};

StatusState installation_state(const InstallEvidence &evidence);
std::string installation_detail(const InstallEvidence &evidence);

} // namespace arirang::status
