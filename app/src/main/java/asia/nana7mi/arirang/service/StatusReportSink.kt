package asia.nana7mi.arirang.service

import android.content.Context
import android.util.Log
import asia.nana7mi.arirang.data.status.AtomicDocumentWrite
import asia.nana7mi.arirang.data.status.RuntimeStatusDocument
import asia.nana7mi.arirang.data.status.StatusLayer
import asia.nana7mi.arirang.data.status.StatusPaths
import asia.nana7mi.arirang.data.status.StatusProducers
import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/**
 * Persists the runtime-status documents that hook processes report over Binder.
 *
 * Two rules, both about not becoming a liability:
 *
 *  - nothing is written on the binder thread. A hook process calls this
 *    fire-and-forget, and the manager app has ~15 binder threads shared with
 *    clipboard decisions and config reads; a filesystem write there would let a
 *    slow disk stall them.
 *  - only the latest document per producer is kept. These are snapshots, not a
 *    log, so a burst of reports from one process collapses to one write.
 */
class StatusReportSink internal constructor(
    private val fileResolver: (StatusLayer, String) -> File?,
    private val executor: Executor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "ArirangStatusSink").apply { isDaemon = true }
    }
) {
    constructor(context: Context) : this(
        fileResolver = { layer, producer -> StatusPaths.fileFor(context, layer, producer) }
    )

    /** The document most recently accepted for each producer, awaiting a write. */
    private val pending = HashMap<String, String>()

    /**
     * Accepts a document from `producer`.
     *
     * Returns whether it was accepted; a rejected document is dropped silently
     * by the caller. Validation here is the second of two gates: the caller's
     * UID has already been checked, and this one checks that the payload is a
     * document this build understands before it reaches the filesystem.
     */
    fun submit(producer: String, document: String): Boolean {
        if (!StatusProducers.isValid(producer)) return false
        if (document.toByteArray(Charsets.UTF_8).size > RuntimeStatusDocument.MAX_DOCUMENT_BYTES) {
            return false
        }
        val report = RuntimeStatusDocument.decode(document) ?: return false
        if (report.producer != producer) return false

        val key = "${report.layer.wireName}:$producer"
        synchronized(pending) { pending[key] = document }
        executor.execute { drain(key) }
        return true
    }

    private fun drain(key: String) {
        val document = synchronized(pending) { pending.remove(key) } ?: return
        val report = RuntimeStatusDocument.decode(document) ?: return
        val file = fileResolver(report.layer, report.producer) ?: return
        if (!AtomicDocumentWrite.write(file, document)) {
            Log.w(TAG, "could not persist the ${report.producer} status document")
        }
    }

    companion object {
        private const val TAG = "ArirangStatusSink"

        /** The layer a report is filed under, for callers that need the file name. */
        fun fileFor(context: Context, layer: StatusLayer, producer: String) =
            StatusPaths.fileFor(context, layer, producer)
    }
}
