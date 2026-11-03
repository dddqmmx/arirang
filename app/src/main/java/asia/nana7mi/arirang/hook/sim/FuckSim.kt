package asia.nana7mi.arirang.hook.sim

import android.os.Binder
import android.os.Handler
import android.os.Looper
import android.os.Process
import asia.nana7mi.arirang.hook.ipc.ArirangClient
import asia.nana7mi.arirang.hook.caller.Callers
import asia.nana7mi.arirang.hook.api.BaseHookModule
import asia.nana7mi.arirang.hook.xposed.HookBridge
import asia.nana7mi.arirang.hook.xposed.HookLog
import asia.nana7mi.arirang.hook.xposed.afterHookedMethod
import asia.nana7mi.arirang.hook.util.asIntOrNull
import asia.nana7mi.arirang.hook.util.firstIntOrNull
import asia.nana7mi.arirang.hook.util.getFieldValue
import asia.nana7mi.arirang.hook.api.HookPackageParam
import asia.nana7mi.arirang.hook.status.HookStatusRecorder
import asia.nana7mi.arirang.hook.xposed.MethodHookParam
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.lang.reflect.Array as ReflectArray
import java.util.concurrent.atomic.AtomicBoolean
import asia.nana7mi.arirang.hook.target.Targets

private const val CONFIG_REFRESH_DELAY_MS = 600L

/**
 * System-side feasibility proof for SIM country and phone-number spoofing.
 *
 * This rewrites the telephony-facing subscription and phone-number read paths, but does not touch
 * the low-level radio stack or subscription database writes.
 */
// Telephony identifiers are rewritten from the phone process and system_server only.
// Do not broaden this module to arbitrary app packages; callers should observe the
// rewritten values through framework services.
class FuckSim : BaseHookModule(targetPackages = setOf("com.android.phone", "android")) {
    // sim_config_prefs is MODE_PRIVATE, so another process cannot read it and isEnabled()
    // cannot be answered before the bind completes.
    override val installsBeforeConfigIsKnown: Boolean = true

    /**
     * Whether this process may apply the SIM spoof yet.
     *
     * Open everywhere except the phone process, which starts closed. `PhoneApp.onCreate` builds
     * that process's RCS state out of the subscription list it reads through
     * `SubscriptionManagerService`; a rewritten list at that moment makes `RcsProvisioningMonitor`
     * register an RCS feature the platform cannot serve, and AOSP's
     * `RcsFeatureManager.invalidate()` then NPEs on the null connection — so the persistent phone
     * process dies on *every* start and takes telephony, and everything that reports on it, down
     * with it. [activateSpoofing] opens the gate once the process has finished starting its
     * Application, the first moment the rewrite is safe.
     */
    private val spoofingActive = AtomicBoolean(true)

    private val hookConfig: SimHookConfig
        get() = SimConfig.current()

    /** The config a rewriting site may act on right now, or null while the gate is closed. */
    private val activeConfig: SimHookConfig?
        get() = if (spoofingActive.get()) SimConfig.enabled.currentOrNull() else null

    /**
     * The precondition the `around` sites pass to their guard: the gate must be open when the
     * hooked method is entered. One lambda rather than a flag test written out at six sites.
     */
    private val activationGate: (MethodHookParam, SimHookConfig) -> Boolean = { _, _ ->
        spoofingActive.get()
    }

    private val propertyHooks = SimSystemPropertyHooks(
        currentConfig = { activeConfig },
        profileForTelephonyManager = ::profileForTelephonyManager,
        profileForSlot = ::profileForSlot
    )

    @Volatile
    private var phoneConfigBindHookInstalled = false

    private val serviceConnectionListener = ArirangClient.ConnectionListener {
        // Inline read: the phone process writes telephony properties from this config and must
        // see a change as soon as it is made.
        SimConfig.current(force = true)
        Handler(Looper.getMainLooper()).postDelayed({
            SimConfig.current()
            propertyHooks.writeProofTelephonyProperties()
        }, CONFIG_REFRESH_DELAY_MS)
    }

    override fun isEnabled(): Boolean = hookConfig.enabled

    override fun onHook(param: HookPackageParam) {
        runCatching {
            val config = hookConfig
            when (param.packageName) {
                "android" -> {
                    hookSystemServerSurfaces(param.classLoader)
                    HookLog.i(HookLog.Module.SIM, "system_server hook installed enabled=${config.enabled}")
                }
                "com.android.phone" -> {
                    // Closed before a single hook goes in: from here until this process's
                    // Application has started, every rewriting site reads [activeConfig] as null.
                    spoofingActive.set(false)
                    hookPhoneProcessSurfaces(param.classLoader)
                    // The hooks are in place but this process does not act on them
                    // yet, which is exactly what "degraded" means here: reporting
                    // ok would claim a rewrite that is still gated off.
                    HookStatusRecorder.degrade("SIM spoof deferred until the Application starts")
                    HookLog.i(
                        HookLog.Module.SIM,
                        "phone process hook installed enabled=${config.enabled}; " +
                            "spoofing deferred until the Application has started"
                    )
                }
            }
        }.onFailure {
            HookLog.e(HookLog.Module.SIM, "SIM country proof hook failed", it)
        }
    }

    private fun hookSystemServerSurfaces(classLoader: ClassLoader) {
        hookTelephonyManagerUniqueIdentifierReaders(classLoader)
        hookServiceStateSurfaces(classLoader)
        hookSubscriptionServiceSurfaces(classLoader, externalClientsOnly = true)
        propertyHooks.hookSystemPropertyReaders(classLoader)
        propertyHooks.hookGeneratedTelephonyProperties(classLoader)
        propertyHooks.writeProofTelephonyProperties()
    }

