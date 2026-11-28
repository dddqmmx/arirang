package asia.nana7mi.arirang.selfcheck.checker

import android.content.Context
import asia.nana7mi.arirang.diagnostics.Observation
import asia.nana7mi.arirang.selfcheck.R
import asia.nana7mi.arirang.selfcheck.model.CheckResult
import asia.nana7mi.arirang.selfcheck.model.CheckState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Observes each public channel. Comparison policy belongs to the manager client. */
class LocaleChecker : SnapshotCheck() {
    override val titleRes = R.string.self_check_locale_title
    override val navLabelRes = R.string.self_check_nav_locale

    override suspend fun read(context: Context): CheckResult = withContext(Dispatchers.IO) {
        val observations = listOf(
            "config" to context.resources.configuration.locales.get(0)?.toLanguageTag(),
            "java" to java.util.Locale.getDefault().toLanguageTag(),
            "localeList" to android.os.LocaleList.getDefault().get(0)?.toLanguageTag(),
            "appConfig" to context.applicationContext.resources.configuration.locales.get(0)?.toLanguageTag(),
            "appLocales" to runCatching {
                context.getSystemService(android.app.LocaleManager::class.java).applicationLocales.get(0)?.toLanguageTag()
            }.getOrNull()
        ).map { (channel, value) -> Observation.value("system_setting/languageTag/$channel", value) }
        CheckResult(CheckState.VISIBLE, context.getString(R.string.self_check_status_visible),
            observations.joinToString("\n") { "${it.key.substringAfterLast('/')}: ${it.values.firstOrNull() ?: "-"}" },
            observations)
    }
}
