package com.modemstudio.app.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.CompareArrows
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.modemstudio.app.domain.ProfileDiffEngine
import com.modemstudio.app.domain.model.DiffField
import com.modemstudio.app.domain.model.EnrichedProfile
import com.modemstudio.app.ui.ModemStudioUiState
import com.modemstudio.app.ui.components.CleanCard
import com.modemstudio.app.ui.components.EmptyStateCard
import com.modemstudio.app.ui.components.KeyValueRow
import com.modemstudio.app.ui.components.MicroTag
import com.modemstudio.app.ui.components.ProfilePickerSheet
import com.modemstudio.app.ui.theme.modemColors

private enum class PickerSlot { A, B }

private val TECHNICAL_SUMMARY_LABELS = setOf("AudioProfile1", "EVS Bandwidth")

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DiffScreen(
    state: ModemStudioUiState,
    onSelectA: (String) -> Unit,
    onSelectB: (String) -> Unit,
    onSwap: () -> Unit,
    onToggleChangedOnly: (Boolean) -> Unit
) {
    var activePicker by remember { mutableStateOf<PickerSlot?>(null) }
    var showTechDiff by remember { mutableStateOf(false) }
    var showEfsDiff by remember { mutableStateOf(false) }
    var showNvDiff by remember { mutableStateOf(false) }

    val profileById = remember(state.profiles, state.snapshots) {
        val map = LinkedHashMap<String, EnrichedProfile>()
        for (s in state.snapshots) {
            s.originalBackup?.profile?.let { p ->
                map[p.id] = EnrichedProfile(p, null)
            }
            s.activeConfig?.active?.let { p ->
                map[p.id] = EnrichedProfile(p, s.activeAnalysis)
            }
        }
        for (p in state.profiles) {
            map[p.summary.id] = p
        }
        map
    }

    val profileA = state.diffProfileAId?.let { profileById[it] }
    val profileB = state.diffProfileBId?.let { profileById[it] }
    val diff = remember(profileA, profileB) {
        if (profileA != null && profileB != null) ProfileDiffEngine.diff(profileA, profileB) else null
    }
    val sem = modemColors

    activePicker?.let { slot ->
        ProfilePickerSheet(
            title = if (slot == PickerSlot.A) "Select Profile A" else "Select Profile B",
            profiles = state.profiles,
            snapshots = state.snapshots,
            selectedId = if (slot == PickerSlot.A) state.diffProfileAId else state.diffProfileBId,
            onSelect = { chosen ->
                if (slot == PickerSlot.A) onSelectA(chosen) else onSelectB(chosen)
                activePicker = null
            },
            onDismiss = { activePicker = null }
        )
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(key = "selectors") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                SelectorSlotCard(
                    slotTag = "Profile A",
                    profile = profileA,
                    onClick = { activePicker = PickerSlot.A },
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = onSwap) {
                    Icon(Icons.Rounded.SwapHoriz, contentDescription = "Swap profiles")
                }
                SelectorSlotCard(
                    slotTag = "Profile B",
                    profile = profileB,
                    onClick = { activePicker = PickerSlot.B },
                    modifier = Modifier.weight(1f)
                )
            }
        }

        item(key = "changed_toggle") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Changes only",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium
                )
                Switch(
                    checked = state.diffShowChangedOnly,
                    onCheckedChange = onToggleChangedOnly
                )
            }
        }

        if (diff == null) {
            item(key = "empty_diff") {
                EmptyStateCard(
                    icon = Icons.AutoMirrored.Rounded.CompareArrows,
                    title = "Compare Two Profiles",
                    message = "Select Profile A and Profile B above to see side-by-side differences."
                )
            }
            return@LazyColumn
        }

        if (diff.identicalMbnUnavailable) {
            item(key = "partial_warn") {
                Surface(
                    color = sem.warningSoft,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Rounded.WarningAmber, contentDescription = null, tint = sem.warning)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "One or both profiles lack a matched MBN file; deep comparison is partial.",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }
        }

        val cleanRows = diff.summaryChanges.filter { it.label !in TECHNICAL_SUMMARY_LABELS }
        val visibleRows = if (state.diffShowChangedOnly) cleanRows.filter { it.changed } else cleanRows

        item(key = "summary_card") {
            CleanCard {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Feature Comparison",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            text = "${cleanRows.count { it.changed }} changed",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (visibleRows.isEmpty()) {
                        Text(
                            text = "No feature differences detected.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        visibleRows.forEachIndexed { idx, row ->
                            DiffSummaryRow(row)
                            if (idx < visibleRows.lastIndex) HorizontalDivider(color = sem.border)
                        }
                    }
                }
            }
        }

        val rawAudioRows = diff.summaryChanges.filter { it.label in TECHNICAL_SUMMARY_LABELS }
        item(key = "technical_diff_hdr") {
            DiffToggleCard(
                title = "Technical Diff",
                subtitle = "${diff.efsChanges.size} EFS · ${diff.nvChanges.size} NV · raw parameters",
                expanded = showTechDiff,
                onToggle = { showTechDiff = !showTechDiff }
            )
        }

        if (showTechDiff) {
            if (rawAudioRows.isNotEmpty() || diff.addedDomains.isNotEmpty() || diff.removedDomains.isNotEmpty()) {
                item(key = "tech_diff_raw") {
                    CleanCard {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            rawAudioRows.forEach { row ->
                                DiffSummaryRow(row)
                            }
                            if (diff.addedDomains.isNotEmpty() || diff.removedDomains.isNotEmpty()) {
                                if (rawAudioRows.isNotEmpty()) HorizontalDivider(color = sem.border)
                                Text(
                                    text = "Carrier Domains",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    diff.addedDomains.forEach { d -> MicroTag("+ $d", sem.goodSoft, sem.good) }
                                    diff.removedDomains.forEach { d -> MicroTag("- $d", sem.warningSoft, sem.warning) }
                                }
                            }
                        }
                    }
                }
            }

            item(key = "efs_diff_hdr") {
                DiffToggleCard(
                    title = "EFS Changes (${diff.efsChanges.size})",
                    expanded = showEfsDiff,
                    onToggle = { showEfsDiff = !showEfsDiff }
                )
            }

            if (showEfsDiff) {
                if (diff.efsChanges.isEmpty()) {
                    item(key = "efs_empty") {
                        Text(
                            text = "No EFS differences.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 4.dp)
                        )
                    }
                } else {
                    items(
                        items = diff.efsChanges,
                        key = { "efs_${it.path}" },
                        contentType = { "efs_diff_row" }
                    ) { e ->
                        val szA = e.sizeA?.let { "${it}B" } ?: "—"
                        val szB = e.sizeB?.let { "${it}B" } ?: "—"
                        KeyValueRow(e.path, "$szA -> $szB", monospace = true)
                    }
                }
            }

            item(key = "nv_diff_hdr") {
                DiffToggleCard(
                    title = "NV Item Changes (${diff.nvChanges.size})",
                    expanded = showNvDiff,
                    onToggle = { showNvDiff = !showNvDiff }
                )
            }

            if (showNvDiff) {
                if (diff.nvChanges.isEmpty()) {
                    item(key = "nv_empty") {
                        Text(
                            text = "No NV differences.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 4.dp)
                        )
                    }
                } else {
                    items(
                        items = diff.nvChanges,
                        key = { "nv_${it.nvId}" },
                        contentType = { "nv_diff_row" }
                    ) { nv ->
                        Column(modifier = Modifier.padding(vertical = 3.dp, horizontal = 4.dp)) {
                            Text(
                                text = "NV #${nv.nvId}",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "A: ${nv.hexA ?: "—"}\nB: ${nv.hexB ?: "—"}",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DiffToggleCard(
    title: String,
    subtitle: String? = null,
    expanded: Boolean,
    onToggle: () -> Unit
) {
    CleanCard {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggle)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Icon(
                imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                contentDescription = if (expanded) "Collapse" else "Expand",
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun SelectorSlotCard(
    slotTag: String,
    profile: EnrichedProfile?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val formatted = profile?.formatted
    CleanCard(modifier = modifier, onClick = onClick) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = slotTag,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = formatted?.title ?: "Select profile",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = formatted?.subtitle ?: "Tap to choose",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun DiffSummaryRow(row: DiffField<String>) {
    Surface(
        color = if (row.changed) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f)
        } else {
            MaterialTheme.colorScheme.surface
        },
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(
                text = row.label,
                style = MaterialTheme.typography.labelMedium,
                color = if (row.changed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "A: ${row.valueA}",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = "B: ${row.valueB}",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = if (row.changed) FontWeight.SemiBold else FontWeight.Normal,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}
