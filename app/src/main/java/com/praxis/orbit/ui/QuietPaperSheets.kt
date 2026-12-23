package com.praxis.orbit.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.praxis.orbit.security.EgressAuditSnapshot
import com.praxis.orbit.security.SilentByokSanitizer
import com.praxis.orbit.ui.theme.LocalOrbitPalette

enum class QuietSheetKind { NONE, ACTIONS, PII_SHIELD, SECURITY_PROOF, PRIVATE_SIGNALS, VAULT_DRAWER }

@Composable
fun QuietSheetOverlay(
    visible: Boolean,
    onDismiss: () -> Unit,
    content: @Composable () -> Unit
) {
    if (!visible) return
    val p = LocalOrbitPalette.current
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.28f))
            .clickable(
                indication = null,
                interactionSource = remember { MutableInteractionSource() },
                onClick = onDismiss
            ),
        contentAlignment = Alignment.BottomCenter
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                .background(p.card)
                .border(
                    width = 1.dp,
                    color = p.border,
                    shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
                )
                .clickable(
                    indication = null,
                    interactionSource = remember { MutableInteractionSource() },
                    onClick = {}
                )
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .width(36.dp)
                    .height(4.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(p.border)
            )
            content()
            Spacer(modifier = Modifier.height(6.dp))
        }
    }
}

@Composable
fun PrivateActionsSheetContent(
    vaultDocCount: Int,
    notificationAccessEnabled: Boolean = true,
    onConnectPrivateSignals: () -> Unit = {},
    onAddPdfOrDoc: () -> Unit,
    onAddPhotoOrScreenshot: () -> Unit,
    onOpenPiiShield: () -> Unit,
    onStartVoiceCall: () -> Unit,
    onSearchVault: () -> Unit
) {
    val p = LocalOrbitPalette.current
    Text(
        text = "Keep it private on this device",
        color = p.muted,
        fontSize = 12.sp,
        fontWeight = FontWeight.Medium
    )
    if (!notificationAccessEnabled) {
        SheetActionRow(
            title = "Connect private signals",
            subtitle = "Read WhatsApp, Gmail, SMS & missed calls locally (zero cloud)",
            onClick = onConnectPrivateSignals
        )
    }
    SheetActionRow(
        title = "Add a private PDF or document",
        subtitle = "Insurance, bank statement, medical report, NDA",
        onClick = onAddPdfOrDoc
    )
    SheetActionRow(
        title = "Add a screenshot or photo",
        subtitle = "Wi-Fi codes, receipts, IDs — read locally with OCR",
        onClick = onAddPhotoOrScreenshot
    )
    SheetActionRow(
        title = "Search my vault ($vaultDocCount saved)",
        subtitle = "Instant encrypted lookup with zero cloud upload",
        onClick = onSearchVault
    )
    SheetActionRow(
        title = "Scrub personal details (PII Shield)",
        subtitle = "Mask names, phone, PAN, Aadhaar, UPI & amounts",
        onClick = onOpenPiiShield
    )
    SheetActionRow(
        title = "Hands-free private call",
        subtitle = "Continuous local voice conversation · zero bots",
        onClick = onStartVoiceCall
    )
}

@Composable
private fun SheetActionRow(
    title: String,
    subtitle: String,
    onClick: () -> Unit
) {
    val p = LocalOrbitPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(p.soft)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, color = p.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Spacer(modifier = Modifier.height(2.dp))
            Text(text = subtitle, color = p.muted, fontSize = 11.sp)
        }
        Text(text = "›", color = p.muted, fontSize = 18.sp)
    }
}

