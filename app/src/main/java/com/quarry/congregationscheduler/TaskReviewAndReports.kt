@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.quarry.congregationscheduler

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.animation.animateContentSize
import androidx.compose.material3.*
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.selection.selectableGroup
import org.json.JSONObject
import androidx.compose.foundation.lazy.itemsIndexed
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter

@Composable
internal fun TaskReviewScreen(store: AppStore, onViewTopPerformers: () -> Unit, onReview: suspend (Meeting, Slot, String, Person?, String?) -> Unit) {
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    var weekStart by remember { mutableStateOf(LocalDate.now().minusDays((LocalDate.now().dayOfWeek.value - 1).toLong())) }
    var meetings by remember { mutableStateOf<List<Meeting>>(emptyList()) }
    var reviews by remember { mutableStateOf<List<TaskReview>>(emptyList()) }
    var selected by remember { mutableStateOf<Pair<Meeting, Slot>?>(null) }
    var substituteChoice by remember { mutableStateOf<Triple<Meeting, Slot, String>?>(null) }
    var selectedSubstituteId by remember { mutableStateOf<String?>(null) }
    var pendingOriginalStatus by remember { mutableStateOf<String?>(null) }
    var expanded by remember(weekStart) { mutableStateOf<Set<String>>(emptySet()) }
    var loading by remember { mutableStateOf(true) }
    var loadError by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    val weekEnd = weekStart.plusDays(6)
    val weekLabel = "${weekStart.format(DateTimeFormatter.ofPattern("MMM d"))} – ${weekEnd.format(DateTimeFormatter.ofPattern("MMM d, yyyy"))}"
    val statusBySlot = remember(reviews) { reviews.associateBy { "${it.date}|${it.type}|${it.department}|${it.slotKey}" } }
    LaunchedEffect(weekStart, refresh) {
        loading = true
        try {
            val result = store.loadReviewRange(weekStart, weekEnd)
            meetings = result.first.filter { it.date <= LocalDate.now().toString() && it.slots.any { slot -> slot.personId != null } }.sortedWith(compareBy({ it.date }, { mapOf("thursday" to 0, "saturday" to 1, "sunday" to 2)[it.type] ?: 9 }))
            reviews = result.second
            loadError = false
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) { meetings = emptyList(); reviews = emptyList(); loadError = true }
        finally { loading = false }
    }
    Column(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxWidth().padding(SchedulerSpacing.large),
            verticalArrangement = Arrangement.spacedBy(SchedulerSpacing.small)
        ) {
            Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                SchedulerPeriodHeader(
                    title = { Text(weekLabel, style = MaterialTheme.typography.titleMedium, textAlign = androidx.compose.ui.text.style.TextAlign.Center) },
                    previous = {
                        IconButton(onClick = { weekStart = weekStart.minusDays(7) }) {
                            Icon(MaterialSymbol("chevron-left"), "Previous week")
                        }
                    },
                    next = {
                        IconButton(
                            onClick = { weekStart = weekStart.plusDays(7) },
                            enabled = weekStart.plusDays(7) <= LocalDate.now()
                        ) { Icon(MaterialSymbol("chevron-right"), "Next week") }
                    },
                    reset = {}
                )
            }
            TextButton(onClick = onViewTopPerformers, modifier = Modifier.align(Alignment.End)) {
                Text("View top performers")
            }
        }
        if (loading) Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) { LoadingStatePanel("Loading weekly review", "Checking assigned tasks and review status.") }
        else if (loadError) Box(Modifier.weight(1f).fillMaxWidth().padding(SchedulerSpacing.xLarge), contentAlignment = Alignment.Center) { StatePanel("cloud-off", "Couldn’t load this week", "Check your connection, then retry the weekly review.", isError = true, actionLabel = "Try again", onAction = { refresh++ }) }
        else if (meetings.isEmpty()) Box(Modifier.weight(1f).fillMaxWidth().padding(SchedulerSpacing.xLarge), contentAlignment = Alignment.Center) { StatePanel("calendar-days", "No meetings to review yet", "Assigned tasks appear here on or after the meeting day.") }
        else if (meetings.none { meeting -> meeting.slots.any { it.personId != null && statusBySlot["${meeting.date}|${meeting.type}|${it.department}|${it.key.removePrefix("dept:")}"] == null } }) {
            Box(Modifier.weight(1f).fillMaxWidth().padding(SchedulerSpacing.xLarge), contentAlignment = Alignment.Center) { StatePanel("task-alt", "No weekly tasks to review", "All assigned tasks for this week have been reviewed.") }
        }
        else LazyColumn(contentPadding = PaddingValues(horizontal = SchedulerSpacing.large, vertical = SchedulerSpacing.small), verticalArrangement = Arrangement.spacedBy(SchedulerSpacing.medium)) {
            items(meetings, key = { "${it.date}|${it.type}" }) { meeting ->
                val assigned = meeting.slots.filter { it.personId != null }
                val reviewed = assigned.count { slot -> statusBySlot["${meeting.date}|${meeting.type}|${slot.department}|${slot.key.removePrefix("dept:")}"] != null }
                val key = "${meeting.date}|${meeting.type}"
                val isExpanded = key in expanded
                OutlinedCard(Modifier.fillMaxWidth().animateContentSize()) {
                    val remaining = assigned.size - reviewed
                    val badgeText = if (remaining == 0) "All reviewed" else "$remaining left"
                    val badgeContainer = if (remaining == 0) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.tertiaryContainer
                    val badgeContent = if (remaining == 0) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onTertiaryContainer
                    ListItem(
                        headlineContent = { Text("${meetingTitle(meeting)}, ${friendlyDate(meeting.date)}") },
                        supportingContent = { Text(prettyTime(meeting.time)) },
                        trailingContent = {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Surface(shape = CircleShape, color = badgeContainer, contentColor = badgeContent) {
                                    Text(
                                        badgeText,
                                        style = MaterialTheme.typography.labelSmall,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                    )
                                }
                                Icon(MaterialSymbol(if (isExpanded) "chevron-up" else "chevron-down"), null)
                            }
                        },
                        modifier = Modifier.clickable(role = Role.Button) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            expanded = if (isExpanded) expanded - key else expanded + key
                        }.semantics { stateDescription = if (isExpanded) "Expanded" else "Collapsed" },
                        colors = ListItemDefaults.colors(
                            containerColor = if (isExpanded) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surfaceContainerLow
                        )
                    )
                    if (isExpanded) assigned.forEach { slot ->
                        val review = statusBySlot["${meeting.date}|${meeting.type}|${slot.department}|${slot.key.removePrefix("dept:")}"]
                        HorizontalDivider(Modifier.padding(horizontal = SchedulerSpacing.large))
                        ListItem(
                            headlineContent = { Text(slot.label) },
                            supportingContent = {
                                Text(buildList {
                                    add(slot.name ?: "Assigned personnel")
                                    review?.substitutePersonName()?.let { add("Substitute: $it") }
                                }.joinToString("\n"))
                            },
                            overlineContent = {
                                Text(
                                    review?.displayStatus() ?: "Needs review",
                                    color = if (review == null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            },
                            trailingContent = { Icon(MaterialSymbol("chevron-right"), null) },
                            modifier = Modifier.clickable(role = Role.Button) { selected = meeting to slot },
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent)
                        )
                    }
                }
            }
        }
    }
    selected?.let { (meeting, slot) ->
        val person = store.data.value?.people?.firstOrNull { it.id == slot.personId }
        LaunchedEffect(person?.id, person?.avatarUpdatedAt) { if (person != null) store.loadPersonPhoto(person) }
        val existingReview = statusBySlot["${meeting.date}|${meeting.type}|${slot.department}|${slot.key.removePrefix("dept:")}"]
        SchedulerDialog(onDismissRequest = { selected = null }) {
            Surface(
                modifier = Modifier.fillMaxWidth().heightIn(max = 560.dp),
                shape = MaterialTheme.shapes.extraLarge,
                color = MaterialTheme.colorScheme.surfaceContainerHigh
            ) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        "Review task",
                        style = MaterialTheme.typography.headlineSmall,
                        modifier = Modifier.padding(SchedulerSpacing.xxLarge)
                    )
                    ListItem(
                        headlineContent = { Text(slot.name ?: "Personnel") },
                        supportingContent = { Text("${meetingTitle(meeting)} · ${friendlyDate(meeting.date)} · ${prettyTime(meeting.time)}") },
                        overlineContent = { Text(slot.label) },
                        leadingContent = { Avatar(slot.name ?: "?", SchedulerSpacing.avatarSize, person?.let { store.personPhotos.value[it.id] }) },
                        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
                    )
                    Text(
                        "Task status",
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(horizontal = SchedulerSpacing.xxLarge, vertical = SchedulerSpacing.medium)
                    )
                    val options = listOf(
                        "completed" to "Completed",
                        "not_completed" to "Not completed",
                        "excused" to "Excused",
                        "cancelled" to "Cancelled"
                    )
                    Column(Modifier.selectableGroup()) {
                        options.forEach { (status, title) ->
                            SchedulerChoiceRow(title, selected = existingReview?.displayStatus() == title) {
                                if (status == "excused" || status == "cancelled") {
                                    selectedSubstituteId = existingReview?.substitutePersonId()
                                    pendingOriginalStatus = existingReview?.initialPersonStatus()
                                    substituteChoice = Triple(meeting, slot, status)
                                    selected = null
                                } else {
                                    val substitute = existingReview?.substitutePersonId()?.let { id ->
                                        store.data.value?.people?.firstOrNull { it.id == id }
                                    }
                                    selected = null
                                    scope.launch {
                                        onReview(meeting, slot, status, substitute, existingReview?.initialPersonStatus())
                                        refresh++
                                    }
                                }
                            }
                        }
                    }
                    SchedulerDialogActions(Modifier.padding(horizontal = SchedulerSpacing.large, vertical = SchedulerSpacing.small)) {
                        TextButton(onClick = { selected = null }) { Text("Cancel") }
                    }
                }
            }
        }
    }
    substituteChoice?.let { (meeting, slot, status) ->
        // Substitute selection uses the full personnel directory, regardless of department eligibility or other assignments that day.
        val people = store.data.value?.people.orEmpty()
        val candidates = remember(people, slot.personId) { people.filter { it.id != slot.personId } }
        SchedulerDialog(onDismissRequest = { substituteChoice = null }) {
            Surface(
                modifier = Modifier.fillMaxWidth().heightIn(max = 560.dp),
                shape = MaterialTheme.shapes.extraLarge,
                color = MaterialTheme.colorScheme.surfaceContainerHigh
            ) {
                Column {
                    LazyColumn(Modifier.weight(1f, fill = false).selectableGroup()) {
                        item {
                            Column(
                                Modifier.padding(SchedulerSpacing.xxLarge),
                                verticalArrangement = Arrangement.spacedBy(SchedulerSpacing.small)
                            ) {
                                Text(if (status == "cancelled") "Who substituted?" else "Who covered this task?", style = MaterialTheme.typography.headlineSmall)
                                Text(
                                    "${slot.name ?: "Assigned person"} · ${slot.label} · ${friendlyDate(meeting.date)}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            SchedulerChoiceRow("No substitute", selectedSubstituteId == null) { selectedSubstituteId = null }
                        }
                        items(candidates, key = { it.id }) { candidate ->
                            LaunchedEffect(candidate.id, candidate.avatarUpdatedAt) { store.loadPersonPhoto(candidate) }
                            SchedulerChoiceRow(
                                label = candidate.name,
                                selected = selectedSubstituteId == candidate.id,
                                supportingContent = { Text("Group ${candidate.group}") },
                                leadingContent = { Avatar(candidate.name, SchedulerSpacing.avatarSize, store.personPhotos.value[candidate.id]) },
                                onClick = { selectedSubstituteId = candidate.id }
                            )
                        }
                    }
                    SchedulerDialogActions(Modifier.padding(horizontal = SchedulerSpacing.large, vertical = SchedulerSpacing.small)) {
                        TextButton(onClick = { substituteChoice = null }) { Text("Cancel") }
                        Button(onClick = {
                            val substitute = candidates.firstOrNull { it.id == selectedSubstituteId }
                            substituteChoice = null
                            scope.launch { onReview(meeting, slot, status, substitute, pendingOriginalStatus); refresh++ }
                        }) { Text("Save") }
                    }
                }
            }
        }
    }
}

private data class PerformanceRow(val person: Person, val completed: List<TaskReview>, val missed: List<TaskReview>, val percent: Int)

@Composable
internal fun TopPerformersScreen(store: AppStore) {
    var reviews by remember { mutableStateOf(store.allTaskReviews.value.orEmpty()) }
    var people by remember { mutableStateOf(store.data.value?.people.orEmpty()) }
    var loading by remember { mutableStateOf(true) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    var expandedPeople by remember { mutableStateOf<Set<String>>(emptySet()) }
    val detailsStart = LocalDate.now().minusDays(20)
    val allowedDepartments = remember(store.user.value?.permissions) {
        val user = store.user.value
        if (user?.role != "assistant") setOf("mic", "av", "attendant") else runCatching {
            val rows = JSONObject(user.permissions).optJSONArray("departments")
            if (rows == null) setOf("mic", "av", "attendant") else (0 until rows.length()).map { rows.optString(it) }.toSet()
        }.getOrDefault(emptySet())
    }
    LaunchedEffect(refresh) {
        loading = true
        loadError = null
        try {
            coroutineScope {
                val history = async { store.loadAllTaskReviews(forceRefresh = refresh > 0) }
                val personMap = store.data.value?.people.orEmpty().associateBy { it.id }.toMutableMap()
                if (store.dataMonth.value != YearMonth.now()) {
                    store.loadMonthForExport(YearMonth.now()).people.forEach { personMap[it.id] = it }
                }
                people = personMap.values.toList()
                reviews = history.await()
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            loadError = failure.message ?: "Could not load performance history."
        } finally {
            loading = false
        }
    }
    var grouped by remember { mutableStateOf<List<PerformanceRow>?>(null) }
    LaunchedEffect(reviews, people, allowedDepartments) {
        val result = withContext(Dispatchers.Default) {
            val byPerson = reviews.asSequence().filter { it.department in allowedDepartments && it.status != "excused" }
                .groupBy { it.performancePersonId() }
            people.mapNotNull { person ->
                val rows = byPerson[person.id].orEmpty()
                if (rows.isEmpty()) return@mapNotNull null
                val completed = rows.filter { it.status == "completed" }
                val missed = rows.filter { it.status == "not_completed" }
                PerformanceRow(person, completed, missed, completed.size * 100 / rows.size)
            }.sortedWith(compareByDescending<PerformanceRow> { it.completed.size }.thenBy { it.person.name.lowercase() })
        }
        grouped = result
    }
    val rankings = grouped.orEmpty()

    Column(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxWidth().padding(SchedulerSpacing.large),
            verticalArrangement = Arrangement.spacedBy(SchedulerSpacing.small)
        ) {
            Text(
                "Ranked by completed assignments. Excused tasks are excluded.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (store.user.value?.role == "admin") {
                TextButton(onClick = { store.page.value = "Task Review" }, modifier = Modifier.align(Alignment.End)) {
                    Text("Task Review")
                }
            }
        }
        if (loadError == null && (grouped == null || (loading && rankings.isEmpty()))) Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) { LoadingStatePanel("Loading performance", "Calculating completed assignments.") }
        else if (loadError != null) Box(Modifier.weight(1f).fillMaxWidth().padding(SchedulerSpacing.xLarge), contentAlignment = Alignment.Center) { StatePanel("cloud-off", "Performance isn’t available", loadError!!, isError = true, actionLabel = "Try again", onAction = { refresh++ }) }
        else if (rankings.isEmpty()) Box(Modifier.weight(1f).fillMaxWidth().padding(SchedulerSpacing.xLarge), contentAlignment = Alignment.Center) { StatePanel("trophy", "No reviewed tasks yet", "Performance rankings will appear after tasks have been reviewed.") }
        else LazyColumn(contentPadding = PaddingValues(horizontal = SchedulerSpacing.large, vertical = SchedulerSpacing.small), verticalArrangement = Arrangement.spacedBy(SchedulerSpacing.medium)) {
            itemsIndexed(rankings, key = { _, row -> row.person.id }) { index, indexed ->
                val person = indexed.person
                val completedTasks = indexed.completed
                val missedTasks = indexed.missed
                val percent = indexed.percent
                val rank = index + 1
                val needsSupport = rank > 3 && missedTasks.size > completedTasks.size
                LaunchedEffect(person.id, person.avatarUpdatedAt) { store.loadPersonPhoto(person) }
                val expanded = person.id in expandedPeople
                OutlinedCard(Modifier.fillMaxWidth()) {
                    val rankLabel = when (rank) {
                        1 -> "1st place"
                        2 -> "2nd place"
                        3 -> "3rd place"
                        else -> "Rank $rank"
                    }
                    ListItem(
                        headlineContent = { Text(person.name) },
                        supportingContent = {
                            Text(buildList {
                                add("Group ${person.group} · ${completedTasks.size} completed · $percent%")
                                if (needsSupport) add("Needs support")
                            }.joinToString("\n"))
                        },
                        overlineContent = { Text(rankLabel, color = MaterialTheme.colorScheme.primary) },
                        leadingContent = { Avatar(person.name, SchedulerSpacing.avatarSize, store.personPhotos.value[person.id]) },
                        trailingContent = { Icon(MaterialSymbol(if (expanded) "chevron-up" else "chevron-down"), null) },
                        modifier = Modifier.clickable(role = Role.Button) {
                            expandedPeople = if (expanded) expandedPeople - person.id else expandedPeople + person.id
                        }.semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" },
                        colors = ListItemDefaults.colors(
                            containerColor = if (expanded) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surfaceContainerLow
                        )
                    )
                    if (expanded) {
                        HorizontalDivider()
                        Text(
                            "Tasks from the last 3 weeks",
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.padding(SchedulerSpacing.large)
                        )
                        val detailRows = remember(completedTasks, missedTasks, detailsStart) {
                            (completedTasks + missedTasks)
                                .filter { runCatching { LocalDate.parse(it.date) >= detailsStart }.getOrDefault(false) }
                                .sortedByDescending { it.date }
                        }
                        if (detailRows.isEmpty()) {
                            Text(
                                "No tasks in the last 3 weeks.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = SchedulerSpacing.large, end = SchedulerSpacing.large, bottom = SchedulerSpacing.large)
                            )
                        }
                        detailRows.forEach { task ->
                            ListItem(
                                headlineContent = { Text(taskSlotLabel(task.slotKey)) },
                                supportingContent = { Text("${deptLabel(task.department)} · ${meetingLabel(task.type)}, ${friendlyDate(task.date)}") },
                                overlineContent = { Text(if (task.status == "completed") "Completed" else "Not completed") },
                                colors = ListItemDefaults.colors(containerColor = Color.Transparent)
                            )
                        }
                    }
                }
            }
        }
    }
}

internal fun TaskReview.performancePersonId(): String =
    if (status == "completed") creditedPersonId() else personId

internal fun taskSlotLabel(key: String): String = when (key.removePrefix("dept:")) {
    "main_mic_1" -> "Main Mic 1"; "main_mic_2" -> "Main Mic 2"; "backup_mic_1" -> "Backup Mic 1"; "backup_mic_2" -> "Backup Mic 2"
    "audio_operator" -> "Audio Operator"; "video_operator" -> "Video Operator"; "backup_av_operator" -> "Backup A/V Operator"; "attendant_1" -> "Platform"; "backup_attendant" -> "Platform Backup"
    else -> key.removePrefix("dept:").replace('_', ' ').replaceFirstChar(Char::uppercase)
}

@Composable
internal fun ReportsScreen(data: ScheduleData?, localConfig: LocalWorkspaceConfig? = null) {
    val meetings = data?.meetings.orEmpty()
    val slots = remember(data) { meetings.flatMap { it.slots } }
    val coverageByDepartment = remember(slots) { slots.groupBy { it.department } }
    val filled = remember(slots) { slots.count { it.name != null } }
    val departmentCoverage = if (localConfig != null) {
        localConfig.departments.filter { it.active }.map { it.id to it.label }
    } else {
        slots.map { it.department }.distinct().map { id ->
            id to when (id) { "mic" -> "Mic Men"; "av" -> "Audio / Video"; "attendant", "platform" -> "Platform"; else -> id.removePrefix("dept:").replace('_', ' ').replaceFirstChar(Char::uppercase) }
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp)) {
        val coverage = if (slots.isEmpty()) 0f else filled.toFloat() / slots.size
        Card(
            Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.medium,
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer
            )
        ) {
            Column(Modifier.padding(SchedulerSpacing.xLarge), verticalArrangement = Arrangement.spacedBy(SchedulerSpacing.small)) {
                Text("Schedule coverage", style = MaterialTheme.typography.titleLarge)
                Text(if (slots.isEmpty()) "—" else "${filled * 100 / slots.size}%", style = MaterialTheme.typography.headlineLarge)
                Text("Current month", style = MaterialTheme.typography.bodyMedium)
                LinearProgressIndicator(
                    progress = { coverage },
                    modifier = Modifier.fillMaxWidth().height(8.dp).clip(CircleShape),
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    trackColor = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = .18f)
                )
            }
        }
        Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) { MetricCard("${meetings.size}", "Meetings", Modifier.weight(1f)); MetricCard("$filled", "Filled", Modifier.weight(1f)); MetricCard("${(slots.size-filled).coerceAtLeast(0)}", "Vacant", Modifier.weight(1f)) }
        if (departmentCoverage.isNotEmpty()) {
            Text("Department Coverage", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 22.dp, bottom = 8.dp))
            departmentCoverage.forEach { (id,label) ->
                val group = coverageByDepartment[id].orEmpty()
                val filledInDepartment = group.count { it.name != null }
                RowCard(title = label, subtitle = "$filledInDepartment of ${group.size} positions filled", trailing = "${group.size - filledInDepartment} vacant")
            }
        }
    }
}
