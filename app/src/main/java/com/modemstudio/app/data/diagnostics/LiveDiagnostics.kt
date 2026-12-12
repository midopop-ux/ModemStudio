package com.modemstudio.app.data.diagnostics

import android.os.Build
import com.modemstudio.app.data.root.RootShell
import com.modemstudio.app.domain.model.CallCodecRecord
import com.modemstudio.app.domain.model.HardwareBandCapabilities
import com.modemstudio.app.domain.model.NasSubStatus
import com.modemstudio.app.domain.model.SimLiveNetworkInfo
import com.modemstudio.app.domain.model.SimSlotSnapshot
import com.modemstudio.app.domain.model.formatBandwidthMhz

data class ImsOverlay(
    val preferredDataPhoneId: Int?,
    val phoneSubVolteMap: Map<Int, Pair<Int?, Boolean>>,
    val activeImsSubIds: Set<Int>
)

/**
 * Collects live telephony, IMS, carrier-aggregation, and negotiated call-codec telemetry
 * via read-only root commands and sanitizes any diagnostic report export.
 */
object LiveDiagnostics {

    private val PHONE_ID_SPLIT = Regex("""(?m)^\s*Phone Id=(\d+)\s*$""")
    private val VOICE_REG_REGEX = Regex("""mVoiceRegState=\d+\(([^)]+)\)""")
    private val DATA_REG_REGEX = Regex("""mDataRegState=\d+\(([^)]+)\)""")
    private val OP_LONG_REGEX = Regex("""mOperatorAlphaLong=([^,\n}]+)""")
    private val RIL_VOICE_RAT_REGEX = Regex("""getRilVoiceRadioTechnology=\d+\(([^)]+)\)""")
    private val RIL_DATA_RAT_REGEX = Regex("""getRilDataRadioTechnology=\d+\(([^)]+)\)""")
    private val CHANNEL_NUMBER_REGEX = Regex("""mChannelNumber=(-?\d+)""")
    private val BW_REGEX = Regex("""mCellBandwidths=\[([^\]]*)\]""")
    private val USING_CA_REGEX = Regex("""isUsingCarrierAggregation\s*=\s*(true|false)""")
    private val PHYS_CH_BW_REGEX = Regex("""mCellBandwidthDownlinkKhz=(\d+)""")
    private val ENDC_AVAIL_REGEX = Regex("""isEnDcAvailable\s*=\s*(true|false)""")
    private val NR_AVAIL_REGEX = Regex("""isNrAvailable\s*=\s*(true|false)""")
    private val DCNR_RESTR_REGEX = Regex("""isDcNrRestricted\s*=\s*(true|false)""")
    private val VOPS_REGEX = Regex("""mVopsSupport\s*=\s*(\d+)""")
    private val IWLAN_HOME_REGEX = Regex("""transportType=WLAN registrationState=HOME""")

    private val DEFAULT_DATA_SUB_REGEX = Regex("""defaultDataSubId=(-?\d+)""")
    private val ISUB_ID_REGEX = Regex("""\bid=(\d+)""")
    private val ISUB_SLOT_REGEX = Regex("""\bsimSlotIndex=(-?\d+)""")
    private val ISUB_MCC_REGEX = Regex("""\bmcc=(\d+)""")
    private val ISUB_MNC_REGEX = Regex("""\bmnc=(\d+)""")
    private val ISUB_ISO_REGEX = Regex("""\bcountryIso=([A-Za-z]+)""")
    private val ISUB_ENH4G_REGEX = Regex("""\bisEnhanced4GModeEnabled=(-?\d+)""")

    private val PREF_DATA_PHONE_REGEX = Regex("""mPreferredDataPhoneId=(\d+)""")
    private val PHONE_SUB_ID_REGEX = Regex("""Phone:\s*subId=(\d+)""")
    private val PHONE_ID_LINE_REGEX = Regex("""mPhoneId=(\d+)""")
    private val IMS_ACTIVE_SUB_REGEX = Regex("""ni\{MOBILE\[[^\]]+\] CONNECTED extra: ims\}[\s\S]{0,600}?Specifier: <TelephonyNetworkSpecifier \[mSubId = (\d+)\]>""")