    private fun hookPhoneProcessSurfaces(classLoader: ClassLoader) {
        hookPhoneConfigServiceBind()
        hookServiceStateSurfaces(classLoader)
        hookSubscriptionServiceSurfaces(classLoader, externalClientsOnly = true)
        hookPhoneInterfaceManager(classLoader)
        hookPhoneSubInfoController(classLoader)
        hookTelephonyManagerUniqueIdentifierReaders(classLoader)
        propertyHooks.hookTelephonyPropertyWriters(classLoader)
        propertyHooks.hookSystemPropertyWriters(classLoader)
        propertyHooks.hookSystemPropertyReaders(classLoader)
        propertyHooks.hookGeneratedTelephonyProperties(classLoader)
        propertyHooks.writeProofTelephonyProperties()
    }

    private fun hookPhoneConfigServiceBind() {
        if (phoneConfigBindHookInstalled) return
        phoneConfigBindHookInstalled = true

        ArirangClient.addConnectionListener(serviceConnectionListener)
        Targets.onApplicationContext { context ->
            ArirangClient.autoBindCurrentUser(context)
            // One message later, not here. This callback runs inside `PhoneApp.onCreate` — as soon
            // as `super.onCreate()` returns, while the app's own `onCreate` body (the part that
            // registers for RCS) is still ahead of it — so activating now would reproduce exactly
            // the crash the deferral exists to avoid. Posting to the main looper puts the
            // activation after the message that is running this process's startup.
            val main = Looper.getMainLooper()
            if (main == null) {
                HookLog.w(
                    HookLog.Module.SIM,
                    "no main looper; SIM spoofing stays off in this process"
                )
            } else {
                Handler(main).post { activateSpoofing() }
            }
        }
    }

    /**
     * Lets this process apply the SIM spoof, from just after its Application started.
     *
     * Idempotent, and deliberately fails closed: a signal that cannot be deferred, or a proof
     * property that cannot be written, must not turn into the phone process's startup crash.
     */
    private fun activateSpoofing() {
        if (!spoofingActive.compareAndSet(false, true)) return
        HookLog.i(
            HookLog.Module.SIM,
            "phone process spoofing activated enabled=${hookConfig.enabled}"
        )
        runCatching { propertyHooks.writeProofTelephonyProperties() }
            .onFailure {
                HookLog.w(HookLog.Module.SIM, "proof telephony properties failed: ${it.message}")
            }
    }

    private fun hookServiceStateSurfaces(classLoader: ClassLoader) {
        val serviceStateClass = HookBridge.findClassIfExists(
            "android.telephony.ServiceState",
            classLoader
        ) ?: return

        hookCellIdentitySurfaces(classLoader)
        hookCellInfoSurfaces(classLoader)
        hookOperatorInfoSurfaces(classLoader)
        hookNetworkRegistrationInfoSurfaces(classLoader)
        hookTelephonyObjectReaders(classLoader)
        hookServiceStateAccessors(serviceStateClass)

        listOf(
            "com.android.phone.PhoneInterfaceManager",
            "com.android.server.TelephonyRegistry"
        ).forEach { className ->
            val targetClass = HookBridge.findClassIfExists(className, classLoader) ?: return@forEach

            targetClass.declaredMethods
                .filter { it.returnType == serviceStateClass }
                .forEach { method ->
                    HookBridge.hookMethod(method, afterHookedMethod {
                        val config = activeConfig ?: return@afterHookedMethod
                        rewriteServiceState(result, config.primaryProfile)
                    })
                }

            targetClass.declaredMethods
                .filter { method -> method.parameterTypes.any { it == serviceStateClass } }
                .forEach { method ->
                    HookBridge.hookMethod(method, SimConfig.enabled.around(
                        where = activationGate,
                        before = { config ->
                            args.forEach { rewriteServiceState(it, config.primaryProfile) }
                        },
                        after = { config ->
                            rewriteServiceState(result, config.primaryProfile)
                        }
                    ))
                }
        }
    }

