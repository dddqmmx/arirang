package asia.nana7mi.arirang.ui.screen.status

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Sensors
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SimCard
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.VpnLock
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import asia.nana7mi.arirang.R
import asia.nana7mi.arirang.data.config.ConfigIds
import asia.nana7mi.arirang.data.diagnostics.*
import asia.nana7mi.arirang.data.status.StatusLayer
import asia.nana7mi.arirang.data.status.StatusState
import asia.nana7mi.arirang.diagnostics.ObservationProblems
import java.text.DateFormat
import java.util.Date

private enum class StatusFilter { ALL, ISSUES, ENABLED }

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun RuntimeStatusScreen(
    state: RuntimeStatusUiState,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onSelfCheck: () -> Unit
) {
    var filter by rememberSaveable { mutableStateOf(StatusFilter.ALL) }
    val expandedIds = remember { mutableStateMapOf<String, Boolean>() }

    val overview = remember(state.features) { FeatureDiagnosticsPolicy.overview(state.features) }

    val visibleFeatures = remember(state.features, filter) {
        when (filter) {
            StatusFilter.ALL -> state.features
            StatusFilter.ISSUES -> state.features.filter(FeatureDiagnosticsPolicy::hasIssue)
            StatusFilter.ENABLED -> state.features.filter { it.enabled }
        }
    }
    val anyExpanded = visibleFeatures.any { expandedIds[it.feature.id] == true }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.diagnostics_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
                    }
                },
                actions = {
                    IconButton(onClick = onRefresh, enabled = !state.loading) {
                        Icon(Icons.Default.Refresh, stringResource(R.string.diagnostics_refresh))
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item(key = "overview") {
                OverviewCard(
                    state = state,
                    overview = overview,
                    onSelfCheck = onSelfCheck
                )
            }

            if (state.loading) {
                item(key = "loading") {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            }

            item(key = "filters") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        FilterChip(
                            selected = filter == StatusFilter.ALL,
                            onClick = { filter = StatusFilter.ALL },
                            label = { Text(stringResource(R.string.diagnostics_filter_all, state.features.size)) }
                        )
                        FilterChip(
                            selected = filter == StatusFilter.ISSUES,
                            onClick = { filter = StatusFilter.ISSUES },
                            label = { Text(stringResource(R.string.diagnostics_filter_issues, overview.issues)) }
                        )
                        FilterChip(
                            selected = filter == StatusFilter.ENABLED,
                            onClick = { filter = StatusFilter.ENABLED },
                            label = { Text(stringResource(R.string.diagnostics_filter_enabled, overview.enabled)) }
                        )
                    }
                    if (visibleFeatures.isNotEmpty()) {
                        TextButton(
                            onClick = {
                                val expand = !anyExpanded
                                visibleFeatures.forEach { expandedIds[it.feature.id] = expand }
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = stringResource(
                                    if (anyExpanded) R.string.diagnostics_collapse_all
                                    else R.string.diagnostics_expand_all
                                ),
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1
                            )
                        }
                    }
                }
            }

            if (visibleFeatures.isEmpty() && !state.loading) {
                item(key = "empty") {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = stringResource(R.string.diagnostics_filter_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(20.dp)
                        )
                    }
                }
            } else {
                items(visibleFeatures, key = { it.feature.id }) { item ->
                    val expanded = expandedIds[item.feature.id] == true
                    FeatureStatusRowCard(
                        item = item,
                        expanded = expanded,
                        onToggle = { expandedIds[item.feature.id] = !expanded }
                    )
                }
            }
        }
    }
}

