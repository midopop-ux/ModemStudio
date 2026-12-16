package com.modemstudio.app.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.CompareArrows
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.CellTower
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.modemstudio.app.BuildConfig
import com.modemstudio.app.ui.components.KeyValueRow
import com.modemstudio.app.ui.components.ProfileInspectorSheet
import com.modemstudio.app.ui.components.SwitchConfirmDialog
import com.modemstudio.app.ui.components.copyToClipboard
import com.modemstudio.app.ui.screens.DiagnosticsScreen
import com.modemstudio.app.ui.screens.DiffScreen
import com.modemstudio.app.ui.screens.ProfilesScreen
import com.modemstudio.app.ui.screens.StatusScreen
import com.modemstudio.app.ui.theme.modemColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModemStudioApp(
    vm: ModemStudioViewModel = viewModel()
) {
    val state by vm.uiState.collectAsStateWithLifecycle()
    val filteredProfiles by vm.filteredProfiles.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val saveableStateHolder = rememberSaveableStateHolder()
    val lifecycleOwner = LocalLifecycleOwner.current
    val context = LocalContext.current

    LaunchedEffect(lifecycleOwner, state.hasRoot, state.autoRefreshEnabled) {
        if (!state.hasRoot || !state.autoRefreshEnabled) return@LaunchedEffect
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            if (System.currentTimeMillis() - vm.uiState.value.lastLiveUpdateMs > 1_500L) {
                vm.runLiveTick()
            }
            while (isActive) {
                delay(2_500L)
                vm.runLiveTick()
            }
        }
    }

    LaunchedEffect(state.snackbarMessage) {
        val msg = state.snackbarMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        vm.consumeSnackbar()
    }

    val exportReport: () -> Unit = {
        val report = vm.buildSanitizedReport()
        copyToClipboard(context, "Modem Studio Report", report)
        shareTextReport(context, report)
        vm.showMessage("Report copied to clipboard")
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                ),
                title = {
                    Text(
                        text = "Modem Studio",
                        style = MaterialTheme.typography.titleLarge
                    )
                },
                actions = {
                    IconButton(
                        onClick = { vm.refreshAll(rescanMbns = false) },
                        enabled = !state.isRefreshing
                    ) {
                        if (state.isRefreshing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp
                            )
                        } else {
                            Icon(Icons.Rounded.Refresh, contentDescription = "Refresh")
                        }
                    }
                    IconButton(
                        onClick = exportReport,
                        enabled = state.snapshots.isNotEmpty()
                    ) {
                        Icon(Icons.Rounded.Share, contentDescription = "Share diagnostic report")
                    }
                    IconButton(onClick = { vm.setShowSafetyDialog(true) }) {
                        Icon(Icons.Rounded.Info, contentDescription = "Modem info & safety")
                    }
                }
            )
        },
        bottomBar = {
            NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                StudioTab.entries.forEach { tab ->
                    val icon = when (tab) {
                        StudioTab.STATUS -> Icons.Rounded.Home
                        StudioTab.PROFILES -> Icons.Rounded.Tune
                        StudioTab.DIFF -> Icons.AutoMirrored.Rounded.CompareArrows
                        StudioTab.DIAGNOSTICS -> Icons.Rounded.CellTower
                    }
                    NavigationBarItem(
                        selected = state.selectedTab == tab,
                        onClick = { vm.selectTab(tab) },
                        icon = { Icon(icon, contentDescription = tab.label) },
                        label = { Text(tab.label, maxLines = 1) }
                    )
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            saveableStateHolder.SaveableStateProvider(state.selectedTab) {
                when (state.selectedTab) {
                    StudioTab.STATUS -> StatusScreen(
                        state = state,
                        onRetry = { vm.refreshAll(rescanMbns = false) },
                        onHintAction = vm::applyHint,
                        onInspectProfile = vm::inspectProfile,
                        onSwitchSlot = { slot ->
                            vm.setTargetSlot(slot)
                            vm.selectTab(StudioTab.PROFILES)
                        },
                        onRestoreOriginal = vm::requestRestoreOriginal,
                        onClearAutoApply = vm::clearAutoApply
                    )

                    StudioTab.PROFILES -> ProfilesScreen(
                        state = state,
                        filteredProfiles = filteredProfiles,
                        onSelectTargetSlot = vm::setTargetSlot,
                        onQueryChange = vm::setSearchQuery,
                        onFilterChange = vm::setFilter,
                        onInspect = vm::inspectProfile,
                        onQuickCompare = vm::openCompareWith,
                        onTogglePin = vm::togglePin,
                        onToggleAutoApply = vm::toggleAutoApply
                    )

                    StudioTab.DIFF -> DiffScreen(
                        state = state,
                        onSelectA = vm::setDiffProfileA,
                        onSelectB = vm::setDiffProfileB,
                        onSwap = vm::swapDiffProfiles,
                        onToggleChangedOnly = vm::setDiffShowChangedOnly
                    )

                    StudioTab.DIAGNOSTICS -> DiagnosticsScreen(
                        state = state,
                        onSelectSlot = vm::setDiagSelectedSlot,
                        onRefresh = vm::refreshDiagnosticsOnly,
                        onToggleAutoRefresh = vm::toggleAutoRefresh
                    )
                }
            }
        }
    }

    state.inspectedProfile?.let { profile ->
        val activeSlots = state.snapshots
            .filter { it.activeConfig?.active?.id == profile.summary.id }
            .map { it.slot }
        val originalSlots = state.snapshots
            .filter { it.originalBackup?.profile?.id == profile.summary.id }
            .map { it.slot }

        val availableSlots = state.snapshots
            .filter { it.hasActiveSim }
            .map { it.slot }
            .ifEmpty { listOf(0) }

        ProfileInspectorSheet(
            profile = profile,
            activeSlots = activeSlots,
            originalSlots = originalSlots,
            availableSlots = availableSlots,
            targetSlot = state.targetSlot,
            onCompare = vm::openCompareWith,
            onApplyToSlot = { slot, target -> vm.requestSwitch(slot, target, isRestore = false) },
            onShowMessage = vm::showMessage,
            onDismiss = vm::dismissInspector
        )
    }

    state.pendingSwitch?.let { req ->
        val currentProfile = state.snapshots.firstOrNull { it.slot == req.sub }?.activeConfig?.active
        SwitchConfirmDialog(
            sub = req.sub,
            currentProfile = currentProfile,
            target = req.target,
            isRestore = req.isRestore,
            isSwitching = state.isSwitching,
            onConfirm = vm::confirmSwitch,
            onDismiss = vm::dismissSwitchDialog
        )
    }

    if (state.showSafetyDialog) {
        ModemInfoDialog(
            state = state,
            onRescanMbns = {
                vm.setShowSafetyDialog(false)
                vm.refreshAll(rescanMbns = true)
            },
            onDismiss = { vm.setShowSafetyDialog(false) }
        )
    }
}

