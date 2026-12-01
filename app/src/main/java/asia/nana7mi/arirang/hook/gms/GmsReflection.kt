package asia.nana7mi.arirang.hook.gms

import android.os.Binder
import asia.nana7mi.arirang.hook.xposed.HookLog
import java.lang.reflect.Method
import java.lang.reflect.Modifier

internal fun Class<*>.findOnTransactClass(): Class<*>? {
    var current: Class<*>? = this
    while (current != null && current != Binder::class.java) {
        if (current.declaredMethods.any { it.name == "onTransact" }) {
            return current
        }
        current = current.superclass
    }
    return null
}

internal fun Method.isAppSetRequestMethod(): Boolean {
    val params = parameterTypes
    return returnType == Void.TYPE &&
        params.size == 2 &&
        params[0].name == "com.google.android.gms.appset.AppSetIdRequestParams" &&
        params[1].declaredMethods.any { method ->
            method.returnType == Void.TYPE &&
                method.parameterTypes.size == 2 &&
                method.parameterTypes[0].name == "com.google.android.gms.common.api.Status" &&
                method.parameterTypes[1].name == "com.google.android.gms.appset.AppSetInfoParcel"
        }
}

internal fun Class<*>.newAppSetInfoParcel(appSetId: String): Any {
    val constructor = declaredConstructors.firstOrNull { constructor ->
        val params = constructor.parameterTypes
        params.size == 2 && params[0] == String::class.java && params[1] == Int::class.javaPrimitiveType
    } ?: run {
        logConstructors("App Set info parcel", this)
        error("AppSetInfoParcel(String,int) not found on $name")
    }
    constructor.isAccessible = true
    return constructor.newInstance(appSetId, 1)
}

internal fun Class<*>.successStatus(): Any {
    runCatching {
        val field = getField("RESULT_SUCCESS")
        field.get(null)?.let { return it }
    }
    // Modern obfuscated GMS renames Status.RESULT_SUCCESS (e.g. Status.a / Status.b).
    val staticCandidates = declaredFields
        .filter { Modifier.isStatic(it.modifiers) && it.type == this }
        .mapNotNull { field ->
            runCatching {
                field.isAccessible = true
                field.get(null)?.let { field.name to it }
            }.getOrNull()
        }
    staticCandidates.firstOrNull { (name, _) -> name == "RESULT_SUCCESS" }?.second?.let { return it }
    // Prefer an exact statusCode == 0 match so RESULT_SUCCESS_CACHE (-1) is never chosen as RESULT_SUCCESS (0).
    staticCandidates.firstOrNull { (_, candidate) -> candidate.readStatusCode() == 0 }?.second?.let { return it }
    staticCandidates.firstOrNull { (_, candidate) ->
        val text = candidate.toString()
        text.contains("SUCCESS") && !text.contains("CACHE") && !text.contains("CANCELED")
    }?.second?.let { return it }
    declaredConstructors
        .sortedBy { it.parameterTypes.size }
        .firstOrNull { constructor ->
            val params = constructor.parameterTypes
            params.isNotEmpty() &&
                params[0] == Int::class.javaPrimitiveType &&
                params.drop(1).all { !it.isPrimitive }
        }?.let { constructor ->
            constructor.isAccessible = true
            val args = Array<Any?>(constructor.parameterTypes.size) { index ->
                if (index == 0) 0 else null
            }
            return constructor.newInstance(*args)
        }
    error("Status.RESULT_SUCCESS or Status(int, ...) not found on $name")
}

private fun Any.readStatusCode(): Int? {
    runCatching {
        val method = javaClass.methods.firstOrNull {
            it.name == "getStatusCode" &&
                it.parameterTypes.isEmpty() &&
                it.returnType == Int::class.javaPrimitiveType
        }
        if (method != null) {
            return method.invoke(this) as? Int
        }
    }
    var current: Class<*>? = javaClass
    while (current != null && current != Any::class.java) {
        val field = current.declaredFields.firstOrNull {
            (it.name == "statusCode" || it.name == "mStatusCode") &&
                it.type == Int::class.javaPrimitiveType
        }
        if (field != null) {
            return runCatching {
                field.isAccessible = true
                field.getInt(this)
            }.getOrNull()
        }
        current = current.superclass
    }
    return null
}

internal fun logClassHierarchyMethods(label: String, ownerClass: Class<*>) {
    var current: Class<*>? = ownerClass
    while (current != null && current != Any::class.java) {
        val signatures = current.declaredMethods
            .joinToString("; ") { method ->
                val params = method.parameterTypes.joinToString(",") { it.name }
                "${method.returnType.name} ${method.name}($params)"
            }
        HookLog.i(HookLog.Module.GMS, "$label class ${current.name} methods=[$signatures]")
        current = current.superclass
    }
}

internal fun logConstructors(label: String, ownerClass: Class<*>) {
    val signatures = ownerClass.declaredConstructors.joinToString("; ") { constructor ->
        val params = constructor.parameterTypes.joinToString(",") { it.name }
        "${ownerClass.name}($params)"
    }
    HookLog.i(HookLog.Module.GMS, "$label class ${ownerClass.name} constructors=[$signatures]")
}
