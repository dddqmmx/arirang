package asia.nana7mi.arirang.ui.screen.status

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import asia.nana7mi.arirang.R
import asia.nana7mi.arirang.data.config.ConfigIds
import asia.nana7mi.arirang.data.status.FeatureIds
import asia.nana7mi.arirang.data.status.FeatureStatus
import asia.nana7mi.arirang.data.status.RuntimeStatusSnapshot
import asia.nana7mi.arirang.data.status.StatusState
import asia.nana7mi.arirang.ui.component.status.LayerLabel
import asia.nana7mi.arirang.ui.component.status.StatusStateChip
import java.text.DateFormat
import java.util.Date

/**
 * The runtime-status page.
 *
 * One row per feature, with the worst state any layer reported and the layers
 * that reported it. A row expands to the individual components, so "degraded" is
 * always one tap away from *why* -- which is the whole point of the page:
 * without it the user's only signal was that a setting looked saved.
 */
@Composable
fun RuntimeStatusScreen(
    snapshot: RuntimeStatusSnapshot?,
    unreadableCount: Int,
    onBack: () -> Unit,
    onRefresh: () -> Unit
) {
    var expanded by remember { mutableStateOf<String?>(null) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.back),
                        tint = MaterialTheme.colorScheme.onBackground
                    )
                }
                Text(
                    text = stringResource(R.string.runtime_status_title),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = onRefresh) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = stringResource(R.string.status_refresh),
                        tint = MaterialTheme.colorScheme.onBackground
                    )
                }
            }
        }

        if (snapshot == null || !snapshot.hasAnyReport) {
            item {
                Text(
                    text = stringResource(R.string.status_no_reports),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            item {
                val counts = snapshot.counts
                Text(
                    text = stringResource(
                        R.string.status_summary,
                        counts[StatusState.OK] ?: 0,
                        counts[StatusState.DEGRADED] ?: 0,
                        counts[StatusState.FAILED] ?: 0,
                        counts[StatusState.UNKNOWN] ?: 0
                    ),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onBackground
                )
            }
            item {
                val newest = snapshot.reports.maxOfOrNull { it.generatedAt } ?: 0L
                if (newest > 0L) {
                    Text(
                        text = stringResource(
                            R.string.status_updated_at,
                            DateFormat.getDateTimeInstance().format(Date(newest))
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            if (snapshot.configStaleProducers.isNotEmpty()) {
                item {
                    Text(
                        text = stringResource(
                            R.string.status_stale_producers,
                            snapshot.configStaleProducers.sorted().joinToString()
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
            if (unreadableCount > 0) {
                item {
                    Text(
                        text = stringResource(R.string.status_unreadable, unreadableCount),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
            items(snapshot.features.size) { index ->
                val feature = snapshot.features[index]
                FeatureStatusRow(
                    status = feature,
                    expanded = expanded == feature.feature,
                    onToggle = {
                        expanded = if (expanded == feature.feature) null else feature.feature
                    }
                )
            }
        }
    }
}

@Composable
private fun FeatureStatusRow(
    status: FeatureStatus,
    expanded: Boolean,
    onToggle: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = stringResource(featureTitle(status.feature)),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
                status.perLayer.keys.sortedBy { it.ordinal }.forEach { layer ->
                    LayerLabel(layer)
                }
                StatusStateChip(status.state)
            }

            AnimatedVisibility(visible = expanded) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Spacer(modifier = Modifier.height(4.dp))
                    status.components.forEach { component ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = component.component,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f)
                            )
                            if (component.detail.isNotEmpty()) {
                                Text(
                                    text = component.detail,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            StatusStateChip(component.state)
                        }
                    }
                }
            }
        }
    }
}

/** The title string for a feature row. */
internal fun featureTitle(feature: String): Int = when (feature) {
    ConfigIds.CLIPBOARD -> R.string.feature_clipboard
    ConfigIds.PACKAGE_LIST -> R.string.feature_app_list
    ConfigIds.SENSOR -> R.string.feature_sensor_info
    ConfigIds.BLUETOOTH -> R.string.feature_bluetooth_list
    ConfigIds.WIFI -> R.string.feature_wifi_list
    ConfigIds.SIM -> R.string.feature_sim_info
    ConfigIds.LOCATION -> R.string.feature_location
    ConfigIds.DEVICE_INFO -> R.string.feature_device_info
    ConfigIds.UNIQUE_IDENTIFIER -> R.string.feature_unique_identifier
    ConfigIds.VPN_STATUS -> R.string.feature_vpn_status
    ConfigIds.SYSTEM_SETTING -> R.string.feature_system_setting
    // The process-level row: config loading, the activation probe, runtime
    // config publication.
    FeatureIds.CORE -> R.string.status_core_title
    else -> R.string.status_title
}
