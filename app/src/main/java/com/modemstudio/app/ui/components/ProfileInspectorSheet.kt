package com.modemstudio.app.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.CompareArrows
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.modemstudio.app.domain.model.EnrichedProfile
import com.modemstudio.app.ui.theme.modemColors

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ProfileInspectorSheet(
    profile: EnrichedProfile,
    activeSlots: List<Int>,
    originalSlots: List<Int>,
    availableSlots: List<Int> = listOf(0, 1),
    targetSlot: Int,
    onCompare: (EnrichedProfile) -> Unit,
    onApplyToSlot: (Int, EnrichedProfile) -> Unit,
    onShowMessage: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val context = LocalContext.current
    val sem = modemColors
    val analysis = profile.analysis
    val formatted = profile.formatted

    var showTech by remember(profile.summary.id) { mutableStateOf(false) }
    var showEfs by remember(profile.summary.id) { mutableStateOf(false) }
    var showNv by remember(profile.summary.id) { mutableStateOf(false) }

    val sortedEfs = remember(profile.summary.id, showEfs) {
        if (showEfs && analysis != null) {
            analysis.efsSizes.entries.sortedBy { it.key }.map { it.key to it.value }
        } else {
            emptyList()
        }
    }
    val sortedNv = remember(profile.summary.id, showNv) {
        if (showNv && analysis != null) {
            analysis.nvItemsHex.entries.sortedBy { it.key }.map { it.key to it.value }
        } else {
            emptyList()
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 680.dp)
        ) {
            LazyColumn(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item(key = "header") {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = formatted.title,
                            style = MaterialTheme.typography.titleLarge
                        )
                        Text(
                            text = "${formatted.subtitle} · ${profile.summary.versionHex} · ${formatKb(profile.summary.size)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        if (activeSlots.isNotEmpty() || originalSlots.isNotEmpty()) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                activeSlots.forEach { slot ->
                                    MicroTag("Active SIM ${slot + 1}", sem.goodSoft, sem.good)
                                }
                                originalSlots.forEach { slot ->
                                    MicroTag("Original SIM ${slot + 1}", sem.infoSoft, sem.info)
                                }
                            }
                        }
                    }
                }

                item(key = "capabilities") {
                    if (analysis == null) {
                        CleanCard {
                            Text(
                                text = "This profile exists in QMI_PDC without a matched MBN file on /vendor. Static inspection is unavailable, while activation still works.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(14.dp)
                            )
                        }
                    } else {
                        val fiveGValue = buildList {
                            if (analysis.has5gPolicy) add("Policy")
                            if (analysis.dssEnabled) add("DSS")
                            if (analysis.hasXToNr) add("X2NR")
                            if (analysis.hasNrcaCombos) add("NRCA")
                            if (analysis.hasVonrSupport) add("VoNR")
                        }.joinToString(" · ").ifEmpty { "Default" }

                        val wifiValue = when {
                            !analysis.vowifiConfigPresent -> "Not Set"
                            analysis.hasDynamicEpdg -> "Dynamic"
                            else -> "Static ePDG"
                        }

                        CleanCard {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    MetricTile(
                                        label = "Voice Codec",
                                        value = analysis.maxCodec.shortLabel,
                                        modifier = Modifier.weight(1f)
                                    )
                                    MetricTile(
                                        label = "Wi-Fi Calling",
                                        value = wifiValue,
                                        valueColor = if (analysis.vowifiConfigPresent && !analysis.hasDynamicEpdg) sem.warning else Color.Unspecified,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    MetricTile(
                                        label = "VoLTE IMS",
                                        value = if (analysis.volteEnabled) "Enabled" else "Default",
                                        modifier = Modifier.weight(1f)
                                    )
                                    MetricTile(
                                        label = "5G Features",
                                        value = fiveGValue,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }
                    }
                }

                if (analysis != null && analysis.warnings.isNotEmpty()) {
                    item(key = "warnings") {
                        Surface(
                            color = sem.warningSoft,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = "Notes",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = sem.warning
                                )
                                analysis.warnings.forEach { w ->
                                    Text(
                                        text = "• $w",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                            }
                        }
                    }
                }

                item(key = "tech_header") {
                    SectionToggleHeader(
                        title = "Technical Details",
                        subtitle = buildString {
                            append("Config ID")
                            if (analysis != null) {
                                append(", ${analysis.efsCount} EFS, ${analysis.nvCount} NV")
                            }
                        },
                        expanded = showTech,
                        onToggle = { showTech = !showTech }
                    )
                }

                if (showTech) {
                    item(key = "tech_metadata") {
                        CleanCard {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                if (analysis != null) {
                                    KeyValueRow("Relative Path", analysis.relativePath ?: "—", monospace = true)
                                    KeyValueRow("AudioProfile1", analysis.audioProfileRaw ?: "(Not set)", monospace = true)
                                    if (analysis.hasEvsSection) {
                                        KeyValueRow(
                                            "EVS Params",
                                            "bw=${analysis.evsBandwidthCode ?: "?"}, bitrate=${analysis.evsBitrate ?: "?"}",
                                            monospace = true
                                        )
                                    }
                                    KeyValueRow(
                                        "RAT Order",
                                        analysis.ratAcqOrder.takeIf { it.isNotEmpty() }?.joinToString(" -> ") ?: "(Default)"
                                    )
                                    if (analysis.staticEpdgFqdn != null) {
                                        KeyValueRow("Static ePDG", analysis.staticEpdgFqdn, monospace = true)
                                    }
                                    if (analysis.hardcodedDomains.isNotEmpty()) {
                                        KeyValueRow("Embedded URIs", analysis.hardcodedDomains.joinToString(", "), monospace = true)
                                    }
                                    if (!analysis.fullPath.isNullOrBlank()) {
                                        KeyValueRow("MBN Path", analysis.fullPath, monospace = true)
                                    }
                                }

                                KeyValueRow("Storage Tier", profile.summary.storageType.name, monospace = true)
                                KeyValueRow("Config ID", profile.summary.id, monospace = true)
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End
                                ) {
                                    TextButton(onClick = {
                                        copyToClipboard(context, "QMI Config ID", profile.summary.id)
                                        onShowMessage("Config ID copied")
                                    }) {
                                        Icon(Icons.Rounded.ContentCopy, contentDescription = null)
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("Copy ID")
                                    }
                                }
                            }
                        }
                    }

                    if (analysis != null && !analysis.carrierPolicyXml.isNullOrBlank()) {
                        item(key = "tech_xml") {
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
                                            text = "carrier_policy.xml",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        TextButton(onClick = {
                                            copyToClipboard(context, "carrier_policy.xml", analysis.carrierPolicyXml)
                                            onShowMessage("carrier_policy.xml copied")
                                        }) {
                                            Icon(Icons.Rounded.ContentCopy, contentDescription = null)
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Text("Copy XML")
                                        }
                                    }
                                    Surface(
                                        color = sem.codeBg,
                                        shape = RoundedCornerShape(8.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(
                                            text = analysis.carrierPolicyXml,
                                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                            modifier = Modifier
                                                .horizontalScroll(rememberScrollState())
                                                .padding(10.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (analysis != null && analysis.efsSizes.isNotEmpty()) {
                        item(key = "efs_hdr") {
                            SectionToggleHeader(
                                title = "EFS Files (${analysis.efsCount})",
                                expanded = showEfs,
                                onToggle = { showEfs = !showEfs }
                            )
                        }
                        if (showEfs) {
                            items(
                                items = sortedEfs,
                                key = { "efs_${it.first}" },
                                contentType = { "efs_row" }
                            ) { (path, sz) ->
                                KeyValueRow(path, "$sz B", monospace = true)
                            }
                        }
                    }

                    if (analysis != null && analysis.nvItemsHex.isNotEmpty()) {
                        item(key = "nv_hdr") {
                            SectionToggleHeader(
                                title = "NV Items (${analysis.nvCount})",
                                expanded = showNv,
                                onToggle = { showNv = !showNv }
                            )
                        }
                        if (showNv) {
                            items(
                                items = sortedNv,
                                key = { "nv_${it.first}" },
                                contentType = { "nv_row" }
                            ) { (id, hex) ->
                                KeyValueRow("NV #$id", hex, monospace = true)
                            }
                        }
                    }
                }
            }

            HorizontalDivider(color = sem.border)
            val normalizedAvailable = availableSlots.distinct().ifEmpty { listOf(0) }
            val primarySlot = if (targetSlot in normalizedAvailable) targetSlot else normalizedAvailable.first()
            val primaryActive = primarySlot in activeSlots

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = { onCompare(profile) },
                    modifier = Modifier.weight(0.95f)
                ) {
                    Icon(Icons.AutoMirrored.Rounded.CompareArrows, contentDescription = null)
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Compare", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (normalizedAvailable.size >= 2) {
                    val secondarySlot = normalizedAvailable.first { it != primarySlot }
                    val secondaryActive = secondarySlot in activeSlots
                    FilledTonalButton(
                        onClick = { onApplyToSlot(secondarySlot, profile) },
                        enabled = !secondaryActive,
                        modifier = Modifier.weight(0.9f)
                    ) {
                        Text(
                            text = if (secondaryActive) "On SIM ${secondarySlot + 1}" else "SIM ${secondarySlot + 1}",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Button(
                    onClick = { onApplyToSlot(primarySlot, profile) },
                    enabled = !primaryActive,
                    modifier = Modifier.weight(1.1f)
                ) {
                    Text(
                        text = if (primaryActive) "Active SIM ${primarySlot + 1}" else "Apply SIM ${primarySlot + 1}",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun SectionToggleHeader(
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
