#include "harness.hpp"
#include "status/status_document.hpp"
#include "status/status_policy.hpp"

#include <string>

using namespace arirang;

namespace {

StatusDocument make_document() {
    StatusDocument document;
    document.schema = status_limits::kCurrentSchema;
    document.layer = StatusLayer::kNative;
    document.producer = "system_server";
    document.boot.id = "b6f1c0a4";
    document.boot.from_boot_id = true;
    document.process = {1234, 1000, "system_server", "system_server"};
    document.module_version = "0.5.0-experimental";
    document.generated_at_ms = 1761800000123LL;
    document.config.source = "disk:de";
    document.config.error = "none";
    document.config.document_version = 1761799999000LL;
    document.config.sections = {{"global", 0}, {"uniqueIdentifier", 17}, {"sim", 4}};
    document.components = {
        {"core", "config_load", StatusState::kOk, "disk:de"},
        {"device_info", "build_fields", StatusState::kOk, "15/15"},
        {"device_info", "property_reads", StatusState::kDegraded, "jni=2/2 libc=3/4"},
        {"sensor", "sensor_precision", StatusState::kFailed, "sendObjects"},
    };
    return document;
}

} // namespace

ARIRANG_TEST(status_document_round_trips) {
    const StatusDocument original = make_document();
    std::string json;
    ASSERT_TRUE(serialize_status_document(original, &json));

    StatusDocument parsed;
    ASSERT_TRUE(parse_status_document(json, &parsed));
    EXPECT_EQ(parsed.schema, original.schema);
    EXPECT_EQ(static_cast<int>(parsed.layer), static_cast<int>(original.layer));
    EXPECT_EQ(parsed.producer, original.producer);
    EXPECT_EQ(parsed.boot.id, original.boot.id);
    EXPECT_TRUE(parsed.boot.from_boot_id);
    EXPECT_EQ(parsed.process.pid, original.process.pid);
    EXPECT_EQ(parsed.process.uid, original.process.uid);
    EXPECT_EQ(parsed.process.role, original.process.role);
    EXPECT_EQ(parsed.module_version, original.module_version);
    EXPECT_EQ(parsed.generated_at_ms, original.generated_at_ms);
    EXPECT_EQ(parsed.config.source, original.config.source);
    EXPECT_EQ(parsed.config.error, original.config.error);
    EXPECT_EQ(parsed.config.document_version, original.config.document_version);
    ASSERT_EQ(parsed.config.sections.size(), original.config.sections.size());
    ASSERT_EQ(parsed.components.size(), original.components.size());
    for (size_t i = 0; i < parsed.components.size(); ++i) {
        EXPECT_EQ(parsed.components[i].feature, original.components[i].feature);
        EXPECT_EQ(parsed.components[i].component, original.components[i].component);
        EXPECT_EQ(static_cast<int>(parsed.components[i].state),
                  static_cast<int>(original.components[i].state));
        EXPECT_EQ(parsed.components[i].detail, original.components[i].detail);
    }
}

ARIRANG_TEST(status_document_serialization_is_deterministic) {
    const StatusDocument document = make_document();
    std::string first;
    std::string second;
    ASSERT_TRUE(serialize_status_document(document, &first));
    ASSERT_TRUE(serialize_status_document(document, &second));
    EXPECT_EQ(first, second);
}

ARIRANG_TEST(status_document_never_carries_identity_values) {
    // The serializer's input type has no identity field at all, so this guards
    // the *output*: whatever a component detail says, these key names must not
    // appear. If someone adds one to the schema, this test fails.
    StatusDocument document = make_document();
    document.components[0].detail = "androidId gaid widevineDrmId serial imei";
    std::string json;
    ASSERT_TRUE(serialize_status_document(document, &json));
    EXPECT_EQ(json.find("\"androidId\""), std::string::npos);
    EXPECT_EQ(json.find("\"gaid\""), std::string::npos);
    EXPECT_EQ(json.find("\"widevineDrmId\""), std::string::npos);
    EXPECT_EQ(json.find("\"serial\""), std::string::npos);
    EXPECT_EQ(json.find("\"imei\""), std::string::npos);
}

ARIRANG_TEST(status_document_clamps_component_count) {
    StatusDocument document = make_document();
    document.components.clear();
    for (size_t i = 0; i < status_limits::kMaxComponents + 20; ++i) {
        document.components.push_back({"core", "config_load", StatusState::kOk, ""});
    }
    std::string json;
    ASSERT_TRUE(serialize_status_document(document, &json));
    StatusDocument parsed;
    ASSERT_TRUE(parse_status_document(json, &parsed));
    EXPECT_EQ(parsed.components.size(), status_limits::kMaxComponents);
}

ARIRANG_TEST(status_document_trims_components_to_fit_the_byte_ceiling) {
    StatusDocument document = make_document();
    const std::string long_detail(status_limits::kMaxDetailBytes, 'x');
    document.components.clear();
    for (size_t i = 0; i < status_limits::kMaxComponents; ++i) {
        document.components.push_back({"core", "config_load", StatusState::kOk, long_detail});
    }
    std::string json;
    ASSERT_TRUE(serialize_status_document(document, &json));
    // Trimming rather than refusing is the contract: a status document that
    // never lands is a status layer that silently lies.
    EXPECT_LE(json.size(), status_limits::kMaxDocumentBytes);
    StatusDocument parsed;
    ASSERT_TRUE(parse_status_document(json, &parsed));
    EXPECT_LT(parsed.components.size(), status_limits::kMaxComponents);
    EXPECT_GT(parsed.components.size(), size_t{0});
}

