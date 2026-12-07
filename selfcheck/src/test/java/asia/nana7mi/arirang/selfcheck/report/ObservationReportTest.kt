package asia.nana7mi.arirang.selfcheck.report

import asia.nana7mi.arirang.diagnostics.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ObservationReportTest {
    private val report = ObservationReport("request-1", SelfCheckContract.PACKAGE, 1000L,
        listOf(Observation.value("device_info/model", "Model"), Observation("wifi/scanResults", emptyList())))
    @Test fun structuredRoundTripPreservesEmptyListsAndUnavailableFields() {
        val input = report.copy(observations = report.observations + Observation.value("location/nativeCache/latitude", null))
        assertEquals(input, SelfCheckContract.decode(SelfCheckContract.encode(input)))
    }
    @Test fun futureSchemaWrongPackageDuplicatesAndOversizedReportsAreRejected() {
        val json = SelfCheckContract.encode(report)
        assertNull(SelfCheckContract.decode(JSONObject(json).put("schema", 2).toString()))
        assertNull(SelfCheckContract.decode(JSONObject(json).put("packageName", "other.package").toString()))
        val duplicate = JSONObject(json)
        duplicate.getJSONArray("observations").put(duplicate.getJSONArray("observations").get(0))
        assertNull(SelfCheckContract.decode(duplicate.toString()))
        assertNull(SelfCheckContract.decode("x".repeat(SelfCheckContract.MAX_BYTES + 1)))
    }
    @Test fun largeCollectionsReturnExplicitlyTruncatedEvidence() {
        val large = report.copy(observations = listOf(Observation("package_list/channel/0", List(1000) { "x".repeat(1000) })))
        val document = SelfCheckContract.encodeBounded(large)
        assertTrue(document.toByteArray().size <= SelfCheckContract.MAX_BYTES)
        val decoded = SelfCheckContract.decode(document)!!
        assertEquals("truncated", decoded.observations.single().problem)
        assertTrue(decoded.observations.single().values.size < 1000)
    }
    @Test fun valuesMustBeStringsAndMalformedKeysAreRejected() {
        val root = JSONObject(SelfCheckContract.encode(report))
        root.getJSONArray("observations").getJSONObject(0).put("values", JSONArray().put(123))
        assertNull(SelfCheckContract.decode(root.toString()))
        root.getJSONArray("observations").getJSONObject(0).put("values", JSONArray()).put("key", "../file")
        assertNull(SelfCheckContract.decode(root.toString()))
    }
    @Test fun clipboardDigestIsSaltedByRequestIdAndProblemCodesRoundTrip() {
        val digestA = SelfCheckContract.clipboardDigest("req-a", "hello")
        val digestB = SelfCheckContract.clipboardDigest("req-b", "hello")
        assertEquals(64, digestA.length)
        assertNotEquals(digestA, digestB)
        assertEquals(digestA, SelfCheckContract.clipboardDigest("req-a", "hello"))
        val input = report.copy(observations = listOf(
            Observation.problem("unique_identifier/serial", ObservationProblems.PLATFORM_RESTRICTED),
            Observation.value("unique_identifier/widevineId", null, ObservationProblems.UNSUPPORTED_HAL),
            Observation.value("clipboard/readDigest", digestA),
        ))
        assertEquals(input, SelfCheckContract.decode(SelfCheckContract.encode(input)))
    }
}
