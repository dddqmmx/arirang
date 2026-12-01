package asia.nana7mi.arirang.hook.status

import asia.nana7mi.arirang.BuildConfig
import asia.nana7mi.arirang.data.status.BootIdentity
import asia.nana7mi.arirang.data.status.AtomicDocumentWrite
import asia.nana7mi.arirang.data.status.ComponentStatus
import asia.nana7mi.arirang.data.status.StatusComponents
import asia.nana7mi.arirang.data.status.StatusConfigInfo
import asia.nana7mi.arirang.data.status.StatusLayer
import asia.nana7mi.arirang.data.status.StatusPaths
import asia.nana7mi.arirang.hook.api.HookModule
import asia.nana7mi.arirang.hook.api.HookPackageParam
import asia.nana7mi.arirang.hook.config.Configs
import asia.nana7mi.arirang.hook.ipc.ArirangClient
import asia.nana7mi.arirang.hook.target.Targets
import asia.nana7mi.arirang.hook.xposed.HookLog
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Publishes one process's hook-install results.
 *
 * Runs after [asia.nana7mi.arirang.hook.api.HookRegistry.dispatch] has finished,
 * never inside a hook callback, and always on a single daemon thread: the
 * document is small but it must not be built or sent on the framework's thread.
 *
 * Where the document goes depends on the process:
 *
 *  - the manager app itself writes it into its own private directory (it is the
 *    app, so no privilege is involved);
 *  - system_server and the phone process send it over the Binder connection they
 *    already hold. No bind is attempted here: the process may not have a
 *    connection yet, and a status report is never worth blocking a framework
 *    callback to create one.
 */
object StatusReporter {

