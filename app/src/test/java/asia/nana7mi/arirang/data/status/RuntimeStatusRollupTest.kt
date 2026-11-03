package asia.nana7mi.arirang.data.status

import asia.nana7mi.arirang.data.config.ConfigIds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RuntimeStatusRollupTest {

    private fun report(
        producer: String,
        layer: StatusLayer,
        vararg components: ComponentStatus,
        documentVersion: Long = 10L,
        bootId: String = "boot-1"
    ) = ProducerReport(
        producer = producer,
        layer = layer,
        bootId = bootId,
        bootFromKernel = true,
        generatedAt = 1_700_000_000_000L,
        config = StatusConfigInfo(documentVersion = documentVersion),
        components = components.toList()
    )

    private fun component(
        feature: String,
        component: String,
        state: StatusState,
        detail: String = ""
    ) = ComponentStatus(feature, component, state, detail)

    @Test
    fun unreportedFeatureIsUnknownNeverFailed() {
        val snapshot = RuntimeStatusRollup.rollup(emptyList(), emptySet())
        assertTrue(snapshot.features.isNotEmpty())
        assertTrue(snapshot.features.all { it.state == StatusState.UNKNOWN })
        assertFalse(snapshot.hasAnyReport)
    }

    @Test
    fun worstComponentWinsTheRow() {
        val snapshot = RuntimeStatusRollup.rollup(
            listOf(
                report(
                    "system_server",
                    StatusLayer.NATIVE,
                    component(ConfigIds.DEVICE_INFO, "build_fields", StatusState.OK),
                    component(ConfigIds.DEVICE_INFO, "property_reads", StatusState.DEGRADED)
                )
            ),
            emptySet()
        )
        val row = snapshot.features.single { it.feature == ConfigIds.DEVICE_INFO }
        assertEquals(StatusState.DEGRADED, row.state)
        assertEquals(StatusState.DEGRADED, row.perLayer[StatusLayer.NATIVE])
    }

    @Test
    fun aFailedLayerOutranksAnOkLayer() {
        val snapshot = RuntimeStatusRollup.rollup(
            listOf(
                report(
                    "system_server",
                    StatusLayer.NATIVE,
                    component(ConfigIds.SENSOR, "sensor_list", StatusState.OK)
                ),
                report(
                    "phone",
                    StatusLayer.XPOSED,
                    component(ConfigIds.SENSOR, "sensor_list", StatusState.FAILED)
                )
            ),
            emptySet()
        )
        val row = snapshot.features.single { it.feature == ConfigIds.SENSOR }
        assertEquals(StatusState.FAILED, row.state)
        assertEquals(StatusState.OK, row.perLayer[StatusLayer.NATIVE])
        assertEquals(StatusState.FAILED, row.perLayer[StatusLayer.XPOSED])
        assertTrue(RuntimeStatusRollup.isMultiLayer(row))
    }

    @Test
    fun aDisabledFeatureReadsSkippedEvenWhenOneLayerSaysOk() {
        val reports = listOf(
            report(
                "app",
                StatusLayer.NATIVE,
                component(ConfigIds.WIFI, "service_hooks", StatusState.SKIPPED, "disabled"),
                component(ConfigIds.WIFI, "service_hooks", StatusState.OK)
            )
        )
        val enabled = RuntimeStatusRollup.rollup(reports, emptySet())
        val disabled = RuntimeStatusRollup.rollup(reports, setOf(ConfigIds.WIFI))

        assertEquals(StatusState.SKIPPED, enabled.features.single { it.feature == ConfigIds.WIFI }.state)
        assertEquals(StatusState.SKIPPED, disabled.features.single { it.feature == ConfigIds.WIFI }.state)
    }

    @Test
    fun disabledFeaturesAreDerivedFromTheEnabledFlag() {
        val disabled = RuntimeStatusRollup.disabledFeatures(
            mapOf(ConfigIds.SIM to true, ConfigIds.WIFI to false, ConfigIds.SENSOR to true)
        )
        assertEquals(setOf(ConfigIds.WIFI), disabled)
    }

    @Test
    fun staleProducersAreThoseBehindTheWrittenConfig() {
        val reports = listOf(
            report("app", StatusLayer.NATIVE, documentVersion = 10L),
            report("system_server", StatusLayer.NATIVE, documentVersion = 8L),
            report("phone", StatusLayer.NATIVE, documentVersion = 0L)
        )
        val stale = RuntimeStatusRollup.staleProducers(reports, writtenDocumentVersion = 10L)
        assertEquals(setOf("system_server"), stale)

        // No version recorded yet: nothing can be called stale.
        assertTrue(RuntimeStatusRollup.staleProducers(reports, writtenDocumentVersion = 0L).isEmpty())
    }

    @Test
    fun countsCoverEveryRowIncludingUnreportedOnes() {
        val snapshot = RuntimeStatusRollup.rollup(
            listOf(
                report(
                    "app",
                    StatusLayer.NATIVE,
                    component(ConfigIds.SIM, "telephony_hooks", StatusState.OK)
                )
            ),
            emptySet()
        )
        val counts = snapshot.counts
        assertEquals(1, counts[StatusState.OK])
        assertEquals(snapshot.features.size - 1, counts[StatusState.UNKNOWN])
    }

    @Test
    fun orderingFollowsTheDisplayListNotTheInputOrder() {
        val snapshot = RuntimeStatusRollup.rollup(emptyList(), emptySet())
        assertEquals(StatusFeatures.ordered, snapshot.features.map { it.feature })
    }

    @Test
    fun theCoreRowComesFirst() {
        // It carries the one answer nothing else gives: whether the native layer
        // read the config the app wrote.
        assertEquals(FeatureIds.CORE, StatusFeatures.ordered.first())
    }

    @Test
    fun aReportFromAnotherBootIsNotCurrent() {
        val snapshot = RuntimeStatusRollup.rollup(
            listOf(
                report(
                    "app",
                    StatusLayer.NATIVE,
                    component(ConfigIds.SIM, "telephony_hooks", StatusState.OK),
                    bootId = "boot-2"
                )
            ),
            emptySet()
        )
        // The repository drops other-boot documents before rolling up; this
        // pins the shape it relies on.
        assertEquals("boot-2", snapshot.bootId)
    }
}