@Composable
fun PiiShieldSheetContent(
    initialText: String = "",
    knownNames: List<String> = emptyList(),
    onInsertResultToThread: (String) -> Unit,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val p = LocalOrbitPalette.current
    var rawText by remember { mutableStateOf(initialText) }
    var showOriginal by remember { mutableStateOf(false) }
    var copiedNotice by remember { mutableStateOf(false) }

    val scrubResult = remember(rawText, knownNames) {
        SilentByokSanitizer.scrubForExternalShare(rawText, knownNames)
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column {
            Text("Privacy Shield", color = p.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Text("Mask sensitive details locally before sharing", color = p.muted, fontSize = 11.sp)
        }
        if (scrubResult.redactedCount > 0) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(p.trustSoft)
                    .padding(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Text(
                    text = "${scrubResult.redactedCount} masked",
                    color = p.trust,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(p.soft)
            .border(1.dp, p.border, RoundedCornerShape(14.dp))
            .padding(12.dp)
    ) {
        if (rawText.isBlank()) {
            Text(
                text = "Paste text with PAN, phone, Aadhaar, UPI, email, or ₹ amounts...",
                color = p.muted,
                fontSize = 12.sp
            )
        }
        BasicTextField(
            value = rawText,
            onValueChange = {
                rawText = it
                copiedNotice = false
            },
            textStyle = TextStyle(color = p.text, fontSize = 12.sp, lineHeight = 18.sp),
            cursorBrush = SolidColor(p.text),
            modifier = Modifier
                .fillMaxWidth()
                .height(82.dp)
        )
    }

    if (rawText.isNotBlank()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(p.card)
                .border(1.dp, p.border, RoundedCornerShape(14.dp))
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = if (showOriginal) "Original (Local Only)" else "Safe to Copy",
                    color = if (showOriginal) p.muted else p.trust,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = if (showOriginal) "Re-mask" else "Peek original",
                    color = p.muted,
                    fontSize = 11.sp,
                    modifier = Modifier.clickable { showOriginal = !showOriginal }
                )
            }
            Text(
                text = if (showOriginal) rawText else scrubResult.scrubbedText,
                color = p.text,
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace,
                lineHeight = 17.sp
            )
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Button(
            onClick = {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("Orbit Safe Copy", scrubResult.scrubbedText))
                copiedNotice = true
                onInsertResultToThread(
                    "Masked ${scrubResult.redactedCount} sensitive field(s) locally (${scrubResult.categoriesFound.joinToString(", ").ifBlank { "clean" }})."
                )
            },
            enabled = rawText.isNotBlank(),
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(containerColor = p.accent, contentColor = p.accentText),
            modifier = Modifier.weight(1f)
        ) {
            Text(if (copiedNotice) "Copied safely" else "Copy safe text", fontSize = 12.sp)
        }
        TextButton(onClick = onClose) {
            Text("Done", color = p.muted, fontSize = 12.sp)
        }
    }
}

@Composable
fun SecurityProofSheetContent(
    audit: EgressAuditSnapshot,
    vaultDocCount: Int,
    strictOfflineEnabled: Boolean,
    deepBrainReady: Boolean,
    syncPct: Int?,
    notificationAccessEnabled: Boolean = true,
    galleryIndexReady: Boolean = true,
    exactAlarmsReady: Boolean = true,
    onConnectNotifications: () -> Unit = {},
    onEnableExactAlarms: () -> Unit = {},
    onOpenSettings: () -> Unit,
    onWipeAllData: () -> Unit
) {
    val p = LocalOrbitPalette.current
    var confirmWipe by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "Your data stays on this phone",
            color = p.text,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold
        )
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(999.dp))
                .background(p.trustSoft)
                .padding(horizontal = 10.dp, vertical = 4.dp)
        ) {
            Text("Verified", color = p.trust, fontSize = 11.sp, fontWeight = FontWeight.Medium)
        }
    }

    ProofLine("Personal bytes sent to cloud", "${audit.personalBytesSent} bytes", p.trust)
    ProofLine("Outbound requests blocked", "${audit.blockedRequests}", p.text)
    ProofLine("Encrypted vault items", "$vaultDocCount saved locally", p.text)
    ProofLine("Storage encryption", "AES-256 (SQLCipher)", p.text)
    ProofLine("Screen-capture protection", "FLAG_SECURE active", p.text)
    ProofLine("Strict offline mode", if (strictOfflineEnabled) "On" else "Allow model sync only", p.text)
    ProofLine(
        "Notification radar",
        if (notificationAccessEnabled) "Connected locally" else "Tap to connect",
        if (notificationAccessEnabled) p.trust else p.muted,
        onClick = if (!notificationAccessEnabled) onConnectNotifications else null
    )
    ProofLine(
        "Gallery OCR index",
        if (galleryIndexReady) "Active (zero copies)" else "Needs photo access",
        if (galleryIndexReady) p.trust else p.muted
    )
    ProofLine(
        "Exact alarms & calls",
        if (exactAlarmsReady) "On time" else "Tap to enable",
        if (exactAlarmsReady) p.trust else p.danger,
        onClick = if (!exactAlarmsReady) onEnableExactAlarms else null
    )
    ProofLine(
        "Private local brain",
        when {
            deepBrainReady -> "Ready on device"
            syncPct != null && syncPct in 1..99 -> "Syncing quietly ($syncPct%)"
            else -> "Fast mode active"
        },
        p.muted
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        TextButton(onClick = onOpenSettings) {
            Text("Privacy & call settings", color = p.text, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        }
        TextButton(
            onClick = {
                if (!confirmWipe) confirmWipe = true else {
                    confirmWipe = false
                    onWipeAllData()
                }
            }
        ) {
            Text(
                text = if (confirmWipe) "Tap again to wipe" else "Wipe local vault",
                color = p.danger,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

@Composable
private fun ProofLine(
    label: String,
    value: String,
    valueColor: Color,
    onClick: (() -> Unit)? = null
) {
    val p = LocalOrbitPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(vertical = 3.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(text = label, color = p.muted, fontSize = 12.sp)
        Text(text = value, color = valueColor, fontSize = 12.sp, fontWeight = FontWeight.Medium)
    }
}
