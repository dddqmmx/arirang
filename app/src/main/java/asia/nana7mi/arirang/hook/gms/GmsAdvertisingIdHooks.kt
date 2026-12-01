package asia.nana7mi.arirang.hook.gms

import android.os.Binder
import android.os.Parcel
import asia.nana7mi.arirang.hook.xposed.HookBridge
import asia.nana7mi.arirang.hook.xposed.HookLog
import asia.nana7mi.arirang.hook.xposed.beforeHookedMethod
import asia.nana7mi.arirang.hook.xposed.MethodHookParam
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

internal class GmsAdvertisingIdHooks(
    private val currentConfig: () -> GmsIdentifierConfig
) {
    private val hookedServiceClasses = Collections.newSetFromMap(ConcurrentHashMap<Class<*>, Boolean>())

    fun hookService(ownerClass: Class<*>) {
        val transactClass = ownerClass.findOnTransactClass() ?: run {
            HookLog.w(HookLog.Module.GMS, "Advertising ID onTransact not found on ${ownerClass.name}")
            logClassHierarchyMethods("Advertising ID service", ownerClass)
            return
        }
        if (!hookedServiceClasses.add(transactClass)) return

        logClassHierarchyMethods("Advertising ID service", ownerClass)
        hookStringGetters(ownerClass)
        HookBridge.hookAllMethods(transactClass, "onTransact", beforeHookedMethod {
            spoofAdvertisingIdIfMatched(this)
        })
        HookLog.i(HookLog.Module.GMS, "hooked GMS Advertising ID service ${ownerClass.name}/${transactClass.name}")
    }

    private fun hookStringGetters(ownerClass: Class<*>) {
        val methods = ownerClass.declaredMethods.filter { method ->
            method.name in ADS_IDENTIFIER_GETTER_NAMES &&
                method.returnType == String::class.java &&
                method.parameterTypes.isEmpty()
        }

        if (methods.isEmpty()) {
            HookLog.i(HookLog.Module.GMS, "Advertising ID String getter not found on ${ownerClass.name}")
            return
        }

        methods.forEach { method ->
            method.isAccessible = true
            HookBridge.hookMethod(method, UniqueIdentifierConfig.gaid.after { config ->
                result = config.gaid
                HookLog.i(HookLog.Module.GMS, "GAID spoofed from ${ownerClass.name}.${method.name}()")
            })
            HookLog.i(HookLog.Module.GMS, "hooked GMS Advertising ID getter ${ownerClass.name}.${method.name}()")
        }
    }

    private fun spoofAdvertisingIdIfMatched(param: MethodHookParam) {
        val code = param.args.getOrNull(0) as? Int ?: return
        if (code != ADS_IDENTIFIER_GET_ID_TRANSACTION) return

        val binder = param.thisObject as? Binder
        val descriptor = binder?.interfaceDescriptor
        if (descriptor != null && descriptor != ADS_IDENTIFIER_DESCRIPTOR) return

        val data = param.args.getOrNull(1) as? Parcel ?: return
        if (descriptor == null && !data.matchesInterfaceToken(ADS_IDENTIFIER_DESCRIPTOR)) return

        val gaid = currentConfig().gaid.takeIf { it.isNotBlank() } ?: return
        val reply = param.args.getOrNull(2) as? Parcel ?: return
        reply.replaceWithStringResult(gaid)
        param.result = true
        HookLog.i(HookLog.Module.GMS, "GAID spoofed from GMS binder")
    }



    companion object {
        const val ADS_IDENTIFIER_DESCRIPTOR =
            "com.google.android.gms.ads.identifier.internal.IAdvertisingIdService"

        private const val ADS_IDENTIFIER_GET_ID_TRANSACTION = 1
        private val ADS_IDENTIFIER_GETTER_NAMES = setOf("getId", "getAdvertisingId")
    }
}
