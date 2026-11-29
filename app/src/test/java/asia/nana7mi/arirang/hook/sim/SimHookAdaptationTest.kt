package asia.nana7mi.arirang.hook.sim

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SimHookAdaptationTest {

    private val slot0 = SimHookDefaults.PROFILES_BY_SLOT.getValue(0)
    private val slot1 = SimHookDefaults.PROFILES_BY_SLOT.getValue(1)

    private fun enabledConfig(
        hideSim: Boolean = false,
        profiles: Map<Int, SimProfile> = mapOf(0 to slot0)
    ): SimHookConfig = SimHookConfig(
        enabled = true,
        hideSim = hideSim,
        profilesBySlot = profiles,
        uniqueIdentifiers = UniqueIdentifierHookConfig()
    )

    @Test
    fun resolveSimProfileBySlot_handlesExactSlotSentinelsAndHideSim() {
        val singleSlot = enabledConfig(profiles = mapOf(0 to slot0))
        assertEquals(slot0, resolveSimProfileBySlot(singleSlot, 0, allowFallback = false))
        assertNull(resolveSimProfileBySlot(singleSlot, 1, allowFallback = false))
        assertEquals(slot0, resolveSimProfileBySlot(singleSlot, -1, allowFallback = false))
        assertEquals(slot0, resolveSimProfileBySlot(singleSlot, Int.MAX_VALUE, allowFallback = false))

        val hidden = enabledConfig(hideSim = true, profiles = mapOf(0 to slot0, 1 to slot1))
        assertNull(resolveSimProfileBySlot(hidden, 0, allowFallback = true))
        assertNull(resolveSimProfileBySlot(hidden, Int.MAX_VALUE, allowFallback = true))
    }

    @Test
    fun resolveSimProfileBySubId_handlesExactSubIdSentinelsAndHideSim() {
        val dualSlot = enabledConfig(profiles = mapOf(0 to slot0, 1 to slot1))
        assertEquals(slot1, resolveSimProfileBySubId(dualSlot, slot1.subId, allowFallback = false))
        assertNull(resolveSimProfileBySubId(dualSlot, 99, allowFallback = false))
        assertEquals(slot0, resolveSimProfileBySubId(dualSlot, -1, allowFallback = false))
        assertEquals(slot0, resolveSimProfileBySubId(dualSlot, Int.MAX_VALUE, allowFallback = false))

        val hidden = enabledConfig(hideSim = true, profiles = mapOf(0 to slot0))
        assertNull(resolveSimProfileBySubId(hidden, slot0.subId, allowFallback = true))
    }

    @Test
    fun systemPropertyOverride_respectsDualSlotAndHideSim() {
        var config: SimHookConfig? = enabledConfig(profiles = mapOf(0 to slot0, 1 to slot1))
        val hooks = SimSystemPropertyHooks(
            currentConfig = { config },
            profileForTelephonyManager = { null },
            profileForSlot = { slot, fallback -> config?.let { resolveSimProfileBySlot(it, slot, fallback) } }
        )

        assertEquals("kp,ru", hooks.systemPropertyOverride("gsm.sim.operator.iso-country"))
        assertEquals("46705,25001", hooks.systemPropertyOverride("gsm.operator.numeric"))
        assertEquals("MTS RUS", hooks.systemPropertyOverride("gsm.sim.operator.alpha.1"))
        assertNull(hooks.systemPropertyOverride("ro.build.fingerprint"))

        config = enabledConfig(hideSim = true, profiles = mapOf(0 to slot0, 1 to slot1))
        assertEquals("", hooks.systemPropertyOverride("gsm.sim.operator.iso-country"))
        assertEquals("", hooks.systemPropertyOverride("gsm.sim.operator.numeric.0"))
        assertEquals("", hooks.systemPropertyOverride("gsm.operator.alpha.1"))

        config = null
        assertNull(hooks.systemPropertyOverride("gsm.sim.operator.iso-country"))
    }

    @Test
    fun rewriteTelephonyDebugString_replacesOperatorAndCountryFields() {
        val raw = "ServiceState{mOperatorAlphaLong=CMCC, mOperatorNumeric=46007, mMcc=460, mMnc=07, mCountryIso=cn}"
        val rewritten = rewriteTelephonyDebugString(raw, slot0)
        assertEquals(
            "ServiceState{mOperatorAlphaLong=Koryolink, mOperatorNumeric=46705, mMcc=467, mMnc=05, mCountryIso=kp}",
            rewritten
        )
    }
}
