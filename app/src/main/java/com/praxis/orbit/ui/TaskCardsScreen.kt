package com.praxis.orbit.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.praxis.orbit.data.TaskEntity
import java.time.LocalDate
import java.time.LocalTime

private val OrbitBg = Color(0xFF0E121C)
private val OrbitSurface = Color(0xFF141925)
private val OrbitSurfaceAlt = Color(0xFF1B2232)
private val OrbitBorder = Color(0xFF252E42)
private val OrbitText = Color(0xFFF3F5F9)
private val OrbitMuted = Color(0xFF8E9BB3)
private val OrbitMint = Color(0xFF34D399)
private val OrbitMintDim = Color(0x2434D399)
private val OrbitIndigo = Color(0xFF818CF8)
private val OrbitIndigoDim = Color(0x26818CF8)
private val OrbitCoral = Color(0xFFFB7185)
private val OrbitCoralDim = Color(0x26FB7185)

@Composable
fun TaskCardsScreen(
    tasks: List<TaskEntity>,
    onMarkCompleted: (Long, Boolean) -> Unit,
    onDeleteTask: (Long) -> Unit,
    onUpdateTask: (Long, String, String?, String?) -> Unit,
    onAddTask: (String, String?, String?) -> Unit,
    modifier: Modifier = Modifier
) {
    var selectedFilter by remember { mutableStateOf("All") }
    var showAddDialog by remember { mutableStateOf(false) }
    var taskEditing by remember { mutableStateOf<TaskEntity?>(null) }

    val today = LocalDate.now()

    val overdueTasks = tasks.filter { task ->
        val isCompleted = task.status.equals("COMPLETED", ignoreCase = true) || task.status.equals("EXECUTED", ignoreCase = true)
        if (isCompleted) return@filter false
        if (task.dateIso != null) {
            val date = runCatching { LocalDate.parse(task.dateIso) }.getOrNull()
            if (date != null) {
                if (date.isBefore(today)) return@filter true
                if (date.isEqual(today) && task.startTime != null) {
                    val time = runCatching { LocalTime.parse(task.startTime) }.getOrNull()
                    if (time != null && time.isBefore(LocalTime.now())) return@filter true
                }
            }
        }
        false
    }

    val completedTasks = tasks.filter { task ->
        task.status.equals("COMPLETED", ignoreCase = true) || task.status.equals("EXECUTED", ignoreCase = true)
    }

    val upcomingTasks = tasks.filter { task ->
        val isCompleted = task.status.equals("COMPLETED", ignoreCase = true) || task.status.equals("EXECUTED", ignoreCase = true)
        if (isCompleted) return@filter false
        if (overdueTasks.contains(task)) return@filter false
        true
    }

    val displayedTasks = when (selectedFilter) {
        "Upcoming" -> upcomingTasks
        "Overdue" -> overdueTasks
        "Completed" -> completedTasks
        else -> tasks
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(OrbitBg)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "Reminders & Tasks",
                        color = OrbitText,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                    Text(
                        text = "${upcomingTasks.size} upcoming • ${overdueTasks.size} overdue • ${completedTasks.size} completed",
                        color = OrbitMuted,
                        fontSize = 12.sp
                    )
                }

                Button(
                    onClick = { showAddDialog = true },
                    shape = RoundedCornerShape(50),
                    colors = ButtonDefaults.buttonColors(containerColor = OrbitMint, contentColor = OrbitSurface)
                ) {
                    Icon(Icons.Default.Add, contentDescription = "Add", modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("New Reminder", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                }
            }

            // Filter Chips
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf("All", "Upcoming", "Overdue", "Completed").forEach { filter ->
                    val isSelected = selectedFilter == filter
                    Surface(
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .clickable { selectedFilter = filter },
                        shape = RoundedCornerShape(50),
                        color = if (isSelected) OrbitMintDim else OrbitSurface,
                        border = BorderStroke(1.dp, if (isSelected) OrbitMint else OrbitBorder)
                    ) {
                        Text(
                            text = filter,
                            color = if (isSelected) OrbitMint else OrbitText,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                        )
                    }
                }
            }

            // Task List
            if (displayedTasks.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Default.Info, contentDescription = null, tint = OrbitMuted, modifier = Modifier.size(36.dp))
                        Text(text = "No $selectedFilter reminders or tasks", color = OrbitMuted, fontSize = 14.sp)
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(displayedTasks, key = { it.id }) { task ->
                        TaskFlashcard(
                            task = task,
                            today = today,
                            onToggleComplete = { completed ->
                                onMarkCompleted(task.id, completed)
                            },
                            onEdit = { taskEditing = task },
                            onDelete = { onDeleteTask(task.id) }
                        )
                    }
                }
            }
        }
    }

    if (showAddDialog) {
        TaskEditDialog(
            title = "New Reminder or Task",
            initialTitle = "",
            initialDate = today.toString(),
            initialTime = "09:00",
            onDismiss = { showAddDialog = false },
            onSave = { title, date, time ->
                onAddTask(title, date.takeIf { it.isNotBlank() }, time.takeIf { it.isNotBlank() })
                showAddDialog = false
            }
        )
    }

    taskEditing?.let { task ->
        TaskEditDialog(
            title = "Edit Task",
            initialTitle = task.title,
            initialDate = task.dateIso ?: today.toString(),
            initialTime = task.startTime ?: "09:00",
            onDismiss = { taskEditing = null },
            onSave = { title, date, time ->
                onUpdateTask(task.id, title, date.takeIf { it.isNotBlank() }, time.takeIf { it.isNotBlank() })
                taskEditing = null
            }
        )
    }
}

