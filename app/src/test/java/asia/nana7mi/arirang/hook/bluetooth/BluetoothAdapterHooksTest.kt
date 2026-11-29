package asia.nana7mi.arirang.hook.bluetooth

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BluetoothAdapterHooksTest {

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
}
