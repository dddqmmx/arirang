package asia.nana7mi.arirang.ui.activity

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.os.PersistableBundle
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
        cleanupStagedClipboardProbe(viewModel.consumeStagedClipboardToken())
        if (result.resultCode == RESULT_OK) viewModel.accept(result.data?.getStringExtra(SelfCheckContract.EXTRA_REPORT))
        else viewModel.fail(R.string.diagnostics_cancelled)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (viewModel.pendingId == null) savedInstanceState?.getString("pendingId")?.let { id ->
            val versions = savedInstanceState.getBundle("pendingVersions")
            viewModel.restorePending(
                id = id,
                startedAt = savedInstanceState.getLong("pendingStartedAt"),
                versions = versions?.keySet()?.associateWith { versions.getLong(it) }.orEmpty(),
                clipboardDigest = savedInstanceState.getString("pendingClipboardDigest"),
                clipboardToken = savedInstanceState.getString("pendingClipboardToken")
            )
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
            outState.putBundle(
                "pendingVersions",
                Bundle().apply { viewModel.pendingVersions.forEach { (key, value) -> putLong(key, value) } }
            )
            viewModel.pendingClipboardDigest?.let { outState.putString("pendingClipboardDigest", it) }
            viewModel.pendingClipboardToken?.let { outState.putString("pendingClipboardToken", it) }
        }
        super.onSaveInstanceState(outState)
    }

    private fun runSelfCheck() {
        lifecycleScope.launch {
            val request = viewModel.beginCheck() ?: return@launch
            var probeClipboard = false
            if (request.probeClipboard) {
                val (digest, stagedToken) = prepareClipboardProbe(request.id)
                viewModel.attachClipboardProbe(request.id, digest, stagedToken)
                probeClipboard = digest != null
            }
            val intent = Intent(SelfCheckContract.ACTION)
                .setComponent(ComponentName(SelfCheckContract.PACKAGE, SelfCheckContract.ACTIVITY))
                .putExtra(SelfCheckContract.EXTRA_REQUEST_ID, request.id)
                .putExtra(SelfCheckContract.EXTRA_PROBE_CLIPBOARD, probeClipboard)
            try {
                selfCheck.launch(intent)
            } catch (_: ActivityNotFoundException) {
                cleanupStagedClipboardProbe(viewModel.consumeStagedClipboardToken())
                viewModel.fail(R.string.diagnostics_selfcheck_missing)
            } catch (_: SecurityException) {
                cleanupStagedClipboardProbe(viewModel.consumeStagedClipboardToken())
                viewModel.fail(R.string.diagnostics_launch_failed)
            }
        }
    }

    /**
     * Prepares a non-destructive clipboard probe for ALLOW/DENY verification.
     *
     * If the clipboard already has non-empty text, hashes it in place with [requestId] without
     * modifying the user's clipboard. Only when the clipboard is empty does it stage a sensitive
     * ephemeral probe token that [cleanupStagedClipboardProbe] clears on return.
     */
    private fun prepareClipboardProbe(requestId: String): Pair<String?, String?> {
        val clipboard = getSystemService(ClipboardManager::class.java) ?: return null to null
        val existingText = runCatching {
            val clip = clipboard.primaryClip
            if (clip != null && clip.itemCount > 0) {
                clip.getItemAt(0)?.coerceToText(this)?.toString()?.takeIf { it.isNotEmpty() }
            } else {
                null
            }
        }.getOrNull()
        if (existingText != null) {
            return SelfCheckContract.clipboardDigest(requestId, existingText) to null
        }

        val token = "arirang-probe-$requestId"
        val staged = runCatching {
            val clip = ClipData.newPlainText("arirang-diag", token).apply {
                description.extras = PersistableBundle().apply {
                    putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                }
            }
            clipboard.setPrimaryClip(clip)
            true
        }.getOrDefault(false)
        return if (staged) {
            SelfCheckContract.clipboardDigest(requestId, token) to token
        } else {
            null to null
        }
    }

    private fun cleanupStagedClipboardProbe(stagedToken: String?) {
        stagedToken ?: return
        val clipboard = getSystemService(ClipboardManager::class.java) ?: return
        runCatching {
            val current = clipboard.primaryClip
                ?.takeIf { it.itemCount > 0 }
                ?.getItemAt(0)
                ?.coerceToText(this)
                ?.toString()
            if (current == stagedToken) {
                clipboard.clearPrimaryClip()
            }
        }
    }
}
