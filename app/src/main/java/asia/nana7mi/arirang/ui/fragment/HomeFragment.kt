package asia.nana7mi.arirang.ui.fragment

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import asia.nana7mi.arirang.data.status.RuntimeStatusRepository
import asia.nana7mi.arirang.ui.activity.RuntimeStatusActivity
import asia.nana7mi.arirang.ui.component.home.StatusSummary
import asia.nana7mi.arirang.ui.screen.home.HomeScreen
import asia.nana7mi.arirang.ui.theme.ArirangTheme
import kotlinx.coroutines.launch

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
                    // The repository is a process-wide singleton, so the card and
                    // the status page can never disagree about the same device.
                    val snapshot by RuntimeStatusRepository.snapshot.collectAsState()
                    val summary = StatusSummary.of(snapshot)
                    HomeScreen(
                        activated = isXposedActivation(),
                        // Only a non-Xposed layer reporting is evidence about the
                        // submodule itself; the Xposed report only proves the
                        // module was injected into this app.
                        submoduleVersion = submoduleVersion(
                            statusReported = summary?.submoduleReported == true
                        ),
                        statusSummary = summary,
                        onFeatureClick = ::openFeature,
                        onStatusClick = {
                            startActivity(
                                Intent(requireContext(), RuntimeStatusActivity::class.java)
                            )
                        }
                    )
                }
            }
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val context = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            RuntimeStatusRepository.refresh(context)
        }
    }

    private fun openFeature(activityClass: Class<*>?) {
        activityClass ?: return
        startActivity(Intent(requireContext(), activityClass))
    }

    fun isXposedActivation(): Boolean {
        return asia.nana7mi.arirang.data.sync.RemotePreferencesSyncManager.isServiceConnected
    }

    /**
     * The submodule version to show.
     *
     * [statusReported] means a status document already proves the submodule is
     * present, which is a better signal than either of the heuristics below (the
     * environment variable is snapshotted by ART before fork, so `getenv`
     * normally fails; and a non-empty config.json only means the app wrote it).
     */
    fun submoduleVersion(statusReported: Boolean = false): String? {
        System.getenv("ARIRANG_SUBMODULE_VERSION")?.let { return it }
        if (statusReported) {
            return requireContext().packageManager
                .getPackageInfo(requireContext().packageName, 0).versionName
        }
        // Fallback: the module-managed config file in our own device-protected
        // storage only exists once the root-side submodule has provisioned this
        // app. Submodule and app are versioned together, so report our own
        // versionName.
        return try {
            val dataDir = requireContext().applicationInfo.dataDir.removeSuffix("/")
            // /data/user/0/<pkg> -> /data/user_de/0/<pkg>/files
            val deFiles = if (dataDir.contains("/user/0/")) {
                dataDir.replace("/user/0/", "/user_de/0/") + "/files"
            } else {
                requireContext().createDeviceProtectedStorageContext()
                    .applicationInfo.dataDir + "/files"
            }
            val config = java.io.File(deFiles, "arirang-submodule/config.json")
            if (config.exists() && config.length() > 0) {
                requireContext().packageManager
                    .getPackageInfo(requireContext().packageName, 0).versionName
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }
    }
}
