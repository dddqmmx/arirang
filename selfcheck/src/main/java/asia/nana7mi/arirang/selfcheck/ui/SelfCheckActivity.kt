package asia.nana7mi.arirang.selfcheck.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import asia.nana7mi.arirang.diagnostics.ObservationReport
import asia.nana7mi.arirang.diagnostics.SelfCheckContract
import asia.nana7mi.arirang.selfcheck.BuildConfig
import asia.nana7mi.arirang.selfcheck.R
import asia.nana7mi.arirang.selfcheck.checker.Check
import asia.nana7mi.arirang.selfcheck.checker.CheckRegistry
import asia.nana7mi.arirang.selfcheck.checker.ClipboardChecker
import asia.nana7mi.arirang.selfcheck.model.CheckDefinitions
import asia.nana7mi.arirang.selfcheck.report.CheckReport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The self check screen: edge-to-edge Material 3 Compose host wired to [SelfCheckViewModel].
 *
 * Also serves [SelfCheckContract.ACTION] requests from the companion Arirang manager app,
 * returning a bounded [ObservationReport] once all observation checks settle.
 */
class SelfCheckActivity : ComponentActivity() {

    private val viewModel: SelfCheckViewModel by viewModels {
        object : androidx.lifecycle.ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T {
                val requestId = intent.getStringExtra(SelfCheckContract.EXTRA_REQUEST_ID).orEmpty()
                val probeClipboard = returnObservations &&
                    intent.getBooleanExtra(SelfCheckContract.EXTRA_PROBE_CLIPBOARD, false) &&
                    requestId.isNotBlank()
                val baseChecks = if (returnObservations) CheckRegistry.observationChecks else CheckRegistry.checks
                val focusState = kotlinx.coroutines.flow.MutableStateFlow(false)
                val checks = if (probeClipboard) baseChecks + ClipboardChecker(requestId, focusState) else baseChecks
                return SelfCheckViewModel(checks, focusState) as T
            }
        }
    }

    /** The picked sections, held between the export dialog and the SAF document picker result. */
    private var pendingExport: List<Check> = emptyList()
    private val returnObservations get() = intent.action == SelfCheckContract.ACTION
    private var returning = false

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        viewModel.rerun(this)
    }

    private val createFileLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain")
    ) { uri ->
        uri?.let { writeReport(it, pendingExport) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        savedInstanceState?.getStringArrayList(STATE_PENDING_EXPORT_CHECKS)?.let { savedNames ->
            val byName = viewModel.state.value.sections.associate { it.check.javaClass.name to it.check }
            pendingExport = savedNames.mapNotNull(byName::get)
        }

        if (returnObservations && (callingPackage != BuildConfig.TARGET_PACKAGE_NAME ||
                intent.getStringExtra(SelfCheckContract.EXTRA_REQUEST_ID).isNullOrBlank())
        ) {
            finish()
            return
        }

        if (returnObservations) {
            lifecycleScope.launch {
                viewModel.state.collect { state -> maybeReturnObservationReport(state) }
            }
            if (savedInstanceState == null && viewModel.state.value.summary == null) {
                requestMissingPermissionsOrRun()
            }
        } else {
            viewModel.ensureChecked(this)
        }

        setContent {
            SelfCheckTheme {
                val state by viewModel.state.collectAsState()
                if (returnObservations) {
                    ObservingScreen(state = state)
                } else {
                    SelfCheckScreen(
                        state = state,
                        onRun = ::requestMissingPermissionsOrRun,
                        onToggleLive = { viewModel.toggleLive(it, this) },
                        onExport = { selected ->
                            pendingExport = selected
                            createFileLauncher.launch(getString(R.string.export_filename))
                        },
                        onCopyText = ::copyToClipboard,
                    )
                }
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        viewModel.setWindowFocus(hasFocus)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (pendingExport.isNotEmpty()) {
            outState.putStringArrayList(
                STATE_PENDING_EXPORT_CHECKS,
                ArrayList(pendingExport.map { it.javaClass.name })
            )
        }
    }

    private fun maybeReturnObservationReport(state: SelfCheckUiState) {
        if (!returnObservations || returning || state.running || state.summary == null) return
        returning = true
        lifecycleScope.launch {
            val document = withContext(Dispatchers.IO) {
                runCatching {
                    SelfCheckContract.encodeBounded(
                        ObservationReport(
                            intent.getStringExtra(SelfCheckContract.EXTRA_REQUEST_ID).orEmpty(),
                            packageName,
                            System.currentTimeMillis(),
                            state.sections.flatMap { it.result?.observations.orEmpty() },
                        )
                    )
                }.getOrNull()
            }
            if (document != null) {
                setResult(RESULT_OK, Intent().putExtra(SelfCheckContract.EXTRA_REPORT, document))
            } else {
                Toast.makeText(this@SelfCheckActivity, R.string.export_failed, Toast.LENGTH_SHORT).show()
            }
            finish()
        }
    }

    private fun copyToClipboard(text: String) {
        val clipboard = getSystemService(ClipboardManager::class.java) ?: return
        clipboard.setPrimaryClip(ClipData.newPlainText(getString(R.string.self_check_title), text))
    }

    /**
     * Asks for whatever the checks cannot read without and then runs them anyway — a dismissed or
     * refused request is an answer too, and each check says for itself what it could not read.
     */
    private fun requestMissingPermissionsOrRun() {
        val missing = CheckDefinitions.REQUIRED_PERMISSIONS.filter { !hasPermission(it) }
        if (missing.isEmpty()) {
            viewModel.rerun(this)
        } else {
            runCatching { permissionLauncher.launch(missing.toTypedArray()) }
                .onFailure {
                    Log.w(CheckDefinitions.PHONE_DIAG_TAG, "Failed to request missing permissions; running checks directly", it)
                    viewModel.rerun(this)
                }
        }
    }

    private fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    private fun writeReport(uri: Uri, selected: List<Check>) {
        if (selected.isEmpty()) return

        val answered = viewModel.state.value.sections.associateBy { it.check }
        val text = CheckReport.render(
            entries = selected.mapNotNull { check ->
                answered[check]?.result?.let { result -> CheckReport.Entry(getString(check.titleRes), result) }
            },
            statusLabel = getString(R.string.status_title),
        )

        lifecycleScope.launch(Dispatchers.IO) {
            val failure = runCatching {
                val stream = contentResolver.openOutputStream(uri) ?: error("no output stream")
                stream.use { it.write(text.toByteArray()) }
            }.exceptionOrNull()
            if (failure != null) {
                Log.e(CheckDefinitions.PHONE_DIAG_TAG, "Failed to export", failure)
            }
            withContext(Dispatchers.Main) {
                Toast.makeText(
                    this@SelfCheckActivity,
                    if (failure == null) R.string.export_success else R.string.export_failed,
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }

    private companion object {
        private const val STATE_PENDING_EXPORT_CHECKS = "pending_export_checks"
    }
}
