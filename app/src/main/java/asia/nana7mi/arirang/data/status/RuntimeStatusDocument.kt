package asia.nana7mi.arirang.data.status

import org.json.JSONObject

/** One reported component inside a producer's document. */
data class ComponentStatus(
    val feature: String,
    val component: String,
    val state: StatusState,
    val detail: String
)

/** The config a producer says it loaded, so staleness becomes answerable. */
data class StatusConfigInfo(
    val source: String = "none",
    val error: String = "none",
    val documentVersion: Long = 0L,
    val sections: Map<String, Long> = emptyMap()
)

/**
 * One producer's report.
 *
 * `bootId` is what freshness is decided on: the document describes one process
 * start, so a different boot means it is not evidence about the device now.
 */
data class ProducerReport(
    val producer: String,
    val layer: StatusLayer,
    val bootId: String,
    val bootFromKernel: Boolean,
    val generatedAt: Long,
    val config: StatusConfigInfo,
    val components: List<ComponentStatus>,
    val pid: Int = 0,
    val moduleVersion: String = ""
)

/**
 * Decodes the status document written by a producer.
 *
 * Deliberately hand-written on `org.json` rather than Gson: the input is
 * untrusted (it arrives over Binder from another process), so every read is
 * behind a `runCatching` and a bad document yields null instead of an
 * exception. Unknown keys are ignored and a newer schema parses but claims
 * nothing -- a newer writer must not make an older reader report success.
 */
object RuntimeStatusDocument {

    /** The largest document the sink accepts. Mirrors `status_limits::kMaxDocumentBytes`. */
    const val MAX_DOCUMENT_BYTES = 16 * 1024

    private const val SCHEMA_VERSION = 1

    fun decode(json: String): ProducerReport? {
        if (json.isBlank() || json.toByteArray(Charsets.UTF_8).size > MAX_DOCUMENT_BYTES) {
            return null
        }
        return runCatching { decodeOrThrow(json) }.getOrNull()
    }

    private fun decodeOrThrow(json: String): ProducerReport? {
        val root = JSONObject(json)
        val schema = root.optInt("schema", 0)
        if (schema <= 0) return null

        val producer = root.optString("producer", "")
        if (!StatusProducers.isValid(producer)) return null
        val layer = StatusLayer.fromWire(root.optString("layer", null)) ?: return null

        val boot = root.optJSONObject("boot")
        val bootId = boot?.optString("id", "").orEmpty()
        val bootFromKernel = boot?.optString("source", "boot_id") != "clock"

        val configObject = root.optJSONObject("config")
        val sections = buildMap {
            configObject?.optJSONObject("sections")?.let { sectionsObject ->
                sectionsObject.keys().forEach { key ->
                    put(key, sectionsObject.optLong(key, 0L))
                }
            }
        }
        val config = StatusConfigInfo(
            source = configObject?.optString("source", "none").orEmpty().ifEmpty { "none" },
            error = configObject?.optString("error", "none").orEmpty().ifEmpty { "none" },
            documentVersion = configObject?.optLong("documentVersion", 0L) ?: 0L,
            sections = sections
        )

        val forwardIncompatible = schema > SCHEMA_VERSION
        val components = mutableListOf<ComponentStatus>()
        root.optJSONArray("components")?.let { array ->
            for (index in 0 until minOf(array.length(), MAX_COMPONENTS)) {
                val item = array.optJSONObject(index) ?: continue
                val feature = item.optString("feature", "")
                val component = item.optString("component", "")
                if (!StatusComponents.isKnown(feature, component)) continue
                val state = if (forwardIncompatible) {
                    StatusState.UNKNOWN
                } else {
                    StatusState.fromWire(item.optString("state", null))
                }
                components += ComponentStatus(
                    feature = feature,
                    component = component,
                    state = state,
                    detail = item.optString("detail", "")
                )
            }
        }

        val process = root.optJSONObject("process")
        val pid = process?.optInt("pid", 0) ?: 0
        val moduleVersion = root.optString("moduleVersion", "").trim()

        return ProducerReport(
            producer = producer,
            layer = layer,
            bootId = bootId,
            bootFromKernel = bootFromKernel,
            generatedAt = root.optLong("generatedAt", 0L) ?: 0L,
            config = config,
            components = components,
            pid = pid,
            moduleVersion = moduleVersion
        )
    }

    private const val MAX_COMPONENTS = 64
}
