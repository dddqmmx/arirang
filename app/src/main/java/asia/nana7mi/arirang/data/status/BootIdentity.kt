package asia.nana7mi.arirang.data.status

/**
 * The per-boot identity a status document carries, computed the same way on
 * every side.
 *
 * `/proc/sys/kernel/random/boot_id` is the kernel's own answer and is preferred,
 * but some OEM policies deny it to `untrusted_app`. The fallback derives the
 * boot instant from the two clocks the process already has -- wall clock minus
 * elapsed-since-boot, floored to the minute -- which every process on the device
 * computes identically without a privileged read. `source` records which
 * derivation was used, so a reader never compares two different kinds.
 */
object BootIdentity {

    private const val BOOT_ID_PATH = "/proc/sys/kernel/random/boot_id"

    private val identity by lazy { compute() }
    val current: String get() = identity.first
    val source: String get() = identity.second

    private fun compute(): Pair<String, String> {
        val kernel = readKernelBootId()
        if (kernel != null) return kernel to "boot_id"
        val bootMs = System.currentTimeMillis() - android.os.SystemClock.elapsedRealtime()
        return "clock-${bootMs.coerceAtLeast(0L) / 60_000L}" to "clock"
    }

    private fun readKernelBootId(): String? = runCatching {
        val id = java.io.File(BOOT_ID_PATH).readText().trim()
        if (id.isNotEmpty() && id.all { it.isLetterOrDigit() || it in "-._" }) id else null
    }.getOrNull()
}
