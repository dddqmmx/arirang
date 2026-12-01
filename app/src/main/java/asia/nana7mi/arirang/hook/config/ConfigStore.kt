package asia.nana7mi.arirang.hook.config

import android.os.SystemClock
import asia.nana7mi.arirang.data.config.ConfigIds
import asia.nana7mi.arirang.data.status.StatusConfigInfo
import asia.nana7mi.arirang.hook.xposed.HookLog
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

internal data class ConfigCacheStatus(
    val source: String,
    val error: String,
    val version: Long?
)

/**
 * The current value of one config, for this process.
 *
 * This is the whole interface a feature needs: read [current], and ask for a [field] of a config
 * it does not own. Which sources exist, in what order they win, how often to look, whether the
 * value is readable before the service is bound, and how to avoid re-entering a decode are all
 * behind it.
 *
 * [current] returns the last decoded value and never blocks and never throws: a refresh happens
 * on the store's own thread, and a config that cannot be read answers with the spec's fallback.
 * The cost of a call is a volatile read plus a clock comparison; a source is read at most once per
 * `refreshIntervalMs` per process.
 */
internal interface ConfigStore<T> {

    val id: String

    /** The current value. [force] asks for a refresh without waiting for it. */
    fun current(force: Boolean = false): T

    /** Schedules a refresh now. Never blocks, never throws. */
    fun refresh()

    /** Bumped whenever the decoded value changes, so a caller can invalidate its own cache. */
    fun version(): Long

    /** The freshest value of a field of this config. Never throws. */
    fun <V> field(field: ConfigField<T, V>): V
}

/**
 * Registry of the one [ConfigCache] per config id.
 *
 * Only the *reads* are shared, not the decoded value: one config can have more than one consumer
 * that wants a different projection of it — the unique-identifier config is read by the GMS
 * module for its advertising ID and by the SIM module for its per-slot IMEI — and each of those
 * declares its own spec and its own decoded type. They must share the source reads, because two
 * readers in one process with independent refresh clocks are free to act on two different values
 * of one config, which is exactly what used to happen. They must not share the decoded value,
 * because they do not decode the same thing.
 */
internal object Configs {

    private val caches = ConcurrentHashMap<String, ConfigCache>()

    @Volatile
    private var statusListener: ((String) -> Unit)? = null

    fun setStatusListener(listener: (String) -> Unit) {
        statusListener = listener
    }

    internal fun notifyStatusChanged(configId: String) {
        statusListener?.invoke(configId)
    }

    fun cacheFor(spec: ConfigSpec<*>): ConfigCache {
        caches[spec.id]?.let { return it }
        val created = ConfigCache(spec.id, spec)
        caches.putIfAbsent(spec.id, created)?.let { return it }
        // Warmed outside the map: a decode can reach another spec's cache (the SIM projection
        // reads the unique-identifier config), and computeIfAbsent must not update a mapping
        // from inside its own mapping function.
        created.warm()
        return created
    }

    fun refreshAll() {
        caches.values.forEach { cache ->
            runCatching { cache.candidates(force = true) }
        }
    }

    fun buildConfigInfo(featureIds: Collection<String>): StatusConfigInfo =
        buildConfigInfo(featureIds.distinct().associateWith { caches[it]?.diagnosticStatus() })

    internal fun buildConfigInfo(statuses: Map<String, ConfigCacheStatus?>): StatusConfigInfo {
        val observed = statuses.values.filterNotNull()
        if (observed.isEmpty()) {
            return StatusConfigInfo(
                source = "unknown",
                error = "unknown",
                documentVersion = 0L,
                sections = emptyMap()
            )
        }
        val sources = observed.map { it.source }.filter { it != "none" && it != "unknown" }.distinct()
        val source = when (sources.size) {
            0 -> if (observed.any { it.source == "none" }) "none" else "unknown"
            1 -> sources[0]
            else -> "mixed"
        }
        val hasSuccess = observed.any { it.error == "none" }
        val readError = observed.firstOrNull { it.error == "read-error" }?.error
        val error = when {
            readError != null -> readError
            hasSuccess -> "none"
            else -> observed.firstOrNull { it.error != "none" }?.error ?: "none"
        }
        val sections = buildMap {
            statuses.forEach { (featureId, status) ->
                if (status != null && status.error == "none" && status.version != null) {
                    put(sectionName(featureId), status.version)
                }
            }
        }
        return StatusConfigInfo(
            source = source,
            error = error,
            documentVersion = sections.values.maxOrNull() ?: 0L,
            sections = sections
        )
    }