    private val RADIO_TIME_LINE = Regex("""^(\d{2}-\d{2}\s+\d{2}:\d{2}:\d{2}\.\d+).*VoiceCallSessionStats:\s*Time per codec quality\s*=\s*\[([^\]]+)\]""")
    private val RADIO_BITMASK_LINE = Regex("""^(\d{2}-\d{2}\s+\d{2}:\d{2}:\d{2}\.\d+).*PersistAtomsStorage:\s*codec_bitmask:\s*(-?\d+)""")
    private val RADIO_MAIN_QUAL_LINE = Regex("""^(\d{2}-\d{2}\s+\d{2}:\d{2}:\d{2}\.\d+).*PersistAtomsStorage:\s*main_codec_quality:\s*(-?\d+)""")
    private val RADIO_IMS_CALL_LINE = Regex("""^(\d{2}-\d{2}\s+\d{2}:\d{2}:\d{2}\.\d+).*ImsPhoneCallTracker:\s*\[(\d+)\].*networkType:(\d+).*isWifi:\s*([YN])""")

    private val REDACT_DIGITS_REGEX = Regex("""\b\d{10,20}\b""")

    private data class IsubSlotEntry(
        val subId: Int,
        val slotIndex: Int,
        val mccMnc: String,
        val countryIso: String,
        val enhanced4gEnabled: Boolean
    )

    /**
     * Ultra-fast live telephony snapshot (<100ms in warm RootShell) reading props,
     * `dumpsys telephony.registry`, and `dumpsys isub`.
     */
    suspend fun collectLiveNetworkFast(): List<SimLiveNetworkInfo> {
        val cmd = """
            echo "===PROPS==="
            getprop gsm.operator.alpha
            getprop gsm.operator.numeric
            getprop gsm.operator.iso-country
            echo "===REG==="
            dumpsys telephony.registry 2>/dev/null | grep -E "^[[:space:]]*(Phone Id=|mServiceState=|mPhysicalChannelConfigs=)" | head -n 12
            echo "===ISUB==="
            dumpsys isub 2>/dev/null | grep -E "defaultDataSubId=|SubscriptionInfoInternal:" | head -n 16
        """.trimIndent()

        val res = RootShell.exec(cmd, timeoutMs = 6_000L)
        if (!res.isSuccess) return emptyList()
        return parseLiveNetworkInfo(res.stdout)
    }

    /**
     * Collects exact per-phone IMS MMTel capabilities and active IMS network specifiers
     * in an isolated shell so it never delays foreground 2.5s live ticks.
     */
    suspend fun collectImsOverlay(): ImsOverlay? {
        val cmd = """
            echo "===PHONE==="
            dumpsys activity service com.android.phone 2>/dev/null | grep -E "mPreferredDataPhoneId=|Phone: subId=|mPhoneId=|mMmTelCapabilities=" | head -n 30
            echo "===CONN==="
            dumpsys connectivity 2>/dev/null | grep -A 3 "extra: ims}" | head -n 40
        """.trimIndent()
        val res = RootShell.execIsolated(cmd, timeoutMs = 8_000L)
        if (!res.isSuccess || res.stdout.isBlank()) return null

        val phoneSec = sectionBetween(res.stdout, "===PHONE===", "===CONN===")
        val connSec = sectionAfter(res.stdout, "===CONN===")
        return parseImsOverlay(phoneSec, connSec)
    }

    suspend fun collectLiveNetwork(): List<SimLiveNetworkInfo> = collectLiveNetworkFast()

    fun mergeImsOverlay(
        liveList: List<SimLiveNetworkInfo>,
        overlay: ImsOverlay?
    ): List<SimLiveNetworkInfo> {
        if (overlay == null || liveList.isEmpty()) return liveList
        return liveList.map { item ->
            val subPair = overlay.phoneSubVolteMap[item.phoneId]
            val resolvedSubId = subPair?.first ?: item.subId
            val volteFromCaps = subPair?.second ?: false
            val imsConn = (resolvedSubId != null && resolvedSubId in overlay.activeImsSubIds) || volteFromCaps
            item.copy(
                subId = resolvedSubId,
                imsConnected = imsConn || item.imsConnected,
                volteCapable = volteFromCaps || item.volteCapable,
                isPreferredDataSim = overlay.preferredDataPhoneId?.let { it == item.phoneId } ?: item.isPreferredDataSim
            )
        }
    }

