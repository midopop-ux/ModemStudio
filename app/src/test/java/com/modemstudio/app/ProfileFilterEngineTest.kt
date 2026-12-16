package com.modemstudio.app.domain

import com.modemstudio.app.domain.model.EnrichedProfile
import com.modemstudio.app.domain.model.MaxAudioCodec
import com.modemstudio.app.domain.model.MbnAnalysis
import com.modemstudio.app.domain.model.ModemProfileSummary
import com.modemstudio.app.domain.model.ProfileFilter
import com.modemstudio.app.domain.model.SimLiveNetworkInfo
import org.junit.Assert.assertEquals
import org.junit.Test

class ProfileFilterEngineTest {

    @Test
    fun codecFiltersSeparate16kCapAndEvs32kPlusCleanly() {
        val amrWb = profile("1", "AMR-WB Profile", maxCodec = MaxAudioCodec.AMR_WB)
        val evsWb = profile("2", "EVS-WB Profile", maxCodec = MaxAudioCodec.EVS_WB)
        val evsSwb = profile("3", "EVS-SWB Profile", maxCodec = MaxAudioCodec.EVS_SWB)
        val evsFb = profile("4", "EVS-FB Profile", maxCodec = MaxAudioCodec.EVS_FB)
        val modDef = profile("5", "Default Profile", maxCodec = MaxAudioCodec.MODEM_DEFAULT)
        val unk = profile("6", "Unknown Profile", maxCodec = MaxAudioCodec.UNKNOWN)

        val cap16k = ProfileFilterEngine.filterAndSort(
            profiles = listOf(amrWb, evsWb, evsSwb, evsFb, modDef, unk),
            query = "",
            filter = ProfileFilter.CAP_16KHZ,
            targetLive = null,
            activeProfileIds = emptySet()
        )
        assertEquals(listOf("1", "2"), cap16k.map { it.summary.id })

        val evsHigh = ProfileFilterEngine.filterAndSort(
            profiles = listOf(amrWb, evsWb, evsSwb, evsFb, modDef, unk),
            query = "",
            filter = ProfileFilter.EVS_HIGH,
            targetLive = null,
            activeProfileIds = emptySet()
        )
        assertEquals(listOf("4", "3"), evsHigh.map { it.summary.id })
    }

    @Test
    fun featureFiltersMatchVowifi5gAndVolteAccurately() {
        val full5g = profile(
            id = "sa",
            desc = "SAfrica-VoLTE-Vodafone",
            relPath = "EU/Vodafone/VoLTE/SAfrica",
            hasDynamicEpdg = true,
            vowifiConfigPresent = true,
            volteEnabled = true,
            has5gPolicy = true,
            dssEnabled = true
        )
        val staticVowifi = profile(
            id = "st",
            desc = "Static-Vodafone",
            hasDynamicEpdg = false,
            vowifiConfigPresent = true,
            volteEnabled = false,
            has5gPolicy = false
        )

        assertEquals(
            listOf("sa"),
            ProfileFilterEngine.filterAndSort(listOf(full5g, staticVowifi), "", ProfileFilter.VOWIFI, null, emptySet())
                .map { it.summary.id }
        )
        assertEquals(
            listOf("sa"),
            ProfileFilterEngine.filterAndSort(listOf(full5g, staticVowifi), "", ProfileFilter.FIVE_G, null, emptySet())
                .map { it.summary.id }
        )
        assertEquals(
            listOf("sa"),
            ProfileFilterEngine.filterAndSort(listOf(full5g, staticVowifi), "", ProfileFilter.VOLTE, null, emptySet())
                .map { it.summary.id }
        )
    }

    @Test
    fun countryAndCarrierFiltersMatchWholeWordsWithoutFalseSubstrings() {
        val vfEg = profile("eg1", "EG_Commercial", relPath = "AF/Vodafone/Commercial/EG")
        val legacyBe = profile("be1", "Belgium_Legacy", relPath = "EU/Proximus/Commercial/BE")
        val legacyDesc = profile("leg1", "LegacyCarrier", relPath = "EU/Legacy/Commercial/DE")
        val vfDe = profile("de1", "Vodafone_DE", relPath = "EU/Vodafone/Commercial/DE")

        val egMatches = ProfileFilterEngine.filterAndSort(
            profiles = listOf(vfEg, legacyBe, legacyDesc, vfDe),
            query = "",
            filter = ProfileFilter.MY_COUNTRY,
            targetLive = live("Vodafone EG", "eg"),
            activeProfileIds = emptySet()
        ).map { it.summary.id }
        assertEquals(listOf("eg1"), egMatches)

        val carrierMatches = ProfileFilterEngine.filterAndSort(
            profiles = listOf(vfEg, legacyBe, vfDe),
            query = "",
            filter = ProfileFilter.SAME_CARRIER,
            targetLive = live("Vodafone EG", "eg"),
            activeProfileIds = emptySet()
        ).map { it.summary.id }.toSet()
        assertEquals(setOf("eg1", "de1"), carrierMatches)
    }

