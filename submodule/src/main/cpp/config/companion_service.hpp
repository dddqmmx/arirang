#pragma once

namespace arirang {

// Serves one companion connection: the Zygisk companion runs as root inside
// the module manager's daemon, outside the Zygisk sandbox, so the peer end of
// this AF_UNIX socket is whichever Zygisk-loaded process connected. Anyone
// able to reach the socket path could otherwise read the on-disk config --
// including whatever the app embedded -- which is why the response is tiered;
// see companion_response.hpp.
class CompanionService {
public:
    // Serves exactly one connection on `fd` and returns. Takes ownership of
    // the descriptor. An unusable descriptor is closed without a response.
    void serve_connection(int fd) const;
};

// Zygisk companion entry point (REGISTER_ZYGISK_COMPANION). Zygisk calls it
// once per incoming connection with the connected descriptor.
void companion_handler(int fd);

} // namespace arirang
