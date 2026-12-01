#pragma once

#include "config_source.hpp"
#include "zygisk.hpp"

namespace arirang {

// Asks the Zygisk companion (in the module manager's context) for the trimmed,
// secret-free timezone config snapshot over the Zygisk socket, then parses it.
//
// Kept separate from config_source.hpp so non-Zygisk native libraries (such as
// libarirang_system_hook.so) carry zero Zygisk header or symbol dependencies.
LoadedConfig load_config_from_companion(zygisk::Api *api);

} // namespace arirang
