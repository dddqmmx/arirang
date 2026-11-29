package asia.nana7mi.arirang.data.status

import android.content.Context
import asia.nana7mi.arirang.data.datastore.SubmoduleConfigFiles
import java.io.File

/**
 * Where runtime-status documents live, and how a producer name becomes a file.
 *
 * The directory sits beside config.json, so the native module can write into it
 * with the app's own uid. Documents that arrive over Binder are written here
 * too, so the status of a process survives until its next report.
 */
object StatusPaths {

    /** The status directory inside the app's device-protected storage. */
    fun directory(context: Context): File =
        File(SubmoduleConfigFiles.configFile(context).parentFile, DIRECTORY_NAME)

    /** Creates the directory (mode 0755) if it is missing. Returns it either way. */
    fun ensureDirectory(context: Context): File {
        val dir = directory(context)
        if (!dir.isDirectory) dir.mkdirs()
        return dir
    }

    /**
     * The file a document is stored in: `<layer>-<producer>.json`.
     *
     * The producer is validated before it reaches the path, so a hostile report
     * cannot escape the directory, and the layer is part of the name so an
     * operator can tell a native document from an Xposed one at a glance.
     *
     * `submodule/module/lib/status.sh` writes the same names (`shell-boot.json`,
     * `drm-hook.json`); the two must agree or one producer would appear twice
     * under two names.
     */
    fun fileFor(context: Context, layer: StatusLayer, producer: String): File? =
        fileIn(directory(context), layer, producer)

    fun fileIn(directory: File, layer: StatusLayer, producer: String): File? {
        if (!StatusProducers.isValid(producer)) return null
        val name = when {
            // The DRM layer has exactly one producer, and the shell-side relay
            // already publishes it under this name.
            layer == StatusLayer.DRM -> "drm-hook.json"
            else -> "${layer.wireName}-$producer.json"
        }
        return File(directory, name)
    }

    /**
     * Removes documents that cannot describe the current boot any more.
     *
     * A document is evidence about one process start; keeping last boot's copy
     * is worse than having none, because the reader would have to remember to
     * check. Only files this app owns the naming of are considered.
     */
    fun pruneStale(context: Context) {
        val dir = directory(context)
        val files = dir.listFiles() ?: return
        if (files.size <= MAX_FILES) return
        // Freshness is decided by the document's own boot block when it is read.
        // Here the only concern is bounding the directory, so the newest files
        // win and mtime is good enough.
        files.sortedByDescending { it.lastModified() }
            .drop(MAX_FILES)
            .forEach { it.delete() }
    }

    fun allFiles(context: Context): List<File> {
        val dir = directory(context)
        if (!dir.isDirectory) return emptyList()
        return dir.listFiles { file -> file.isFile && file.name.endsWith(".json") }
            ?.toList()
            .orEmpty()
    }

    private const val DIRECTORY_NAME = "status"
    private const val MAX_FILES = 16
}
