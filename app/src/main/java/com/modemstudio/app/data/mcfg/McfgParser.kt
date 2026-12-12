package com.modemstudio.app.data.mcfg

import com.modemstudio.app.domain.model.MaxAudioCodec
import com.modemstudio.app.domain.model.MbnAnalysis
import java.nio.charset.StandardCharsets

/**
 * Pure-Kotlin binary parser for Qualcomm signed `mcfg_sw.mbn` files.
 * Zero Android framework imports so it runs directly inside fast JVM unit tests.
 */
object McfgParser {

    private val MCFG_MAGIC = "MCFG".toByteArray(StandardCharsets.US_ASCII)
    private const val ITEM_NV = 1
    private const val ITEM_EFS = 2
    private const val ITEM_EFS_ALT = 4

    private val AUDIO_PROFILE_REGEX = Regex(
        """\*?AudioProfile1\s*=\s*"?([^"\r\n\u0000]+)"?"""
    )
    private val EVS_SECTION_REGEX = Regex(
        """\[QIPCALL:EVS[^\]]*\]([\s\S]{0,600}?)(?=\n\[|\u0000|$)""",
        RegexOption.IGNORE_CASE
    )
    private val BANDWIDTH_REGEX = Regex("""\*?Bandwidth\s*=\s*(-?\d+)""")
    private val BITRATE_REGEX = Regex("""\*?BitRate\s*=\s*(-?\d+)""")
    private val DSS_REGEX = Regex("""carrier:dss_is_enabled["']?\s+initial\s*=\s*["']true["']""", RegexOption.IGNORE_CASE)
    private val IWLAN_BLOCK_REGEX = Regex("""<IWLAN_S2B_CONFIG>([\s\S]*?)</IWLAN_S2B_CONFIG>""", RegexOption.IGNORE_CASE)
    private val STATIC_FQDN_ENABLED_REGEX = Regex("""<static_fqdn_enabled>\s*(TRUE|FALSE)\s*</static_fqdn_enabled>""", RegexOption.IGNORE_CASE)
    private val FQDN_REGEX = Regex("""<fqdn>\s*([^<\s]+)\s*</fqdn>""", RegexOption.IGNORE_CASE)

    private val CARRIER_DOMAIN_REGEX = Regex(
        """\b((?:epdg\.epc|bsf|conf-factory|xcap|ims|hos)[a-z0-9._-]*\.[a-z]{2,}|[a-z0-9._-]+\.(?:ims|epc)\.[a-z0-9._-]+\.3gppnetwork\.org)\b""",
        RegexOption.IGNORE_CASE
    )
    private val DOMAIN_EXCLUSIONS = listOf(
        "digicert", "globalsign", "entrust", "verisign", "thawte",
        "comodoca", "sectigo", "letsencrypt", "example.com", "localhost"
    )

    private val RAT_CODE_MAP = mapOf(
        0x02 to "CDMA",
        0x03 to "GSM",
        0x04 to "EVDO",
        0x05 to "WCDMA",
        0x09 to "LTE",
        0x0B to "TDSCDMA",
        0x0C to "NR5G"
    )

