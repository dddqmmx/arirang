package asia.nana7mi.arirang.hook.nativebridge

import android.os.Process
import asia.nana7mi.arirang.hook.status.HookStatusRecorder
import asia.nana7mi.arirang.hook.xposed.HookBridge
import asia.nana7mi.arirang.hook.xposed.HookLog
import asia.nana7mi.arirang.hook.xposed.beforeHookedMethod
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Loads `libarirang_system_hook.so` exclusively inside `system_server` (UID 1000) and
 * `com.android.phone` (UID 1001) so native system-provider spoofers (SensorService,
 * Build fields, libc SystemProperties, and execve getprop) run without any Zygisk
 * library entering ordinary application processes.
 */
object NativeSystemBridge {

    internal const val STAGED_LIBRARY_PATH = "/data/misc/arirang/libarirang_system_hook.so"

    private val installed = AtomicBoolean(false)
    private val nativeLoaded = AtomicBoolean(false)
    private val threadBypassDepth = ThreadLocal<Int>()

    fun <T> withoutPropertySpoofing(block: () -> T): T {
        val previous = threadBypassDepth.get() ?: 0
        threadBypassDepth.set(previous + 1)
        if (previous == 0 && nativeLoaded.get()) {
            runCatching { nativeSetThreadBypass(true) }
        }
        return try {
            block()
        } finally {
            if (previous == 0) {
                threadBypassDepth.remove()
                if (nativeLoaded.get()) {
                    runCatching { nativeSetThreadBypass(false) }
                }
            } else {
                threadBypassDepth.set(previous)
            }
        }
    }

    fun updateTelephonyProperties(
        enabled: Boolean,
        countryIso: String,
        operatorNumeric: String,
        alpha: String
    ) {
        if (!nativeLoaded.get()) return
        runCatching {
            nativeUpdateTelephonyProperties(enabled, countryIso, operatorNumeric, alpha)
        }.onFailure { error ->
            HookLog.w(
                HookLog.Module.CORE,
                "nativeUpdateTelephonyProperties failed: ${error.javaClass.simpleName}: ${error.message}"
            )
        }
    }

    fun installIfNeeded(isSystemServer: Boolean, classLoader: ClassLoader?) {
        val expectedUid = if (isSystemServer) Process.SYSTEM_UID else Process.PHONE_UID
        if (Process.myUid() != expectedUid) return
        if (!installed.compareAndSet(false, true)) return

        val libFile = File(STAGED_LIBRARY_PATH)
        if (!libFile.isFile) {
            HookLog.d(
                HookLog.Module.CORE,
                "native system hook library not staged at $STAGED_LIBRARY_PATH; skipping"
            )
            return
        }

        val loaded = runCatching {
            System.load(STAGED_LIBRARY_PATH)
        }.onFailure { error ->
            HookLog.w(
                HookLog.Module.CORE,
                "failed to load $STAGED_LIBRARY_PATH: ${error.javaClass.simpleName}: ${error.message}"
            )
        }.isSuccess
        if (!loaded) return
        nativeLoaded.set(true)

        val (jniGetHooked, jniGetLongHooked) = hookSystemProperties(classLoader)

        val ok = runCatching {
            nativeInstall(isSystemServer, jniGetHooked, jniGetLongHooked)
        }.onFailure { error ->
            HookLog.e(HookLog.Module.CORE, "nativeInstall failed", error)
        }.getOrDefault(false)

        val role = if (isSystemServer) "system_server" else "com.android.phone"
        HookLog.i(
            HookLog.Module.CORE,
            "native system hook bridge role=$role ok=$ok jniGet=$jniGetHooked jniGetLong=$jniGetLongHooked"
        )
    }

    private fun hookSystemProperties(classLoader: ClassLoader?): Pair<Boolean, Boolean> =
        HookStatusRecorder.withoutRecording {
            val sysProps = HookBridge.findClassQuietly("android.os.SystemProperties", classLoader)
                ?: return@withoutRecording false to false

            val stringHook = beforeHookedMethod {
                if ((threadBypassDepth.get() ?: 0) > 0) return@beforeHookedMethod
                val key = args.getOrNull(0) as? String ?: return@beforeHookedMethod
                val replacement = nativeLookupProperty(key)
                if (replacement != null) {
                    result = replacement
                }
            }

            val jniGetHooked = runCatching {
                HookBridge.findAndHookMethod(
                    sysProps,
                    "native_get",
                    String::class.java,
                    String::class.java,
                    stringHook
                )
                true
            }.getOrElse {
                val get1 = runCatching {
                    HookBridge.findAndHookMethod(sysProps, "get", String::class.java, stringHook)
                    true
                }.getOrDefault(false)
                val get2 = runCatching {
                    HookBridge.findAndHookMethod(
                        sysProps,
                        "get",
                        String::class.java,
                        String::class.java,
                        stringHook
                    )
                    true
                }.getOrDefault(false)
                runCatching {
                    HookBridge.findAndHookMethod(sysProps, "native_get", String::class.java, stringHook)
                }
                get1 && get2
            }

            val longHook = beforeHookedMethod {
                if ((threadBypassDepth.get() ?: 0) > 0) return@beforeHookedMethod
                val key = args.getOrNull(0) as? String ?: return@beforeHookedMethod
                val replacement = nativeLookupLongProperty(key)
                if (replacement != null) {
                    result = replacement
                }
            }

            val jniGetLongHooked = runCatching {
                HookBridge.findAndHookMethod(
                    sysProps,
                    "native_get_long",
                    String::class.java,
                    java.lang.Long.TYPE,
                    longHook
                )
                true
            }.getOrElse {
                runCatching {
                    HookBridge.findAndHookMethod(
                        sysProps,
                        "getLong",
                        String::class.java,
                        java.lang.Long.TYPE,
                        longHook
                    )
                    true
                }.getOrDefault(false)
            }

            jniGetHooked to jniGetLongHooked
        }

    @JvmStatic
    private external fun nativeInstall(
        isSystemServer: Boolean,
        jniGetHooked: Boolean,
        jniGetLongHooked: Boolean
    ): Boolean

    @JvmStatic
    private external fun nativeLookupProperty(key: String): String?

    @JvmStatic
    private external fun nativeLookupLongProperty(key: String): Long?

    @JvmStatic
    private external fun nativeSetThreadBypass(bypass: Boolean)

    @JvmStatic
    private external fun nativeUpdateTelephonyProperties(
        enabled: Boolean,
        countryIso: String,
        operatorNumeric: String,
        alpha: String
    )
}
