package asia.nana7mi.arirang.hook.bluetooth

import android.bluetooth.BluetoothDevice
import android.content.AttributionSource
import android.os.Binder
import android.os.Process
import asia.nana7mi.arirang.hook.caller.Callers
import asia.nana7mi.arirang.hook.status.HookStatusRecorder
import asia.nana7mi.arirang.hook.util.macToBytes
import asia.nana7mi.arirang.hook.xposed.HookBridge
import asia.nana7mi.arirang.hook.xposed.HookLog
import asia.nana7mi.arirang.hook.xposed.afterHookedMethod
import java.lang.reflect.Method
import java.util.Collections
import java.util.WeakHashMap

internal class BluetoothAdapterHooks {
    private val hookedClasses =
        Collections.synchronizedSet(Collections.newSetFromMap(WeakHashMap<Class<*>, Boolean>()))
    private val binderAccess = BinderAccessTracker()

    /**
     * Primary Android 15-17 Binder boundary: `AdapterServiceBinder` only serves external IPC
     * callers (passing their [AttributionSource]), so hooking here leaves the Bluetooth stack's
     * internal pairing/audio bookkeeping untouched and lets Settings/SystemUI keep real views.
     */
    fun hookAdapterServiceBinder(classLoader: ClassLoader): Boolean {
        val binderClass = HookBridge.findClassQuietly(
            ADAPTER_SERVICE_BINDER_CLASS,
            classLoader
        ) ?: return false

        if (!hookedClasses.add(binderClass)) return true

        val bondedDevicesMethods = binderClass.declaredMethods.filter { method ->
            method.name == "getBondedDevices" && method.returnsBluetoothDeviceCollection()
        }
        if (bondedDevicesMethods.isEmpty()) {
            hookedClasses.remove(binderClass)
            return false
        }

        val remoteNameMethods = binderClass.declaredMethods.filter { method ->
            (method.name == "getRemoteName" || method.name == "getRemoteAlias") &&
                method.returnType == String::class.java &&
                method.parameterTypes.isNotEmpty() &&
                BluetoothDevice::class.java.isAssignableFrom(method.parameterTypes[0])
        }

        val connectGateMethods = binderClass.declaredMethods.filter(::isConnectPermissionGateMethod)
        var connectGateHooked = false
        if (connectGateMethods.isNotEmpty()) {
            // Track the binder's own permission/availability gate without inflating module hook
            // counts or re-running AppOps data-delivery checks.
            HookStatusRecorder.withoutRecording {
                connectGateMethods.forEach { method ->
                    runCatching {
                        HookBridge.hookMethod(method, afterHookedMethod {
                            binderAccess.record(granted = !hasThrowable() && result != null)
                        })
                        connectGateHooked = true
                    }.onFailure {
                        HookLog.w(
                            HookLog.Module.BLUETOOTH,
                            "Failed to hook AdapterServiceBinder.${method.name}(): ${it.message}"
                        )
                    }
                }
            }
        }

        var bondedDevicesHooked = 0
        bondedDevicesMethods.forEach { method ->
            HookLog.i(HookLog.Module.BLUETOOTH, "Hooking AdapterServiceBinder.getBondedDevices()")
            HookBridge.hookMethod(method, BluetoothConfig.connectedDevices.around(
                where = { param, _ -> isSpoofableBluetoothCaller(param.args) },
                before = {
                    setObjectExtra(EXTRA_PREVIOUS_BINDER_ACCESS, binderAccess.enter())
                },
                after = after@{ config ->
                    val accessState = binderAccess.exit(
                        getObjectExtra(EXTRA_PREVIOUS_BINDER_ACCESS) as? BinderAccessState
                    )
                    if (!shouldSpoofBinderBondedDevices(result, hasThrowable(), accessState)) {
                        return@after
                    }
                    val devices = if (config.hideConnectedDevices) {
                        emptyList()
                    } else {
                        createFakeBluetoothDevices(config.connectedDevices) ?: return@after
                    }
                    method.coerceBluetoothDevices(devices)?.let {
                        result = it
                        HookLog.d(
                            HookLog.Module.BLUETOOTH,
                            "spoof AdapterServiceBinder.getBondedDevices() -> ${devices.size} device(s)"
                        )
                    }
                }
            ))
            if (connectGateHooked) {
                runCatching { HookBridge.xposedInterface?.deoptimize(method) }
            }
            bondedDevicesHooked++
        }

        remoteNameMethods.forEach { method ->
            HookLog.i(HookLog.Module.BLUETOOTH, "Hooking AdapterServiceBinder.${method.name}()")
            HookBridge.hookMethod(method, BluetoothConfig.connectedDeviceNames.around(
                where = { param, _ -> isSpoofableBluetoothCaller(param.args) },
                before = {
                    setObjectExtra(EXTRA_PREVIOUS_BINDER_ACCESS, binderAccess.enter())
                },
                after = after@{ config ->
                    val accessState = binderAccess.exit(
                        getObjectExtra(EXTRA_PREVIOUS_BINDER_ACCESS) as? BinderAccessState
                    )
                    val device = args[0] as? BluetoothDevice ?: return@after
                    val address = runCatching { device.address }.getOrNull()
                    val spoofedName = resolveSpoofedRemoteDeviceName(
                        address = address,
                        profiles = config.connectedDevices,
                        hasThrowable = hasThrowable(),
                        accessState = accessState,
                    ) ?: return@after
                    result = spoofedName
                    HookLog.d(
                        HookLog.Module.BLUETOOTH,
                        "spoof AdapterServiceBinder.${method.name}($address) -> $spoofedName"
                    )
                }
            ))
            if (connectGateHooked) {
                runCatching { HookBridge.xposedInterface?.deoptimize(method) }
            }
        }

        if (bondedDevicesHooked == 0) {
            hookedClasses.remove(binderClass)
            return false
        }
        return true
    }

