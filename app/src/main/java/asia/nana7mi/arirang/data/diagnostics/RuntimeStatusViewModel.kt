package asia.nana7mi.arirang.data.diagnostics

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import asia.nana7mi.arirang.R
import asia.nana7mi.arirang.data.config.ConfigRegistry
import asia.nana7mi.arirang.diagnostics.ObservationReport
import asia.nana7mi.arirang.diagnostics.SelfCheckContract
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.UUID

data class FeatureDiagnostics(
    val feature: DiagnosticFeature,
    val enabled: Boolean = false,
    val hooks: List<HookEvidence> = emptyList(),
    val comparison: FeatureComparison = FeatureComparison(Verification.NOT_RUN)
)
data class RuntimeStatusUiState(
    val features: List<FeatureDiagnostics> = DiagnosticFeatures.all.map { FeatureDiagnostics(it) },
    val loading: Boolean = true,
    val checking: Boolean = false,
    val message: Int? = null,
    val collectedAt: Long? = null,
    val unreadableFiles: List<String> = emptyList()
)

/** Diagnostics owns its snapshots; no hook or configuration behavior depends on this state. */
class RuntimeStatusViewModel(context: Context) : ViewModel() {
    private val context = context.applicationContext
    private val repository = RuntimeDiagnosticsRepository(this.context)
    private val mutable = MutableStateFlow(RuntimeStatusUiState())
    val state = mutable.asStateFlow()
    private var report: ObservationReport? = null
    private var reportVersions: Map<String, Long> = emptyMap()
    var pendingId: String? = null
        private set
    var pendingStartedAt = 0L
        private set
    var pendingVersions: Map<String, Long> = emptyMap()
        private set
    private var refreshJob: kotlinx.coroutines.Job? = null
    private var acceptJob: kotlinx.coroutines.Job? = null

    fun restorePending(id: String, startedAt: Long, versions: Map<String, Long>) {
        pendingId = id
        pendingStartedAt = startedAt
        pendingVersions = versions
        mutable.value = mutable.value.copy(checking = true)
    }

    fun refresh() {
        // An in-flight accept() will run update() once it finishes decoding the
        // selfcheck report; do not race with or duplicate it from onResume().
        if (acceptJob?.isActive == true) return
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch { update() }
    }

    suspend fun beginCheck(): String? {
        if (pendingId != null) return null
        mutable.value = mutable.value.copy(checking = true, message = null)
        pendingVersions = withContext(Dispatchers.IO) { ConfigRegistry.versions(context) }
        pendingStartedAt = System.currentTimeMillis()
        pendingId = UUID.randomUUID().toString()
        return pendingId
    }

    fun fail(message: Int) {
        pendingId = null
        mutable.value = mutable.value.copy(checking = false, message = message)
    }

    fun accept(document: String?) {
        val id = pendingId ?: return
        val versions = pendingVersions
        val startedAt = pendingStartedAt
        refreshJob?.cancel()
        acceptJob?.cancel()
        acceptJob = viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { document?.let(SelfCheckContract::decode) }
            if (pendingId != id) return@launch
            if (result == null || result.requestId != id || result.collectedAt < startedAt ||
                result.collectedAt > System.currentTimeMillis() + 2000L) {
                fail(R.string.diagnostics_invalid_result)
                return@launch
            }
            report = result
            reportVersions = versions
            pendingId = null
            mutable.value = mutable.value.copy(checking = false, message = null)
            update()
        }
    }

    private suspend fun update() {
        val snapshot = withContext(Dispatchers.IO) {
            val configs = (DiagnosticFeatures.all.map { it.id } + asia.nana7mi.arirang.data.config.ConfigIds.GLOBAL)
                .associateWith { id ->
                    runCatching { JSONObject(ConfigRegistry.require(id).snapshot(context)) }.getOrNull()
                }
            val runtime = repository.read(configs)
            runtime to configs
        }
        val perAppTimeZoneEnabled =
            snapshot.second[asia.nana7mi.arirang.data.config.ConfigIds.GLOBAL]
                ?.optBoolean("perAppTimeZoneEnabled") == true
        val features = DiagnosticFeatures.all.map { feature ->
            val config = snapshot.second[feature.id]
            val enabled = config?.optBoolean("enabled") == true
            val comparison = when {
                config == null -> FeatureComparison(Verification.UNKNOWN)
                report != null && reportVersions[feature.id] != config.optLong("lastModified") ->
                    if (!enabled) FeatureComparison(Verification.DISABLED) else FeatureComparison(Verification.STALE)
                else -> ObservationComparison.feature(
                    config,
                    DiagnosticExpectations.build(feature.id, config, perAppTimeZoneEnabled),
                    report
                )
            }
            FeatureDiagnostics(feature, enabled, snapshot.first.features[feature.id].orEmpty(), comparison)
        }
        mutable.value = mutable.value.copy(features = features, loading = false,
            collectedAt = report?.collectedAt, unreadableFiles = snapshot.first.problems)
    }
}
