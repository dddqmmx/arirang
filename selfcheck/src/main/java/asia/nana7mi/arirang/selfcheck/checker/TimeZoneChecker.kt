package asia.nana7mi.arirang.selfcheck.checker

import android.content.Context
import asia.nana7mi.arirang.diagnostics.Observation
import asia.nana7mi.arirang.selfcheck.R
import asia.nana7mi.arirang.selfcheck.model.CheckResult
import asia.nana7mi.arirang.selfcheck.model.CheckState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Observes each public channel. Comparison policy belongs to the manager client. */
class TimeZoneChecker : SnapshotCheck() {
    override val titleRes = R.string.self_check_timezone_title
    override val navLabelRes = R.string.self_check_nav_timezone

    override suspend fun read(context: Context): CheckResult = withContext(Dispatchers.IO) {
        val observations = listOf(
            "java" to runCatching { java.util.TimeZone.getDefault().id }.getOrNull(),
            "zoneId" to runCatching { java.time.ZoneId.systemDefault().id }.getOrNull(),
            "icu" to runCatching { android.icu.util.TimeZone.getDefault().id }.getOrNull(),
            "prop" to asia.nana7mi.arirang.selfcheck.util.CheckUtils.readSystemProperty("persist.sys.timezone"),
            "formatter" to runCatching { java.text.SimpleDateFormat.getDateTimeInstance().timeZone.id }.getOrNull()
        ).map { (channel, value) -> Observation.value("system_setting/timeZoneId/$channel", value) }
        CheckResult(CheckState.VISIBLE, context.getString(R.string.self_check_status_visible),
            observations.joinToString("\n") { "${it.key.substringAfterLast('/')}: ${it.values.firstOrNull() ?: "-"}" },
            observations)
    }
}