@Composable
private fun OverviewCard(
    state: RuntimeStatusUiState,
    overview: DiagnosticsOverview,
    onSelfCheck: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SummaryMetric(
                    label = stringResource(R.string.diagnostics_summary_ok),
                    value = overview.verified.toString(),
                    valueColor = if (overview.verified > 0) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.weight(1f)
                )
                SummaryMetric(
                    label = stringResource(R.string.diagnostics_summary_issues),
                    value = overview.issues.toString(),
                    valueColor = if (overview.issues > 0) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.weight(1f)
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SummaryMetric(
                    label = stringResource(R.string.diagnostics_summary_pending),
                    value = overview.pendingVerification.toString(),
                    valueColor = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
                SummaryMetric(
                    label = stringResource(R.string.diagnostics_summary_enabled),
                    value = "${overview.enabled}/${overview.total}",
                    valueColor = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
            }

            Text(
                text = state.collectedAt?.let {
                    stringResource(
                        R.string.diagnostics_observed_at,
                        DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM).format(Date(it))
                    )
                } ?: stringResource(R.string.diagnostics_observer_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Button(
                onClick = onSelfCheck,
                enabled = !state.checking,
                modifier = Modifier.fillMaxWidth()
            ) {
                if (state.checking) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp
                    )
                    Spacer(Modifier.width(8.dp))
                } else {
                    Icon(
                        imageVector = Icons.Default.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                }
                Text(stringResource(if (state.checking) R.string.diagnostics_checking else R.string.diagnostics_run))
            }

            state.message?.let {
                Text(
                    text = stringResource(it),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            if (state.unreadableFiles.isNotEmpty()) {
                Text(
                    text = "${stringResource(R.string.diagnostics_unreadable)}: ${state.unreadableFiles.joinToString()}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}

@Composable
private fun SummaryMetric(
    label: String,
    value: String,
    valueColor: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = value,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = valueColor
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FeatureStatusRowCard(
    item: FeatureDiagnostics,
    expanded: Boolean,
    onToggle: () -> Unit
) {
    val hookState = HookEvidencePolicy.summary(item.hooks)
    val hasIssue = FeatureDiagnosticsPolicy.hasIssue(item)
    val isCritical = hookState == StatusState.FAILED || item.comparison.state == Verification.MISMATCH
    val iconTint = when {
        isCritical -> MaterialTheme.colorScheme.error
        hasIssue -> MaterialTheme.colorScheme.tertiary
        item.enabled -> MaterialTheme.colorScheme.secondary
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val border = if (isCritical) {
        BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.35f))
    } else null

    Card(
        onClick = onToggle,
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = border,
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = featureIcon(item.feature.id),
                    contentDescription = null,
                    modifier = Modifier.size(22.dp),
                    tint = iconTint
                )
                Text(
                    text = stringResource(item.feature.title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = stringResource(
                        if (item.enabled) R.string.diagnostics_feature_enabled
                        else R.string.diagnostics_feature_disabled
                    ),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (item.enabled) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                    }
                )
                Icon(
                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = stringResource(
                        if (expanded) R.string.diagnostics_collapse else R.string.diagnostics_expand
                    ),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                StatusPill(
                    text = stringResource(R.string.diagnostics_badge_hook, stringResource(hookLabel(hookState))),
                    dotColor = hookStateColor(hookState),
                    textColor = hookPillTextColor(hookState)
                )
                StatusPill(
                    text = verificationBadgeText(item.comparison),
                    dotColor = verificationStateColor(item.comparison.state),
                    textColor = verificationPillTextColor(item.comparison.state)
                )
            }

            if (!expanded) {
                val issueHint = inlineIssueSummary(item)
                if (issueHint != null) {
                    Text(
                        text = issueHint,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (isCritical) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = stringResource(R.string.diagnostics_hooks),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        item.hooks.forEach { evidence ->
                            HookEvidenceLine(evidence)
                        }
                    }

                    if (item.enabled || item.comparison.rows.isNotEmpty()) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = stringResource(R.string.diagnostics_verification),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = stringResource(R.string.diagnostics_scope_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (item.comparison.rows.isEmpty()) {
                                Text(
                                    text = stringResource(verificationLabel(item.comparison.state)),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            } else {
                                val mismatched = item.comparison.rows.filter { it.state == Verification.MISMATCH }
                                val unverified = item.comparison.rows.filter { it.state == Verification.UNKNOWN }
                                val restricted = item.comparison.rows.filter { it.state == Verification.RESTRICTED }
                                val matched = item.comparison.rows.count { it.state == Verification.MATCH }
                                (mismatched + unverified + restricted).forEach { row ->
                                    ComparisonDetail(row)
                                }
                                if (matched > 0) {
                                    Text(
                                        text = stringResource(R.string.diagnostics_matched_count, matched),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusPill(text: String, dotColor: Color, textColor: Color) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(dotColor)
            )
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall,
                color = textColor
            )
        }
    }
}

@Composable
private fun HookEvidenceLine(evidence: HookEvidence) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(hookStateColor(evidence.state))
            )
            Text(
                text = "${evidence.layer.wireName} · ${evidence.producer} · ${evidence.component}",
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = stringResource(hookLabel(evidence.state)),
                style = MaterialTheme.typography.labelSmall,
                color = when (evidence.state) {
                    StatusState.SKIPPED -> MaterialTheme.colorScheme.onSurfaceVariant
                    else -> hookStateColor(evidence.state)
                }
            )
        }
        if (evidence.problem != EvidenceProblem.NONE) {
            Text(
                text = stringResource(problemLabel(evidence.problem)),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(start = 15.dp)
            )
        }
        if (evidence.generatedAt > 0L) {
            val formattedTime = DateFormat.getTimeInstance(DateFormat.MEDIUM).format(Date(evidence.generatedAt))
            val snapshotLabel = when {
                evidence.layer == StatusLayer.SHELL -> stringResource(R.string.diagnostics_shell_snapshot_time, formattedTime)
                evidence.pid > 0 -> stringResource(R.string.diagnostics_snapshot_pid_time, evidence.pid, formattedTime)
                else -> stringResource(R.string.diagnostics_snapshot_time, formattedTime)
            }
            Text(
                text = snapshotLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 15.dp)
            )
        }
        if (evidence.detail.isNotEmpty()) {
            Text(
                text = evidence.detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 15.dp)
            )
        }
    }
}

@Composable
private fun ComparisonDetail(row: ComparisonRow) {
    val isMismatch = row.state == Verification.MISMATCH
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (isMismatch) {
            MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f)
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        },
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = row.key.substringAfter('/'),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    text = stringResource(verificationLabel(row.state)),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isMismatch) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (row.expected.isNotEmpty() || row.state != Verification.RESTRICTED) {
                Text(
                    text = stringResource(R.string.diagnostics_expected, row.expected.joinToString().ifEmpty { "∅" }),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            val actualText = when {
                row.problem.isNotEmpty() -> stringResource(observationProblemLabel(row.problem))
                row.actual == null -> stringResource(R.string.diagnostics_no_observation)
                else -> row.actual.joinToString().ifEmpty { "∅" }
            }
            Text(
                text = stringResource(R.string.diagnostics_actual, actualText),
                style = MaterialTheme.typography.bodySmall,
                color = if (isMismatch) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun verificationBadgeText(comparison: FeatureComparison): String {
    val rows = comparison.rows
    val matched = rows.count { it.state == Verification.MATCH }
    val restricted = rows.count { it.state == Verification.RESTRICTED }
    val observableTotal = rows.size - restricted
    return when (comparison.state) {
        Verification.MATCH -> when {
            rows.isNotEmpty() && restricted > 0 -> stringResource(
                R.string.diagnostics_badge_check_observable_restricted,
                stringResource(R.string.diagnostics_observable_match_short),
                matched,
                observableTotal,
                restricted
            )
            rows.isNotEmpty() -> stringResource(
                R.string.diagnostics_badge_check_ratio,
                stringResource(verificationShortLabel(comparison.state)),
                matched,
                rows.size
            )
            else -> stringResource(R.string.diagnostics_badge_check, stringResource(verificationShortLabel(comparison.state)))
        }
        Verification.PARTIAL, Verification.MISMATCH -> if (rows.isNotEmpty()) {
            stringResource(
                R.string.diagnostics_badge_check_ratio,
                stringResource(verificationShortLabel(comparison.state)),
                matched,
                if (restricted > 0 && observableTotal > 0) observableTotal else rows.size
            )
        } else {
            stringResource(R.string.diagnostics_badge_check, stringResource(verificationShortLabel(comparison.state)))
        }
        else -> stringResource(R.string.diagnostics_badge_check, stringResource(verificationShortLabel(comparison.state)))
    }
}

@Composable
private fun inlineIssueSummary(item: FeatureDiagnostics): String? {
    val mismatch = item.comparison.rows.firstOrNull { it.state == Verification.MISMATCH }
    if (mismatch != null) {
        val field = mismatch.key.substringAfter('/')
        val expected = mismatch.expected.joinToString().ifEmpty { "∅" }
        val actual = mismatch.actual?.joinToString()?.ifEmpty { "∅" } ?: "∅"
        return "$field · ${stringResource(R.string.diagnostics_expected, expected)} / ${stringResource(R.string.diagnostics_actual, actual)}"
    }
    val brokenHook = item.hooks.firstOrNull {
        it.state == StatusState.FAILED || it.state == StatusState.DEGRADED || it.problem != EvidenceProblem.NONE
    }
    if (brokenHook != null) {
        val reason = when {
            brokenHook.problem != EvidenceProblem.NONE -> stringResource(problemLabel(brokenHook.problem))
            brokenHook.detail.isNotEmpty() -> brokenHook.detail
            else -> stringResource(hookLabel(brokenHook.state))
        }
        return "${brokenHook.layer.wireName} · ${brokenHook.producer} · ${brokenHook.component}：$reason"
    }
    if (item.comparison.state == Verification.STALE) {
        return stringResource(R.string.diagnostics_config_changed)
    }
    if (item.comparison.state == Verification.UNKNOWN || item.comparison.state == Verification.PARTIAL) {
        val unknownRow = item.comparison.rows.firstOrNull { it.state == Verification.UNKNOWN }
        if (unknownRow != null) {
            val field = unknownRow.key.substringAfter('/')
            val reason = stringResource(observationProblemLabel(unknownRow.problem))
            return "$field · $reason"
        }
        return stringResource(R.string.diagnostics_unverified)
    }
    if (item.comparison.state == Verification.RESTRICTED) {
        val restrictedRow = item.comparison.rows.firstOrNull { it.state == Verification.RESTRICTED }
        if (restrictedRow != null && restrictedRow.problem.isNotEmpty()) {
            return stringResource(observationProblemLabel(restrictedRow.problem))
        }
        return stringResource(R.string.diagnostics_restricted)
    }
    return null
}

private fun featureIcon(featureId: String): ImageVector = when (featureId) {
    ConfigIds.CLIPBOARD -> Icons.Default.ContentPaste
    ConfigIds.PACKAGE_LIST -> Icons.Default.Apps
    ConfigIds.SENSOR -> Icons.Default.Sensors
    ConfigIds.BLUETOOTH -> Icons.Default.Bluetooth
    ConfigIds.WIFI -> Icons.Default.Wifi
    ConfigIds.SIM -> Icons.Default.SimCard
    ConfigIds.LOCATION -> Icons.Default.MyLocation
    ConfigIds.DEVICE_INFO -> Icons.Default.Smartphone
    ConfigIds.UNIQUE_IDENTIFIER -> Icons.Default.Fingerprint
    ConfigIds.VPN_STATUS -> Icons.Default.VpnLock
    ConfigIds.SYSTEM_SETTING -> Icons.Default.Settings
    else -> Icons.Default.Settings
}

@Composable
private fun hookStateColor(state: StatusState): Color = when (state) {
    StatusState.OK -> MaterialTheme.colorScheme.primary
    StatusState.FAILED -> MaterialTheme.colorScheme.error
    StatusState.DEGRADED, StatusState.UNKNOWN -> MaterialTheme.colorScheme.tertiary
    StatusState.SKIPPED -> MaterialTheme.colorScheme.outline
}

@Composable
private fun hookPillTextColor(state: StatusState): Color = when (state) {
    StatusState.FAILED -> MaterialTheme.colorScheme.error
    StatusState.SKIPPED -> MaterialTheme.colorScheme.onSurfaceVariant
    else -> MaterialTheme.colorScheme.onSurface
}

@Composable
private fun verificationStateColor(state: Verification): Color = when (state) {
    Verification.MATCH, Verification.PARTIAL -> MaterialTheme.colorScheme.primary
    Verification.MISMATCH -> MaterialTheme.colorScheme.error
    Verification.STALE, Verification.UNKNOWN -> MaterialTheme.colorScheme.tertiary
    Verification.RESTRICTED, Verification.NOT_RUN, Verification.DISABLED, Verification.NOT_APPLICABLE ->
        MaterialTheme.colorScheme.outline
}

@Composable
private fun verificationPillTextColor(state: Verification): Color = when (state) {
    Verification.MISMATCH -> MaterialTheme.colorScheme.error
    Verification.RESTRICTED, Verification.NOT_RUN, Verification.DISABLED, Verification.NOT_APPLICABLE ->
        MaterialTheme.colorScheme.onSurfaceVariant
    else -> MaterialTheme.colorScheme.onSurface
}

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
    Verification.PARTIAL -> R.string.diagnostics_partial
    Verification.MISMATCH -> R.string.diagnostics_mismatch
    Verification.RESTRICTED -> R.string.diagnostics_restricted
    Verification.UNKNOWN -> R.string.diagnostics_unverified
    Verification.DISABLED -> R.string.diagnostics_disabled
    Verification.STALE -> R.string.diagnostics_config_changed
    Verification.NOT_APPLICABLE -> R.string.diagnostics_no_rules
}

private fun verificationShortLabel(state: Verification) = when (state) {
    Verification.NOT_RUN -> R.string.diagnostics_not_run_short
    Verification.MATCH -> R.string.diagnostics_match
    Verification.PARTIAL -> R.string.diagnostics_partial
    Verification.MISMATCH -> R.string.diagnostics_mismatch
    Verification.RESTRICTED -> R.string.diagnostics_restricted_short
    Verification.UNKNOWN -> R.string.diagnostics_unverified
    Verification.DISABLED -> R.string.diagnostics_feature_disabled
    Verification.STALE -> R.string.diagnostics_config_changed_short
    Verification.NOT_APPLICABLE -> R.string.diagnostics_no_rules_short
}

private fun observationProblemLabel(problem: String): Int = when (problem) {
    ObservationProblems.PLATFORM_RESTRICTED -> R.string.diagnostics_problem_platform_restricted
    ObservationProblems.PERMISSION_DENIED -> R.string.diagnostics_problem_permission_denied
    ObservationProblems.UNSUPPORTED_HAL -> R.string.diagnostics_problem_unsupported_hal
    ObservationProblems.FEATURE_OFF -> R.string.diagnostics_problem_feature_off
    ObservationProblems.SENSOR_ABSENT -> R.string.diagnostics_problem_sensor_absent
    ObservationProblems.NO_SIGNAL -> R.string.diagnostics_problem_no_signal
    ObservationProblems.GMS_UNAVAILABLE -> R.string.diagnostics_problem_gms_unavailable
    ObservationProblems.SLOT_ABSENT -> R.string.diagnostics_problem_slot_absent
    ObservationProblems.TRUNCATED -> R.string.diagnostics_problem_truncated
    ObservationProblems.INTERACTIVE_POLICY -> R.string.diagnostics_problem_interactive_policy
    else -> R.string.diagnostics_no_observation
}

private fun problemLabel(problem: EvidenceProblem) = when (problem) {
    EvidenceProblem.MISSING -> R.string.diagnostics_report_missing
    EvidenceProblem.UNREADABLE -> R.string.diagnostics_unreadable
    EvidenceProblem.OLD_BOOT -> R.string.diagnostics_old_boot
    EvidenceProblem.BOOT_UNVERIFIABLE -> R.string.diagnostics_boot_unknown
    EvidenceProblem.STALE_PROCESS -> R.string.diagnostics_stale_process
    EvidenceProblem.OLD_CONFIG -> R.string.diagnostics_old_config
    EvidenceProblem.CONFIG_ERROR -> R.string.diagnostics_config_error
    EvidenceProblem.CONFIG_UNKNOWN -> R.string.diagnostics_config_unknown
    EvidenceProblem.NONE -> R.string.diagnostics_hook_unknown
}
