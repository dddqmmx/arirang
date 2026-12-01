package asia.nana7mi.arirang.hook.bluetooth

import android.os.Handler
import android.os.Looper
import asia.nana7mi.arirang.hook.api.BaseHookModule
import asia.nana7mi.arirang.hook.api.HookPackageParam
import asia.nana7mi.arirang.hook.ipc.ArirangClient
import asia.nana7mi.arirang.hook.target.Targets
import asia.nana7mi.arirang.hook.xposed.HookLog
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Rewrites the local Bluetooth identity and Bluetooth stack results from inside
 * the Bluetooth process, so apps see spoofed values through the normal Binder IPC
 * path without per-app injection.
 */
class FuckBluetooth : BaseHookModule(
    targetPackages = setOf("com.android.bluetooth", "com.google.android.bluetooth")
) {
    // bluetooth_config_prefs is served over ArirangService once the Bluetooth Application starts.
    override val installsBeforeConfigIsKnown: Boolean = true

    private val adapterHooks = BluetoothAdapterHooks()
    private val scanHooks = BluetoothScanHooks()
    private val serviceBindWired = AtomicBoolean(false)

    private val serviceConnectionListener = ArirangClient.ConnectionListener {
        // Prime both ArirangClient's snapshot cache and BluetoothConfig's store once
        // ArirangService connects, so the very first Bluetooth Binder call already sees
        // the decoded config instead of waiting across two async refresh ticks.
        BluetoothConfig.store.refresh()
        Looper.getMainLooper()?.let { main ->
            Handler(main).postDelayed({
                BluetoothConfig.current(force = true)
            }, CONFIG_REFRESH_DELAY_MS)
        }
    }

    override fun isEnabled(): Boolean = currentConfig().enabled

    override fun onHook(param: HookPackageParam) {
        BluetoothConfig.store
        runCatching {
            HookLog.i(
                HookLog.Module.BLUETOOTH,
                "installing Bluetooth hooks for package: ${param.packageName}, process: ${param.processName}"
            )

            if (serviceBindWired.compareAndSet(false, true)) {
                ArirangClient.addConnectionListener(serviceConnectionListener)
                Targets.onApplicationContext { context ->
                    ArirangClient.autoBindCurrentUser(context)
                }
            }

            val classLoader = param.classLoader
            val binderHooked = adapterHooks.hookAdapterServiceBinder(classLoader)
            adapterHooks.hookAdapterService(classLoader, binderBoundaryHooked = binderHooked)
            adapterHooks.hookAdapterProperties(classLoader, binderBoundaryHooked = binderHooked)
            scanHooks.hookScanController(classLoader)
            scanHooks.hookGattService(classLoader)
        }.onFailure {
            HookLog.e(
                HookLog.Module.BLUETOOTH,
                "Bluetooth privacy hook failed for ${param.packageName}",
                it
            )
        }
    }

    private fun currentConfig(): BluetoothHookConfig = BluetoothConfig.current()

    private companion object {
        private const val CONFIG_REFRESH_DELAY_MS = 400L
    }
}
