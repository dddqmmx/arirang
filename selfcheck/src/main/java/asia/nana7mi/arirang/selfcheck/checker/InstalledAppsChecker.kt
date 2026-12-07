package asia.nana7mi.arirang.selfcheck.checker

import android.Manifest
import android.content.ComponentName
import asia.nana7mi.arirang.diagnostics.Observation
import asia.nana7mi.arirang.diagnostics.ObservationProblems
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import asia.nana7mi.arirang.selfcheck.R
import asia.nana7mi.arirang.selfcheck.model.CheckResult
import asia.nana7mi.arirang.selfcheck.model.CheckState
import asia.nana7mi.arirang.selfcheck.util.CheckUtils.readableMessage
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

class InstalledAppsChecker : SnapshotCheck() {
    override val titleRes: Int = R.string.self_check_apps_title
    override val navLabelRes: Int = R.string.self_check_nav_apps

    override suspend fun read(context: Context): CheckResult = withContext(Dispatchers.IO) {
        try {
            val pm = context.packageManager
            val selfPkg = context.packageName

            val results = linkedMapOf<String, EnumResult>()

            // 1. getInstalledApplications - baseline
            results["getInstalledApplications"] = runCatching {
                val pkgs = pm.getInstalledApplications(0)
                    .map { it.packageName }
                    .filter { it != selfPkg }
                    .sorted()
                EnumResult(pkgs)
            }.getOrDefault(EnumResult.failed())

            // 2. getInstalledPackages
            results["getInstalledPackages"] = runCatching {
                val pkgs = pm.getInstalledPackages(0)
                    .map { it.packageName }
                    .filter { it != selfPkg }
                    .sorted()
                EnumResult(pkgs)
            }.getOrDefault(EnumResult.failed())

            // 3. queryIntentActivities - LAUNCHER
            results["queryIntent(MAIN/LAUNCHER)"] = runCatching {
                val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                val pkgs = pm.queryIntentActivities(intent, 0)
                    .map { it.activityInfo.packageName }
                    .distinct()
                    .filter { it != selfPkg }
                    .sorted()
                EnumResult(pkgs)
            }.getOrDefault(EnumResult.failed())

            // 4. queryIntentActivities - URL handlers (http)
            results["queryIntent(VIEW/http)"] = runCatching {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse("http://"))
                val pkgs = pm.queryIntentActivities(intent, 0)
                    .map { it.activityInfo.packageName }
                    .distinct()
                    .filter { it != selfPkg }
                    .sorted()
                EnumResult(pkgs)
            }.getOrDefault(EnumResult.failed())

            // 5. queryIntentActivities - URL handlers (https)
            results["queryIntent(VIEW/https)"] = runCatching {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://"))
                val pkgs = pm.queryIntentActivities(intent, 0)
                    .map { it.activityInfo.packageName }
                    .distinct()
                    .filter { it != selfPkg }
                    .sorted()
                EnumResult(pkgs)
            }.getOrDefault(EnumResult.failed())

            // 6. queryIntentActivities - SEND (share targets)
            results["queryIntent(SEND/text)"] = runCatching {
                val intent = Intent(Intent.ACTION_SEND).setType("text/plain")
                val pkgs = pm.queryIntentActivities(intent, 0)
                    .map { it.activityInfo.packageName }
                    .distinct()
                    .filter { it != selfPkg }
                    .sorted()
                EnumResult(pkgs)
            }.getOrDefault(EnumResult.failed())

            // 7. queryContentProviders
            results["queryContentProviders"] = runCatching {
                val pkgs = pm.queryContentProviders(null, 0, 0)
                    .map { it.packageName }
                    .filter { it != selfPkg }
                    .sorted()
                EnumResult(pkgs)
            }.getOrDefault(EnumResult.failed())

            // 8. getPackagesForUid - UID scan (THE ATTACK SURFACE)
            results["getPackagesForUid"] = runCatching {
                val found = mutableSetOf<String>()
                // System UIDs: 0-2000
                for (uid in 0..2000) {
                    coroutineContext.ensureActive()
                    pm.getPackagesForUid(uid)?.forEach { pkg ->
                        if (pkg != selfPkg) found.add(pkg)
                    }
                }
                // App UIDs: scan from 10000 upward and stop after a large empty gap past the
                // minimum scan floor so normal devices do not execute 40,000 empty Binder IPCs.
                var emptyRun = 0
                for (uid in APP_UID_START..APP_UID_END) {
                    coroutineContext.ensureActive()
                    val pkgs = pm.getPackagesForUid(uid)
                    if (!pkgs.isNullOrEmpty()) {
                        emptyRun = 0
                        pkgs.forEach { pkg -> if (pkg != selfPkg) found.add(pkg) }
                    } else if (uid >= APP_UID_MIN_SCAN_END && ++emptyRun >= APP_UID_EMPTY_STOP_GAP) {
                        break
                    }
                }
                EnumResult(found.sorted())
            }.getOrDefault(EnumResult.failed())

            // 9. getNameForUid - UID to package name mapping
            results["getNameForUid"] = runCatching {
                val found = mutableSetOf<String>()
                for (uid in 0..2000) {
                    coroutineContext.ensureActive()
                    pm.getNameForUid(uid)?.let { name ->
                        if (PACKAGE_NAME_REGEX.matches(name) && name != selfPkg) found.add(name)
                    }
                }
                var emptyRun = 0
                for (uid in APP_UID_START..APP_UID_END) {
                    coroutineContext.ensureActive()
                    val name = pm.getNameForUid(uid)
                    if (name != null) {
                        emptyRun = 0
                        if (PACKAGE_NAME_REGEX.matches(name) && name != selfPkg) found.add(name)
                    } else if (uid >= APP_UID_MIN_SCAN_END && ++emptyRun >= APP_UID_EMPTY_STOP_GAP) {
                        break
                    }
                }
                EnumResult(found.sorted())
            }.getOrDefault(EnumResult.failed())

            // 10. getPreferredActivities
            results["getPreferredActivities"] = runCatching {
                val outFilters = mutableListOf<IntentFilter>()
                val outActivities = mutableListOf<ComponentName>()
                pm.getPreferredActivities(outFilters, outActivities, null)
                val pkgs = outActivities.map { it.packageName }
                    .distinct()
                    .filter { it != selfPkg }
                    .sorted()
                EnumResult(pkgs)
            }.getOrDefault(EnumResult.failed())

            // 11. pm list packages via shell (refused by Binder.shellCommand for untrusted_app on Android 10+)
            results["pm list packages (shell)"] = runCatching {
                // Drain into our cache so a large output cannot block the child on a full pipe.
                val output = java.io.File.createTempFile("package-observation", ".txt", context.cacheDir)
                val process = ProcessBuilder("/system/bin/sh", "-c", "pm list packages")
                    .redirectOutput(output).redirectErrorStream(true).start()
                try {
                    if (!process.waitFor(3, TimeUnit.SECONDS)) return@runCatching EnumResult.failed()
                    if (process.exitValue() != 0) return@runCatching EnumResult.restricted()
                    val bytes = output.inputStream().use { it.readNBytes(asia.nana7mi.arirang.diagnostics.SelfCheckContract.MAX_BYTES + 1) }
                    if (bytes.size > asia.nana7mi.arirang.diagnostics.SelfCheckContract.MAX_BYTES) return@runCatching EnumResult.failed()
                    val pkgs = bytes.toString(Charsets.UTF_8).lineSequence().filter { it.startsWith("package:") }
                        .map { it.removePrefix("package:").trim() }.filter { it.isNotEmpty() && it != selfPkg }.sorted().toList()
                    EnumResult(pkgs)
                } finally {
                    process.destroyForcibly()
                    output.delete()
                }
            }.getOrDefault(EnumResult.failed())

            // 12. queryBroadcastReceivers - exercises queryIntentReceivers hook
            results["queryBroadcastReceivers(BOOT_COMPLETED)"] = runCatching {
                val intent = Intent(Intent.ACTION_BOOT_COMPLETED)
                val pkgs = pm.queryBroadcastReceivers(intent, 0)
                    .mapNotNull { it.activityInfo?.packageName }
                    .distinct()
                    .filter { it != selfPkg }
                    .sorted()
                EnumResult(pkgs)
            }.getOrDefault(EnumResult.failed())

            // 13. queryIntentServices - exercises queryIntentServices hook
            results["queryIntentServices(InputMethod)"] = runCatching {
                val intent = Intent("android.view.InputMethod")
                val pkgs = pm.queryIntentServices(intent, 0)
                    .mapNotNull { it.serviceInfo?.packageName }
                    .distinct()
                    .filter { it != selfPkg }
                    .sorted()
                EnumResult(pkgs)
            }.getOrDefault(EnumResult.failed())

            // 14. getPackagesHoldingPermissions - exercises ComputerEngine.getPackageStates hook
            results["getPackagesHoldingPermissions(INTERNET)"] = runCatching {
                val pkgs = pm.getPackagesHoldingPermissions(arrayOf(Manifest.permission.INTERNET), 0)
                    .map { it.packageName }
                    .distinct()
                    .filter { it != selfPkg }
                    .sorted()
                EnumResult(pkgs)
            }.getOrDefault(EnumResult.failed())

            val content = results.entries.joinToString("\n\n") { (name, result) ->
                "$name: ${if (result.problem.isNotEmpty()) result.problem else result.pkgs.size.toString()}\n" +
                    result.pkgs.take(20).joinToString("\n")
            }
            CheckResult(CheckState.VISIBLE, context.getString(R.string.self_check_status_visible), content,
                observations = results.entries.mapIndexed { index, entry ->
                    Observation("package_list/channel/$index", entry.value.pkgs, entry.value.problem)
                })
        } catch (e: Exception) {
            CheckResult(
                CheckState.BLOCKED,
                context.getString(R.string.self_check_status_not_visible),
                e.readableMessage()
            )
        }
    }

    private data class EnumResult(
        val pkgs: List<String>,
        val problem: String = ""
    ) {
        companion object {
            fun failed() = EnumResult(emptyList(), problem = ObservationProblems.UNAVAILABLE)
            fun restricted() = EnumResult(emptyList(), problem = ObservationProblems.PLATFORM_RESTRICTED)
        }
    }

    private companion object {
        private const val APP_UID_START = 10000
        private const val APP_UID_MIN_SCAN_END = 11500
        private const val APP_UID_END = 50000
        private const val APP_UID_EMPTY_STOP_GAP = 1000
        private val PACKAGE_NAME_REGEX = Regex("[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z0-9_]+)+")
    }
}
