package asia.nana7mi.arirang.data.status

import java.io.File
import java.io.FileOutputStream

/**
 * Writes a status document atomically.
 *
 * The reader is the UI, which may be looking at the directory while a producer's
 * report lands; a half-written JSON file would surface as an "unreadable
 * document". Temp file + rename gives the reader either the old document or the
 * new one, and never a torn mix. Mirrors `status::write_document` on the native
 * side and `SubmoduleConfigFiles.writeConfigFile` on the app side, both of which
 * do the same thing for the same reason.
 */
internal object AtomicDocumentWrite {

    fun write(file: File, contents: String): Boolean = runCatching {
        file.parentFile?.mkdirs()
        val temporary = File.createTempFile(".${file.name}.", ".tmp", file.parentFile)
        try {
            FileOutputStream(temporary).use { output ->
                output.write(contents.toByteArray(Charsets.UTF_8))
                output.fd.sync()
            }
            check(temporary.renameTo(file)) { "rename failed for ${file.name}" }
        } finally {
            if (temporary.exists()) temporary.delete()
        }
        // World-readable is deliberate: the documents are read by a root relay
        // and by other system processes in the relay path, and SELinux (not DAC)
        // is what keeps them private. The app's own files are already 0664.
        file.setReadable(true, false)
        file.setWritable(true, true)
        true
    }.getOrDefault(false)
}
