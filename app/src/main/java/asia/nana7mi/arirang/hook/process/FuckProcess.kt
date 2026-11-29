package asia.nana7mi.arirang.hook.process

import asia.nana7mi.arirang.hook.api.BaseHookModule
import asia.nana7mi.arirang.hook.xposed.HookBridge
import asia.nana7mi.arirang.hook.xposed.HookLog
import asia.nana7mi.arirang.hook.xposed.beforeHookedMethod
import asia.nana7mi.arirang.hook.api.HookPackageParam
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean

class FuckProcess : BaseHookModule(targetPackages = setOf("com.android.phone")) {

    private val installed = AtomicBoolean(false)

    /**
     * MANDATORY DESIGN COMPLIANCE: Arirang is a system-level privacy model.
     *
     * To avoid arbitrary third-party app injection and minimize performance impact,
     * hooks are restricted to framework-level components.
     *
     * 1. Protection for apps is achieved by spoofing the source of truth (system_server /
     *    com.android.phone) or by globally modifying system state (resetprop).
     * 2. DO NOT add third-party apps (including self-check tools) to the match list.
     */
    override fun isEnabled(): Boolean = true // Always active if module is loaded, rely on underlying SystemProperties

    override fun onHook(param: HookPackageParam) {
        if (!installed.compareAndSet(false, true)) return

        runCatching {
            val processBuilderClass = HookBridge.findClass("java.lang.ProcessBuilder", param.classLoader)

            HookBridge.hookAllMethods(processBuilderClass, "start", beforeHookedMethod {
                val pb = this.thisObject as? ProcessBuilder ?: return@beforeHookedMethod
                val parsed = parseGetpropCommand(pb.command()) ?: return@beforeHookedMethod
                val (propName, defaultValue) = parsed
                val spClass = HookBridge.findClass("android.os.SystemProperties", null)
                val spoofedValue = HookBridge.callStaticMethod(spClass, "get", propName, defaultValue) as? String
                    ?: defaultValue

                HookLog.d(HookLog.Module.CORE, "FuckProcess intercepted getprop: $propName -> $spoofedValue")

                this.result = MockProcess("$spoofedValue\n")
            })
            HookLog.i(HookLog.Module.CORE, "FuckProcess installed for ${param.packageName}")
        }.onFailure {
            installed.set(false)
            HookLog.e(HookLog.Module.CORE, "FuckProcess failed for ${param.packageName}", it)
        }
    }

    internal class MockProcess(private val output: String) : Process() {
        override fun getOutputStream(): OutputStream {
            return object : OutputStream() {
                override fun write(b: Int) {}
            }
        }

        override fun getInputStream(): InputStream {
            return ByteArrayInputStream(output.toByteArray(Charsets.UTF_8))
        }

        override fun getErrorStream(): InputStream {
            return ByteArrayInputStream(ByteArray(0))
        }

        override fun waitFor(): Int = 0

        override fun exitValue(): Int = 0

        override fun destroy() {}
    }
}

internal fun parseGetpropCommand(command: List<String>?): Pair<String, String>? {
    if (command.isNullOrEmpty() || command.size !in 2..3) return null
    val executable = command[0]
    if (executable != "getprop" &&
        executable != "/system/bin/getprop" &&
        executable != "/bin/getprop"
    ) {
        return null
    }
    val propName = command[1]
    if (propName.isBlank() || propName.startsWith("-")) return null
    val defaultValue = command.getOrNull(2).orEmpty()
    return propName to defaultValue
}