@Composable
private fun ModemInfoDialog(
    state: ModemStudioUiState,
    onRescanMbns: () -> Unit,
    onDismiss: () -> Unit
) {
    val probe = state.probe
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.Info, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
        title = { Text("Modem Info & Safety", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (probe != null) {
                    KeyValueRow(
                        label = "QMI_PDC",
                        value = if (probe.pdcAvailable) "node ${probe.pdcNode} : port ${probe.pdcPort}" else "Unavailable",
                        monospace = true
                    )
                    KeyValueRow(
                        label = "QMI_NAS",
                        value = if (probe.nasAvailable) "node ${probe.nasNode} : port ${probe.nasPort}" else "Unavailable",
                        monospace = true
                    )
                    KeyValueRow(
                        label = "QMI_DMS",
                        value = if (probe.dmsAvailable) "node ${probe.dmsNode} : port ${probe.dmsPort}" else "Unavailable",
                        monospace = true
                    )
                    state.hwBands?.let { hw ->
                        KeyValueRow(
                            label = "HW Bands",
                            value = "${hw.lteBands.size} LTE · ${hw.nr5gBands.size} NR5G"
                        )
                    }
                    KeyValueRow(
                        label = "Profiles",
                        value = "${state.profiles.size} preloaded (${state.matchedAnalysisCount} matched)"
                    )
                    OutlinedButton(
                        onClick = onRescanMbns,
                        enabled = !state.isAnalyzingMbns,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (state.isAnalyzingMbns) "Scanning MBNs..." else "Rescan MBN Files")
                    }
                    HorizontalDivider(color = modemColors.border)
                }

                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "• Preloaded signed SW MBNs only — switches between vendor carrier configs already on device.",
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    text = "• Non-destructive by design — never deletes, deactivates, or alters raw EFS/NV partitions.",
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    text = "• Automatic Restore Original snapshot per SIM.",
                    style = MaterialTheme.typography.bodySmall
                )

                HorizontalDivider(color = modemColors.border)
                KeyValueRow(label = "Version", value = "v${BuildConfig.VERSION_NAME}", monospace = true)
                KeyValueRow(label = "Developer", value = "ziadzero")
                OutlinedButton(
                    onClick = { openExternalUrl(context, "https://github.com/Ziadzero0") },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("GitHub · Ziadzero0")
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Close")
            }
        }
    )
}

private fun shareTextReport(context: Context, text: String) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, "Modem Studio Diagnostic Report")
        putExtra(Intent.EXTRA_TEXT, text)
    }
    val chooser = Intent.createChooser(send, "Share Modem Studio Report").apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { context.startActivity(chooser) }
}

private fun openExternalUrl(context: Context, url: String) {
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { context.startActivity(intent) }
}
