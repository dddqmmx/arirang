package asia.nana7mi.arirang.hook.status

import asia.nana7mi.arirang.BuildConfig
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

    /** The last document sent per producer, so an unchanged result is not re-sent. */
    private val lastSent = HashMap<String, String>()

    /** Producers whose local writer has been registered with [Targets]. */
    private val localWriters = HashSet<String>()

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
        // A `Targets` retry that succeeds later re-runs this with its own
        // counters folded in; registering once is enough.
        HookStatusRecorder.setLateInstallListener { moduleName ->
            republishLate(moduleName)
        }
        send(producer, pkgParam, installs)
    }

    /**
     * Republishes after a retried install recorded something.
     *
     * The retry happens in a framework callback, outside this process's
     * `dispatch`; its counters come from [HookStatusRecorder.drainLate]. A
     * successful retry turns a "failed" row into "working", which is exactly the
     * change the user needs to see, so it cannot wait for the next cold start.
     */
    private fun republishLate(moduleName: String) {
        val context = lastContext ?: return
        val late = HookStatusRecorder.drainLate()[moduleName] ?: return
        val producer = StatusProducers.producerFor(
            context.pkgParam.packageName,
            context.pkgParam.processName
        ) ?: return
        val merged = context.installs.mapValues { (module, install) ->
            if (module.javaClass.simpleName == moduleName) {
                install.also { it.merge(late) }
            } else {
                install
            }
        }
        send(producer, context.pkgParam, merged)
    }

    private fun send(
        producer: String,
        pkgParam: HookPackageParam,
        installs: Map<HookModule, HookStatusRecorder.Install>
    ) {
        // Reporting is the user's choice: it costs a Binder call per cold start
        // in system processes the app does not otherwise talk to. The manager
        // app's own process always reports, because it writes its own file.
        // Nothing in this build reads the documents back yet, so the opt-in only
        // gates the privileged processes' Binder traffic.
        if (pkgParam.packageName != BuildConfig.APPLICATION_ID && !reportingEnabled()) return
        val document = buildDocument(producer, pkgParam, installs) ?: return

        synchronized(lastSent) {
            if (lastSent[producer] == document) return
            lastSent[producer] = document
        }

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
     * Whether a privileged process should report at all.
     *
     * True once the user has opened the status page. The flag lives in the
     * global prefs, which every injected process can read through libxposed's
     * remote preferences, so this needs no Binder call of its own.
     *
     * The page that set it has since been removed, so in practice this stays
     * false and only the manager app's own report is written. Keeping the gate
     * means the producers stay silent until something asks them to report.
     */
    private fun reportingEnabled(): Boolean = runCatching {
        val prefs = asia.nana7mi.arirang.hook.config.xSharedPreferences(
            asia.nana7mi.arirang.data.datastore.GlobalConfigPrefs.PREFS_NAME
        )
        prefs.getBoolean(
            asia.nana7mi.arirang.data.datastore.GlobalConfigPrefs.KEY_STATUS_REQUESTED,
            false
        )
    }.getOrDefault(false)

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
        synchronized(localWriters) {
            if (!localWriters.add(producer)) return
        }
        Targets.onApplicationContext { context ->
            executor.execute {
                val file = StatusPaths.fileFor(context, StatusLayer.XPOSED, producer)
                    ?: return@execute
                if (!AtomicDocumentWrite.write(file, document)) {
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
