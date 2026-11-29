package asia.nana7mi.arirang.selfcheck.ui

import android.content.res.Configuration
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import asia.nana7mi.arirang.selfcheck.checker.BuildInfoChecker
import asia.nana7mi.arirang.selfcheck.checker.InstalledAppsChecker
import asia.nana7mi.arirang.selfcheck.checker.LocationChecker
import asia.nana7mi.arirang.selfcheck.checker.RawKernelFilesChecker
import asia.nana7mi.arirang.selfcheck.checker.SensorPrecisionChecker
import asia.nana7mi.arirang.selfcheck.checker.UniqueIdentifiersChecker
import asia.nana7mi.arirang.selfcheck.model.CheckResult
import asia.nana7mi.arirang.selfcheck.model.CheckState
import asia.nana7mi.arirang.selfcheck.run.CheckSummary

private fun previewUiState(): SelfCheckUiState = SelfCheckUiState(
    summary = CheckSummary(visible = 3, blocked = 15, leaked = 1, pending = 0),
    running = false,
    sections = listOf(
        SectionState(
            check = UniqueIdentifiersChecker(),
            result = CheckResult(
                state = CheckState.BLOCKED,
                status = "Not visible",
                content = "Android ID: 30bb****fe97c\nAdvertising ID: unavailable",
            ),
            live = false,
        ),
        SectionState(
            check = BuildInfoChecker(),
            result = CheckResult(
                state = CheckState.VISIBLE,
                status = "Visible to this app",
                content = "Brand: google\nModel: Pixel 9 Pro\nSDK: 37\nFingerprint: google/caiman/caiman:17/BP3A.260605.001:user/release-keys",
            ),
            live = false,
        ),
        SectionState(
            check = RawKernelFilesChecker(),
            result = CheckResult(
                state = CheckState.LEAKED,
                status = "Bypass leak detected",
                content = "/sys/devices/soc0/serial_number = 1234****90 ⚠ LEAK\n/proc/cpuinfo = redmi_diting",
            ),
            live = false,
        ),
        SectionState(
            check = SensorPrecisionChecker(),
            result = CheckResult(
                state = CheckState.BLOCKED,
                status = "Precision reduced to 2 decimal place(s)",
                content = "Accelerometer:\n  X: 0.12  Y: 9.81  Z: -0.04\n  → 2 decimal place(s)\nWorst case: 2 decimal place(s)",
            ),
            live = false,
        ),
        SectionState(
            check = LocationChecker(),
            result = CheckResult(
                state = CheckState.VISIBLE,
                status = "Visible to this app",
                content = "Native Android API (cache)\nCoordinates: 39.429557, 118.908659\nAccuracy: 82.5m | Time: 17:49:30\nProvider: network",
            ),
            live = false,
        ),
        SectionState(
            check = InstalledAppsChecker(),
            result = CheckResult(
                state = CheckState.VISIBLE,
                status = "Visible to this app",
                content = "getInstalledApplications: 2\ncom.android.settings\ncom.example.demo\n\ngetInstalledPackages: 0\n\nqueryIntent(MAIN/LAUNCHER): 1\ncom.android.settings\n\ngetPreferredActivities: 0",
            ),
            live = false,
        ),
    ),
)

@Preview(name = "Overview Light", showBackground = true, widthDp = 412, heightDp = 915)
@Preview(
    name = "Overview Dark",
    showBackground = true,
    widthDp = 412,
    heightDp = 915,
    uiMode = Configuration.UI_MODE_NIGHT_YES,
)
@Composable
private fun SelfCheckOverviewPreview() {
    SelfCheckTheme {
        SelfCheckScreen(
            state = previewUiState(),
            onRun = {},
            onToggleLive = {},
            onExport = {},
            onCopyText = {},
        )
    }
}

@Preview(name = "Detail Blocks", showBackground = true, widthDp = 412)
@Composable
private fun SelfCheckDetailPreview() {
    val state = previewUiState()
    SelfCheckTheme {
        Surface {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                DetailBlocksColumn(
                    blocks = CheckContentParser.parse(state.sections[1].result!!.content),
                    onCopy = {},
                )
                DetailBlocksColumn(
                    blocks = CheckContentParser.parse(state.sections[3].result!!.content),
                    onCopy = {},
                )
                DetailBlocksColumn(
                    blocks = CheckContentParser.parse(state.sections[5].result!!.content),
                    onCopy = {},
                )
            }
        }
    }
}
