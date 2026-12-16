package com.modemstudio.app.domain.model

import com.modemstudio.app.domain.FormattedProfileName
import com.modemstudio.app.domain.ProfileFormatter
import java.util.Locale

private val PROFILE_TOKEN_SPLIT_REGEX = Regex("""[^a-z0-9]+""")

/**
 * Storage tier for Qualcomm MCFG configurations.
 * v1 operates exclusively on [SW] (carrier software) profiles; [HW] is modeled
 * so future v2 hardware-profile inspection/extensions plug in cleanly.
 */
enum class ProfileStorageType(val qmiCode: Int) {
    SW(1),
    HW(2)
}

enum class MaxAudioCodec(
    val label: String,
    val shortLabel: String,
    val sampleRateKhz: Int,
    val isHighBandwidth: Boolean
) {
    UNKNOWN("Unknown", "Unknown", 0, false),
    AMR_NB("AMR-NB · 8 kHz", "AMR-NB 8k", 8, false),
    AMR_WB("AMR-WB · 16 kHz", "AMR-WB 16k", 16, false),
    EVS_NB("EVS-NB · 8 kHz", "EVS-NB 8k", 8, false),
    EVS_WB("EVS-WB · 16 kHz", "EVS-WB 16k", 16, false),
    EVS_SWB("EVS-SWB · 32 kHz", "EVS-SWB 32k", 32, true),
    EVS_FB("EVS-FB · 48 kHz", "EVS-FB 48k", 48, true),
    MODEM_DEFAULT("Modem Default", "Default", 32, true)
}

data class ProbeResult(
    val pdcAvailable: Boolean,
    val pdcNode: Int?,
    val pdcPort: Int?,
    val nasAvailable: Boolean,
    val nasNode: Int?,
    val nasPort: Int?,
    val dmsAvailable: Boolean = false,
    val dmsNode: Int? = null,
    val dmsPort: Int? = null
)

data class HardwareBandCapabilities(
    val lteBands: List<Int>,
    val nr5gBands: List<Int>
)

data class RfBandEntry(
    val rat: String,
    val bandCode: Int,
    val band: String,
    val channel: Long,
    val bwKhz: Int
)

data class CaCarrier(
    val isPrimary: Boolean,
    val idx: Int,
    val pci: Int,
    val earfcn: Long,
    val bwKhz: Int,
    val bandCode: Int,
    val band: String,
    val state: Int,
    val stateName: String,
    val ulConfigured: Boolean = false
)

data class CaInfo(
    val pcell: CaCarrier?,
    val scells: List<CaCarrier>
) {
    val allCarriers: List<CaCarrier>
        get() = listOfNotNull(pcell) + scells

    val activeCarriers: List<CaCarrier>
        get() = listOfNotNull(pcell) + scells.filter { it.state == 2 }

    val totalBwKhz: Int
        get() = allCarriers.sumOf { it.bwKhz }

    val activeBwKhz: Int
        get() = activeCarriers.sumOf { it.bwKhz }

    val carrierCount: Int
        get() = allCarriers.size
}

data class LteSignalInfo(
    val rssi: Int?,
    val rsrq: Int?,
    val rsrp: Int?,
    val snrTenth: Int?
) {
    val snrDb: Double? get() = snrTenth?.let { it / 10.0 }
}

data class Nr5gSignalInfo(
    val rsrp: Int?,
    val rsrq: Int?,
    val snrTenth: Int?
) {
    val snrDb: Double? get() = snrTenth?.let { it / 10.0 }
}

data class RadioSignalInfo(
    val lte: LteSignalInfo?,
    val nr5g: Nr5gSignalInfo?
)

data class ModemProfileSummary(
    val storageType: ProfileStorageType = ProfileStorageType.SW,
    val id: String,
    val description: String,
    val version: Long,
    val versionHex: String,
    val size: Long
)

data class SimActiveConfig(
    val sub: Int,
    val slot: Int,
    val error: Int,
    val active: ModemProfileSummary?,
    val pending: ModemProfileSummary?
)

data class NasSubStatus(
    val sub: Int,
    val bound: Boolean,
    val sspOk: Boolean,
    val modePref: Int,
    val modePrefHex: String,
    val rats: List<String>,
    val disabledModes: Int,
    val disabledModesHex: String,
    val disabledRats: List<String>,
    val nr5gDisableMode: Int?,
    val endcEnabled: Boolean?,
    val immediateScgRelease: Boolean?,
    val nr5gSaBands: List<Int>,
    val nr5gNsaBands: List<Int>,
    val lteBands: List<Int>,
    val rfBands: List<RfBandEntry> = emptyList(),
    val caInfo: CaInfo? = null,
    val signal: RadioSignalInfo? = null
)

