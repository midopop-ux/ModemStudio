package com.modemstudio.app.data.diagnostics

import com.modemstudio.app.domain.model.CaCarrier
import com.modemstudio.app.domain.model.CaInfo
import com.modemstudio.app.domain.model.HardwareBandCapabilities
import com.modemstudio.app.domain.model.LteSignalInfo
import com.modemstudio.app.domain.model.ModemProfileSummary
import com.modemstudio.app.domain.model.NasSubStatus
import com.modemstudio.app.domain.model.RadioSignalInfo
import com.modemstudio.app.domain.model.SimActiveConfig
import com.modemstudio.app.domain.model.SimSlotSnapshot
import com.modemstudio.app.domain.model.earfcnToLteBand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveDiagnosticsTest {

    @Test
    fun parsesFastRegistryAndIsubAndMergesImsOverlay() {
        val rawFast = """
            ===PROPS===
            Vodafone,Vodafone
            60202,60202
            eg,eg
            ===REG===
              Phone Id=0
                mServiceState={mVoiceRegState=0(IN_SERVICE), mDataRegState=0(IN_SERVICE), mChannelNumber=500, mCellBandwidths=[20000], getRilVoiceRadioTechnology=14(LTE), getRilDataRadioTechnology=14(LTE), isUsingCarrierAggregation=false, dataSpecificInfo=isDcNrRestricted = false isNrAvailable = false isEnDcAvailable = false mVopsSupport = 2}
              Phone Id=1
                mServiceState={mVoiceRegState=0(IN_SERVICE), mDataRegState=0(IN_SERVICE), mChannelNumber=500, mCellBandwidths=[20000, 20000, 10000], getRilVoiceRadioTechnology=14(LTE), getRilDataRadioTechnology=14(LTE), isUsingCarrierAggregation=true, dataSpecificInfo=isDcNrRestricted = false isNrAvailable = false isEnDcAvailable = false mVopsSupport = 2}
                mPhysicalChannelConfigs=[{mConnectionStatus=PrimaryServing,mCellBandwidthDownlinkKhz=20000}, {mConnectionStatus=SecondaryServing,mCellBandwidthDownlinkKhz=20000}, {mConnectionStatus=SecondaryServing,mCellBandwidthDownlinkKhz=10000}]
            ===ISUB===
            defaultDataSubId=1
              [SubscriptionInfoInternal: id=1 simSlotIndex=1 mcc=602 mnc=02 countryIso=eg isEnhanced4GModeEnabled=1]
              [SubscriptionInfoInternal: id=2 simSlotIndex=0 mcc=602 mnc=02 countryIso=eg isEnhanced4GModeEnabled=1]
        """.trimIndent()

        val list = LiveDiagnostics.parseLiveNetworkInfo(rawFast)
        assertEquals(2, list.size)

        val sim0 = list[0]
        assertEquals(0, sim0.phoneId)
        assertEquals(2, sim0.subId)
        assertEquals(500, sim0.channelNumber)
        assertFalse(sim0.isUsingCarrierAggregation)
        assertFalse(sim0.isPreferredDataSim)
        assertTrue(sim0.imsConnected)

        val sim1 = list[1]
        assertEquals(1, sim1.phoneId)
        assertEquals(1, sim1.subId)
        assertTrue(sim1.isPreferredDataSim)
        assertTrue(sim1.isUsingCarrierAggregation)
        assertEquals(listOf(20000, 20000, 10000), sim1.physicalChannelBandwidthsKhz)
        assertEquals(1, earfcnToLteBand(500))

        val overlay = ImsOverlay(
            preferredDataPhoneId = 1,
            phoneSubVolteMap = mapOf(0 to (2 to true), 1 to (1 to false)),
            activeImsSubIds = setOf(1, 2)
        )
        val merged = LiveDiagnostics.mergeImsOverlay(list, overlay)
        assertTrue(merged[0].imsConnected)
        assertTrue(merged[0].volteCapable)
        assertTrue(merged[1].imsConnected)
        assertTrue(merged[1].isPreferredDataSim)
    }

    @Test
    fun diagnosticReportIncludesHwBandsCaAndSignalSafelyRedacted() {
        val nas = NasSubStatus(
            sub = 1,
            bound = true,
            sspOk = true,
            modePref = 0x5c,
            modePrefHex = "0x005c",
            rats = listOf("GSM", "UMTS", "LTE", "NR5G"),
            disabledModes = 0,
            disabledModesHex = "0x0000",
            disabledRats = emptyList(),
            nr5gDisableMode = 0,
            endcEnabled = true,
            immediateScgRelease = false,
            nr5gSaBands = listOf(78),
            nr5gNsaBands = listOf(78),
            lteBands = listOf(1, 3, 8),
            caInfo = CaInfo(
                pcell = CaCarrier(true, 0, 344, 500L, 20000, 120, "B1", 2, "ACTIVATED"),
                scells = listOf(CaCarrier(false, 1, 344, 1850L, 20000, 122, "B3", 2, "ACTIVATED"))
            ),
            signal = RadioSignalInfo(
                lte = LteSignalInfo(rssi = -80, rsrq = -10, rsrp = -108, snrTenth = 85),
                nr5g = null
            )
        )
        val snap = SimSlotSnapshot(
            slot = 1,
            activeConfig = SimActiveConfig(
                1, 1, 0,
                ModemProfileSummary(id = "abcd", description = "SAfrica-VoLTE-Vodafone", version = 1L, versionHex = "0x0a0104b0", size = 53192L),
                null
            ),
            activeAnalysis = null,
            liveNetwork = null,
            nasStatus = nas,
            originalBackup = null
        )
        val hw = HardwareBandCapabilities(lteBands = listOf(1, 3, 8), nr5gBands = listOf(41, 78))
        val report = LiveDiagnostics.buildSafeDiagnosticReport(listOf(snap), emptyList(), hw)

        assertTrue(report.contains("HW LTE Bands (3): B1, B3, B8"))
        assertTrue(report.contains("HW NR5G Bands (2): n41, n78"))
        assertTrue(report.contains("Live Carriers (2CA, 40 MHz): PCC:B1(20 MHz,ch=500,pci=344,ACTIVATED) + SCC1:B3(20 MHz,ch=1850,pci=344,ACTIVATED)"))
        assertTrue(report.contains("LTE Signal: RSRP=-108 dBm, RSRQ=-10 dB, SINR=8.5 dB, RSSI=-80 dBm"))
    }
}