    fun parse(
        bytes: ByteArray,
        relativePath: String? = null,
        fullPath: String? = null
    ): MbnAnalysis? {
        val mcfgOffset = findMcfgHeader(bytes) ?: return null
        if (mcfgOffset + 16 > bytes.size) return null

        val numItems = le32(bytes, mcfgOffset + 8).toInt()
        if (numItems <= 0 || numItems > 10_000) return null

        var mcfgVersion: Long? = null
        var cur = mcfgOffset + 16
        // Standard Qualcomm MBN puts a version TLV (tag=0x1383, len=4) right after the 16B header
        if (cur + 8 <= bytes.size &&
            le16(bytes, cur) == 0x1383 &&
            le16(bytes, cur + 2) == 4
        ) {
            mcfgVersion = le32(bytes, cur + 4)
            cur += 8
        }

        val nvItems = LinkedHashMap<Int, String>()
        val efsSizes = LinkedHashMap<String, Int>()
        val efsPayloads = LinkedHashMap<String, ByteArray>()

        for (i in 0 until numItems) {
            if (cur + 8 > bytes.size) break
            val itemLenLong = le32(bytes, cur)
            if (itemLenLong < 8L || cur + itemLenLong > bytes.size.toLong()) break
            val itemLen = itemLenLong.toInt()
            val itemType = bytes[cur + 4].toInt() and 0xFF
            val bodyStart = cur + 8
            val bodyEnd = cur + itemLen

            if (itemType == ITEM_NV && bodyEnd - bodyStart >= 4) {
                val nvId = le16(bytes, bodyStart)
                val plen = le16(bytes, bodyStart + 2)
                val valStart = bodyStart + 4
                val valEnd = minOf(bodyEnd, valStart + plen)
                nvItems[nvId] = toHex(bytes, valStart, valEnd)
            } else if ((itemType == ITEM_EFS || itemType == ITEM_EFS_ALT) && bodyEnd - bodyStart >= 4) {
                var off = bodyStart
                var fname: String? = null
                var fdata: ByteArray? = null
                while (off + 4 <= bodyEnd) {
                    val st = le16(bytes, off)
                    val sl = le16(bytes, off + 2)
                    val vStart = off + 4
                    val vEnd = vStart + sl
                    if (vEnd > bodyEnd) break
                    if (st == 1) {
                        fname = trimNullAscii(bytes, vStart, vEnd)
                    } else if (st == 2) {
                        fdata = bytes.copyOfRange(vStart, vEnd)
                    }
                    off = vEnd
                }
                if (!fname.isNullOrEmpty() && fdata != null) {
                    efsSizes[fname] = fdata.size
                    efsPayloads[fname] = fdata
                }
            }
            cur += itemLen
        }

        val mcfgBodyText = String(bytes, mcfgOffset, bytes.size - mcfgOffset, StandardCharsets.ISO_8859_1)

        val audioMatch = AUDIO_PROFILE_REGEX.find(mcfgBodyText)
        val audioProfileRaw = audioMatch?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }

        val evsMatch = EVS_SECTION_REGEX.find(mcfgBodyText)
        val hasEvsSection = evsMatch != null
        val evsSectionText = evsMatch?.groupValues?.getOrNull(1).orEmpty()
        val evsBandwidthCode = BANDWIDTH_REGEX.find(evsSectionText)?.groupValues?.getOrNull(1)?.toIntOrNull()
        val evsBitrate = BITRATE_REGEX.find(evsSectionText)?.groupValues?.getOrNull(1)?.toIntOrNull()

        val maxCodec = resolveMaxCodec(audioProfileRaw, evsBandwidthCode)

        val policyEntry = efsPayloads.entries.firstOrNull { (path, _) ->
            path.equals("/policyman/carrier_policy.xml", ignoreCase = true) ||
                path.endsWith("carrier_policy.xml", ignoreCase = true)
        }
        val carrierPolicyXml = policyEntry?.let { (_, data) -> decodeEfsText(data) }?.takeIf { it.isNotBlank() }

        val hardcodedDomains = extractCarrierDomains(mcfgBodyText)
        val hasDynamicDomains = hardcodedDomains.isEmpty()

        val iwlanText = efsPayloads.entries
            .firstOrNull { it.key.contains("iwlan_s2b_config", ignoreCase = true) }
            ?.value
            ?.let(::decodeEfsText)
            ?.takeIf { it.isNotBlank() }
            ?: IWLAN_BLOCK_REGEX.find(mcfgBodyText)?.groupValues?.getOrNull(1)
        val staticFlag = iwlanText?.let { STATIC_FQDN_ENABLED_REGEX.find(it)?.groupValues?.getOrNull(1) }
        val rawFqdn = iwlanText?.let { FQDN_REGEX.find(it)?.groupValues?.getOrNull(1) }
        val epdgStaticEnabled = staticFlag.equals("true", ignoreCase = true)
        val staticEpdgFqdn = if (epdgStaticEnabled) {
            rawFqdn?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        } else {
            null
        }
        val hasDynamicEpdg = !epdgStaticEnabled || staticEpdgFqdn == null

