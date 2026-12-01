package asia.nana7mi.arirang.selfcheck.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.Lan
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Sensors
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SimCard
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.VpnLock
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import asia.nana7mi.arirang.selfcheck.R
import asia.nana7mi.arirang.selfcheck.checker.Check
import asia.nana7mi.arirang.selfcheck.model.CheckState
import asia.nana7mi.arirang.selfcheck.run.CheckSummary

enum class CheckCategory(val titleRes: Int) {
    DEVICE(R.string.self_check_category_device),
    SYSTEM(R.string.self_check_category_system),
    NETWORK(R.string.self_check_category_network),
    APPS(R.string.self_check_category_apps),
}

fun categoryForCheck(check: Check): CheckCategory = when (check.titleRes) {
    R.string.self_check_unique_title,
    R.string.self_check_build_title,
    R.string.self_check_props_title,
    R.string.self_check_drm_title,
    R.string.self_check_settings_title,
    R.string.self_check_rawfiles_title,
    -> CheckCategory.DEVICE

    R.string.self_check_timezone_title,
    R.string.self_check_locale_title,
    R.string.self_check_sensors_title,
    R.string.self_check_sensor_precision_title,
    -> CheckCategory.SYSTEM

    R.string.self_check_location_title,
    R.string.self_check_wifi_title,
    R.string.self_check_network_title,
    R.string.self_check_vpn_title,
    R.string.self_check_bluetooth_title,
    R.string.self_check_telephony_title,
    R.string.self_check_sim_title,
    -> CheckCategory.NETWORK

    R.string.self_check_apps_title,
    R.string.self_check_accounts_title,
    -> CheckCategory.APPS

    else -> CheckCategory.DEVICE
}

fun iconForCheck(check: Check): ImageVector = when (check.titleRes) {
    R.string.self_check_unique_title -> Icons.Default.Fingerprint
    R.string.self_check_build_title -> Icons.Default.Smartphone
    R.string.self_check_props_title -> Icons.Default.Tune
    R.string.self_check_timezone_title -> Icons.Default.Schedule
    R.string.self_check_locale_title -> Icons.Default.Language
    R.string.self_check_rawfiles_title -> Icons.Default.Memory
    R.string.self_check_telephony_title -> Icons.Default.Call
    R.string.self_check_sim_title -> Icons.Default.SimCard
    R.string.self_check_drm_title -> Icons.Default.Lock
    R.string.self_check_settings_title -> Icons.Default.Settings
    R.string.self_check_sensors_title -> Icons.Default.Sensors
    R.string.self_check_sensor_precision_title -> Icons.Default.Speed
    R.string.self_check_apps_title -> Icons.Default.Apps
    R.string.self_check_location_title -> Icons.Default.MyLocation
    R.string.self_check_wifi_title -> Icons.Default.Wifi
    R.string.self_check_accounts_title -> Icons.Default.AccountCircle
    R.string.self_check_network_title -> Icons.Default.Lan
    R.string.self_check_vpn_title -> Icons.Default.VpnLock
    R.string.self_check_bluetooth_title -> Icons.Default.Bluetooth
    else -> Icons.Default.VerifiedUser
}

@Composable
private fun iconTintForState(state: CheckState?): Color = when (state) {
    CheckState.LEAKED -> MaterialTheme.colorScheme.error
    CheckState.VISIBLE -> MaterialTheme.colorScheme.primary
    CheckState.BLOCKED, null -> MaterialTheme.colorScheme.onSurfaceVariant
}