    fun hookAdapterService(
        classLoader: ClassLoader,
        binderBoundaryHooked: Boolean = false
    ): Boolean {
        val serviceClass = HookBridge.findClassIfExists(
            ADAPTER_SERVICE_CLASS,
            classLoader
        ) ?: run {
            HookLog.w(HookLog.Module.BLUETOOTH, "Class not found: $ADAPTER_SERVICE_CLASS")
            return false
        }

        if (!hookedClasses.add(serviceClass)) return true

        HookLog.i(HookLog.Module.BLUETOOTH, "Found $ADAPTER_SERVICE_CLASS, hooking methods...")

        serviceClass.declaredMethods.forEach { method ->
            when {
                method.name == "getAddress" &&
                    method.parameterTypes.isEmpty() &&
                    method.returnType == String::class.java -> {
                    HookLog.i(HookLog.Module.BLUETOOTH, "Hooking AdapterService.getAddress()")
                    HookBridge.hookMethod(method, BluetoothConfig.enabled.after {
                        if (result == null) return@after
                        result = SPOOFED_LOCAL_MAC
                    })
                }

                !binderBoundaryHooked &&
                    method.name == "getBondedDevices" &&
                    method.returnsBluetoothDeviceCollection() -> {
                    HookLog.i(HookLog.Module.BLUETOOTH, "Hooking AdapterService.getBondedDevices()")
                    HookBridge.hookMethod(method, BluetoothConfig.connectedDevices.after { config ->
                        val devices = if (config.hideConnectedDevices) {
                            emptyList()
                        } else {
                            createFakeBluetoothDevices(config.connectedDevices) ?: return@after
                        }
                        method.coerceBluetoothDevices(devices)?.let { result = it }
                    })
                }

                !binderBoundaryHooked &&
                    method.name == "getRemoteName" &&
                    method.parameterTypes.size == 1 &&
                    BluetoothDevice::class.java.isAssignableFrom(method.parameterTypes[0]) -> {
                    HookLog.i(HookLog.Module.BLUETOOTH, "Hooking AdapterService.getRemoteName()")
                    HookBridge.hookMethod(method, BluetoothConfig.connectedDeviceNames.after { config ->
                        val device = args[0] as? BluetoothDevice ?: return@after
                        val address = runCatching { device.address }.getOrNull() ?: return@after
                        val spoofed = config.connectedDevices.firstOrNull {
                            it.address.equals(address, ignoreCase = true)
                        } ?: return@after
                        result = spoofed.name
                    })
                }
            }
        }
        return true
    }

    fun hookAdapterProperties(
        classLoader: ClassLoader,
        binderBoundaryHooked: Boolean = false
    ): Boolean {
        val propertiesClass = HookBridge.findClassIfExists(
            ADAPTER_PROPERTIES_CLASS,
            classLoader
        ) ?: run {
            HookLog.w(HookLog.Module.BLUETOOTH, "Class not found: $ADAPTER_PROPERTIES_CLASS")
            return false
        }

        if (!hookedClasses.add(propertiesClass)) return true

        HookLog.i(HookLog.Module.BLUETOOTH, "Found ${propertiesClass.name}, hooking methods...")
        propertiesClass.declaredMethods.forEach { method ->
            when {
                method.name == "getName" &&
                    method.parameterTypes.isEmpty() &&
                    method.returnType == String::class.java -> {
                    HookLog.i(HookLog.Module.BLUETOOTH, "Hooking ${propertiesClass.name}.getName()")
                    HookBridge.hookMethod(method, BluetoothConfig.deviceName.after { config ->
                        val original = result as? String
                        result = config.deviceName
                        HookLog.d(
                            HookLog.Module.BLUETOOTH,
                            "AdapterProperties.getName(): $original -> ${config.deviceName}"
                        )
                    })
                }

                method.name == "getAddress" &&
                    method.parameterTypes.isEmpty() &&
                    method.returnType == ByteArray::class.java -> {
                    HookLog.i(HookLog.Module.BLUETOOTH, "Hooking ${propertiesClass.name}.getAddress()")
                    HookBridge.hookMethod(method, BluetoothConfig.enabled.after {
                        result = macToBytes(SPOOFED_LOCAL_MAC)
                    })
                }

                !binderBoundaryHooked &&
                    method.name == "getBondedDevices" &&
                    method.returnsBluetoothDeviceCollection() -> {
                    HookLog.i(HookLog.Module.BLUETOOTH, "Hooking ${propertiesClass.name}.getBondedDevices()")
                    HookBridge.hookMethod(method, BluetoothConfig.connectedDevices.after { config ->
                        val devices = if (config.hideConnectedDevices) {
                            emptyList()
                        } else {
                            createFakeBluetoothDevices(config.connectedDevices) ?: return@after
                        }
                        method.coerceBluetoothDevices(devices)?.let { result = it }
                    })
                }
            }
        }
        return true
    }

