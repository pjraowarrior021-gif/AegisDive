package dev.aegisdive.onboarding

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.aegisdive.ai.FreeTierPrivacyConsent
import dev.aegisdive.safety.RedactedAuditLogger
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun HyperOsChecklistCard(
    items: List<HyperOsChecklist.ChecklistItem>,
    onOpenItem: (HyperOsChecklist.ChecklistItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = "HyperOS 3 Setup Checklist",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            items.forEach { item ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(
                            text = (if (item.granted) "✓ " else "• ") + item.title,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = if (item.granted) Color(0xFF047857) else MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = item.detail,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (!item.granted && item.actionIntent != null) {
                        OutlinedButton(onClick = { onOpenItem(item) }) {
                            Text("Fix")
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun FreeTierPrivacyDialog(
    onAccept: () -> Unit,
    onStayOffline: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onStayOffline,
        title = { Text("Cloud Privacy Notice (Free Tier)") },
        text = { Text(FreeTierPrivacyConsent.DISCLOSURE_TEXT) },
        confirmButton = {
            Button(onClick = onAccept) {
                Text("I Understand — Enable Cloud")
            }
        },
        dismissButton = {
            TextButton(onClick = onStayOffline) {
                Text("Stay Offline")
            }
        },
    )
}

@Composable
fun RedactedDiagnosticsCard(
    entries: List<RedactedAuditLogger.AuditEntry>,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Security Audit Log (Redacted)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                TextButton(onClick = onClear) { Text("Clear") }
            }
            if (entries.isEmpty()) {
                Text(
                    "No actions logged yet. Sensitive fields (OTP, PIN, UPI ID, cards) are stripped before logging.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                entries.take(15).forEach { e ->
                    Text(
                        text = "${fmt.format(Date(e.timestampMs))} [${e.verdict}] ${e.reasonCode} — ${e.message}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
    }
}
