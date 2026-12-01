package asia.nana7mi.arirang.data.diagnostics

import asia.nana7mi.arirang.data.config.ConfigIds
import asia.nana7mi.arirang.data.status.*
import asia.nana7mi.arirang.hook.config.ConfigCacheStatus
import asia.nana7mi.arirang.hook.config.Configs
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

    @Test fun overviewVerifiedCountExcludesUnverifiedPartialAndDisabledFeatures() {
        fun feature(id: String, enabled: Boolean, hookState: StatusState, verification: Verification) =
            FeatureDiagnostics(
                feature = DiagnosticFeature(id, 0),
                enabled = enabled,
                hooks = listOf(HookEvidence(StatusLayer.XPOSED, "system_server", "c", hookState)),
                comparison = FeatureComparison(verification)
            )

        val overview = FeatureDiagnosticsPolicy.overview(
            listOf(
                feature(ConfigIds.WIFI, true, StatusState.OK, Verification.MATCH),
                feature(ConfigIds.BLUETOOTH, true, StatusState.OK, Verification.NOT_RUN),
                feature(ConfigIds.LOCATION, true, StatusState.OK, Verification.PARTIAL),
                feature(ConfigIds.CLIPBOARD, true, StatusState.OK, Verification.NOT_APPLICABLE),
                feature(ConfigIds.VPN_STATUS, false, StatusState.SKIPPED, Verification.DISABLED),
                feature(ConfigIds.SIM, true, StatusState.OK, Verification.MISMATCH),
                feature(ConfigIds.SENSOR, true, StatusState.DEGRADED, Verification.NOT_RUN)
            )
        )

        assertEquals(1, overview.verified)
        assertEquals(3, overview.pendingVerification)
        assertEquals(2, overview.issues)
        assertEquals(6, overview.enabled)
        assertEquals(7, overview.total)
    }

    @Test fun xposedConfigStatusReportsUnknownErrorAndStaleVersionAccurately() {
        val unknownInfo = Configs.buildConfigInfo(mapOf(ConfigIds.WIFI to null))
        assertEquals("unknown", unknownInfo.source)
        assertEquals("unknown", unknownInfo.error)
        assertTrue(unknownInfo.sections.isEmpty())

        val failedInfo = Configs.buildConfigInfo(
            mapOf(ConfigIds.WIFI to ConfigCacheStatus(source = "none", error = "read-error", version = null))
        )
        assertEquals("none", failedInfo.source)
        assertEquals("read-error", failedInfo.error)

        val loadedInfo = Configs.buildConfigInfo(
            mapOf(
                ConfigIds.WIFI to ConfigCacheStatus(source = "service-snapshot", error = "none", version = 42L),
                ConfigIds.PACKAGE_LIST to ConfigCacheStatus(source = "remote-prefs", error = "none", version = 99L)
            )
        )
        assertEquals("mixed", loadedInfo.source)
        assertEquals("none", loadedInfo.error)
        assertEquals(99L, loadedInfo.documentVersion)
        assertEquals(mapOf("wifi" to 42L, "packageList" to 99L), loadedInfo.sections)

        val xposedUnknownReport = ProducerReport("system_server", StatusLayer.XPOSED, "boot-a", true, 1000L, unknownInfo, emptyList())
        assertEquals(
            EvidenceProblem.CONFIG_UNKNOWN,
            HookEvidencePolicy.configProblem(xposedUnknownReport, ConfigIds.WIFI, StatusState.OK, true, 42L)
        )

        val xposedMissingSectionReport = ProducerReport(
            "system_server",
            StatusLayer.XPOSED,
            "boot-a",
            true,
            1000L,
            StatusConfigInfo(source = "remote-prefs", error = "none", documentVersion = 0L),
            emptyList()
        )
        assertEquals(
            EvidenceProblem.CONFIG_UNKNOWN,
            HookEvidencePolicy.configProblem(xposedMissingSectionReport, ConfigIds.WIFI, StatusState.OK, true, 42L)
        )
        assertEquals(
            EvidenceProblem.NONE,
            HookEvidencePolicy.configProblem(xposedMissingSectionReport, ConfigIds.CLIPBOARD, StatusState.OK, true, 42L)
        )

        val xposedLoadedReport = ProducerReport("system_server", StatusLayer.XPOSED, "boot-a", true, 1000L, loadedInfo, emptyList())
        assertEquals(
            EvidenceProblem.NONE,
            HookEvidencePolicy.configProblem(xposedLoadedReport, ConfigIds.WIFI, StatusState.OK, true, 42L)
        )
        assertEquals(
            EvidenceProblem.OLD_CONFIG,
            HookEvidencePolicy.configProblem(xposedLoadedReport, ConfigIds.WIFI, StatusState.OK, true, 43L)
        )
    }

    @Test fun pidIsDecodedAndStaleProcessGenerationIsDetectedExceptForOneShotShell() {
        val decoded = RuntimeStatusDocument.decode(
            """{"schema":1,"layer":"native","producer":"system_server","boot":{"id":"boot-a","source":"boot_id"},"process":{"pid":1234},"moduleVersion":"2.0.0","generatedAt":1000,"config":{"source":"file","error":"none","documentVersion":1},"components":[]}"""
        )
        assertNotNull(decoded)
        assertEquals(1234, decoded!!.pid)
        assertEquals("2.0.0", decoded.moduleVersion)

        val oldNative = decoded
        val newXposed = ProducerReport("system_server", StatusLayer.XPOSED, "boot-a", true, 2000L, StatusConfigInfo(), emptyList(), pid = 5678)
        val shellBoot = ProducerReport("boot", StatusLayer.SHELL, "boot-a", true, 500L, StatusConfigInfo(), emptyList(), pid = 99)
        val latestPids = HookEvidencePolicy.latestPidByProducer(listOf(oldNative, newXposed, shellBoot), "boot-a", true)

        assertEquals(EvidenceProblem.STALE_PROCESS, HookEvidencePolicy.freshness(oldNative, "boot-a", true, latestPids, currentAppPid = 9000))
        assertEquals(EvidenceProblem.NONE, HookEvidencePolicy.freshness(newXposed, "boot-a", true, latestPids, currentAppPid = 9000))
        assertEquals(EvidenceProblem.NONE, HookEvidencePolicy.freshness(shellBoot, "boot-a", true, latestPids, currentAppPid = 9000))

        val oldApp = ProducerReport(StatusProducers.APP, StatusLayer.NATIVE, "boot-a", true, 1500L, StatusConfigInfo(), emptyList(), pid = 8000)
        assertEquals(EvidenceProblem.STALE_PROCESS, HookEvidencePolicy.freshness(oldApp, "boot-a", true, latestPids, currentAppPid = 9000))
    }

    @Test fun submoduleVersionResolverRejectsStaleOrMissingVersionReports() {
        val oldBoot = ProducerReport(StatusProducers.SYSTEM_SERVER, StatusLayer.NATIVE, "boot-old", true, 1000L, StatusConfigInfo(), emptyList(), moduleVersion = "1.0.0")
        val blankVersion = ProducerReport(StatusProducers.BOOT, StatusLayer.SHELL, "boot-now", true, 1000L, StatusConfigInfo(), emptyList(), moduleVersion = "")
        val currentNative = ProducerReport(StatusProducers.SYSTEM_SERVER, StatusLayer.NATIVE, "boot-now", true, 2000L, StatusConfigInfo(), emptyList(), moduleVersion = "2.1.0")

        assertNull(SubmoduleVersionResolver.resolve(null, listOf(oldBoot, blankVersion), "boot-now", true))
        assertEquals("2.1.0", SubmoduleVersionResolver.resolve(null, listOf(oldBoot, blankVersion, currentNative), "boot-now", true))
        assertEquals("3.0.0", SubmoduleVersionResolver.resolve("3.0.0", emptyList(), "boot-now", true))
    }

    @Test fun singleUnavailableFeatureDoesNotInfectWholeProcessWithConfigError() {
        val partialInfo = Configs.buildConfigInfo(
            mapOf(
                ConfigIds.WIFI to ConfigCacheStatus(source = "service-snapshot", error = "none", version = 42L),
                ConfigIds.SYSTEM_SETTING to ConfigCacheStatus(source = "none", error = "unavailable", version = null)
            )
        )
        assertEquals("service-snapshot", partialInfo.source)
        assertEquals("none", partialInfo.error)
        assertEquals(mapOf("wifi" to 42L), partialInfo.sections)

        val report = ProducerReport("system_server", StatusLayer.XPOSED, "boot-a", true, 1000L, partialInfo, emptyList())
        assertEquals(
            EvidenceProblem.NONE,
            HookEvidencePolicy.configProblem(report, ConfigIds.WIFI, StatusState.OK, true, 42L)
        )
        assertEquals(
            EvidenceProblem.CONFIG_UNKNOWN,
            HookEvidencePolicy.configProblem(report, ConfigIds.SYSTEM_SETTING, StatusState.OK, true, 10L)
        )
        assertEquals(
            EvidenceProblem.NONE,
            HookEvidencePolicy.configProblem(report, ConfigIds.SYSTEM_SETTING, StatusState.OK, false, null)
        )
    }

    @Test fun disabledPerAppTimeZoneIgnoresStaleNativeAppTimeZoneReport() {
        val report = ProducerReport(
            producer = StatusProducers.APP,
            layer = StatusLayer.NATIVE,
            bootId = "old-boot",
            bootFromKernel = true,
            generatedAt = 1000L,
            config = StatusConfigInfo(),
            components = emptyList()
        )
        val tzComponent = ComponentStatus(ConfigIds.SYSTEM_SETTING, "time_zone", StatusState.OK, "")
        val localeComponent = ComponentStatus(ConfigIds.SYSTEM_SETTING, "locale", StatusState.OK, "")

        assertFalse(HookEvidencePolicy.isRelevantComponent(report, tzComponent, perAppTimeZoneEnabled = false))
        assertTrue(HookEvidencePolicy.isRelevantComponent(report, tzComponent, perAppTimeZoneEnabled = true))
        assertTrue(HookEvidencePolicy.isRelevantComponent(report, localeComponent, perAppTimeZoneEnabled = false))
    }
}
