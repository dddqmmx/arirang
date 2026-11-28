package asia.nana7mi.arirang.ui.screen.status

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import asia.nana7mi.arirang.R
import asia.nana7mi.arirang.data.diagnostics.*
import asia.nana7mi.arirang.data.status.StatusState
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RuntimeStatusScreen(state: RuntimeStatusUiState, onBack: () -> Unit, onRefresh: () -> Unit, onSelfCheck: () -> Unit) {
    var selected by rememberSaveable { mutableIntStateOf(0) }
    Scaffold(
        topBar = {
            TopAppBar(title = { Text(stringResource(R.string.diagnostics_title)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) } },
                actions = { IconButton(onClick = onRefresh, enabled = !state.loading) { Icon(Icons.Default.Refresh, stringResource(R.string.diagnostics_refresh)) } })
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            PrimaryScrollableTabRow(selectedTabIndex = selected, edgePadding = 20.dp) {
                state.features.forEachIndexed { index, feature ->
                    Tab(selected = index == selected, onClick = { selected = index }, text = { Text(stringResource(feature.feature.title)) })
                }
            }
            val feature = state.features[selected]
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                item {
                    Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(stringResource(R.string.diagnostics_observer_hint), style = MaterialTheme.typography.bodyMedium)
                            state.collectedAt?.let { Text(stringResource(R.string.diagnostics_observed_at,
                                DateFormat.getDateTimeInstance().format(Date(it))), style = MaterialTheme.typography.bodySmall) }
                            Button(onClick = onSelfCheck, enabled = !state.checking, modifier = Modifier.fillMaxWidth()) {
                                Text(stringResource(if (state.checking) R.string.diagnostics_checking else R.string.diagnostics_run))
                            }
                            state.message?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
                        }
                    }
                }
                if (state.loading) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                item {
                    val hookState = HookEvidencePolicy.summary(feature.hooks)
                    ExpandableStatus(stringResource(R.string.diagnostics_hooks), stringResource(hookLabel(hookState)), feature.feature.id + "/hooks") {
                        feature.hooks.forEach { evidence ->
                            Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("${evidence.layer.wireName} · ${evidence.producer} · ${evidence.component}", style = MaterialTheme.typography.labelLarge)
                                Text(stringResource(hookLabel(evidence.state)), color = statusColor(evidence.state == StatusState.FAILED || evidence.state == StatusState.DEGRADED))
                                if (evidence.problem != EvidenceProblem.NONE) Text(stringResource(problemLabel(evidence.problem)), style = MaterialTheme.typography.bodySmall)
                                if (evidence.detail.isNotEmpty()) Text(evidence.detail, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        if (state.unreadableFiles.isNotEmpty()) Text(stringResource(R.string.diagnostics_unreadable) + ": " + state.unreadableFiles.joinToString())
                    }
                }
                item {
                    ExpandableStatus(stringResource(R.string.diagnostics_verification), stringResource(verificationLabel(feature.comparison.state)), feature.feature.id + "/verification") {
                        Text(stringResource(R.string.diagnostics_scope_hint), style = MaterialTheme.typography.bodySmall)
                        if (feature.comparison.rows.isEmpty()) Text(stringResource(verificationLabel(feature.comparison.state)))
                        feature.comparison.rows.filter { it.state != Verification.MATCH }.forEach { row ->
                            ComparisonDetail(row)
                        }
                        val matched = feature.comparison.rows.count { it.state == Verification.MATCH }
                        if (matched > 0) Text(stringResource(R.string.diagnostics_matched_count, matched), style = MaterialTheme.typography.bodySmall)
                    }
                }

            }
        }
    }
}

@Composable
private fun ExpandableStatus(title: String, status: String, identity: String, content: @Composable () -> Unit) {
    var expanded by rememberSaveable(identity) { mutableStateOf(false) }
    Card(onClick = { expanded = !expanded }, shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.fillMaxWidth().padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleMedium)
                    Text(status, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    stringResource(if (expanded) R.string.diagnostics_collapse else R.string.diagnostics_expand))
            }
            if (expanded) { Spacer(Modifier.height(12.dp)); content() }
        }
    }
}

@Composable
private fun ComparisonDetail(row: ComparisonRow) {
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(row.key.substringAfter('/'), style = MaterialTheme.typography.labelLarge)
        Text(stringResource(verificationLabel(row.state)), color = statusColor(row.state == Verification.MISMATCH))
        Text(stringResource(R.string.diagnostics_expected, row.expected.joinToString().ifEmpty { "∅" }), style = MaterialTheme.typography.bodySmall)
        Text(stringResource(R.string.diagnostics_actual, row.actual?.joinToString()?.ifEmpty { "∅" }
            ?: stringResource(R.string.diagnostics_no_observation)), style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun statusColor(error: Boolean) = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
private fun hookLabel(state: StatusState) = when (state) {
    StatusState.OK -> R.string.diagnostics_hook_ok
    StatusState.FAILED -> R.string.diagnostics_hook_failed
    StatusState.DEGRADED -> R.string.diagnostics_hook_degraded
    StatusState.SKIPPED -> R.string.diagnostics_hook_skipped
    StatusState.UNKNOWN -> R.string.diagnostics_hook_unknown
}
private fun verificationLabel(state: Verification) = when (state) {
    Verification.NOT_RUN -> R.string.diagnostics_not_run
    Verification.MATCH -> R.string.diagnostics_match
    Verification.MISMATCH -> R.string.diagnostics_mismatch
    Verification.UNKNOWN -> R.string.diagnostics_unverified
    Verification.DISABLED -> R.string.diagnostics_disabled
    Verification.STALE -> R.string.diagnostics_config_changed
    Verification.NOT_APPLICABLE -> R.string.diagnostics_no_rules
}
private fun problemLabel(problem: EvidenceProblem) = when (problem) {
    EvidenceProblem.MISSING -> R.string.diagnostics_report_missing
    EvidenceProblem.UNREADABLE -> R.string.diagnostics_unreadable
    EvidenceProblem.OLD_BOOT -> R.string.diagnostics_old_boot
    EvidenceProblem.BOOT_UNVERIFIABLE -> R.string.diagnostics_boot_unknown
    EvidenceProblem.OLD_CONFIG -> R.string.diagnostics_old_config
    EvidenceProblem.CONFIG_ERROR -> R.string.diagnostics_config_error
    EvidenceProblem.NONE -> R.string.diagnostics_hook_unknown
}