        val volteEnabled = efsSizes.keys.any { k ->
            k.contains("ims_operation_mode", ignoreCase = true) ||
                k.contains("voice_domain_pref", ignoreCase = true) ||
                k.contains("RegistrationConfiguration", ignoreCase = true)
        } || mcfgBodyText.contains("ims_operation_mode", ignoreCase = true)

        val vowifiConfigPresent = efsSizes.keys.any { k ->
            k.contains("wifi_config", ignoreCase = true) ||
                k.contains("IWLAN", ignoreCase = true) ||
                k.contains("epdg", ignoreCase = true)
        } || mcfgBodyText.contains("IWLAN_S2B_CONFIG", ignoreCase = true)

        val has5gPolicy = (carrierPolicyXml != null && Regex("""<include>[^<]*\b5G\b[^<]*</include>""", RegexOption.IGNORE_CASE).containsMatchIn(carrierPolicyXml)) ||
            efsSizes.keys.any { it.contains("nr5g", ignoreCase = true) }

        val dssEnabled = (carrierPolicyXml != null && DSS_REGEX.containsMatchIn(carrierPolicyXml)) ||
            DSS_REGEX.containsMatchIn(mcfgBodyText)

        val hasXToNr = efsSizes.keys.any { it.contains("is_x_to_nr_enabled", ignoreCase = true) }
        val hasNrcaCombos = efsSizes.keys.any { it.contains("cap_control_nrca", ignoreCase = true) }
        val hasVonrSupport = efsSizes.keys.any { it.contains("nr5g_full_voice_support", ignoreCase = true) }

        val ratAcqOrder = efsPayloads["/sd/rat_acq_order"]?.let(::decodeRatAcqOrder).orEmpty()

        val warnings = buildWarnings(
            hasDynamicEpdg = hasDynamicEpdg,
            staticEpdgFqdn = staticEpdgFqdn,
            hasDynamicDomains = hasDynamicDomains,
            hardcodedDomains = hardcodedDomains,
            volteEnabled = volteEnabled
        )

