package com.praxis.orbit.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.praxis.orbit.models.TaskActionType
import com.praxis.orbit.models.TaskResponse
import com.praxis.orbit.orchestrator.ProposalStatus
import com.praxis.orbit.orchestrator.ProposedTaskAction

private val PreviewBg = Color(0xFF0B0E16)
private val PreviewSurface = Color(0xFF141925)
private val PreviewSurfaceAlt = Color(0xFF1B2232)
private val PreviewBorder = Color(0xFF252E42)
private val PreviewText = Color(0xFFF3F5F9)
private val PreviewMuted = Color(0xFF8E9BB3)
private val PreviewMint = Color(0xFF34D399)
private val PreviewMintDark = Color(0xFF04130D)
private val PreviewMintDim = Color(0x2434D399)
private val PreviewIndigo = Color(0xFF818CF8)
private val PreviewIndigoDim = Color(0x26818CF8)
private val PreviewCoral = Color(0xFFFB7185)
private val PreviewCoralDim = Color(0x26FB7185)

@Composable
fun TaskPreviewScreen(
    response: TaskResponse?,
    proposals: List<ProposedTaskAction>,
    actionStatusMessage: String?,
    engineName: String,
    onAddToCalendar: (Int) -> Unit,
    onSetAlarm: (Int) -> Unit,
    onRejectTask: (Int) -> Unit,
    onBackHome: () -> Unit,
    onApproveTaskOnly: (Int) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var pendingCalendarIndex by remember { mutableStateOf<Int?>(null) }
    val calendarPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        pendingCalendarIndex?.let { idx ->
            pendingCalendarIndex = null
            onAddToCalendar(idx)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(PreviewBg)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Confirm Action",
                    color = PreviewText,
                    fontSize = 21.sp,
                    fontWeight = FontWeight.ExtraBold
                )
                Text(
                    text = engineName,
                    color = PreviewMuted,
                    fontSize = 11.5.sp
                )
            }
            Surface(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .clickable(onClick = onBackHome),
                shape = RoundedCornerShape(50),
                color = PreviewSurface,
                border = BorderStroke(1.dp, PreviewBorder)
            ) {
                Text(
                    text = "← Ask",
                    color = PreviewText,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                )
            }
        }

        if (actionStatusMessage != null) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = PreviewMintDim,
                border = BorderStroke(1.dp, PreviewMint.copy(alpha = 0.5f))
            ) {
                Text(
                    text = actionStatusMessage,
                    color = PreviewMint,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(12.dp)
                )
            }
        }

        if (response == null) {
            Text("No task response available yet.", color = PreviewMuted, fontSize = 14.sp)
        } else {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = PreviewSurface,
                border = BorderStroke(1.dp, PreviewBorder)
            ) {
                Column(
                    modifier = Modifier.padding(13.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Text(
                        text = "\"${response.rawInput}\"",
                        color = PreviewText,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = "Intent: ${response.intent.name} • Schema v${response.schemaVersion}",
                        color = PreviewMint,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            if (proposals.isEmpty()) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    color = PreviewSurface,
                    border = BorderStroke(1.dp, PreviewBorder)
                ) {
                    Text(
                        text = "No structured tasks could be extracted from this input.",
                        color = PreviewMuted,
                        fontSize = 13.5.sp,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            } else {
                proposals.forEach { proposal ->
                    ProposedActionCard(
                        proposal = proposal,
                        onAddToCalendar = {
                            val hasWrite = ContextCompat.checkSelfPermission(
                                context,
                                Manifest.permission.WRITE_CALENDAR
                            ) == PackageManager.PERMISSION_GRANTED
                            if (hasWrite) {
                                onAddToCalendar(proposal.index)
                            } else {
                                pendingCalendarIndex = proposal.index
                                calendarPermissionLauncher.launch(
                                    arrayOf(
                                        Manifest.permission.READ_CALENDAR,
                                        Manifest.permission.WRITE_CALENDAR
                                    )
                                )
                            }
                        },
                        onSetAlarm = { onSetAlarm(proposal.index) },
                        onApproveTaskOnly = { onApproveTaskOnly(proposal.index) },
                        onReject = { onRejectTask(proposal.index) }
                    )
                }
            }

            if (response.missingInformation.isNotEmpty()) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    color = PreviewIndigoDim,
                    border = BorderStroke(1.dp, PreviewIndigo.copy(alpha = 0.45f))
                ) {
                    Column(
                        modifier = Modifier.padding(13.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "Clarification Needed (Not Invented)",
                            color = PreviewIndigo,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                        response.missingInformation.forEach { item ->
                            Text("• $item", color = PreviewText, fontSize = 12.5.sp)
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(4.dp))
        Button(
            onClick = onBackHome,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = PreviewSurfaceAlt,
                contentColor = PreviewText
            ),
            border = BorderStroke(1.dp, PreviewBorder)
        ) {
            Text("Done • Back to Ask", fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun ProposedActionCard(
    proposal: ProposedTaskAction,
    onAddToCalendar: () -> Unit,
    onSetAlarm: () -> Unit,
    onApproveTaskOnly: () -> Unit,
    onReject: () -> Unit
) {
    val task = proposal.task
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = PreviewSurface,
        border = BorderStroke(1.dp, PreviewBorder)
    ) {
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
                    text = task.title,
                    color = PreviewText,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                Surface(
                    shape = RoundedCornerShape(50),
                    color = if (proposal.status == ProposalStatus.EXECUTED) PreviewMintDim else PreviewIndigoDim
                ) {
                    Text(
                        text = "${task.actionType.name} • ${proposal.status.name}",
                        color = if (proposal.status == ProposalStatus.EXECUTED) PreviewMint else PreviewIndigo,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }

            Text(
                text = buildString {
                    append("Date: ${proposal.resolvedDate ?: task.rawDateText ?: "Next occurrence"}")
                    append("  •  Time: ${proposal.resolvedStartTime ?: "Not set"}")
                    task.durationMinutes?.let { append("  •  ${it}m") }
                },
                color = PreviewMuted,
                fontSize = 12.5.sp
            )

            if (proposal.conflicts.isNotEmpty()) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    color = PreviewCoralDim
                ) {
                    Text(
                        text = "⚠️ Clash: ${proposal.conflicts.joinToString("; ")}",
                        color = PreviewCoral,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
                    )
                }
            }

            if (proposal.status == ProposalStatus.PENDING || proposal.status == ProposalStatus.APPROVED) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    when (task.actionType) {
                        TaskActionType.ALARM -> {
                            Button(
                                onClick = onSetAlarm,
                                enabled = proposal.resolvedStartTime != null,
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = PreviewMint,
                                    contentColor = PreviewMintDark
                                )
                            ) {
                                Text("⏰ Set Alarm", fontWeight = FontWeight.Bold)
                            }
                        }

                        TaskActionType.CALENDAR_EVENT -> {
                            Button(
                                onClick = onAddToCalendar,
                                enabled = proposal.resolvedDate != null,
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = PreviewMint,
                                    contentColor = PreviewMintDark
                                )
                            ) {
                                Text("📅 Add Event", fontWeight = FontWeight.Bold)
                            }
                        }

                        TaskActionType.TASK_ONLY -> {
                            Button(
                                onClick = onApproveTaskOnly,
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = PreviewMint,
                                    contentColor = PreviewMintDark
                                )
                            ) {
                                Text("🔔 Schedule Reminder", fontWeight = FontWeight.Bold)
                            }
                        }
                    }

                    OutlinedButton(
                        onClick = onReject,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, PreviewBorder)
                    ) {
                        Text("Cancel", color = PreviewCoral)
                    }
                }
            }
        }
    }
}
