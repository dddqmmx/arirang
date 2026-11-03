package asia.nana7mi.arirang.ui.component.status

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import asia.nana7mi.arirang.R
import asia.nana7mi.arirang.data.status.StatusLayer
import asia.nana7mi.arirang.data.status.StatusState
import asia.nana7mi.arirang.ui.theme.StatusDegraded
import asia.nana7mi.arirang.ui.theme.StatusFailed
import asia.nana7mi.arirang.ui.theme.StatusOk
import asia.nana7mi.arirang.ui.theme.StatusWarning

/**
 * A status state as a chip.
 *
 * "Unknown" deliberately looks neutral rather than alarming: it means no layer
 * has told us anything, which is a different problem from a hook that failed
 * and should not be dressed up as one.
 */
@Composable
fun StatusStateChip(state: StatusState, modifier: Modifier = Modifier) {
    val container: Color = when (state) {
        StatusState.OK -> StatusOk
        StatusState.DEGRADED -> StatusDegraded
        StatusState.FAILED -> StatusFailed
        StatusState.SKIPPED -> MaterialTheme.colorScheme.surfaceContainerHighest
        StatusState.UNKNOWN -> StatusWarning.copy(alpha = 0.35f)
    }
    val content: Color = when (state) {
        StatusState.SKIPPED -> MaterialTheme.colorScheme.onSurfaceVariant
        StatusState.UNKNOWN -> MaterialTheme.colorScheme.onSurfaceVariant
        else -> Color.White
    }
    val label = stringResource(
        when (state) {
            StatusState.OK -> R.string.status_state_ok
            StatusState.DEGRADED -> R.string.status_state_degraded
            StatusState.FAILED -> R.string.status_state_failed
            StatusState.SKIPPED -> R.string.status_state_skipped
            StatusState.UNKNOWN -> R.string.status_state_unknown
        }
    )
    Surface(modifier = modifier, color = container, shape = RoundedCornerShape(12.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = content,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
        )
    }
}

/** A layer name, as a small outlined label. */
@Composable
fun LayerLabel(layer: StatusLayer, modifier: Modifier = Modifier) {
    val label = stringResource(
        when (layer) {
            StatusLayer.NATIVE -> R.string.status_layer_native
            StatusLayer.XPOSED -> R.string.status_layer_xposed
            StatusLayer.SHELL -> R.string.status_layer_shell
            StatusLayer.DRM -> R.string.status_layer_drm
        }
    )
    Surface(
        modifier = modifier,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(6.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}