    /**
     * Reads recent call voice codecs using Android native tag filtering (`logcat -s`) in an
     * isolated process (typically ~5x faster than full buffer grep with zero data loss).
     */
    suspend fun collectRecentCallCodecs(limit: Int = 10): List<CallCodecRecord> {
        val cmd = """
            logcat -b radio -d -s VoiceCallSessionStats:V PersistAtomsStorage:V ImsPhoneCallTracker:V 2>/dev/null | grep -E "Time per codec|codec_bitmask|main_codec_quality|isWifi:" | tail -n 120
        """.trimIndent()
        val res = RootShell.execIsolated(cmd, timeoutMs = 8_000L)
        if (!res.isSuccess || res.stdout.isBlank()) return emptyList()
        return parseCallCodecRecords(res.stdout).take(limit)
    }

    internal fun parseImsOverlay(phoneSec: String, connSec: String): ImsOverlay {
        val prefDataPhone = PREF_DATA_PHONE_REGEX.find(phoneSec)?.groupValues?.get(1)?.toIntOrNull()
        val activeImsSubIds = IMS_ACTIVE_SUB_REGEX.findAll(connSec)
            .mapNotNull { it.groupValues[1].toIntOrNull() }
            .toSet()
        val phoneSubIdMap = parsePhoneSubAndVolte(phoneSec)
        return ImsOverlay(
            preferredDataPhoneId = prefDataPhone,
            phoneSubVolteMap = phoneSubIdMap,
            activeImsSubIds = activeImsSubIds
        )
    }

