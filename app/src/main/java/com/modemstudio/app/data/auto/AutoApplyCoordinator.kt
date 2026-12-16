package com.modemstudio.app.data.auto

import android.content.Context
import com.modemstudio.app.data.backup.BackupStore
import com.modemstudio.app.data.diagnostics.LiveDiagnostics
import com.modemstudio.app.data.prefs.ProfilePrefsStore
import com.modemstudio.app.data.qmi.QmiEngine
import com.modemstudio.app.data.qmi.QmiGateway
import com.modemstudio.app.data.qmi.QmiResult
import com.modemstudio.app.data.root.RootShell
import com.modemstudio.app.domain.model.AutoApplyOutcome
import com.modemstudio.app.domain.model.AutoApplyRecord
import com.modemstudio.app.domain.model.AutoApplyTarget
import com.modemstudio.app.domain.model.ModemProfileSummary
import com.modemstudio.app.domain.model.SimActiveConfig
import com.modemstudio.app.domain.model.SimLiveNetworkInfo
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Serialized orchestrator for once-per-boot automatic MBN switching.
 * Guarantees strict prerequisite order (Root -> QMI_PDC -> SIM & vendor settle ->
 * Backup original -> Inventory verification -> Sequential isolated switch -> Boot guard).
 */
object AutoApplyCoordinator {

    enum class Trigger {
        BOOT,
        APP_LAUNCH
    }

    private const val BOOT_ROOT_RETRIES = 3
    private const val BOOT_ROOT_DELAY_MS = 2_000L
    private const val BOOT_PROBE_RETRIES = 8
    private const val BOOT_PROBE_DELAY_MS = 3_000L
    private const val BOOT_SIM_POLL_MS = 3_000L
    private const val BOOT_SIM_TIMEOUT_MS = 45_000L
    private const val BOOT_POWEROFF_GRACE_MS = 15_000L
    private const val BOOT_SETTLE_MS = 6_000L
    private const val SWITCH_VERIFY_WAIT_MS = 2_500L

