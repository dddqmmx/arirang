package asia.nana7mi.arirang.ui.activity

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import asia.nana7mi.arirang.data.datastore.GlobalConfigPrefs
import asia.nana7mi.arirang.data.status.RuntimeStatusRepository
import asia.nana7mi.arirang.ui.screen.status.RuntimeStatusScreen
import asia.nana7mi.arirang.ui.theme.ArirangTheme
import kotlinx.coroutines.launch

/**
 * Hosts the runtime-status page.
 *
 * Opening the page is what tells hook processes their status is worth
 * collecting, so that is recorded here once, before the first read.
 */
class RuntimeStatusActivity : BaseActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        GlobalConfigPrefs.markStatusRequested(this)
        setContent {
            ArirangTheme {
                val scope = rememberCoroutineScope()
                val snapshot by RuntimeStatusRepository.snapshot.collectAsState()
                val unreadable by RuntimeStatusRepository.unreadable.collectAsState()

                LaunchedEffect(Unit) {
                    RuntimeStatusRepository.refresh(this@RuntimeStatusActivity)
                }

                RuntimeStatusScreen(
                    snapshot = snapshot,
                    unreadableCount = unreadable.size,
                    onBack = { finish() },
                    onRefresh = {
                        scope.launch {
                            RuntimeStatusRepository.refresh(this@RuntimeStatusActivity)
                        }
                    }
                )
            }
        }
    }
}
