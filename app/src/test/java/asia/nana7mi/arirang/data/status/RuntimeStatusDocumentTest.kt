package asia.nana7mi.arirang.data.status

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RuntimeStatusDocumentTest {

    private fun document(
        schema: Int = 1,
        producer: String = "system_server",
        layer: String = "native",
        components: String = """[{"feature":"device_info","component":"build_fields","state":"ok","detail":"15/15"}]""",
        config: String = """{"source":"disk:de","error":"none","documentVersion":42,"sections":{"sim":7}}""",
        boot: String = """{"id":"boot-1","source":"boot_id"}"""
    ): String = """
        {"schema":$schema,"layer":"$layer","producer":"$producer",
         "boot":$boot,"process":{"pid":1,"uid":1000,"name":"system_server","role":"system_server"},
         "moduleVersion":"0.5.0-experimental","generatedAt":1700000000000,
         "config":$config,"components":$components}
    """.trimIndent()

    /** Decodes and insists the document was accepted; keeps the rest non-null. */
    private fun decode(payload: String): ProducerReport =
        requireNotNull(RuntimeStatusDocument.decode(payload))

    @Test
    fun decodesAWellFormedDocument() {
        val report = decode(document())
        assertEquals(StatusProducers.SYSTEM_SERVER, report.producer)
        assertEquals(StatusLayer.NATIVE, report.layer)
        assertEquals("boot-1", report.bootId)
        assertTrue(report.bootFromKernel)
        assertEquals(42L, report.config.documentVersion)
        assertEquals("disk:de", report.config.source)
        assertEquals(7L, report.config.sections["sim"])
        assertEquals(1, report.components.size)
        assertEquals(StatusState.OK, report.components[0].state)
        assertEquals("15/15", report.components[0].detail)
    }

    @Test
    fun dropsUnknownFeaturesAndComponents() {
        val report = decode(
            document(
                components = """[
                    {"feature":"device_info","component":"build_fields","state":"ok"},
                    {"feature":"device_info","component":"typo","state":"ok"},
                    {"feature":"made_up","component":"build_fields","state":"ok"},
                    {"feature":"sensor","component":"build_fields","state":"ok"}
                ]"""
            )
        )
        assertNotNull(report)
        assertEquals(1, report.components.size)
        assertEquals("build_fields", report.components[0].component)
    }

    @Test
    fun anUnknownStateNameBecomesUnknown() {
        val report = decode(
            document(
                components = """[{"feature":"sensor","component":"sensor_list","state":"healthy"}]"""
            )
        )
        assertNotNull(report)
        assertEquals(StatusState.UNKNOWN, report.components[0].state)
    }

    @Test
    fun aNewerSchemaClaimsNothing() {
        val report = decode(document(schema = 2))
        // The document is still readable -- its config block is the useful part --
        // but no component may be reported as ok by a writer this build cannot read.
        assertEquals(StatusState.UNKNOWN, report.components[0].state)
    }

    @Test
    fun aClockDerivedBootIdIsMarkedAsSuch() {
        val report = decode(
            document(boot = """{"id":"clock-29333333","source":"clock"}""")
        )
        assertFalse(report.bootFromKernel)
        assertEquals("clock-29333333", report.bootId)
    }

    @Test
    fun rejectsMalformedOrHostileInput() {
        assertNull(RuntimeStatusDocument.decode(""))
        assertNull(RuntimeStatusDocument.decode("not json"))
        assertNull(RuntimeStatusDocument.decode("[]"))
        assertNull(RuntimeStatusDocument.decode(document(schema = 0)))
        assertNull(RuntimeStatusDocument.decode(document(layer = "bogus")))
        // The producer name becomes a file-name stem at the sink.
        assertNull(RuntimeStatusDocument.decode(document(producer = "../escape")))
        assertNull(RuntimeStatusDocument.decode(document(producer = "Upper")))
        // Over the size ceiling.
        assertNull(RuntimeStatusDocument.decode("x".repeat(RuntimeStatusDocument.MAX_DOCUMENT_BYTES + 1)))
    }

    @Test
    fun ignoresUnknownTopLevelKeys() {
        val payload = document().dropLast(1) + ""","extra":{"unknown":true}}"""
        val report = decode(payload)
        assertEquals(1, report.components.size)
    }

    @Test
    fun toleratesAWrongTypedSectionMap() {
        val report = decode(
            document(config = """{"source":"companion","error":"none","sections":{"sim":"text"}}""")
        )
        assertEquals("companion", report.config.source)
        // A non-numeric section version reads as zero rather than failing the
        // whole document: the row is still useful evidence.
        assertEquals(0L, report.config.sections["sim"])
    }

    @Test
    fun aMissingProcessBlockIsNotFatal() {
        // Only the fields the reader acts on are required. A document from a
        // producer that has no process identity (the shell) is still valid.
        val payload = """{"schema":1,"layer":"shell","producer":"boot",
            "boot":{"id":"b","source":"boot_id"},"config":{"source":"disk"},
            "components":[{"feature":"core","component":"config_load","state":"ok"}]}"""
        val report = decode(payload)
        assertEquals(StatusLayer.SHELL, report.layer)
    }
}