ARIRANG_TEST(status_document_truncates_detail) {
    StatusDocument document = make_document();
    document.components[0].detail = std::string(500, 'd');
    std::string json;
    ASSERT_TRUE(serialize_status_document(document, &json));
    StatusDocument parsed;
    ASSERT_TRUE(parse_status_document(json, &parsed));
    ASSERT_FALSE(parsed.components.empty());
    EXPECT_EQ(parsed.components[0].detail.size(), status_limits::kMaxDetailBytes);
}

ARIRANG_TEST(status_document_rejects_unrepresentable_documents) {
    std::string json;
    StatusDocument no_schema = make_document();
    no_schema.schema = 0;
    EXPECT_FALSE(serialize_status_document(no_schema, &json));

    StatusDocument no_producer = make_document();
    no_producer.producer.clear();
    // An invalid producer cannot become a file name, so it is not written.
    EXPECT_TRUE(serialize_status_document(no_producer, &json));
    StatusDocument parsed;
    EXPECT_FALSE(parse_status_document(json, &parsed));
}

ARIRANG_TEST(status_document_parser_is_tolerant_of_unknown_and_wrong_typed_keys) {
    const std::string json = R"({
        "schema": 1,
        "layer": "xposed",
        "producer": "app",
        "boot": {"id": "b1", "source": "boot_id", "extra": 5},
        "process": {"pid": "not-a-number", "uid": 10123},
        "moduleVersion": 7,
        "config": {"source": "disk:ce", "error": "none", "documentVersion": 12,
                   "sections": {"sim": 3, "bogus": "text"}},
        "components": [
            {"feature": "sim", "component": "telephony_hooks", "state": "degraded"},
            {"feature": "sim", "component": "telephony_hooks", "state": "nonsense"},
            {"feature": "unknown_feature", "component": "x", "state": "ok"}
        ],
        "somethingNew": true
    })";
    StatusDocument parsed;
    ASSERT_TRUE(parse_status_document(json, &parsed));
    EXPECT_EQ(static_cast<int>(parsed.layer), static_cast<int>(StatusLayer::kXposed));
    EXPECT_EQ(parsed.producer, std::string("app"));
    EXPECT_EQ(parsed.process.pid, 0);
    EXPECT_EQ(parsed.process.uid, 10123);
    EXPECT_EQ(parsed.module_version, std::string());
    EXPECT_EQ(parsed.config.document_version, 12);
    ASSERT_EQ(parsed.config.sections.size(), size_t{1});
    ASSERT_EQ(parsed.components.size(), size_t{3});
    EXPECT_EQ(static_cast<int>(parsed.components[0].state),
              static_cast<int>(StatusState::kDegraded));
    EXPECT_EQ(static_cast<int>(parsed.components[1].state),
              static_cast<int>(StatusState::kUnknown));
    // The parser keeps the row; filtering unknown features is the reader's
    // job, so a raw document stays inspectable.
    EXPECT_EQ(parsed.components[2].feature, std::string("unknown_feature"));
}

ARIRANG_TEST(status_document_refuses_claims_from_a_newer_schema) {
    const std::string json = R"({
        "schema": 2,
        "layer": "native",
        "producer": "app",
        "components": [{"feature": "device_info", "component": "build_fields", "state": "ok"}]
    })";
    StatusDocument parsed;
    ASSERT_TRUE(parse_status_document(json, &parsed));
    EXPECT_EQ(parsed.schema, 2);
    ASSERT_EQ(parsed.components.size(), size_t{1});
    // A newer writer must not make an older reader claim success.
    EXPECT_EQ(static_cast<int>(parsed.components[0].state),
              static_cast<int>(StatusState::kUnknown));
}

ARIRANG_TEST(status_document_rejects_malformed_input) {
    StatusDocument parsed;
    EXPECT_FALSE(parse_status_document("", &parsed));
    EXPECT_FALSE(parse_status_document("[]", &parsed));
    EXPECT_FALSE(parse_status_document("not json", &parsed));
    EXPECT_FALSE(parse_status_document(R"({"schema":1,"layer":"native","producer":"Bad"})", &parsed));
    EXPECT_FALSE(parse_status_document(R"({"schema":1,"layer":"nope","producer":"app"})", &parsed));
    EXPECT_FALSE(parse_status_document(std::string(status_limits::kMaxDocumentBytes + 1, 'x'),
                                       &parsed));
}

ARIRANG_TEST(status_document_boot_source_survives_the_clock_fallback) {
    StatusDocument document = make_document();
    document.boot = status::boot_identity("", 1'760'000'000'400, 400);
    std::string json;
    ASSERT_TRUE(serialize_status_document(document, &json));
    StatusDocument parsed;
    ASSERT_TRUE(parse_status_document(json, &parsed));
    EXPECT_FALSE(parsed.boot.from_boot_id);
    EXPECT_EQ(parsed.boot.id, document.boot.id);
}
