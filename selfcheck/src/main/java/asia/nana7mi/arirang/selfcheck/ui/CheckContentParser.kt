package asia.nana7mi.arirang.selfcheck.ui

/**
 * Structured representation of a checker's plain-text [asia.nana7mi.arirang.selfcheck.model.CheckResult.content].
 *
 * Checkers keep emitting plain text so text export ([asia.nana7mi.arirang.selfcheck.report.CheckReport])
 * and observation tests stay untouched, while the Compose UI parses that output into scannable
 * sub-cards, key-value rows, 3-axis sensor readouts, and collapsible tag lists instead of dumping
 * raw multi-screen text blobs.
 */
sealed interface ContentBlock {
    data class Group(
        val title: String,
        val badge: String? = null,
        val items: List<ContentBlock>,
    ) : ContentBlock

    data class KeyValue(
        val key: String,
        val value: String,
        val isWarning: Boolean = false,
    ) : ContentBlock

    data class SensorAxis(
        val sensorName: String,
        val x: String,
        val y: String,
        val z: String,
        val precisionNote: String? = null,
    ) : ContentBlock

    data class DualLabel(
        val primary: String,
        val secondary: String,
    ) : ContentBlock

    data class TagList(
        val items: List<String>,
    ) : ContentBlock

    data class Note(
        val text: String,
        val isWarning: Boolean = false,
    ) : ContentBlock
}

object CheckContentParser {

    private val SENSOR_XYZ_REGEX =
        Regex("""^\s*X:\s*(\S+)\s+Y:\s*(\S+)\s+Z:\s*(\S+)\s*$""")
    private val CHANNEL_COUNT_HEADER =
        Regex("""^(.+?)[:：]\s*(\d+|unavailable)$""")
    private val MAC_LIKE_REGEX =
        Regex("""^[0-9a-fA-F]{2}(?::[0-9a-fA-F]{2}){5}$""")
    private val BRACKET_HEADER =
        Regex("""^\[(.+)]$""")
    private val EQUALS_HEADER =
        Regex("""^===\s*(.+?)\s*===$""")
    private val WARNING_MARKERS = listOf("⚠", "LEAK", "MISMATCH", "泄露", "不一致", "漏洩")

    fun parse(content: String): List<ContentBlock> {
        val trimmed = content.trim()
        if (trimmed.isEmpty()) return emptyList()

        // Split on blank lines into logical chunks (channels, SIM slots, VPN sections, Wi-Fi probes).
        val chunks = trimmed.split(Regex("""\n\s*\n"""))
            .map { it.trimEnd() }
            .filter { it.isNotBlank() }

        if (chunks.size == 1) {
            return parseLines(chunks[0].lines())
        }

        val blocks = mutableListOf<ContentBlock>()
        for (chunk in chunks) {
            val lines = chunk.lines().filter { it.isNotBlank() }
            if (lines.isEmpty()) continue
            val first = lines.first().trim()
            val rest = lines.drop(1)

            // Pattern 1: "=== Summary ===" or "[Network ...]"
            val decoratedTitle = extractDecoratedHeader(first)
            if (decoratedTitle != null) {
                if (rest.isEmpty()) {
                    blocks += ContentBlock.Note(decoratedTitle)
                } else {
                    blocks += ContentBlock.Group(
                        title = decoratedTitle,
                        items = parseLines(rest),
                    )
                }
                continue
            }

            // Pattern 2: "getInstalledApplications: 12\ncom.a\ncom.b"
            val countHeader = CHANNEL_COUNT_HEADER.matchEntire(first)
            if (countHeader != null && (rest.isNotEmpty() || countHeader.groupValues[2] == "0" || countHeader.groupValues[2] == "unavailable")) {
                val title = countHeader.groupValues[1].trim()
                val badge = countHeader.groupValues[2].trim()
                val body = if (rest.isEmpty()) emptyList() else listOf(ContentBlock.TagList(rest.map { it.trim() }))
                blocks += ContentBlock.Group(title = title, badge = badge, items = body)
                continue
            }

            // Pattern 3: Multi-line channel probe where first line is a title without key/value separator
            // (e.g., WifiChecker "WifiManager.connectionInfo", LocationChecker "Native Android API (cache)",
            // SimChecker "Slot 0"), excluding name+MAC pairs (e.g., BluetoothChecker bonded devices).
            if (rest.isNotEmpty() && !looksLikeKeyValue(first) && !first.contains(" | ") &&
                !MAC_LIKE_REGEX.matches(rest.first().trim())
            ) {
                blocks += ContentBlock.Group(
                    title = first,
                    items = parseLines(rest),
                )
                continue
            }

            // Pattern 4: Bluetooth paired device list or multi-line KV chunk
            blocks += parseLines(lines)
        }
        return blocks
    }

