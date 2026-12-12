package com.modemstudio.app.domain

import com.modemstudio.app.domain.model.EnrichedProfile
import com.modemstudio.app.domain.model.MaxAudioCodec
import com.modemstudio.app.domain.model.MbnAnalysis
import com.modemstudio.app.domain.model.ModemProfileSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProfileFormatterTest {

    @Test
    fun formatsCommonQualcommPathsToReadableCarrierAndCountry() {
        val safrica = enriched("SAfrica-VoLTE-Vodafone", "EU/Vodafone/VoLTE/SAfrica")
        val fSafrica = ProfileFormatter.format(safrica)
        assertEquals("Vodafone · South Africa", fSafrica.title)
        assertEquals("SAfrica-VoLTE-Vodafone", fSafrica.subtitle)
        assertEquals("South Africa", fSafrica.country)
        assertEquals("Vodafone", fSafrica.carrier)

        val vfEg = enriched("EG_Commercial", "AF/Vodafone/Commercial/EG")
        assertEquals("Vodafone · Egypt", ProfileFormatter.format(vfEg).title)

        val modEg = enriched("EG_Commercial", "AF/MOD/Commercial/EG")
        assertEquals("MOD · Egypt", ProfileFormatter.format(modEg).title)

        val orangeEg = enriched("Orange_EG", "AF/Orange/Commercial/EG")
        assertEquals("Orange · Egypt", ProfileFormatter.format(orangeEg).title)
    }

    @Test
    fun formatsUnmatchedProfilesAndDeviceLabelsCleanly() {
        val rawOnly = EnrichedProfile(
            summary = ModemProfileSummary(
                id = "1234",
                description = "ROW_Commercial",
                version = 0x0A010001L,
                versionHex = "0x0a010001",
                size = 40000L
            ),
            analysis = null
        )
        val f = ProfileFormatter.format(rawOnly)
        assertEquals("ROW Commercial", f.title)
        assertEquals("0x0a010001", f.subtitle)
        assertNull(f.country)

        assertEquals("Egypt", ProfileFormatter.countryName("eg"))
        assertEquals("Vodafone", ProfileFormatter.shortCarrierName("vodafone EG"))
        assertEquals("WE", ProfileFormatter.shortCarrierName("WE"))
    }

    private fun enriched(desc: String, relPath: String) = EnrichedProfile(
        summary = ModemProfileSummary(
            id = "abcd",
            description = desc,
            version = 0x0A0104B0L,
            versionHex = "0x0a0104b0",
            size = 53192L
        ),
        analysis = MbnAnalysis(
            relativePath = relPath,
            fullPath = "/vendor/modem_firmware/$relPath/mcfg_sw.mbn",
            fileSize = 53192L,
            mcfgVersion = 0x0A0104B0L,
            nvCount = 1,
            efsCount = 1,
            audioProfileRaw = null,
            hasEvsSection = false,
            evsBandwidthCode = null,
            evsBitrate = null,
            maxCodec = MaxAudioCodec.AMR_WB,
            volteEnabled = true,
            vowifiConfigPresent = true,
            hardcodedDomains = emptyList(),
            hasDynamicDomains = true,
            has5gPolicy = true,
            dssEnabled = false,
            hasXToNr = false,
            hasNrcaCombos = false,
            hasVonrSupport = false,
            ratAcqOrder = emptyList(),
            carrierPolicyXml = null,
            nvItemsHex = emptyMap(),
            efsSizes = emptyMap(),
            warnings = emptyList()
        )
    )
}