/** Top summary card matching Arirang's flat surfaceContainer card style. */
@Composable
fun SummaryCard(
    summary: CheckSummary?,
    running: Boolean,
    onRun: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val hasLeak = !running && (summary?.leaked ?: 0) > 0
    val containerColor = if (hasLeak) {
        MaterialTheme.colorScheme.errorContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainer
    }
    val titleColor = if (hasLeak) {
        MaterialTheme.colorScheme.onErrorContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    val bodyColor = if (hasLeak) {
        MaterialTheme.colorScheme.onErrorContainer
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = containerColor),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.self_check_summary_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = titleColor,
            )

            val subtitle = when {
                summary == null -> stringResource(R.string.self_check_summary_idle)
                running && summary.settled == 0 -> stringResource(R.string.self_check_summary_running)
                running -> stringResource(
                    R.string.self_check_summary_running_progress,
                    summary.settled,
                    summary.total,
                )
                summary.leaked > 0 -> stringResource(
                    R.string.self_check_summary_result_leak,
                    summary.visible,
                    summary.blocked,
                    summary.leaked,
                )
                else -> stringResource(
                    R.string.self_check_summary_result,
                    summary.visible,
                    summary.blocked,
                )
            }
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = bodyColor,
            )

            if (running) {
                if (summary != null && summary.total > 0 && summary.settled > 0) {
                    LinearProgressIndicator(
                        progress = { summary.settled.toFloat() / summary.total.toFloat() },
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }

            Button(
                onClick = onRun,
                enabled = !running,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = stringResource(
                        when {
                            running -> R.string.self_check_status_checking
                            summary == null -> R.string.self_check_run
                            else -> R.string.self_check_run_again
                        }
                    )
                )
            }
        }
    }
}

