package com.modemstudio.app.data.auto

import com.modemstudio.app.domain.model.AutoApplyTarget
import com.modemstudio.app.domain.model.ModemProfileSummary
import com.modemstudio.app.domain.model.SimActiveConfig
import com.modemstudio.app.domain.model.SimLiveNetworkInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoApplyPolicyTest {

    @Test
    fun pendingTargetsRespectOncePerBootGuardAndSortBySlot() {
        val t0 = target(0, "id_sa")
        val t1 = target(1, "id_de")
        val targets = mapOf(1 to t1, 0 to t0)

        assertTrue(AutoApplyPolicy.pendingTargetsForBoot(targets, bootCount = -1, handledBootBySub = emptyMap()).isEmpty())
        assertTrue(AutoApplyPolicy.pendingTargetsForBoot(targets, bootCount = 0, handledBootBySub = emptyMap()).isEmpty())

        val pendingFresh = AutoApplyPolicy.pendingTargetsForBoot(
            targets = targets,
            bootCount = 42,
            handledBootBySub = mapOf(0 to 41, 1 to 41)
        )
        assertEquals(listOf(0, 1), pendingFresh.map { it.sub })

        val pendingPartial = AutoApplyPolicy.pendingTargetsForBoot(
            targets = targets,
            bootCount = 42,
            handledBootBySub = mapOf(0 to 42, 1 to 41)
        )
        assertEquals(listOf(1), pendingPartial.map { it.sub })

        val noneLeft = AutoApplyPolicy.pendingTargetsForBoot(
            targets = targets,
            bootCount = 42,
            handledBootBySub = mapOf(0 to 42, 1 to 42)
        )
        assertTrue(noneLeft.isEmpty())
    }

    @Test
    fun readinessAndDecisionsHandleReadyPoweredOffAlreadyActiveAndMissing() {
        val activeEg = activeCfg(0, "id_eg")
        val activeSa = activeCfg(0, "id_sa")
        val liveReady = live(0, subId = 2, mccMnc = "60202", voiceReg = "IN_SERVICE", dataReg = "IN_SERVICE")
        val liveOff = live(1, subId = 1, mccMnc = "", voiceReg = "POWER_OFF", dataReg = "POWER_OFF")

        assertTrue(AutoApplyPolicy.isSlotReadyForAutoSwitch(activeEg, liveReady))
        assertFalse(AutoApplyPolicy.isSlotExplicitlyPoweredOff(liveReady))
        assertTrue(AutoApplyPolicy.isSlotExplicitlyPoweredOff(liveOff))
        assertFalse(AutoApplyPolicy.isSlotReadyForAutoSwitch(activeCfg(1, "id_eg"), liveOff))

        val target0 = target(0, "id_sa")
        val available = setOf("id_eg", "id_sa")

        assertEquals(
            SlotDecision.SWITCH,
            AutoApplyPolicy.decideSlotAction(target0, activeEg, liveReady, available)
        )
        assertEquals(
            SlotDecision.ALREADY_ACTIVE,
            AutoApplyPolicy.decideSlotAction(target0, activeSa, liveReady, available)
        )
        assertEquals(
            SlotDecision.MISSING_PROFILE,
            AutoApplyPolicy.decideSlotAction(target0, activeEg, liveReady, setOf("id_eg"))
        )
        assertEquals(
            SlotDecision.SKIP_INACTIVE,
            AutoApplyPolicy.decideSlotAction(target(1, "id_sa"), activeCfg(1, "id_eg"), liveOff, available)
        )

        assertFalse(AutoApplyPolicy.shouldMarkBootHandled(isBootTrigger = true, decision = SlotDecision.SKIP_INACTIVE))
        assertTrue(AutoApplyPolicy.shouldMarkBootHandled(isBootTrigger = true, decision = SlotDecision.SWITCH))
        assertTrue(AutoApplyPolicy.shouldMarkBootHandled(isBootTrigger = true, decision = SlotDecision.ALREADY_ACTIVE))
        assertTrue(AutoApplyPolicy.shouldMarkBootHandled(isBootTrigger = true, decision = SlotDecision.MISSING_PROFILE))
        assertTrue(AutoApplyPolicy.shouldMarkBootHandled(isBootTrigger = false, decision = SlotDecision.SKIP_INACTIVE))
    }

    private fun target(sub: Int, id: String) = AutoApplyTarget(
        sub = sub,
        id = id,
        description = "TestProfile",
        displayTitle = "Test Profile",
        versionHex = "0x0a0104b0"
    )

    private fun activeCfg(slot: Int, activeId: String) = SimActiveConfig(
        sub = slot,
        slot = slot,
        error = 0,
        active = ModemProfileSummary(
            id = activeId,
            description = activeId,
            version = 0x0A0104B0L,
            versionHex = "0x0a0104b0",
            size = 53192L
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
        voiceRat = "LTE",
        dataRat = "LTE",
        bandwidthsKhz = emptyList(),
        isEnDcAvailable = false,
        isNrAvailable = false,
        isDcNrRestricted = false,
        vopsSupport = 2,
        imsConnected = mccMnc.isNotBlank(),
        volteCapable = mccMnc.isNotBlank(),
        vowifiRegistered = false,
        isPreferredDataSim = slot == 0
    )
}
