package asia.nana7mi.arirang.data.diagnostics

import asia.nana7mi.arirang.BuildConfig
import asia.nana7mi.arirang.data.config.ConfigIds
import asia.nana7mi.arirang.diagnostics.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ObservationComparisonTest {
    private fun report(vararg observations: Observation) =
        ObservationReport("request", SelfCheckContract.PACKAGE, 1000L, observations.toList())

    private fun config(body: String) = JSONObject(body)

    @Test fun missingAndDeniedObservationsCannotVerifyAnEnabledFeature() {
        val expectation = Expectation("device_info/model", listOf("expected"))
        assertEquals(Verification.UNKNOWN, ObservationComparison.compare(expectation, null).state)
        assertEquals(
            Verification.UNKNOWN,
            ObservationComparison.compare(expectation, Observation(expectation.key, emptyList(), "unavailable")).state
        )
        assertEquals(
            Verification.UNKNOWN,
            ObservationComparison.compare(
                expectation,
                Observation.problem(expectation.key, ObservationProblems.PERMISSION_DENIED)
            ).state
        )
        assertEquals(Verification.UNKNOWN, ObservationComparison.feature(config("""{"enabled":true}"""), listOf(expectation), report()).state)
        assertEquals(Verification.DISABLED, ObservationComparison.feature(config("""{"enabled":false}"""), listOf(expectation), report()).state)
    }

    @Test fun mismatchWinsEvenIfOtherChannelsAreUnavailable() {
        val expectations = listOf(
            Expectation("wifi/manager/currentSsid", listOf("configured")),
            Expectation("wifi/transport/currentSsid", listOf("configured"))
        )
        val result = ObservationComparison.feature(
            config("""{"enabled":true}"""),
            expectations,
            report(Observation.value(expectations[0].key, "real"))
        )
        assertEquals(Verification.MISMATCH, result.state)
        assertEquals(listOf(Verification.MISMATCH, Verification.UNKNOWN), result.rows.map { it.state })
    }

    @Test fun nativePrecisionLevelsUseOneTwoAndZeroDecimalPlaces() {
        fun state(level: Int, sample: String) = ObservationComparison.compare(
            Expectation("sensor/samples/1", listOf(level.toString()), ComparisonKind.PRECISION),
            Observation.value("sensor/samples/1", sample)
        ).state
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

        val tzConfig = config("""{"enabled":true,"timeZoneId":"Asia/Tokyo","languageTag":"ja-JP"}""")
        val tzDisabledRules = DiagnosticExpectations.build(ConfigIds.SYSTEM_SETTING, tzConfig, perAppTimeZoneEnabled = false)
        assertFalse(tzDisabledRules.any { it.key.startsWith("system_setting/timeZoneId/") })
        assertTrue(tzDisabledRules.any { it.key.startsWith("system_setting/languageTag/") })

        val tzEnabledRules = DiagnosticExpectations.build(ConfigIds.SYSTEM_SETTING, tzConfig, perAppTimeZoneEnabled = true)
        assertTrue(tzEnabledRules.any { it.key.startsWith("system_setting/timeZoneId/") })
    }

    @Test fun packageFilteringCoversFourteenChannelsAndTreatsPlatformRestrictedShellHonesty() {
        val hidden = config("""{"enabled":true,"defaultMode":"ALL_HIDDEN"}""")
        val rules = DiagnosticExpectations.build(ConfigIds.PACKAGE_LIST, hidden)
        assertEquals(14, rules.size)
        val firstRule = rules.first()
        assertEquals(
            Verification.MATCH,
            ObservationComparison.compare(firstRule, Observation(firstRule.key, listOf("android", BuildConfig.APPLICATION_ID))).state
        )
        assertEquals(
            Verification.MISMATCH,
            ObservationComparison.compare(firstRule, Observation(firstRule.key, listOf("leaked.package"))).state
        )

        // When channels 0..9, 11..13 match and shell channel 10 is refused by Android OS,
        // observable scope matches while preserving the RESTRICTED row.
        val observations = (0 until 14).map { idx ->
            if (idx == 10) Observation.problem("package_list/channel/10", ObservationProblems.PLATFORM_RESTRICTED)
            else Observation("package_list/channel/$idx", listOf("android"))
        }
        val cleanResult = ObservationComparison.feature(hidden, rules, report(*observations.toTypedArray()))
        assertEquals(Verification.MATCH, cleanResult.state)
        assertEquals(Verification.RESTRICTED, cleanResult.rows[10].state)
        assertEquals(ObservationProblems.PLATFORM_RESTRICTED, cleanResult.rows[10].problem)

        // If shell channel 10 somehow runs and leaks a package, MISMATCH still wins.
        val leakedObservations = observations.mapIndexed { idx, obs ->
            if (idx == 10) Observation("package_list/channel/10", listOf("com.leaked.app")) else obs
        }
        assertEquals(
            Verification.MISMATCH,
            ObservationComparison.feature(hidden, rules, report(*leakedObservations.toTypedArray())).state
        )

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

    @Test fun sensorInjectionBlacklistVendorKeywordsOverridesAndAbsentPrecision() {
        val entry = Observation.tuple("1", "Injected", "Vendor")
        assertEquals(Verification.MISMATCH, ObservationComparison.compare(Expectation("sensor/list", listOf(entry), ComparisonKind.CONTAINS), Observation("sensor/list", emptyList())).state)
        assertEquals(Verification.MATCH, ObservationComparison.compare(Expectation("sensor/list", listOf(entry), ComparisonKind.CONTAINS), Observation("sensor/list", listOf(entry, "other"))).state)

        val sensorConfig = config(
            """{
                "enabled":true,
                "hideAll":false,
                "vendorReplacement":"Generic",
                "vendorKeywords":"Qualcomm, Bosch",
                "sensorEntries":[
                    {"type":1,"name":"Fake Accel","vendor":"Generic","hidden":false,"isCustom":false},
                    {"type":4,"name":"Real Gyro","vendor":"Bosch","hidden":true,"isCustom":false},
                    {"type":5,"name":"Custom Light","vendor":"Generic","hidden":false,"isCustom":true}
                ],
                "precisionBySensorType":{"1":1,"13":2}
            }"""
        )
        val rules = DiagnosticExpectations.build(ConfigIds.SENSOR, sensorConfig)
        val observedList = listOf(
            Observation.tuple("1", "Fake Accel", "Generic"),
            Observation.tuple("5", "Custom Light", "Generic")
        )
        val okReport = report(
            Observation("sensor/list", observedList),
            Observation("sensor/samples/1", listOf("9.8", "0.1", "-0.2"))
        )
        val result = ObservationComparison.feature(sensorConfig, rules, okReport)
        assertEquals(Verification.MATCH, result.state)
        val absentPrecision = result.rows.first { it.key == "sensor/samples/13" }
        assertEquals(Verification.RESTRICTED, absentPrecision.state)
        assertEquals(ObservationProblems.SENSOR_ABSENT, absentPrecision.problem)

        // Leaked Qualcomm keyword triggers MISMATCH on vendorKeywords.
        val leakedKeywordReport = report(
            Observation(
                "sensor/list",
                listOf(
                    Observation.tuple("1", "Fake Accel", "Generic"),
                    Observation.tuple("2", "Mag", "Qualcomm"),
                    Observation.tuple("5", "Custom Light", "Generic")
                )
            ),
            Observation("sensor/samples/1", listOf("9.8", "0.1", "-0.2"))
        )
        assertEquals(Verification.MISMATCH, ObservationComparison.feature(sensorConfig, rules, leakedKeywordReport).state)
    }

    @Test fun matchedPlusUnavailableProducesPartialNotUnknown() {
        val expectations = listOf(
            Expectation("unique_identifier/androidId", listOf("0123456789abcdef")),
            Expectation("unique_identifier/serial", listOf("SERIAL123"))
        )
        val result = ObservationComparison.feature(
            config("""{"enabled":true}"""),
            expectations,
            report(
                Observation.value("unique_identifier/androidId", "0123456789abcdef"),
                Observation("unique_identifier/serial", emptyList(), "unavailable")
            )
        )
        assertEquals(Verification.PARTIAL, result.state)
        assertEquals(listOf(Verification.MATCH, Verification.UNKNOWN), result.rows.map { it.state })
    }

    @Test fun uniqueIdentifierDistinguishesPlatformRestrictedFromMissingAndDerivesTac() {
        val idConfig = config(
            """{
                "enabled":true,
                "androidId":"0123456789abcdef",
                "gaid":"11111111-1111-1111-1111-111111111111",
                "appSetId":"22222222-2222-2222-2222-222222222222",
                "widevineDrmId":"aabbccdd",
                "serial":"SERIAL123",
                "imeiBySlot":{"0":"356938031000004","1":"356938031000012"}
            }"""
        )
        val rules = DiagnosticExpectations.build(ConfigIds.UNIQUE_IDENTIFIER, idConfig)
        assertTrue(rules.any { it.key == "unique_identifier/tacBySlot/0" && it.values == listOf("35693803") })

        val restrictedReport = report(
            Observation.value("unique_identifier/androidId", "0123456789abcdef"),
            Observation.value("unique_identifier/gaid", "11111111-1111-1111-1111-111111111111"),
            Observation.value("unique_identifier/appSetId", "22222222-2222-2222-2222-222222222222"),
            Observation.problem("unique_identifier/widevineDrmId", ObservationProblems.UNSUPPORTED_HAL),
            Observation.problem("unique_identifier/serial", ObservationProblems.PLATFORM_RESTRICTED),
            Observation.problem("unique_identifier/property/ro.serialno", ObservationProblems.PLATFORM_RESTRICTED),
            Observation.problem("unique_identifier/property/ro.boot.serialno", ObservationProblems.PLATFORM_RESTRICTED),
            Observation.problem("unique_identifier/imeiBySlot/0", ObservationProblems.PLATFORM_RESTRICTED),
            Observation.problem("unique_identifier/imeiBySlot/1", ObservationProblems.SLOT_ABSENT),
            Observation.value("unique_identifier/tacBySlot/0", "35693803"),
            Observation.problem("unique_identifier/tacBySlot/1", ObservationProblems.SLOT_ABSENT)
        )
        val result = ObservationComparison.feature(idConfig, rules, restrictedReport)
        assertEquals(Verification.MATCH, result.state)
        assertEquals(4, result.rows.count { it.state == Verification.MATCH })
        assertEquals(7, result.rows.count { it.state == Verification.RESTRICTED })

        // All-restricted (zero observable matches) must NEVER report MATCH.
        val serialOnly = config("""{"enabled":true,"serial":"SERIAL123"}""")
        val serialOnlyResult = ObservationComparison.feature(
            serialOnly,
            DiagnosticExpectations.build(ConfigIds.UNIQUE_IDENTIFIER, serialOnly),
            report(
                Observation.problem("unique_identifier/serial", ObservationProblems.PLATFORM_RESTRICTED),
                Observation.problem("unique_identifier/property/ro.serialno", ObservationProblems.PLATFORM_RESTRICTED),
                Observation.problem("unique_identifier/property/ro.boot.serialno", ObservationProblems.PLATFORM_RESTRICTED)
            )
        )
        assertEquals(Verification.RESTRICTED, serialOnlyResult.state)

        // GMS unavailable is UNKNOWN (not RESTRICTED), so it produces PARTIAL.
        val gmsMissing = restrictedReport.copy(
            observations = restrictedReport.observations.map {
                if (it.key == "unique_identifier/gaid") Observation.problem(it.key, ObservationProblems.GMS_UNAVAILABLE) else it
            }
        )
        assertEquals(Verification.PARTIAL, ObservationComparison.feature(idConfig, rules, gmsMissing).state)
    }

    @Test fun uniqueIdentifierUsesPhoneCountForExtraConfiguredSlotsAndFiltersUnsafeSerialProps() {
        val multiSlotConfig = config(
            """{
                "enabled":true,
                "androidId":"0123456789abcdef",
                "serial":"BAD SERIAL WITH SPACES",
                "imeiBySlot":{"0":"356938031000004","2":"359185401000012"}
            }"""
        )
        val rules = DiagnosticExpectations.build(ConfigIds.UNIQUE_IDENTIFIER, multiSlotConfig)
        assertTrue(rules.any { it.key == "unique_identifier/serial" })
        assertFalse(rules.any { it.key == "unique_identifier/property/ro.serialno" })
        assertFalse(rules.any { it.key == "unique_identifier/property/ro.boot.serialno" })

        val twoSlotDeviceReport = report(
            Observation.value("unique_identifier/androidId", "0123456789abcdef"),
            Observation.problem("unique_identifier/serial", ObservationProblems.PLATFORM_RESTRICTED),
            Observation.value("unique_identifier/phoneCount", "2"),
            Observation.problem("unique_identifier/imeiBySlot/0", ObservationProblems.PLATFORM_RESTRICTED),
            Observation.value("unique_identifier/tacBySlot/0", "35693803")
        )
        val result = ObservationComparison.feature(multiSlotConfig, rules, twoSlotDeviceReport)
        assertEquals(Verification.MATCH, result.state)
        val absentImei2 = result.rows.first { it.key == "unique_identifier/imeiBySlot/2" }
        val absentTac2 = result.rows.first { it.key == "unique_identifier/tacBySlot/2" }
        assertEquals(Verification.RESTRICTED, absentImei2.state)
        assertEquals(ObservationProblems.SLOT_ABSENT, absentImei2.problem)
        assertEquals(Verification.RESTRICTED, absentTac2.state)
        assertEquals(ObservationProblems.SLOT_ABSENT, absentTac2.problem)

        // Missing observation for an existing slot (< phoneCount) stays UNKNOWN, not SLOT_ABSENT.
        val threeSlotMissing = twoSlotDeviceReport.copy(
            observations = twoSlotDeviceReport.observations.map {
                if (it.key == "unique_identifier/phoneCount") Observation.value(it.key, "3") else it
            }
        )
        val partialResult = ObservationComparison.feature(multiSlotConfig, rules, threeSlotMissing)
        assertEquals(Verification.PARTIAL, partialResult.state)
        assertEquals(Verification.UNKNOWN, partialResult.rows.first { it.key == "unique_identifier/tacBySlot/2" }.state)
    }

    @Test fun clipboardVerificationSupportsAllowDenyAndInteractiveAsk() {
        val digest = SelfCheckContract.clipboardDigest("req-1", "secret-probe")

        val denyConfig = config("""{"enabled":true,"defaultPolicy":"DENY","appPolicies":[]}""")
        assertEquals(
            Verification.NOT_RUN,
            ObservationComparison.feature(denyConfig, DiagnosticExpectations.build(ConfigIds.CLIPBOARD, denyConfig), null).state
        )
        val denyRules = DiagnosticExpectations.build(ConfigIds.CLIPBOARD, denyConfig, clipboardProbeDigest = digest)
        assertEquals(
            Verification.MATCH,
            ObservationComparison.feature(denyConfig, denyRules, report(Observation("clipboard/readDigest", listOf("")))).state
        )
        assertEquals(
            Verification.MISMATCH,
            ObservationComparison.feature(denyConfig, denyRules, report(Observation("clipboard/readDigest", listOf(digest)))).state
        )

        val allowConfig = config(
            """{"enabled":true,"defaultPolicy":"DENY","appPolicies":[{"userId":0,"packageName":"${SelfCheckContract.PACKAGE}","policy":"ALLOW"}]}"""
        )
        val allowRules = DiagnosticExpectations.build(ConfigIds.CLIPBOARD, allowConfig, clipboardProbeDigest = digest, clipboardUserId = 0)
        assertEquals(
            Verification.MATCH,
            ObservationComparison.feature(allowConfig, allowRules, report(Observation("clipboard/readDigest", listOf(digest)))).state
        )
        assertEquals(
            Verification.MISMATCH,
            ObservationComparison.feature(allowConfig, allowRules, report(Observation("clipboard/readDigest", listOf("")))).state
        )

        val askConfig = config("""{"enabled":true,"defaultPolicy":"ASK","appPolicies":[]}""")
        val askResult = ObservationComparison.feature(
            askConfig,
            DiagnosticExpectations.build(ConfigIds.CLIPBOARD, askConfig),
            report()
        )
        assertEquals(Verification.RESTRICTED, askResult.state)
        assertEquals(ObservationProblems.INTERACTIVE_POLICY, askResult.rows.single().problem)
    }

    @Test fun deviceInfoAndWifiAndSimExpectationsStayAccurate() {
        val device = config("""{"enabled":true,"brand":"google","model":"Pixel","board":"cheetah","display":"SHOULD_NOT_EXPECT","time":12345}""")
        val deviceRules = DiagnosticExpectations.build(ConfigIds.DEVICE_INFO, device)
        assertTrue(deviceRules.any { it.key == "device_info/brand" })
        assertTrue(deviceRules.any { it.key == "device_info/property/ro.product.model" })
        assertTrue(deviceRules.any { it.key == "device_info/property/ro.product.vendor.model" })
        assertTrue(deviceRules.any { it.key == "device_info/property/ro.board.platform" })
        assertFalse(deviceRules.any { it.key == "device_info/display" })
        assertFalse(deviceRules.any { it.key == "device_info/time" })

        val wifi = config("""{"enabled":true,"unchangedCurrentWifi":false,"unchangedScanResults":true,"currentSsid":"Home","currentBssid":""}""")
        val wifiRules = DiagnosticExpectations.build(ConfigIds.WIFI, wifi)
        assertFalse(wifiRules.any { it.key.endsWith("/currentBssid") })

        val sim = config(
            """{"enabled":true,"hideSim":false,"simProfiles":[{"simSlotIndex":0,"displayName":"Rakuten","carrierName":"Rakuten","countryIso":"jp","mcc":"440","mnc":"11","iccId":"8981","number":"+81","cardId":0,"carrierId":123}]}"""
        )
        val simRules = DiagnosticExpectations.build(ConfigIds.SIM, sim)
        assertTrue(simRules.any { it.key == "sim/telephony/simOperator" && it.values == listOf("44011") })
        assertTrue(simRules.any { it.key == "sim/property/gsm.sim.operator.iso-country" && it.values == listOf("jp") })
    }

    @Test fun bluetoothScanVerificationHandlesHideReplaceNoSignalAndLeaks() {
        val hideBt = config(
            """{"enabled":true,"deviceName":"configured","unchangedConnectedDevices":true,"unchangedScanResults":false,"hideScanResults":true}"""
        )
        val hideRules = DiagnosticExpectations.build(ConfigIds.BLUETOOTH, hideBt)
        val baseNameObs = arrayOf(
            Observation.value("bluetooth/deviceName", "configured"),
            Observation.value("bluetooth/settings/deviceName", "configured"),
            Observation.value("bluetooth/settings/globalBluetoothName", "configured"),
            Observation.value("bluetooth/settings/secureBluetoothName", "configured")
        )
        assertEquals(
            Verification.MATCH,
            ObservationComparison.feature(
                hideBt,
                hideRules,
                report(*baseNameObs, Observation("bluetooth/scanResults", emptyList()))
            ).state
        )
        assertEquals(
            Verification.MISMATCH,
            ObservationComparison.feature(
                hideBt,
                hideRules,
                report(*baseNameObs, Observation("bluetooth/scanResults", listOf(Observation.tuple("Real", "aa:bb:cc:dd:ee:ff"))))
            ).state
        )
        assertEquals(
            Verification.PARTIAL,
            ObservationComparison.feature(
                hideBt,
                hideRules,
                report(*baseNameObs, Observation.problem("bluetooth/scanResults", ObservationProblems.FEATURE_OFF))
            ).state
        )

        val replaceBt = config(
            """{"enabled":true,"deviceName":"configured","unchangedConnectedDevices":true,"unchangedScanResults":false,"hideScanResults":false,"scanResults":[{"name":"FakeBT","address":"02:11:22:33:44:55"}]}"""
        )
        val replaceRules = DiagnosticExpectations.build(ConfigIds.BLUETOOTH, replaceBt)
        assertEquals(
            Verification.MATCH,
            ObservationComparison.feature(
                replaceBt,
                replaceRules,
                report(*baseNameObs, Observation("bluetooth/scanResults", listOf(Observation.tuple("FakeBT", "02:11:22:33:44:55"))))
            ).state
        )
        // Zero nearby beacons in replace mode must NOT falsely claim MATCH.
        val noBeacons = ObservationComparison.feature(
            replaceBt,
            replaceRules,
            report(*baseNameObs, Observation("bluetooth/scanResults", emptyList()))
        )
        assertEquals(Verification.PARTIAL, noBeacons.state)
        assertEquals(ObservationProblems.NO_SIGNAL, noBeacons.rows.last().problem)
        // A real device leaking in replace mode must report MISMATCH.
        assertEquals(
            Verification.MISMATCH,
            ObservationComparison.feature(
                replaceBt,
                replaceRules,
                report(*baseNameObs, Observation("bluetooth/scanResults", listOf(Observation.tuple("RealBT", "aa:bb:cc:dd:ee:ff"))))
            ).state
        )
    }
}
