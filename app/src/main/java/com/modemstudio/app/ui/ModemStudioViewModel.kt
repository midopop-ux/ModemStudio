package com.modemstudio.app.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.modemstudio.app.data.auto.AutoApplyCoordinator
import com.modemstudio.app.data.backup.BackupStore
import com.modemstudio.app.data.diagnostics.ImsOverlay
import com.modemstudio.app.data.diagnostics.LiveDiagnostics
import com.modemstudio.app.data.mcfg.MbnLocator
import com.modemstudio.app.data.prefs.ProfilePrefsStore
import com.modemstudio.app.data.qmi.QmiEngine
import com.modemstudio.app.data.qmi.QmiGateway
import com.modemstudio.app.data.qmi.QmiResult
import com.modemstudio.app.data.root.RootShell
import com.modemstudio.app.domain.AdvisorEngine
import com.modemstudio.app.domain.ProfileFilterEngine
import com.modemstudio.app.domain.model.AutoApplyOutcome
import com.modemstudio.app.domain.model.AutoApplyRecord
import com.modemstudio.app.domain.model.AutoApplyTarget
import com.modemstudio.app.domain.model.CallCodecRecord
import com.modemstudio.app.domain.model.EnrichedProfile
import com.modemstudio.app.domain.model.HardwareBandCapabilities
import com.modemstudio.app.domain.model.MbnAnalysis
import com.modemstudio.app.domain.model.ModemProfileSummary
import com.modemstudio.app.domain.model.NasSubStatus
import com.modemstudio.app.domain.model.ProbeResult
import com.modemstudio.app.domain.model.ProfileFilter
import com.modemstudio.app.domain.model.SimActiveConfig
import com.modemstudio.app.domain.model.SimLiveNetworkInfo
import com.modemstudio.app.domain.model.SimSlotSnapshot
import com.modemstudio.app.domain.model.SmartHint
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class StudioTab(val label: String) {
    STATUS("Home"),
    PROFILES("Profiles"),
    DIFF("Compare"),
    DIAGNOSTICS("Signal")
}

data class PendingSwitchRequest(
    val sub: Int,
    val target: EnrichedProfile,
    val isRestore: Boolean
)

data class ModemStudioUiState(
    val selectedTab: StudioTab = StudioTab.STATUS,
    val isLoading: Boolean = true,
    val isRefreshing: Boolean = false,
    val isAnalyzingMbns: Boolean = false,
    val isSwitching: Boolean = false,
    val autoRefreshEnabled: Boolean = true,
    val lastLiveUpdateMs: Long = 0L,
    val rootChecked: Boolean = false,
    val hasRoot: Boolean = false,
    val errorMessage: String? = null,
    val probe: ProbeResult? = null,
    val hwBands: HardwareBandCapabilities? = null,
    val snapshots: List<SimSlotSnapshot> = emptyList(),
    val profiles: List<EnrichedProfile> = emptyList(),
    val matchedAnalysisCount: Int = 0,
    val recentCalls: List<CallCodecRecord> = emptyList(),
    val hints: List<SmartHint> = emptyList(),
    val targetSlot: Int = 0,
    val searchQuery: String = "",
    val activeFilter: ProfileFilter = ProfileFilter.ALL,
    val diffProfileAId: String? = null,
    val diffProfileBId: String? = null,
    val diffShowChangedOnly: Boolean = false,
    val diagSelectedSlot: Int = 0,
    val inspectedProfile: EnrichedProfile? = null,
    val pendingSwitch: PendingSwitchRequest? = null,
    val showSafetyDialog: Boolean = false,
    val snackbarMessage: String? = null,
    val pinnedProfileIds: Set<String> = emptySet(),
    val autoApplyTargets: Map<Int, AutoApplyTarget> = emptyMap(),
    val lastAutoApplyRecords: Map<Int, AutoApplyRecord> = emptyMap(),
    val isAutoApplying: Boolean = false
)

private data class FilterKey(
    val profiles: List<EnrichedProfile>,
    val filter: ProfileFilter,
    val countryIso: String?,
    val operatorName: String?,
    val activeIds: Set<String>,
    val pinnedIds: Set<String>
)

@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
class ModemStudioViewModel(application: Application) : AndroidViewModel(application) {

    private val qmi: QmiGateway = QmiEngine(application)
    private val backupStore = BackupStore(application)
    private val profilePrefs = ProfilePrefsStore(application)

    private val _uiState = MutableStateFlow(
        ModemStudioUiState(
            pinnedProfileIds = profilePrefs.getPinnedIds(),
            autoApplyTargets = profilePrefs.getAllAutoTargets(),
            lastAutoApplyRecords = profilePrefs.getAllLastAutoRecords()
        )
    )
    val uiState: StateFlow<ModemStudioUiState> = _uiState.asStateFlow()