/** Category header + single flat surfaceContainer card containing native list rows. */
@Composable
fun CategorySectionCard(
    category: CheckCategory,
    sections: List<SectionState>,
    running: Boolean,
    selectedTitleRes: Int?,
    onSelect: (SectionState) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = stringResource(category.titleRes),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(start = 4.dp),
        )
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainer,
            ),
            elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                sections.forEachIndexed { index, section ->
                    CheckListRow(
                        section = section,
                        running = running,
                        selected = selectedTitleRes == section.check.titleRes,
                        onClick = { onSelect(section) },
                    )
                    if (index < sections.lastIndex) {
                        HorizontalDivider(
                            thickness = 0.5.dp,
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                            modifier = Modifier.padding(start = 54.dp, end = 16.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CheckListRow(
    section: SectionState,
    running: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val result = section.result
    val state = result?.state
    val isLeaked = state == CheckState.LEAKED
    val statusText = result?.status ?: stringResource(
        if (running) R.string.self_check_status_checking else R.string.self_check_waiting
    )

    val rowBg = if (selected) {
        MaterialTheme.colorScheme.surfaceContainerHighest
    } else {
        Color.Transparent
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(rowBg)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(
            imageVector = iconForCheck(section.check),
            contentDescription = null,
            tint = iconTintForState(state),
            modifier = Modifier.size(22.dp),
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = stringResource(section.check.titleRes),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = statusText,
                style = MaterialTheme.typography.bodySmall,
                color = if (isLeaked) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (result == null && running) {
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 2.dp,
            )
        } else {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

/**
 * Renders parsed check content inside the detail screen using at most a single flat
 * `surfaceContainer` card layer — section headers live outside cards, never nested.
 */
@Composable
fun DetailBlocksColumn(
    blocks: List<ContentBlock>,
    onCopy: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    // Special clean layout for multi-channel count summaries (e.g. InstalledAppsChecker's 11 channels):
    // render all channels as expandable rows in a single flat card instead of 11 separate cards.
    val allChannelGroups = blocks.size >= 4 && blocks.all { it is ContentBlock.Group && it.badge != null }
    if (allChannelGroups) {
        ChannelAuditCard(
            groups = blocks.filterIsInstance<ContentBlock.Group>(),
            onCopy = onCopy,
            modifier = modifier,
        )
        return
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        var i = 0
        while (i < blocks.size) {
            when (val current = blocks[i]) {
                is ContentBlock.Group -> {
                    DetailGroupSection(group = current, onCopy = onCopy)
                    i++
                }
                is ContentBlock.SensorAxis -> {
                    val axes = mutableListOf<ContentBlock.SensorAxis>()
                    while (i < blocks.size && blocks[i] is ContentBlock.SensorAxis) {
                        axes += blocks[i] as ContentBlock.SensorAxis
                        i++
                    }
                    SensorAxesCard(axes = axes, onCopy = onCopy)
                }
                else -> {
                    // Batch consecutive non-group blocks into a single flat card
                    val batch = mutableListOf<ContentBlock>()
                    while (i < blocks.size && blocks[i] !is ContentBlock.Group && blocks[i] !is ContentBlock.SensorAxis) {
                        batch += blocks[i]
                        i++
                    }
                    FlatDetailCard(blocks = batch, onCopy = onCopy)
                }
            }
        }
    }
}

@Composable
private fun DetailGroupSection(
    group: ContentBlock.Group,
    onCopy: (String) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = group.title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f),
            )
            group.badge?.let { badge ->
                Text(
                    text = badge,
                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        if (group.items.isNotEmpty()) {
            FlatDetailCard(blocks = group.items, onCopy = onCopy)
        }
    }
}

@Composable
private fun ChannelAuditCard(
    groups: List<ContentBlock.Group>,
    onCopy: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            groups.forEachIndexed { index, group ->
                val entries = remember(group.items) { extractFlatStrings(group.items) }
                var expanded by rememberSaveable(group.title) { mutableStateOf(false) }
                val hasEntries = entries.isNotEmpty()
                val badge = group.badge.orEmpty()
                val countNonZero = badge != "0" && badge != "unavailable"

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .let { mod -> if (hasEntries) mod.clickable { expanded = !expanded } else mod }
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = group.title,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = badge,
                        style = MaterialTheme.typography.labelLarge.copy(fontFamily = FontFamily.Monospace),
                        color = if (countNonZero) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                    if (hasEntries) {
                        Icon(
                            imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }

                AnimatedVisibility(visible = hasEntries && expanded) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        entries.forEach { entry ->
                            Text(
                                text = entry,
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable { onCopy(entry) }
                                    .padding(vertical = 4.dp),
                            )
                        }
                    }
                }

                if (index < groups.lastIndex) {
                    HorizontalDivider(
                        thickness = 0.5.dp,
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                }
            }
        }
    }
}

private fun extractFlatStrings(blocks: List<ContentBlock>): List<String> = buildList {
    blocks.forEach { block ->
        when (block) {
            is ContentBlock.TagList -> addAll(block.items)
            is ContentBlock.Note -> add(block.text)
            is ContentBlock.KeyValue -> add("${block.key}: ${block.value}")
            is ContentBlock.DualLabel -> add("${block.primary} (${block.secondary})")
            is ContentBlock.Group -> addAll(extractFlatStrings(block.items))
            is ContentBlock.SensorAxis -> add("${block.sensorName}: X=${block.x} Y=${block.y} Z=${block.z}")
        }
    }
}

/** Single flat `surfaceContainer` card rendering heterogeneous structured rows with hairlines. */
@Composable
private fun FlatDetailCard(
    blocks: List<ContentBlock>,
    onCopy: (String) -> Unit,
) {
    // Flatten TagLists into individual lines so every item participates cleanly in hairline rows.
    val rows = remember(blocks) { flattenIntoRows(blocks) }
    if (rows.isEmpty()) return

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            rows.forEachIndexed { index, row ->
                when (row) {
                    is DetailRow.Subheading -> {
                        Text(
                            text = row.title,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(
                                start = 16.dp,
                                end = 16.dp,
                                top = if (index == 0) 14.dp else 12.dp,
                                bottom = 6.dp,
                            ),
                        )
                    }
                    is DetailRow.KeyValue -> KeyValueListRow(row.item, onCopy)
                    is DetailRow.DualLabel -> DualLabelListRow(row.item, onCopy)
                    is DetailRow.MonoLine -> {
                        Text(
                            text = row.text,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onCopy(row.text) }
                                .padding(horizontal = 16.dp, vertical = 11.dp),
                        )
                    }
                    is DetailRow.Note -> {
                        Text(
                            text = row.text,
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (row.isWarning) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                        )
                    }
                }

                val nextIsSubheading = rows.getOrNull(index + 1) is DetailRow.Subheading
                if (index < rows.lastIndex && row !is DetailRow.Subheading) {
                    HorizontalDivider(
                        thickness = 0.5.dp,
                        color = MaterialTheme.colorScheme.outlineVariant.copy(
                            alpha = if (nextIsSubheading) 0.75f else 0.45f
                        ),
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                }
            }
        }
    }
}

private sealed interface DetailRow {
    data class Subheading(val title: String) : DetailRow
    data class KeyValue(val item: ContentBlock.KeyValue) : DetailRow
    data class DualLabel(val item: ContentBlock.DualLabel) : DetailRow
    data class MonoLine(val text: String) : DetailRow
    data class Note(val text: String, val isWarning: Boolean) : DetailRow
}

private fun flattenIntoRows(blocks: List<ContentBlock>): List<DetailRow> = buildList {
    blocks.forEach { block ->
        when (block) {
            is ContentBlock.KeyValue -> add(DetailRow.KeyValue(block))
            is ContentBlock.DualLabel -> add(DetailRow.DualLabel(block))
            is ContentBlock.TagList -> block.items.forEach { add(DetailRow.MonoLine(it)) }
            is ContentBlock.Note -> add(DetailRow.Note(block.text, block.isWarning))
            is ContentBlock.Group -> {
                val title = if (block.badge != null) "${block.title} (${block.badge})" else block.title
                add(DetailRow.Subheading(title))
                addAll(flattenIntoRows(block.items))
            }
            is ContentBlock.SensorAxis -> {
                add(
                    DetailRow.KeyValue(
                        ContentBlock.KeyValue(
                            key = block.sensorName,
                            value = "X: ${block.x}  Y: ${block.y}  Z: ${block.z}",
                        )
                    )
                )
            }
        }
    }
}

@Composable
private fun KeyValueListRow(
    item: ContentBlock.KeyValue,
    onCopy: (String) -> Unit,
) {
    val useTwoColumn = !item.isWarning &&
        item.key.length <= 18 &&
        item.value.length <= 22 &&
        !item.value.contains('\n')

    if (useTwoColumn) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onCopy(item.value) }
                .padding(horizontal = 16.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = item.key,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = item.value,
                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.End,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    } else {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onCopy(item.value) }
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = item.key,
                style = MaterialTheme.typography.bodySmall,
                color = if (item.isWarning) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
            Text(
                text = item.value,
                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                color = if (item.isWarning) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
            )
        }
    }
}

