package com.modemstudio.app.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.modemstudio.app.domain.ProfileFormatter
import com.modemstudio.app.domain.model.EnrichedProfile
import com.modemstudio.app.domain.model.ModemProfileSummary
import com.modemstudio.app.ui.theme.modemColors

@Composable
fun SwitchConfirmDialog(
    sub: Int,
    currentProfile: ModemProfileSummary?,
    target: EnrichedProfile,
    isRestore: Boolean,
    isSwitching: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    val sem = modemColors
    val ana = target.analysis
    val targetFormatted = ProfileFormatter.format(target)
    val currentTitle = currentProfile?.let {
        ProfileFormatter.format(EnrichedProfile(it, null)).title
    } ?: "None"
    val staticEpdgFqdn = ana?.staticEpdgFqdn
    val hasStaticEpdgLock = ana != null && !ana.hasDynamicEpdg

    AlertDialog(
        onDismissRequest = { if (!isSwitching) onDismiss() },
        icon = {
            Icon(
                imageVector = if (hasStaticEpdgLock && !isRestore) Icons.Rounded.WarningAmber else Icons.Rounded.SwapHoriz,
                contentDescription = null,
                tint = if (hasStaticEpdgLock && !isRestore) sem.warning else MaterialTheme.colorScheme.primary
            )
        },
        title = {
            Text(
                text = if (isRestore) "Restore SIM ${sub + 1} Original?" else "Switch SIM ${sub + 1} Profile?",
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "Current: $currentTitle",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = targetFormatted.title,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "${target.summary.description} · ${target.summary.versionHex}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                if (hasStaticEpdgLock) {
                    Surface(
                        color = sem.warningSoft,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "Static ePDG server ($staticEpdgFqdn) — Wi-Fi Calling may require matching carrier.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }

                Text(
                    text = "Preloaded signed profile. SIM will reconnect briefly (~5s).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (isSwitching) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(top = 2.dp)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Activating via QMI_PDC...",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                enabled = !isSwitching
            ) {
                Text(if (isRestore) "Restore" else "Activate")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !isSwitching
            ) {
                Text("Cancel")
            }
        }
    )
}