    private fun hookPhoneInterfaceManager(classLoader: ClassLoader) {
        val phoneInterfaceManagerClass = HookBridge.findClassIfExists(
            "com.android.phone.PhoneInterfaceManager",
            classLoader
        ) ?: run {
            HookLog.w(HookLog.Module.SIM, "PhoneInterfaceManager not found for SIM country proof")
            return
        }

        mapOf<String, (SimProfile) -> Any?>(
            "getSimCountryIso" to { it.countryIso },
            "getSimOperator" to { it.operatorNumeric },
            "getSimOperatorNumeric" to { it.operatorNumeric },
            "getSimOperatorName" to { it.alphaLong },
            "getNetworkCountryIso" to { it.countryIso },
            "getNetworkOperator" to { it.operatorNumeric },
            "getNetworkOperatorName" to { it.alphaLong },
            "getSimCountryIsoForPhone" to { it.countryIso },
            "getSimOperatorForPhone" to { it.operatorNumeric },
            "getSimOperatorNumericForPhone" to { it.operatorNumeric },
            "getSimOperatorNameForPhone" to { it.alphaLong },
            "getNetworkCountryIsoForPhone" to { it.countryIso },
            "getNetworkOperatorForPhone" to { it.operatorNumeric },
            "getNetworkOperatorName" to { it.alphaLong }
        ).forEach { (methodName, valueProvider) ->
            hookProfileMethod(phoneInterfaceManagerClass, methodName) { param, _ ->
                valueProvider(
                    profileForSlot(param.args.firstIntOrNull(), allowFallback = false)
                        ?: return@hookProfileMethod ""
                )
            }
        }

        mapOf<String, (SimProfile) -> Any?>(
            "getSimCarrierId" to { it.carrierId },
            "getCarrierIdFromSimMccMnc" to { it.carrierId },
            "getSimSpecificCarrierId" to { it.carrierId }
        ).forEach { (methodName, valueProvider) ->
            hookProfileMethod(phoneInterfaceManagerClass, methodName) { param, method ->
                val profile = when {
                    method.parameterTypes.firstOrNull() == Int::class.javaPrimitiveType ->
                        profileForSubId(param.args.firstIntOrNull(), allowFallback = false)
                            ?: profileForSlot(param.args.firstIntOrNull(), allowFallback = false)
                    else -> hookConfig.primaryProfile
                }
                valueProvider(profile ?: return@hookProfileMethod -1)
            }
        }

        mapOf<String, (SimProfile) -> Any?>(
            "getSimCarrierIdName" to { it.alphaLong },
            "getSimSpecificCarrierIdName" to { it.alphaLong }
        ).forEach { (methodName, valueProvider) ->
            hookProfileMethod(phoneInterfaceManagerClass, methodName) { _, _ ->
                valueProvider(hookConfig.primaryProfile)
            }
        }

        mapOf<String, (SimProfile) -> Any?>(
            "getForbiddenPlmns" to { emptyArray<String>() },
            "getEquivalentHomePlmns" to { emptyList<String>() },
            "getImei" to { it.imei },
            "getImeiForSlot" to { it.imei },
            "getMeid" to { null },
            "getDeviceId" to { it.imei },
            "getDeviceIdForPhone" to { it.imei },
            "getDeviceIdWithFeature" to { it.imei }
        ).forEach { (methodName, valueProvider) ->
            hookProfileMethod(
                phoneInterfaceManagerClass,
                methodName,
                shouldHandle = { it.enabled || it.uniqueIdentifiers.enabled }
            ) { param, method ->
                val profile = when {
                    method.parameterTypes.firstOrNull() == Int::class.javaPrimitiveType ->
                        profileForSlot(param.args.firstIntOrNull(), allowFallback = false)
                    else -> profileForSlot(null, allowFallback = true)
                }
                if (methodName.contains("Imei", ignoreCase = true) || methodName.contains("DeviceId", ignoreCase = true)) {
                    val slot = param.args.firstIntOrNull() ?: profile?.slotIndex
                    hookConfig.uniqueIdentifiers.imeiForSlot(slot, profile?.imei)
                } else {
                    valueProvider(profile ?: return@hookProfileMethod null)
                }
            }
        }

        hookAllExistingStringMethods(
            targetClass = phoneInterfaceManagerClass,
            methodNames = listOf(
                "getTypeAllocationCode",
                "getTypeAllocationCodeForSlot",
                "getTypeAllocationCodeForPhone",
                "getTypeAllocationCodeForSubscriber"
            ),
            shouldHandle = { it.enabled || it.uniqueIdentifiers.enabled }
        ) { param, method ->
            typeAllocationCodeForCall(param, method)
        }

        hookPhoneInterfaceManagerObjectReaders(phoneInterfaceManagerClass)

        hookAllExistingStringMethods(
            targetClass = phoneInterfaceManagerClass,
            methodNames = listOf("getLine1NumberForDisplay")
        ) { param, method ->
            phoneNumberForCall(param, method)
        }
    }

    private fun hookPhoneInterfaceManagerObjectReaders(phoneInterfaceManagerClass: Class<*>) {
        listOf(
            "getAllCellInfo",
            "getCellLocation",
            "getServiceState",
            "getEmergencyNumberList"
        ).forEach { methodName ->
            phoneInterfaceManagerClass.declaredMethods
                .filter { it.name == methodName && !Modifier.isAbstract(it.modifiers) }
                .forEach { method ->
                    HookBridge.hookMethod(method, afterHookedMethod {
                        val config = activeConfig ?: return@afterHookedMethod
                        rewriteNestedTelephonyObject(result, config.primaryProfile)
                    })
                }
        }
    }

    private fun hookPhoneSubInfoController(classLoader: ClassLoader) {
        hookAllExistingStringMethods(
            classLoader = classLoader,
            className = "com.android.internal.telephony.PhoneSubInfoController",
            methodNames = listOf(
                "getLine1Number",
                "getLine1NumberForSubscriber",
                "getMsisdn",
                "getMsisdnForSubscriber"
            )
        ) { param, method ->
            phoneNumberForCall(param, method)
        }

        hookAllExistingStringMethods(
            classLoader = classLoader,
            className = "com.android.internal.telephony.PhoneSubInfoController",
            methodNames = listOf(
                "getDeviceId",
                "getDeviceIdForPhone",
                "getDeviceIdWithFeature",
                "getImei",
                "getImeiForSubscriber"
            ),
            shouldHandle = { it.enabled || it.uniqueIdentifiers.enabled }
        ) { param, method ->
            imeiForCall(param, method)
        }

        hookAllExistingStringMethods(
            classLoader = classLoader,
            className = "com.android.internal.telephony.PhoneSubInfoController",
            methodNames = listOf(
                "getTypeAllocationCode",
                "getTypeAllocationCodeForSlot",
                "getTypeAllocationCodeForPhone",
                "getTypeAllocationCodeForSubscriber"
            ),
            shouldHandle = { it.enabled || it.uniqueIdentifiers.enabled }
        ) { param, method ->
            typeAllocationCodeForCall(param, method)
        }
    }

