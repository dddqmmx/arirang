#include "sensor_rules.hpp"

#include "config.hpp"
#include "logging.hpp"
#include "runtime_config.hpp"
#include "sensor_aosp_types.hpp"
#include "sensor_policy.hpp"
#include "sensor_shared_state.hpp"

#include <string>
#include <vector>

namespace arirang {

using namespace arirang::sensor;

namespace {

// String8::c_str() is nullptr for a default-constructed String8; real Sensor
// objects always carry a value, but a null here would make std::string's
// constructor undefined instead of merely empty.
std::string copy_c_str(const char *value) {
    return value != nullptr ? std::string(value) : std::string();
}

// ---------------------------------------------------------------------------
// Adapter: live Vector<Sensor> <-> plain SensorView.
// ---------------------------------------------------------------------------

std::vector<SensorView> snapshot_sensors(const Vector &list) {
    std::vector<SensorView> views;
    views.reserve(list.size());
    for (size_t index = 0; index < list.size(); ++index) {
        const Sensor &sensor = list[index];
        SensorView view;
        view.type = sensor.getType();
        view.handle = sensor.getHandle();
        view.name = copy_c_str(sensor.name().c_str());
        view.vendor = copy_c_str(sensor.vendor().c_str());
        views.push_back(std::move(view));
    }
    return views;
}

// Rebuilds `list` in place from `plan`. Kept, entries are rewritten in place so
// the Vector's own storage is reused; removed entries collapse downward; new
// entries are appended through the real VectorImpl::add.
void apply_plan(Vector *list, const std::vector<PlannedSensor> &plan) {
    size_t keep = 0;
    for (; keep < plan.size() && plan[keep].source_index != PlannedSensor::kInjected; ++keep) {
        Sensor &sensor = (*list)[keep];
        const SensorView &view = plan[keep].sensor;
        if (sensor.getType() != view.type) sensor.setType(view.type);
        if (sensor.getHandle() != view.handle) sensor.setHandle(view.handle);
        if (copy_c_str(sensor.name().c_str()) != view.name) {
            sensor.name().setTo(view.name.c_str());
        }
        if (copy_c_str(sensor.vendor().c_str()) != view.vendor) {
            sensor.vendor().setTo(view.vendor.c_str());
        }
    }

    // Drop the tail that the plan no longer references. Removal from the end
    // keeps every remaining index stable.
    while (list->size() > keep) {
        if (!list->remove_index(list->size() - 1)) {
            log_warn("sensor_spoofer: failed to remove sensor while applying rules");
            return;
        }
    }

    for (size_t index = keep; index < plan.size(); ++index) {
        const SensorView &view = plan[index].sensor;
        Sensor injected;
        injected.setType(view.type);
        injected.setHandle(view.handle);
        if (!view.name.empty()) injected.name().setTo(view.name.c_str());
        if (!view.vendor.empty()) injected.vendor().setTo(view.vendor.c_str());
        // Vector::push_back copies the item bytes through VectorImpl::add, so
        // the stack-local Sensor may be destroyed immediately after insertion.
        if (!list->push_back(&injected)) {
            log_warn("sensor_spoofer: failed to append injected sensor");
            return;
        }
    }
}

} // namespace

void apply_rules(Vector *list) {
    const auto config = current_runtime_config();
    if (config == nullptr || !config->enabled || list == nullptr ||
        !sensor::is_active_process()) {
        return;
    }

    if (list->item_size() != sizeof(Sensor)) {
        // A size mismatch means our local mirror in sensor_aosp_types.hpp no
        // longer matches the framework build. Mutating the vector would be
        // unsafe, so fail open and leave the original list untouched.
        log_warn(std::string("sensor_spoofer: size mismatch, expected=") +
                 std::to_string(sizeof(Sensor)) + " got=" +
                 std::to_string(list->item_size()) + ", skipping");
        return;
    }

    const std::vector<SensorView> current = snapshot_sensors(*list);
    const SensorPlan plan = plan_sensor_list(current, *config);
    if (plan.is_identity_for(current)) return;

    apply_plan(list, plan.sensors);
}

} // namespace arirang