    internal fun sectionName(feature: String): String = when (feature) {
        ConfigIds.DEVICE_INFO -> "deviceInfo"
        ConfigIds.UNIQUE_IDENTIFIER -> "uniqueIdentifier"
        ConfigIds.PACKAGE_LIST -> "packageList"
        ConfigIds.VPN_STATUS -> "vpnStatus"
        ConfigIds.SYSTEM_SETTING -> "systemSetting"
        else -> feature
    }
}

/**
 * The freshest values of one config, read from its sources on a cadence and cached.
 *
 * Owns everything that is per *config* rather than per consumer: the source list, the
 * arbitration, the refresh clock, and the guard that keeps a decode from re-entering itself.
 */
internal class ConfigCache(
    private val id: String,
    private val spec: ConfigSpec<*>,
) {

    /** The candidates in arbitration order; the first the decoder accepts is the value. */
    @Volatile
    private var ordered: List<ConfigValues> = emptyList()

    @Volatile
    private var lastError: String = "not-loaded"

    @Volatile
    private var lastPublishedStatus: ConfigCacheStatus? = null

    fun diagnosticStatus(): ConfigCacheStatus {
        val top = ordered.firstOrNull()
        return if (top != null) {
            val source = when {
                top.sourceId.startsWith("snapshot:") -> "service-snapshot"
                top.sourceId.startsWith("prefs:") -> "remote-prefs"
                top.sourceId.startsWith("property:") -> "system-property"
                else -> "unknown"
            }
            ConfigCacheStatus(source = source, error = "none", version = top.explicitVersion())
        } else {
            ConfigCacheStatus(source = "none", error = lastError, version = null)
        }
    }

    /**
     * When [ordered] was last read, relative to the uptime clock.
     *
     * Negative by one interval so the first [candidates] call schedules a read: comparing against
     * `Long.MIN_VALUE` would overflow to a negative difference and the refresh would never be due.
     */
    @Volatile
    private var checkedAt: Long = -spec.refreshIntervalMs

    private val refreshing = AtomicBoolean(false)
    private val inlineLock = Any()

    /**
     * The candidates to decode, freshest first, reading again when [force] or when the spec's
     * cadence says a read is due.
     *
     * One entry point rather than a read plus a separate invalidate, so a forced read cannot be
     * performed twice. Returns the last known candidates when a read is not due or cannot run, so
     * a caller never waits for one.
     */
    fun candidates(force: Boolean): List<ConfigValues> {
        if (LOADING.get().contains(id)) return cached()

        if (spec.readInline) {
            synchronized(inlineLock) {
                if (force || due()) {
                    reload(force)
                    checkedAt = SystemClock.uptimeMillis()
                }
            }
            return cached()
        }

        if (force || due()) schedule(force)
        return cached()
    }

    private fun due(): Boolean =
        SystemClock.uptimeMillis() - checkedAt >= spec.refreshIntervalMs

    /**
     * The read that lets a fresh process answer with real config rather than the fallback.
     *
     * Synchronous and once per config: it happens as the spec is installed, which is when the
     * feature's module object is constructed — the same point the per-store readers used to do
     * their initial read, so the first remote-prefs access has not moved. The asynchronous path
     * is no use here, because the value has to be there before the first hook runs.
     */
    fun warm() {
        reload(force = false)
        checkedAt = SystemClock.uptimeMillis()
    }

    private fun cached(): List<ConfigValues> = ordered

    private fun schedule(force: Boolean) {
        if (!refreshing.compareAndSet(false, true)) return
        REFRESH_EXECUTOR.execute {
            try {
                reload(force)
            } finally {
                checkedAt = SystemClock.uptimeMillis()
                refreshing.set(false)
            }
        }
    }

    /**
     * Reads every source and keeps the candidates in the order the arbitration puts them.
     *
     * The arbitration orders candidates rather than picking one, because whether a candidate is
     * usable is decided by the *decoder* — so a source that answers but cannot be decoded falls
     * through to the next one instead of blanking the config, which is what the old
     * `snapshot ?: stored` chain did and never said.
     */
    private fun reload(force: Boolean) {
        if (!LOADING.get().add(id)) return
        try {
            var hadFailure = false
            val candidates = spec.sources.mapNotNull { source ->
                runCatching {
                    source.read(force)
                        ?.canonicalised(spec.canonicalKeys)
                        ?.withSource(source.id)
                }
                    .onFailure { failure ->
                        hadFailure = true
                        // Logging reads the hook-log config, and this may be that config's own
                        // first read: a spec warms while its object is still being initialised,
                        // so a re-entrant read finds a null INSTANCE and throws. A dropped log
                        // line is the right failure mode; a broken initialiser is not.
                        runCatching {
                            HookLog.d(
                                spec.logModule,
                                "config $id: source ${source.id} failed: ${failure.message}"
                            )
                        }
                    }
                    .getOrNull()
            }
            val next = spec.arbitration.order(candidates)
            if (next.isNotEmpty()) {
                ordered = next
                lastError = "none"
            } else {
                lastError = if (hadFailure) "read-error" else "unavailable"
            }
            val currentStatus = diagnosticStatus()
            if (currentStatus != lastPublishedStatus) {
                lastPublishedStatus = currentStatus
                Configs.notifyStatusChanged(id)
            }
        } finally {
            LOADING.get().remove(id)
        }
    }

    companion object {
        /** One thread for every config, as the single per-store executor used to be. */
        private val REFRESH_EXECUTOR = Executors.newSingleThreadExecutor { task ->
            Thread(task, "ArirangConfigRefresh").apply { isDaemon = true }
        }

        /** Config ids being read on this thread, so a read cannot re-enter its own config. */
        private val LOADING: ThreadLocal<MutableSet<String>> = ThreadLocal.withInitial { mutableSetOf() }

        fun isReading(id: String): Boolean = LOADING.get().contains(id)
    }
}

