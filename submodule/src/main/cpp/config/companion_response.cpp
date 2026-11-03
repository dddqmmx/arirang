#include "companion_response.hpp"

#include "timezone_view.hpp"

namespace arirang {
namespace {

constexpr unsigned kAidRoot = 0;
constexpr unsigned kAidSystem = 1000;
constexpr unsigned kAidRadio = 1001;

} // namespace

PeerClass classify_peer_uid(unsigned uid, unsigned own_uid) {
    const bool privileged = uid == kAidRoot || uid == kAidSystem || uid == kAidRadio ||
                            uid == own_uid;
    return privileged ? PeerClass::kPrivileged : PeerClass::kUntrusted;
}

CompanionResponse build_companion_response(PeerClass peer, const std::string &payload) {
    CompanionResponse response;
    if (payload.empty()) {
        response.error = ConfigError::kNoSource;
        return response;
    }
    if (peer == PeerClass::kPrivileged) {
        response.bytes = payload;
        return response;
    }

    const ParsedConfig parsed = parse_config_json(payload);
    if (!parsed.ok()) {
        response.error = parsed.error;
        return response;
    }
    response.bytes = serialize_timezone_view(parsed.config);
    return response;
}

} // namespace arirang
