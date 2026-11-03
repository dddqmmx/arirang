#pragma once

#include <cstdint>
#include <string>
#include <vector>

namespace arirang {

// The runtime-status document: one producer's report on what it managed to
// install and what it read.
//
// Layering follows submodule/doc/status_design.md: this header is pure (no
// JNI, no /proc, no file I/O) so the host test build compiles and exercises it,
// and so both the native side and the app-side decoder describe the same
// shapes. The writer (status/status_writer.cpp) is the only mechanism.

// Which layer produced a document.
enum class StatusLayer {
    kNative,
    kXposed,
    kShell,
    kDrm,
};

// Outcomes, ordered worst-first so that aggregating several components is
// min(). The order is part of the contract: the app decodes by name and
// re-derives the same order from its own enum.
enum class StatusState {
    kFailed = 0,
    kDegraded = 1,
    kSkipped = 2,
    kUnknown = 3,
    kOk = 4,
};

struct StatusBoot {
    // /proc/sys/kernel/random/boot_id when readable, otherwise a derived
    // per-boot token. Empty when neither could be established.
    std::string id;
    // True when `id` is the kernel's boot id. Kept separate so a reader can
    // tell a real id from the clock-derived fallback, which is only as stable
    // as the clock it came from.
    bool from_boot_id = false;
};

struct StatusProcess {
    int32_t pid = 0;
    int32_t uid = 0;
    std::string name;
    std::string role;
};

struct StatusConfigSection {
    // camelCase form of the config.json `<prefix>Version` key, e.g.
    // "uniqueIdentifier" for "uniqueIdentifierConfigVersion".
    std::string name;
    int64_t version = 0;
};

struct StatusConfig {
    // "disk:de", "disk:ce", "companion", "defaults" or "none".
    std::string source;
    // `config_error_name()` of the load attempt; "none" when it succeeded.
    std::string error = "none";
    // config.json's "version" field as the producer read it. This is the
    // answer to "did native load the config the app just wrote".
    int64_t document_version = 0;
    std::vector<StatusConfigSection> sections;
};

struct StatusComponent {
    // A ConfigIds value, or "core" for process-level components.
    std::string feature;
    // Lowercase identifier of the thing that was installed or attempted.
    std::string component;
    StatusState state = StatusState::kUnknown;
    // English technical phrase for the detail pane. Never carries an identity
    // value: counts and booleans only.
    std::string detail;
};

struct StatusDocument {
    int schema = 0;
    StatusLayer layer = StatusLayer::kNative;
    // Who wrote this. Also the file name stem, so it is validated as
    // ^[a-z][a-z0-9_.-]{0,31}$ before it reaches the filesystem.
    std::string producer;
    StatusBoot boot;
    StatusProcess process;
    std::string module_version;
    int64_t generated_at_ms = 0;
    StatusConfig config;
    std::vector<StatusComponent> components;
};

namespace status_limits {
// The document ceiling. Both writers and the app's decoder enforce it; a
// document is trimmed to fit rather than refused, because a status document
// that never lands is a status layer that silently lies.
inline constexpr size_t kMaxDocumentBytes = 16384;
inline constexpr size_t kMaxComponents = 64;
inline constexpr size_t kMaxDetailBytes = 200;
inline constexpr size_t kMaxStringBytes = 256;
inline constexpr int kCurrentSchema = 1;
} // namespace status_limits

// Serializes to a single-line JSON object, enforcing the limits above by
// truncating (strings, details) and trimming (components). Returns false only
// when the document is structurally unrepresentable (an unknown layer/state),
// never because it was too big.
bool serialize_status_document(const StatusDocument &document, std::string *out);

// Parses a document. Tolerant in the same spirit as config_parser: unknown
// keys are ignored, wrong-typed values leave the default in place. A schema
// newer than kCurrentSchema parses successfully but every component is forced
// to StatusState::kUnknown, so a newer writer cannot make an older reader
// claim success.
bool parse_status_document(const std::string &json, StatusDocument *out);

} // namespace arirang