data class TelemetrySnapshot(
    val activeConfigs: List<SimActiveConfig>,
    val nasList: List<NasSubStatus>
)

data class MbnAnalysis(
    val relativePath: String?,
    val fullPath: String?,
    val fileSize: Long,
    val mcfgVersion: Long?,
    val nvCount: Int,
    val efsCount: Int,
    val audioProfileRaw: String?,
    val hasEvsSection: Boolean,
    val evsBandwidthCode: Int?,
    val evsBitrate: Int?,
    val maxCodec: MaxAudioCodec,
    val volteEnabled: Boolean,
    val vowifiConfigPresent: Boolean,
    val hardcodedDomains: List<String>,
    val hasDynamicDomains: Boolean,
    val hasDynamicEpdg: Boolean = true,
    val staticEpdgFqdn: String? = null,
    val has5gPolicy: Boolean,
    val dssEnabled: Boolean,
    val hasXToNr: Boolean,
    val hasNrcaCombos: Boolean,
    val hasVonrSupport: Boolean,
    val ratAcqOrder: List<String>,
    val carrierPolicyXml: String?,
    val nvItemsHex: Map<Int, String>,
    val efsSizes: Map<String, Int>,
    val warnings: List<String>
) {
    val mcfgVersionHex: String?
        get() = mcfgVersion?.let { String.format("0x%08x", it and 0xFFFFFFFFL) }
}

data class EnrichedProfile(
    val summary: ModemProfileSummary,
    val analysis: MbnAnalysis?
) {
    val formatted: FormattedProfileName by lazy(LazyThreadSafetyMode.PUBLICATION) {
        ProfileFormatter.format(this)
    }

    val titleLower: String by lazy(LazyThreadSafetyMode.PUBLICATION) {
        formatted.title.lowercase(Locale.US)
    }

    val searchBlob: String by lazy(LazyThreadSafetyMode.PUBLICATION) {
        buildString {
            append(titleLower)
            append('\n')
            append(summary.description.lowercase(Locale.US))
            append('\n')
            append(summary.versionHex.lowercase(Locale.US))
            analysis?.let { a ->
                a.relativePath?.let { append('\n').append(it.lowercase(Locale.US)) }
                append('\n').append(a.maxCodec.label.lowercase(Locale.US))
                for (dom in a.hardcodedDomains) {
                    append('\n').append(dom.lowercase(Locale.US))
                }
            }
        }
    }

    val normalizedTokenText: String by lazy(LazyThreadSafetyMode.PUBLICATION) {
        buildString {
            append(analysis?.relativePath.orEmpty())
            append(' ')
            append(summary.description)
        }.lowercase(Locale.US).replace(PROFILE_TOKEN_SPLIT_REGEX, " ").trim()
    }

    val wordTokens: Set<String> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        normalizedTokenText.split(' ').filter { it.isNotEmpty() }.toHashSet()
    }

    fun prewarmDisplayCache() {
        titleLower
        searchBlob
        wordTokens
    }
}

data class SimLiveNetworkInfo(
    val phoneId: Int,
    val subId: Int?,
    val slotIndex: Int,
    val operatorName: String,
    val mccMnc: String,
    val countryIso: String,
    val voiceRegState: String,
    val dataRegState: String,
    val voiceRat: String,
    val dataRat: String,
    val bandwidthsKhz: List<Int>,
    val isEnDcAvailable: Boolean,
    val isNrAvailable: Boolean,
    val isDcNrRestricted: Boolean,
    val vopsSupport: Int,
    val imsConnected: Boolean,
    val volteCapable: Boolean,
    val vowifiRegistered: Boolean,
    val isPreferredDataSim: Boolean,
    val channelNumber: Int? = null,
    val isUsingCarrierAggregation: Boolean = false,
    val physicalChannelBandwidthsKhz: List<Int> = emptyList()
)

data class OriginalBackup(
    val sub: Int,
    val profile: ModemProfileSummary,
    val savedAtEpochMs: Long
)

data class AutoApplyTarget(
    val sub: Int,
    val id: String,
    val description: String,
    val displayTitle: String,
    val versionHex: String
)