    internal fun parseLiveNetworkInfo(raw: String): List<SimLiveNetworkInfo> {
        val propsSec = sectionBetween(raw, "===PROPS===", "===REG===")
        val regEndMarker = when {
            raw.contains("===ISUB===") -> "===ISUB==="
            raw.contains("===PHONE===") -> "===PHONE==="
            else -> "===END==="
        }
        val regSec = sectionBetween(raw, "===REG===", regEndMarker)
        val isubSec = if (raw.contains("===ISUB===")) {
            val end = if (raw.contains("===PHONE===")) "===PHONE===" else "===CONN==="
            sectionBetween(raw, "===ISUB===", end)
        } else {
            ""
        }
        val phoneSec = if (raw.contains("===PHONE===")) {
            sectionBetween(raw, "===PHONE===", "===CONN===")
        } else {
            ""
        }
        val connSec = if (raw.contains("===CONN===")) sectionAfter(raw, "===CONN===") else ""

        val propLines = propsSec.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val opAlphas = propLines.getOrNull(0)?.split(',') ?: emptyList()
        val opNumerics = propLines.getOrNull(1)?.split(',') ?: emptyList()
        val opCountries = propLines.getOrNull(2)?.split(',') ?: emptyList()

        val (defaultDataSubId, isubBySlot) = parseIsubSection(isubSec)
        val imsOverlay = if (phoneSec.isNotEmpty() || connSec.isNotEmpty()) {
            parseImsOverlay(phoneSec, connSec)
        } else {
            null
        }

        val phoneMatches = PHONE_ID_SPLIT.findAll(regSec).toList()
        if (phoneMatches.isEmpty()) return emptyList()

        val list = ArrayList<SimLiveNetworkInfo>(phoneMatches.size)
        for (idx in phoneMatches.indices) {
            val phoneId = phoneMatches[idx].groupValues[1].toIntOrNull() ?: idx
            val start = phoneMatches[idx].range.last + 1
            val end = if (idx + 1 < phoneMatches.size) phoneMatches[idx + 1].range.first else regSec.length
            val block = regSec.substring(start, end)
            val ssLine = block.lines().firstOrNull { it.contains("mServiceState=") } ?: block
            val physLine = block.lines().firstOrNull { it.contains("mPhysicalChannelConfigs=") }.orEmpty()

            val isub = isubBySlot[phoneId]
            val subPair = imsOverlay?.phoneSubVolteMap?.get(phoneId)
            val subId = subPair?.first ?: isub?.subId
            val volteFromCaps = subPair?.second ?: false

            val bwList = BW_REGEX.find(ssLine)?.groupValues?.get(1)
                ?.split(',')
                ?.mapNotNull { it.trim().toIntOrNull() }
                .orEmpty()

            val physBwList = PHYS_CH_BW_REGEX.findAll(physLine)
                .mapNotNull { it.groupValues[1].toIntOrNull() }
                .filter { it > 0 }
                .toList()

            val channelNumber = CHANNEL_NUMBER_REGEX.find(ssLine)?.groupValues?.get(1)
                ?.toIntOrNull()
                ?.takeIf { it > 0 }

            val usingCa = USING_CA_REGEX.findAll(ssLine).any { it.groupValues[1] == "true" } ||
                physBwList.size > 1 ||
                bwList.size > 1

            val opName = opAlphas.getOrNull(phoneId)?.takeIf { it.isNotBlank() }
                ?: OP_LONG_REGEX.find(ssLine)?.groupValues?.get(1)?.trim()?.takeIf { it != "null" }
                ?: "Unknown"

            val mccMnc = opNumerics.getOrNull(phoneId)?.trim()?.takeIf { it.isNotBlank() }
                ?: isub?.mccMnc.orEmpty()
            val countryIso = opCountries.getOrNull(phoneId)?.trim()?.lowercase()?.takeIf { it.isNotBlank() }
                ?: isub?.countryIso.orEmpty()

            val vops = VOPS_REGEX.findAll(ssLine).mapNotNull { it.groupValues[1].toIntOrNull() }.maxOrNull() ?: 0
            val imsConnected = (subId != null && imsOverlay?.activeImsSubIds?.contains(subId) == true) ||
                volteFromCaps ||
                vops == 2
            val isPrefData = when {
                imsOverlay?.preferredDataPhoneId != null -> imsOverlay.preferredDataPhoneId == phoneId
                defaultDataSubId != null && subId != null -> defaultDataSubId == subId
                else -> false
            }

            list.add(
                SimLiveNetworkInfo(
                    phoneId = phoneId,
                    subId = subId,
                    slotIndex = phoneId,
                    operatorName = opName,
                    mccMnc = mccMnc,
                    countryIso = countryIso,
                    voiceRegState = VOICE_REG_REGEX.find(ssLine)?.groupValues?.get(1) ?: "UNKNOWN",
                    dataRegState = DATA_REG_REGEX.find(ssLine)?.groupValues?.get(1) ?: "UNKNOWN",
                    voiceRat = RIL_VOICE_RAT_REGEX.find(ssLine)?.groupValues?.get(1) ?: "Unknown",
                    dataRat = RIL_DATA_RAT_REGEX.find(ssLine)?.groupValues?.get(1) ?: "Unknown",
                    bandwidthsKhz = bwList,
                    isEnDcAvailable = ENDC_AVAIL_REGEX.findAll(ssLine).any { it.groupValues[1] == "true" },
                    isNrAvailable = NR_AVAIL_REGEX.findAll(ssLine).any { it.groupValues[1] == "true" },
                    isDcNrRestricted = DCNR_RESTR_REGEX.findAll(ssLine).any { it.groupValues[1] == "true" },
                    vopsSupport = vops,
                    imsConnected = imsConnected,
                    volteCapable = volteFromCaps || vops == 2,
                    vowifiRegistered = IWLAN_HOME_REGEX.containsMatchIn(ssLine),
                    isPreferredDataSim = isPrefData,
                    channelNumber = channelNumber,
                    isUsingCarrierAggregation = usingCa,
                    physicalChannelBandwidthsKhz = physBwList
                )
            )
        }
        return list.sortedBy { it.phoneId }
    }

