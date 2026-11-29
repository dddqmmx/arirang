package asia.nana7mi.arirang.service

import asia.nana7mi.arirang.data.status.RuntimeStatusDocument
import asia.nana7mi.arirang.data.status.StatusLayer
import asia.nana7mi.arirang.data.status.StatusPaths
import asia.nana7mi.arirang.data.status.StatusProducers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.Executor

class StatusReportSinkTest {

    @get:Rule
    val tempDir = TemporaryFolder()

    @Test
    fun submitPersistsXposedAndNativeDocumentsSeparatelyForSameProducer() {
        val statusDir = tempDir.newFolder("status")
        val sink = StatusReportSink(
            fileResolver = { layer, producer -> StatusPaths.fileIn(statusDir, layer, producer) },
            executor = Executor(Runnable::run)
        )

        val xposedDoc = validDocument("xposed", StatusProducers.SYSTEM_SERVER, "clipboard", "access_hooks")
        val nativeDoc = validDocument("native", StatusProducers.SYSTEM_SERVER, "sensor", "sensor_list")

        assertTrue(sink.submit(StatusProducers.SYSTEM_SERVER, xposedDoc))
        assertTrue(sink.submit(StatusProducers.SYSTEM_SERVER, nativeDoc))

        val xposedFile = StatusPaths.fileIn(statusDir, StatusLayer.XPOSED, StatusProducers.SYSTEM_SERVER)!!
        val nativeFile = StatusPaths.fileIn(statusDir, StatusLayer.NATIVE, StatusProducers.SYSTEM_SERVER)!!
        assertTrue("expected xposed-system_server.json to be written", xposedFile.isFile)
        assertTrue("expected native-system_server.json to be written", nativeFile.isFile)

        val decodedXposed = RuntimeStatusDocument.decode(xposedFile.readText())
        val decodedNative = RuntimeStatusDocument.decode(nativeFile.readText())
        assertNotNull(decodedXposed)
        assertNotNull(decodedNative)
        assertEquals(StatusLayer.XPOSED, decodedXposed!!.layer)
        assertEquals(StatusProducers.SYSTEM_SERVER, decodedXposed.producer)
        assertEquals(StatusLayer.NATIVE, decodedNative!!.layer)
        assertEquals(StatusProducers.SYSTEM_SERVER, decodedNative.producer)
    }

    @Test
    fun submitRejectsMismatchedProducerOrInvalidName() {
        val statusDir = tempDir.newFolder("status-reject")
        val sink = StatusReportSink(
            fileResolver = { layer, producer -> StatusPaths.fileIn(statusDir, layer, producer) },
            executor = Executor(Runnable::run)
        )

        val doc = validDocument("xposed", StatusProducers.PHONE, "sim", "telephony_hooks")
        assertFalse(sink.submit(StatusProducers.SYSTEM_SERVER, doc))
        assertFalse(sink.submit("xposed:phone", doc))
        assertTrue(statusDir.listFiles().orEmpty().isEmpty())
    }

    private fun validDocument(layer: String, producer: String, feature: String, component: String): String =
        """{"schema":1,"layer":"$layer","producer":"$producer","boot":{"id":"boot-1","source":"boot_id"},"process":{"pid":100,"uid":1000,"name":"$producer","role":"$producer"},"generatedAt":1000,"config":{"source":"remote-prefs","error":"none","documentVersion":0},"components":[{"feature":"$feature","component":"$component","state":"ok","detail":"hooks=3"}]}"""
}