    private fun hookTelephonyManagerUniqueIdentifierReaders(classLoader: ClassLoader) {
        val telephonyManagerClass = HookBridge.findClassIfExists(
            "android.telephony.TelephonyManager",
            classLoader
        ) ?: return

        hookAllExistingStringMethods(
            targetClass = telephonyManagerClass,
            methodNames = listOf(
                "getTypeAllocationCode",
                "getTypeAllocationCodeForSlot",
                "getTypeAllocationCodeForPhone",
                "getTypeAllocationCodeForSubscriber"
            ),
            shouldHandle = { it.enabled || it.uniqueIdentifiers.enabled }
        ) { param, method ->
            typeAllocationCodeForCall(param, method)
        }
    }

    private fun hookServiceStateAccessors(serviceStateClass: Class<*>) {
        mapOf<String, (SimProfile) -> Any?>(
            "getOperatorAlphaLong" to { it.alphaLong },
            "getOperatorAlphaShort" to { it.alphaShort },
            "getOperatorNumeric" to { it.operatorNumeric },
            "getVoiceOperatorAlphaLong" to { it.alphaLong },
            "getVoiceOperatorAlphaShort" to { it.alphaShort },
            "getVoiceOperatorNumeric" to { it.operatorNumeric },
            "getDataOperatorAlphaLong" to { it.alphaLong },
            "getDataOperatorAlphaShort" to { it.alphaShort },
            "getDataOperatorNumeric" to { it.operatorNumeric },
            "getManualNetworkSelectionPlmn" to { it.operatorNumeric }
        ).forEach { (methodName, valueProvider) ->
            hookTelephonyObjectAccessor(serviceStateClass, methodName, valueProvider)
        }

        hookTelephonyToString(serviceStateClass) { instance, profile ->
            rewriteServiceState(instance, profile)
        }
    }

    private fun hookTelephonyObjectReaders(classLoader: ClassLoader) {
        val telephonyManagerClass = HookBridge.findClassIfExists(
            "android.telephony.TelephonyManager",
            classLoader
        ) ?: return

        listOf(
            "getAllCellInfo",
            "getCellLocation",
            "getServiceState",
            "getEmergencyNumberList"
        ).forEach { methodName ->
            telephonyManagerClass.declaredMethods
                .filter { it.name == methodName && !Modifier.isAbstract(it.modifiers) }
                .forEach { method ->
                    HookBridge.hookMethod(method, afterHookedMethod {
                        val config = activeConfig ?: return@afterHookedMethod
                        rewriteNestedTelephonyObject(result, config.primaryProfile)
                    })
                }
        }
    }

    private fun hookOperatorInfoSurfaces(classLoader: ClassLoader) {
        val operatorInfoClass = HookBridge.findClassIfExists(
            "android.telephony.OperatorInfo",
            classLoader
        ) ?: return

        mapOf<String, (SimProfile) -> Any?>(
            "getOperatorAlphaLong" to { it.alphaLong },
            "getOperatorAlphaShort" to { it.alphaShort },
            "getOperatorNumeric" to { it.operatorNumeric }
        ).forEach { (methodName, valueProvider) ->
            hookTelephonyObjectAccessor(operatorInfoClass, methodName, valueProvider)
        }

        hookTelephonyToString(operatorInfoClass) { instance, profile ->
            rewriteCommonOperatorFields(instance, profile)
        }
    }

    private fun hookNetworkRegistrationInfoSurfaces(classLoader: ClassLoader) {
        val networkRegistrationInfoClass = HookBridge.findClassIfExists(
            "android.telephony.NetworkRegistrationInfo",
            classLoader
        ) ?: return

        mapOf<String, (SimProfile) -> Any?>(
            "getRegisteredPlmn" to { it.operatorNumeric },
            "getMcc" to { it.mcc.toIntOrNull() ?: 0 },
            "getMnc" to { it.mnc.toIntOrNull() ?: 0 },
            "getMccString" to { it.mcc },
            "getMncString" to { it.mnc }
        ).forEach { (methodName, valueProvider) ->
            hookTelephonyObjectAccessor(networkRegistrationInfoClass, methodName, valueProvider)
        }

        networkRegistrationInfoClass.declaredMethods
            .filter { method -> !Modifier.isAbstract(method.modifiers) }
            .filter { method ->
                method.name == "getCellIdentity" ||
                    method.returnType.name.startsWith("android.telephony.CellIdentity")
            }
            .forEach { method ->
                HookBridge.hookMethod(method, afterHookedMethod {
                    val config = activeConfig ?: return@afterHookedMethod
                    rewriteNestedTelephonyObject(result, config.primaryProfile)
                })
            }

        hookTelephonyToString(networkRegistrationInfoClass) { instance, profile ->
            rewriteNestedTelephonyObject(instance, profile)
        }
    }

    private fun hookTelephonyObjectAccessor(
        targetClass: Class<*>,
        methodName: String,
        valueProvider: (SimProfile) -> Any?
    ) {
        targetClass.declaredMethods
            .filter { it.name == methodName && it.parameterTypes.isEmpty() && !Modifier.isAbstract(it.modifiers) }
            .forEach { method ->
                HookBridge.hookMethod(method, SimConfig.enabled.around(
                    where = activationGate,
                    before = { config ->
                        rewriteNestedTelephonyObject(thisObject, config.primaryProfile)
                    },
                    after = { config ->
                        result = coerceHookResult(valueProvider(config.primaryProfile), result)
                    }
                ))
            }
    }

    private fun hookTelephonyToString(
        targetClass: Class<*>,
        rewriter: (Any, SimProfile) -> Unit
    ) {
        targetClass.declaredMethods
            .filter { it.name == "toString" && it.parameterTypes.isEmpty() && !Modifier.isAbstract(it.modifiers) }
            .forEach { method ->
                HookBridge.hookMethod(method, SimConfig.enabled.around(
                    where = activationGate,
                    before = { config ->
                        thisObject?.let { target -> rewriter(target, config.primaryProfile) }
                    },
                    after = { config ->
                        // The shape check is this site's own business; only the config policy
                        // moved into the gate.
                        if (result is String) {
                            result = rewriteTelephonyDebugString(result as String, config.primaryProfile)
                        }
                    }
                ))
            }
    }

