package asia.nana7mi.arirang.hook.status

import asia.nana7mi.arirang.data.status.StatusState
import asia.nana7mi.arirang.hook.api.HookModule

/**
 * Collects what one hook module managed to install, so the app can show it.
 *
 * The alternative -- a status call at each `findClassIfExists(...) ?: return`
 * site -- would mean touching dozens of call sites and would rot the next time
 * one is added. Instead the four funnels in
 * [asia.nana7mi.arirang.hook.xposed.HookBridge] count what they do, and a module
 * is scoped around its `onHook` so its counts are attributable.
 *
 * Every counter here is incremented on the **install** path only. Hook
 * callbacks are untouched: a status layer must not add work to code that runs on
 * every clipboard read or every sensor transaction.
 */
object HookStatusRecorder {

    /** What one module's install attempt did. */
    class Install {
        var hooksInstalled = 0
        var classesMissed = 0
        var methodsMissed = 0
        var failures = 0
        /** Reasons a module declared itself degraded, in the module's own words. */
        val degraded = mutableListOf<String>()
        /** True when the module was not installed on purpose (disabled, skipped). */
        var skipped = false
        var skipReason = ""

        fun copy(): Install = Install().also { it.merge(this) }

        fun clearDegrade(reason: String): Boolean = degraded.removeAll { it == reason }

        fun merge(other: Install) {
            hooksInstalled += other.hooksInstalled
            classesMissed += other.classesMissed
            methodsMissed += other.methodsMissed
            failures += other.failures
            other.degraded.forEach { reason ->
                if (reason !in degraded) degraded += reason
            }
            if (other.skipped) {
                skipped = true
                skipReason = other.skipReason
            }
        }
    }

    @PublishedApi
    internal class Scope(val moduleName: String) {
        val installs = LinkedHashMap<String, Install>()
        var current: Install = Install()
    }

    /**
     * Counters recorded by installs that ran outside any module's `onHook`.
     *
     * `Targets` retries a failed install on the next discovery, which happens in
     * a framework callback long after `dispatch` returned. Those counters are
     * kept here so a republish can fold them in; without this a hook that
     * succeeded on the second try read as never installed.
     */
    private val late = java.util.concurrent.ConcurrentHashMap<String, Install>()
    private val lateClearedDegrades =
        java.util.concurrent.ConcurrentHashMap<String, MutableSet<String>>()

    /** Called after a late install records something, so the report can refresh. */
    @Volatile
    private var lateListener: ((String) -> Unit)? = null

    /**
     * Installs the callback invoked after a late install records something.
     *
     * Only one is kept: the reporter is a singleton, and a second registration
     * would publish the same document twice.
     */
    fun setLateInstallListener(listener: ((String) -> Unit)?) {
        lateListener = listener
    }

    /** Moves and clears the counters recorded by late installs. */
    fun drainLate(): Map<String, Install> {
        val snapshot = HashMap(late)
        late.clear()
        return snapshot
    }

    /** Moves and clears degrade reasons cleared outside an active dispatch. */
    fun drainClearedDegrades(): Map<String, Set<String>> {
        val snapshot = HashMap<String, Set<String>>()
        lateClearedDegrades.forEach { (module, reasons) ->
            synchronized(reasons) {
                if (reasons.isNotEmpty()) snapshot[module] = reasons.toSet()
            }
        }
        lateClearedDegrades.clear()
        return snapshot
    }

    /**
     * Clears a temporary degrade reason once the condition that caused it has
     * resolved (for example, after a deferred startup gate opens).
     */
    fun clearDegrade(moduleName: String, reason: String) {
        val active = scopes.get()?.installs?.get(moduleName)
        if (active != null) {
            active.clearDegrade(reason)
            return
        }
        late[moduleName]?.clearDegrade(reason)
        val cleared = lateClearedDegrades.computeIfAbsent(moduleName) { HashSet() }
        synchronized(cleared) { cleared.add(reason) }
        lateListener?.invoke(moduleName)
    }

    /**
     * Runs [block] with recording temporarily suspended on this thread.
     *
     * Used by shared plumbing such as `Targets` when installing one-time
     * framework watchers, so those watcher hooks/lookups are not billed to
     * whichever feature module happened to register first.
     */
    inline fun <T> withoutRecording(block: () -> T): T {
        val savedScope = scopes.get()
        val savedLate = lateThreadRecord.get()
        if (savedScope != null) scopes.remove()
        if (savedLate != null) lateThreadRecord.remove()
        return try {
            block()
        } finally {
            if (savedScope != null) scopes.set(savedScope)
            if (savedLate != null) lateThreadRecord.set(savedLate)
        }
    }

    @PublishedApi
    internal val scopes = ThreadLocal<Scope?>()

