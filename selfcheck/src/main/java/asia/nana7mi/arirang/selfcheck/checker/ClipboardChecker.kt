package asia.nana7mi.arirang.selfcheck.checker

import android.content.ClipboardManager
import android.content.Context
import asia.nana7mi.arirang.diagnostics.Observation
import asia.nana7mi.arirang.diagnostics.ObservationProblems
import asia.nana7mi.arirang.diagnostics.SelfCheckContract
import asia.nana7mi.arirang.selfcheck.R
import asia.nana7mi.arirang.selfcheck.model.CheckResult
import asia.nana7mi.arirang.selfcheck.model.CheckState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Observes primary clipboard text as a salted SHA-256 digest when explicitly requested by an
 * observation run. Never reads Arirang configuration and never returns raw clipboard text.
 */
class ClipboardChecker(
    private val requestId: String,
    private val windowFocused: StateFlow<Boolean>
) : SnapshotCheck() {
    override val titleRes: Int = R.string.self_check_clipboard_title
    override val navLabelRes: Int = R.string.self_check_nav_clipboard

    override suspend fun read(context: Context): CheckResult = withContext(Dispatchers.IO) {
        val focused = withTimeoutOrNull(FOCUS_TIMEOUT_MS) { windowFocused.first { it } } != null
        if (!focused) {
            return@withContext CheckResult(
                CheckState.BLOCKED,
                context.getString(R.string.self_check_status_not_visible),
                context.getString(R.string.self_check_clipboard_empty),
                observations = listOf(Observation.problem("clipboard/readDigest", ObservationProblems.UNAVAILABLE))
            )
        }
        // Let WindowManager focus settle before querying ClipboardService on Android 10+.
        delay(50L)

        val clipboard = context.getSystemService(ClipboardManager::class.java)
        if (clipboard == null) {
            return@withContext CheckResult(
                CheckState.BLOCKED,
                context.getString(R.string.self_check_status_not_supported),
                context.getString(R.string.self_check_clipboard_empty),
                observations = listOf(Observation.problem("clipboard/readDigest", ObservationProblems.UNAVAILABLE))
            )
        }

        val text = runCatching {
            val clip = clipboard.primaryClip
            if (clip != null && clip.itemCount > 0) {
                clip.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
            } else {
                ""
            }
        }.getOrElse {
            return@withContext CheckResult(
                CheckState.BLOCKED,
                context.getString(R.string.self_check_status_not_visible),
                context.getString(R.string.self_check_clipboard_empty),
                observations = listOf(Observation.problem("clipboard/readDigest", ObservationProblems.UNAVAILABLE))
            )
        }

        val digest = if (text.isEmpty()) "" else SelfCheckContract.clipboardDigest(requestId, text)
        CheckResult(
            if (text.isEmpty()) CheckState.BLOCKED else CheckState.VISIBLE,
            if (text.isEmpty()) context.getString(R.string.self_check_status_not_visible)
            else context.getString(R.string.self_check_status_visible),
            if (text.isEmpty()) context.getString(R.string.self_check_clipboard_empty)
            else "sha256:${digest.take(12)}…",
            observations = listOf(Observation("clipboard/readDigest", listOf(digest)))
        )
    }

    private companion object {
        private const val FOCUS_TIMEOUT_MS = 2500L
    }
}
