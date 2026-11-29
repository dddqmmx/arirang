package asia.nana7mi.arirang.hook.bluetooth

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import asia.nana7mi.arirang.hook.util.isValidMacAddress
import asia.nana7mi.arirang.hook.xposed.HookBridge
import asia.nana7mi.arirang.hook.xposed.HookLog

/**
 * Creates a [BluetoothDevice] with a spoofed address.
 *
 * Prefers the public SDK `BluetoothAdapter.getRemoteDevice(String)` (avoiding hidden-API
 * reflection on Android 15-17), then falls back to `BluetoothDevice(String)`,
 * `BluetoothDevice(String, int)`, and `BluetoothDevice(BluetoothAdapter, String, int)`.
 */
@Suppress("DEPRECATION")
internal fun createFakeBluetoothDevice(device: BluetoothDeviceProfile): BluetoothDevice? {
    if (!isValidMacAddress(device.address)) return null
    val bt = runCatching {
        BluetoothAdapter.getDefaultAdapter()?.getRemoteDevice(device.address)
    }.getOrNull() ?: runCatching {
        HookBridge.newInstance(BluetoothDevice::class.java, device.address) as? BluetoothDevice
    }.getOrNull() ?: runCatching {
        HookBridge.newInstance(
            BluetoothDevice::class.java,
            device.address,
            0 // ADDRESS_TYPE_PUBLIC
        ) as? BluetoothDevice
    }.getOrNull() ?: runCatching {
        BluetoothDevice::class.java.getDeclaredConstructor(
            BluetoothAdapter::class.java,
            String::class.java,
            Int::class.javaPrimitiveType
        ).apply { isAccessible = true }.newInstance(null, device.address, 0)
    }.getOrNull() ?: run {
        HookLog.w(HookLog.Module.BLUETOOTH, "Failed to create fake BluetoothDevice for ${device.address}")
        return null
    }

    runCatching { HookBridge.setObjectField(bt, "mName", device.name) }
    runCatching { HookBridge.setObjectField(bt, "mAlias", device.name) }

    return bt
}


