package com.modemstudio.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Autorenew
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.SimCard
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.modemstudio.app.domain.ProfileFormatter
import com.modemstudio.app.domain.model.AutoApplyOutcome
import com.modemstudio.app.domain.model.AutoApplyRecord
import com.modemstudio.app.domain.model.AutoApplyTarget
import com.modemstudio.app.domain.model.EnrichedProfile
import com.modemstudio.app.domain.model.SimSlotSnapshot
import com.modemstudio.app.domain.model.SmartHint
import com.modemstudio.app.domain.model.formatBandwidthMhz
import com.modemstudio.app.ui.ModemStudioUiState
import com.modemstudio.app.ui.components.CleanCard
import com.modemstudio.app.ui.components.EmptyStateCard
import com.modemstudio.app.ui.components.MetricTile
import com.modemstudio.app.ui.components.MicroTag
import com.modemstudio.app.ui.theme.modemColors

@Composable
fun StatusScreen(
    state: ModemStudioUiState,
    onRetry: () -> Unit,
    onHintAction: (SmartHint) -> Unit,
    onInspectProfile: (EnrichedProfile) -> Unit,
    onSwitchSlot: (Int) -> Unit,
    onRestoreOriginal: (Int) -> Unit,
    onClearAutoApply: (Int) -> Unit
) {
    if (state.isLoading && state.snapshots.isEmpty()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            CircularProgressIndicator()
            Spacer(modifier = Modifier.height(14.dp))
            Text(
                text = "Reading modem status...",
                style = MaterialTheme.typography.titleSmall
            )
        }
        return
    }

    Column(modifier = Modifier.fillMaxSize()) {
        if (state.isAnalyzingMbns || state.isAutoApplying) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            if (!state.hasRoot || state.errorMessage != null) {
                item(key = "error") {
                    EmptyStateCard(
                        icon = Icons.Rounded.ErrorOutline,
                        title = if (!state.hasRoot) "Root Access Required" else "Modem Unavailable",
                        message = state.errorMessage ?: "Unable to read modem profiles.",
                        actionLabel = "Retry",
                        onAction = onRetry
                    )
                }
            }

            items(state.snapshots, key = { it.slot }) { snap ->
                if (!snap.hasActiveSim) {
                    DisabledSimCard(
                        slot = snap.slot,
                        autoTarget = state.autoApplyTargets[snap.slot],
                        onClearAutoApply = { onClearAutoApply(snap.slot) }
                    )
                } else {
                    val matchedProfile = snap.activeConfig?.active?.let { act ->
                        state.profiles.firstOrNull { it.summary.id == act.id }
                            ?: EnrichedProfile(summary = act, analysis = snap.activeAnalysis)
                    }
                    val slotHints = state.hints.filter { it.slot == snap.slot }

                    SimStatusCard(
                        snapshot = snap,
                        activeProfile = matchedProfile,
                        isAnalyzing = state.isAnalyzingMbns,
                        warnings = slotHints,
                        autoTarget = state.autoApplyTargets[snap.slot],
                        lastAutoRecord = state.lastAutoApplyRecords[snap.slot],
                        onHintAction = onHintAction,
                        onInspect = { matchedProfile?.let(onInspectProfile) },
                        onSwitch = { onSwitchSlot(snap.slot) },
                        onRestoreOriginal = { onRestoreOriginal(snap.slot) },
                        onClearAutoApply = { onClearAutoApply(snap.slot) }
                    )
                }
            }
        }
    }
}

