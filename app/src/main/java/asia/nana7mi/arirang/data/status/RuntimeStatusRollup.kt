package asia.nana7mi.arirang.data.status

/**
 * One feature's rolled-up runtime state.
 *
 * `state` is the worst state any producer reported for the feature. `unknown`
 * when no producer said anything, which is the truthful answer and never
 * silently rendered as "fine". `perLayer` keeps each layer's own worst state so
 * the detail pane can say which layer is the reason.
 */
data class FeatureStatus(
    val feature: String,
    val state: StatusState,
    val perLayer: Map<StatusLayer, StatusState>,
    val components: List<ComponentStatus>
) {
    val isReported: Boolean get() = perLayer.isNotEmpty()
}

/** The whole page's data. */
data class RuntimeStatusSnapshot(
    val features: List<FeatureStatus>,
    val reports: List<ProducerReport>,
    val bootId: String,
    val configStaleProducers: Set<String>
) {
    val counts: Map<StatusState, Int>
        get() = features.groupingBy { it.state }.eachCount()

    val hasAnyReport: Boolean get() = reports.isNotEmpty()
}

/**
 * Rolls producer documents up into one row per feature.
 *
 * Pure, so the policy that decides what the user sees is unit-tested without a
 * device: everything here is a function of the documents and the set of
 * features the user has enabled.
 */
object RuntimeStatusRollup {

    fun rollup(
        reports: List<ProducerReport>,
        disabledFeatures: Set<String>
    ): RuntimeStatusSnapshot {
        val byFeature = mutableMapOf<String, MutableList<ComponentStatus>>()
        for (report in reports) {
            for (component in report.components) {
                byFeature.getOrPut(component.feature) { mutableListOf() }.add(component)
            }
        }

        val rows = StatusFeatures.ordered.map { feature ->
            val components = byFeature[feature].orEmpty()
            val featureDisabled = feature in disabledFeatures
            val state = when {
                components.isEmpty() -> StatusState.UNKNOWN
                // A disabled feature reports "skipped" from every layer; that is
                // the truthful row and must not be outvoted by an "ok" another
                // layer reported for it.
                featureDisabled -> StatusState.SKIPPED
                else -> components.fold(StatusState.OK) { acc, component ->
                    StatusState.worst(acc, component.state)
                }
            }
            FeatureStatus(
                feature = feature,
                state = state,
                perLayer = layerStates(reports, feature),
                components = components
            )
        }

        return RuntimeStatusSnapshot(
            features = rows,
            reports = reports,
            bootId = reports.firstOrNull()?.bootId.orEmpty(),
            configStaleProducers = emptySet()
        )
    }

    private fun layerStates(
        reports: List<ProducerReport>,
        feature: String
    ): Map<StatusLayer, StatusState> {
        val states = mutableMapOf<StatusLayer, StatusState>()
        for (report in reports) {
            for (component in report.components) {
                if (component.feature != feature) continue
                states[report.layer] = states[report.layer]
                    ?.let { StatusState.worst(it, component.state) }
                    ?: component.state
            }
        }
        return states
    }

    /**
     * Which features the user has switched off, from their config.
     *
     * A disabled feature still reports (the hook layers say "skipped"), so this
     * only decides whether an "ok" from one layer can outrank it -- and it
     * cannot: see [rollup].
     */
    fun disabledFeatures(enabledByFeature: Map<String, Boolean>): Set<String> =
        enabledByFeature.filterValues { enabled -> !enabled }.keys

    /**
     * Producers whose `config.documentVersion` is older than the config.json the
     * app last wrote, i.e. that process is still serving a snapshot from before
     * the user's last save.
     */
    fun staleProducers(reports: List<ProducerReport>, writtenDocumentVersion: Long): Set<String> {
        if (writtenDocumentVersion <= 0L) return emptySet()
        return reports
            .filter { report ->
                report.config.documentVersion > 0L &&
                    report.config.documentVersion < writtenDocumentVersion
            }
            .mapTo(mutableSetOf()) { it.producer }
    }

    /** True when the row's components come from more than one layer. */
    fun isMultiLayer(status: FeatureStatus): Boolean = status.perLayer.size > 1

}
