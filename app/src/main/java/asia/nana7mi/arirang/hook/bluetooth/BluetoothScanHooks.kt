package asia.nana7mi.arirang.hook.bluetooth

import asia.nana7mi.arirang.hook.status.HookStatusRecorder
import asia.nana7mi.arirang.hook.xposed.HookBridge
import asia.nana7mi.arirang.hook.xposed.HookLog
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicInteger

internal class BluetoothScanHooks {
    private val hookedClasses =
        Collections.synchronizedSet(Collections.newSetFromMap(WeakHashMap<Class<*>, Boolean>()))
    private val nextProfile = AtomicInteger()

    fun hookScanController(classLoader: ClassLoader): Boolean {
        val names = listOf(
            SCAN_CONTROLLER_CLASS,
            "com.android.bluetooth.gatt.ScanController",
            "com.android.bluetooth.le_scan.ScanController"
        )
        var anyHooked = false
        names.distinct().forEach { className ->
            val scanControllerClass = HookBridge.findClassQuietly(className, classLoader)
                ?: return@forEach

            if (!hookedClasses.add(scanControllerClass)) {
                anyHooked = true
                return@forEach
            }

            var hookedCount = 0
            scanControllerClass.declaredMethods.forEach { method ->
                if (method.name == "onScanResult" && method.isKnownControllerScanResult()
                ) {
                    HookBridge.hookMethod(method, BluetoothConfig.scanResults.before { config ->
                        if (config.hideScanResults) {
                            result = null
                            return@before
                        }
                        if (config.scanResults.isEmpty()) return@before
                        val profile = config.scanResults[
                            Math.floorMod(nextProfile.getAndIncrement(), config.scanResults.size)
                        ]
                        args[CONTROLLER_ADDRESS_INDEX] = profile.address
                        args[CONTROLLER_ADV_DATA_INDEX] = advertisingData(profile.name)
                    })
                    hookedCount++
                }

                if ((method.name == "onBatchScanReports" || method.name == "onBatchScanReportsInternal") &&
                    method.returnType == Void.TYPE &&
                    method.parameterTypes.size >= 3
                ) {
                    HookBridge.hookMethod(method, BluetoothConfig.scanResultsOnlyWhenHidden.before {
                        result = null
                    })
                    hookedCount++
                }
            }
            if (hookedCount > 0) {
                HookLog.i(
                    HookLog.Module.BLUETOOTH,
                    "hooked ${scanControllerClass.name} scan callbacks ($hookedCount method(s))"
                )
                anyHooked = true
            } else {
                hookedClasses.remove(scanControllerClass)
            }
        }
        if (!anyHooked) HookStatusRecorder.onClassMissed()
        return anyHooked
    }

    fun hookGattService(classLoader: ClassLoader): Boolean {
        val gattServiceClass = HookBridge.findClassQuietly(GATT_SERVICE_CLASS, classLoader)
            ?: return false

        if (!hookedClasses.add(gattServiceClass)) return true

        gattServiceClass.declaredMethods.forEach { method ->
            if (method.name == "onScanResult" &&
                method.returnType == Void.TYPE &&
                method.parameterTypes.size == 2
            ) {
                HookBridge.hookMethod(method, BluetoothConfig.scanResultsOnlyWhenHidden.before {
                    result = null
                })
            }
        }
        return true
    }


    private fun advertisingData(name: String): ByteArray {
        val nameBytes = name.toByteArray(Charsets.UTF_8).take(MAX_LOCAL_NAME_BYTES).toByteArray()
        return byteArrayOf(
            2, 0x01, 0x06,
            (nameBytes.size + 1).toByte(), 0x09
        ) + nameBytes
    }

    private fun java.lang.reflect.Method.isKnownControllerScanResult(): Boolean {
        if (returnType != Void.TYPE || parameterTypes.size != CONTROLLER_SCAN_RESULT_PARAMETER_COUNT) {
            return false
        }
        return parameterTypes[0] == Int::class.javaPrimitiveType &&
            parameterTypes[1] == Int::class.javaPrimitiveType &&
            parameterTypes[CONTROLLER_ADDRESS_INDEX] == String::class.java &&
            (3..8).all { parameterTypes[it] == Int::class.javaPrimitiveType } &&
            parameterTypes[CONTROLLER_ADV_DATA_INDEX] == ByteArray::class.java &&
            parameterTypes[10] == String::class.java
    }

    private companion object {
        private const val MAX_LOCAL_NAME_BYTES = 26
        private const val CONTROLLER_SCAN_RESULT_PARAMETER_COUNT = 11
        private const val CONTROLLER_ADDRESS_INDEX = 2
        private const val CONTROLLER_ADV_DATA_INDEX = 9
    }
}
