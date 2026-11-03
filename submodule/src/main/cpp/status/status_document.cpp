#include "status_document.hpp"

#include "json.hpp"
#include "status_policy.hpp"

#include <new>
#include <string>

namespace arirang {
namespace {

using Json = nlohmann::json;

Json components_to_json(const std::vector<StatusComponent> &components) {
    Json array = Json::array();
    for (const auto &component : components) {
        Json item;
        item["feature"] = status::sanitize_text(component.feature, status_limits::kMaxStringBytes);
        item["component"] = status::sanitize_text(component.component, status_limits::kMaxStringBytes);
        item["state"] = status::state_name(component.state);
        const std::string detail = status::sanitize_text(component.detail, status_limits::kMaxDetailBytes);
        if (!detail.empty()) item["detail"] = detail;
        array.push_back(std::move(item));
        if (array.size() >= status_limits::kMaxComponents) break;
    }
    return array;
}

Json build_document_json(const StatusDocument &document, size_t component_count) {
    Json out;
    out["schema"] = document.schema;
    out["layer"] = status::layer_name(document.layer);
    out["producer"] = status::sanitize_text(document.producer, status_limits::kMaxStringBytes);

    Json boot;
    boot["id"] = status::sanitize_text(document.boot.id, status_limits::kMaxStringBytes);
    boot["source"] = document.boot.from_boot_id ? "boot_id" : "clock";
    out["boot"] = std::move(boot);

    Json process;
    process["pid"] = document.process.pid;
    process["uid"] = document.process.uid;
    process["name"] = status::sanitize_text(document.process.name, status_limits::kMaxStringBytes);
    process["role"] = status::sanitize_text(document.process.role, status_limits::kMaxStringBytes);
    out["process"] = std::move(process);

    out["moduleVersion"] =
        status::sanitize_text(document.module_version, status_limits::kMaxStringBytes);
    out["generatedAt"] = document.generated_at_ms;

    Json config;
    config["source"] = status::sanitize_text(document.config.source, status_limits::kMaxStringBytes);
    config["error"] = status::sanitize_text(document.config.error, status_limits::kMaxStringBytes);
    config["documentVersion"] = document.config.document_version;
    Json sections = Json::object();
    for (const auto &section : document.config.sections) {
        sections[status::sanitize_text(section.name, status_limits::kMaxStringBytes)] =
            section.version;
    }
    config["sections"] = std::move(sections);
    out["config"] = std::move(config);

    std::vector<StatusComponent> head(document.components.begin(),
                                      document.components.begin() +
                                          static_cast<std::ptrdiff_t>(component_count));
    out["components"] = components_to_json(head);
    return out;
}

void read_string_field(const Json &object, const char *key, std::string &field, size_t max_bytes) {
    const auto it = object.find(key);
    if (it == object.end() || !it->is_string()) return;
    field = status::sanitize_text(it->get<std::string>(), max_bytes);
}

void read_int64_field(const Json &object, const char *key, int64_t &field) {
    const auto it = object.find(key);
    if (it == object.end() || !it->is_number_integer()) return;
    field = it->get<int64_t>();
}

void read_int32_field(const Json &object, const char *key, int32_t &field) {
    const auto it = object.find(key);
    if (it == object.end() || !it->is_number_integer()) return;
    field = static_cast<int32_t>(it->get<int64_t>());
}

} // namespace

bool serialize_status_document(const StatusDocument &document, std::string *out) {
    if (out == nullptr) return false;
    // An unrepresentable document is a programming error, not a runtime
    // condition: refuse rather than write a document the reader cannot name.
    if (document.schema <= 0) return false;
    if (status::layer_name(document.layer)[0] == '\0') return false;

    try {
        size_t component_count = std::min(document.components.size(),
                                          status_limits::kMaxComponents);
        // Trim from the tail until the encoded document fits. Components are
        // appended in the producer's priority order, so the head is the part
        // worth keeping.
        while (true) {
            const Json encoded = build_document_json(document, component_count);
            std::string text = encoded.dump();
            if (text.size() <= status_limits::kMaxDocumentBytes) {
                *out = std::move(text);
                return true;
            }
            if (component_count == 0) return false;
            --component_count;
        }
    } catch (const std::bad_alloc &) {
        return false;
    } catch (const std::exception &) {
        return false;
    }
}

bool parse_status_document(const std::string &json, StatusDocument *out) {
    if (out == nullptr) return false;
    if (json.empty() || json.size() > status_limits::kMaxDocumentBytes) return false;

    try {
        const Json root = Json::parse(json);
        if (!root.is_object()) return false;

        StatusDocument document;
        document.schema = root.value("schema", 0);
        if (document.schema <= 0) return false;

        std::string layer_name = root.value("layer", std::string());
        if (!status::parse_layer(layer_name, &document.layer)) return false;

        read_string_field(root, "producer", document.producer, status_limits::kMaxStringBytes);
        if (!status::is_valid_producer(document.producer)) return false;

        if (const auto boot = root.find("boot"); boot != root.end() && boot->is_object()) {
            read_string_field(*boot, "id", document.boot.id, status_limits::kMaxStringBytes);
            const std::string source = boot->value("source", std::string("boot_id"));
            document.boot.from_boot_id = source != "clock";
        }

        if (const auto process = root.find("process");
            process != root.end() && process->is_object()) {
            read_int32_field(*process, "pid", document.process.pid);
            read_int32_field(*process, "uid", document.process.uid);
            read_string_field(*process, "name", document.process.name,
                              status_limits::kMaxStringBytes);
            read_string_field(*process, "role", document.process.role,
                              status_limits::kMaxStringBytes);
        }

        read_string_field(root, "moduleVersion", document.module_version,
                          status_limits::kMaxStringBytes);
        read_int64_field(root, "generatedAt", document.generated_at_ms);

        if (const auto config = root.find("config"); config != root.end() && config->is_object()) {
            read_string_field(*config, "source", document.config.source,
                              status_limits::kMaxStringBytes);
            read_string_field(*config, "error", document.config.error,
                              status_limits::kMaxStringBytes);
            read_int64_field(*config, "documentVersion", document.config.document_version);
            if (const auto sections = config->find("sections");
                sections != config->end() && sections->is_object()) {
                for (const auto &entry : sections->items()) {
                    if (!entry.value().is_number_integer()) continue;
                    StatusConfigSection section;
                    section.name = status::sanitize_text(entry.key(),
                                                         status_limits::kMaxStringBytes);
                    section.version = entry.value().get<int64_t>();
                    document.config.sections.push_back(std::move(section));
                }
            }
        }

        // A schema newer than this build cannot be interpreted; keep the
        // document (its identity and config block are still useful) but refuse
        // to repeat its claims.
        const bool forward_incompatible = document.schema > status_limits::kCurrentSchema;

        if (const auto components = root.find("components");
            components != root.end() && components->is_array()) {
            for (const auto &item : *components) {
                if (document.components.size() >= status_limits::kMaxComponents) break;
                if (!item.is_object()) continue;
                StatusComponent component;
                read_string_field(item, "feature", component.feature,
                                  status_limits::kMaxStringBytes);
                read_string_field(item, "component", component.component,
                                  status_limits::kMaxStringBytes);
                read_string_field(item, "detail", component.detail, status_limits::kMaxDetailBytes);
                StatusState state = StatusState::kUnknown;
                const std::string state_name = item.value("state", std::string());
                if (!status::parse_state(state_name, &state)) state = StatusState::kUnknown;
                component.state = forward_incompatible ? StatusState::kUnknown : state;
                document.components.push_back(std::move(component));
            }
        }

        *out = std::move(document);
        return true;
    } catch (const std::bad_alloc &) {
        return false;
    } catch (const std::exception &) {
        return false;
    }
}

} // namespace arirang