    private fun hookSubscriptionServiceSurfaces(classLoader: ClassLoader, externalClientsOnly: Boolean) {
        val serviceClasses = listOf(
            "com.android.server.telephony.subscription.SubscriptionManagerService",
            "com.android.server.telephony.SubscriptionController",
            "com.android.internal.telephony.subscription.SubscriptionManagerService",
            "com.android.internal.telephony.SubscriptionController"
        ).mapNotNull { HookBridge.findClassIfExists(it, classLoader) }

        if (serviceClasses.isEmpty()) {
            HookLog.w(HookLog.Module.SIM, "Subscription service not found for SIM proof")
            HookStatusRecorder.degrade("no SubscriptionManagerService class")
            return
        }

        serviceClasses.forEach { serviceClass ->
            hookSubscriptionInfoReaders(serviceClass, externalClientsOnly)
            hookSubscriptionPhoneNumberReaders(serviceClass, externalClientsOnly)
            hookSubscriptionCounts(serviceClass, externalClientsOnly)
            hookSubscriptionIdReaders(serviceClass, externalClientsOnly)
            HookLog.i(HookLog.Module.SIM, "hooked subscription service ${serviceClass.name} externalOnly=$externalClientsOnly")
        }
    }

    private fun hookSubscriptionInfoReaders(serviceClass: Class<*>, externalClientsOnly: Boolean = false) {
        listOf(
            "getActiveSubscriptionInfoList",
            "getAvailableSubscriptionInfoList",
            "getAccessibleSubscriptionInfoList",
            "getAllSubInfoList",
            "getAllSubInfoListForIccId",
            "getCompleteActiveSubscriptionInfoList",
            "getAllSubscriptionInfoList",
            "getSubscriptionInfo",
            "getActiveSubscriptionInfo",
            "getActiveSubscriptionInfoForSimSlotIndex",
            "getActiveSubscriptionInfoForIcc",
            "getActiveSubscriptionInfoForIccId"
        ).forEach { methodName ->
            hookSubscriptionInfoResult(serviceClass, methodName, externalClientsOnly)
        }
    }

    private fun hookSubscriptionPhoneNumberReaders(serviceClass: Class<*>, externalClientsOnly: Boolean = false) {
        hookAllExistingStringMethods(
            targetClass = serviceClass,
            methodNames = listOf("getPhoneNumber", "getPhoneNumberFromFirstAvailableSource"),
            externalClientsOnly = externalClientsOnly
        ) { param, _ ->
            profileForSubId(param.args.firstIntOrNull(), allowFallback = false)?.phoneNumber
        }
    }

    private fun rewriteSubscriptionResult(
        result: Any?,
        method: Method,
        classLoader: ClassLoader?,
        param: MethodHookParam
    ): Any? {
        return when (result) {
            is Iterable<*> -> buildSubscriptionInfoList(result.filterNotNull(), classLoader)
            is Array<*> -> buildSubscriptionArray(result, classLoader)
            // Dispatching on the runtime value alone mistook a list-shaped method
            // that returned null for a single-object getter, and substituted one
            // SubscriptionInfo into a List-returning method -- ART's return-type
            // check then threw ClassCastException inside com.android.phone or
            // system_server. AOSP's getAvailable/getAccessibleSubscriptionInfoList
            // return null whenever isSubInfoReady() is false or eUICC is absent,
            // i.e. during early boot and on a device with no SIM, which is
            // precisely this module's target population. Leave those alone: the
            // platform's own contract allows null, and fabricating a value here
            // cannot produce a correctly typed one.
            null -> if (returnsSubscriptionCollection(method)) null else rewriteSingle(result, method, param, classLoader)
            else -> rewriteSingle(result, method, param, classLoader)
        }
    }

    private fun returnsSubscriptionCollection(method: Method): Boolean =
        method.returnType.isArray || Iterable::class.java.isAssignableFrom(method.returnType)

    private fun rewriteSingle(
        result: Any?,
        method: Method,
        param: MethodHookParam,
        classLoader: ClassLoader?
    ): Any? {
        val profile = profileForSubscriptionQuery(method.name, param.args)
            ?: profileForSubscriptionInfo(result)
        if (result == null && profile == null) return null
        return copyOrRewriteSubscriptionInfo(result, classLoader, profile ?: hookConfig.primaryProfile)
    }

    private fun buildSubscriptionArray(original: Array<*>, classLoader: ClassLoader?): Any {
        val rewritten = buildSubscriptionInfoList(original.filterNotNull(), classLoader)
        val componentType = original.javaClass.componentType ?: Any::class.java
        val array = ReflectArray.newInstance(componentType, rewritten.size)
        rewritten.forEachIndexed { index, item -> ReflectArray.set(array, index, item) }
        return array
    }

    private fun buildSubscriptionInfoList(original: List<Any>, classLoader: ClassLoader?): List<Any> {
        if (hookConfig.visibleProfiles.isEmpty()) return emptyList()

        val bySlot = original.associateBy { getIntFieldIfExists(it, "mSimSlotIndex") }
        val bySubId = original.associateBy { getIntFieldIfExists(it, "mId") }
        val template = original.firstOrNull()

        return hookConfig.visibleProfiles.mapNotNull { profile ->
            val source = bySlot[profile.slotIndex] ?: bySubId[profile.subId] ?: template
            copyOrRewriteSubscriptionInfo(source, classLoader, profile)
                ?: createSubscriptionInfo(classLoader, null, profile)
        }
    }

