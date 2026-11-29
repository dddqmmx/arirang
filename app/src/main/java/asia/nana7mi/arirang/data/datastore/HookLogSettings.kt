package asia.nana7mi.arirang.data.datastore

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import asia.nana7mi.arirang.data.datastore.schema.HookLogConfigSchema
import java.util.Date

object HookLogSettings {
    const val PREFS_NAME = "hook_log_settings"
    private const val KEY_PREFIX_ENABLED = "enabled_"
    private const val KEY_LAST_MODIFIED = "last_modified"

    data class Module(
        val key: String,
        val labelRes: Int
    )

    val MODULE_KEYS = listOf(
        "core",
        "clipboard",
        "gms",
        "location",
        "package_list",
        "settings",
        "sim",
        "wifi",
        "bluetooth",
        "unique_id",
        "notify"
    )

    fun isEnabled(context: Context, key: String): Boolean {
        return prefs(context).also {
            migratePrivatePrefsIfNeeded(context, it)
        }.getBoolean(prefKey(key), true)
    }

    fun setEnabled(context: Context, key: String, enabled: Boolean): Boolean {
        val saved = prefs(context)
            .edit()
            .putBoolean(prefKey(key), enabled)
            .putLong(KEY_LAST_MODIFIED, Date().time)
            .commit()
        if (saved) {
            SubmoduleConfigFiles.write(context)
        }
        return saved
    }

    fun importSchema(context: Context, schema: HookLogConfigSchema) {
        require(schema.schemaVersion in 1..HookLogConfigSchema.SCHEMA_VERSION) {
            "Unsupported hook log config schema version: ${schema.schemaVersion}"
        }
        val values = mapOf(
            "core" to schema.core,
            "clipboard" to schema.clipboard,
            "gms" to schema.gms,
            "location" to schema.location,
            "package_list" to schema.packageList,
            "settings" to schema.settings,
            "sim" to schema.sim,
            "wifi" to schema.wifi,
            "bluetooth" to schema.bluetooth,
            "unique_id" to schema.uniqueId,
            "notify" to schema.notify
        )
        val saved = prefs(context).edit().apply {
            values.forEach { (key, enabled) -> putBoolean(prefKey(key), enabled) }
            putLong(KEY_LAST_MODIFIED, Date().time)
        }.commit()
        check(saved) { "Unable to persist hook log config" }
        SubmoduleConfigFiles.write(context)
    }

    fun lastModified(context: Context): Long {
        return prefs(context).also {
            migratePrivatePrefsIfNeeded(context, it)
        }.getLong(KEY_LAST_MODIFIED, 0L)
    }

    fun buildHookSnapshot(context: Context): String {
        val prefs = prefs(context).also {
            migratePrivatePrefsIfNeeded(context, it)
        }
        return HookLogConfigSchema(
            core = prefs.getBoolean(prefKey("core"), true),
            clipboard = prefs.getBoolean(prefKey("clipboard"), true),
            gms = prefs.getBoolean(prefKey("gms"), true),
            location = prefs.getBoolean(prefKey("location"), true),
            packageList = prefs.getBoolean(prefKey("package_list"), true),
            settings = prefs.getBoolean(prefKey("settings"), true),
            sim = prefs.getBoolean(prefKey("sim"), true),
            wifi = prefs.getBoolean(prefKey("wifi"), true),
            bluetooth = prefs.getBoolean(prefKey("bluetooth"), true),
            uniqueId = prefs.getBoolean(prefKey("unique_id"), true),
            notify = prefs.getBoolean(prefKey("notify"), true),
            lastModified = prefs.getLong(KEY_LAST_MODIFIED, 0L)
        ).toJson()
    }

    private fun prefs(context: Context): SharedPreferences = try {
        @Suppress("DEPRECATION")
        context.getSharedPreferences(PREFS_NAME, Context.MODE_WORLD_READABLE)
    } catch (_: SecurityException) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    fun prefKey(key: String): String = KEY_PREFIX_ENABLED + key

    private fun migratePrivatePrefsIfNeeded(context: Context, sharedPrefs: SharedPreferences) {
        if (sharedPrefs.contains(KEY_LAST_MODIFIED)) return

        val privatePrefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (sharedPrefs === privatePrefs) return
        if (!privatePrefs.contains(KEY_LAST_MODIFIED) &&
            MODULE_KEYS.none { privatePrefs.contains(prefKey(it)) }
        ) {
            return
        }

        sharedPrefs.edit(commit = true) {
            putLong(KEY_LAST_MODIFIED, privatePrefs.getLong(KEY_LAST_MODIFIED, Date().time))
            MODULE_KEYS.forEach { key ->
                if (privatePrefs.contains(prefKey(key))) {
                    putBoolean(prefKey(key), privatePrefs.getBoolean(prefKey(key), true))
                }
            }
        }
    }
}
