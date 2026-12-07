package asia.nana7mi.arirang.selfcheck.checker

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import android.util.Log
import androidx.core.content.ContextCompat
import asia.nana7mi.arirang.diagnostics.Observation
import asia.nana7mi.arirang.diagnostics.ObservationProblems
import asia.nana7mi.arirang.selfcheck.R
import asia.nana7mi.arirang.selfcheck.model.CheckDefinitions
import asia.nana7mi.arirang.selfcheck.model.CheckResult
import asia.nana7mi.arirang.selfcheck.model.CheckState
import asia.nana7mi.arirang.selfcheck.util.CheckUtils
import asia.nana7mi.arirang.selfcheck.util.CheckUtils.maskForPhoneDiag
import asia.nana7mi.arirang.selfcheck.util.CheckUtils.maskMiddle
import asia.nana7mi.arirang.selfcheck.util.CheckUtils.readableMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class SimChecker : SnapshotCheck() {
    override val titleRes: Int = R.string.self_check_sim_title
    override val navLabelRes: Int = R.string.self_check_nav_sim

    @SuppressLint("MissingPermission")
    override suspend fun read(context: Context): CheckResult = withContext(Dispatchers.IO) {
        val propertyObservations = GSM_PROP_KEYS.map { key ->
            val value = CheckUtils.readSystemProperty(key)?.takeIf { it.isNotEmpty() }
            Observation.value("sim/property/$key", value)
        }

        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
            return@withContext CheckResult(
                CheckState.BLOCKED,
                context.getString(R.string.self_check_permission_needed),
                context.getString(R.string.self_check_phone_permission_hint),
                observations = listOf(
                    Observation.problem("sim/count", ObservationProblems.PERMISSION_DENIED)
                ) + TELEPHONY_KEYS.map { key ->
                    Observation.problem("sim/telephony/$key", ObservationProblems.PERMISSION_DENIED)
                } + propertyObservations
            )
        }

        try {
            val subscriptionManager = context.getSystemService(SubscriptionManager::class.java)
            val telephonyManager = context.getSystemService(TelephonyManager::class.java)
            val subscriptions = subscriptionManager.activeSubscriptionInfoList.orEmpty()
            Log.d(
                CheckDefinitions.PHONE_DIAG_TAG,
                "readSimInfo subscriptions size=${subscriptions.size} " +
                    subscriptions.joinToString(prefix = "[", postfix = "]") {
                        "subId=${it.subscriptionId},slot=${it.simSlotIndex},getNumber=${it.number.maskForPhoneDiag()}"
                    }
            )
            val values = subscriptions.take(6).map { sub ->
                val resolvedNumber = resolvePhoneNumber(subscriptionManager, sub.subscriptionId, sub.number)
                listOfNotNull(
                    "Slot ${sub.simSlotIndex}",
                    sub.displayName?.toString()?.takeIf { it.isNotBlank() }?.let { "Display: $it" },
                    sub.carrierName?.toString()?.takeIf { it.isNotBlank() }?.let { "Carrier: $it" },
                    resolvedNumber?.takeIf { it.isNotBlank() }?.let { "Number: ${it.maskMiddle()}" },
                    "MCC/MNC: ${sub.mccString}/${sub.mncString}",
                    sub.countryIso?.takeIf { it.isNotBlank() }?.let { "Country: $it" },
                    "Card ID: ${sub.cardId}",
                    sub.groupUuid?.toString()?.takeIf { it.isNotBlank() }?.let { "Group: ${it.maskMiddle()}" },
                    "Carrier ID: ${sub.carrierId}"
                ).joinToString("\n")
            }

            val telephonyObservations = listOf(
                Observation.value("sim/telephony/simCountryIso", readNonBlank { telephonyManager?.simCountryIso }),
                Observation.value("sim/telephony/simOperator", readNonBlank { telephonyManager?.simOperator }),
                Observation.value("sim/telephony/simOperatorName", readNonBlank { telephonyManager?.simOperatorName }),
                Observation.value("sim/telephony/networkCountryIso", readNonBlank { telephonyManager?.networkCountryIso }),
                Observation.value("sim/telephony/networkOperator", readNonBlank { telephonyManager?.networkOperator }),
                Observation.value("sim/telephony/networkOperatorName", readNonBlank { telephonyManager?.networkOperatorName }),
                Observation.value("sim/telephony/simCarrierId", runCatching { telephonyManager?.simCarrierId }.getOrNull())
            )

            CheckResult(
                if (values.isEmpty()) CheckState.BLOCKED else CheckState.VISIBLE,
                context.resources.getQuantityString(R.plurals.self_check_sim_status, subscriptions.size, subscriptions.size),
                if (values.isEmpty()) context.getString(R.string.self_check_sim_hidden) else values.joinToString("\n\n"),
                observations = listOf(Observation.value("sim/count", subscriptions.size)) +
                    subscriptions.flatMap { sub ->
                        val prefix = "sim/slot/${sub.simSlotIndex}/"
                        val resolvedNumber = resolvePhoneNumber(subscriptionManager, sub.subscriptionId, sub.number)
                        listOf(
                            Observation.value(prefix + "displayName", sub.displayName?.toString()?.takeIf { it.isNotBlank() }),
                            Observation.value(prefix + "carrierName", sub.carrierName?.toString()?.takeIf { it.isNotBlank() }),
                            Observation.value(prefix + "countryIso", sub.countryIso?.takeIf { it.isNotBlank() }),
                            Observation.value(prefix + "mcc", sub.mccString?.takeIf { it.isNotBlank() }),
                            Observation.value(prefix + "mnc", sub.mncString?.takeIf { it.isNotBlank() }),
                            Observation.value(prefix + "iccId", sub.iccId?.takeIf { it.isNotBlank() }),
                            Observation.value(prefix + "number", resolvedNumber),
                            Observation.value(prefix + "cardId", sub.cardId),
                            Observation.value(prefix + "carrierId", sub.carrierId)
                        )
                    } + telephonyObservations + propertyObservations
            )
        } catch (e: Exception) {
            CheckResult(
                CheckState.BLOCKED,
                context.getString(R.string.self_check_status_not_visible),
                e.readableMessage(),
                observations = propertyObservations
            )
        }
    }

    @SuppressLint("MissingPermission")
    private fun resolvePhoneNumber(
        subscriptionManager: SubscriptionManager,
        subscriptionId: Int,
        deprecatedNumber: String?
    ): String? {
        val direct = deprecatedNumber?.takeIf { it.isNotBlank() }
        if (direct != null) return direct
        return runCatching { subscriptionManager.getPhoneNumber(subscriptionId) }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }
    }

    private fun readNonBlank(reader: () -> String?): String? =
        runCatching(reader).getOrNull()?.takeIf { it.isNotBlank() }

    private companion object {
        private val TELEPHONY_KEYS = listOf(
            "simCountryIso",
            "simOperator",
            "simOperatorName",
            "networkCountryIso",
            "networkOperator",
            "networkOperatorName",
            "simCarrierId"
        )
        private val GSM_PROP_KEYS = listOf(
            "gsm.sim.operator.iso-country",
            "gsm.sim.operator.numeric",
            "gsm.sim.operator.alpha",
            "gsm.operator.iso-country",
            "gsm.operator.numeric",
            "gsm.operator.alpha"
        )
    }
}
