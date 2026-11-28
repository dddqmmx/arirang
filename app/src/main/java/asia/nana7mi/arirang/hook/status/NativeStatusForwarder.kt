package asia.nana7mi.arirang.hook.status

import asia.nana7mi.arirang.data.status.RuntimeStatusDocument
import asia.nana7mi.arirang.hook.ipc.ArirangClient
import asia.nana7mi.arirang.hook.xposed.HookLog
import java.io.File

/**
 * Carries the native module's own report out of a privileged process.
 *
 * `system_server` and the phone process cannot write the manager app's private
 * directory -- the app's data dir is owned by the app and its SELinux level is
 * not dominated by theirs -- so the native module leaves its document in a
 * root-owned spool instead. This reads that one file, once, after the Binder
 * connection is up, and forwards it to the app unchanged.
 *
 * Only these two processes forward: they are the ones that already hold a
 * connection. A spool file that is absent or not yet written is not retried --
 * the shell relay picks it up on the next boot, and a retry loop would turn a
 * missing file into periodic work in a framework process.
 */
object NativeStatusForwarder {

    private const val SPOOL_ROOT = "/dev/.arirang-status"

    /** The producers whose spool documents this process forwards. */
    private val forwarded = HashSet<String>()

    private val executor = java.util.concurrent.Executors.newSingleThreadExecutor { task ->
        Thread(task, "ArirangNativeStatusForward").apply { isDaemon = true }
    }

    /** Reads the spool on an existing connection, including after reconnection. Never binds. */
    fun register(producer: String) {
        synchronized(forwarded) { if (!forwarded.add(producer)) return }
        ArirangClient.addConnectionListener { executor.execute { forward(producer) } }
    }

    private fun forward(producer: String) {
        val file = File(File(SPOOL_ROOT, producer), "status.json")
        if (!file.isFile) return
        val document = runCatching { file.inputStream().use { it.readNBytes(RuntimeStatusDocument.MAX_DOCUMENT_BYTES + 1).toString(Charsets.UTF_8) } }.getOrNull() ?: return
        if (RuntimeStatusDocument.decode(document) == null) {
            HookLog.w(HookLog.Module.CORE, "native status document for $producer is unreadable")
            return
        }
        ArirangClient.reportRuntimeStatus(producer, document)
    }
}
