package asia.nana7mi.arirang.data.datastore

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import asia.nana7mi.arirang.data.datastore.schema.GlobalConfigSchema
import java.util.Date

object GlobalConfigPrefs {
    const val PREFS_NAME = "global_config_prefs"
    const val KEY_RESTRICT_HOT_SWITCHING = "restrict_hot_switching"
    const val KEY_STATUS_REQUESTED = "status_requested"
    const val KEY_LAST_MODIFIED = "last_modified"

    data class Config(
        val restrictHotSwitching: Boolean = false,
        /**
         * Set when the user opens the runtime-status page.
         *
         * Hook processes read it to decide whether a process that does not
         * already hold a Binder connection should be worth reporting at all;
         * it keeps the default configuration free of extra work in GMS, Wi-Fi
         * and Bluetooth.
         */
        val statusRequested: Boolean = false
    )

    fun loadConfig(context: Context): Config {
        val prefs = prefs(context).also {
            migratePrivatePrefsIfNeeded(context, it)
        }
        return Config(
            restrictHotSwitching = prefs.getBoolean(KEY_RESTRICT_HOT_SWITCHING, false),
            statusRequested = prefs.getBoolean(KEY_STATUS_REQUESTED, false)
        )
    }

    fun saveConfig(context: Context, config: Config): Boolean {
        val saved = prefs(context).edit()
            .putBoolean(KEY_RESTRICT_HOT_SWITCHING, config.restrictHotSwitching)
            .putBoolean(KEY_STATUS_REQUESTED, config.statusRequested)
            .putLong(KEY_LAST_MODIFIED, Date().time)
            .commit()
        if (saved) {
            SubmoduleConfigFiles.write(context)
        }
        return saved
    }

    /**
     * Records that the user opened the status page, so hooks know to report.
     *
     * Pushed through [SubmoduleConfigFiles.write] like any other global change:
     * the hook processes read this group through libxposed's remote preferences,
     * and that sync only runs from there. Without it the flag would be invisible
     * to them until the next unrelated save.
     */
    fun markStatusRequested(context: Context): Boolean {
        val saved = prefs(context).edit().putBoolean(KEY_STATUS_REQUESTED, true).commit()
        if (saved) SubmoduleConfigFiles.write(context)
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

    @Suppress("DEPRECATION")
    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_WORLD_READABLE)

    private fun migratePrivatePrefsIfNeeded(context: Context, sharedPrefs: SharedPreferences) {
        if (sharedPrefs.contains(KEY_LAST_MODIFIED)) return

        val privatePrefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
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