    private val executor = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "ArirangStatusReport").apply { isDaemon = true }
    }

    /** Producers whose local writer has been registered with [Targets]. */
    private val localWriters = HashSet<String>()
    private val latestLocal = java.util.concurrent.ConcurrentHashMap<String, String>()
    private var connectionRegistered = false
    private var lateListenerRegistered = false
    private var configListenerRegistered = false

    /**
     * Accumulated hook-install state per producer.
     *
     * One host process can receive multiple [HookRegistry.dispatch] calls as
     * packages sharing that process load (for example `android`,
     * `com.android.providers.settings`, and `com.android.location.fused` all
     * execute inside `system_server`). Keeping a per-producer map ensures later
     * dispatches merge into the existing snapshot rather than overwriting the
     * earlier modules' status rows.
     */
    private val producers = LinkedHashMap<String, ProducerState>()

    private class ProducerState(
        val producer: String,
        val isLocalApp: Boolean,
        var processName: String,
        val installs: LinkedHashMap<Class<out HookModule>, Pair<HookModule, HookStatusRecorder.Install>> = LinkedHashMap()
    ) {
        fun snapshot(): ProducerSnapshot = ProducerSnapshot(
            producer = producer,
            isLocalApp = isLocalApp,
            processName = processName,
            installs = installs.values.associate { (module, install) -> module to install.copy() }
        )
    }

    private data class ProducerSnapshot(
        val producer: String,
        val isLocalApp: Boolean,
        val processName: String,
        val installs: Map<HookModule, HookStatusRecorder.Install>
    )

    fun publish(
        pkgParam: HookPackageParam,
        installs: Map<HookModule, HookStatusRecorder.Install>
    ) {
        if (installs.isEmpty()) return
        val producer = StatusProducers.producerFor(pkgParam.packageName, pkgParam.processName)
            ?: return
        val isLocalApp = pkgParam.packageName == BuildConfig.APPLICATION_ID

        val snapshot = synchronized(producers) {
            val state = producers.getOrPut(producer) {
                ProducerState(
                    producer = producer,
                    isLocalApp = isLocalApp,
                    processName = pkgParam.processName
                )
            }
            if (pkgParam.processName.isNotEmpty()) {
                state.processName = pkgParam.processName
            }
            mergeInstalls(state.installs, installs)
            if (!isLocalApp && !connectionRegistered) {
                connectionRegistered = true
                ArirangClient.addConnectionListener {
                    executor.execute {
                        Configs.refreshAll()
                        republishRemoteProducers()
                    }
                    executor.schedule(
                        {
                            Configs.refreshAll()
                            republishRemoteProducers()
                        },
                        500L,
                        TimeUnit.MILLISECONDS
                    )
                }
            }
            if (!lateListenerRegistered) {
                lateListenerRegistered = true
                HookStatusRecorder.setLateInstallListener { _ ->
                    republishLate()
                }
            }
            if (!configListenerRegistered) {
                configListenerRegistered = true
                Configs.setStatusListener { configId ->
                    republishForConfig(configId)
                }
            }
            state.snapshot()
        }
        executor.execute { sendSnapshot(snapshot) }
    }

    /**
     * Republishes after a retried install recorded counters or cleared a
     * temporary degrade reason.
     */
    private fun republishLate() {
        executor.execute {
            val late = HookStatusRecorder.drainLate()
            val cleared = HookStatusRecorder.drainClearedDegrades()
            if (late.isEmpty() && cleared.isEmpty()) return@execute

            val updatedSnapshots = synchronized(producers) {
                producers.values.mapNotNull { state ->
                    var changed = false
                    state.installs.values.forEach { (module, install) ->
                        val name = module.javaClass.simpleName
                        late[name]?.let {
                            install.merge(it)
                            changed = true
                        }
                        cleared[name]?.forEach { reason ->
                            if (install.clearDegrade(reason)) changed = true
                        }
                    }
                    if (changed) state.snapshot() else null
                }
            }
            updatedSnapshots.forEach(::sendSnapshot)
        }
    }

    private fun republishForConfig(configId: String) {
        executor.execute {
            val snapshots = synchronized(producers) {
                producers.values.mapNotNull { state ->
                    val matches = state.installs.values.any { (module, _) ->
                        StatusProducers.featureFor(module) == configId
                    }
                    if (matches) state.snapshot() else null
                }
            }
            snapshots.forEach(::sendSnapshot)
        }
    }

    private fun republishRemoteProducers() {
        val snapshots = synchronized(producers) {
            producers.values.filterNot { it.isLocalApp }.map { it.snapshot() }
        }
        snapshots.forEach(::sendSnapshot)
    }

    private fun sendSnapshot(snapshot: ProducerSnapshot) {
        // Uses only a connection the host already owns; never binds for diagnostics.
        val document = buildDocument(snapshot.producer, snapshot.processName, snapshot.installs) ?: return

        if (snapshot.isLocalApp) {
            writeLocal(snapshot.producer, document)
        } else {
            ArirangClient.reportRuntimeStatus(snapshot.producer, document)
        }

        // The same process may also have a native document waiting in the
        // spool. Registering here means the forward is attempted on the
        // connection this report just proved exists, not speculatively.
        NativeStatusForwarder.register(snapshot.producer)
    }

    /**
     * Writes the manager app's own report straight into its status directory.
     *
     * The app's own process is the one place that needs no Binder and no policy
     * change: it writes its own files as itself. The write is deferred to the
     * Application's `onCreate`: `onPackageReady` runs before there is a Context,
     * and a registration that arrives after `onCreate` is served immediately by
     * [asia.nana7mi.arirang.hook.target.Targets], so neither ordering is missed.
     */
    private fun writeLocal(producer: String, document: String) {
        // Registered once per producer: `Targets` runs each install exactly once,
        // but a re-dispatch (a hot reload) would register a second one.
        latestLocal[producer] = document
        synchronized(localWriters) {
            if (!localWriters.add(producer)) {
                Targets.onApplicationContext { context ->
                    executor.execute {
                        StatusPaths.fileFor(context, StatusLayer.XPOSED, producer)?.let {
                            AtomicDocumentWrite.write(it, latestLocal[producer] ?: document)
                        }
                    }
                }
                return
            }
        }
        Targets.onApplicationContext { context ->
            executor.execute {
                val file = StatusPaths.fileFor(context, StatusLayer.XPOSED, producer)
                    ?: return@execute
                if (!AtomicDocumentWrite.write(file, latestLocal[producer] ?: document)) {
                    HookLog.w(HookLog.Module.CORE, "could not write the xposed status document")
                }
            }
        }
    }

    internal fun mergeInstalls(
        target: MutableMap<Class<out HookModule>, Pair<HookModule, HookStatusRecorder.Install>>,
        incoming: Map<HookModule, HookStatusRecorder.Install>
    ) {
        incoming.forEach { (module, install) ->
            val key = module.javaClass
            val existing = target[key]
            if (existing == null) {
                target[key] = module to install.copy()
            } else {
                val acc = existing.second
                val isNoOpDispatch = install.hooksInstalled == 0 &&
                    install.classesMissed == 0 &&
                    install.methodsMissed == 0 &&
                    install.failures == 0 &&
                    install.degraded.isEmpty() &&
                    !install.skipped
                if (!isNoOpDispatch) {
                    acc.merge(install)
                }
            }
        }
    }

    internal fun buildComponents(
        installs: Map<HookModule, HookStatusRecorder.Install>
    ): List<ComponentStatus> {
        val grouped = LinkedHashMap<Pair<String, String>, HookStatusRecorder.Install>()
        installs.forEach { (module, install) ->
            val feature = StatusProducers.featureFor(module) ?: return@forEach
            val component = StatusProducers.componentFor(module) ?: return@forEach
            if (!StatusComponents.isKnown(feature, component)) return@forEach
            val key = feature to component
            val acc = grouped[key]
            if (acc == null) {
                grouped[key] = install.copy()
            } else {
                acc.merge(install)
            }
        }
        return grouped.map { (key, install) ->
            ComponentStatus(
                feature = key.first,
                component = key.second,
                state = HookStatusRecorder.stateOf(install),
                detail = HookStatusRecorder.detailOf(install)
            )
        }
    }

    internal fun buildDocument(
        producer: String,
        processName: String,
        installs: Map<HookModule, HookStatusRecorder.Install>,
        configInfo: StatusConfigInfo? = null,
        pid: Int = android.os.Process.myPid(),
        uid: Int = android.os.Process.myUid(),
        generatedAt: Long = System.currentTimeMillis()
    ): String? = runCatching {
        val components = buildComponents(installs)
        if (components.isEmpty()) return@runCatching null

        val resolvedConfig = configInfo ?: Configs.buildConfigInfo(components.map { it.feature })
        val configJson = JSONObject()
            .put("source", resolvedConfig.source)
            .put("error", resolvedConfig.error)
            .put("documentVersion", resolvedConfig.documentVersion)
        if (resolvedConfig.sections.isNotEmpty()) {
            val sectionsJson = JSONObject()
            resolvedConfig.sections.forEach { (section, version) ->
                sectionsJson.put(section, version)
            }
            configJson.put("sections", sectionsJson)
        }

        val root = JSONObject()
            .put("schema", 1)
            .put("layer", "xposed")
            .put("producer", producer)
            .put(
                "boot",
                JSONObject()
                    .put("id", BootIdentity.current)
                    .put("source", BootIdentity.source)
            )
            .put(
                "process",
                JSONObject()
                    .put("pid", pid)
                    .put("uid", uid)
                    .put("name", processName)
                    .put("role", producer)
            )
            .put("moduleVersion", BuildConfig.VERSION_NAME)
            .put("generatedAt", generatedAt)
            .put("config", configJson)
        val array = org.json.JSONArray()
        components.forEach { component ->
            array.put(
                JSONObject()
                    .put("feature", component.feature)
                    .put("component", component.component)
                    .put("state", component.state.wireName)
                    .apply { if (component.detail.isNotEmpty()) put("detail", component.detail) }
            )
        }
        root.put("components", array)
        root.toString()
    }.getOrNull()
}
