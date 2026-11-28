package asia.nana7mi.arirang.selfcheck.checker

import android.content.Context
import asia.nana7mi.arirang.diagnostics.Observation
import asia.nana7mi.arirang.selfcheck.R
import asia.nana7mi.arirang.selfcheck.model.CheckDefinitions
import asia.nana7mi.arirang.selfcheck.model.CheckResult
import asia.nana7mi.arirang.selfcheck.model.CheckState
import asia.nana7mi.arirang.selfcheck.util.CheckUtils
import asia.nana7mi.arirang.selfcheck.util.CheckUtils.maskMiddle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Public property reads, including external getprop. The client judges them against configuration. */
class SystemPropertiesChecker : SnapshotCheck() {
    override val titleRes = R.string.self_check_props_title
    override val navLabelRes = R.string.self_check_nav_props

    override suspend fun read(context: Context): CheckResult = withContext(Dispatchers.IO) {
        val keys = (CheckDefinitions.SYSTEM_PROP_PROBES.map { it.second } +
            CheckDefinitions.PARTITION_PROP_KEYS + listOf("ro.hardware.audio.primary") +
            CheckDefinitions.SERIAL_PROP_KEYS).distinct()
        val observations = keys.map { key ->
            val feature = if (key.endsWith("serialno")) "unique_identifier" else "device_info"
            Observation.value("$feature/property/$key", CheckUtils.runGetprop(key)?.takeIf { it.isNotBlank() })
        }
        CheckResult(CheckState.VISIBLE, context.getString(R.string.self_check_status_visible),
            observations.joinToString("\n") { observation ->
                val value = observation.values.firstOrNull().orEmpty()
                "${observation.key.substringAfter("/property/")}: " +
                    if (observation.key.endsWith("serialno")) value.maskMiddle() else value.ifEmpty { "-" }
            }, observations)
    }
}