    private fun hookCellInfoSurfaces(classLoader: ClassLoader) {
        listOf(
            "android.telephony.CellInfo",
            "android.telephony.CellInfoGsm",
            "android.telephony.CellInfoWcdma",
            "android.telephony.CellInfoTdscdma",
            "android.telephony.CellInfoLte",
            "android.telephony.CellInfoNr"
        ).mapNotNull { HookBridge.findClassIfExists(it, classLoader) }
            .forEach { cellInfoClass ->
                cellInfoClass.declaredMethods
                    .filter { method -> !Modifier.isAbstract(method.modifiers) }
                    .filter { method ->
                        method.name == "getCellIdentity" ||
                            method.returnType.name.startsWith("android.telephony.CellIdentity")
                    }
                    .forEach { method ->
                        HookBridge.hookMethod(method, afterHookedMethod {
                            val config = activeConfig ?: return@afterHookedMethod
                            rewriteNestedTelephonyObject(result, config.primaryProfile)
                        })
                    }

                hookTelephonyToString(cellInfoClass) { instance, profile ->
                    rewriteNestedTelephonyObject(instance, profile)
                }
            }
    }

    private fun hookCellIdentitySurfaces(classLoader: ClassLoader) {
        listOf(
            "android.telephony.CellIdentity",
            "android.telephony.CellIdentityGsm",
            "android.telephony.CellIdentityWcdma",
            "android.telephony.CellIdentityTdscdma",
            "android.telephony.CellIdentityLte",
            "android.telephony.CellIdentityNr"
        ).mapNotNull { HookBridge.findClassIfExists(it, classLoader) }
            .forEach { cellIdentityClass ->
                cellIdentityClass.declaredMethods
                    .filter { method -> !Modifier.isAbstract(method.modifiers) }
                    .filter { method ->
                        method.returnType == CharSequence::class.java ||
                            method.returnType == String::class.java ||
                            method.returnType == Int::class.javaPrimitiveType
                    }
                    .filter { method ->
                        method.name in setOf(
                            "getOperatorAlphaLong",
                            "getOperatorAlphaShort",
                            "getMcc",
                            "getMnc",
                            "getMccString",
                            "getMncString"
                        )
                    }
                    .forEach { method ->
                        HookBridge.hookMethod(method, SimConfig.enabled.around(
                            where = activationGate,
                            before = { config ->
                                rewriteCommonOperatorFields(thisObject, config.primaryProfile)
                            },
                            after = { config ->
                                val profile = config.primaryProfile
                                result = when (method.name) {
                                    "getOperatorAlphaLong" -> profile.alphaLong
                                    "getOperatorAlphaShort" -> profile.alphaShort
                                    "getMcc" -> profile.mcc.toIntOrNull() ?: 0
                                    "getMnc" -> profile.mnc.toIntOrNull() ?: 0
                                    "getMccString" -> profile.mcc
                                    "getMncString" -> profile.mnc
                                    else -> result
                                }
                            }
                        ))
                    }

                cellIdentityClass.declaredMethods
                    .filter { it.name == "toString" && it.parameterTypes.isEmpty() }
                    .forEach { method ->
                        HookBridge.hookMethod(method, SimConfig.enabled.around(
                            where = activationGate,
                            before = { config ->
                                rewriteCommonOperatorFields(thisObject, config.primaryProfile)
                            },
                            after = { config ->
                                if (result is String) {
                                    result = rewriteTelephonyDebugString(
                                        result as String,
                                        config.primaryProfile
                                    )
                                }
                            }
                        ))
                    }
            }
    }

    private fun hookSubscriptionCounts(targetClass: Class<*>, externalClientsOnly: Boolean = false) {
        listOf(
            "getActiveSubscriptionInfoCount",
            "getActiveSubscriptionInfoCountMax",
            "getActiveSubInfoCount",
            "getActiveSubInfoCountMax"
        ).forEach { methodName ->
            hookProfileMethod(targetClass, methodName, externalClientsOnly) { _, _ ->
                hookConfig.visibleProfiles.size
            }
        }
    }

    private fun hookSubscriptionIdReaders(targetClass: Class<*>, externalClientsOnly: Boolean = false) {
        listOf(
            "getActiveSubscriptionIdList",
            "getCompleteActiveSubscriptionIdList",
            "getActiveSubIdList"
        ).forEach { methodName ->
            if (targetClass.declaredMethods.none { it.name == methodName }) return@forEach

            // Only `enabled` is shared between the halves: the caller conditions differ (the
            // before half additionally requires a short-circuitable read), so each keeps its own.
            HookBridge.hookAllMethods(targetClass, methodName, SimConfig.enabled.around(
                where = activationGate,
                before = { config ->
                    if (shouldRewriteForCaller(externalClientsOnly) &&
                        shouldShortCircuitInternalSubscriptionIdRead()
                    ) {
                        result = config.visibleProfiles.map { it.subId }.toIntArray()
                    }
                },
                after = { config ->
                    if (shouldRewriteForCaller(externalClientsOnly)) {
                        result = config.visibleProfiles.map { it.subId }.toIntArray()
                    }
                }
            ))
        }
    }

    private fun hookSubscriptionInfoResult(
        targetClass: Class<*>,
        methodName: String,
        externalClientsOnly: Boolean = false
    ) {
        val methods = targetClass.declaredMethods.filter { it.name == methodName }
        if (methods.isEmpty()) return

        methods.forEach { method ->
            HookBridge.hookMethod(method, afterHookedMethod {
                if (!spoofingActive.get()) return@afterHookedMethod
                if (!hookConfig.enabled || !shouldRewriteForCaller(externalClientsOnly)) return@afterHookedMethod
                result = rewriteSubscriptionResult(
                    result = result,
                    method = method,
                    classLoader = targetClass.classLoader,
                    param = this
                )
            })
        }
    }

