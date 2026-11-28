package asia.nana7mi.arirang.hook.clipboard

import android.content.ClipData
import android.os.Binder
import android.os.Process
import android.os.UserHandle
import asia.nana7mi.arirang.BuildConfig
import asia.nana7mi.arirang.hook.ipc.ArirangClient
import asia.nana7mi.arirang.hook.api.BaseHookModule
import asia.nana7mi.arirang.hook.target.Targets
import asia.nana7mi.arirang.hook.xposed.HookBridge
import asia.nana7mi.arirang.hook.xposed.HookLog
import asia.nana7mi.arirang.hook.xposed.beforeHookedMethod
import asia.nana7mi.arirang.hook.api.HookPackageParam
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class FuckClipboard : BaseHookModule(matchSystem = true) {
    companion object {
        private const val CLIPBOARD_SERVICE_NAME = "clipboard"
        private const val PER_USER_RANGE = 100_000
        private const val SYSTEM_UID_MAX = Process.FIRST_APPLICATION_UID - 1

        //硬编码始终允许剪切板读取的应用列表
        private val bypassPackages = setOf(
            "android",
            "com.android.systemui",
            "com.android.shell",
            BuildConfig.APPLICATION_ID
        )

        // 同一 UID 可能并发发起多个读取请求，使用引用计数避免其中一个请求结束后
        // 提前撤销另一个仍在等待的 ANR 豁免。
        private val pendingUids = ConcurrentHashMap<Int, AtomicInteger>()

        private fun beginPending(uid: Int) {
            pendingUids.compute(uid) { _, count ->
                (count ?: AtomicInteger()).apply { incrementAndGet() }
            }
        }

        private fun endPending(uid: Int) {
            pendingUids.computeIfPresent(uid) { _, count ->
                if (count.decrementAndGet() <= 0) null else count
            }
        }
    }

    private val hookedClipboardClasses: MutableSet<Class<*>> =
        Collections.newSetFromMap(ConcurrentHashMap())

    override fun onHook(param: HookPackageParam) {
        runCatching {
            val clipboardImpl = HookBridge.findClassIfExists(
                "com.android.server.clipboard.ClipboardService\$ClipboardImpl",
                param.classLoader
            )
            val clipboardService = if (clipboardImpl == null) {
                HookBridge.findClassIfExists("com.android.server.clipboard.ClipboardService", param.classLoader)
            } else {
                null
            }
            // 优先直接 Hook ClipboardImpl；同时监听 ServiceManager 发布 "clipboard"
            // 服务时的真实 Binder 类，兼容 Android 17 可能的内部类改名或延迟加载。
            (clipboardImpl ?: clipboardService)?.let(::hookClipboard)
            Targets.onServiceClassPublished(CLIPBOARD_SERVICE_NAME) { binder ->
                hookClipboard(binder.javaClass)
            }
            hookAnrExemption(param.classLoader)
            HookLog.i(HookLog.Module.CLIPBOARD, "hooked")
        }.onFailure {
            HookLog.e(HookLog.Module.CLIPBOARD, "hook failed", it)
        }
    }

    private fun hookClipboard(targetClass: Class<*>) {
        if (!hookedClipboardClasses.add(targetClass)) return

        val hookCallback = beforeHookedMethod {
            val uid = Binder.getCallingUid()
            // AOSP Android 14–17: getPrimaryClip(String pkg, String attributionTag, int userId, int deviceId)
            val callingPackage = (args.getOrNull(0) as? String)?.takeIf { it.isNotBlank() }
                ?: return@beforeHookedMethod
            val rawUserId = (args.getOrNull(2) as? Int)
                ?: (args.firstOrNull { it is Int } as? Int)
            val userId = rawUserId
                ?.takeIf { it >= 0 }
                ?: runCatching {
                    HookBridge.callStaticMethod(UserHandle::class.java, "getUserId", uid) as Int
                }.getOrDefault(uid / PER_USER_RANGE)

            // 对请求uid进行检查
            if (uid == Process.INVALID_UID || shouldBypass(callingPackage, uid)) return@beforeHookedMethod

            beginPending(uid)
            try {
                // 向arirang客户端发送请求获取客户端app的回复
                val allowed = ArirangClient.requestClipboardReadAccess(callingPackage, uid, userId)
                if (!allowed) {
                    HookLog.i(HookLog.Module.CLIPBOARD, "denied read for $callingPackage uid=$uid; returning empty ClipData")
                    result = ClipData.newPlainText("", "")
                }
            } finally {
                endPending(uid)
            }
        }

        val handles = HookBridge.hookAllMethods(targetClass, "getPrimaryClip", hookCallback)
        HookLog.i(HookLog.Module.CLIPBOARD, "hooked ${handles.size} getPrimaryClip overload(s) on ${targetClass.name}")
    }

    private fun shouldBypass(callingPackage: String, uid: Int): Boolean {
        if (callingPackage in bypassPackages) return true
        // Deliberately narrower than Callers.isPlatform: this gate *grants* access, so it must
        // fail closed and admit only a true system uid, not every per-user platform uid.
        if (uid in 0..SYSTEM_UID_MAX) return true
        return false
    }

    //为了防止android弹出未响应弹窗为当前阻塞应用授予临时特权
    private fun hookAnrExemption(classLoader: ClassLoader) {
        val hookCallback = beforeHookedMethod {
            val uid = runCatching {
                val target = thisObject ?: return@runCatching null
                when (target.javaClass.simpleName) {
                    "ProcessErrorStateRecord" -> {
                        val app = HookBridge.getObjectField(target, "mApp") ?: return@runCatching null
                        HookBridge.getIntField(app, "uid")
                    }
                    "ProcessRecord" -> HookBridge.getIntField(target, "uid")
                    else -> HookBridge.getIntField(target, "mUid")
                }
            }.getOrNull()

            if (uid != null && pendingUids[uid]?.get()?.let { it > 0 } == true) {
                HookLog.i(HookLog.Module.CLIPBOARD, "Bypassing ANR for uid $uid via isDebugging spoof")
                result = true
            }
        }

        val anrClasses = listOf(
            "com.android.server.am.ProcessErrorStateRecord",
            "com.android.server.wm.WindowProcessController",
            "com.android.server.am.ProcessRecord"
        )
        for (className in anrClasses) {
            runCatching {
                val clazz = Class.forName(className, false, classLoader)
                if (clazz.declaredMethods.any { it.name == "isDebugging" }) {
                    HookBridge.hookAllMethods(clazz, "isDebugging", hookCallback)
                }
            }
        }
    }
}
