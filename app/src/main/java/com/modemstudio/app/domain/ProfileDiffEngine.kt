package com.modemstudio.app.domain

import com.modemstudio.app.domain.model.DiffField
import com.modemstudio.app.domain.model.EfsChange
import com.modemstudio.app.domain.model.EnrichedProfile
import com.modemstudio.app.domain.model.MbnAnalysis
import com.modemstudio.app.domain.model.NvChange
import com.modemstudio.app.domain.model.ProfileDiff

/**
 * Pure-Kotlin comparator producing a structured diff between two modem profiles.
 */
object ProfileDiffEngine {

    fun diff(a: EnrichedProfile, b: EnrichedProfile): ProfileDiff {
        val anaA = a.analysis
        val anaB = b.analysis

        val summaryChanges = listOf(
            DiffField(
                label = "Version",
                valueA = a.summary.versionHex,
                valueB = b.summary.versionHex
            ),
            DiffField(
                label = "Max Voice Codec",
                valueA = anaA?.maxCodec?.label ?: "Unknown",
                valueB = anaB?.maxCodec?.label ?: "Unknown"
            ),
            DiffField(
                label = "AudioProfile1",
                valueA = anaA?.audioProfileRaw ?: "(Not set)",
                valueB = anaB?.audioProfileRaw ?: "(Not set)"
            ),
            DiffField(
                label = "EVS Bandwidth",
                valueA = anaA?.evsBandwidthCode?.toString() ?: "N/A",
                valueB = anaB?.evsBandwidthCode?.toString() ?: "N/A"
            ),
            DiffField(
                label = "VoWiFi ePDG Mode",
                valueA = formatEpdgMode(anaA),
                valueB = formatEpdgMode(anaB)
            ),
            DiffField(
                label = "IMS / VoWiFi Domains",
                valueA = formatDomainMode(anaA?.hasDynamicDomains, anaA?.hardcodedDomains?.size),
                valueB = formatDomainMode(anaB?.hasDynamicDomains, anaB?.hardcodedDomains?.size)
            ),
            DiffField(
                label = "VoLTE IMS Config",
                valueA = boolLabel(anaA?.volteEnabled),
                valueB = boolLabel(anaB?.volteEnabled)
            ),
            DiffField(
                label = "VoWiFi Config",
                valueA = boolLabel(anaA?.vowifiConfigPresent),
                valueB = boolLabel(anaB?.vowifiConfigPresent)
            ),
            DiffField(
                label = "5G Policy (XML/NV)",
                valueA = boolLabel(anaA?.has5gPolicy),
                valueB = boolLabel(anaB?.has5gPolicy)
            ),
            DiffField(
                label = "5G DSS",
                valueA = boolLabel(anaA?.dssEnabled),
                valueB = boolLabel(anaB?.dssEnabled)
            ),
            DiffField(
                label = "X-to-NR Handover",
                valueA = boolLabel(anaA?.hasXToNr),
                valueB = boolLabel(anaB?.hasXToNr)
            ),
            DiffField(
                label = "NRCA Combos",
                valueA = boolLabel(anaA?.hasNrcaCombos),
                valueB = boolLabel(anaB?.hasNrcaCombos)
            ),
            DiffField(
                label = "VoNR Flag",
                valueA = boolLabel(anaA?.hasVonrSupport),
                valueB = boolLabel(anaB?.hasVonrSupport)
            ),
            DiffField(
                label = "RAT Search Order",
                valueA = anaA?.ratAcqOrder?.takeIf { it.isNotEmpty() }?.joinToString(" -> ") ?: "(Default)",
                valueB = anaB?.ratAcqOrder?.takeIf { it.isNotEmpty() }?.joinToString(" -> ") ?: "(Default)"
            )
        )

        val domA = anaA?.hardcodedDomains?.toSet().orEmpty()
        val domB = anaB?.hardcodedDomains?.toSet().orEmpty()
        val addedDomains = (domB - domA).sorted()
        val removedDomains = (domA - domB).sorted()

        val nvA = anaA?.nvItemsHex.orEmpty()
        val nvB = anaB?.nvItemsHex.orEmpty()
        val allNvIds = (nvA.keys + nvB.keys).toSortedSet()
        val nvChanges = allNvIds.mapNotNull { id ->
            val hA = nvA[id]
            val hB = nvB[id]
            if (hA != hB) NvChange(nvId = id, hexA = hA, hexB = hB) else null
        }

        val efsA = anaA?.efsSizes.orEmpty()
        val efsB = anaB?.efsSizes.orEmpty()
        val allEfs = (efsA.keys + efsB.keys).toSortedSet()
        val efsChanges = allEfs.mapNotNull { path ->
            val sA = efsA[path]
            val sB = efsB[path]
            if (sA != sB) EfsChange(path = path, sizeA = sA, sizeB = sB) else null
        }

        return ProfileDiff(
            profileA = a,
            profileB = b,
            summaryChanges = summaryChanges,
            addedDomains = addedDomains,
            removedDomains = removedDomains,
            nvChanges = nvChanges,
            efsChanges = efsChanges,
            identicalMbnUnavailable = (anaA == null || anaB == null)
        )
    }

    private fun formatEpdgMode(analysis: MbnAnalysis?): String = when {
        analysis == null -> "Unknown"
        !analysis.hasDynamicEpdg && analysis.staticEpdgFqdn != null -> "Static (${analysis.staticEpdgFqdn})"
        else -> "Dynamic (3GPP SIM)"
    }

    private fun formatDomainMode(dynamic: Boolean?, count: Int?): String = when (dynamic) {
        null -> "Unknown"
        true -> "Dynamic (SIM PLMN)"
        false -> "Hardcoded (${count ?: 0})"
    }

    private fun boolLabel(value: Boolean?): String = when (value) {
        null -> "Unknown"
        true -> "Yes"
        false -> "No"
    }
}