    private fun parseLines(rawLines: List<String>): List<ContentBlock> {
        val lines = rawLines.map { it.trimEnd() }.filter { it.isNotBlank() }
        if (lines.isEmpty()) return emptyList()

        val result = mutableListOf<ContentBlock>()
        val looseTags = mutableListOf<String>()

        fun flushTags() {
            if (looseTags.isEmpty()) return
            if (looseTags.size == 1 && !looksLikeIdentifierToken(looseTags[0])) {
                val text = looseTags[0]
                result += ContentBlock.Note(text, isWarning = hasWarning(text))
            } else {
                result += ContentBlock.TagList(looseTags.toList())
            }
            looseTags.clear()
        }

        var i = 0
        while (i < lines.size) {
            val raw = lines[i]
            val line = raw.trim()

            // Sensor precision block:
            //   Accelerometer:
            //     X: ... Y: ... Z: ...
            //     → 2 decimal place(s)
            if (line.endsWith(":") && i + 1 < lines.size) {
                val xyzMatch = SENSOR_XYZ_REGEX.matchEntire(lines[i + 1])
                if (xyzMatch != null) {
                    flushTags()
                    val sensorName = line.removeSuffix(":").trim()
                    var note: String? = null
                    var advance = 2
                    if (i + 2 < lines.size && lines[i + 2].trim().startsWith("→")) {
                        note = lines[i + 2].trim().removePrefix("→").trim()
                        advance = 3
                    }
                    result += ContentBlock.SensorAxis(
                        sensorName = sensorName,
                        x = xyzMatch.groupValues[1],
                        y = xyzMatch.groupValues[2],
                        z = xyzMatch.groupValues[3],
                        precisionNote = note,
                    )
                    i += advance
                    continue
                }
            }

            // Indented sub-group (e.g., DrmChecker: "Widevine\n  Vendor: ...\n  Version: ...")
            if (!raw.startsWith(" ") && !looksLikeKeyValue(line) && !line.contains(" | ") &&
                i + 1 < lines.size && lines[i + 1].startsWith("  ")
            ) {
                flushTags()
                val title = extractDecoratedHeader(line) ?: line.removeSuffix(":")
                val children = mutableListOf<String>()
                var j = i + 1
                while (j < lines.size && lines[j].startsWith("  ")) {
                    children += lines[j].trim()
                    j++
                }
                result += ContentBlock.Group(title = title, items = parseLines(children))
                i = j
                continue
            }

            // Trailing-colon section label (e.g., "Raw RIL/GSM properties (getprop):" or "Routes (5):")
            if (line.endsWith(":") && !line.startsWith("•")) {
                flushTags()
                val label = line.removeSuffix(":").trim()
                val children = mutableListOf<String>()
                var j = i + 1
                while (j < lines.size && (lines[j].startsWith("  ") || lines[j].trim().startsWith("getprop "))) {
                    children += lines[j].trim()
                    j++
                }
                if (children.isNotEmpty()) {
                    result += ContentBlock.Group(title = label, items = parseLines(children))
                    i = j
                    continue
                }
            }

            // Paired name + MAC/BSSID lines (WifiChecker scanResults & BluetoothChecker bondedDevices)
            if (i + 1 < lines.size && !looksLikeKeyValue(line) && MAC_LIKE_REGEX.matches(lines[i + 1].trim())) {
                flushTags()
                result += ContentBlock.DualLabel(primary = line, secondary = lines[i + 1].trim())
                i += 2
                continue
            }

            // Pipe-delimited dual label (SensorsChecker: "BMI26X Accelerometer | Bosch")
            if (line.contains(" | ") && !looksLikeKeyValue(line)) {
                flushTags()
                val parts = line.split(" | ", limit = 2)
                result += ContentBlock.DualLabel(primary = parts[0].trim(), secondary = parts[1].trim())
                i++
                continue
            }

            // Bullet point ("• Always-on VPN: pkg" or "• [Active] Current default network is VPN")
            val normalized = line.removePrefix("•").trim()

            // Pipe-separated multi-KV row (e.g. "Accuracy: 82.5m | Time: 17:49:30" or "Index: 12 | MTU: 1500")
            if (normalized.contains(" | ")) {
                val segments = normalized.split(" | ").map { it.trim() }.filter { it.isNotEmpty() }
                val parsedSegments = segments.mapNotNull(::parseKeyValue)
                if (segments.size > 1 && parsedSegments.size == segments.size) {
                    flushTags()
                    result += parsedSegments
                    i++
                    continue
                }
            }

            // Key-value formats: "Key: Value", "Key：Value", "path = value", "getprop key=value"
            val kv = parseKeyValue(normalized)
            if (kv != null) {
                flushTags()
                result += kv
                i++
                continue
            }

            looseTags += normalized
            i++
        }

        flushTags()
        return result
    }

