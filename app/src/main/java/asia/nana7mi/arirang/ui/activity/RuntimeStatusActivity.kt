package asia.nana7mi.arirang.ui.activity

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import asia.nana7mi.arirang.R
import asia.nana7mi.arirang.data.diagnostics.RuntimeStatusViewModel
import asia.nana7mi.arirang.diagnostics.SelfCheckContract
import asia.nana7mi.arirang.ui.screen.status.RuntimeStatusScreen
import asia.nana7mi.arirang.ui.theme.ArirangTheme
import kotlinx.coroutines.launch

class RuntimeStatusActivity : BaseActivity() {
    private val viewModel: RuntimeStatusViewModel by viewModels {
        object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = RuntimeStatusViewModel(applicationContext) as T
        }
    }
    private val selfCheck = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) viewModel.accept(result.data?.getStringExtra(SelfCheckContract.EXTRA_REPORT))
        else viewModel.fail(R.string.diagnostics_cancelled)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (viewModel.pendingId == null) savedInstanceState?.getString("pendingId")?.let { id ->
            val versions = savedInstanceState.getBundle("pendingVersions")
            viewModel.restorePending(id, savedInstanceState.getLong("pendingStartedAt"),
                versions?.keySet()?.associateWith { versions.getLong(it) }.orEmpty())
        }
        setContent {
            val state by viewModel.state.collectAsState()
            ArirangTheme {
                RuntimeStatusScreen(state, { finish() }, viewModel::refresh, ::runSelfCheck)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.refresh()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        viewModel.pendingId?.let { id ->
            outState.putString("pendingId", id)
            outState.putLong("pendingStartedAt", viewModel.pendingStartedAt)
            outState.putBundle("pendingVersions", Bundle().apply { viewModel.pendingVersions.forEach { (key, value) -> putLong(key, value) } })
        }
        super.onSaveInstanceState(outState)
    }

    private fun runSelfCheck() {
        lifecycleScope.launch {
            val id = viewModel.beginCheck() ?: return@launch
            val intent = Intent(SelfCheckContract.ACTION)
                .setComponent(ComponentName(SelfCheckContract.PACKAGE, SelfCheckContract.ACTIVITY))
                .putExtra(SelfCheckContract.EXTRA_REQUEST_ID, id)
            try {
                selfCheck.launch(intent)
            } catch (_: ActivityNotFoundException) {
                viewModel.fail(R.string.diagnostics_selfcheck_missing)
            } catch (_: SecurityException) {
                viewModel.fail(R.string.diagnostics_launch_failed)
            }
        }
    }
}
