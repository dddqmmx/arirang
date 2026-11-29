package asia.nana7mi.arirang.hook.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocationSpoofingTest {

    private val tokyoProfile = LocationProfile(
        enabled = true,
        latitude = 35.6762,
        longitude = 139.6503,
        altitude = 40.5,
        accuracy = 3.0f,
        speed = 0.0f,
        bearing = 0.0f,
        satellites = 14
    )

    @Test
    fun `spoofNmea rewrites GGA coordinates and recomputes checksum`() {
        val raw = "\$GPGGA,123519,4807.038,N,01131.000,E,1,08,0.9,545.4,M,46.9,M,,*47"
        val rewritten = spoofNmea(raw, tokyoProfile)

        assertTrue(rewritten.startsWith("\$GPGGA,123519,3540.5720,N,13939.0180,E,1,14,0.9,40.5,"))
        assertChecksumValid(rewritten)
    }

    @Test
    fun `spoofNmeaBuffer rewrites GGA in place and preserves trailing CRLF`() {
        val raw = "\$GPGGA,123519,4807.038,N,01131.000,E,1,08,0.9,545.4,M,46.9,M,,*47\r\n"
        val buffer = ByteArray(256)
        val rawBytes = raw.toByteArray(Charsets.US_ASCII)
        System.arraycopy(rawBytes, 0, buffer, 0, rawBytes.size)

        val newLength = spoofNmeaBuffer(buffer, rawBytes.size, tokyoProfile)
        val decoded = String(buffer, 0, newLength, Charsets.US_ASCII)

        assertTrue(decoded.endsWith("\r\n"))
        assertTrue(decoded.contains("3540.5720,N,13939.0180,E"))
        assertChecksumValid(decoded.trimEnd('\r', '\n'))
    }

    @Test
    fun `spoofNmeaBuffer leaves unrelated sentences untouched`() {
        val raw = "\$GPGSV,3,1,11,03,03,111,00*70\r\n"
        val buffer = raw.toByteArray(Charsets.US_ASCII).copyOf(128)
        val len = spoofNmeaBuffer(buffer, raw.length, tokyoProfile)

        assertEquals(raw.length, len)
        assertEquals(raw, String(buffer, 0, len, Charsets.US_ASCII))
    }

    @Test
    fun `spoofNmeaBuffer refuses overflow when buffer is too small`() {
        val raw = "\$GPGGA,123519,4807.0,N,01131.0,E,1,08,0.9,5.0,M,0.0,M,,*00"
        val tightBuffer = raw.toByteArray(Charsets.US_ASCII)
        val len = spoofNmeaBuffer(tightBuffer, tightBuffer.size, tokyoProfile)

        assertEquals(tightBuffer.size, len)
        assertEquals(raw, String(tightBuffer, 0, len, Charsets.US_ASCII))
    }

    @Test
    fun `isLocationListCallbackMethod matches Android 12-17 ILocationListener signature`() {
        val matching = FakeLocationListener::class.java.getDeclaredMethod(
            "onLocationChanged",
            List::class.java,
            Any::class.java
        )
        val nonMatchingName = FakeLocationListener::class.java.getDeclaredMethod(
            "onFlushComplete",
            List::class.java
        )
        val nonMatchingParam = FakeLocationListener::class.java.getDeclaredMethod(
            "onLocationChanged",
            String::class.java
        )

        assertTrue(matching.isLocationListCallbackMethod())
        assertFalse(nonMatchingName.isLocationListCallbackMethod())
        assertFalse(nonMatchingParam.isLocationListCallbackMethod())
    }

    @Test
    fun `hasDeclaredMethodInHierarchy finds inherited methods and rejects absent ones`() {
        assertTrue(ChildListener::class.java.hasDeclaredMethodInHierarchy("onLocationChanged"))
        assertTrue(ChildListener::class.java.hasDeclaredMethodInHierarchy("childOnly"))
        assertFalse(ChildListener::class.java.hasDeclaredMethodInHierarchy("nonExistentMethod"))
    }

    private fun assertChecksumValid(sentence: String) {
        val star = sentence.lastIndexOf('*')
        assertTrue("missing checksum star: $sentence", star > 1)
        val body = sentence.substring(1, star)
        val expected = body.fold(0) { acc, c -> acc xor c.code }
        val actual = sentence.substring(star + 1).toInt(16)
        assertEquals(expected, actual)
    }

    private open class FakeLocationListener {
        fun onLocationChanged(locations: List<Any>, callback: Any?) {}
        fun onLocationChanged(provider: String) {}
        fun onFlushComplete(items: List<Any>) {}
    }

    private class ChildListener : FakeLocationListener() {
        fun childOnly() {}
    }
}
