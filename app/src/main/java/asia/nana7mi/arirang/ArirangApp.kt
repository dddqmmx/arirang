package asia.nana7mi.arirang

import android.app.Application
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import asia.nana7mi.arirang.data.datastore.AppPreferences
import asia.nana7mi.arirang.data.datastore.SubmoduleConfigFiles
import asia.nana7mi.arirang.data.status.StatusPaths
import asia.nana7mi.arirang.data.sync.RemotePreferencesSyncManager
import com.google.android.material.color.DynamicColors

class ArirangApp : Application() {

    override fun onCreate() {
        super.onCreate()

        RemotePreferencesSyncManager.init(this)

        val savedLang = AppPreferences.getLanguage(this)

        if (!savedLang.isNullOrEmpty() && savedLang != "system") {
            val localeList = LocaleListCompat.forLanguageTags(savedLang)
            AppCompatDelegate.setApplicationLocales(localeList)
        }

        DynamicColors.applyToActivitiesIfAvailable(this)
        runCatching { SubmoduleConfigFiles.write(this) }
        // Create the status directory before anything reads it: the native
        // module writes its own report at specialize time, which is earlier than
        // this, so its first launch after an install has nowhere to land and the
        // second one succeeds.
        runCatching { StatusPaths.ensureDirectory(this) }
    }
}
