#pragma once

namespace arirang {

// Installs the BitTube::sendObjects hook (sensor-event precision reduction).
// `libsensor` must be a valid, already-dlopen'd libsensor.so handle.
//
// Returns whether this call left the hook installed. A repeat call reports the
// state that is already in place rather than "did this call change anything".
bool install_send_objects_hook(void *libsensor);

} // namespace arirang