enum class AutoApplyOutcome {
    APPLIED,
    ALREADY_ACTIVE,
    SKIPPED,
    FAILED
}

data class AutoApplyRecord(
    val sub: Int,
    val targetId: String,
    val targetTitle: String,
    val bootCount: Int,
    val outcome: AutoApplyOutcome,
    val message: String,
    val timestampMs: Long
)

data class SimSlotSnapshot(
    val slot: Int,
    val activeConfig: SimActiveConfig?,
    val activeAnalysis: MbnAnalysis?,
    val liveNetwork: SimLiveNetworkInfo?,
    val nasStatus: NasSubStatus?,
    val originalBackup: OriginalBackup?
) {
    val hasActiveSim: Boolean
        get() {
            val live = liveNetwork
            if (live != null) {
                val poweredOff = live.voiceRegState.equals("POWER_OFF", ignoreCase = true) &&
                    live.dataRegState.equals("POWER_OFF", ignoreCase = true)
                if (poweredOff && live.mccMnc.isBlank()) return false
                return live.subId != null ||
                    live.mccMnc.isNotBlank() ||
                    live.voiceRegState.equals("IN_SERVICE", ignoreCase = true) ||
                    live.dataRegState.equals("IN_SERVICE", ignoreCase = true)
            }
            return activeConfig?.active != null && activeConfig.error == 0
        }
}

data class CallCodecRecord(
    val timestamp: String,
    val slot: Int?,
    val isWifi: Boolean,
    val networkType: Int,
    val codecLabel: String,
    val shortLabel: String,
    val sampleRateKhz: Int,
    val isHighBandwidth: Boolean,
    val codecBitmask: Long,
    val mainCodecQuality: Int,
    val timePerQualityMs: List<Long>
)

enum class HintSeverity {
    GOOD,
    INFO,
    WARNING
}

enum class ProfileFilter(val label: String) {
    ALL("All"),
    MY_COUNTRY("My Country"),
    SAME_CARRIER("My Carrier"),
    FIVE_G("5G"),
    VOWIFI("Wi-Fi Calling"),
    VOLTE("VoLTE"),
    CAP_16KHZ("16 kHz Cap"),
    EVS_HIGH("EVS 32k+")
}

data class SmartHint(
    val id: String,
    val slot: Int?,
    val severity: HintSeverity,
    val title: String,
    val message: String,
    val actionLabel: String? = null,
    val suggestedFilter: ProfileFilter? = null
)

data class DiffField<T>(
    val label: String,
    val valueA: T,
    val valueB: T
) {
    val changed: Boolean get() = valueA != valueB
}

data class NvChange(
    val nvId: Int,
    val hexA: String?,
    val hexB: String?
)

data class EfsChange(
    val path: String,
    val sizeA: Int?,
    val sizeB: Int?
)

data class ProfileDiff(
    val profileA: EnrichedProfile,
    val profileB: EnrichedProfile,
    val summaryChanges: List<DiffField<String>>,
    val addedDomains: List<String>,
    val removedDomains: List<String>,
    val nvChanges: List<NvChange>,
    val efsChanges: List<EfsChange>,
    val identicalMbnUnavailable: Boolean
)

fun formatBandwidthMhz(bwKhz: Int): String = when {
    bwKhz <= 0 -> "—"
    bwKhz % 1000 == 0 -> "${bwKhz / 1000} MHz"
    else -> String.format(Locale.US, "%.1f MHz", bwKhz / 1000.0)
}

fun earfcnToLteBand(earfcn: Int): Int? = when (earfcn) {
    in 0..599 -> 1
    in 600..1199 -> 2
    in 1200..1949 -> 3
    in 1950..2399 -> 4
    in 2400..2649 -> 5
    in 2750..3449 -> 7
    in 3450..3799 -> 8
    in 5010..5179 -> 12
    in 5180..5279 -> 13
    in 5730..5849 -> 17
    in 6000..6149 -> 19
    in 6150..6449 -> 20
    in 8040..8689 -> 25
    in 8690..9039 -> 26
    in 9210..9659 -> 28
    in 36200..36349 -> 34
    in 37750..38249 -> 38
    in 38250..38649 -> 39
    in 38650..39649 -> 40
    in 39650..41589 -> 41
    in 41590..43589 -> 42
    in 55240..56739 -> 48
    in 66436..67335 -> 66
    in 68586..68935 -> 71
    else -> null
}
