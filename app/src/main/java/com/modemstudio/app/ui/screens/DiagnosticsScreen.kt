package com.modemstudio.app.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.CellTower
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.PauseCircle
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.modemstudio.app.domain.ProfileFormatter
import com.modemstudio.app.domain.model.CaCarrier
import com.modemstudio.app.domain.model.CallCodecRecord
import com.modemstudio.app.domain.model.HardwareBandCapabilities
import com.modemstudio.app.domain.model.NasSubStatus
import com.modemstudio.app.domain.model.SimLiveNetworkInfo
import com.modemstudio.app.domain.model.earfcnToLteBand
import com.modemstudio.app.domain.model.formatBandwidthMhz
import com.modemstudio.app.ui.ModemStudioUiState
import com.modemstudio.app.ui.components.CleanCard
import com.modemstudio.app.ui.components.CollapsibleSection
import com.modemstudio.app.ui.components.EmptyStateCard
import com.modemstudio.app.ui.components.KeyValueRow
import com.modemstudio.app.ui.components.MetricTile
import com.modemstudio.app.ui.components.MicroTag
import com.modemstudio.app.ui.theme.modemColors
import java.util.Locale

@Composable
fun DiagnosticsScreen(
    state: ModemStudioUiState,
    onSelectSlot: (Int) -> Unit,
    onRefresh: () -> Unit,
    onToggleAutoRefresh: () -> Unit
) {
    val activeSlots = remember(state.snapshots) { state.snapshots.filter { it.hasActiveSim } }
    val snapshot = state.snapshots.firstOrNull { it.slot == state.diagSelectedSlot && it.hasActiveSim }
        ?: activeSlots.firstOrNull()
        ?: state.snapshots.firstOrNull { it.slot == state.diagSelectedSlot }
        ?: state.snapshots.firstOrNull()

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        if (activeSlots.size != 1) {
            item(key = "slot_toggle") {
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    val slots = listOf(0, 1)
                    slots.forEachIndexed { idx, slot ->
                        val shortCarrier = ProfileFormatter.shortCarrierName(
                            state.snapshots.firstOrNull { it.slot == slot }?.liveNetwork?.operatorName
                        )
                        val label = if (shortCarrier != null) "SIM ${slot + 1} · $shortCarrier" else "SIM ${slot + 1}"
                        SegmentedButton(
                            selected = state.diagSelectedSlot == slot,
                            onClick = { onSelectSlot(slot) },
                            shape = SegmentedButtonDefaults.itemShape(index = idx, count = slots.size)
                        ) {
                            Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }

        item(key = "live_radio") {
            LiveRadioCard(
                live = snapshot?.liveNetwork,
                nas = snapshot?.nasStatus,
                autoRefreshEnabled = state.autoRefreshEnabled,
                onToggleAutoRefresh = onToggleAutoRefresh
            )
        }

        item(key = "network_status") {
            FiveGChecklistCard(
                live = snapshot?.liveNetwork,
                nas = snapshot?.nasStatus,
                hwBands = state.hwBands
            )
        }

        item(key = "calls_hdr") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Recent Calls",
                    style = MaterialTheme.typography.titleMedium
                )
                TextButton(onClick = onRefresh) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Refresh")
                }
            }
        }

        if (state.recentCalls.isEmpty()) {
            item(key = "no_calls") {
                EmptyStateCard(
                    icon = Icons.Rounded.GraphicEq,
                    title = "No Recent Calls",
                    message = "Call logs load automatically. Make a VoLTE or Wi-Fi call to inspect negotiated voice codecs."
                )
            }
        } else {
            items(state.recentCalls, key = { "${it.timestamp}_${it.slot}_${it.codecBitmask}" }) { record ->
                CallCodecRowCard(record)
            }
        }

        item(key = "raw_telemetry") {
            TechnicalTelemetryDrawer(
                live = snapshot?.liveNetwork,
                nas = snapshot?.nasStatus,
                hwBands = state.hwBands,
                recentCalls = state.recentCalls
            )
        }
    }
}