    private val mutex = Mutex()
    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    suspend fun runIfNeeded(
        context: Context,
        trigger: Trigger,
        qmi: QmiGateway = QmiEngine(context.applicationContext),
        preloadedProfiles: List<ModemProfileSummary>? = null,
        preloadedActive: List<SimActiveConfig>? = null,
        preloadedLive: List<SimLiveNetworkInfo>? = null
    ): List<AutoApplyRecord> = mutex.withLock {
        val appContext = context.applicationContext
        val prefs = ProfilePrefsStore(appContext)
        val bootCount = prefs.readBootCount()
        val initialPending = AutoApplyPolicy.pendingTargetsForBoot(
            targets = prefs.getAllAutoTargets(),
            bootCount = bootCount,
            handledBootBySub = prefs.getAllHandledBootCounts()
        )
        if (initialPending.isEmpty()) {
            return emptyList()
        }

        _isRunning.value = true
        try {
            if (!ensureRootReady(trigger)) {
                return emptyList()
            }
            if (!ensurePdcReady(trigger, qmi)) {
                return emptyList()
            }

            // Re-read pending targets after wait in case user cleared/changed a rule while waiting
            val pending = AutoApplyPolicy.pendingTargetsForBoot(
                targets = prefs.getAllAutoTargets(),
                bootCount = bootCount,
                handledBootBySub = prefs.getAllHandledBootCounts()
            )
            if (pending.isEmpty()) {
                return emptyList()
            }

            val (activeConfigs, liveList) = awaitAndCollectSlotState(
                trigger = trigger,
                pending = pending,
                qmi = qmi,
                preloadedActive = preloadedActive,
                preloadedLive = preloadedLive
            )

            val profiles = if (!preloadedProfiles.isNullOrEmpty()) {
                preloadedProfiles
            } else {
                when (val res = qmi.listProfiles()) {
                    is QmiResult.Success -> res.data
                    is QmiResult.Failure -> {
                        // Do not mark handled if listing failed transiently on BOOT unless modem unreachable
                        return emptyList()
                    }
                }
            }
            if (profiles.isEmpty()) {
                return emptyList()
            }

            val availableProfileIds = profiles.mapTo(HashSet(profiles.size)) { it.id }
            val backupStore = BackupStore(appContext)
            val records = ArrayList<AutoApplyRecord>(pending.size)

            var currentActive = activeConfigs
            val currentLive = liveList

            for (target in pending) {
                val activeCfg = currentActive.firstOrNull { it.slot == target.sub }
                val live = currentLive.firstOrNull { it.slotIndex == target.sub }

                // Safety net: preserve original active profile before any automated switch
                activeCfg?.active?.let { currentProfile ->
                    backupStore.saveIfAbsent(target.sub, currentProfile)
                }

                val decision = AutoApplyPolicy.decideSlotAction(
                    target = target,
                    activeCfg = activeCfg,
                    live = live,
                    availableProfileIds = availableProfileIds
                )

                val record = when (decision) {
                    SlotDecision.SKIP_INACTIVE -> {
                        AutoApplyRecord(
                            sub = target.sub,
                            targetId = target.id,
                            targetTitle = target.displayTitle,
                            bootCount = bootCount,
                            outcome = AutoApplyOutcome.SKIPPED,
                            message = "SIM ${target.sub + 1} disabled or not ready",
                            timestampMs = System.currentTimeMillis()
                        )
                    }

                    SlotDecision.ALREADY_ACTIVE -> {
                        AutoApplyRecord(
                            sub = target.sub,
                            targetId = target.id,
                            targetTitle = target.displayTitle,
                            bootCount = bootCount,
                            outcome = AutoApplyOutcome.ALREADY_ACTIVE,
                            message = "'${target.displayTitle}' already active",
                            timestampMs = System.currentTimeMillis()
                        )
                    }

                    SlotDecision.MISSING_PROFILE -> {
                        AutoApplyRecord(
                            sub = target.sub,
                            targetId = target.id,
                            targetTitle = target.displayTitle,
                            bootCount = bootCount,
                            outcome = AutoApplyOutcome.FAILED,
                            message = "Profile not found in modem storage",
                            timestampMs = System.currentTimeMillis()
                        )
                    }

                    SlotDecision.SWITCH -> {
                        executeAndVerifySwitch(
                            target = target,
                            bootCount = bootCount,
                            qmi = qmi
                        ).also { rec ->
                            if (rec.outcome == AutoApplyOutcome.APPLIED) {
                                // Refresh active configs before proceeding to the next SIM slot
                                val refreshed = (qmi.getActiveConfigs() as? QmiResult.Success)?.data
                                if (!refreshed.isNullOrEmpty()) {
                                    currentActive = refreshed
                                }
                            }
                        }
                    }
                }

                val markBootHandled = AutoApplyPolicy.shouldMarkBootHandled(
                    isBootTrigger = trigger == Trigger.BOOT,
                    decision = decision
                )
                prefs.recordAutoApplyResult(record, markBootHandled = markBootHandled)
                records.add(record)
            }

            records
        } finally {
            _isRunning.value = false
        }
    }

    private suspend fun ensureRootReady(trigger: Trigger): Boolean {
        val maxAttempts = if (trigger == Trigger.BOOT) BOOT_ROOT_RETRIES else 1
        for (attempt in 1..maxAttempts) {
            if (RootShell.checkRoot()) return true
            if (attempt < maxAttempts) delay(BOOT_ROOT_DELAY_MS)
        }
        return false
    }

    private suspend fun ensurePdcReady(trigger: Trigger, qmi: QmiGateway): Boolean {
        val maxAttempts = if (trigger == Trigger.BOOT) BOOT_PROBE_RETRIES else 1
        for (attempt in 1..maxAttempts) {
            val probe = (qmi.probe() as? QmiResult.Success)?.data
            if (probe != null && probe.pdcAvailable) return true
            if (attempt < maxAttempts) delay(BOOT_PROBE_DELAY_MS)
        }
        return false
    }