@Composable
fun TaskFlashcard(
    task: TaskEntity,
    today: LocalDate,
    onToggleComplete: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val isCompleted = task.status.equals("COMPLETED", ignoreCase = true) || task.status.equals("EXECUTED", ignoreCase = true)

    val dateText = task.dateIso?.let { iso ->
        val parsed = runCatching { LocalDate.parse(iso) }.getOrNull()
        when {
            parsed == null -> iso
            parsed.isEqual(today) -> "Today"
            parsed.isEqual(today.plusDays(1)) -> "Tomorrow"
            parsed.isEqual(today.minusDays(1)) -> "Yesterday"
            else -> parsed.toString()
        }
    } ?: "Anytime"

    val timeText = task.startTime ?: "No time set"

    val statusLabel = when {
        isCompleted -> "Completed"
        task.status.equals("APPROVED", ignoreCase = true) -> "Approved"
        task.status.equals("POSTPONED", ignoreCase = true) -> "Postponed"
        else -> "Pending"
    }

    val statusColor = when {
        isCompleted -> OrbitMint
        statusLabel == "Approved" -> OrbitIndigo
        else -> OrbitIndigo
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = OrbitSurface,
        border = BorderStroke(1.dp, if (isCompleted) OrbitMint.copy(alpha = 0.4f) else OrbitBorder)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Checkbox(
                checked = isCompleted,
                onCheckedChange = { onToggleComplete(it) },
                colors = CheckboxDefaults.colors(
                    checkedColor = OrbitMint,
                    uncheckedColor = OrbitMuted,
                    checkmarkColor = OrbitSurface
                )
            )

            Spacer(modifier = Modifier.width(8.dp))

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = task.title,
                    color = if (isCompleted) OrbitMuted else OrbitText,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold
                )

                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Date: $dateText",
                        color = OrbitMuted,
                        fontSize = 12.sp
                    )
                    Text(
                        text = "Time: $timeText",
                        color = OrbitMuted,
                        fontSize = 12.sp
                    )
                }
            }

            Column(
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = if (isCompleted) OrbitMintDim else OrbitIndigoDim
                ) {
                    Text(
                        text = statusLabel,
                        color = statusColor,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    IconButton(onClick = onEdit, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Default.Edit, contentDescription = "Edit", tint = OrbitMuted, modifier = Modifier.size(16.dp))
                    }
                    IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Default.Delete, contentDescription = "Delete", tint = OrbitCoral, modifier = Modifier.size(16.dp))
                    }
                }
            }
        }
    }
}

@Composable
fun TaskEditDialog(
    title: String,
    initialTitle: String,
    initialDate: String,
    initialTime: String,
    onDismiss: () -> Unit,
    onSave: (String, String, String) -> Unit
) {
    var titleText by remember { mutableStateOf(initialTitle) }
    var dateText by remember { mutableStateOf(initialDate) }
    var timeText by remember { mutableStateOf(initialTime) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = OrbitSurface,
        title = { Text(title, color = OrbitText, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = titleText,
                    onValueChange = { titleText = it },
                    label = { Text("Task Title") },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = OrbitMint,
                        unfocusedBorderColor = OrbitBorder,
                        focusedLabelColor = OrbitMint,
                        unfocusedLabelColor = OrbitMuted,
                        focusedTextColor = OrbitText,
                        unfocusedTextColor = OrbitText
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = dateText,
                    onValueChange = { dateText = it },
                    label = { Text("Date (YYYY-MM-DD)") },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = OrbitMint,
                        unfocusedBorderColor = OrbitBorder,
                        focusedLabelColor = OrbitMint,
                        unfocusedLabelColor = OrbitMuted,
                        focusedTextColor = OrbitText,
                        unfocusedTextColor = OrbitText
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = timeText,
                    onValueChange = { timeText = it },
                    label = { Text("Time (HH:MM)") },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = OrbitMint,
                        unfocusedBorderColor = OrbitBorder,
                        focusedLabelColor = OrbitMint,
                        unfocusedLabelColor = OrbitMuted,
                        focusedTextColor = OrbitText,
                        unfocusedTextColor = OrbitText
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { if (titleText.isNotBlank()) onSave(titleText, dateText, timeText) },
                colors = ButtonDefaults.buttonColors(containerColor = OrbitMint, contentColor = OrbitSurface)
            ) {
                Text("Save", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = OrbitMuted)
            }
        }
    )
}
