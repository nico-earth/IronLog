package app.ironlog.ui.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import app.ironlog.domain.calc.MobileQrPayload
import app.ironlog.domain.calc.QrCode
import java.time.Instant

/** Settings → QR code: the user id and a button that shows `<user_id>/mobile/<UTC time>` as a QR code. */
@Composable
fun QrSection(userId: String, onUserId: (String) -> Unit) {
    // Local text so the cursor doesn't jump while the saved (trimmed) value round-trips through DataStore.
    var text by remember { mutableStateOf(userId) }
    var showing by remember { mutableStateOf(false) }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = text,
            onValueChange = {
                text = it.take(SettingsViewModel.MAX_USER_ID)
                onUserId(text)
            },
            label = { Text("User ID") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None),
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            "The QR code encodes <user ID>/mobile/<time now in UTC, mmddyyyy-HHmmss>.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedButton(
            onClick = { showing = true },
            enabled = text.isNotBlank(),
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
        ) { Text("Show QR code") }
    }
    if (showing) QrCodeDialog(text, onDismiss = { showing = false })
}

/**
 * The QR code for [userId] made now (Settings and the Home top bar). "New code" re-makes it with the current time.
 * A blank id shows a hint instead, with [onOpenSettings] when the caller can go there.
 */
@Composable
fun QrCodeDialog(userId: String, onDismiss: () -> Unit, onOpenSettings: (() -> Unit)? = null) {
    if (userId.isBlank()) {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("QR code") },
            text = { Text("Add your User ID in Settings → QR code first.") },
            confirmButton = {
                if (onOpenSettings != null) {
                    TextButton(onClick = {
                        onDismiss()
                        onOpenSettings()
                    }) { Text("Open Settings") }
                } else {
                    TextButton(onClick = onDismiss) { Text("OK") }
                }
            },
            dismissButton = { if (onOpenSettings != null) TextButton(onClick = onDismiss) { Text("Cancel") } },
        )
        return
    }
    var at by remember { mutableStateOf(Instant.now()) }
    val onNew = { at = Instant.now() }
    val payload = remember(userId, at) { MobileQrPayload.build(userId, at) }
    val qr = remember(payload) { QrCode.encode(payload) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("QR code") },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (qr == null) {
                    Text("That User ID is too long for a QR code. Shorten it.")
                } else {
                    Canvas(
                        Modifier.size(QR_DP.dp).background(Color.White).semantics { contentDescription = "QR code for $payload" },
                    ) {
                        val modules = qr.size + 2 * QUIET
                        val cell = size.minDimension / modules
                        for (y in 0 until qr.size) {
                            for (x in 0 until qr.size) {
                                if (qr.isDark(x, y)) {
                                    drawRect(Color.Black, Offset((x + QUIET) * cell, (y + QUIET) * cell), Size(cell + 0.5f, cell + 0.5f))
                                }
                            }
                        }
                    }
                }
                Text(payload, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                Text(
                    "Made at the time in the code (UTC). A new code has a new time.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        dismissButton = { TextButton(onClick = onNew) { Text("New code") } },
    )
}

private const val QR_DP = 260
private const val QUIET = 4
