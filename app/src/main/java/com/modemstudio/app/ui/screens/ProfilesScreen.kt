package com.modemstudio.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.CompareArrows
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.FilterListOff
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.modemstudio.app.domain.ProfileFormatter
import com.modemstudio.app.domain.model.EnrichedProfile
import com.modemstudio.app.domain.model.ProfileFilter
import com.modemstudio.app.ui.ModemStudioUiState
import com.modemstudio.app.ui.components.CleanCard
import com.modemstudio.app.ui.components.CodecTag
import com.modemstudio.app.ui.components.EmptyStateCard
import com.modemstudio.app.ui.components.MicroTag
import com.modemstudio.app.ui.theme.modemColors

@Composable
fun ProfilesScreen(
    state: ModemStudioUiState,
    filteredProfiles: List<EnrichedProfile>,
    onSelectTargetSlot: (Int) -> Unit,
    onQueryChange: (String) -> Unit,
    onFilterChange: (ProfileFilter) -> Unit,
    onInspect: (EnrichedProfile) -> Unit,
    onQuickCompare: (EnrichedProfile) -> Unit
) {
    val activeByProfileId = remember(state.snapshots) {
        val map = HashMap<String, MutableList<Int>>()
        for (s in state.snapshots) {
            s.activeConfig?.active?.id?.let { id ->
                map.getOrPut(id) { mutableListOf() }.add(s.slot)
            }
        }
        map
    }
    val targetLive = remember(state.snapshots, state.targetSlot) {
        state.snapshots.firstOrNull { it.slot == state.targetSlot }?.liveNetwork
            ?: state.snapshots.firstOrNull()?.liveNetwork
    }

    val dynamicCountry = ProfileFormatter.countryName(targetLive?.countryIso)
    val dynamicCarrier = ProfileFormatter.shortCarrierName(targetLive?.operatorName)
    val activeSlots = remember(state.snapshots) { state.snapshots.filter { it.hasActiveSim } }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp)
    ) {
        Spacer(modifier = Modifier.height(10.dp))

        if (activeSlots.size == 1) {
            val single = activeSlots.first()
            val shortCarrier = ProfileFormatter.shortCarrierName(single.liveNetwork?.operatorName)
            val targetLabel = if (shortCarrier != null) {
                "Target: SIM ${single.slot + 1} · $shortCarrier"
            } else {
                "Target: SIM ${single.slot + 1}"
            }
            Text(
                text = targetLabel,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                val slotIndices = listOf(0, 1)
                slotIndices.forEachIndexed { idx, slot ->
                    val shortCarrier = ProfileFormatter.shortCarrierName(
                        state.snapshots.firstOrNull { it.slot == slot }?.liveNetwork?.operatorName
                    )
                    val label = if (shortCarrier != null) "SIM ${slot + 1} · $shortCarrier" else "SIM ${slot + 1}"
                    SegmentedButton(
                        selected = state.targetSlot == slot,
                        onClick = { onSelectTargetSlot(slot) },
                        shape = SegmentedButtonDefaults.itemShape(index = idx, count = slotIndices.size)
                    ) {
                        Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        OutlinedTextField(
            value = state.searchQuery,
            onValueChange = onQueryChange,
            placeholder = { Text("Search carrier, country, or profile...") },
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
            trailingIcon = {
                if (state.searchQuery.isNotEmpty()) {
                    IconButton(onClick = { onQueryChange("") }) {
                        Icon(Icons.Rounded.Clear, contentDescription = "Clear search")
                    }
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(modifier = Modifier.height(8.dp))

        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            items(ProfileFilter.entries) { filter ->
                val chipLabel = when (filter) {
                    ProfileFilter.MY_COUNTRY -> dynamicCountry ?: filter.label
                    ProfileFilter.SAME_CARRIER -> dynamicCarrier ?: filter.label
                    else -> filter.label
                }
                FilterChip(
                    selected = state.activeFilter == filter,
                    onClick = { onFilterChange(filter) },
                    label = { Text(chipLabel) }
                )
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "${filteredProfiles.size} profiles",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (state.isAnalyzingMbns) {
                Text(
                    text = "Matching MBNs...",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        if (filteredProfiles.isEmpty()) {
            EmptyStateCard(
                icon = Icons.Rounded.FilterListOff,
                title = "No Profiles Found",
                message = if (state.isAnalyzingMbns) {
                    "Still scanning MBN files in the background."
                } else {
                    "Try clearing your search or switching filters."
                },
                actionLabel = if (state.activeFilter != ProfileFilter.ALL || state.searchQuery.isNotEmpty()) {
                    "Show All"
                } else {
                    null
                },
                onAction = {
                    onQueryChange("")
                    onFilterChange(ProfileFilter.ALL)
                }
            )
        } else {
            LazyColumn(
                contentPadding = PaddingValues(bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(
                    items = filteredProfiles,
                    key = { it.summary.id },
                    contentType = { "profile_card" }
                ) { profile ->
                    ProfileListCard(
                        profile = profile,
                        activeSlots = activeByProfileId[profile.summary.id].orEmpty(),
                        onInspect = { onInspect(profile) },
                        onQuickCompare = { onQuickCompare(profile) }
                    )
                }
            }
        }
    }
}

@Composable
private fun ProfileListCard(
    profile: EnrichedProfile,
    activeSlots: List<Int>,
    onInspect: () -> Unit,
    onQuickCompare: () -> Unit
) {
    val sem = modemColors
    val ana = profile.analysis
    val formatted = profile.formatted

    CleanCard(
        highlighted = activeSlots.isNotEmpty(),
        onClick = onInspect
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = formatted.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = formatted.subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (activeSlots.isNotEmpty()) {
                        val activeLabel = activeSlots.joinToString(" & ") { "SIM ${it + 1}" }
                        MicroTag(activeLabel, sem.goodSoft, sem.good)
                    }
                    IconButton(
                        onClick = onQuickCompare,
                        modifier = Modifier.size(34.dp)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.CompareArrows,
                            contentDescription = "Compare",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (ana != null) {
                    CodecTag(ana.maxCodec)
                    if (ana.vowifiConfigPresent && ana.hasDynamicEpdg) {
                        MicroTag("VoWiFi", sem.infoSoft, sem.info)
                    }
                    if (ana.has5gPolicy || ana.dssEnabled) {
                        MicroTag(
                            text = if (ana.dssEnabled) "5G · DSS" else "5G",
                            containerColor = sem.goodSoft,
                            contentColor = sem.good
                        )
                    }
                } else {
                    MicroTag(profile.summary.versionHex, sem.neutralSoft, sem.neutral)
                }
            }
        }
    }
}
