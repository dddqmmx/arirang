package asia.nana7mi.arirang.hook.status

import asia.nana7mi.arirang.BuildConfig
import asia.nana7mi.arirang.data.status.BootIdentity
import asia.nana7mi.arirang.data.status.AtomicDocumentWrite
import asia.nana7mi.arirang.data.status.ComponentStatus
import asia.nana7mi.arirang.data.status.StatusComponents
import asia.nana7mi.arirang.data.status.StatusLayer
import asia.nana7mi.arirang.data.status.StatusPaths
import asia.nana7mi.arirang.hook.api.HookModule
import asia.nana7mi.arirang.hook.api.HookPackageParam
import asia.nana7mi.arirang.hook.ipc.ArirangClient
import asia.nana7mi.arirang.hook.target.Targets
import asia.nana7mi.arirang.hook.xposed.HookLog
import org.json.JSONObject
import java.util.concurrent.Executors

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

    private val executor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "ArirangStatusReport").apply { isDaemon = true }
    }

    /** Producers whose local writer has been registered with [Targets]. */
    private val localWriters = HashSet<String>()
    private val latestLocal = java.util.concurrent.ConcurrentHashMap<String, String>()
    private var connectionRegistered = false

    /** The installs this process published last, so a late retry can be folded in. */
    @Volatile
    private var lastContext: PublishContext? = null

    private data class PublishContext(
        val pkgParam: HookPackageParam,
        val installs: Map<HookModule, HookStatusRecorder.Install>
    )

    fun publish(
        pkgParam: HookPackageParam,
        installs: Map<HookModule, HookStatusRecorder.Install>
    ) {
        if (installs.isEmpty()) return
        val producer = StatusProducers.producerFor(pkgParam.packageName, pkgParam.processName)
            ?: return

        lastContext = PublishContext(pkgParam, installs)
        synchronized(localWriters) {
            if (pkgParam.packageName != BuildConfig.APPLICATION_ID && !connectionRegistered) {
                connectionRegistered = true
                ArirangClient.addConnectionListener {
                    executor.execute {
                        val context = lastContext ?: return@execute
                        send(producer, context.pkgParam, context.installs)
                    }
                }
            }
        }
        // A `Targets` retry that succeeds later re-runs this with its own
        // counters folded in; registering once is enough.
        HookStatusRecorder.setLateInstallListener { _ ->
            republishLate()
        }
        executor.execute { send(producer, pkgParam, installs) }
    }

    /**
     * Republishes after a retried install recorded something.
     *
     * The retry happens in a framework callback, outside this process's
     * `dispatch`; its counters come from [HookStatusRecorder.drainLate]. A
     * retry updates the counts immediately; missing or failed install attempts
     * remain visible rather than being silently erased.
     */
    private fun republishLate() {
        executor.execute {
            val context = lastContext ?: return@execute
            val late = HookStatusRecorder.drainLate()
            context.installs.forEach { (module, install) ->
                late[module.javaClass.simpleName]?.let(install::merge)
            }
            val producer = StatusProducers.producerFor(context.pkgParam.packageName, context.pkgParam.processName)
                ?: return@execute
            send(producer, context.pkgParam, context.installs)
        }
    }

    private fun send(
        producer: String,
        pkgParam: HookPackageParam,
        installs: Map<HookModule, HookStatusRecorder.Install>
    ) {
        // Uses only a connection the host already owns; never binds for diagnostics.
        val document = buildDocument(producer, pkgParam, installs) ?: return

        executor.execute {
            if (pkgParam.packageName == BuildConfig.APPLICATION_ID) {
                writeLocal(producer, document)
            } else {
                ArirangClient.reportRuntimeStatus(producer, document)
            }
        }

        // The same process may also have a native document waiting in the
        // spool. Registering here means the forward is attempted on the
        // connection this report just proved exists, not speculatively.
        NativeStatusForwarder.register(producer)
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

    private fun buildDocument(
        producer: String,
        pkgParam: HookPackageParam,
        installs: Map<HookModule, HookStatusRecorder.Install>
    ): String? = runCatching {
        val components = installs.mapNotNull { (module, install) ->
            val feature = StatusProducers.featureFor(module) ?: return@mapNotNull null
            val component = StatusProducers.componentFor(module) ?: return@mapNotNull null
            if (!StatusComponents.isKnown(feature, component)) return@mapNotNull null
            ComponentStatus(
                feature = feature,
                component = component,
                state = HookStatusRecorder.stateOf(install),
                detail = HookStatusRecorder.detailOf(install)
            )
        }
        if (components.isEmpty()) return@runCatching null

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
                    .put("pid", android.os.Process.myPid())
                    .put("uid", android.os.Process.myUid())
                    .put("name", pkgParam.processName)
                    .put("role", producer)
            )
            .put("moduleVersion", BuildConfig.VERSION_NAME)
            .put("generatedAt", System.currentTimeMillis())
            .put(
                "config",
                JSONObject()
                    .put("source", "remote-prefs")
                    .put("error", "none")
                    .put("documentVersion", 0L)
            )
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
