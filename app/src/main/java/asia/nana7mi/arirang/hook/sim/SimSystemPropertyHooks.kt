package asia.nana7mi.arirang.hook.sim

import asia.nana7mi.arirang.hook.nativebridge.NativeSystemBridge
import asia.nana7mi.arirang.hook.xposed.HookBridge
import asia.nana7mi.arirang.hook.xposed.HookLog
import asia.nana7mi.arirang.hook.xposed.beforeHookedMethod
import asia.nana7mi.arirang.hook.xposed.hookedMethod
import asia.nana7mi.arirang.hook.util.asIntOrNull
import asia.nana7mi.arirang.hook.util.firstIntOrNull
import asia.nana7mi.arirang.hook.xposed.MethodHookParam
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

internal class SimSystemPropertyHooks(
    /**
     * The config this process may act on now, i.e. [SimConfig] behind [FuckSim]'s activation gate.
     * Injected rather than read here: whether the spoof may run at all is a property of *when* in
     * the process's life the call arrives — the phone process must not spoof while its
     * `Application` is still being created — and that timeline belongs to the module.
     */
    private val currentConfig: () -> SimHookConfig?,
    private val profileForTelephonyManager: (MethodHookParam) -> SimProfile?,
    private val profileForSlot: (slotIndex: Int?, allowFallback: Boolean) -> SimProfile?,
    private val readProperty: (String) -> String = ::defaultReadSystemProperty,
    private val writeProperty: (String, String) -> Unit = ::defaultWriteSystemProperty,
    private val withoutNativeSpoofing: (() -> Unit) -> Unit = { block ->
        NativeSystemBridge.withoutPropertySpoofing(block)
    }
) {
    private val originalTelephonyProperties = ConcurrentHashMap<String, String>()
    private val wroteSpoofedProperties = AtomicBoolean(false)
    private val readingOriginalProperties = ThreadLocal<Boolean>()
    private val writingManagedProperties = ThreadLocal<Boolean>()
    private val propertySyncLock = Any()

    fun hookTelephonyPropertyWriters(classLoader: ClassLoader) {
        val telephonyManagerClass = HookBridge.findClassIfExists(
            "android.telephony.TelephonyManager",
            classLoader
        ) ?: return

        if (telephonyManagerClass.declaredMethods.any { it.name == "setTelephonyProperty" }) {
            HookBridge.hookAllMethods(telephonyManagerClass, "setTelephonyProperty", beforeHookedMethod {
                currentConfig() ?: return@beforeHookedMethod
                val profile = profileForSlot(args.getOrNull(0).asIntOrNull(), false)
                    ?: return@beforeHookedMethod
                val propertyName = args.getOrNull(1)?.toString() ?: return@beforeHookedMethod
                if (args.size <= 2) return@beforeHookedMethod
                args[2] = propertyValueFor(propertyName, profile) ?: return@beforeHookedMethod
            })
        }

        hookSetterValue(telephonyManagerClass, "setSimCountryIso") { param ->
            profileForTelephonyManager(param)?.countryIso
        }
        hookSetterValue(telephonyManagerClass, "setSimCountryIsoForPhone") { param ->
            profileForSlot(param.args.firstIntOrNull(), false)?.countryIso
        }
        hookSetterValue(telephonyManagerClass, "setSimOperatorNumeric") { param ->
            profileForTelephonyManager(param)?.operatorNumeric
        }
        hookSetterValue(telephonyManagerClass, "setSimOperatorNumericForPhone") { param ->
            profileForSlot(param.args.firstIntOrNull(), false)?.operatorNumeric
        }
        hookSetterValue(telephonyManagerClass, "setSimOperatorName") { param ->
            profileForTelephonyManager(param)?.alphaLong
        }
        hookSetterValue(telephonyManagerClass, "setSimOperatorNameForPhone") { param ->
            profileForSlot(param.args.firstIntOrNull(), false)?.alphaLong
        }
        hookSetterValue(telephonyManagerClass, "setNetworkCountryIso") { param ->
            profileForTelephonyManager(param)?.countryIso
        }
        hookSetterValue(telephonyManagerClass, "setNetworkCountryIsoForPhone") { param ->
            profileForSlot(param.args.firstIntOrNull(), false)?.countryIso
        }
        hookSetterValue(telephonyManagerClass, "setNetworkOperatorNumeric") { param ->
            profileForTelephonyManager(param)?.operatorNumeric
        }
        hookSetterValue(telephonyManagerClass, "setNetworkOperatorNumericForPhone") { param ->
            profileForSlot(param.args.firstIntOrNull(), false)?.operatorNumeric
        }
        hookSetterValue(telephonyManagerClass, "setNetworkOperatorName") { param ->
            profileForTelephonyManager(param)?.alphaLong
        }
        hookSetterValue(telephonyManagerClass, "setNetworkOperatorNameForPhone") { param ->
            profileForSlot(param.args.firstIntOrNull(), false)?.alphaLong
        }
    }

    fun hookSystemPropertyWriters(classLoader: ClassLoader) {
        val systemPropertiesClass = systemPropertiesClass(classLoader) ?: return

        systemPropertiesClass.declaredMethods
            .filter {
                it.name == "set" &&
                    it.parameterTypes.size >= 2 &&
                    it.parameterTypes[0] == String::class.java &&
                    it.parameterTypes[1] == String::class.java
            }
            .forEach { method ->
                HookBridge.hookMethod(method, beforeHookedMethod {
                    if (writingManagedProperties.get() == true) return@beforeHookedMethod
                    val key = args.firstOrNull()?.toString()
                    val incoming = args.getOrNull(1)?.toString()
                    val override = systemPropertyOverride(key) ?: return@beforeHookedMethod
                    recordIncomingPropertyWrite(key, incoming, override)
                    args[1] = override
                })
            }
    }

    internal fun recordIncomingPropertyWrite(key: String?, incoming: String?, override: String) {
        if (writingManagedProperties.get() == true) return
        if (key != null && key in SYSTEM_PROPERTY_KEYS && incoming != null && incoming != override) {
            // Always track the latest real baseband write so an early-boot empty snapshot
            // upgrades once the radio initializes and disabling spoofing restores live state.
            originalTelephonyProperties[key] = incoming
        }
    }

    fun hookGeneratedTelephonyProperties(classLoader: ClassLoader) {
        // Android 17 bundles telephony sysprops under android.internal.telephony.sysprop inside
        // TeleService / telephony-common in addition to framework's android.sysprop.TelephonyProperties.
        val classes = listOf(
            "android.sysprop.TelephonyProperties",
            "android.internal.telephony.sysprop.TelephonyProperties"
        ).mapNotNull { className ->
            runCatching { HookBridge.findClass(className, classLoader) }.getOrNull()
        }.distinct()

        if (classes.isEmpty()) {
            HookLog.w(HookLog.Module.SIM, "TelephonyProperties class not found")
            return
        }

        val methodProviders = mapOf<String, (SimHookConfig) -> List<String>>(
            "icc_operator_iso_country" to { it.countryIsoList },
            "icc_operator_numeric" to { it.operatorNumericList },
            "icc_operator_alpha" to { it.alphaList },
            "sim_operator_iso_country" to { it.countryIsoList },
            "sim_operator_numeric" to { it.operatorNumericList },
            "sim_operator_alpha" to { it.alphaList },
            "operator_iso_country" to { it.countryIsoList },
            "operator_numeric" to { it.operatorNumericList },
            "operator_alpha" to { it.alphaList }
        )

        classes.forEach { telephonyPropertiesClass ->
            val declaredNames = telephonyPropertiesClass.declaredMethods.mapTo(HashSet()) { it.name }
            methodProviders.forEach { (methodName, value) ->
                if (methodName !in declaredNames) return@forEach
                HookBridge.hookAllMethods(telephonyPropertiesClass, methodName, hookedMethod(
                    before = {
                        if (args.size == 1 && args[0] is List<*>) {
                            val config = currentConfig()
                            if (config != null) {
                                args[0] = value(config)
                            }
                        }
                    },
                    after = {
                        if (args.isEmpty() && result is List<*>) {
                            val config = currentConfig()
                            if (config != null) {
                                result = value(config)
                            }
                        }
                    }
                ))
            }
        }
    }

    fun hookSystemPropertyReaders(classLoader: ClassLoader) {
        val systemPropertiesClass = systemPropertiesClass(classLoader) ?: return

        systemPropertiesClass.declaredMethods
            .filter {
                it.name == "get" &&
                    it.returnType == String::class.java &&
                    it.parameterTypes.firstOrNull() == String::class.java
            }
            .forEach { method ->
                HookBridge.hookMethod(method, beforeHookedMethod {
                    val override = systemPropertyOverride(args.firstOrNull()) ?: return@beforeHookedMethod
                    result = override
                })
            }
    }

    fun writeProofTelephonyProperties(resolvedConfig: SimHookConfig? = currentConfig()) {
        synchronized(propertySyncLock) {
            runCatching {
                if (resolvedConfig == null) {
                    restoreOriginalTelephonyProperties()
                    return
                }

                // Snapshot every missing real radio property before writing spoofed values so
                // an earlier single-key baseband write never skips the remaining keys, and bypass
                // both Java and native/libc property hooks so we capture real system values.
                val missingKeys = SYSTEM_PROPERTY_KEYS.filterNot { originalTelephonyProperties.containsKey(it) }
                if (missingKeys.isNotEmpty()) {
                    withoutNativeSpoofing {
                        readingOriginalProperties.set(true)
                        try {
                            missingKeys.forEach { key ->
                                runCatching { readProperty(key) }
                                    .onSuccess { current ->
                                        originalTelephonyProperties.putIfAbsent(key, current)
                                    }
                            }
                        } finally {
                            readingOriginalProperties.remove()
                        }
                    }
                }

                var wroteAny = false
                writingManagedProperties.set(true)
                try {
                    listOf(
                        "gsm.sim.operator.iso-country" to resolvedConfig.countryIsoPropertyValue,
                        "gsm.sim.operator.numeric" to resolvedConfig.operatorNumericPropertyValue,
                        "gsm.sim.operator.alpha" to resolvedConfig.alphaPropertyValue,
                        "gsm.operator.iso-country" to resolvedConfig.countryIsoPropertyValue,
                        "gsm.operator.numeric" to resolvedConfig.operatorNumericPropertyValue,
                        "gsm.operator.alpha" to resolvedConfig.alphaPropertyValue
                    ).forEach { (key, value) ->
                        writeProperty(key, value)
                        wroteAny = true
                    }
                } finally {
                    writingManagedProperties.remove()
                    if (wroteAny) {
                        wroteSpoofedProperties.set(true)
                    }
                }
            }.onFailure {
                HookLog.w(HookLog.Module.SIM, "failed to write proof telephony properties: ${it.message}")
            }
        }
    }

    private fun restoreOriginalTelephonyProperties() {
        if (!wroteSpoofedProperties.compareAndSet(true, false)) return
        val snapshot = originalTelephonyProperties.toMap()
        originalTelephonyProperties.clear()
        writingManagedProperties.set(true)
        try {
            snapshot.forEach { (key, originalValue) ->
                runCatching {
                    writeProperty(key, originalValue)
                }
            }
        } finally {
            writingManagedProperties.remove()
        }
        HookLog.i(HookLog.Module.SIM, "restored original telephony properties after spoof disable")
    }

    private fun hookSetterValue(
        telephonyManagerClass: Class<*>,
        methodName: String,
        valueProvider: (MethodHookParam) -> String?
    ) {
        if (telephonyManagerClass.declaredMethods.none { it.name == methodName }) return

        HookBridge.hookAllMethods(telephonyManagerClass, methodName, beforeHookedMethod {
            currentConfig() ?: return@beforeHookedMethod
            val value = valueProvider(this) ?: return@beforeHookedMethod
            val valueIndex = args.indexOfLast { it is String }
            if (valueIndex >= 0) args[valueIndex] = value
        })
    }

    internal fun systemPropertyOverride(key: Any?): String? {
        if (readingOriginalProperties.get() == true) return null
        val propertyName = key?.toString() ?: return null
        val directKey = propertyName.takeIf { it in SYSTEM_PROPERTY_KEYS }
        val suffixedKey = propertyName
            .substringBeforeLast(".", missingDelimiterValue = "")
            .takeIf { it in SYSTEM_PROPERTY_KEYS }
        val propertyKey = directKey ?: suffixedKey ?: return null

        val config = currentConfig() ?: return null

        val slotIndex = if (directKey == null) {
            propertyName.substringAfterLast(".", "").toIntOrNull()
        } else {
            null
        }
        val profile = when {
            config.hideSim -> null
            slotIndex != null -> config.visibleProfilesBySlot[slotIndex] ?: config.primaryProfile
            else -> config.primaryProfile
        }

        return when (propertyKey) {
            "gsm.sim.operator.iso-country", "gsm.operator.iso-country" ->
                if (slotIndex == null) config.countryIsoPropertyValue else profile?.countryIso.orEmpty()
            "gsm.sim.operator.numeric", "gsm.operator.numeric" ->
                if (slotIndex == null) config.operatorNumericPropertyValue else profile?.operatorNumeric.orEmpty()
            "gsm.sim.operator.alpha", "gsm.operator.alpha" ->
                if (slotIndex == null) config.alphaPropertyValue else profile?.alphaLong.orEmpty()
            else -> null
        }
    }

    private fun propertyValueFor(propertyName: String, profile: SimProfile): String? {
        return when {
            propertyName.endsWith("icc_operator_iso_country") -> profile.countryIso
            propertyName.endsWith("sim.operator.iso-country") -> profile.countryIso
            propertyName.endsWith("operator.iso-country") -> profile.countryIso
            propertyName.endsWith("icc_operator_numeric") -> profile.operatorNumeric
            propertyName.endsWith("sim.operator.numeric") -> profile.operatorNumeric
            propertyName.endsWith("operator.numeric") -> profile.operatorNumeric
            propertyName.endsWith("icc_operator_alpha") -> profile.alphaLong
            propertyName.endsWith("sim.operator.alpha") -> profile.alphaLong
            propertyName.endsWith("operator.alpha") -> profile.alphaLong
            else -> null
        }
    }

    private fun systemPropertiesClass(classLoader: ClassLoader): Class<*>? {
        return HookBridge.findClassIfExists("android.os.SystemProperties", null)
            ?: HookBridge.findClassIfExists("android.os.SystemProperties", classLoader)
    }



    private companion object {
        private fun defaultReadSystemProperty(key: String): String {
            val systemPropertiesClass = HookBridge.findClass("android.os.SystemProperties", null)
            return (HookBridge.callStaticMethod(systemPropertiesClass, "get", key, "") as? String).orEmpty()
        }

        private fun defaultWriteSystemProperty(key: String, value: String) {
            val systemPropertiesClass = HookBridge.findClass("android.os.SystemProperties", null)
            HookBridge.callStaticMethod(systemPropertiesClass, "set", key, value)
        }

        private val SYSTEM_PROPERTY_KEYS = setOf(
            "gsm.sim.operator.iso-country",
            "gsm.sim.operator.numeric",
            "gsm.sim.operator.alpha",
            "gsm.operator.iso-country",
            "gsm.operator.numeric",
            "gsm.operator.alpha"
        )
    }
}