    private fun hookProfileMethod(
        targetClass: Class<*>,
        methodName: String,
        externalClientsOnly: Boolean = false,
        shouldHandle: (SimHookConfig) -> Boolean = { it.enabled },
        valueProvider: (MethodHookParam, Method) -> Any?
    ) {
        val methods = targetClass.declaredMethods.filter { it.name == methodName }
        if (methods.isEmpty()) return

        methods.forEach { method ->
            HookBridge.hookMethod(method, afterHookedMethod {
                if (callerWasRefused()) return@afterHookedMethod
                if (!spoofingActive.get()) return@afterHookedMethod
                val config = hookConfig
                if (shouldHandle(config) && shouldRewriteForCaller(externalClientsOnly)) {
                    result = coerceHookResult(valueProvider(this, method), result)
                }
            })
        }
    }

    /**
     * True when the original method refused this caller on permission grounds.
     *
     * AOSP enforces READ_PRIVILEGED_PHONE_STATE / carrier privileges *inside*
     * the bodies of the device-identifier getters, by throwing
     * SecurityException. Two things used to defeat that: short-circuiting in a
     * before-hook skipped the body entirely, and assigning `result` in an
     * after-hook clears any pending throwable. Either way an unprivileged app
     * calling getImei() received an identifier the platform had just refused to
     * hand over — an information-disclosure regression, and a reliable signal to
     * a fingerprinting SDK that the device is hooked, which defeats the point of
     * the module.
     *
     * Only SecurityException is preserved. Other failures (no SIM, null phone
     * object) are still masked with the spoofed value, as before.
     */
    private fun MethodHookParam.callerWasRefused(): Boolean =
        throwable is SecurityException

    private fun coerceHookResult(value: Any?, originalResult: Any?): Any? {
        return when (originalResult) {
            null -> value
            is Int -> value.toString().toIntOrNull() ?: originalResult
            is Boolean -> value.toString().toBooleanStrictOrNull() ?: originalResult
            is CharSequence -> value?.toString()
            else -> value
        }
    }

    private fun shouldRewriteForCaller(externalClientsOnly: Boolean): Boolean {
        if (!externalClientsOnly) return true

        // Spoofing is for apps. The Settings app and SystemUI are how the user inspects the
        // device, so they must keep reading the real subscription, as must the framework.
        return Callers.isSpoofableCaller()
    }

    private fun shouldShortCircuitInternalSubscriptionIdRead(): Boolean {
        val callingUid = Binder.getCallingUid()
        return callingUid == Process.SYSTEM_UID ||
            callingUid == Process.PHONE_UID ||
            callingUid == Process.myUid()
    }

    private fun hookAllExistingStringMethods(
        classLoader: ClassLoader,
        className: String,
        methodNames: Collection<String>,
        externalClientsOnly: Boolean = false,
        shouldHandle: (SimHookConfig) -> Boolean = { it.enabled },
        resultProvider: (MethodHookParam, Method) -> String?
    ) {
        val targetClass = HookBridge.findClassIfExists(className, classLoader) ?: return
        hookAllExistingStringMethods(targetClass, methodNames, externalClientsOnly, shouldHandle, resultProvider)
    }

    private fun hookAllExistingStringMethods(
        targetClass: Class<*>,
        methodNames: Collection<String>,
        externalClientsOnly: Boolean = false,
        shouldHandle: (SimHookConfig) -> Boolean = { it.enabled },
        resultProvider: (MethodHookParam, Method) -> String?
    ) {
        methodNames.forEach { methodName ->
            val methods = targetClass.declaredMethods
                .filter { it.name == methodName }
            if (methods.isEmpty() && methodName.contains("TypeAllocationCode", ignoreCase = true)) {
                HookLog.d(
                    HookLog.Module.UNIQUE_ID,
                    "method not found for TAC hook: ${targetClass.name}.$methodName"
                )
            }
            methods.forEach { method ->
                if (methodName.contains("TypeAllocationCode", ignoreCase = true)) {
                    HookLog.i(
                        HookLog.Module.UNIQUE_ID,
                        "install TAC hook ${targetClass.name}.${method.name}(${method.parameterTypes.joinToString { it.simpleName }})"
                    )
                }
                HookBridge.hookMethod(method, afterHookedMethod {
                    if (callerWasRefused()) return@afterHookedMethod
                    if (!spoofingActive.get()) return@afterHookedMethod
                    val config = hookConfig
                    if (shouldHandle(config) && shouldRewriteForCaller(externalClientsOnly) && (result == null || result is String)) {
                        result = resultProvider(this, method)
                    }
                })
            }
        }
    }

    private fun phoneNumberForCall(param: MethodHookParam, method: Method): String? {
        val firstInt = param.args.firstIntOrNull()
        // Unlike IMEI/TAC, every int-keyed phone-number overload keys by subId,
        // never by slot, so there is no slot derivation here.
        val bySubId = method.name.contains("ForSubscriber", ignoreCase = true) ||
            method.name.contains("ForDisplay", ignoreCase = true)
        val profile = when {
            bySubId -> profileForSubId(firstInt, allowFallback = firstInt == null)
            method.parameterTypes.firstOrNull() == Int::class.javaPrimitiveType ->
                profileForSubId(firstInt, allowFallback = false)
            else -> profileForTelephonyManager(param)
        }
        return profile?.phoneNumber
    }

