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

    /** True when this process already ran the one-shot forward. */
    private val done = HashSet<String>()

    /**
     * Registers a one-shot forward for [producer] on the next connection.
     *
     * Idempotent: repeated dispatches (a hot reload) do not queue more work.
     */
    fun register(producer: String) {
        synchronized(forwarded) {
            if (!forwarded.add(producer)) return
        }
        if (done.contains(producer)) return
        ArirangClient.addConnectionListener {
            if (done.contains(producer)) return@addConnectionListener
            done += producer
            forward(producer)
        }
    }

    private fun forward(producer: String) {
        val file = File(File(SPOOL_ROOT, producer), "status.json")
        if (!file.isFile) return
        val document = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return
        if (RuntimeStatusDocument.decode(document) == null) {
            HookLog.w(HookLog.Module.CORE, "native status document for $producer is unreadable")
            return
        }
        ArirangClient.reportRuntimeStatus(producer, document)
    }
}
