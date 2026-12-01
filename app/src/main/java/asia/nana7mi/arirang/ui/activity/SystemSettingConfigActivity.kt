package asia.nana7mi.arirang.ui.activity

import android.os.Bundle
import androidx.compose.material3.ExperimentalMaterial3Api
import asia.nana7mi.arirang.data.datastore.GlobalConfigPrefs
import asia.nana7mi.arirang.data.datastore.SystemSettingPrefs
import asia.nana7mi.arirang.ui.screen.systemsetting.SystemSettingConfigScreen

class SystemSettingConfigActivity : BaseActivity() {
    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val perAppTimeZoneEnabled = GlobalConfigPrefs.loadConfig(this).perAppTimeZoneEnabled
        setConfigScreenContent(
            load = { SystemSettingPrefs.loadConfig(this) },
            save = { SystemSettingPrefs.saveConfig(this, it) },
            screen = { initialConfig, onBack, onSave ->
                SystemSettingConfigScreen(
                    initialConfig = initialConfig,
                    perAppTimeZoneEnabled = perAppTimeZoneEnabled,
                    onBack = onBack,
                    onSave = onSave
                )
            }
        )
    }
}
