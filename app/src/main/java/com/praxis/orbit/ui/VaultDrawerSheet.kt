package com.praxis.orbit.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.praxis.orbit.execution.ExternalAppHandoff
import com.praxis.orbit.ui.theme.LocalOrbitPalette
import com.praxis.orbit.vault.ConfidentialVaultService
import com.praxis.orbit.vault.VaultSafeShareHelper
import com.praxis.orbit.vault.VaultSearchHit

/**
 * Pure Spotlight Papers Sheet:
 * No category chips, no bordered cards, no descriptions — just 1 plain line per paper.
 * Tap a line to open the real file; tap "Mask" to copy a safe redacted summary.
 */
@Composable
fun VaultDrawerSheetContent(
    onConnectSources: () -> Unit,
    onFeedback: (String) -> Unit,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val p = LocalOrbitPalette.current
    var docs by remember { mutableStateOf<List<VaultSearchHit>>(emptyList()) }

    LaunchedEffect(Unit) {
        docs = ConfidentialVaultService.getAutoGroupedDocuments(context, limit = 40)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 420.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        if (docs.isEmpty()) {
            Text(
                text = "Find your papers automatically.",
                color = p.text,
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(bottom = 10.dp)
            )
            Button(
                onClick = onConnectSources,
                colors = ButtonDefaults.buttonColors(containerColor = p.accent, contentColor = p.accentText),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Find my papers", fontSize = 13.sp, fontWeight = FontWeight.Medium)
            }
        } else {
            docs.forEach { hit ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            if (!hit.sourceUri.isNullOrBlank()) {
                                ExternalAppHandoff.openContentInViewer(
                                    context,
                                    Uri.parse(hit.sourceUri),
                                    hit.mimeType
                                )
                            }
                            onClose()
                        }
                        .padding(vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = hit.displayTitle,
                        color = p.text,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Normal,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = "Mask",
                        color = p.trust,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .clickable {
                                val draft = VaultSafeShareHelper.buildSafeSummary(hit)
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                cm?.setPrimaryClip(ClipData.newPlainText("Orbit Safe Copy", draft.safeText))
                                onFeedback("Safe copy ready (${draft.maskedCount} hidden)")
                                onClose()
                            }
                            .padding(start = 12.dp)
                    )
                }
            }
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onClose) {
                Text("Done", color = p.muted, fontSize = 12.sp)
            }
        }
    }
}
