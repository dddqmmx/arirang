package asia.nana7mi.arirang.selfcheck.checker

import android.content.Context
import asia.nana7mi.arirang.diagnostics.Observation
import asia.nana7mi.arirang.diagnostics.ObservationProblems
import asia.nana7mi.arirang.selfcheck.R
import asia.nana7mi.arirang.selfcheck.model.CheckDefinitions
import asia.nana7mi.arirang.selfcheck.model.CheckResult
import asia.nana7mi.arirang.selfcheck.model.CheckState
import asia.nana7mi.arirang.selfcheck.util.CheckUtils
import asia.nana7mi.arirang.selfcheck.util.CheckUtils.maskMiddle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

/** Public property reads, including external getprop. The client judges them against configuration. */
class SystemPropertiesChecker : SnapshotCheck() {
    override val titleRes = R.string.self_check_props_title
    override val navLabelRes = R.string.self_check_nav_props

    override suspend fun read(context: Context): CheckResult = withContext(Dispatchers.IO) {
        val keys = (CheckDefinitions.SYSTEM_PROP_PROBES.map { it.second } +
            CheckDefinitions.PARTITION_PROP_KEYS + listOf("ro.hardware.audio.primary") +
            CheckDefinitions.SERIAL_PROP_KEYS).distinct()
        val propDispatcher = Dispatchers.IO.limitedParallelism(4)
        val observations = coroutineScope {
            keys.map { key ->
                async(propDispatcher) {
                    val isSerial = key.endsWith("serialno")
                    val feature = if (isSerial) "unique_identifier" else "device_info"
                    val value = CheckUtils.runGetprop(key)?.takeIf { it.isNotBlank() }
                        ?: CheckUtils.readSystemProperty(key)?.takeIf { it.isNotBlank() }
                    val missingProblem = if (isSerial) {
                        ObservationProblems.PLATFORM_RESTRICTED
                    } else {
                        ObservationProblems.UNAVAILABLE
                    }
                    Observation.value("$feature/property/$key", value, missingProblem)
                }
            }.awaitAll()
        }
        CheckResult(
            CheckState.VISIBLE,
            context.getString(R.string.self_check_status_visible),
            observations.joinToString("\n") { observation ->
                val value = observation.values.firstOrNull().orEmpty()
                "${observation.key.substringAfter("/property/")}: " +
                    if (observation.key.endsWith("serialno")) {
                        value.ifEmpty { "-" }.let { if (it == "-") it else it.maskMiddle() }
                    } else {
                        value.ifEmpty { "-" }
                    }
            },
            observations
        )
    }
}
