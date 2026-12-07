package asia.nana7mi.arirang.hook.bluetooth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BluetoothAdapterHooksTest {

    private val profiles = listOf(
        BluetoothDeviceProfile(name = "WH-1000XM5-6E03", address = "02:8E:F8:13:30:0A")
    )

    @Test
    fun `exempts platform and system UI bluetooth callers`() {
        assertFalse(isSpoofableBluetoothIdentity(0, null))
        assertFalse(isSpoofableBluetoothIdentity(1000, "android"))
        assertFalse(isSpoofableBluetoothIdentity(1002, "com.android.bluetooth"))
        assertFalse(isSpoofableBluetoothIdentity(10100, "com.android.settings"))
        assertFalse(isSpoofableBluetoothIdentity(10101, "com.android.systemui"))
        assertFalse(isSpoofableBluetoothIdentity(10102, "com.android.shell"))
    }

    @Test
    fun `spoofs regular third-party app bluetooth callers`() {
        assertTrue(isSpoofableBluetoothIdentity(10228, "asia.nana7mi.arirang.selfcheck"))
        assertTrue(isSpoofableBluetoothIdentity(10250, "com.example.app"))
        assertTrue(isSpoofableBluetoothIdentity(10_10228, "com.example.workapp"))
    }

    @Test
    fun `spoofs remote name for unknown fake MAC when connect permission passed`() {
        assertEquals(
            "WH-1000XM5-6E03",
            resolveSpoofedRemoteDeviceName(
                address = "02:8e:f8:13:30:0a",
                profiles = profiles,
                hasThrowable = false,
                accessState = BinderAccessState.GRANTED,
            )
        )
        assertEquals(
            "WH-1000XM5-6E03",
            resolveSpoofedRemoteDeviceName(
                address = "02:8E:F8:13:30:0A",
                profiles = profiles,
                hasThrowable = false,
                accessState = BinderAccessState.UNOBSERVED,
            )
        )
        assertNull(
            resolveSpoofedRemoteDeviceName(
                address = "AA:BB:CC:DD:EE:FF",
                profiles = profiles,
                hasThrowable = false,
                accessState = BinderAccessState.GRANTED,
            )
        )
    }

    @Test
    fun `preserves null or exception when remote name call is denied`() {
        assertNull(
            resolveSpoofedRemoteDeviceName(
                address = "02:8E:F8:13:30:0A",
                profiles = profiles,
                hasThrowable = false,
                accessState = BinderAccessState.DENIED,
            )
        )
        assertNull(
            resolveSpoofedRemoteDeviceName(
                address = "02:8E:F8:13:30:0A",
                profiles = profiles,
                hasThrowable = true,
                accessState = BinderAccessState.GRANTED,
            )
        )
    }

    @Test
    fun `blocks bonded devices spoofing on soft denial, null result, or throwable`() {
        assertTrue(shouldSpoofBinderBondedDevices(emptyList<Any>(), hasThrowable = false, BinderAccessState.GRANTED))
        assertTrue(shouldSpoofBinderBondedDevices(emptyList<Any>(), hasThrowable = false, BinderAccessState.UNOBSERVED))
        assertFalse(shouldSpoofBinderBondedDevices(emptyList<Any>(), hasThrowable = false, BinderAccessState.DENIED))
        assertFalse(shouldSpoofBinderBondedDevices(null, hasThrowable = false, BinderAccessState.GRANTED))
        assertFalse(shouldSpoofBinderBondedDevices(emptyList<Any>(), hasThrowable = true, BinderAccessState.GRANTED))
    }

    @Test
    fun `binder access tracker keeps denial sticky and isolates nested scopes`() {
        val tracker = BinderAccessTracker()

        // Recording outside an active scope is a no-op.
        tracker.record(granted = false)
        val outer = tracker.enter()
        assertNull(outer)
        tracker.record(granted = true)

        val inner = tracker.enter()
        assertEquals(BinderAccessState.GRANTED, inner)
        tracker.record(granted = false)
        tracker.record(granted = true)
        assertEquals(BinderAccessState.DENIED, tracker.exit(inner))

        assertEquals(BinderAccessState.GRANTED, tracker.exit(outer))
        // Re-entering starts cleanly with UNOBSERVED (no leaked ThreadLocal state).
        val clean = tracker.enter()
        assertNull(clean)
        assertEquals(BinderAccessState.UNOBSERVED, tracker.exit(clean))
    }

    @Test
    fun `matches only AdapterServiceBinder connect permission gate helpers`() {
        @Suppress("unused")
        class FakeBinder {
            fun getService(): Any? = null
            fun getServiceAndEnforceConnect(source: Any?, method: String): Any? = null
            fun getServiceAndEnforceCallerUserAndConnect(source: Any?, method: String): Any? = null
            fun getServiceAndEnforceCallerUserAndConnectAllowPcc(source: Any?, method: String): Any? = null
            fun getServiceAndEnforceCallerUserAndConnectInternal(source: Any?, method: String, allowPcc: Boolean): Any? = null
            fun getServiceAndEnforceCallerUserAndScan(source: Any?, method: String): Any? = null
            fun getServiceAndEnforceConnect(flag: Boolean): Boolean = flag
        }

        val matchedMethods = FakeBinder::class.java.declaredMethods
            .filter(::isConnectPermissionGateMethod)

        assertEquals(4, matchedMethods.size)
        assertEquals(
            setOf(
                "getServiceAndEnforceConnect",
                "getServiceAndEnforceCallerUserAndConnect",
                "getServiceAndEnforceCallerUserAndConnectAllowPcc",
                "getServiceAndEnforceCallerUserAndConnectInternal",
            ),
            matchedMethods.map { it.name }.toSet()
        )
    }
}
