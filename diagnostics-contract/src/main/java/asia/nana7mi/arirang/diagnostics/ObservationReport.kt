package asia.nana7mi.arirang.diagnostics

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/** Standardized observation problem codes shared across selfcheck and the manager client. */
object ObservationProblems {
    const val UNAVAILABLE = "unavailable"
    const val TRUNCATED = "truncated"
    const val PERMISSION_DENIED = "permission_denied"
    const val PLATFORM_RESTRICTED = "platform_restricted"
    const val UNSUPPORTED_HAL = "unsupported_hal"
    const val FEATURE_OFF = "feature_off"
    const val SENSOR_ABSENT = "sensor_absent"
    const val NO_SIGNAL = "no_signal"
    const val GMS_UNAVAILABLE = "gms_unavailable"
    const val SLOT_ABSENT = "slot_absent"
    const val INTERACTIVE_POLICY = "interactive_policy"
}

/** Transport only: no configuration, privileges, or comparison policy. */
data class Observation(val key: String, val values: List<String>, val problem: String = "") {
    companion object {
        fun value(key: String, value: Any?, unavailableProblem: String = ObservationProblems.UNAVAILABLE): Observation =
            if (value == null) Observation(key, emptyList(), unavailableProblem)
            else Observation(key, listOf(value.toString()))
        fun problem(key: String, problem: String): Observation = Observation(key, emptyList(), problem)
        fun tuple(vararg values: String): String = JSONArray(values.toList()).toString()
    }
}

data class ObservationReport(
    val requestId: String,
    val packageName: String,
    val collectedAt: Long,
    val observations: List<Observation>
)

object SelfCheckContract {
    const val PACKAGE = "asia.nana7mi.arirang.selfcheck"
    const val ACTIVITY = "$PACKAGE.ui.SelfCheckActivity"
    const val ACTION = "$PACKAGE.action.OBSERVE"
    const val EXTRA_REQUEST_ID = "requestId"
    const val EXTRA_PROBE_CLIPBOARD = "probeClipboard"
    const val EXTRA_REPORT = "observationReport"
    // Below Binder's shared transaction ceiling, including parcel/string overhead.
    const val MAX_BYTES = 256 * 1024
    private const val MAX_OBSERVATIONS = 512
    private const val MAX_VALUES = 8192
    private const val MAX_VALUE_LENGTH = 2048
    private val KEY = Regex("^[a-z][a-zA-Z0-9_./-]{0,127}$")

    /** Salted SHA-256 digest so clipboard probe never puts raw user clipboard text in an Intent extra. */
    fun clipboardDigest(requestId: String, text: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$requestId:$text".toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun encode(report: ObservationReport): String = encodeUnchecked(report).also {
        require(decode(it) != null) { "Invalid or oversized observation report" }
    }

    /** Return partial evidence instead of losing the entire run to Binder size limits. */
    fun encodeBounded(report: ObservationReport): String {
        val observations = report.observations.take(MAX_OBSERVATIONS).map { observation ->
            if (observation.values.size > MAX_VALUES || observation.values.any { it.length > MAX_VALUE_LENGTH }) {
                observation.copy(values = observation.values.take(MAX_VALUES).filter { it.length <= MAX_VALUE_LENGTH }, problem = "truncated")
            } else observation
        }.toMutableList()
        while (true) {
            val bounded = report.copy(observations = observations)
            val document = encodeUnchecked(bounded)
            if (document.toByteArray(Charsets.UTF_8).size <= MAX_BYTES) return encode(bounded)
            val index = observations.indices.filter { observations[it].values.isNotEmpty() }
                .maxByOrNull { observations[it].values.sumOf { value -> value.toByteArray(Charsets.UTF_8).size } }
                ?: error("Observation metadata exceeds report limit")
            val observation = observations[index]
            observations[index] = observation.copy(values = observation.values.take(observation.values.size / 2), problem = "truncated")
        }
    }

    private fun encodeUnchecked(report: ObservationReport): String {
        val root = JSONObject().put("schema", 1)
            .put("requestId", report.requestId).put("packageName", report.packageName)
            .put("collectedAt", report.collectedAt)
        root.put("observations", JSONArray().apply {
            report.observations.forEach { observation ->
                put(JSONObject().put("key", observation.key)
                    .put("values", JSONArray(observation.values)).put("problem", observation.problem))
            }
        })
        return root.toString()
    }

    fun decode(document: String): ObservationReport? {
        if (document.toByteArray(Charsets.UTF_8).size > MAX_BYTES) return null
        return runCatching {
            val root = JSONObject(document)
            require(root.getInt("schema") == 1)
            val requestId = root.getString("requestId")
            require(requestId.length in 1..128)
            require(root.getString("packageName") == PACKAGE)
            val collectedAt = root.getLong("collectedAt")
            require(collectedAt > 0)
            val array = root.getJSONArray("observations")
            require(array.length() <= MAX_OBSERVATIONS)
            val seen = HashSet<String>()
            val observations = (0 until array.length()).map { index ->
                val item = array.getJSONObject(index)
                val key = item.getString("key")
                require(KEY.matches(key) && seen.add(key))
                val values = item.getJSONArray("values")
                require(values.length() <= MAX_VALUES)
                val strings = (0 until values.length()).map {
                    val value = values.get(it)
                    require(value is String && value.length <= MAX_VALUE_LENGTH)
                    value
                }
                val problem = item.getString("problem")
                require(problem.length <= 256)
                Observation(key, strings, problem)
            }
            ObservationReport(requestId, PACKAGE, collectedAt, observations)
        }.getOrNull()
    }
}
