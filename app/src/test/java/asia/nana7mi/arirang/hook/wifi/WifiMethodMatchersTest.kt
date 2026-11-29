package asia.nana7mi.arirang.hook.wifi

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// Mirrors Android 17 jarjar'd Wi-Fi APEX return type name ending in .ParceledListSlice
internal class ParceledListSlice

class WifiMethodMatchersTest {

    @Suppress("unused")
    private class FakeWifiService {
        fun getScanResultsJarjar(): ParceledListSlice = ParceledListSlice()
        fun getScanResultsList(): List<String> = emptyList()
        fun getOther(): String = ""
    }

    @Test
    fun `matches jarjar ParceledListSlice and List return types`() {
        val jarjarMethod = FakeWifiService::class.java.getDeclaredMethod("getScanResultsJarjar")
        val listMethod = FakeWifiService::class.java.getDeclaredMethod("getScanResultsList")
        val otherMethod = FakeWifiService::class.java.getDeclaredMethod("getOther")

        assertTrue(jarjarMethod.returnsScanResults())
        assertTrue(listMethod.returnsScanResults())
        assertFalse(otherMethod.returnsScanResults())
    }
}