@Composable
private fun DisabledSimCard(
    slot: Int,
    autoTarget: AutoApplyTarget? = null,
    onClearAutoApply: () -> Unit = {}
) {
    CleanCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                    shape = CircleShape,
                    modifier = Modifier.size(34.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.SimCard,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                Column {
                    Text(
                        text = "SIM ${slot + 1}",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "Disabled or No SIM",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            if (autoTarget != null) {
                AutoBootBanner(
                    autoTarget = autoTarget,
                    lastAutoRecord = null,
                    onClearAutoApply = onClearAutoApply
                )
            }
        }
    }
}

@Composable
private fun SimStatusCard(
    snapshot: SimSlotSnapshot,
    activeProfile: EnrichedProfile?,
    isAnalyzing: Boolean,
    warnings: List<SmartHint>,
    autoTarget: AutoApplyTarget?,
    lastAutoRecord: AutoApplyRecord?,
    onHintAction: (SmartHint) -> Unit,
    onInspect: () -> Unit,
    onSwitch: () -> Unit,
    onRestoreOriginal: () -> Unit,
    onClearAutoApply: () -> Unit
) {
    val sem = modemColors
    val active = snapshot.activeConfig?.active
    val live = snapshot.liveNetwork
    val nas = snapshot.nasStatus
    val analysis = snapshot.activeAnalysis
    val backup = snapshot.originalBackup
    val canRestore = backup != null && active?.id != backup.profile.id
    val formatted = activeProfile?.formatted

    CleanCard(highlighted = live?.isPreferredDataSim == true) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f),
                        shape = CircleShape,
                        modifier = Modifier.size(38.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.SimCard,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                    Column {
                        val headerTitle = buildString {
                            append("SIM ${snapshot.slot + 1}")
                            if (!live?.operatorName.isNullOrBlank()) {
                                append(" · ")
                                append(live?.operatorName)
                            }
                        }
                        Text(
                            text = headerTitle,
                            style = MaterialTheme.typography.titleMedium
                        )
                        val country = ProfileFormatter.countryName(live?.countryIso)
                        if (country != null || !live?.mccMnc.isNullOrBlank()) {
                            Text(
                                text = listOfNotNull(country, live?.mccMnc?.takeIf { it.isNotBlank() }).joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                if (live?.isPreferredDataSim == true) {
                    MicroTag("Data", sem.infoSoft, sem.info)
                }
            }

            HorizontalDivider(color = sem.border)

            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = formatted?.title ?: "(No active profile)",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (active != null) {
                    Text(
                        text = buildString {
                            append(formatted?.subtitle ?: active.description)
                            append(" · ")
                            append(active.versionHex)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            val voiceVal = when {
                analysis != null -> analysis.maxCodec.shortLabel
                isAnalyzing -> "Scanning..."
                else -> "—"
            }
            val callingVal = when {
                live == null && analysis == null -> "—"
                live?.vowifiRegistered == true && live.volteCapable -> "VoLTE · VoWiFi"
                live?.volteCapable == true -> "VoLTE"
                live?.vowifiRegistered == true -> "VoWiFi"
                analysis?.volteEnabled == true -> "VoLTE Ready"
                else -> "Cellular"
            }

            val caCount = nas?.caInfo?.carrierCount ?: 0
            val networkVal = when {
                live == null -> "Offline"
                live.isDcNrRestricted -> "5G Restricted"
                live.dataRat.contains("NR", ignoreCase = true) || live.isNrAvailable -> "5G NR"
                nas?.endcEnabled == false -> "5G Paused"
                caCount >= 2 -> "4G+ · ${caCount}CA"
                live.isUsingCarrierAggregation -> "4G+ CA"
                else -> live.dataRat
            }
            val networkColor = when {
                networkVal == "5G NR" || networkVal.startsWith("4G+") -> sem.good
                networkVal == "5G Restricted" -> sem.warning
                else -> Color.Unspecified
            }

            if (autoTarget != null) {
                AutoBootBanner(
                    autoTarget = autoTarget,
                    lastAutoRecord = lastAutoRecord,
                    onClearAutoApply = onClearAutoApply
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                MetricTile("Voice", voiceVal, Modifier.weight(1f))
                MetricTile("Calling", callingVal, Modifier.weight(1f))
                MetricTile("Network", networkVal, Modifier.weight(1f), valueColor = networkColor)
            }

            val radioCaption = buildString {
                val ca = nas?.caInfo
                if (ca != null && ca.allCarriers.isNotEmpty()) {
                    append(ca.allCarriers.joinToString(" + ") { it.band })
                    if (ca.totalBwKhz > 0) append(" · ${formatBandwidthMhz(ca.totalBwKhz)}")
                } else if (!nas?.rfBands.isNullOrEmpty()) {
                    val rf = nas!!.rfBands.first()
                    append(rf.band)
                    if (rf.bwKhz > 0) append(" · ${formatBandwidthMhz(rf.bwKhz)}")
                }
                val rsrp = nas?.signal?.nr5g?.rsrp ?: nas?.signal?.lte?.rsrp
                if (rsrp != null) {
                    if (isNotEmpty()) append(" · ")
                    append("RSRP $rsrp dBm")
                }
            }
            if (radioCaption.isNotEmpty()) {
                Text(
                    text = radioCaption,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            warnings.forEach { hint ->
                Surface(
                    color = sem.warningSoft,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.WarningAmber,
                                contentDescription = null,
                                tint = sem.warning,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = hint.title,
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (hint.actionLabel != null && hint.suggestedFilter != null) {
                            TextButton(
                                onClick = { onHintAction(hint) },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                            ) {
                                Text(hint.actionLabel, style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }
            }

            if (autoTarget != null) {
                AutoBootBanner(
                    autoTarget = autoTarget,
                    lastAutoRecord = lastAutoRecord,
                    onClearAutoApply = onClearAutoApply
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onInspect,
                    enabled = active != null,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Rounded.Visibility, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Details")
                }
                FilledTonalButton(
                    onClick = onSwitch,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Rounded.SwapHoriz, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Switch")
                }
            }

            if (canRestore) {
                val origTitle = EnrichedProfile(backup.profile, null).formatted.title
                TextButton(
                    onClick = onRestoreOriginal,
                    modifier = Modifier.align(Alignment.CenterHorizontally)
                ) {
                    Icon(Icons.Rounded.Restore, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Restore Original ($origTitle)",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun AutoBootBanner(
    autoTarget: AutoApplyTarget,
    lastAutoRecord: AutoApplyRecord?,
    onClearAutoApply: () -> Unit
) {
    val sem = modemColors
    val matchingRecord = lastAutoRecord?.takeIf { it.targetId == autoTarget.id }
    val isFailed = matchingRecord?.outcome == AutoApplyOutcome.FAILED
    val subtitle = when (matchingRecord?.outcome) {
        AutoApplyOutcome.FAILED -> matchingRecord.message
        AutoApplyOutcome.APPLIED -> "Applied after last reboot"
        else -> null
    }
    Surface(
        color = if (isFailed) sem.warningSoft else MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Autorenew,
                    contentDescription = null,
                    tint = if (isFailed) sem.warning else MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Column {
                    Text(
                        text = "Auto on boot: ${autoTarget.displayTitle}",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (!subtitle.isNullOrBlank()) {
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isFailed) sem.warning else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
            TextButton(
                onClick = onClearAutoApply,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
            ) {
                Text("Clear", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}
