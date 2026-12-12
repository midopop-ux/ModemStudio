package com.modemstudio.app.domain

import com.modemstudio.app.domain.model.CallCodecRecord
import com.modemstudio.app.domain.model.EnrichedProfile
import com.modemstudio.app.domain.model.HintSeverity
import com.modemstudio.app.domain.model.MbnAnalysis
import com.modemstudio.app.domain.model.ProfileFilter
import com.modemstudio.app.domain.model.SimSlotSnapshot
import com.modemstudio.app.domain.model.SmartHint

/**
 * Minimal, device-neutral rule engine that surfaces only concrete compatibility
 * or network-restriction issues per SIM slot.
 */
object AdvisorEngine {

    private val DOMAIN_MCC_MNC_REGEX = Regex("""mnc(\d{2,3})\.mcc(\d{3})""", RegexOption.IGNORE_CASE)

    fun buildHints(
        snapshots: List<SimSlotSnapshot>,
        @Suppress("UNUSED_PARAMETER") recentCalls: List<CallCodecRecord> = emptyList(),
        @Suppress("UNUSED_PARAMETER") availableProfiles: List<EnrichedProfile> = emptyList()
    ): List<SmartHint> {
        val hints = ArrayList<SmartHint>()

        for (snap in snapshots) {
            val analysis = snap.activeAnalysis
            val live = snap.liveNetwork
            val nas = snap.nasStatus

            // 1. Static Wi-Fi Calling lock or disconnected foreign IMS URI
            if (analysis != null) {
                val staticEpdgLocked = !analysis.hasDynamicEpdg
                val foreignImsDisconnected = !analysis.hasDynamicDomains &&
                    isForeignHardcodedDomain(analysis, live?.mccMnc) &&
                    live?.imsConnected == false
                if (staticEpdgLocked || foreignImsDisconnected) {
                    val serverList = listOfNotNull(analysis.staticEpdgFqdn)
                        .ifEmpty { analysis.hardcodedDomains.take(2) }
                        .joinToString()
                    hints.add(
                        SmartHint(
                            id = "sim${snap.slot}_hardcoded_domains",
                            slot = snap.slot,
                            severity = HintSeverity.WARNING,
                            title = if (staticEpdgLocked) {
                                "Static Wi-Fi Calling server"
                            } else {
                                "Foreign IMS server"
                            },
                            message = "Embeds $serverList, which may not register outside the original carrier.",
                            actionLabel = "Wi-Fi Calling",
                            suggestedFilter = ProfileFilter.VOWIFI
                        )
                    )
                }
            }

            // 2. Concrete 5G disable / restriction warnings
            if (nas != null && (!nas.rats.contains("NR5G") || nas.nr5gDisableMode == 2)) {
                hints.add(
                    SmartHint(
                        id = "sim${snap.slot}_5g_disabled_modem",
                        slot = snap.slot,
                        severity = HintSeverity.WARNING,
                        title = "5G disabled in modem",
                        message = "Modem preferences exclude NR5G (${nas.modePrefHex}). Enable 5G in SIM settings."
                    )
                )
            } else if (live != null && live.isDcNrRestricted) {
                hints.add(
                    SmartHint(
                        id = "sim${snap.slot}_5g_restricted",
                        slot = snap.slot,
                        severity = HintSeverity.WARNING,
                        title = "5G restricted by carrier",
                        message = "Network reports 5G EN-DC restriction for this SIM or plan."
                    )
                )
            }
        }

        return hints
    }

    internal fun isForeignHardcodedDomain(analysis: MbnAnalysis, simMccMnc: String?): Boolean {
        if (analysis.hardcodedDomains.isEmpty()) return false
        if (simMccMnc.isNullOrBlank() || simMccMnc.length < 5) return true

        val simMcc = simMccMnc.substring(0, 3)
        val simMnc = simMccMnc.substring(3).padStart(3, '0')
        val simMncShort = simMccMnc.substring(3).toIntOrNull()?.toString()

        for (dom in analysis.hardcodedDomains) {
            val match = DOMAIN_MCC_MNC_REGEX.find(dom)
            if (match != null) {
                val domMnc = match.groupValues[1]
                val domMcc = match.groupValues[2]
                val mncMatches = domMnc == simMnc || domMnc.toIntOrNull()?.toString() == simMncShort
                if (domMcc != simMcc || !mncMatches) {
                    return true
                }
            } else {
                return true
            }
        }
        return false
    }
}
