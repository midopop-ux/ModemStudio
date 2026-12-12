package com.modemstudio.app.domain

import com.modemstudio.app.domain.model.EnrichedProfile
import com.modemstudio.app.domain.model.MaxAudioCodec
import com.modemstudio.app.domain.model.MbnAnalysis
import com.modemstudio.app.domain.model.ModemProfileSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileDiffEngineTest {

    @Test
    fun detectsCodecDomain5gNvAndEfsDifferences() {
        val profA = EnrichedProfile(
            summary = ModemProfileSummary(
                id = "aaaa",
                description = "EG_Commercial",
                version = 0x0A0104E1L,
                versionHex = "0x0a0104e1",
                size = 58788L
            ),
            analysis = MbnAnalysis(
                relativePath = "AF/Vodafone/Commercial/EG",
                fullPath = null,
                fileSize = 58788L,
                mcfgVersion = 0x0A0104E1L,
                nvCount = 2,
                efsCount = 2,
                audioProfileRaw = null,
                hasEvsSection = false,
                evsBandwidthCode = null,
                evsBitrate = null,
                maxCodec = MaxAudioCodec.MODEM_DEFAULT,
                volteEnabled = true,
                vowifiConfigPresent = true,
                hardcodedDomains = listOf("epdg.epc.mnc002.mcc602.pub.3gppnetwork.org"),
                hasDynamicDomains = false,
                hasDynamicEpdg = false,
                staticEpdgFqdn = "epdg.epc.mnc002.mcc602.pub.3gppnetwork.org",
                has5gPolicy = false,
                dssEnabled = false,
                hasXToNr = false,
                hasNrcaCombos = false,
                hasVonrSupport = false,
                ratAcqOrder = listOf("NR5G", "LTE", "WCDMA"),
                carrierPolicyXml = null,
                nvItemsHex = mapOf(10 to "07001f00", 6850 to "070f"),
                efsSizes = mapOf("/nv/item_files/ims/ims_operation_mode" to 2, "/sd/rat_acq_order" to 10),
                warnings = emptyList()
            )
        )

        val profB = EnrichedProfile(
            summary = ModemProfileSummary(
                id = "bbbb",
                description = "SAfrica-VoLTE-Vodafone",
                version = 0x0A0104B0L,
                versionHex = "0x0a0104b0",
                size = 53192L
            ),
            analysis = MbnAnalysis(
                relativePath = "EU/Vodafone/VoLTE/SAfrica",
                fullPath = null,
                fileSize = 53192L,
                mcfgVersion = 0x0A0104B0L,
                nvCount = 2,
                efsCount = 2,
                audioProfileRaw = "AMR_1_104;AMR_0_102",
                hasEvsSection = false,
                evsBandwidthCode = null,
                evsBitrate = null,
                maxCodec = MaxAudioCodec.AMR_WB,
                volteEnabled = true,
                vowifiConfigPresent = true,
                hardcodedDomains = emptyList(),
                hasDynamicDomains = true,
                hasDynamicEpdg = true,
                staticEpdgFqdn = null,
                has5gPolicy = true,
                dssEnabled = true,
                hasXToNr = true,
                hasNrcaCombos = false,
                hasVonrSupport = true,
                ratAcqOrder = listOf("NR5G", "LTE", "GSM"),
                carrierPolicyXml = "<policy/>",
                nvItemsHex = mapOf(10 to "07001f00", 4228 to "0700"),
                efsSizes = mapOf("/policyman/carrier_policy.xml" to 1372, "/sd/rat_acq_order" to 11),
                warnings = emptyList()
            )
        )

        val diff = ProfileDiffEngine.diff(profA, profB)
        assertFalse(diff.identicalMbnUnavailable)
        assertTrue(diff.removedDomains.contains("epdg.epc.mnc002.mcc602.pub.3gppnetwork.org"))
        assertTrue(diff.addedDomains.isEmpty())

        val codecDiff = diff.summaryChanges.first { it.label == "Max Voice Codec" }
        assertTrue(codecDiff.changed)
        assertEquals(MaxAudioCodec.MODEM_DEFAULT.label, codecDiff.valueA)
        assertEquals(MaxAudioCodec.AMR_WB.label, codecDiff.valueB)

        val dssDiff = diff.summaryChanges.first { it.label == "5G DSS" }
        assertTrue(dssDiff.changed)
        assertEquals("No", dssDiff.valueA)
        assertEquals("Yes", dssDiff.valueB)

        val epdgDiff = diff.summaryChanges.first { it.label == "VoWiFi ePDG Mode" }
        assertTrue(epdgDiff.changed)
        assertEquals("Static (epdg.epc.mnc002.mcc602.pub.3gppnetwork.org)", epdgDiff.valueA)
        assertEquals("Dynamic (3GPP SIM)", epdgDiff.valueB)

        assertEquals(listOf(4228, 6850), diff.nvChanges.map { it.nvId })
        assertEquals(
            listOf("/nv/item_files/ims/ims_operation_mode", "/policyman/carrier_policy.xml", "/sd/rat_acq_order"),
            diff.efsChanges.map { it.path }
        )
    }
}