    private suspend fun awaitAndCollectSlotState(
        trigger: Trigger,
        pending: List<AutoApplyTarget>,
        qmi: QmiGateway,
        preloadedActive: List<SimActiveConfig>?,
        preloadedLive: List<SimLiveNetworkInfo>?
    ): Pair<List<SimActiveConfig>, List<SimLiveNetworkInfo>> {
        if (trigger == Trigger.APP_LAUNCH) {
            val freshActive = (qmi.getActiveConfigs() as? QmiResult.Success)?.data
                ?.takeIf { it.isNotEmpty() }
                ?: preloadedActive.orEmpty()
            val freshLive = LiveDiagnostics.collectLiveNetworkFast()
                .takeIf { it.isNotEmpty() }
                ?: preloadedLive.orEmpty()
            return freshActive to freshLive
        }

        val startMs = System.currentTimeMillis()
        var latestActive: List<SimActiveConfig> = emptyList()
        var latestLive: List<SimLiveNetworkInfo> = emptyList()
        var anyReady = false

        while (true) {
            val polledActive = (qmi.getActiveConfigs() as? QmiResult.Success)?.data
            if (!polledActive.isNullOrEmpty()) {
                latestActive = polledActive
            }
            val polledLive = LiveDiagnostics.collectLiveNetworkFast()
            if (polledLive.isNotEmpty()) {
                latestLive = polledLive
            }

            val elapsed = System.currentTimeMillis() - startMs
            var allResolved = true
            anyReady = false

            for (target in pending) {
                val cfg = latestActive.firstOrNull { it.slot == target.sub }
                val live = latestLive.firstOrNull { it.slotIndex == target.sub }
                if (AutoApplyPolicy.isSlotReadyForAutoSwitch(cfg, live)) {
                    anyReady = true
                } else if (elapsed >= BOOT_POWEROFF_GRACE_MS && AutoApplyPolicy.isSlotExplicitlyPoweredOff(live)) {
                    // Explicitly disabled SIM after grace period does not need further waiting
                } else {
                    allResolved = false
                }
            }

            if (allResolved || elapsed >= BOOT_SIM_TIMEOUT_MS) {
                break
            }
            delay(BOOT_SIM_POLL_MS)
        }

        if (anyReady) {
            // Allow vendor MBN/OTA init to settle so it doesn't overwrite our switch right after boot
            delay(BOOT_SETTLE_MS)
            val settledActive = (qmi.getActiveConfigs() as? QmiResult.Success)?.data
            if (!settledActive.isNullOrEmpty()) {
                latestActive = settledActive
            }
            val settledLive = LiveDiagnostics.collectLiveNetworkFast()
            if (settledLive.isNotEmpty()) {
                latestLive = settledLive
            }
        }

        return latestActive to latestLive
    }

    private suspend fun executeAndVerifySwitch(
        target: AutoApplyTarget,
        bootCount: Int,
        qmi: QmiGateway
    ): AutoApplyRecord {
        return when (val switchRes = qmi.switchProfile(target.sub, target.id)) {
            is QmiResult.Failure -> {
                AutoApplyRecord(
                    sub = target.sub,
                    targetId = target.id,
                    targetTitle = target.displayTitle,
                    bootCount = bootCount,
                    outcome = AutoApplyOutcome.FAILED,
                    message = switchRes.message,
                    timestampMs = System.currentTimeMillis()
                )
            }

            is QmiResult.Success -> {
                delay(SWITCH_VERIFY_WAIT_MS)
                var verifiedId = (qmi.getActiveConfigs() as? QmiResult.Success)
                    ?.data
                    ?.firstOrNull { it.slot == target.sub }
                    ?.active
                    ?.id
                if (verifiedId != target.id) {
                    delay(SWITCH_VERIFY_WAIT_MS)
                    verifiedId = (qmi.getActiveConfigs() as? QmiResult.Success)
                        ?.data
                        ?.firstOrNull { it.slot == target.sub }
                        ?.active
                        ?.id
                }

                if (verifiedId == target.id || verifiedId == null) {
                    AutoApplyRecord(
                        sub = target.sub,
                        targetId = target.id,
                        targetTitle = target.displayTitle,
                        bootCount = bootCount,
                        outcome = AutoApplyOutcome.APPLIED,
                        message = "Activated '${switchRes.data.description}'",
                        timestampMs = System.currentTimeMillis()
                    )
                } else {
                    AutoApplyRecord(
                        sub = target.sub,
                        targetId = target.id,
                        targetTitle = target.displayTitle,
                        bootCount = bootCount,
                        outcome = AutoApplyOutcome.FAILED,
                        message = "Modem reverted profile after activation",
                        timestampMs = System.currentTimeMillis()
                    )
                }
            }
        }
    }
}
