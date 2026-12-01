package asia.nana7mi.arirang.hook.status

import asia.nana7mi.arirang.data.config.ConfigIds
import asia.nana7mi.arirang.data.status.FeatureIds
import asia.nana7mi.arirang.data.status.StatusComponents
import asia.nana7mi.arirang.data.status.StatusProducers as Producers
import asia.nana7mi.arirang.data.status.StatusState
import asia.nana7mi.arirang.hook.api.HookModule
import asia.nana7mi.arirang.hook.api.HookPackageParam
import asia.nana7mi.arirang.hook.api.HookRegistry
import asia.nana7mi.arirang.hook.clipboard.FuckClipboard
import asia.nana7mi.arirang.hook.location.FuckLocation
import asia.nana7mi.arirang.hook.process.FuckProcess
import asia.nana7mi.arirang.hook.settings.FuckSettingsProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HookStatusRecorderTest {

    private class FakeModule(private val behaviour: () -> Unit) : HookModule {
        override fun matches(packageName: String): Boolean = true
        override fun onHook(param: HookPackageParam) = behaviour()
        override fun isEnabled(): Boolean = true
    }

    @Test
    fun anInstallThatHooksEverythingIsOk() {
        val install = HookStatusRecorder.record(FakeModule {}) {
            HookStatusRecorder.onHookInstalled()
            HookStatusRecorder.onHookInstalled()
        }
        assertEquals(StatusState.OK, HookStatusRecorder.stateOf(install))
        assertEquals(2, install.hooksInstalled)
    }

    @Test
    fun aMissingClassDegradesAPartialInstall() {
        val install = HookStatusRecorder.record(FakeModule {}) {
            HookStatusRecorder.onHookInstalled()
            HookStatusRecorder.onClassMissed()
        }
        assertEquals(StatusState.DEGRADED, HookStatusRecorder.stateOf(install))
        assertEquals(1, install.classesMissed)
    }

    @Test
    fun nothingInstalledAfterAMissIsFailed() {
        val install = HookStatusRecorder.record(FakeModule {}) {
            HookStatusRecorder.onClassMissed()
            HookStatusRecorder.onMethodMissed()
        }
        // The module looked for surfaces and found none of them. That is not the
        // same as "this feature is off" -- it is a hook that did not go in.
        assertEquals(StatusState.FAILED, HookStatusRecorder.stateOf(install))
    }

    @Test
    fun aModuleThatDoesNothingHereIsSkipped() {
        val install = HookStatusRecorder.record(FakeModule {}) { }
        assertEquals(StatusState.SKIPPED, HookStatusRecorder.stateOf(install))
    }

    @Test
    fun anExplicitSkipOutranksEverything() {
        val install = HookStatusRecorder.record(FakeModule {}) {
            HookStatusRecorder.onHookInstalled()
            HookStatusRecorder.onClassMissed()
            HookStatusRecorder.skip("restricted-hot-switching")
        }
        assertEquals(StatusState.SKIPPED, HookStatusRecorder.stateOf(install))
        assertEquals("restricted-hot-switching", install.skipReason)
    }

    @Test
    fun aDeclaredDegradeDegradesAnOtherwiseCleanInstall() {
        val install = HookStatusRecorder.record(FakeModule {}) {
            HookStatusRecorder.onHookInstalled()
            HookStatusRecorder.degrade("SystemProperties bridge is best-effort")
        }
        assertEquals(StatusState.DEGRADED, HookStatusRecorder.stateOf(install))
        assertTrue(HookStatusRecorder.detailOf(install).contains("best-effort"))
    }

    @Test
    fun aFailureIsReportedAsFailed() {
        val install = HookStatusRecorder.record(FakeModule {}) {
            HookStatusRecorder.onHookInstalled()
            HookStatusRecorder.onFailure()
        }
        assertEquals(StatusState.FAILED, HookStatusRecorder.stateOf(install))
    }

    @Test
    fun countersOutsideAScopeAreDropped() {
        // `Targets` can fire from a framework callback with no module in scope.
        // Counting into nothing must be a no-op, not a crash.
        HookStatusRecorder.onHookInstalled()
        HookStatusRecorder.onClassMissed()
        HookStatusRecorder.degrade("ignored")
        assertFalse(HookStatusRecorder.isRecording())
    }

    @Test
    fun everyRegisteredModuleHasAProducerMapping() {
        val unmapped = registryModules().filterNot { StatusProducers.hasMapping(it) }
        assertEquals(
            "every hook module must map to a (feature, component) pair or it cannot report status",
            emptyList<HookModule>(),
            unmapped
        )
    }

    @Test
    fun theProducerMappingUsesKnownComponentPairs() {
        registryModules().forEach { module ->
            val feature = StatusProducers.featureFor(module)
            val component = StatusProducers.componentFor(module)
            if (feature != null && component != null) {
                assertTrue(
                    "${module.javaClass.simpleName} maps to an unknown pair ($feature, $component)",
                    StatusComponents.isKnown(feature, component)
                )
            }
        }
    }

    @Test
    fun onlyTheProcessesThatAlreadyBindReport() {
        // system_server, phone, bluetooth, and primary GMS all bind to ArirangService;
        // standalone Wi-Fi and secondary GMS helper processes do not.
        assertEquals(
            Producers.SYSTEM_SERVER,
            StatusProducers.producerFor("android", "system_server")
        )
        assertEquals(
            Producers.SYSTEM_SERVER,
            StatusProducers.producerFor("com.android.providers.settings", "system")
        )
        assertEquals(
            Producers.PHONE,
            StatusProducers.producerFor("com.android.phone", "com.android.phone")
        )
        assertEquals(
            Producers.BLUETOOTH,
            StatusProducers.producerFor("com.android.bluetooth", "com.android.bluetooth")
        )
        assertEquals(
            Producers.GMS,
            StatusProducers.producerFor("com.google.android.gms", "com.google.android.gms")
        )
        assertNull(StatusProducers.producerFor("com.google.android.gms", "com.google.android.gms.unstable"))
        assertNull(StatusProducers.producerFor("com.google.android.gms", "com.google.android.gms", currentUid = 1000))
        assertNull(StatusProducers.producerFor("com.android.wifi", "com.android.wifi"))
    }

    @Test
    fun clearingDegradeReasonRestoresOkState() {
        val install = HookStatusRecorder.record(FakeModule {}) {
            HookStatusRecorder.onHookInstalled()
            HookStatusRecorder.degrade("deferred")
        }
        assertEquals(StatusState.DEGRADED, HookStatusRecorder.stateOf(install))
        assertTrue(install.clearDegrade("deferred"))
        assertEquals(StatusState.OK, HookStatusRecorder.stateOf(install))
    }

    @Test
    fun withoutRecordingIsolatesInternalWatcherCalls() {
        val install = HookStatusRecorder.record(FakeModule {}) {
            HookStatusRecorder.withoutRecording {
                HookStatusRecorder.onClassMissed()
                HookStatusRecorder.onMethodMissed()
                HookStatusRecorder.onHookInstalled()
            }
            HookStatusRecorder.onHookInstalled()
        }
        assertEquals(1, install.hooksInstalled)
        assertEquals(0, install.classesMissed)
        assertEquals(0, install.methodsMissed)
        assertEquals(StatusState.OK, HookStatusRecorder.stateOf(install))
    }

    @Test
    fun statusReporterAccumulatesMultipleDispatchesWithinSameProducer() {
        val accumulated = LinkedHashMap<Class<out HookModule>, Pair<HookModule, HookStatusRecorder.Install>>()
        val clipboard = FuckClipboard()
        val location = FuckLocation()
        val settings = FuckSettingsProvider()

        val firstDispatch = mapOf<HookModule, HookStatusRecorder.Install>(
            clipboard to HookStatusRecorder.Install().apply { hooksInstalled = 2 },
            location to HookStatusRecorder.Install().apply { hooksInstalled = 5 }
        )
        val secondDispatch = mapOf<HookModule, HookStatusRecorder.Install>(
            settings to HookStatusRecorder.Install().apply { hooksInstalled = 1 },
            location to HookStatusRecorder.Install() // no-op dispatch when another package loads in system_server
        )

        StatusReporter.mergeInstalls(accumulated, firstDispatch)
        StatusReporter.mergeInstalls(accumulated, secondDispatch)

        val components = StatusReporter.buildComponents(
            accumulated.values.associate { (module, install) -> module to install }
        )
        assertEquals(3, components.size)
        assertTrue(components.any { it.feature == ConfigIds.CLIPBOARD && it.state == StatusState.OK })
        assertTrue(components.any { it.feature == ConfigIds.LOCATION && it.state == StatusState.OK && it.detail == "hooks=5" })
        assertTrue(components.any { it.feature == ConfigIds.UNIQUE_IDENTIFIER && it.component == "settings_hooks" && it.state == StatusState.OK })
    }

    @Test
    fun clipboardMapsToItsOwnFeature() {
        assertEquals(ConfigIds.CLIPBOARD, StatusProducers.featureFor(FuckClipboard()))
    }

    @Test
    fun fuckProcessMapsToCoreNotPackageList() {
        val processModule = FuckProcess()
        assertEquals(FeatureIds.CORE, StatusProducers.featureFor(processModule))
        assertEquals("runtime_config", StatusProducers.componentFor(processModule))
    }

    @Test
    fun aLateRetryIsAttributedAndDrainable() {
        var notified: String? = null
        HookStatusRecorder.setLateInstallListener { notified = it }
        try {
            // Fresh Install: what the module's own pass recorded (it missed a
            // class and installed nothing).
            val install = HookStatusRecorder.record(FakeModule {}) {
                HookStatusRecorder.onClassMissed()
            }
            assertEquals(StatusState.FAILED, HookStatusRecorder.stateOf(install))

            // The retry runs outside any scope, exactly as `Targets` does from a
            // framework callback.
            HookStatusRecorder.runAs("LateModule") { HookStatusRecorder.onHookInstalled() }
            assertEquals("LateModule", notified)

            val late = HookStatusRecorder.drainLate()
            assertEquals(1, late["LateModule"]?.hooksInstalled)
            // Draining again yields nothing: the counts were moved, not copied.
            assertTrue(HookStatusRecorder.drainLate().isEmpty())
        } finally {
            HookStatusRecorder.setLateInstallListener(null)
        }
    }

    @Test
    fun aLateRetryOutsideAScopeStillRunsTheInstall() {
        var ran = false
        HookStatusRecorder.runAs("Anything") { ran = true }
        assertTrue(ran)
        HookStatusRecorder.drainLate()
    }

    @Suppress("UNCHECKED_CAST")
    private fun registryModules(): List<HookModule> {
        val registry = HookRegistry()
        val field = registry.javaClass.declaredFields.first { it.name == "modules" }
        field.isAccessible = true
        return field.get(registry) as List<HookModule>
    }
}