@Composable
private fun LiveRadioCard(
    live: SimLiveNetworkInfo?,
    nas: NasSubStatus?,
    autoRefreshEnabled: Boolean,
    onToggleAutoRefresh: () -> Unit
) {
    val sem = modemColors
    val ca = nas?.caInfo
    val rfBands = nas?.rfBands.orEmpty()
    val sig = nas?.signal

    val carriers = remember(ca, rfBands, live) {
        when {
            ca != null && ca.allCarriers.isNotEmpty() -> ca.allCarriers
            rfBands.isNotEmpty() -> rfBands.mapIndexed { i, rf ->
                CaCarrier(
                    isPrimary = i == 0,
                    idx = i,
                    pci = 0,
                    earfcn = rf.channel,
                    bwKhz = rf.bwKhz,
                    bandCode = rf.bandCode,
                    band = rf.band,
                    state = 2,
                    stateName = "ACTIVATED"
                )
            }
            live != null && (live.bandwidthsKhz.isNotEmpty() || live.physicalChannelBandwidthsKhz.isNotEmpty()) -> {
                val bws = live.physicalChannelBandwidthsKhz.ifEmpty { live.bandwidthsKhz }
                val primaryBand = live.channelNumber?.let(::earfcnToLteBand)?.let { "B$it" } ?: live.dataRat
                bws.mapIndexed { i, bw ->
                    CaCarrier(
                        isPrimary = i == 0,
                        idx = i,
                        pci = 0,
                        earfcn = if (i == 0) (live.channelNumber?.toLong() ?: 0L) else 0L,
                        bwKhz = bw,
                        bandCode = 0,
                        band = if (i == 0) primaryBand else "SCC $i",
                        state = 2,
                        stateName = "ACTIVATED"
                    )
                }
            }
            else -> emptyList()
        }
    }

    val totalBwKhz = carriers.sumOf { it.bwKhz }
    val caCount = carriers.size
    val isNr = live?.dataRat?.contains("NR", ignoreCase = true) == true || live?.isNrAvailable == true
    val headline = buildString {
        when {
            live == null && carriers.isEmpty() -> append("Waiting for modem...")
            isNr && caCount >= 2 -> {
                append("5G NR · ${caCount}CA")
                if (totalBwKhz > 0) append(" · ${formatBandwidthMhz(totalBwKhz)}")
            }
            isNr -> {
                append("5G NR")
                if (totalBwKhz > 0) append(" · ${formatBandwidthMhz(totalBwKhz)}")
            }
            caCount >= 2 -> {
                append("4G+ · ${caCount}CA")
                if (totalBwKhz > 0) append(" · ${formatBandwidthMhz(totalBwKhz)}")
            }
            carriers.size == 1 -> {
                val p = carriers.first()
                append("${rfBands.firstOrNull()?.rat ?: live?.dataRat ?: "LTE"} · ${p.band}")
                if (p.bwKhz > 0) append(" · ${formatBandwidthMhz(p.bwKhz)}")
            }
            else -> append(live?.dataRat ?: "Unknown")
        }
    }

    val bandComboSummary = carriers.map { it.band }.filter { it.isNotBlank() }.joinToString(" + ")

    CleanCard {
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
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Live Radio",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = headline,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                LiveModePill(
                    autoRefreshEnabled = autoRefreshEnabled,
                    onClick = onToggleAutoRefresh
                )
            }

            if (sig?.lte != null || sig?.nr5g != null) {
                HorizontalDivider(color = sem.border)
                sig.lte?.let { lte ->
                    val rsrpColor = when {
                        lte.rsrp == null -> Color.Unspecified
                        lte.rsrp >= -95 -> sem.good
                        lte.rsrp >= -112 -> Color.Unspecified
                        else -> sem.warning
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        MetricTile(
                            label = "RSRP",
                            value = lte.rsrp?.let { "$it dBm" } ?: "—",
                            valueColor = rsrpColor,
                            modifier = Modifier.weight(1f)
                        )
                        MetricTile(
                            label = "RSRQ",
                            value = lte.rsrq?.let { "$it dB" } ?: "—",
                            modifier = Modifier.weight(1f)
                        )
                        MetricTile(
                            label = "SINR",
                            value = lte.snrDb?.let { String.format(Locale.US, "%.1f dB", it) } ?: "—",
                            modifier = Modifier.weight(1f)
                        )
                        MetricTile(
                            label = "RSSI",
                            value = lte.rssi?.let { "$it dBm" } ?: "—",
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                sig.nr5g?.let { nr ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        MetricTile(
                            label = "NR RSRP",
                            value = nr.rsrp?.let { "$it dBm" } ?: "—",
                            modifier = Modifier.weight(1f)
                        )
                        MetricTile(
                            label = "NR RSRQ",
                            value = nr.rsrq?.let { "$it dB" } ?: "—",
                            modifier = Modifier.weight(1f)
                        )
                        MetricTile(
                            label = "NR SINR",
                            value = nr.snrDb?.let { String.format(Locale.US, "%.1f dB", it) } ?: "—",
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            if (carriers.isNotEmpty()) {
                HorizontalDivider(color = sem.border)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (caCount >= 2) "Carrier Aggregation" else "Serving Carrier",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (bandComboSummary.isNotBlank()) {
                        Text(
                            text = bandComboSummary,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    carriers.forEach { carrier ->
                        CaCarrierRow(carrier)
                    }
                }
            }
        }
    }
}

@Composable
private fun LiveModePill(
    autoRefreshEnabled: Boolean,
    onClick: () -> Unit
) {
    val sem = modemColors
    val bg = if (autoRefreshEnabled) sem.goodSoft else sem.neutralSoft
    val fg = if (autoRefreshEnabled) sem.good else sem.neutral
    Surface(
        color = bg,
        contentColor = fg,
        shape = RoundedCornerShape(999.dp),
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Surface(
                color = fg,
                shape = CircleShape,
                modifier = Modifier.size(7.dp)
            ) {}
            Text(
                text = if (autoRefreshEnabled) "Live" else "Paused",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

@Composable
private fun CaCarrierRow(carrier: CaCarrier) {
    val sem = modemColors
    val roleLabel = if (carrier.isPrimary) "PCC" else "SCC${carrier.idx}"
    val roleBg = if (carrier.isPrimary) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f) else sem.neutralSoft
    val roleFg = if (carrier.isPrimary) MaterialTheme.colorScheme.primary else sem.neutral

    val stateLabel = when {
        carrier.isPrimary -> "Primary"
        carrier.state == 2 -> "Active"
        else -> "Standby"
    }
    val stateBg = if (carrier.isPrimary || carrier.state == 2) sem.goodSoft else sem.neutralSoft
    val stateFg = if (carrier.isPrimary || carrier.state == 2) sem.good else sem.neutral

    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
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
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f)
            ) {
                MicroTag(roleLabel, roleBg, roleFg)
                Column {
                    val mainLine = buildString {
                        append(carrier.band.ifBlank { "Band" })
                        if (carrier.bwKhz > 0) {
                            append(" · ")
                            append(formatBandwidthMhz(carrier.bwKhz))
                        }
                    }
                    Text(
                        text = mainLine,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    val meta = buildList {
                        if (carrier.earfcn > 0L) add("CH ${carrier.earfcn}")
                        if (carrier.pci > 0) add("PCI ${carrier.pci}")
                        if (carrier.ulConfigured) add("UL CA")
                    }.joinToString(" · ")
                    if (meta.isNotEmpty()) {
                        Text(
                            text = meta,
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            MicroTag(stateLabel, stateBg, stateFg)
        }
    }
}

private enum class CheckState { OK, PAUSED, ISSUE }

@Composable
private fun FiveGChecklistCard(
    live: SimLiveNetworkInfo?,
    nas: NasSubStatus?,
    hwBands: HardwareBandCapabilities?
) {
    val sem = modemColors
    val (bannerText, bannerBg, bannerFg) = remember(live, nas) {
        when {
            live == null -> Triple("Waiting for telephony status", sem.neutralSoft, sem.neutral)
            live.dataRat.contains("NR", ignoreCase = true) || live.isNrAvailable ->
                Triple("5G Active (${live.dataRat})", sem.goodSoft, sem.good)
            live.isDcNrRestricted ->
                Triple("5G Restricted by Carrier", sem.warningSoft, sem.warning)
            nas?.endcEnabled == false ->
                Triple("5G Paused (Wi-Fi / Smart 5G)", sem.infoSoft, sem.info)
            nas != null && (!nas.rats.contains("NR5G") || nas.nr5gDisableMode == 2) ->
                Triple("5G Disabled in Settings", sem.warningSoft, sem.warning)
            !live.isEnDcAvailable ->
                Triple("LTE Only on Current Tower", sem.neutralSoft, sem.neutral)
            else ->
                Triple("5G Ready", sem.goodSoft, sem.good)
        }
    }

    val modemOk = nas != null && nas.rats.contains("NR5G") && nas.nr5gDisableMode != 2
    val modemState = when {
        nas == null -> CheckState.PAUSED
        modemOk -> CheckState.OK
        else -> CheckState.ISSUE
    }
    val modemDetail = when {
        nas == null -> "Unknown"
        modemOk && hwBands != null -> "Ready · ${hwBands.nr5gBands.size} HW bands"
        modemOk -> "Ready · ${nas.nr5gNsaBands.size} pref bands"
        hwBands != null -> "Disabled · ${hwBands.nr5gBands.size} HW bands"
        else -> "Disabled"
    }

    val simAllowed = live?.isDcNrRestricted == false
    val simState = when {
        live == null -> CheckState.PAUSED
        simAllowed -> CheckState.OK
        else -> CheckState.ISSUE
    }
    val simDetail = when {
        live == null -> "Unknown"
        simAllowed -> "Allowed"
        else -> "Restricted"
    }

    val towerState = when {
        live == null -> CheckState.PAUSED
        live.isEnDcAvailable || live.isNrAvailable || live.dataRat.contains("NR", true) -> CheckState.OK
        else -> CheckState.PAUSED
    }
    val towerDetail = when {
        live == null -> "Unknown"
        towerState == CheckState.OK -> "5G Broadcast"
        else -> "LTE Only"
    }

    CleanCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "5G Readiness",
                style = MaterialTheme.typography.titleMedium
            )

            Surface(
                color = bannerBg,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Rounded.CellTower, contentDescription = null, tint = bannerFg, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = bannerText,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = bannerFg
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ChecklistRow("Modem 5G", modemDetail, modemState)
                ChecklistRow("Carrier / SIM", simDetail, simState)
                ChecklistRow("Current Tower", towerDetail, towerState)
            }

            if (live != null) {
                HorizontalDivider(color = sem.border)
                val ca = nas?.caInfo
                val caCount = ca?.carrierCount ?: 0
                val ratText = when {
                    live.dataRat.contains("NR", true) || live.isNrAvailable -> "5G NR"
                    caCount >= 2 -> "4G+ (${caCount}CA)"
                    else -> live.dataRat
                }
                val totalBwKhz = when {
                    ca != null && ca.totalBwKhz > 0 -> ca.totalBwKhz
                    nas?.rfBands?.isNotEmpty() == true -> nas.rfBands.sumOf { it.bwKhz }
                    live.physicalChannelBandwidthsKhz.isNotEmpty() -> live.physicalChannelBandwidthsKhz.sum()
                    else -> live.bandwidthsKhz.sum()
                }
                val bwText = formatBandwidthMhz(totalBwKhz)
                val imsText = when {
                    live.vowifiRegistered && live.volteCapable -> "VoLTE · VoWiFi"
                    live.volteCapable -> "VoLTE"
                    live.vowifiRegistered -> "VoWiFi"
                    else -> "Off"
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    MetricTile("Data RAT", ratText, Modifier.weight(1f))
                    MetricTile("Total BW", bwText, Modifier.weight(1f))
                    MetricTile("IMS", imsText, Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun ChecklistRow(
    label: String,
    value: String,
    state: CheckState
) {
    val sem = modemColors
    val (icon, tint) = when (state) {
        CheckState.OK -> Icons.Rounded.CheckCircle to sem.good
        CheckState.PAUSED -> Icons.Rounded.PauseCircle to sem.neutral
        CheckState.ISSUE -> Icons.Rounded.Cancel to sem.warning
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(imageVector = icon, contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(8.dp))
            Text(text = label, style = MaterialTheme.typography.bodyMedium)
        }
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.SemiBold,
            color = if (state == CheckState.OK) sem.good else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun CallCodecRowCard(record: CallCodecRecord) {
    val sem = modemColors
    CleanCard {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = record.codecLabel,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "SIM ${(record.slot ?: 0) + 1} · ${record.timestamp}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            MicroTag(
                text = if (record.isWifi) "VoWiFi" else "VoLTE",
                containerColor = sem.infoSoft,
                contentColor = sem.info
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TechnicalTelemetryDrawer(
    live: SimLiveNetworkInfo?,
    nas: NasSubStatus?,
    hwBands: HardwareBandCapabilities?,
    recentCalls: List<CallCodecRecord>
) {
    val sem = modemColors
    CollapsibleSection(
        title = "Technical Telemetry",
        subtitle = "QMI_DMS hardware bands, QMI_NAS flags & raw call bitmasks",
        defaultExpanded = false
    ) {
        if (hwBands != null) {
            Text(
                text = "Hardware RF Support (QMI_DMS)",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary
            )
            CollapsibleSection(title = "HW LTE Bands (${hwBands.lteBands.size})") {
                Text(
                    text = hwBands.lteBands.joinToString(", ") { "B$it" }.ifEmpty { "None" },
                    style = MaterialTheme.typography.bodySmall
                )
            }
            CollapsibleSection(title = "HW NR5G Bands (${hwBands.nr5gBands.size})") {
                Text(
                    text = hwBands.nr5gBands.joinToString(", ") { "n$it" }.ifEmpty { "None" },
                    style = MaterialTheme.typography.bodySmall
                )
            }
            HorizontalDivider(color = sem.border)
        }

        if (live != null) {
            KeyValueRow("Operator / PLMN", "${live.operatorName} (${live.mccMnc})", monospace = true)
            KeyValueRow("Voice / Data Reg", "${live.voiceRegState} / ${live.dataRegState}", monospace = true)
            KeyValueRow("Channel / CA", "${live.channelNumber ?: "—"} / ca=${live.isUsingCarrierAggregation}", monospace = true)
            KeyValueRow("VoPS Support", live.vopsSupport.toString(), monospace = true)
            KeyValueRow("isEnDcAvailable", live.isEnDcAvailable.toString(), monospace = true)
            KeyValueRow("isNrAvailable", live.isNrAvailable.toString(), monospace = true)
            KeyValueRow("isDcNrRestricted", live.isDcNrRestricted.toString(), monospace = true)
        }

        if (nas != null) {
            HorizontalDivider(color = sem.border)
            KeyValueRow("Subscription", "sub${nas.sub} (bound=${nas.bound})", monospace = true)
            KeyValueRow("Mode Pref", nas.modePrefHex, monospace = true)
            KeyValueRow("NR5G Disable Mode", nas.nr5gDisableMode?.toString() ?: "—", monospace = true)
            KeyValueRow("EN-DC Enabled", nas.endcEnabled?.toString() ?: "—", monospace = true)
            KeyValueRow("SCG Release", nas.immediateScgRelease?.toString() ?: "—", monospace = true)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                nas.rats.forEach { rat ->
                    MicroTag(rat, sem.neutralSoft, sem.neutral)
                }
            }
            Text(
                text = "Modem Software Prefs (QMI_NAS)",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            CollapsibleSection(title = "NR5G NSA Bands (${nas.nr5gNsaBands.size})") {
                Text(
                    text = nas.nr5gNsaBands.joinToString(", ") { "n$it" }.ifEmpty { "None" },
                    style = MaterialTheme.typography.bodySmall
                )
            }
            CollapsibleSection(title = "NR5G SA Bands (${nas.nr5gSaBands.size})") {
                Text(
                    text = nas.nr5gSaBands.joinToString(", ") { "n$it" }.ifEmpty { "None" },
                    style = MaterialTheme.typography.bodySmall
                )
            }
            CollapsibleSection(title = "LTE Bands (${nas.lteBands.size})") {
                Text(
                    text = nas.lteBands.joinToString(", ") { "B$it" }.ifEmpty { "None" },
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }

        if (recentCalls.isNotEmpty()) {
            HorizontalDivider(color = sem.border)
            recentCalls.take(5).forEach { c ->
                KeyValueRow(
                    label = c.timestamp,
                    value = "mask=0x${c.codecBitmask.toString(16)} q=${c.mainCodecQuality}",
                    monospace = true
                )
            }
        }
    }
}