    internal fun parseCallCodecRecords(logText: String): List<CallCodecRecord> {
        data class CallCtx(val slot: Int, val netType: Int, val isWifi: Boolean)

        val records = ArrayList<CallCodecRecord>()
        var latestCall: CallCtx? = null
        var pendingTimes: List<Long> = emptyList()
        var pendingBitmask: Long? = null
        var pendingTimestamp = ""

        for (rawLine in logText.lines()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue

            RADIO_IMS_CALL_LINE.find(line)?.let { m ->
                latestCall = CallCtx(
                    slot = m.groupValues[2].toIntOrNull() ?: 0,
                    netType = m.groupValues[3].toIntOrNull() ?: 0,
                    isWifi = m.groupValues[4] == "Y"
                )
                return@let
            }

            RADIO_TIME_LINE.find(line)?.let { m ->
                pendingTimestamp = m.groupValues[1]
                pendingTimes = m.groupValues[2].split(',')
                    .mapNotNull { it.trim().toLongOrNull() }
                return@let
            }

            RADIO_BITMASK_LINE.find(line)?.let { m ->
                pendingTimestamp = m.groupValues[1]
                pendingBitmask = m.groupValues[2].toLongOrNull()
                return@let
            }

            RADIO_MAIN_QUAL_LINE.find(line)?.let { m ->
                val ts = m.groupValues[1]
                val mainQ = m.groupValues[2].toIntOrNull() ?: 0
                val bitmask = pendingBitmask ?: 0L
                val decoded = decodeCodecBitmask(bitmask, mainQ)
                records.add(
                    CallCodecRecord(
                        timestamp = pendingTimestamp.ifEmpty { ts },
                        slot = latestCall?.slot,
                        isWifi = latestCall?.isWifi ?: false,
                        networkType = latestCall?.netType ?: 0,
                        codecLabel = decoded.first,
                        shortLabel = decoded.second,
                        sampleRateKhz = decoded.third,
                        isHighBandwidth = decoded.third >= 32,
                        codecBitmask = bitmask,
                        mainCodecQuality = mainQ,
                        timePerQualityMs = pendingTimes
                    )
                )
                pendingBitmask = null
                pendingTimes = emptyList()
            }
        }
        return records.reversed()
    }

    /**
     * Maps AOSP TelephonyProto AudioCodec bitmask + mainCodecQuality to human labels.
     * Returns Triple(fullLabel, shortLabel, sampleRateKhz).
     */
    internal fun decodeCodecBitmask(bitmask: Long, mainQuality: Int): Triple<String, String, Int> {
        return when {
            (bitmask and (1L shl 20)) != 0L -> Triple("EVS-FB (48 kHz Fullband)", "EVS-FB 48k", 48)
            (bitmask and (1L shl 19)) != 0L -> Triple("EVS-SWB (32 kHz Super-WB)", "EVS-SWB 32k", 32)
            (bitmask and (1L shl 18)) != 0L -> Triple("EVS-WB (16 kHz HD)", "EVS-WB 16k", 16)
            (bitmask and (1L shl 17)) != 0L -> Triple("EVS-NB (8 kHz)", "EVS-NB", 8)
            (bitmask and (1L shl 2)) != 0L -> Triple("AMR-WB (16 kHz HD)", "AMR-WB 16k", 16)
            (bitmask and (1L shl 1)) != 0L -> Triple("AMR-NB (8 kHz)", "AMR-NB", 8)
            mainQuality >= 3 -> Triple("Fullband / Super-WB", "SWB/FB", 32)
            mainQuality == 2 -> Triple("HD Voice (Wideband 16 kHz)", "HD 16k", 16)
            mainQuality == 1 -> Triple("Standard Voice (Narrowband 8 kHz)", "NB 8k", 8)
            else -> Triple("Unknown Codec (bitmask=$bitmask)", "Unknown", 0)
        }
    }

