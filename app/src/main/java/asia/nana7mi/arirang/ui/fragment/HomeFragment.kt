package asia.nana7mi.arirang.ui.fragment

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.fragment.app.Fragment
import asia.nana7mi.arirang.data.diagnostics.SubmoduleVersionResolver
import asia.nana7mi.arirang.data.status.BootIdentity
import asia.nana7mi.arirang.data.status.RuntimeStatusDocument
import asia.nana7mi.arirang.data.status.StatusLayer
import asia.nana7mi.arirang.data.status.StatusPaths
import asia.nana7mi.arirang.data.status.StatusProducers
import asia.nana7mi.arirang.ui.screen.home.HomeScreen
import asia.nana7mi.arirang.ui.theme.ArirangTheme

class HomeFragment : Fragment() {
    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        return ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                ArirangTheme {
                    HomeScreen(
                        activated = isXposedActivation(),
                        submoduleVersion = submoduleVersion(),
                        onFeatureClick = ::openFeature,
                        onStatusClick = { openFeature(asia.nana7mi.arirang.ui.activity.RuntimeStatusActivity::class.java) }
                    )
                }
            }
        }
    }

    private fun openFeature(activityClass: Class<*>?) {
        activityClass ?: return
        startActivity(Intent(requireContext(), activityClass))
    }

    fun isXposedActivation(): Boolean {
        return asia.nana7mi.arirang.data.sync.RemotePreferencesSyncManager.isServiceConnected
    }

    fun submoduleVersion(): String? {
        val context = requireContext()
        val reports = listOf(
            StatusLayer.NATIVE to StatusProducers.SYSTEM_SERVER,
            StatusLayer.SHELL to StatusProducers.BOOT
        ).mapNotNull { (layer, producer) ->
            val file = StatusPaths.fileFor(context, layer, producer) ?: return@mapNotNull null
            if (!file.isFile || file.length() !in 1..RuntimeStatusDocument.MAX_DOCUMENT_BYTES) {
                return@mapNotNull null
            }
            runCatching {
                file.inputStream().use {
                    it.readNBytes(RuntimeStatusDocument.MAX_DOCUMENT_BYTES + 1).toString(Charsets.UTF_8)
                }
            }.getOrNull()?.let(RuntimeStatusDocument::decode)
        }
        return SubmoduleVersionResolver.resolve(
            envVersion = System.getenv("ARIRANG_SUBMODULE_VERSION"),
            reports = reports,
            bootId = BootIdentity.current,
            bootFromKernel = BootIdentity.source == "boot_id"
        )
    }
}