    @Test
    fun querySearchMatchesFormattedTitleDescriptionVersionAndPath() {
        val p1 = profile("1", "SAfrica-VoLTE-Vodafone", versionHex = "0x0a0104b0", relPath = "EU/Vodafone/VoLTE/SAfrica")
        val p2 = profile("2", "EG_Commercial", versionHex = "0x0a0104e1", relPath = "AF/Vodafone/Commercial/EG")

        assertEquals(
            listOf("1"),
            ProfileFilterEngine.filterAndSort(listOf(p1, p2), "south africa", ProfileFilter.ALL, null, emptySet())
                .map { it.summary.id }
        )
        assertEquals(
            listOf("2"),
            ProfileFilterEngine.filterAndSort(listOf(p1, p2), "04E1", ProfileFilter.ALL, null, emptySet())
                .map { it.summary.id }
        )
        assertEquals(
            listOf("2"),
            ProfileFilterEngine.filterAndSort(listOf(p1, p2), "commercial/eg", ProfileFilter.ALL, null, emptySet())
                .map { it.summary.id }
        )
    }

    @Test
    fun pinnedProfilesSortAfterActiveAndRespectActiveFiltersAndQuery() {
        val active = profile("act", "EG_Commercial", relPath = "AF/Vodafone/Commercial/EG")
        val pinned = profile("pin", "SAfrica-VoLTE-Vodafone", relPath = "EU/Vodafone/VoLTE/SAfrica", has5gPolicy = true)
        val alphaFirst = profile("aaa", "A_First_Vodafone", relPath = "EU/Vodafone/Commercial/DE", has5gPolicy = false)

        val allSorted = ProfileFilterEngine.filterAndSort(
            profiles = listOf(alphaFirst, pinned, active),
            query = "",
            filter = ProfileFilter.ALL,
            targetLive = null,
            activeProfileIds = setOf("act"),
            pinnedProfileIds = setOf("pin")
        ).map { it.summary.id }
        assertEquals(listOf("act", "pin", "aaa"), allSorted)

        // When filtering by 5G, non-matching profiles are excluded; matching pinned profile stays visible
        val filtered5g = ProfileFilterEngine.filterAndSort(
            profiles = listOf(alphaFirst, pinned, active),
            query = "",
            filter = ProfileFilter.FIVE_G,
            targetLive = null,
            activeProfileIds = setOf("act"),
            pinnedProfileIds = setOf("pin", "aaa")
        ).map { it.summary.id }
        assertEquals(listOf("pin"), filtered5g)

        // When searching, pinned profile that does not match query is filtered out
        val searchOut = ProfileFilterEngine.filterAndSort(
            profiles = listOf(alphaFirst, pinned, active),
            query = "germany",
            filter = ProfileFilter.ALL,
            targetLive = null,
            activeProfileIds = setOf("act"),
            pinnedProfileIds = setOf("pin")
        ).map { it.summary.id }
        assertEquals(listOf("aaa"), searchOut)
    }

    private fun profile(
        id: String,
        desc: String,
        versionHex: String = "0x0a0104b0",
        relPath: String = "EU/Test/Commercial/$desc",
        maxCodec: MaxAudioCodec = MaxAudioCodec.AMR_WB,
        volteEnabled: Boolean = true,
        vowifiConfigPresent: Boolean = true,
        hasDynamicEpdg: Boolean = true,
        has5gPolicy: Boolean = false,
        dssEnabled: Boolean = false
    ) = EnrichedProfile(
        summary = ModemProfileSummary(
            id = id,
            description = desc,
            version = 0x0A0104B0L,
            versionHex = versionHex,
            size = 53192L
        ),
        analysis = MbnAnalysis(
            relativePath = relPath,
            fullPath = "/vendor/$relPath/mcfg_sw.mbn",
            fileSize = 53192L,
            mcfgVersion = 0x0A0104B0L,
            nvCount = 10,
            efsCount = 20,
            audioProfileRaw = null,
            hasEvsSection = false,
            evsBandwidthCode = null,
            evsBitrate = null,
            maxCodec = maxCodec,
            volteEnabled = volteEnabled,
            vowifiConfigPresent = vowifiConfigPresent,
            hardcodedDomains = emptyList(),
            hasDynamicDomains = true,
            hasDynamicEpdg = hasDynamicEpdg,
            staticEpdgFqdn = if (hasDynamicEpdg) null else "epdg.example.org",
            has5gPolicy = has5gPolicy,
            dssEnabled = dssEnabled,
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

    private fun live(operatorName: String, countryIso: String) = SimLiveNetworkInfo(
        phoneId = 0,
        subId = 2,
        slotIndex = 0,
        operatorName = operatorName,
        mccMnc = "60202",
        countryIso = countryIso,
        voiceRegState = "IN_SERVICE",
        dataRegState = "IN_SERVICE",
        voiceRat = "LTE",
        dataRat = "LTE",
        bandwidthsKhz = listOf(20000),
        isEnDcAvailable = false,
        isNrAvailable = false,
        isDcNrRestricted = false,
        vopsSupport = 2,
        imsConnected = true,
        volteCapable = true,
        vowifiRegistered = true,
        isPreferredDataSim = true
    )
}