    fun buildSafeDiagnosticReport(
        snapshots: List<SimSlotSnapshot>,
        recentCalls: List<CallCodecRecord>,
        hwBands: HardwareBandCapabilities? = null
    ): String = buildString {
        appendLine("# Modem Studio Diagnostic Report")
        appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})")
        appendLine("Android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
        if (hwBands != null) {
            appendLine("HW LTE Bands (${hwBands.lteBands.size}): ${hwBands.lteBands.joinToString(", ") { "B$it" }}")
            appendLine("HW NR5G Bands (${hwBands.nr5gBands.size}): ${hwBands.nr5gBands.joinToString(", ") { "n$it" }}")
        }
        appendLine()

        for (snap in snapshots) {
            appendLine("## SIM ${snap.slot + 1} (sub${snap.slot})")
            val act = snap.activeConfig?.active
            appendLine("- Active MBN: ${act?.description ?: "None"} (${act?.versionHex ?: "N/A"})")
            snap.originalBackup?.let { bk ->
                appendLine("- Saved Original: ${bk.profile.description} (${bk.profile.versionHex})")
            }
            snap.activeAnalysis?.let { a ->
                appendLine("- Max Voice Codec: ${a.maxCodec.label}")
                appendLine("- VoWiFi ePDG: ${if (a.hasDynamicEpdg) "Dynamic (3GPP SIM)" else "Static (${a.staticEpdgFqdn})"}")
                appendLine("- IMS Domains: ${if (a.hasDynamicDomains) "Dynamic" else a.hardcodedDomains.joinToString()}")
                appendLine("- 5G Policy/DSS/NRCA: policy=${a.has5gPolicy}, dss=${a.dssEnabled}, nrca=${a.hasNrcaCombos}")
            }
            snap.liveNetwork?.let { n ->
                appendLine("- Carrier: ${n.operatorName} (${n.mccMnc}, ${n.countryIso.uppercase()})")
                appendLine("- Reg/RAT: voice=${n.voiceRegState}/${n.voiceRat}, data=${n.dataRegState}/${n.dataRat}, ch=${n.channelNumber ?: "—"}, ca=${n.isUsingCarrierAggregation}")
                appendLine("- IMS/VoLTE/VoWiFi: ims=${n.imsConnected}, volte=${n.volteCapable}, vowifi=${n.vowifiRegistered}")
                appendLine("- Tower 5G Flags: isEnDcAvailable=${n.isEnDcAvailable}, isNrAvailable=${n.isNrAvailable}, isDcNrRestricted=${n.isDcNrRestricted}")
            }
            snap.nasStatus?.let { nas: NasSubStatus ->
                appendLine("- Modem NAS: mode=${nas.modePrefHex} ${nas.rats}, endc=${nas.endcEnabled}, nr5g_disable=${nas.nr5gDisableMode}")
                appendLine("- NR5G NSA Pref Bands: ${nas.nr5gNsaBands.size} bands (n78=${78 in nas.nr5gNsaBands})")
                val ca = nas.caInfo
                if (ca != null && ca.allCarriers.isNotEmpty()) {
                    val caDesc = ca.allCarriers.joinToString(" + ") { c ->
                        val role = if (c.isPrimary) "PCC" else "SCC${c.idx}"
                        "$role:${c.band}(${formatBandwidthMhz(c.bwKhz)},ch=${c.earfcn},pci=${c.pci},${c.stateName})"
                    }
                    appendLine("- Live Carriers (${ca.carrierCount}CA, ${formatBandwidthMhz(ca.totalBwKhz)}): $caDesc")
                } else if (nas.rfBands.isNotEmpty()) {
                    val rfDesc = nas.rfBands.joinToString(" + ") { rf ->
                        "${rf.rat}:${rf.band}(${formatBandwidthMhz(rf.bwKhz)},ch=${rf.channel})"
                    }
                    appendLine("- Serving RF: $rfDesc")
                }
                nas.signal?.lte?.let { lte ->
                    appendLine(
                        "- LTE Signal: RSRP=${lte.rsrp ?: "—"} dBm, RSRQ=${lte.rsrq ?: "—"} dB, SINR=${lte.snrDb ?: "—"} dB, RSSI=${lte.rssi ?: "—"} dBm"
                    )
                }
                nas.signal?.nr5g?.let { nr ->
                    appendLine(
                        "- NR5G Signal: RSRP=${nr.rsrp ?: "—"} dBm, RSRQ=${nr.rsrq ?: "—"} dB, SINR=${nr.snrDb ?: "—"} dB"
                    )
                }
            }
            appendLine()
        }

        if (recentCalls.isNotEmpty()) {
            appendLine("## Recent Call Codecs (Redacted)")
            for (c in recentCalls.take(8)) {
                val transport = if (c.isWifi) "VoWiFi" else "VoLTE/Cell"
                appendLine("- ${c.timestamp} | SIM ${(c.slot ?: 0) + 1} | $transport | ${c.codecLabel} (bitmask=${c.codecBitmask})")
            }
        }
    }.let { sanitizeReport(it) }

    internal fun sanitizeReport(text: String): String =
        REDACT_DIGITS_REGEX.replace(text, "[REDACTED]")

    private fun parseIsubSection(isubSec: String): Pair<Int?, Map<Int, IsubSlotEntry>> {
        if (isubSec.isBlank()) return null to emptyMap()
        val defaultDataSub = DEFAULT_DATA_SUB_REGEX.find(isubSec)?.groupValues?.get(1)
            ?.toIntOrNull()
            ?.takeIf { it >= 0 }
        val bySlot = LinkedHashMap<Int, IsubSlotEntry>()
        for (line in isubSec.lines()) {
            if (!line.contains("SubscriptionInfoInternal:")) continue
            val slotIdx = ISUB_SLOT_REGEX.find(line)?.groupValues?.get(1)?.toIntOrNull() ?: continue
            if (slotIdx < 0) continue
            val subId = ISUB_ID_REGEX.find(line)?.groupValues?.get(1)?.toIntOrNull() ?: continue
            val mcc = ISUB_MCC_REGEX.find(line)?.groupValues?.get(1).orEmpty()
            val mnc = ISUB_MNC_REGEX.find(line)?.groupValues?.get(1).orEmpty()
            val iso = ISUB_ISO_REGEX.find(line)?.groupValues?.get(1)?.lowercase().orEmpty()
            val enh4g = ISUB_ENH4G_REGEX.find(line)?.groupValues?.get(1)?.toIntOrNull() == 1
            bySlot.putIfAbsent(
                slotIdx,
                IsubSlotEntry(
                    subId = subId,
                    slotIndex = slotIdx,
                    mccMnc = mcc + mnc,
                    countryIso = iso,
                    enhanced4gEnabled = enh4g
                )
            )
        }
        return defaultDataSub to bySlot
    }

    private fun parsePhoneSubAndVolte(phoneSec: String): Map<Int, Pair<Int?, Boolean>> {
        val map = LinkedHashMap<Int, Pair<Int?, Boolean>>()
        var curSub: Int? = null
        var curPhone: Int? = null
        for (line in phoneSec.lines()) {
            val subM = PHONE_SUB_ID_REGEX.find(line)
            if (subM != null) {
                curSub = subM.groupValues[1].toIntOrNull()
                continue
            }
            val pidM = PHONE_ID_LINE_REGEX.find(line)
            if (pidM != null) {
                curPhone = pidM.groupValues[1].toIntOrNull()
                if (curPhone != null && !map.containsKey(curPhone)) {
                    map[curPhone] = curSub to false
                }
                continue
            }
            if (line.contains("mMmTelCapabilities=") && curPhone != null) {
                val voiceOn = line.contains("Voice: true", ignoreCase = true)
                val existingSub = map[curPhone]?.first ?: curSub
                map[curPhone] = existingSub to voiceOn
            }
        }
        return map
    }

    private fun sectionBetween(raw: String, startTag: String, endTag: String): String {
        val s = raw.indexOf(startTag)
        if (s < 0) return ""
        val after = s + startTag.length
        val e = raw.indexOf(endTag, after)
        return if (e < 0) raw.substring(after) else raw.substring(after, e)
    }

    private fun sectionAfter(raw: String, startTag: String): String {
        val s = raw.indexOf(startTag)
        return if (s < 0) "" else raw.substring(s + startTag.length)
    }
}
