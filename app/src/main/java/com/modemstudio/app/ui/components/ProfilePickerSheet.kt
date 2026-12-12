package com.modemstudio.app.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.modemstudio.app.domain.model.EnrichedProfile
import com.modemstudio.app.domain.model.SimSlotSnapshot
import com.modemstudio.app.ui.theme.modemColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class QuickPickProfile(
    val label: String,
    val profileId: String
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfilePickerSheet(
    title: String,
    profiles: List<EnrichedProfile>,
    snapshots: List<SimSlotSnapshot>,
    selectedId: String?,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val sem = modemColors
    var query by remember { mutableStateOf("") }

    val quickPicks = remember(snapshots) {
        buildList {
            for (s in snapshots) {
                val n = s.slot + 1
                s.activeConfig?.active?.let { act ->
                    add(QuickPickProfile("SIM $n Active", act.id))
                }
                s.originalBackup?.let { orig ->
                    if (orig.profile.id != s.activeConfig?.active?.id) {
                        add(QuickPickProfile("SIM $n Original", orig.profile.id))
                    }
                }
            }
        }
    }

    val filtered by produceState(initialValue = profiles, profiles, query, selectedId) {
        value = withContext(Dispatchers.Default) {
            val q = query.trim().lowercase()
            val list = if (q.isEmpty()) {
                profiles
            } else {
                profiles.filter { p -> p.searchBlob.contains(q) }
            }
            list.sortedWith(
                compareBy<EnrichedProfile> { if (it.summary.id == selectedId) 0 else 1 }
                    .thenBy { if (it.analysis != null) 0 else 1 }
                    .thenBy { it.titleLower }
            )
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
                .heightIn(min = 380.dp, max = 640.dp)
                .padding(horizontal = 16.dp)
        ) {
            Text(text = title, style = MaterialTheme.typography.titleLarge)
            Spacer(modifier = Modifier.height(10.dp))

            if (quickPicks.isNotEmpty()) {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    items(quickPicks) { pick ->
                        FilterChip(
                            selected = pick.profileId == selectedId,
                            onClick = { onSelect(pick.profileId) },
                            label = { Text(pick.label) }
                        )
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
            }

            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Search carrier, country, or version...") },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }) {
                            Icon(Icons.Rounded.Clear, contentDescription = "Clear")
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(modifier = Modifier.height(10.dp))

            LazyColumn(
                contentPadding = PaddingValues(bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(
                    items = filtered,
                    key = { it.summary.id },
                    contentType = { "picker_row" }
                ) { profile ->
                    val isSelected = profile.summary.id == selectedId
                    val formatted = profile.formatted
                    CleanCard(
                        highlighted = isSelected,
                        onClick = { onSelect(profile.summary.id) }
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = formatted.title,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = formatted.subtitle,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    val ana = profile.analysis
                                    if (ana != null) {
                                        CodecTag(ana.maxCodec)
                                        if (ana.has5gPolicy || ana.dssEnabled) {
                                            MicroTag("5G", sem.goodSoft, sem.good)
                                        } else if (ana.vowifiConfigPresent && ana.hasDynamicEpdg) {
                                            MicroTag("VoWiFi", sem.infoSoft, sem.info)
                                        }
                                    } else {
                                        MicroTag(
                                            profile.summary.versionHex,
                                            sem.neutralSoft,
                                            sem.neutral
                                        )
                                    }
                                }
                            }
                            if (isSelected) {
                                Spacer(modifier = Modifier.width(8.dp))
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = "Selected",
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