@Composable
private fun DualLabelListRow(
    item: ContentBlock.DualLabel,
    onCopy: (String) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCopy("${item.primary} (${item.secondary})") }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = item.primary,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = item.secondary,
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Clean tabular 3-axis readout inside a single flat card (no nested chip boxes). */
@Composable
private fun SensorAxesCard(
    axes: List<ContentBlock.SensorAxis>,
    onCopy: (String) -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            axes.forEachIndexed { index, axis ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onCopy("${axis.sensorName}: X=${axis.x} Y=${axis.y} Z=${axis.z}") }
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = axis.sensorName,
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        axis.precisionNote?.let { note ->
                            Text(
                                text = note,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(IntrinsicSize.Min),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AxisColumn(label = "X", value = axis.x, modifier = Modifier.weight(1f))
                        VerticalDivider(
                            thickness = 0.5.dp,
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                            modifier = Modifier
                                .fillMaxHeight()
                                .padding(horizontal = 8.dp),
                        )
                        AxisColumn(label = "Y", value = axis.y, modifier = Modifier.weight(1f))
                        VerticalDivider(
                            thickness = 0.5.dp,
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                            modifier = Modifier
                                .fillMaxHeight()
                                .padding(horizontal = 8.dp),
                        )
                        AxisColumn(label = "Z", value = axis.z, modifier = Modifier.weight(1f))
                    }
                }

                if (index < axes.lastIndex) {
                    HorizontalDivider(
                        thickness = 0.5.dp,
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun AxisColumn(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun ExportSectionsDialog(
    sections: List<SectionState>,
    onDismiss: () -> Unit,
    onConfirm: (List<Check>) -> Unit,
) {
    val sectionKeys = remember(sections) { sections.map { it.check.javaClass.name } }
    val checkedStates = remember(sectionKeys) {
        mutableStateListOf<Boolean>().apply { repeat(sectionKeys.size) { add(true) } }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.export_select_sections)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    TextButton(onClick = { for (i in checkedStates.indices) checkedStates[i] = true }) {
                        Text(stringResource(R.string.self_check_select_all))
                    }
                    TextButton(onClick = { for (i in checkedStates.indices) checkedStates[i] = false }) {
                        Text(stringResource(R.string.self_check_select_none))
                    }
                }
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp),
                ) {
                    itemsIndexed(sections) { index, section ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { checkedStates[index] = !checkedStates[index] }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = checkedStates[index],
                                onCheckedChange = { checkedStates[index] = it },
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = stringResource(section.check.titleRes),
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val selected = sections.filterIndexed { i, _ -> checkedStates.getOrElse(i) { false } }
                        .map { it.check }
                    onConfirm(selected)
                },
                enabled = checkedStates.any { it },
            ) {
                Text(stringResource(R.string.ok))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}
