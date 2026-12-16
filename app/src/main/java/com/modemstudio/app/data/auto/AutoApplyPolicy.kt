package com.modemstudio.app.data.auto

import com.modemstudio.app.domain.model.AutoApplyTarget
import com.modemstudio.app.domain.model.SimActiveConfig
import com.modemstudio.app.domain.model.SimLiveNetworkInfo

enum class SlotDecision {
    SKIP_INACTIVE,
    ALREADY_ACTIVE,
    MISSING_PROFILE,
    SWITCH
}

/**
 * Pure decision rules for once-per-boot profile auto-apply.
 * Zero Android framework imports so it runs directly inside JVM unit tests.
 */
object AutoApplyPolicy {

    fun pendingTargetsForBoot(
        targets: Map<Int, AutoApplyTarget>,
        bootCount: Int,
        handledBootBySub: Map<Int, Int>
    ): List<AutoApplyTarget> {
        if (bootCount <= 0 || targets.isEmpty()) return emptyList()
        return targets.values
            .filter { it.sub in 0..1 && handledBootBySub[it.sub] != bootCount }
            .sortedBy { it.sub }
    }

    fun isSlotExplicitlyPoweredOff(live: SimLiveNetworkInfo?): Boolean {
        if (live == null) return false
        return live.voiceRegState.equals("POWER_OFF", ignoreCase = true) &&
            live.dataRegState.equals("POWER_OFF", ignoreCase = true) &&
            live.mccMnc.isBlank()
    }

    fun isSlotReadyForAutoSwitch(
        activeCfg: SimActiveConfig?,
        live: SimLiveNetworkInfo?
    ): Boolean {
        if (activeCfg?.active == null || activeCfg.error != 0) return false
        if (live == null || isSlotExplicitlyPoweredOff(live)) return false
        return live.voiceRegState.equals("IN_SERVICE", ignoreCase = true) ||
            live.dataRegState.equals("IN_SERVICE", ignoreCase = true) ||
            live.mccMnc.isNotBlank() ||
            live.subId != null
    }

    fun shouldSkipSlot(
        activeCfg: SimActiveConfig?,
        live: SimLiveNetworkInfo?
    ): Boolean {
        if (isSlotExplicitlyPoweredOff(live)) return true
        return activeCfg?.active == null &&
            (live == null || (live.subId == null && live.mccMnc.isBlank()))
    }

    fun decideSlotAction(
        target: AutoApplyTarget,
        activeCfg: SimActiveConfig?,
        live: SimLiveNetworkInfo?,
        availableProfileIds: Set<String>
    ): SlotDecision {
        if (shouldSkipSlot(activeCfg, live)) {
            return SlotDecision.SKIP_INACTIVE
        }
        if (activeCfg?.active?.id == target.id) {
            return SlotDecision.ALREADY_ACTIVE
        }
        if (target.id !in availableProfileIds) {
            return SlotDecision.MISSING_PROFILE
        }
        return SlotDecision.SWITCH
    }

    fun shouldMarkBootHandled(isBootTrigger: Boolean, decision: SlotDecision): Boolean =
        !(isBootTrigger && decision == SlotDecision.SKIP_INACTIVE)
}