    val filteredProfiles: StateFlow<List<EnrichedProfile>> = combine(
        _uiState.map { st ->
            val targetSnap = st.snapshots.firstOrNull { it.slot == st.targetSlot }
                ?: st.snapshots.firstOrNull()
            val activeIds = st.snapshots.mapNotNullTo(HashSet()) { it.activeConfig?.active?.id }
            FilterKey(
                profiles = st.profiles,
                filter = st.activeFilter,
                countryIso = targetSnap?.liveNetwork?.countryIso,
                operatorName = targetSnap?.liveNetwork?.operatorName,
                activeIds = activeIds,
                pinnedIds = st.pinnedProfileIds
            )
        }.distinctUntilChanged(),
        _uiState.map { it.searchQuery }.distinctUntilChanged().debounce { q ->
            if (q.isEmpty()) 0L else 60L
        }
    ) { key, query ->
        key to query
    }
        .flowOn(Dispatchers.Default)
        .mapLatest { (key, query) ->
            withContext(Dispatchers.Default) {
                ProfileFilterEngine.filterAndSort(
                    profiles = key.profiles,
                    query = query,
                    filter = key.filter,
                    countryIso = key.countryIso,
                    operatorName = key.operatorName,
                    activeProfileIds = key.activeIds,
                    pinnedProfileIds = key.pinnedIds
                )
            }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    @Volatile
    private var cachedRawProfiles: List<ModemProfileSummary> = emptyList()
    @Volatile
    private var cachedAnalyses: List<MbnAnalysis> = emptyList()
    @Volatile
    private var cachedEnrichedProfiles: List<EnrichedProfile> = emptyList()
    @Volatile
    private var cachedById: Map<String, EnrichedProfile> = emptyMap()
    @Volatile
    private var cachedHwBands: HardwareBandCapabilities? = null
    @Volatile
    private var lastImsOverlay: ImsOverlay? = null

    private var refreshJob: Job? = null
    private var mbnScanJob: Job? = null
    private var auxDiagJob: Job? = null
    private var autoApplyJob: Job? = null
    private val liveTickBusy = AtomicBoolean(false)

    init {
        viewModelScope.launch {
            var wasRunning = false
            AutoApplyCoordinator.isRunning.collect { running ->
                _uiState.update { it.copy(isAutoApplying = running) }
                if (wasRunning && !running) {
                    val updatedRecords = profilePrefs.getAllLastAutoRecords()
                    _uiState.update { it.copy(lastAutoApplyRecords = updatedRecords) }
                    val st = _uiState.value
                    val probe = st.probe
                    if (st.hasRoot && probe != null && !st.isSwitching) {
                        val refreshed = fetchFastBundle(includeProfileList = false, includeHwBands = false)
                        applyStateFromData(
                            probe = probe,
                            activeConfigs = refreshed.activeConfigs,
                            nasList = refreshed.nasList,
                            liveList = LiveDiagnostics.mergeImsOverlay(refreshed.liveList, lastImsOverlay),
                            recentCalls = _uiState.value.recentCalls,
                            hwBands = cachedHwBands,
                            isRefreshing = false
                        )
                    }
                }
                wasRunning = running
            }
        }
        refreshAll(rescanMbns = false)
    }

    fun refreshAll(rescanMbns: Boolean = false) {
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            _uiState.update { cur ->
                cur.copy(
                    isLoading = cur.snapshots.isEmpty(),
                    isRefreshing = true,
                    errorMessage = null
                )
            }

            val hasRoot = if (_uiState.value.hasRoot && !rescanMbns) {
                true
            } else {
                RootShell.checkRoot()
            }
            if (!hasRoot) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        isRefreshing = false,
                        rootChecked = true,
                        hasRoot = false,
                        errorMessage = "Root access not granted. Allow superuser permission for Modem Studio in KernelSU / Magisk / APatch and tap Retry."
                    )
                }
                return@launch
            }

            val existingProbe = _uiState.value.probe
            val probe = if (existingProbe != null && existingProbe.pdcAvailable && !rescanMbns) {
                existingProbe
            } else {
                when (val probeRes = qmi.probe()) {
                    is QmiResult.Failure -> {
                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                isRefreshing = false,
                                rootChecked = true,
                                hasRoot = true,
                                errorMessage = "QMI probe failed (${probeRes.stage ?: "qmi"}): ${probeRes.message}"
                            )
                        }
                        return@launch
                    }

                    is QmiResult.Success -> probeRes.data
                }
            }

            if (!probe.pdcAvailable) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        isRefreshing = false,
                        rootChecked = true,
                        hasRoot = true,
                        probe = probe,
                        errorMessage = "Qualcomm QMI_PDC service was not found on this device. Modem Studio requires a Snapdragon modem exposing PDC over QRTR."
                    )
                }
                return@launch
            }

            val needProfiles = cachedRawProfiles.isEmpty() || rescanMbns
            val needHwBands = (cachedHwBands == null && probe.dmsAvailable) || (rescanMbns && probe.dmsAvailable)
            if (cachedAnalyses.isEmpty() || rescanMbns) {
                startBackgroundMbnScan(forceRescan = rescanMbns)
            }
            val bundle = fetchFastBundle(
                includeProfileList = needProfiles,
                includeHwBands = needHwBands
            )

            if (bundle.telemetryError != null && bundle.rawProfiles == null && cachedRawProfiles.isEmpty()) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        isRefreshing = false,
                        rootChecked = true,
                        hasRoot = true,
                        probe = probe,
                        errorMessage = bundle.telemetryError
                    )
                }
                return@launch
            }

            var profilesChanged = false
            bundle.rawProfiles?.let { raw ->
                cachedRawProfiles = raw
                profilesChanged = true
            }
            bundle.hwBands?.let { cachedHwBands = it }

            if (profilesChanged || cachedEnrichedProfiles.isEmpty()) {
                rebuildEnrichedCache()
            }

            applyStateFromData(
                probe = probe,
                activeConfigs = bundle.activeConfigs,
                nasList = bundle.nasList,
                liveList = LiveDiagnostics.mergeImsOverlay(bundle.liveList, lastImsOverlay),
                recentCalls = _uiState.value.recentCalls,
                hwBands = cachedHwBands,
                isRefreshing = false
            )

            startBackgroundImsAndCodecs()
            startAutoApplyFallbackIfNeeded(
                probe = probe,
                activeConfigs = bundle.activeConfigs,
                liveList = bundle.liveList
            )
        }
    }

    fun refreshDiagnosticsOnly() {
        val probe = _uiState.value.probe
        if (!_uiState.value.hasRoot || probe == null) {
            refreshAll(rescanMbns = false)
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isRefreshing = true) }
            val fast = fetchFastBundle(
                includeProfileList = false,
                includeHwBands = cachedHwBands == null && probe.dmsAvailable
            )
            fast.hwBands?.let { cachedHwBands = it }
            applyStateFromData(
                probe = probe,
                activeConfigs = fast.activeConfigs,
                nasList = fast.nasList,
                liveList = LiveDiagnostics.mergeImsOverlay(fast.liveList, lastImsOverlay),
                recentCalls = _uiState.value.recentCalls,
                hwBands = cachedHwBands,
                isRefreshing = false
            )
            startBackgroundImsAndCodecs(showDoneMessage = true)
        }
    }

    fun runLiveTick() {
        val cur = _uiState.value
        val probe = cur.probe ?: return
        if (!cur.hasRoot || !probe.pdcAvailable || !cur.autoRefreshEnabled || cur.isSwitching || cur.isAutoApplying || AutoApplyCoordinator.isRunning.value) return
        if (!liveTickBusy.compareAndSet(false, true)) return

        viewModelScope.launch {
            try {
                val bundle = fetchFastBundle(includeProfileList = false, includeHwBands = false)
                val latest = _uiState.value
                if (!latest.autoRefreshEnabled || latest.isSwitching || latest.isAutoApplying || AutoApplyCoordinator.isRunning.value) return@launch
                applyStateFromData(
                    probe = probe,
                    activeConfigs = bundle.activeConfigs,
                    nasList = bundle.nasList,
                    liveList = LiveDiagnostics.mergeImsOverlay(bundle.liveList, lastImsOverlay),
                    recentCalls = latest.recentCalls,
                    hwBands = cachedHwBands,
                    isRefreshing = latest.isRefreshing
                )
            } finally {
                liveTickBusy.set(false)
            }
        }
    }

    fun toggleAutoRefresh() {
        _uiState.update { cur ->
            val next = !cur.autoRefreshEnabled
            cur.copy(
                autoRefreshEnabled = next,
                snackbarMessage = if (next) "Live signal updates resumed" else "Live updates paused"
            )
        }
    }

    fun selectTab(tab: StudioTab) {
        _uiState.update { it.copy(selectedTab = tab) }
        if (tab == StudioTab.DIAGNOSTICS && _uiState.value.recentCalls.isEmpty() && _uiState.value.hasRoot) {
            startBackgroundImsAndCodecs()
        }
    }

    fun setTargetSlot(slot: Int) {
        if (slot in 0..1) {
            _uiState.update { it.copy(targetSlot = slot) }
        }
    }

    fun setSearchQuery(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun setFilter(filter: ProfileFilter) {
        _uiState.update { it.copy(activeFilter = filter) }
    }

    fun togglePin(profile: EnrichedProfile) {
        val nowPinned = profilePrefs.togglePin(profile.summary.id)
        val updatedPins = profilePrefs.getPinnedIds()
        val label = profile.formatted.title
        _uiState.update {
            it.copy(
                pinnedProfileIds = updatedPins,
                snackbarMessage = if (nowPinned) "Pinned '$label'" else "Unpinned '$label'"
            )
        }
    }

    fun toggleAutoApply(slot: Int, profile: EnrichedProfile) {
        if (slot !in 0..1) return
        val existing = profilePrefs.getAutoTarget(slot)
        if (existing?.id == profile.summary.id) {
            clearAutoApply(slot)
            return
        }
        val target = AutoApplyTarget(
            sub = slot,
            id = profile.summary.id,
            description = profile.summary.description,
            displayTitle = profile.formatted.title,
            versionHex = profile.summary.versionHex
        )
        val curBoot = profilePrefs.readBootCount().takeIf { it > 0 }
        profilePrefs.setAutoTarget(target, currentBootCount = curBoot)
        _uiState.update {
            it.copy(
                autoApplyTargets = profilePrefs.getAllAutoTargets(),
                lastAutoApplyRecords = profilePrefs.getAllLastAutoRecords(),
                snackbarMessage = "Auto SIM ${slot + 1}: '${target.displayTitle}' on reboot (enable Autostart in settings)"
            )
        }
    }

    fun clearAutoApply(slot: Int) {
        if (slot !in 0..1) return
        profilePrefs.clearAutoTarget(slot)
        _uiState.update {
            it.copy(
                autoApplyTargets = profilePrefs.getAllAutoTargets(),
                lastAutoApplyRecords = profilePrefs.getAllLastAutoRecords(),
                snackbarMessage = "Cleared Auto SIM ${slot + 1}"
            )
        }
    }

    fun applyHint(hint: SmartHint) {
        val suggested = hint.suggestedFilter ?: return
        _uiState.update { cur ->
            cur.copy(
                selectedTab = StudioTab.PROFILES,
                activeFilter = suggested,
                targetSlot = hint.slot ?: cur.targetSlot
            )
        }
    }

    fun inspectProfile(profile: EnrichedProfile) {
        _uiState.update { it.copy(inspectedProfile = profile) }
    }

    fun dismissInspector() {
        _uiState.update { it.copy(inspectedProfile = null) }
    }

    fun requestSwitch(sub: Int, target: EnrichedProfile, isRestore: Boolean = false) {
        if (sub !in 0..1) return
        val snap = _uiState.value.snapshots.firstOrNull { it.slot == sub }
        val explicitlyPoweredOff = snap?.liveNetwork != null &&
            snap.liveNetwork.voiceRegState.equals("POWER_OFF", ignoreCase = true) &&
            snap.liveNetwork.dataRegState.equals("POWER_OFF", ignoreCase = true) &&
            snap.liveNetwork.mccMnc.isBlank()
        val hasModemActiveCfg = snap?.activeConfig?.active != null && snap.activeConfig.error == 0
        val canSwitch = isRestore ||
            snap == null ||
            snap.hasActiveSim ||
            (hasModemActiveCfg && !explicitlyPoweredOff)
        if (!canSwitch) {
            _uiState.update {
                it.copy(
                    inspectedProfile = null,
                    snackbarMessage = "SIM ${sub + 1} is disabled or has no active SIM"
                )
            }
            return
        }
        _uiState.update {
            it.copy(
                inspectedProfile = null,
                pendingSwitch = PendingSwitchRequest(sub = sub, target = target, isRestore = isRestore)
            )
        }
    }

    fun requestRestoreOriginal(sub: Int) {
        val cur = _uiState.value
        val orig = cur.snapshots.firstOrNull { it.slot == sub }?.originalBackup
            ?: backupStore.getOriginal(sub)
        if (orig == null) {
            _uiState.update { it.copy(snackbarMessage = "No saved original profile for SIM ${sub + 1}") }
            return
        }
        val matched = cur.profiles.firstOrNull { it.summary.id == orig.profile.id }
            ?: EnrichedProfile(summary = orig.profile, analysis = null)
        requestSwitch(sub = sub, target = matched, isRestore = true)
    }

    fun dismissSwitchDialog() {
        if (_uiState.value.isSwitching) return
        _uiState.update { it.copy(pendingSwitch = null) }
    }

    fun confirmSwitch() {
        val req = _uiState.value.pendingSwitch ?: return
        if (_uiState.value.isSwitching) return
        if (AutoApplyCoordinator.isRunning.value) {
            _uiState.update { it.copy(snackbarMessage = "Auto-apply in progress, please wait") }
            return
        }

        viewModelScope.launch {
            _uiState.update { it.copy(isSwitching = true) }
            when (val res = qmi.switchProfile(req.sub, req.target.summary.id)) {
                is QmiResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            isSwitching = false,
                            pendingSwitch = null,
                            snackbarMessage = formatSwitchError(res)
                        )
                    }
                }

                is QmiResult.Success -> {
                    delay(2_500L)
                    var bundle = fetchFastBundle(includeProfileList = false, includeHwBands = false)
                    val activeIdAfterFirstPoll = bundle.activeConfigs
                        .firstOrNull { it.slot == req.sub }
                        ?.active
                        ?.id
                    if (activeIdAfterFirstPoll != req.target.summary.id) {
                        delay(2_500L)
                        bundle = fetchFastBundle(includeProfileList = false, includeHwBands = false)
                    }
                    val probe = _uiState.value.probe
                    if (probe != null) {
                        applyStateFromData(
                            probe = probe,
                            activeConfigs = bundle.activeConfigs,
                            nasList = bundle.nasList,
                            liveList = LiveDiagnostics.mergeImsOverlay(bundle.liveList, lastImsOverlay),
                            recentCalls = _uiState.value.recentCalls,
                            hwBands = cachedHwBands,
                            isRefreshing = false
                        )
                    }
                    startBackgroundImsAndCodecs()
                    val actionWord = if (req.isRestore) "Restored" else "Activated"
                    _uiState.update {
                        it.copy(
                            isSwitching = false,
                            pendingSwitch = null,
                            snackbarMessage = "$actionWord '${res.data.description}' on SIM ${req.sub + 1}"
                        )
                    }
                }
            }
        }
    }

    fun openCompareWith(profile: EnrichedProfile) {
        val cur = _uiState.value
        val activeSim0 = cur.snapshots.firstOrNull { it.slot == cur.targetSlot }?.activeConfig?.active?.id
            ?: cur.snapshots.firstOrNull()?.activeConfig?.active?.id
        val fallbackA = if (activeSim0 != null && activeSim0 != profile.summary.id) {
            activeSim0
        } else {
            cur.diffProfileAId ?: cur.profiles.firstOrNull { it.summary.id != profile.summary.id }?.summary?.id
        }
        _uiState.update {
            it.copy(
                inspectedProfile = null,
                selectedTab = StudioTab.DIFF,
                diffProfileAId = fallbackA ?: profile.summary.id,
                diffProfileBId = profile.summary.id
            )
        }
    }

    fun setDiffProfileA(profileId: String) {
        _uiState.update { it.copy(diffProfileAId = profileId) }
    }

    fun setDiffProfileB(profileId: String) {
        _uiState.update { it.copy(diffProfileBId = profileId) }
    }

    fun swapDiffProfiles() {
        _uiState.update { cur ->
            cur.copy(
                diffProfileAId = cur.diffProfileBId,
                diffProfileBId = cur.diffProfileAId
            )
        }
    }

    fun setDiffShowChangedOnly(enabled: Boolean) {
        _uiState.update { it.copy(diffShowChangedOnly = enabled) }
    }

    fun setDiagSelectedSlot(slot: Int) {
        if (slot in 0..1) {
            _uiState.update { it.copy(diagSelectedSlot = slot) }
        }
    }

    fun setShowSafetyDialog(show: Boolean) {
        _uiState.update { it.copy(showSafetyDialog = show) }
    }

    fun showMessage(message: String) {
        _uiState.update { it.copy(snackbarMessage = message) }
    }

    fun consumeSnackbar() {
        _uiState.update { it.copy(snackbarMessage = null) }
    }

    fun buildSanitizedReport(): String {
        val st = _uiState.value
        return LiveDiagnostics.buildSafeDiagnosticReport(st.snapshots, st.recentCalls, st.hwBands)
    }

    private suspend fun rebuildEnrichedCache() = withContext(Dispatchers.Default) {
        val enriched = MbnLocator.matchProfiles(cachedRawProfiles, cachedAnalyses)
        for (p in enriched) {
            p.prewarmDisplayCache()
        }
        cachedEnrichedProfiles = enriched
        cachedById = enriched.associateBy { it.summary.id }
    }

    private fun startBackgroundMbnScan(forceRescan: Boolean) {
        if (mbnScanJob?.isActive == true && !forceRescan) return
        mbnScanJob?.cancel()
        mbnScanJob = viewModelScope.launch {
            _uiState.update { it.copy(isAnalyzingMbns = true) }
            val helperBin = (qmi as? QmiEngine)?.helperBinaryPath()
            val loaded = runCatching { MbnLocator.loadAllAnalyses(helperBin) }.getOrDefault(emptyList())
            if (loaded.isNotEmpty()) {
                cachedAnalyses = loaded
                if (cachedRawProfiles.isNotEmpty()) {
                    rebuildEnrichedCache()
                    applyEnrichedMbnsToState()
                } else {
                    _uiState.update { it.copy(isAnalyzingMbns = false) }
                }
            } else {
                _uiState.update { it.copy(isAnalyzingMbns = false) }
            }
        }
    }

    private fun applyEnrichedMbnsToState() {
        val cur = _uiState.value
        val enriched = cachedEnrichedProfiles
        val byId = cachedById
        val updatedSnapshots = cur.snapshots.map { snap ->
            val actId = snap.activeConfig?.active?.id
            snap.copy(activeAnalysis = actId?.let { byId[it]?.analysis })
        }
        val hints = AdvisorEngine.buildHints(updatedSnapshots, cur.recentCalls, enriched)
        val updatedInspected = cur.inspectedProfile?.let { ins -> byId[ins.summary.id] ?: ins }
        val defaultB = cur.diffProfileBId ?: pickDefaultDiffB(
            profileAId = cur.diffProfileAId,
            snapshots = updatedSnapshots,
            enriched = enriched
        )

        _uiState.update {
            it.copy(
                isAnalyzingMbns = false,
                profiles = enriched,
                matchedAnalysisCount = enriched.count { p -> p.analysis != null },
                snapshots = updatedSnapshots,
                hints = hints,
                inspectedProfile = updatedInspected,
                diffProfileBId = defaultB
            )
        }
    }

    private fun startAutoApplyFallbackIfNeeded(
        probe: ProbeResult,
        activeConfigs: List<SimActiveConfig>,
        liveList: List<SimLiveNetworkInfo>
    ) {
        if (cachedRawProfiles.isEmpty() || profilePrefs.getAllAutoTargets().isEmpty()) return
        if (autoApplyJob?.isActive == true) return
        autoApplyJob = viewModelScope.launch {
            val records = AutoApplyCoordinator.runIfNeeded(
                context = getApplication(),
                trigger = AutoApplyCoordinator.Trigger.APP_LAUNCH,
                qmi = qmi,
                preloadedProfiles = cachedRawProfiles,
                preloadedActive = activeConfigs,
                preloadedLive = liveList
            )
            val updatedRecords = profilePrefs.getAllLastAutoRecords()
            _uiState.update { it.copy(lastAutoApplyRecords = updatedRecords) }

            val applied = records.filter { it.outcome == AutoApplyOutcome.APPLIED }
            val failed = records.filter { it.outcome == AutoApplyOutcome.FAILED }

            if (applied.isNotEmpty()) {
                val refreshed = fetchFastBundle(includeProfileList = false, includeHwBands = false)
                applyStateFromData(
                    probe = probe,
                    activeConfigs = refreshed.activeConfigs,
                    nasList = refreshed.nasList,
                    liveList = LiveDiagnostics.mergeImsOverlay(refreshed.liveList, lastImsOverlay),
                    recentCalls = _uiState.value.recentCalls,
                    hwBands = cachedHwBands,
                    isRefreshing = false
                )
                val summary = applied.joinToString(", ") { "SIM ${it.sub + 1}: ${it.targetTitle}" }
                _uiState.update { it.copy(snackbarMessage = "Auto-applied $summary") }
            } else if (failed.isNotEmpty()) {
                val firstErr = failed.first()
                _uiState.update {
                    it.copy(snackbarMessage = "Auto SIM ${firstErr.sub + 1} failed: ${firstErr.message}")
                }
            }
        }
    }

    private fun startBackgroundImsAndCodecs(showDoneMessage: Boolean = false) {
        if (auxDiagJob?.isActive == true && !showDoneMessage) return
        auxDiagJob?.cancel()
        auxDiagJob = viewModelScope.launch {
            val (overlay, calls) = coroutineScope {
                val ovDef = async(Dispatchers.IO) { LiveDiagnostics.collectImsOverlay() }
                val callsDef = async(Dispatchers.IO) { LiveDiagnostics.collectRecentCallCodecs() }
                ovDef.await() to callsDef.await()
            }
            if (overlay != null) {
                lastImsOverlay = overlay
            }
            val cur = _uiState.value
            val mergedSnaps = if (overlay != null && cur.snapshots.isNotEmpty()) {
                cur.snapshots.map { snap ->
                    val mergedLive = snap.liveNetwork?.let {
                        LiveDiagnostics.mergeImsOverlay(listOf(it), overlay).firstOrNull()
                    }
                    snap.copy(liveNetwork = mergedLive)
                }
            } else {
                cur.snapshots
            }
            val updatedCalls = if (calls.isNotEmpty() || cur.recentCalls.isEmpty()) calls else cur.recentCalls
            val hints = AdvisorEngine.buildHints(mergedSnaps, updatedCalls, cachedEnrichedProfiles)

            _uiState.update {
                it.copy(
                    snapshots = mergedSnaps,
                    recentCalls = updatedCalls,
                    hints = hints,
                    snackbarMessage = if (showDoneMessage) "Signal & call logs refreshed" else it.snackbarMessage
                )
            }
        }
    }

    private fun applyStateFromData(
        probe: ProbeResult,
        activeConfigs: List<SimActiveConfig>,
        nasList: List<NasSubStatus>,
        liveList: List<SimLiveNetworkInfo>,
        recentCalls: List<CallCodecRecord>,
        hwBands: HardwareBandCapabilities?,
        isRefreshing: Boolean
    ) {
        val enriched = cachedEnrichedProfiles
        val byId = cachedById
        val nasBySub = nasList.associateBy { it.sub }
        val liveBySlot = liveList.associateBy { it.slotIndex }

        val slots = (activeConfigs.map { it.slot } + liveList.map { it.slotIndex } + listOf(0, 1))
            .distinct()
            .filter { it in 0..1 }
            .sorted()

        val activeBySlot = activeConfigs.associateBy { it.slot }
        val snapshots = slots.map { slot ->
            val cfg = activeBySlot[slot]
            val actId = cfg?.active?.id
            val baseSnap = SimSlotSnapshot(
                slot = slot,
                activeConfig = cfg,
                activeAnalysis = actId?.let { byId[it]?.analysis },
                liveNetwork = liveBySlot[slot],
                nasStatus = nasBySub[slot],
                originalBackup = backupStore.getOriginal(slot)
            )
            if (baseSnap.hasActiveSim && cfg?.active != null && baseSnap.originalBackup == null) {
                val saved = backupStore.saveIfAbsent(slot, cfg.active)
                baseSnap.copy(originalBackup = saved)
            } else {
                baseSnap
            }
        }

        val hints = AdvisorEngine.buildHints(snapshots, recentCalls, enriched)
        val cur = _uiState.value
        val (defaultA, defaultB) = resolveDefaultDiffIds(
            currentA = cur.diffProfileAId,
            currentB = cur.diffProfileBId,
            snapshots = snapshots,
            enriched = enriched
        )

        val activeSlots = snapshots.filter { it.hasActiveSim }
        val defaultActiveSlot = activeSlots.firstOrNull { it.liveNetwork?.isPreferredDataSim == true }?.slot
            ?: activeSlots.firstOrNull()?.slot
            ?: 0
        val resolvedTargetSlot = when {
            cur.snapshots.isEmpty() -> defaultActiveSlot
            snapshots.firstOrNull { it.slot == cur.targetSlot }?.hasActiveSim != true && activeSlots.isNotEmpty() ->
                defaultActiveSlot
            else -> cur.targetSlot
        }
        val resolvedDiagSlot = when {
            cur.snapshots.isEmpty() -> defaultActiveSlot
            snapshots.firstOrNull { it.slot == cur.diagSelectedSlot }?.hasActiveSim != true && activeSlots.isNotEmpty() ->
                defaultActiveSlot
            else -> cur.diagSelectedSlot
        }

        _uiState.update {
            it.copy(
                isLoading = false,
                isRefreshing = isRefreshing,
                lastLiveUpdateMs = System.currentTimeMillis(),
                rootChecked = true,
                hasRoot = true,
                errorMessage = null,
                probe = probe,
                hwBands = hwBands ?: it.hwBands,
                snapshots = snapshots,
                profiles = enriched,
                matchedAnalysisCount = enriched.count { p -> p.analysis != null },
                recentCalls = recentCalls,
                hints = hints,
                targetSlot = resolvedTargetSlot,
                diagSelectedSlot = resolvedDiagSlot,
                diffProfileAId = defaultA,
                diffProfileBId = defaultB,
                inspectedProfile = cur.inspectedProfile?.let { ins -> byId[ins.summary.id] ?: ins }
            )
        }
    }

    private fun resolveDefaultDiffIds(
        currentA: String?,
        currentB: String?,
        snapshots: List<SimSlotSnapshot>,
        enriched: List<EnrichedProfile>
    ): Pair<String?, String?> {
        if (currentA != null && currentB != null) return currentA to currentB

        val sim0 = snapshots.firstOrNull { it.slot == 0 } ?: snapshots.firstOrNull()
        val active0 = sim0?.activeConfig?.active?.id
        val orig0 = sim0?.originalBackup?.profile?.id

        val aId = currentA ?: when {
            orig0 != null && orig0 != active0 -> orig0
            active0 != null -> active0
            else -> enriched.firstOrNull()?.summary?.id
        }
        val bId = currentB ?: pickDefaultDiffB(aId, snapshots, enriched)
        return aId to bId
    }

    private fun pickDefaultDiffB(
        profileAId: String?,
        snapshots: List<SimSlotSnapshot>,
        enriched: List<EnrichedProfile>
    ): String? {
        val sim0 = snapshots.firstOrNull { it.slot == 0 } ?: snapshots.firstOrNull()
        val active0 = sim0?.activeConfig?.active?.id
        val orig0 = sim0?.originalBackup?.profile?.id

        if (orig0 != null && active0 != null && profileAId == orig0 && active0 != profileAId) {
            return active0
        }
        if (cachedAnalyses.isEmpty()) return null

        val carrierKey = sim0?.liveNetwork?.operatorName
            ?.split(Regex("[^A-Za-z0-9]+"))
            ?.firstOrNull { it.length >= 2 }
            ?.lowercase()
        val sameCarrierAnalyzed = if (carrierKey != null) {
            enriched.firstOrNull { p ->
                p.summary.id != profileAId &&
                    p.analysis != null &&
                    (p.analysis.relativePath?.lowercase()?.contains(carrierKey) == true ||
                        p.summary.description.lowercase().contains(carrierKey))
            }?.summary?.id
        } else {
            null
        }
        if (sameCarrierAnalyzed != null) return sameCarrierAnalyzed

        return enriched.firstOrNull { it.summary.id != profileAId && it.analysis != null }?.summary?.id
            ?: enriched.firstOrNull { it.summary.id != profileAId }?.summary?.id
    }

    private data class FastBundle(
        val activeConfigs: List<SimActiveConfig>,
        val rawProfiles: List<ModemProfileSummary>?,
        val nasList: List<NasSubStatus>,
        val liveList: List<SimLiveNetworkInfo>,
        val hwBands: HardwareBandCapabilities?,
        val telemetryError: String?
    )

    private suspend fun fetchFastBundle(
        includeProfileList: Boolean,
        includeHwBands: Boolean
    ): FastBundle = coroutineScope {
        val telDef = async { qmi.getTelemetry() }
        val liveDef = async { LiveDiagnostics.collectLiveNetworkFast() }
        val profilesDef = if (includeProfileList) async { qmi.listProfiles() } else null
        val hwDef = if (includeHwBands) async { qmi.getHardwareBands() } else null

        val telRes = telDef.await()
        val profilesRes = profilesDef?.await()
        val hwRes = hwDef?.await()
        val liveList = liveDef.await()

        val telData = (telRes as? QmiResult.Success)?.data
        val telErr = if (telRes is QmiResult.Failure) telRes.message else null

        val fallbackActive = _uiState.value.snapshots.mapNotNull { it.activeConfig }
        val fallbackNas = _uiState.value.snapshots.mapNotNull { it.nasStatus }

        FastBundle(
            activeConfigs = telData?.activeConfigs?.takeIf { it.isNotEmpty() } ?: fallbackActive,
            rawProfiles = (profilesRes as? QmiResult.Success)?.data,
            nasList = telData?.nasList?.takeIf { it.isNotEmpty() } ?: fallbackNas,
            liveList = liveList,
            hwBands = (hwRes as? QmiResult.Success)?.data,
            telemetryError = telErr
        )
    }

    private fun formatSwitchError(res: QmiResult.Failure): String {
        val details = buildList {
            res.stage?.let { add(it) }
            if (res.qmiError != null && res.qmiError >= 0) {
                val hex = String.format(java.util.Locale.US, "0x%04x", res.qmiError)
                val name = res.qmiErrorName?.let { " $it" }.orEmpty()
                add("$hex$name")
            }
        }.joinToString(" · ")
        val prefix = if (details.isNotEmpty()) "Switch failed ($details)" else "Switch failed"
        return "$prefix: ${res.message}"
    }
}