    private fun createFakeBluetoothDevices(profiles: List<BluetoothDeviceProfile>): List<BluetoothDevice>? {
        val devices = profiles.map(::createFakeBluetoothDevice)
        if (devices.any { it == null }) return null
        return devices.filterNotNull()
    }
}

private const val EXTRA_PREVIOUS_BINDER_ACCESS = "arirang.bluetooth.previous_binder_access"

private val CONNECT_PERMISSION_GATE_METHODS = setOf(
    "getServiceAndEnforceConnect",
    "getServiceAndEnforceCallerUserAndConnect",
    "getServiceAndEnforceCallerUserAndConnectAllowPcc",
    "getServiceAndEnforceCallerUserAndConnectInternal",
)

internal enum class BinderAccessState {
    UNOBSERVED,
    GRANTED,
    DENIED,
}

internal class BinderAccessTracker {
    private val current = ThreadLocal<BinderAccessState?>()

    fun enter(): BinderAccessState? {
        val previous = current.get()
        current.set(BinderAccessState.UNOBSERVED)
        return previous
    }

    fun record(granted: Boolean) {
        val state = current.get() ?: return
        if (!granted) {
            current.set(BinderAccessState.DENIED)
        } else if (state == BinderAccessState.UNOBSERVED) {
            current.set(BinderAccessState.GRANTED)
        }
    }

    fun exit(previous: BinderAccessState?): BinderAccessState {
        val state = current.get() ?: BinderAccessState.UNOBSERVED
        if (previous == null) {
            current.remove()
        } else {
            current.set(previous)
        }
        return state
    }
}

internal fun isConnectPermissionGateMethod(method: Method): Boolean =
    method.name in CONNECT_PERMISSION_GATE_METHODS &&
        method.returnType != Void.TYPE &&
        !method.returnType.isPrimitive

internal fun shouldSpoofBinderBondedDevices(
    originalResult: Any?,
    hasThrowable: Boolean,
    accessState: BinderAccessState,
): Boolean = !hasThrowable && originalResult != null && accessState != BinderAccessState.DENIED

/**
 * Resolves the spoofed remote name for [address].
 *
 * Fake MAC addresses do not exist in `RemoteDevices`, so `getRemoteName`/`getRemoteAlias`
 * legitimately return `null` even when `BLUETOOTH_CONNECT` is granted; only a thrown exception
 * (hard denial) or an observed `null` from `AdapterServiceBinder`'s permission/availability gate
 * (soft denial, wrong user, or stopped service) suppresses spoofing.
 */
internal fun resolveSpoofedRemoteDeviceName(
    address: String?,
    profiles: List<BluetoothDeviceProfile>,
    hasThrowable: Boolean,
    accessState: BinderAccessState,
): String? {
    if (hasThrowable || accessState == BinderAccessState.DENIED || address == null) return null
    return profiles.firstOrNull { it.address.equals(address, ignoreCase = true) }?.name
}

private val EXEMPT_BLUETOOTH_CALLER_PACKAGES = setOf(
    "com.android.settings",
    "com.android.systemui",
    "com.android.shell",
    "com.android.bluetooth",
    "com.google.android.bluetooth",
)

internal fun isSpoofableBluetoothCaller(args: Array<Any?>): Boolean {
    val source = args.firstOrNull { it is AttributionSource } as? AttributionSource
    val uid = source?.uid ?: Binder.getCallingUid()
    val pkg = source?.packageName
    return isSpoofableBluetoothIdentity(uid, pkg)
}

internal fun isSpoofableBluetoothIdentity(uid: Int, packageName: String?): Boolean {
    if (uid == Process.INVALID_UID || uid <= 0) return false
    if (Callers.isPlatform(uid)) return false
    if (packageName != null && packageName in EXEMPT_BLUETOOTH_CALLER_PACKAGES) return false
    if (packageName == null && Callers.isSystemSurface(uid)) return false
    return true
}
