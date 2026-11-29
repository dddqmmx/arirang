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
import asia.nana7mi.arirang.data.status.StatusState
import asia.nana7mi.arirang.ui.theme.StatusDegraded
import asia.nana7mi.arirang.ui.theme.StatusFailed
import asia.nana7mi.arirang.ui.theme.StatusOk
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

    val issueCount = remember(state.features) { state.features.count(::hasFeatureIssue) }
    val enabledCount = remember(state.features) { state.features.count { it.enabled } }
    val healthyCount = state.features.size - issueCount

    val visibleFeatures = remember(state.features, filter) {
        when (filter) {
            StatusFilter.ALL -> state.features
            StatusFilter.ISSUES -> state.features.filter(::hasFeatureIssue)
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
                    healthyCount = healthyCount,
                    issueCount = issueCount,
                    enabledCount = enabledCount,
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
                            label = { Text(stringResource(R.string.diagnostics_filter_issues, issueCount)) }
                        )
                        FilterChip(
                            selected = filter == StatusFilter.ENABLED,
                            onClick = { filter = StatusFilter.ENABLED },
                            label = { Text(stringResource(R.string.diagnostics_filter_enabled, enabledCount)) }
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
    healthyCount: Int,
    issueCount: Int,
    enabledCount: Int,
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
                    value = healthyCount.toString(),
                    accent = StatusOk,
                    modifier = Modifier.weight(1f)
                )
                SummaryMetric(
                    label = stringResource(R.string.diagnostics_summary_issues),
                    value = issueCount.toString(),
                    accent = if (issueCount > 0) StatusFailed else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                SummaryMetric(
                    label = stringResource(R.string.diagnostics_summary_enabled),
                    value = "$enabledCount/${state.features.size}",
                    accent = MaterialTheme.colorScheme.primary,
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
    accent: Color,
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
                color = accent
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
    val hasIssue = hasFeatureIssue(item)
    val isCritical = hookState == StatusState.FAILED || item.comparison.state == Verification.MISMATCH
    val accent = when {
        isCritical -> StatusFailed
        hasIssue -> StatusDegraded
        hookState == StatusState.OK || item.comparison.state == Verification.MATCH || item.comparison.state == Verification.PARTIAL -> StatusOk
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val border = if (hasIssue) {
        BorderStroke(1.dp, accent.copy(alpha = 0.35f))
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
                    tint = accent
                )
                Text(
                    text = stringResource(item.feature.title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = if (item.enabled) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHighest
                    }
                ) {
                    Text(
                        text = stringResource(
                            if (item.enabled) R.string.diagnostics_feature_enabled
                            else R.string.diagnostics_feature_disabled
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (item.enabled) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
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
                    dotColor = hookStateColor(hookState)
                )
                StatusPill(
                    text = verificationBadgeText(item.comparison),
                    dotColor = verificationStateColor(item.comparison.state)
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
                                val matched = item.comparison.rows.count { it.state == Verification.MATCH }
                                (mismatched + unverified).forEach { row ->
                                    ComparisonDetail(row)
                                }
                                if (matched > 0) {
                                    Text(
                                        text = stringResource(R.string.diagnostics_matched_count, matched),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = StatusOk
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
private fun StatusPill(text: String, dotColor: Color) {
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
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(dotColor)
            )
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurface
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
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(hookStateColor(evidence.state))
            )
            Text(
                text = "${evidence.layer.wireName} · ${evidence.producer} · ${evidence.component}",
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = stringResource(hookLabel(evidence.state)),
                style = MaterialTheme.typography.labelSmall,
                color = hookStateColor(evidence.state)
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
            Text(
                text = stringResource(R.string.diagnostics_expected, row.expected.joinToString().ifEmpty { "∅" }),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = stringResource(
                    R.string.diagnostics_actual,
                    row.actual?.joinToString()?.ifEmpty { "∅" }
                        ?: stringResource(R.string.diagnostics_no_observation)
                ),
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
    return when (comparison.state) {
        Verification.MATCH, Verification.PARTIAL, Verification.MISMATCH -> if (rows.isNotEmpty()) {
            stringResource(
                R.string.diagnostics_badge_check_ratio,
                stringResource(verificationShortLabel(comparison.state)),
                matched,
                rows.size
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
    if (item.comparison.state == Verification.UNKNOWN) {
        return stringResource(R.string.diagnostics_unverified)
    }
    return null
}

private fun hasFeatureIssue(item: FeatureDiagnostics): Boolean {
    val hookState = HookEvidencePolicy.summary(item.hooks)
    if (hookState == StatusState.FAILED || hookState == StatusState.DEGRADED || hookState == StatusState.UNKNOWN) {
        return true
    }
    if (item.hooks.any { it.problem != EvidenceProblem.NONE }) return true
    return item.comparison.state == Verification.MISMATCH ||
        item.comparison.state == Verification.STALE ||
        item.comparison.state == Verification.UNKNOWN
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
    StatusState.OK -> StatusOk
    StatusState.FAILED -> StatusFailed
    StatusState.DEGRADED -> StatusDegraded
    StatusState.UNKNOWN -> StatusDegraded
    StatusState.SKIPPED -> MaterialTheme.colorScheme.onSurfaceVariant
}

@Composable
private fun verificationStateColor(state: Verification): Color = when (state) {
    Verification.MATCH -> StatusOk
    Verification.PARTIAL -> StatusOk
    Verification.MISMATCH -> StatusFailed
    Verification.STALE -> StatusDegraded
    Verification.UNKNOWN -> StatusDegraded
    Verification.NOT_RUN, Verification.DISABLED, Verification.NOT_APPLICABLE ->
        MaterialTheme.colorScheme.onSurfaceVariant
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
    Verification.UNKNOWN -> R.string.diagnostics_unverified
    Verification.DISABLED -> R.string.diagnostics_feature_disabled
    Verification.STALE -> R.string.diagnostics_config_changed_short
    Verification.NOT_APPLICABLE -> R.string.diagnostics_no_rules_short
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
