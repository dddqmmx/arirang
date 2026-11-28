package asia.nana7mi.arirang.data.diagnostics

import asia.nana7mi.arirang.data.status.*
import org.junit.Assert.*
import org.junit.Test

class HookEvidencePolicyTest {
    @Test fun missingLayerCannotBeHiddenBySuccessfulOrSkippedLayer() {
        fun row(state: StatusState) = HookEvidence(StatusLayer.NATIVE, "system_server", "sensor_list", state)
        assertEquals(StatusState.UNKNOWN, HookEvidencePolicy.summary(listOf(row(StatusState.OK), row(StatusState.SKIPPED), row(StatusState.UNKNOWN))))
        assertEquals(StatusState.FAILED, HookEvidencePolicy.summary(listOf(row(StatusState.UNKNOWN), row(StatusState.FAILED))))
        assertEquals(StatusState.UNKNOWN, HookEvidencePolicy.summary(emptyList()))
    }
    @Test fun bootIdentityMustBePresentComparableAndCurrent() {
        val report = ProducerReport("system_server", StatusLayer.NATIVE, "boot-a", true, 1000L, StatusConfigInfo(), emptyList())
        assertEquals(EvidenceProblem.NONE, HookEvidencePolicy.freshness(report, "boot-a", true))
        assertEquals(EvidenceProblem.OLD_BOOT, HookEvidencePolicy.freshness(report, "boot-b", true))
        assertEquals(EvidenceProblem.BOOT_UNVERIFIABLE, HookEvidencePolicy.freshness(report, "clock-1", false))
        assertEquals(EvidenceProblem.BOOT_UNVERIFIABLE, HookEvidencePolicy.freshness(report.copy(bootId = ""), "boot-a", true))
    }
}