    private fun extractDecoratedHeader(line: String): String? {
        EQUALS_HEADER.matchEntire(line)?.let { return it.groupValues[1].trim() }
        BRACKET_HEADER.matchEntire(line)?.let { return it.groupValues[1].trim() }
        return null
    }

    private fun looksLikeKeyValue(line: String): Boolean = parseKeyValue(line.removePrefix("•").trim()) != null

    private fun parseKeyValue(line: String): ContentBlock.KeyValue? {
        val warning = hasWarning(line)

        // "getprop key=value"
        if (line.startsWith("getprop ") && line.contains('=')) {
            val rest = line.removePrefix("getprop ")
            val idx = rest.indexOf('=')
            val key = rest.substring(0, idx).trim()
            val value = rest.substring(idx + 1).trim()
            if (key.isNotEmpty()) {
                return ContentBlock.KeyValue(key = key, value = value.ifEmpty { "-" }, isWarning = warning)
            }
        }

        // "/sys/... = value" or "key = value"
        val eqIdx = line.indexOf(" = ")
        if (eqIdx > 0) {
            val key = line.substring(0, eqIdx).trim()
            val value = line.substring(eqIdx + 3).trim()
            if (key.isNotEmpty()) {
                return ContentBlock.KeyValue(key = key, value = value.ifEmpty { "-" }, isWarning = warning)
            }
        }

        // Chinese colon "键：值"
        val cnColonIdx = line.indexOf('：')
        if (cnColonIdx > 0) {
            val key = line.substring(0, cnColonIdx).trim()
            val value = line.substring(cnColonIdx + 1).trim()
            if (key.isNotEmpty() && value.isNotEmpty()) {
                return ContentBlock.KeyValue(key = key, value = value, isWarning = warning)
            }
        }

        // ASCII colon "Key: Value" (avoid matching MAC addresses, URLs like http://, timestamps HH:mm:ss)
        val colonIdx = line.indexOf(": ")
        if (colonIdx > 0) {
            val key = line.substring(0, colonIdx).trim()
            val value = line.substring(colonIdx + 2).trim()
            if (key.isNotEmpty() && value.isNotEmpty() && !key.contains("://")) {
                return ContentBlock.KeyValue(key = key, value = value, isWarning = warning)
            }
        }

        // Compact "key=value" (e.g. TimeZoneChecker / LocaleChecker: "java.util.TimeZone.getDefault=Asia/Shanghai")
        val compactEqIdx = line.indexOf('=')
        if (compactEqIdx > 0 && !line.startsWith("(") && !line.startsWith("（")) {
            val key = line.substring(0, compactEqIdx).trim()
            val value = line.substring(compactEqIdx + 1).trim()
            if (key.isNotEmpty() && value.isNotEmpty() && !key.contains("://")) {
                return ContentBlock.KeyValue(key = key, value = value, isWarning = warning)
            }
        }

        return null
    }

    private fun hasWarning(text: String): Boolean = WARNING_MARKERS.any { text.contains(it) }

    private fun looksLikeIdentifierToken(text: String): Boolean =
        !text.contains(' ') && (text.contains('.') || text.startsWith("/"))
}
