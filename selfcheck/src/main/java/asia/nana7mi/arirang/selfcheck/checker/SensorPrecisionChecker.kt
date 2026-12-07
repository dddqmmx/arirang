package asia.nana7mi.arirang.selfcheck.checker

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import asia.nana7mi.arirang.diagnostics.Observation
import asia.nana7mi.arirang.diagnostics.ObservationProblems
import asia.nana7mi.arirang.selfcheck.R
import asia.nana7mi.arirang.selfcheck.model.CheckDefinitions
import asia.nana7mi.arirang.selfcheck.model.CheckResult
import asia.nana7mi.arirang.selfcheck.model.CheckState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * The sensor samples arriving in this process, without reading configuration.
 *
 * Watches all default continuous and on-change non-privileged sensors available on the device so
 * precision rules on any standard sensor type receive real sample evidence.
 */
class SensorPrecisionChecker : Check {

    override val titleRes: Int = R.string.self_check_sensor_precision_title
    override val navLabelRes: Int = R.string.self_check_nav_sensor_precision
    override val continuous: Boolean = true

    override fun run(context: Context): Flow<CheckResult> = channelFlow {
        val manager = context.getSystemService(SensorManager::class.java)
        if (manager == null) {
            send(
                CheckResult(
                    CheckState.BLOCKED,
                    context.getString(R.string.self_check_status_not_supported),
                    "No SensorManager"
                )
            )
            return@channelFlow
        }

        val watched = discoverWatchedSensors(manager)
        if (watched.isEmpty()) {
            send(noSensor(context))
            return@channelFlow
        }

        val latest = ConcurrentHashMap<Int, FloatArray>()
        val listeners = watched.entries.associate { (type, entry) ->
            type to object : SensorEventListener {
                override fun onSensorChanged(event: SensorEvent) {
                    val count = minOf(3, event.values.size)
                    if (count > 0) {
                        latest[type] = event.values.copyOf(count)
                    }
                }

                override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
            }
        }

        val continuousTypes = watched.filterValues { it.sensor.reportingMode == Sensor.REPORTING_MODE_CONTINUOUS }.keys

        try {
            listeners.forEach { (type, listener) ->
                val sensor = watched[type]?.sensor ?: return@forEach
                runCatching {
                    manager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_UI)
                }
            }

            // Wait until every continuous sensor has answered (and allow on-change sensors their
            // initial callback) up to the bounded timeout.
            withTimeoutOrNull(FIRST_READING_TIMEOUT_MS) {
                while (latest.size < watched.size) {
                    if (continuousTypes.isNotEmpty() && continuousTypes.all { latest.containsKey(it) }) {
                        // Give on-change sensors a brief grace window to deliver their initial value.
                        delay(ON_CHANGE_GRACE_MS)
                        break
                    }
                    delay(POLL_INTERVAL_MS)
                }
            }
            send(read(context, watched, latest))

            while (true) {
                delay(LIVE_INTERVAL_MS)
                send(read(context, watched, latest))
            }
        } finally {
            listeners.values.forEach { runCatching { manager.unregisterListener(it) } }
        }
    }

    private fun discoverWatchedSensors(manager: SensorManager): LinkedHashMap<Int, WatchedSensor> {
        val result = linkedMapOf<Int, WatchedSensor>()
        CheckDefinitions.SENSOR_TYPES.forEach { (type, label) ->
            manager.getDefaultSensor(type)?.let { sensor ->
                result[type] = WatchedSensor(sensor, label, primaryDisplay = true)
            }
        }
        runCatching { manager.getSensorList(Sensor.TYPE_ALL).orEmpty() }.getOrDefault(emptyList()).forEach { sensor ->
            val type = sensor.type
            if (type <= 0 || type in result || type >= Sensor.TYPE_DEVICE_PRIVATE_BASE) return@forEach
            if (type in PERMISSION_GATED_TYPES) return@forEach
            if (sensor.reportingMode != Sensor.REPORTING_MODE_CONTINUOUS &&
                sensor.reportingMode != Sensor.REPORTING_MODE_ON_CHANGE
            ) {
                return@forEach
            }
            val defaultSensor = manager.getDefaultSensor(type) ?: return@forEach
            result[type] = WatchedSensor(defaultSensor, defaultSensor.name, primaryDisplay = false)
        }
        return result
    }

    private fun read(
        context: Context,
        watched: Map<Int, WatchedSensor>,
        latest: Map<Int, FloatArray>,
    ): CheckResult {
        val observations = watched.keys.map { type ->
            val samples = latest[type]
            if (samples != null && samples.isNotEmpty()) {
                Observation("sensor/samples/$type", samples.map { it.toString() })
            } else {
                Observation.problem("sensor/samples/$type", ObservationProblems.NO_SIGNAL)
            }
        }

        val displayReadings = watched.mapNotNull { (type, entry) ->
            if (!entry.primaryDisplay) return@mapNotNull null
            latest[type]?.let { entry.label to it }
        }.ifEmpty {
            watched.mapNotNull { (type, entry) -> latest[type]?.let { entry.label to it } }.take(8)
        }

        if (displayReadings.isEmpty()) {
            return CheckResult(
                CheckState.BLOCKED,
                context.getString(R.string.self_check_status_not_visible),
                context.getString(R.string.self_check_sensor_precision_no_sensor),
                observations = observations
            )
        }

        val worst = displayReadings.maxOf { decimalPlaces(it.second) }
        val content = buildString {
            for ((name, values) in displayReadings) {
                appendLine("$name:")
                val axes = values.mapIndexed { idx, v ->
                    val axis = when (idx) {
                        0 -> "X"
                        1 -> "Y"
                        2 -> "Z"
                        else -> "V$idx"
                    }
                    "$axis: $v"
                }.joinToString("  ")
                appendLine("  $axes")
                appendLine("  → ${decimalPlaces(values)} decimal place(s)")
            }
            appendLine(context.getString(R.string.self_check_sensor_precision_worst, worst))
        }
        return CheckResult(
            CheckState.VISIBLE,
            context.getString(R.string.self_check_status_visible),
            content,
            observations = observations
        )
    }

    /**
     * The decimal places [values] carries, counted after trailing zeroes are dropped so that a
     * value the device rounded on purpose (`9.800000`) is not read as six places of precision.
     */
    private fun decimalPlaces(values: FloatArray): Int = values.maxOf { value ->
        if (value.isFinite()) java.math.BigDecimal(value.toString()).stripTrailingZeros().scale().coerceAtLeast(0) else 0
    }

    private fun noSensor(context: Context) = CheckResult(
        CheckState.BLOCKED,
        context.getString(R.string.self_check_status_not_supported),
        context.getString(R.string.self_check_sensor_precision_no_sensor)
    )

    private data class WatchedSensor(
        val sensor: Sensor,
        val label: String,
        val primaryDisplay: Boolean
    )

    private companion object {
        const val FIRST_READING_TIMEOUT_MS = 2000L
        const val ON_CHANGE_GRACE_MS = 250L
        const val POLL_INTERVAL_MS = 50L
        const val LIVE_INTERVAL_MS = 500L

        private val PERMISSION_GATED_TYPES = setOf(
            Sensor.TYPE_HEART_RATE,
            Sensor.TYPE_HEART_BEAT,
            Sensor.TYPE_STEP_COUNTER,
            Sensor.TYPE_STEP_DETECTOR,
            Sensor.TYPE_LOW_LATENCY_OFFBODY_DETECT
        )
    }
}
