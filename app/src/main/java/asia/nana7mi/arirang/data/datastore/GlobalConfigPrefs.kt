package asia.nana7mi.arirang.data.datastore

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import asia.nana7mi.arirang.data.datastore.schema.GlobalConfigSchema
import java.util.Date

object GlobalConfigPrefs {
    const val PREFS_NAME = "global_config_prefs"
    const val KEY_RESTRICT_HOT_SWITCHING = "restrict_hot_switching"
    const val KEY_LAST_MODIFIED = "last_modified"

    data class Config(val restrictHotSwitching: Boolean = false)

    fun loadConfig(context: Context): Config {
        val prefs = prefs(context).also {
            migratePrivatePrefsIfNeeded(context, it)
        }
        return Config(
            restrictHotSwitching = prefs.getBoolean(KEY_RESTRICT_HOT_SWITCHING, false)
        )
    }

    fun saveConfig(context: Context, config: Config): Boolean {
        val saved = prefs(context).edit()
            .putBoolean(KEY_RESTRICT_HOT_SWITCHING, config.restrictHotSwitching)
            .putLong(KEY_LAST_MODIFIED, Date().time)
            .commit()
        if (saved) {
            SubmoduleConfigFiles.write(context)
        }
        return saved
    }

    fun importSchema(context: Context, schema: GlobalConfigSchema) {
        require(schema.schemaVersion in 1..GlobalConfigSchema.SCHEMA_VERSION) {
            "Unsupported global config schema version: ${schema.schemaVersion}"
        }
        check(
            saveConfig(
                context,
                Config(restrictHotSwitching = schema.restrictHotSwitching)
            )
        ) {
            "Unable to persist global config"
        }
    }

    fun lastModified(context: Context): Long {
        return prefs(context).also {
            migratePrivatePrefsIfNeeded(context, it)
        }.getLong(KEY_LAST_MODIFIED, 0L)
    }

    fun buildHookSnapshot(context: Context): String {
        val config = loadConfig(context)
        return GlobalConfigSchema(
            restrictHotSwitching = config.restrictHotSwitching,
            lastModified = lastModified(context)
        ).toJson()
    }

    private fun prefs(context: Context): SharedPreferences = try {
        @Suppress("DEPRECATION")
        context.getSharedPreferences(PREFS_NAME, Context.MODE_WORLD_READABLE)
    } catch (_: SecurityException) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    private fun migratePrivatePrefsIfNeeded(context: Context, sharedPrefs: SharedPreferences) {
        if (sharedPrefs.contains(KEY_LAST_MODIFIED)) return

        val privatePrefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (sharedPrefs === privatePrefs) return
        if (!privatePrefs.contains(KEY_LAST_MODIFIED) &&
            !privatePrefs.contains(KEY_RESTRICT_HOT_SWITCHING)
        ) {
            return
        }

        sharedPrefs.edit(commit = true) {
            putLong(KEY_LAST_MODIFIED, privatePrefs.getLong(KEY_LAST_MODIFIED, Date().time))
            if (privatePrefs.contains(KEY_RESTRICT_HOT_SWITCHING)) {
                putBoolean(KEY_RESTRICT_HOT_SWITCHING, privatePrefs.getBoolean(KEY_RESTRICT_HOT_SWITCHING, false))
            }
        }
    }
}
