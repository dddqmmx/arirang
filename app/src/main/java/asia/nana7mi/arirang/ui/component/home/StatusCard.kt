package asia.nana7mi.arirang.ui.component.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import asia.nana7mi.arirang.R
import asia.nana7mi.arirang.data.status.RuntimeStatusSnapshot
import asia.nana7mi.arirang.data.status.StatusState
import asia.nana7mi.arirang.ui.theme.StatusFailed
import asia.nana7mi.arirang.ui.theme.StatusWarning

/**
 * The home status card.
 *
 * [summary] is the runtime-status roll-up once any layer has reported. A layer
 * reporting is stronger evidence than "config.json exists", so when it is
 * available it also decides whether the card reads as normal: a device whose
 * hooks installed but whose boot scripts failed should not show a green card.
 */
@Composable
fun StatusCard(
    activated: Boolean,
    submoduleVersion: String?,
    summary: StatusSummary? = null,
    onClick: (() -> Unit)? = null
) {
    val containerColor: Color
    val contentColor: Color
    val statusIcon: ImageVector
    val statusText: String
    val versionText: String?
    val summaryText: String?

    when {
        summary != null && summary.submoduleReported && summary.failed == 0 &&
            summary.degraded == 0 -> {
            containerColor = MaterialTheme.colorScheme.primary
            contentColor = MaterialTheme.colorScheme.onPrimary
            statusIcon = Icons.Default.CheckCircle
            statusText = stringResource(R.string.status_normal)
            versionText = submoduleVersion?.let {
                stringResource(R.string.status_submodule_version, it)
            }
            summaryText = summary.text
        }
        summary != null && summary.submoduleReported && summary.failed > 0 -> {
            containerColor = StatusFailed
            contentColor = Color.White
            statusIcon = Icons.Default.Warning
            statusText = stringResource(R.string.status_state_failed)
            versionText = null
            summaryText = summary.text
        }
        summary != null && summary.submoduleReported && summary.degraded > 0 -> {
            containerColor = StatusWarning
            contentColor = Color(0xFF332B00)
            statusIcon = Icons.Default.Warning
            statusText = stringResource(R.string.status_state_degraded)
            versionText = null
            summaryText = summary.text
        }
        activated && submoduleVersion != null -> {
            containerColor = MaterialTheme.colorScheme.primary
            contentColor = MaterialTheme.colorScheme.onPrimary
            statusIcon = Icons.Default.CheckCircle
            statusText = stringResource(R.string.status_normal)
            versionText = stringResource(R.string.status_submodule_version, submoduleVersion)
            summaryText = summary?.text
        }
        activated -> {
            containerColor = StatusWarning
            contentColor = Color(0xFF332B00)
            statusIcon = Icons.Default.Warning
            statusText = stringResource(R.string.status_submodule_missing)
            versionText = null
            summaryText = summary?.text
        }
        else -> {
            containerColor = MaterialTheme.colorScheme.surfaceContainer
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant
            statusIcon = Icons.Default.Info
            statusText = stringResource(R.string.status_deactivated)
            versionText = null
            summaryText = summary?.text
        }
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = containerColor),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
    ) {
        Row(
            modifier = Modifier.padding(20.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = statusIcon,
                contentDescription = null,
                modifier = Modifier.size(32.dp),
                tint = contentColor
            )
            Spacer(modifier = Modifier.width(14.dp))
            Column {
                Text(
                    text = stringResource(R.string.status_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = contentColor
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = contentColor
                )
                if (summaryText != null) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = summaryText,
                        style = MaterialTheme.typography.bodySmall,
                        color = contentColor
                    )
                }
                if (versionText != null) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = versionText,
                        style = MaterialTheme.typography.bodySmall,
                        color = contentColor
                    )
                }
            }
        }
    }
}

/**
 * The one-line roll-up the card shows.
 *
 * [submoduleReported] is whether any layer that is *not* the Xposed module has
 * reported, i.e. whether there is evidence about the device rather than only
 * about this process. A card that turned green on the Xposed report alone would
 * repeat the old mistake of treating "the hook ran" as "everything works".
 */
data class StatusSummary(
    val text: String,
    val ok: Int,
    val degraded: Int,
    val failed: Int,
    val unknown: Int,
    val submoduleReported: Boolean
) {
    companion object {
        private val NON_XPOSED = setOf(
            asia.nana7mi.arirang.data.status.StatusLayer.NATIVE,
            asia.nana7mi.arirang.data.status.StatusLayer.SHELL,
            asia.nana7mi.arirang.data.status.StatusLayer.DRM
        )

        @Composable
        fun of(snapshot: RuntimeStatusSnapshot?): StatusSummary? {
            if (snapshot == null || !snapshot.hasAnyReport) return null
            val counts = snapshot.counts
            val ok = counts[StatusState.OK] ?: 0
            val degraded = counts[StatusState.DEGRADED] ?: 0
            val failed = counts[StatusState.FAILED] ?: 0
            val unknown = counts[StatusState.UNKNOWN] ?: 0
            return StatusSummary(
                text = stringResource(R.string.status_summary, ok, degraded, failed, unknown),
                ok = ok,
                degraded = degraded,
                failed = failed,
                unknown = unknown,
                submoduleReported = snapshot.reports.any { it.layer in NON_XPOSED }
            )
        }
    }
}