    /**
     * Runs [block] as [module]'s install attempt and returns what it recorded.
     *
     * Re-entrant: a module that calls another module (or `Targets`, which
     * re-enters the same thread) keeps accumulating into its own record.
     */
    fun <T> record(module: HookModule, block: () -> T): Install {
        val moduleName = module.javaClass.simpleName
        val existing = scopes.get()
        if (existing != null) {
            // A nested attempt belongs to the same install: the outer scope owns
            // the record so `Targets`'s late retries still land under the module.
            return existing.installs.getOrPut(moduleName) { Install() }.also { block() }
        }
        val scope = Scope(moduleName)
        val install = Install()
        scope.installs[moduleName] = install
        scope.current = install
        scopes.set(scope)
        try {
            block()
        } finally {
            scopes.remove()
        }
        return install
    }

    /** True when a module's install is in progress on this thread. */
    fun isRecording(): Boolean = scopes.get() != null

    /**
     * The simple name of the module whose install is in progress, or null.
     *
     * `Targets` stores this beside each install it accepts so a retry on a later
     * discovery still lands under the module that wanted it.
     */
    fun currentModule(): String? = scopes.get()?.moduleName

    /**
     * Runs [install] with the record of the module that registered it.
     *
     * `Targets` retries an install on a later discovery, from a framework
     * callback that is not inside any module's `onHook`. Without this the retry's
     * counters would be dropped and a module that succeeded late would look like
     * it never installed anything.
     */
    fun runAs(moduleName: String, install: () -> Unit) {
        val scope = scopes.get()
        if (scope == null) {
            // A retry outside any dispatch: record into the late bucket and let
            // the reporter decide whether to publish again.
            late.computeIfAbsent(moduleName) { Install() }.also { installs ->
                val previous = lateThreadRecord.get()
                lateThreadRecord.set(installs)
                try {
                    install()
                } finally {
                    lateThreadRecord.set(previous)
                }
            }
            lateListener?.invoke(moduleName)
            return
        }
        val previous = scope.current
        scope.current = scope.installs.getOrPut(moduleName) { Install() }
        try {
            install()
        } finally {
            scope.current = previous
        }
    }

    /** The record a late install writes into, while it runs on this thread. */
    @PublishedApi
    internal val lateThreadRecord = ThreadLocal<Install?>()

    private fun current(): Install? = scopes.get()?.current ?: lateThreadRecord.get()

    fun onHookInstalled() {
        current()?.let { it.hooksInstalled += 1 }
    }

    fun onClassMissed() {
        current()?.let { it.classesMissed += 1 }
    }

    fun onMethodMissed() {
        current()?.let { it.methodsMissed += 1 }
    }

    fun onFailure() {
        current()?.let { it.failures += 1 }
    }

    /** Marks this module degraded for [reason], e.g. a best-effort bridge. */
    fun degrade(reason: String) {
        current()?.let { if (reason !in it.degraded) it.degraded.add(reason) }
    }

    /** Marks this module as deliberately not installed. */
    fun skip(reason: String) {
        current()?.let {
            it.skipped = true
            it.skipReason = reason
        }
    }

    /**
     * Turns a module's record into a component state.
     *
     *  - skipped: the module was not supposed to run here.
     *  - failed: the install threw, or it installed nothing at all.
     *  - degraded: something installed, but a class or method it wanted was
     *    absent, or the module declared itself best-effort. This is the case the
     *    status layer exists for: it used to be indistinguishable from "fine".
     *  - ok: everything the module looked for was there.
     */
    fun stateOf(install: Install): StatusState = when {
        install.skipped -> StatusState.SKIPPED
        install.failures > 0 -> StatusState.FAILED
        install.hooksInstalled == 0 && (install.classesMissed > 0 || install.methodsMissed > 0) ->
            StatusState.FAILED
        install.hooksInstalled == 0 -> StatusState.SKIPPED
        install.classesMissed > 0 || install.methodsMissed > 0 || install.degraded.isNotEmpty() ->
            StatusState.DEGRADED
        else -> StatusState.OK
    }

    /** A short, non-localised summary for the detail pane. */
    fun detailOf(install: Install): String {
        val parts = mutableListOf<String>()
        if (install.hooksInstalled > 0) parts += "hooks=${install.hooksInstalled}"
        if (install.classesMissed > 0) parts += "classes-missed=${install.classesMissed}"
        if (install.methodsMissed > 0) parts += "methods-missed=${install.methodsMissed}"
        if (install.failures > 0) parts += "failures=${install.failures}"
        parts += install.degraded
        if (install.skipped && install.skipReason.isNotEmpty()) parts += install.skipReason
        return parts.joinToString(" ")
    }

}
