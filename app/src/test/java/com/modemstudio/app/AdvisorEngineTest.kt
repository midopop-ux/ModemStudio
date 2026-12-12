package com.modemstudio.app.domain

import com.modemstudio.app.domain.model.HintSeverity
import com.modemstudio.app.domain.model.MaxAudioCodec
import com.modemstudio.app.domain.model.MbnAnalysis
import com.modemstudio.app.domain.model.ModemProfileSummary
import com.modemstudio.app.domain.model.NasSubStatus
import com.modemstudio.app.domain.model.ProfileFilter
import com.modemstudio.app.domain.model.SimActiveConfig
import com.modemstudio.app.domain.model.SimLiveNetworkInfo
import com.modemstudio.app.domain.model.SimSlotSnapshot
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdvisorEngineTest {

    @Test
    fun emitsOnlyActionable5gWarningsWithoutNoise() {
        val cleanHealthy = snapshot(
            analysis = analysis(maxCodec = MaxAudioCodec.EVS_SWB, hasDynamicEpdg = true),
            nas = nas(rats = listOf("GSM", "UMTS", "LTE", "NR5G"), endcEnabled = false),
            live = live(isEnDcAvailable = false, isDcNrRestricted = false)
        )
        assertTrue(AdvisorEngine.buildHints(listOf(cleanHealthy)).isEmpty())

        val modemDisabled = snapshot(
            nas = nas(rats = listOf("GSM", "UMTS", "LTE"), nr5gDisableMode = 2),
            live = live()
        )
        val hModem = AdvisorEngine.buildHints(listOf(modemDisabled))
        assertTrue(hModem.any { it.id == "sim0_5g_disabled_modem" && it.severity == HintSeverity.WARNING })

        val carrierRestricted = snapshot(
            nas = nas(rats = listOf("GSM", "UMTS", "LTE", "NR5G")),
            live = live(isDcNrRestricted = true)
        )
        val hRestr = AdvisorEngine.buildHints(listOf(carrierRestricted))
        assertTrue(hRestr.any { it.id == "sim0_5g_restricted" && it.severity == HintSeverity.WARNING })
    }

    @Test
    fun warnsForStaticEpdgEvenWhenImsConnectedAndForeignDomainWhenDisconnected() {
        val staticLockSnap = snapshot(
            analysis = analysis(
                hasDynamicDomains = false,
                hardcodedDomains = listOf("epdg.epc.mnc015.mcc234.pub.3gppnetwork.org"),
                hasDynamicEpdg = false,
                staticEpdgFqdn = "epdg.epc.mnc015.mcc234.pub.3gppnetwork.org"
            ),
            live = live(mccMnc = "60202", imsConnected = true)
        )
        val hStatic = AdvisorEngine.buildHints(listOf(staticLockSnap))
            .firstOrNull { it.id.contains("hardcoded_domains") }
        assertTrue(hStatic != null && hStatic.severity == HintSeverity.WARNING)
        assertTrue(hStatic?.suggestedFilter == ProfileFilter.VOWIFI)

        val foreignDisconnectedSnap = snapshot(
            analysis = analysis(
                hasDynamicDomains = false,
                hardcodedDomains = listOf("epdg.epc.mnc015.mcc234.pub.3gppnetwork.org"),
                hasDynamicEpdg = true,
                staticEpdgFqdn = null
            ),
            live = live(mccMnc = "60202", imsConnected = false)
        )
        val hForeign = AdvisorEngine.buildHints(listOf(foreignDisconnectedSnap))
            .firstOrNull { it.id.contains("hardcoded_domains") }
        assertTrue(hForeign != null && hForeign.severity == HintSeverity.WARNING)
        assertTrue(hForeign?.suggestedFilter == ProfileFilter.VOWIFI)
    }

    @Test
    fun avoidsFalseWarningForDynamicEpdgWithEmbeddedConferenceUri() {
        val safricaLike = snapshot(
            analysis = analysis(
                hasDynamicDomains = false,
                hardcodedDomains = listOf("ims.vodacom.co.za"),
                hasDynamicEpdg = true,
                staticEpdgFqdn = null
            ),
            live = live(mccMnc = "60202", imsConnected = true)
        )
        val hints = AdvisorEngine.buildHints(listOf(safricaLike))
        assertFalse(hints.any { it.id.contains("hardcoded_domains") })
        assertTrue(hints.isEmpty())
    }

    private fun analysis(
        maxCodec: MaxAudioCodec = MaxAudioCodec.AMR_WB,
        hasDynamicDomains: Boolean = true,
        hardcodedDomains: List<String> = emptyList(),
        hasDynamicEpdg: Boolean = true,
        staticEpdgFqdn: String? = null
    ) = MbnAnalysis(
        relativePath = "test",
        fullPath = "/vendor/test/mcfg_sw.mbn",
        fileSize = 53192L,
        mcfgVersion = 0x0A0104B0L,
        nvCount = 10,
        efsCount = 20,
        audioProfileRaw = null,
        hasEvsSection = false,
        evsBandwidthCode = null,
        evsBitrate = null,
        maxCodec = maxCodec,
        volteEnabled = true,
        vowifiConfigPresent = true,
        hardcodedDomains = hardcodedDomains,
        hasDynamicDomains = hasDynamicDomains,
        hasDynamicEpdg = hasDynamicEpdg,
        staticEpdgFqdn = staticEpdgFqdn,
        has5gPolicy = true,
        dssEnabled = true,
        hasXToNr = true,
        hasNrcaCombos = false,
        hasVonrSupport = true,
        ratAcqOrder = listOf("NR5G", "LTE"),
        carrierPolicyXml = null,
        nvItemsHex = emptyMap(),
        efsSizes = emptyMap(),
        warnings = emptyList()
    )

    private fun nas(
        rats: List<String> = listOf("GSM", "UMTS", "LTE", "NR5G"),
        nr5gDisableMode: Int = 1,
        endcEnabled: Boolean? = true
    ) = NasSubStatus(
        sub = 0,
        bound = true,
        sspOk = true,
        modePref = 0x5C,
        modePrefHex = "0x005c",
        rats = rats,
        disabledModes = 0,
        disabledModesHex = "0x0000",
        disabledRats = emptyList(),
        nr5gDisableMode = nr5gDisableMode,
        endcEnabled = endcEnabled,
        immediateScgRelease = false,
        nr5gSaBands = listOf(78),
        nr5gNsaBands = listOf(78),
        lteBands = listOf(1, 3, 8)
    )

    private fun live(
        mccMnc: String = "60202",
        isEnDcAvailable: Boolean = false,
        isDcNrRestricted: Boolean = false,
        imsConnected: Boolean = true
    ) = SimLiveNetworkInfo(
        phoneId = 0,
        subId = 2,
        slotIndex = 0,
        operatorName = "Vodafone",
        mccMnc = mccMnc,
        countryIso = "eg",
        voiceRegState = "IN_SERVICE",
        dataRegState = "IN_SERVICE",
        voiceRat = "LTE",
        dataRat = "LTE",
        bandwidthsKhz = listOf(20000),
        isEnDcAvailable = isEnDcAvailable,
        isNrAvailable = false,
        isDcNrRestricted = isDcNrRestricted,
        vopsSupport = 2,
        imsConnected = imsConnected,
        volteCapable = true,
        vowifiRegistered = true,
        isPreferredDataSim = false
    )

    private fun snapshot(
        analysis: MbnAnalysis? = analysis(),
        live: SimLiveNetworkInfo? = live(),
        nas: NasSubStatus? = nas()
    ) = SimSlotSnapshot(
        slot = 0,
        activeConfig = SimActiveConfig(
            0,
            0,
            0,
            ModemProfileSummary(id = "1122", description = "TestProfile", version = 1L, versionHex = "0x01", size = 50000L),
            null
        ),
        activeAnalysis = analysis,
        liveNetwork = live,
        nasStatus = nas,
        originalBackup = null
    )
}