    /**
     * Which SIM a hooked call refers to, plus the slot to key per-slot
     * identifiers (IMEI, TAC) by.
     *
     * How the target is derived depends on how the hooked method names its
     * subject: `*ForSubscriber` takes a subId, `*ForPhone` and the bare
     * `int`-arg overloads take a slot, and everything else falls back to the
     * TelephonyManager instance's own mSubId/mPhoneId.
     */
    private data class SimCallTarget(val profile: SimProfile?, val slotIndex: Int?)

    private fun slotTargetForCall(
        param: MethodHookParam,
        method: Method
    ): SimCallTarget {
        val firstInt = param.args.firstIntOrNull()
        val bySubscriber = method.name.contains("ForSubscriber", ignoreCase = true)
        val bySlot = method.name.contains("ForPhone", ignoreCase = true) ||
            method.parameterTypes.firstOrNull() == Int::class.javaPrimitiveType

        val profile = when {
            bySubscriber -> profileForSubId(firstInt, allowFallback = firstInt == null)
            bySlot -> profileForSlot(firstInt, allowFallback = false)
            else -> profileForTelephonyManager(param)
        }
        // Only a slot-keyed call carries a usable slot in its arguments. Note
        // bySubscriber wins over bySlot here: `getImeiForSubscriber(int subId)`
        // matches both, and its int is a subId, not a slot.
        val slotIndex = if (bySlot && !bySubscriber) firstInt else profile?.slotIndex
        return SimCallTarget(profile, slotIndex)
    }

    private fun imeiForCall(param: MethodHookParam, method: Method): String? {
        val (profile, slotIndex) = slotTargetForCall(param, method)
        return hookConfig.uniqueIdentifiers.imeiForSlot(slotIndex, profile?.imei)
    }

    private fun typeAllocationCodeForCall(param: MethodHookParam, method: Method): String? {
        val (profile, slotIndex) = slotTargetForCall(param, method)
        val firstInt = param.args.firstIntOrNull()
        val config = hookConfig
        val result = config.uniqueIdentifiers.typeAllocationCodeForSlot(slotIndex, profile?.typeAllocationCode)
        HookLog.d(
            HookLog.Module.UNIQUE_ID,
            "TAC call ${method.declaringClass.simpleName}.${method.name} firstInt=$firstInt slot=$slotIndex " +
                "uniqueEnabled=${config.uniqueIdentifiers.enabled} profileSlot=${profile?.slotIndex} " +
                "fallback=${profile?.typeAllocationCode.maskIdentifier()} result=${result.maskIdentifier()}"
        )
        return result
    }

    private fun String?.maskIdentifier(): String {
        if (isNullOrBlank()) return "<none>"
        if (length <= 4) return "***"
        return take(2) + "***" + takeLast(2)
    }

    private fun profileForTelephonyManager(param: MethodHookParam): SimProfile? {
        val subId = getIntFieldIfExists(param.thisObject, "mSubId")
        if (subId != null && subId > 0) {
            return profileForSubId(subId, allowFallback = false)
        }
        val phoneId = getIntFieldIfExists(param.thisObject, "mPhoneId")
        if (phoneId != null && phoneId >= 0) {
            return profileForSlot(phoneId, allowFallback = false)
        }
        return hookConfig.visibleProfiles.firstOrNull()
    }

    private fun profileForSlot(slotIndex: Int?, allowFallback: Boolean = true): SimProfile? {
        if (hookConfig.visibleProfilesBySlot.isEmpty()) return null
        if (slotIndex != null) {
            hookConfig.visibleProfilesBySlot[slotIndex]?.let { return it }
            if (!allowFallback) return null
        }
        return hookConfig.visibleProfiles.firstOrNull()
    }

    private fun profileForSubId(subId: Int?, allowFallback: Boolean = true): SimProfile? {
        if (hookConfig.visibleProfiles.isEmpty()) return null
        if (subId != null) {
            hookConfig.visibleProfiles.firstOrNull { it.subId == subId }?.let { return it }
            if (!allowFallback) return null
        }
        return hookConfig.visibleProfiles.firstOrNull()
    }

    private fun profileForSubscriptionInfo(subscriptionInfo: Any?): SimProfile? {
        if (subscriptionInfo == null || hookConfig.visibleProfiles.isEmpty()) return null

        val slotIndex = getIntFieldIfExists(subscriptionInfo, "mSimSlotIndex")
        if (slotIndex != null && slotIndex >= 0) {
            hookConfig.visibleProfilesBySlot[slotIndex]?.let { return it }
        }

        val subId = getIntFieldIfExists(subscriptionInfo, "mId")
        if (subId != null && subId > 0) {
            hookConfig.visibleProfiles.firstOrNull { it.subId == subId }?.let { return it }
        }

        val iccId = getFieldValue(subscriptionInfo, "mIccId")?.toString()
        if (!iccId.isNullOrBlank()) {
            hookConfig.visibleProfiles.firstOrNull { it.iccId == iccId }?.let { return it }
        }

        return hookConfig.primaryProfile
    }

    private fun profileForSubscriptionQuery(methodName: String, args: Array<Any?>): SimProfile? {
        val firstInt = args.firstIntOrNull()
        return when {
            methodName.contains("SimSlotIndex", ignoreCase = true) ->
                profileForSlot(firstInt, allowFallback = false)
            methodName.contains("Icc", ignoreCase = true) -> {
                val iccId = args.firstOrNull { it is String } as? String
                hookConfig.visibleProfiles.firstOrNull { it.iccId == iccId }
            }
            methodName.contains("SubscriptionInfo", ignoreCase = true) ||
                methodName == "getSubscriptionInfo" -> profileForSubId(firstInt, allowFallback = false)
            else -> null
        }
    }

    private fun getIntFieldIfExists(instance: Any?, fieldName: String): Int? {
        return getFieldValue(instance, fieldName).asIntOrNull()
    }
}
