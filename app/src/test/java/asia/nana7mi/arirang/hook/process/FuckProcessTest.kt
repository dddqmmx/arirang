package asia.nana7mi.arirang.hook.process

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FuckProcessTest {

    @Test
    fun parseGetpropCommand_handlesBinaryPathsDefaultsAndFlags() {
        assertEquals(
            "gsm.sim.operator.iso-country" to "",
            parseGetpropCommand(listOf("getprop", "gsm.sim.operator.iso-country"))
        )
        assertEquals(
            "gsm.operator.numeric" to "unknown",
            parseGetpropCommand(listOf("/system/bin/getprop", "gsm.operator.numeric", "unknown"))
        )
        assertEquals(
            "ro.product.model" to "",
            parseGetpropCommand(listOf("/bin/getprop", "ro.product.model"))
        )
        assertNull(parseGetpropCommand(listOf("getprop")))
        assertNull(parseGetpropCommand(listOf("getprop", "-Z", "gsm.operator.numeric")))
        assertNull(parseGetpropCommand(listOf("getprop", "-T")))
        assertNull(parseGetpropCommand(listOf("sh", "-c", "getprop gsm.operator.numeric")))
        assertNull(parseGetpropCommand(emptyList()))
    }

    @Test
    fun matches_targetsOnlyPhoneProcess() {
        val module = FuckProcess()
        assertTrue(module.matches("com.android.phone"))
        assertFalse(module.matches("android"))
        assertFalse(module.matches("asia.nana7mi.arirang.selfcheck"))
    }

    @Test
    fun mockProcess_exposesOutputAndZeroExitCode() {
        val process = FuckProcess.MockProcess("kp\n")
        assertEquals("kp\n", process.inputStream.bufferedReader().readText())
        assertEquals("", process.errorStream.bufferedReader().readText())
        assertEquals(0, process.waitFor())
        assertEquals(0, process.exitValue())
        process.destroy()
    }
}
