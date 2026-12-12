package com.modemstudio.app.domain.model

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SimSlotSnapshotTest {

    @Test
    fun detectsActiveSimVsDisabledPhysicalSimAndEmptyTray() {
        val activeSim = SimSlotSnapshot(
            slot = 0,
            activeConfig = activeCfg(0),
            activeAnalysis = null,
            liveNetwork = live(
                slot = 0,
                subId = 2,
                mccMnc = "60202",
                voiceReg = "IN_SERVICE",
                dataReg = "IN_SERVICE"
            ),
            nasStatus = null,
            originalBackup = null
        )
        assertTrue(activeSim.hasActiveSim)

        val disabledPhysicalSim = SimSlotSnapshot(
            slot = 1,
            activeConfig = activeCfg(1),
            activeAnalysis = null,
            liveNetwork = live(
                slot = 1,
                subId = 1,
                mccMnc = "",
                voiceReg = "POWER_OFF",
                dataReg = "POWER_OFF"
            ),
            nasStatus = null,
            originalBackup = null
        )
        assertFalse(disabledPhysicalSim.hasActiveSim)

        val emptyTrayOutOfService = SimSlotSnapshot(
            slot = 1,
            activeConfig = activeCfg(1),
            activeAnalysis = null,
            liveNetwork = live(
                slot = 1,
                subId = null,
                mccMnc = "",
                voiceReg = "OUT_OF_SERVICE",
                dataReg = "OUT_OF_SERVICE"
            ),
            nasStatus = null,
            originalBackup = null
        )
        assertFalse(emptyTrayOutOfService.hasActiveSim)

        val noTelephonyWithValidActiveCfg = SimSlotSnapshot(
            slot = 0,
            activeConfig = activeCfg(0, error = 0),
            activeAnalysis = null,
            liveNetwork = null,
            nasStatus = null,
            originalBackup = null
        )
        assertTrue(noTelephonyWithValidActiveCfg.hasActiveSim)

        val noTelephonyAndNoActiveCfg = SimSlotSnapshot(
            slot = 1,
            activeConfig = SimActiveConfig(1, 1, -1, null, null),
            activeAnalysis = null,
            liveNetwork = null,
            nasStatus = null,
            originalBackup = null
        )
        assertFalse(noTelephonyAndNoActiveCfg.hasActiveSim)
    }

    private fun activeCfg(slot: Int, error: Int = 0) = SimActiveConfig(
        sub = slot,
        slot = slot,
        error = error,
        active = ModemProfileSummary(
            id = "abcd",
            description = "EG_Commercial",
            version = 0x0A0104E1L,
            versionHex = "0x0a0104e1",
            size = 58788L
        ),
        pending = null
    )

    private fun live(
        slot: Int,
        subId: Int?,
        mccMnc: String,
        voiceReg: String,
        dataReg: String
    ) = SimLiveNetworkInfo(
        phoneId = slot,
        subId = subId,
        slotIndex = slot,
        operatorName = if (mccMnc.isNotBlank()) "Vodafone" else "",
        mccMnc = mccMnc,
        countryIso = if (mccMnc.isNotBlank()) "eg" else "",
        voiceRegState = voiceReg,
        dataRegState = dataReg,
        voiceRat = if (voiceReg == "IN_SERVICE") "LTE" else "Unknown",
        dataRat = if (dataReg == "IN_SERVICE") "LTE" else "Unknown",
        bandwidthsKhz = emptyList(),
        isEnDcAvailable = false,
        isNrAvailable = false,
        isDcNrRestricted = false,
        vopsSupport = 0,
        imsConnected = mccMnc.isNotBlank(),
        volteCapable = mccMnc.isNotBlank(),
        vowifiRegistered = false,
        isPreferredDataSim = slot == 0
    )
}
