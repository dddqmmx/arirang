package asia.nana7mi.arirang.data.diagnostics

import asia.nana7mi.arirang.BuildConfig
import asia.nana7mi.arirang.data.config.ConfigIds
import asia.nana7mi.arirang.diagnostics.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ObservationComparisonTest {
    private fun report(vararg observations: Observation) = ObservationReport("request", SelfCheckContract.PACKAGE, 1000L, observations.toList())
    private fun config(body: String) = JSONObject(body)

    @Test fun missingAndDeniedObservationsCannotVerifyAnEnabledFeature() {
        val expectation = Expectation("device_info/model", listOf("expected"))
        assertEquals(Verification.UNKNOWN, ObservationComparison.compare(expectation, null).state)
        assertEquals(Verification.UNKNOWN, ObservationComparison.compare(expectation, Observation(expectation.key, emptyList(), "unavailable")).state)
        assertEquals(Verification.UNKNOWN, ObservationComparison.feature(config("""{"enabled":true}"""), listOf(expectation), report()).state)
        assertEquals(Verification.DISABLED, ObservationComparison.feature(config("""{"enabled":false}"""), listOf(expectation), report()).state)
    }

    @Test fun mismatchWinsEvenIfOtherChannelsAreUnavailable() {
        val expectations = listOf(Expectation("wifi/manager/currentSsid", listOf("configured")), Expectation("wifi/transport/currentSsid", listOf("configured")))
        val result = ObservationComparison.feature(config("""{"enabled":true}"""), expectations, report(Observation.value(expectations[0].key, "real")))
        assertEquals(Verification.MISMATCH, result.state)
        assertEquals(listOf(Verification.MISMATCH, Verification.UNKNOWN), result.rows.map { it.state })
    }

    @Test fun nativePrecisionLevelsUseOneTwoAndZeroDecimalPlaces() {
        fun state(level: Int, sample: String) = ObservationComparison.compare(Expectation("sensor/samples/1", listOf(level.toString()), ComparisonKind.PRECISION), Observation.value("sensor/samples/1", sample)).state
        assertEquals(Verification.MATCH, state(1, "9.8"))
        assertEquals(Verification.MISMATCH, state(1, "9.81"))
        assertEquals(Verification.MATCH, state(2, "9.81"))
        assertEquals(Verification.MISMATCH, state(3, "9.8"))
        assertEquals(Verification.MATCH, state(3, "10.0"))
        assertEquals(Verification.MISMATCH, state(1, "NaN"))
    }

    @Test fun perPackageLocationAndLocaleRulesOverrideGlobalSettings() {
        val location = config("""{"enabled":true,"unchangedDefault":true,"latitude":1,"perPackage":{"${SelfCheckContract.PACKAGE}":{"enabled":true,"latitude":5}}}""")
        val rules = DiagnosticExpectations.build(ConfigIds.LOCATION, location)
        assertTrue(rules.any { it.key == "location/nativeCache/latitude" && it.values == listOf("5") })
        val locale = config("""{"enabled":true,"languageTag":"en-US","perPackage":{"${SelfCheckContract.PACKAGE}":{"enabled":true,"languageTag":"zh-Hans-CN"}}}""")
        val localeRules = DiagnosticExpectations.build(ConfigIds.SYSTEM_SETTING, locale)
        val observed = localeRules.map { Observation.value(it.key, "zh-Hans-CN-u-fw-mon") }.toTypedArray()
        assertEquals(Verification.MATCH, ObservationComparison.feature(locale, localeRules, report(*observed)).state)
        val exempt = config("""{"enabled":true,"perPackage":{"${SelfCheckContract.PACKAGE}":{"enabled":false}},"languageTag":"en-US"}""")
        assertTrue(DiagnosticExpectations.build(ConfigIds.SYSTEM_SETTING, exempt).isEmpty())
    }

    @Test fun packageFilteringAllowsBuiltInExemptionsAndInheritsTemplateParents() {
        val hidden = config("""{"enabled":true,"defaultMode":"ALL_HIDDEN"}""")
        val rule = DiagnosticExpectations.build(ConfigIds.PACKAGE_LIST, hidden).first()
        assertEquals(Verification.MATCH, ObservationComparison.compare(rule, Observation(rule.key, listOf("android", BuildConfig.APPLICATION_ID))).state)
        assertEquals(Verification.MISMATCH, ObservationComparison.compare(rule, Observation(rule.key, listOf("leaked.package"))).state)
        val templates = config("""{"enabled":true,"defaultMode":"TEMPLATE","defaultTemplateId":"child","templates":[{"id":"parent","visiblePackages":["parent.pkg"]},{"id":"child","parentId":"parent","visiblePackages":["child.pkg"],"listMode":"WHITELIST"}]}""")
        val whitelist = DiagnosticExpectations.build(ConfigIds.PACKAGE_LIST, templates).first()
        assertTrue(whitelist.values.containsAll(listOf("parent.pkg", "child.pkg")))
    }

    @Test fun emptyReadAndUnsupportedProbeAreDifferent() {
        val expected = Expectation("wifi/scanResults", emptyList(), ComparisonKind.SET)
        assertEquals(Verification.MATCH, ObservationComparison.compare(expected, Observation(expected.key, emptyList())).state)
        assertEquals(Verification.UNKNOWN, ObservationComparison.compare(expected, null).state)
        assertEquals(Verification.UNKNOWN, ObservationComparison.compare(expected.copy(kind = ComparisonKind.UNSUPPORTED), Observation(expected.key, emptyList())).state)
    }

    @Test fun sensorInjectionMustBePresentAndBlacklistMustBeAbsent() {
        val entry = Observation.tuple("1", "Injected", "Vendor")
        assertEquals(Verification.MISMATCH, ObservationComparison.compare(Expectation("sensor/list", listOf(entry), ComparisonKind.CONTAINS), Observation("sensor/list", emptyList())).state)
        assertEquals(Verification.MATCH, ObservationComparison.compare(Expectation("sensor/list", listOf(entry), ComparisonKind.CONTAINS), Observation("sensor/list", listOf(entry, "other"))).state)
    }
}