internal class ConfigStoreImpl<T>(private val spec: ConfigSpec<T>) : ConfigStore<T> {

    private val cache = Configs.cacheFor(spec)

    override val id: String = spec.id

    @Volatile
    private var cached: T = spec.fallback

    @Volatile
    private var generation: Long = 0

    /**
     * The candidate list [cached] was decoded from.
     *
     * The cache hands back the same list instance until it re-reads its sources, so comparing
     * identity makes a decoder that parses JSON — the package list's templates and rules, the
     * SIM profiles — run once per refresh instead of once per hooked call.
     */
    @Volatile
    private var decodedFrom: List<ConfigValues>? = null

    /**
     * The candidate [cached] was decoded from. A decoder may reject the first candidate the
     * arbitration offers and settle on a later one, so a [field] read has to come from the
     * same values, not from whatever the arbitration listed first.
     */
    @Volatile
    private var accepted: ConfigValues? = null

    /** Decodes once at install, so a process answers with real config before its first hook. */
    fun warm() {
        decodeOnce(cache.candidates(force = false))
    }

    override fun current(force: Boolean): T {
        // A decode that reaches this config again gets the last value instead of re-entering.
        if (ConfigCache.isReading(spec.id)) return cached
        decodeOnce(cache.candidates(force))
        return cached
    }

    override fun refresh() {
        cache.candidates(force = true)
    }

    override fun version(): Long = generation

    override fun <V> field(field: ConfigField<T, V>): V {
        val values = accepted
            ?: cache.candidates(force = false).firstOrNull()
            ?: return field.default
        return field.read(values) ?: field.default
    }

    /**
     * Decodes the first candidate this spec's decoder accepts, leaving the value unchanged when
     * none is acceptable — a failed refresh must not blank a config that was already known.
     */
    private fun decodeOnce(candidates: List<ConfigValues>) {
        if (candidates === decodedFrom) return
        for (candidate in candidates) {
            val decoded = runCatching { spec.decode(candidate) }.getOrNull() ?: continue
            if (decoded != cached) {
                cached = decoded
                generation++
            }
            accepted = candidate
            decodedFrom = candidates
            return
        }
        decodedFrom = candidates
    }
}