        return MbnAnalysis(
            relativePath = relativePath,
            fullPath = fullPath,
            fileSize = bytes.size.toLong(),
            mcfgVersion = mcfgVersion,
            nvCount = nvItems.size,
            efsCount = efsSizes.size,
            audioProfileRaw = audioProfileRaw,
            hasEvsSection = hasEvsSection,
            evsBandwidthCode = evsBandwidthCode,
            evsBitrate = evsBitrate,
            maxCodec = maxCodec,
            volteEnabled = volteEnabled,
            vowifiConfigPresent = vowifiConfigPresent,
            hardcodedDomains = hardcodedDomains,
            hasDynamicDomains = hasDynamicDomains,
            hasDynamicEpdg = hasDynamicEpdg,
            staticEpdgFqdn = staticEpdgFqdn,
            has5gPolicy = has5gPolicy,
            dssEnabled = dssEnabled,
            hasXToNr = hasXToNr,
            hasNrcaCombos = hasNrcaCombos,
            hasVonrSupport = hasVonrSupport,
            ratAcqOrder = ratAcqOrder,
            carrierPolicyXml = carrierPolicyXml,
            nvItemsHex = nvItems,
            efsSizes = efsSizes,
            warnings = warnings
        )
    }

    private fun resolveMaxCodec(audioProfileRaw: String?, bandwidthCode: Int?): MaxAudioCodec {
        if (audioProfileRaw == null) return MaxAudioCodec.MODEM_DEFAULT

        if (!audioProfileRaw.contains("EVS", ignoreCase = true)) {
            return when {
                audioProfileRaw.contains("AMR_1", ignoreCase = true) -> MaxAudioCodec.AMR_WB
                audioProfileRaw.contains("AMR_0", ignoreCase = true) -> MaxAudioCodec.AMR_NB
                else -> MaxAudioCodec.UNKNOWN
            }
        }

        return when (bandwidthCode) {
            0 -> MaxAudioCodec.EVS_NB
            1, 4 -> MaxAudioCodec.EVS_WB
            2, 5 -> MaxAudioCodec.EVS_SWB
            3, 6 -> MaxAudioCodec.EVS_FB
            else -> MaxAudioCodec.EVS_SWB
        }
    }

    private fun extractCarrierDomains(bodyText: String): List<String> {
        val found = sortedSetOf<String>()
        for (m in CARRIER_DOMAIN_REGEX.findAll(bodyText)) {
            val host = m.groupValues[1].lowercase().trimEnd('.')
            if (host.length < 6) continue
            if (host.startsWith("supl.")) continue
            if (DOMAIN_EXCLUSIONS.any { host.contains(it) }) continue
            found.add(host)
        }
        return found.toList()
    }

    private fun decodeRatAcqOrder(data: ByteArray): List<String> {
        if (data.size < 5) return emptyList()
        val start = if (data[0].toInt() == 0x07) 1 else 0
        if (start + 4 >= data.size) return emptyList()
        val count = data[start + 3].toInt() and 0xFF
        val out = ArrayList<String>(count)
        for (i in 0 until count) {
            val idx = start + 4 + i
            if (idx >= data.size) break
            val code = data[idx].toInt() and 0xFF
            RAT_CODE_MAP[code]?.let { out.add(it) }
        }
        return out
    }

    private fun decodeEfsText(data: ByteArray): String {
        if (data.isEmpty()) return ""
        val off = if (data[0].toInt() == 0x07) 1 else 0
        var end = data.size
        while (end > off && data[end - 1].toInt() == 0) end--
        return String(data, off, end - off, StandardCharsets.UTF_8).trim()
    }

    private fun buildWarnings(
        hasDynamicEpdg: Boolean,
        staticEpdgFqdn: String?,
        hasDynamicDomains: Boolean,
        hardcodedDomains: List<String>,
        volteEnabled: Boolean
    ): List<String> = buildList {
        if (!hasDynamicEpdg && staticEpdgFqdn != null) {
            add("Static ePDG server ($staticEpdgFqdn) — Wi-Fi Calling may require the matching carrier.")
        } else if (!hasDynamicDomains) {
            add("Embeds carrier URI(s): ${hardcodedDomains.take(2).joinToString()}.")
        }
        if (!volteEnabled) {
            add("No explicit VoLTE IMS configuration detected.")
        }
    }

    private fun findMcfgHeader(bytes: ByteArray): Int? {
        if (bytes.size < 24) return null
        val limit = bytes.size - 16
        var i = 0
        while (i <= limit) {
            if (bytes[i] == MCFG_MAGIC[0] &&
                bytes[i + 1] == MCFG_MAGIC[1] &&
                bytes[i + 2] == MCFG_MAGIC[2] &&
                bytes[i + 3] == MCFG_MAGIC[3]
            ) {
                val fmt = le16(bytes, i + 4)
                val cfgType = le16(bytes, i + 6)
                val numItems = le32(bytes, i + 8)
                if (fmt in 1..16 && cfgType in 1..4 && numItems in 1..10_000) {
                    return i
                }
            }
            i++
        }
        return null
    }

    private fun trimNullAscii(bytes: ByteArray, start: Int, end: Int): String {
        var e = end
        while (e > start && bytes[e - 1].toInt() == 0) e--
        return String(bytes, start, e - start, StandardCharsets.US_ASCII)
    }

    private fun le16(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)

    private fun le32(b: ByteArray, off: Int): Long =
        (b[off].toLong() and 0xFFL) or
            ((b[off + 1].toLong() and 0xFFL) shl 8) or
            ((b[off + 2].toLong() and 0xFFL) shl 16) or
            ((b[off + 3].toLong() and 0xFFL) shl 24)

    private fun toHex(b: ByteArray, start: Int, end: Int): String {
        val hex = "0123456789abcdef"
        val sb = StringBuilder((end - start) * 2)
        for (i in start until end) {
            val v = b[i].toInt() and 0xFF
            sb.append(hex[(v ushr 4) and 0xF])
            sb.append(hex[v and 0xF])
        }
        return sb.toString()
    }
}
