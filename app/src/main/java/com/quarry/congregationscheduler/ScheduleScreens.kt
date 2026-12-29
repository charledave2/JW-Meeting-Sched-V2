@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.quarry.congregationscheduler

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.time.format.DateTimeFormatter

@Composable
internal fun HomeScreen(store: AppStore, onGo: (String) -> Unit, onOpenCalendar: (LocalDate?) -> Unit) {
    val data = store.data.value.takeIf { store.dataMonth.value == store.month.value }
    val scope = rememberCoroutineScope()
    val today = LocalDate.now().toString()
    val next = data?.meetings?.firstOrNull { it.date >= today }
    val total = data?.meetings?.sumOf { it.slots.size } ?: 0
    val filled = data?.meetings?.sumOf { m -> m.slots.count { it.name != null } } ?: 0
    val greeting by produceState(initialValue = timeGreeting()) {
        while (true) { delay(60_000); value = timeGreeting() }
    }
    if (data == null) {
        Box(Modifier.fillMaxSize().padding(22.dp), contentAlignment = Alignment.Center) {
            if (store.loading.value) LoadingStatePanel("Loading your workspace", "Getting the latest schedule and congregation data.")
            else StatePanel("cloud-off", "Your schedule isn’t available", store.error.value ?: "Check your connection and try loading the workspace again.", isError = store.error.value != null, actionLabel = "Try again", onAction = { scope.launch { runCatching { store.load() } } })
        }
    } else Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = SchedulerSpacing.large, vertical = SchedulerSpacing.medium)) {
        Text(LocalDate.now().format(DateTimeFormatter.ofPattern("EEEE · MMMM d")).uppercase(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, letterSpacing = 1.2.sp)
        val firstName = store.user.value?.displayName.orEmpty().trim().takeWhile { !it.isWhitespace() }
        Text(
            if (firstName.isEmpty()) greeting else "$greeting, $firstName",
            style = MaterialTheme.typography.headlineLarge,
            modifier = Modifier.padding(top = SchedulerSpacing.xSmall)
        )
        if (!store.localMode && store.online.value && store.workspaceSyncFailed.value && !store.loading.value) {
            Surface(
                modifier = Modifier.fillMaxWidth().padding(top = SchedulerSpacing.medium),
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer
            ) {
                Column(Modifier.padding(horizontal = SchedulerSpacing.large, vertical = SchedulerSpacing.small)) {
                    Text("Couldn’t sync", style = MaterialTheme.typography.titleSmall)
                    TextButton(
                        onClick = { scope.launch { runCatching { store.load() } } },
                        modifier = Modifier.align(Alignment.End)
                    ) { Text("Try again") }
                }
            }
        }
        Spacer(Modifier.height(SchedulerSpacing.large))
        if (store.canOpenPage("Schedule Calendar")) { if (next != null) Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer), shape = MaterialTheme.shapes.medium, onClick = { onOpenCalendar(null) }, modifier = Modifier.fillMaxWidth()) {
            Column(
                Modifier.padding(SchedulerSpacing.xLarge),
                verticalArrangement = Arrangement.spacedBy(SchedulerSpacing.xSmall)
            ) {
                val contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                val nextOpen = next.slots.count { !it.isAssigned() }
                val nextBadge = when {
                    next.slots.isEmpty() -> "No assignments"
                    nextOpen == 0 -> "All assigned"
                    else -> "$nextOpen open"
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Next meeting", style = MaterialTheme.typography.labelLarge, color = contentColor)
                    Surface(
                        shape = CircleShape,
                        color = contentColor.copy(alpha = 0.14f),
                        contentColor = contentColor
                    ) {
                        Text(
                            nextBadge,
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }
                Text("${meetingTitle(next)} Meeting", style = MaterialTheme.typography.headlineSmall, color = contentColor)
                Text("${friendlyDate(next.date)} · ${prettyTime(next.time)}", color = contentColor)
                Row(
                    Modifier.fillMaxWidth().padding(top = SchedulerSpacing.small),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("View calendar", style = MaterialTheme.typography.labelLarge, color = contentColor)
                    if (nextOpen > 0 && store.canOpenPage("Manage Schedule")) {
                        TextButton(
                            onClick = { onGo("Manage Schedule") },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                        ) {
                            Text("Fill open slots", style = MaterialTheme.typography.labelLarge, color = contentColor)
                        }
                    } else {
                        Icon(MaterialSymbol("chevron-right"), null, tint = contentColor)
                    }
                }
            }
        } else EmptyCard("No upcoming meetings found.") }
        val taskReviews = store.taskReviews.value
        val reviewable = remember(data, taskReviews, today) {
            val recorded = taskReviews.mapTo(HashSet()) { listOf(it.date, it.type, it.department, it.slotKey) }
            data.meetings.filter { it.date < today }.sumOf { meeting ->
                meeting.slots.count { slot ->
                    slot.personId != null && listOf(meeting.date, meeting.type, slot.department, slot.key.removePrefix("dept:")) !in recorded
                }
            }
        }
        if (store.canOpenPage("Reports") || store.user.value?.role=="admin") {
        SectionTitle("Task reviews", if (store.user.value?.role == "admin") "Review" else "${store.taskReviews.value.count { it.status == "completed" }} completed") { if (store.user.value?.role == "admin") onGo("Task Review") else onGo("Reports") }
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer), shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(15.dp)) {
                Text(if (store.user.value?.role == "admin") "$reviewable past assignments need review" else "Verified service this month", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
                val reviewed = store.taskReviews.value.filter { it.status != "excused" }
                val completedCount = reviewed.count { it.status == "completed" }
                Text("$completedCount completed · ${store.month.value.format(DateTimeFormatter.ofPattern("MMMM yyyy"))}", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
                LinearProgressIndicator(progress = { if (reviewed.isEmpty()) 0f else completedCount.toFloat() / reviewed.size }, modifier = Modifier.fillMaxWidth().padding(top = 10.dp).height(6.dp).clip(CircleShape), color = MaterialTheme.colorScheme.primary, trackColor = MaterialTheme.colorScheme.surfaceContainerHigh)
            }
        }
        }
        if(store.canOpenPage("Schedule Calendar")) {
        SectionTitle("This Week", "Calendar") { onOpenCalendar(null) }
        data?.meetings?.filter { it.date >= today }?.take(3)?.forEach { m ->
            val openCount = m.slots.count { !it.isAssigned() }
            val statusText = when {
                m.slots.isEmpty() -> "No assignments"
                openCount == 0 -> "All assigned"
                else -> "$openCount open"
            }
            RowCard(title = "${meetingTitle(m)} · ${friendlyDate(m.date)}", subtitle = "${prettyTime(m.time)} · $statusText") { onOpenCalendar(runCatching { LocalDate.parse(m.date) }.getOrNull()) }
        }
        }
        Spacer(Modifier.height(18.dp))
    }

}

private fun timeGreeting(): String = when (LocalTime.now().hour) {
    in 5..11 -> "Good morning"
    in 12..17 -> "Good afternoon"
    else -> "Good evening"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ScheduleCalendarScreen(store: AppStore, onMonthSelected: (YearMonth) -> Unit) {
    val month = store.month.value
    val today = LocalDate.now()
    val schedule = store.data.value.takeIf { store.dataMonth.value == month }
    val meetingsByDate = remember(schedule, month) {
        schedule?.meetings.orEmpty().mapNotNull { meeting ->
            val date = runCatching { LocalDate.parse(meeting.date) }.getOrNull()
            date?.takeIf { YearMonth.from(it) == month }?.let { it to meeting }
        }.groupBy({ it.first }, { it.second })
    }
    var selectedDate by remember(month) {
        mutableStateOf(
            store.calendarRequestedDate.value?.takeIf { YearMonth.from(it) == month }
                ?: today.takeIf { YearMonth.from(it) == month }
                ?: month.atDay(1)
        )
    }
    var selectedMeetingType by remember(month) { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val calendarCells = remember(month) {
        buildList<LocalDate?> {
            repeat(month.atDay(1).dayOfWeek.value % 7) { add(null) }
            for (day in 1..month.lengthOfMonth()) add(month.atDay(day))
        }.chunked(7)
    }
    val requestedDate = store.calendarRequestedDate.value
    LaunchedEffect(requestedDate, month, schedule, store.error.value) {
        val requested = requestedDate ?: return@LaunchedEffect
        if (YearMonth.from(requested) != month) return@LaunchedEffect
        selectedDate = requested
        if (store.calendarShouldOpenDate.value && schedule == null && store.error.value == null) return@LaunchedEffect
        selectedMeetingType = if (store.calendarShouldOpenDate.value) meetingsByDate[requested]?.singleOrNull()?.type else null
        store.calendarRequestedDate.value = null
        store.calendarShouldOpenDate.value = false
    }

    val agenda = meetingsByDate[selectedDate].orEmpty()
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(SchedulerSpacing.large),
        verticalArrangement = Arrangement.spacedBy(SchedulerSpacing.large)
    ) {
        SchedulerPeriodHeader(
            title = {
                Text(
                    month.format(DateTimeFormatter.ofPattern("MMMM yyyy")),
                    style = MaterialTheme.typography.titleMedium,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                )
            },
            previous = {
                IconButton(onClick = { onMonthSelected(month.minusMonths(1)) }) {
                    Icon(MaterialSymbol("chevron-left"), "Previous month")
                }
            },
            next = {
                IconButton(onClick = { onMonthSelected(month.plusMonths(1)) }) {
                    Icon(MaterialSymbol("chevron-right"), "Next month")
                }
            },
            reset = {
                TextButton(onClick = {
                    selectedMeetingType = null
                    if (YearMonth.from(today) == month) selectedDate = today
                    else onMonthSelected(YearMonth.from(today))
                }) { Text("Today") }
            }
        )
        Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.medium) {
            Column(Modifier.padding(vertical = SchedulerSpacing.small)) {
                Row(Modifier.fillMaxWidth()) {
                    listOf("Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat").forEach { day ->
                        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                            Text(day, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                Spacer(Modifier.height(SchedulerSpacing.small))
                calendarCells.forEach { week ->
                    Row(Modifier.fillMaxWidth()) {
                        repeat(7) { index ->
                            val date = week.getOrNull(index)
                            val modifier = Modifier.weight(1f).height(SchedulerSpacing.controlHeight)
                            if (date == null) {
                                Spacer(modifier)
                            } else {
                                CalendarDayCell(
                                    date, selectedDate == date, today == date,
                                    meetingsByDate[date].orEmpty().size, modifier
                                ) {
                                    selectedDate = date
                                    selectedMeetingType = null
                                }
                            }
                        }
                    }
                }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(SchedulerSpacing.small)) {
            Text(
                selectedDate.format(DateTimeFormatter.ofPattern("EEEE, MMMM d")),
                style = MaterialTheme.typography.titleLarge
            )
            when {
                schedule == null && (store.loading.value || store.error.value == null) -> LinearProgressIndicator(Modifier.fillMaxWidth())
                schedule == null -> {
                    Text("Schedule unavailable", style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = { scope.launch { runCatching { store.load() } } }) { Text("Try again") }
                }
                agenda.isEmpty() -> Text(
                    "No meetings scheduled",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                else -> agenda.forEach { meeting ->
                    val filled = meeting.slots.count { it.isAssigned() }
                    Surface(
                        onClick = { selectedMeetingType = meeting.type },
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.secondaryContainer
                    ) {
                        ListItem(
                            headlineContent = { Text(meetingTitle(meeting)) },
                            supportingContent = { Text("${prettyTime(meeting.time)} · $filled of ${meeting.slots.size} filled") },
                            trailingContent = { Icon(MaterialSymbol("chevron-right"), null) },
                            colors = ListItemDefaults.colors(
                                containerColor = Color.Transparent,
                                headlineColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                supportingColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                trailingIconColor = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                        )
                    }
                }
            }
        }
    }

    agenda.firstOrNull { it.type == selectedMeetingType }?.let { meeting ->
        ModalBottomSheet(
            onDismissRequest = { selectedMeetingType = null },
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = SchedulerSpacing.large)) {
                Column(
                    Modifier.padding(horizontal = SchedulerSpacing.xLarge).padding(bottom = SchedulerSpacing.medium),
                    verticalArrangement = Arrangement.spacedBy(SchedulerSpacing.xSmall)
                ) {
                    Text(meetingTitle(meeting), style = MaterialTheme.typography.headlineSmall)
                    Text(
                        "${selectedDate.format(DateTimeFormatter.ofPattern("EEEE, MMMM d"))} · ${prettyTime(meeting.time)}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (meeting.slots.isEmpty()) {
                    Text("No assignments", Modifier.padding(horizontal = SchedulerSpacing.xLarge), style = MaterialTheme.typography.bodyMedium)
                }
                meeting.slots.forEachIndexed { index, slot ->
                    AssignmentListRow(
                        slot = slot,
                        showLeadingIcon = false,
                        trailing = if (slot.locked) ({ Icon(MaterialSymbol("lock-keyhole"), "Protected assignment") }) else null
                    )
                    if (index < meeting.slots.lastIndex) {
                        HorizontalDivider(Modifier.padding(horizontal = SchedulerSpacing.large))
                    }
                }
            }
        }
    }
}

@Composable
private fun CalendarDayCell(
    date: LocalDate,
    selected: Boolean,
    today: Boolean,
    meetingCount: Int,
    modifier: Modifier,
    onClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val dateLabel = date.format(DateTimeFormatter.ofPattern("EEEE, MMMM d, yyyy"))
    Column(
        modifier.clip(MaterialTheme.shapes.small).selectable(selected = selected, role = Role.Button, onClick = onClick)
            .semantics {
                contentDescription = if (today) "Today, $dateLabel" else dateLabel
                stateDescription = when (meetingCount) {
                    0 -> "No meetings"
                    1 -> "1 meeting"
                    else -> "$meetingCount meetings"
                }
            },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Surface(
            modifier = Modifier.size(32.dp),
            shape = CircleShape,
            color = if (selected) colors.primary else Color.Transparent,
            contentColor = if (selected) colors.onPrimary else colors.onSurface,
            border = if (today && !selected) androidx.compose.foundation.BorderStroke(1.dp, colors.primary) else null
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(date.dayOfMonth.toString(), style = MaterialTheme.typography.bodyMedium, maxLines = 1)
            }
        }
        Spacer(Modifier.height(2.dp))
        Box(Modifier.size(5.dp).clip(CircleShape).background(if (meetingCount > 0) colors.primary else Color.Transparent))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ScheduleScreen(store: AppStore, onAssign: (Meeting, Slot, ScheduleData) -> Unit) {
    val today = LocalDate.now()
    val todayWeek = today.minusDays((today.dayOfWeek.value - 1).toLong())
    var weekStart by remember {
        mutableStateOf(if (store.month.value == YearMonth.from(today)) todayWeek else firstExportWeek(store.month.value))
    }
    val weekEnd = weekStart.plusDays(6)
    var weekPickerOpen by remember { mutableStateOf(false) }
    var departmentFilter by remember { mutableStateOf<String?>(null) }
    var openOnly by remember { mutableStateOf(false) }
    var expandedMeetings by remember(weekStart) { mutableStateOf<Set<String>>(emptySet()) }
    var retry by remember { mutableIntStateOf(0) }
    val currentSchedule = store.data.value
    val currentMonth = store.dataMonth.value
    val weekResult by key(weekStart, retry) {
        val weekState = remember { mutableStateOf<Result<List<Pair<YearMonth, ScheduleData>>>?>(null) }
        LaunchedEffect(currentSchedule, currentMonth) {
            val result = try {
                val months = listOf(YearMonth.from(weekStart), YearMonth.from(weekEnd)).distinct()
                Result.success(coroutineScope {
                    months.map { month ->
                        async { month to (currentSchedule?.takeIf { currentMonth == month } ?: store.loadMonthForExport(month)) }
                    }.awaitAll()
                })
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Result.failure(failure)
            }
            weekState.value = result
        }
        weekState
    }
    val schedules = weekResult?.getOrNull().orEmpty()
    val allMeetings = schedules.flatMap { (month, schedule) ->
        schedule.meetings.mapNotNull { meeting ->
            val date = runCatching { LocalDate.parse(meeting.date) }.getOrNull()
            if (date != null && YearMonth.from(date) == month && date in weekStart..weekEnd) {
                Triple(date, meeting, schedule)
            } else null
        }
    }.sortedWith(compareBy({ it.first }, { it.second.time }))
    val departments = store.workspaceConfig?.departments.orEmpty().filter { it.active }.associate { it.id to it.label }
    val departmentOptions = departments + allMeetings.flatMap { it.second.slots }.map { it.department }
        .distinct().filterNot { it in departments }.associateWith(::deptLabel)
    val activeFilter = departmentFilter?.takeIf { it in departmentOptions }
    val meetingsWithSlots = allMeetings.mapNotNull { (_, meeting, schedule) ->
        val slots = meeting.slots.filter { activeFilter == null || it.department == activeFilter }
        if (slots.isEmpty() && activeFilter != null) null else meeting.copy(slots = slots) to schedule
    }
    val slots = meetingsWithSlots.flatMap { it.first.slots }
    val filled = slots.count { it.isAssigned() }
    val rows = meetingsWithSlots.filter { (meeting, _) -> !openOnly || meeting.slots.any { !it.isAssigned() } }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(SchedulerSpacing.large),
        verticalArrangement = Arrangement.spacedBy(SchedulerSpacing.medium)
    ) {
        item {
            SchedulerPeriodHeader(
                title = {
                    TextButton(onClick = { weekPickerOpen = true }) {
                        val start = weekStart.format(DateTimeFormatter.ofPattern(if (weekStart.year == weekEnd.year) "MMM d" else "MMM d, yyyy"))
                        val end = weekEnd.format(DateTimeFormatter.ofPattern("MMM d, yyyy"))
                        Text("$start – $end", textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    }
                },
                previous = { IconButton(onClick = { weekStart = weekStart.minusWeeks(1) }) { Icon(MaterialSymbol("chevron-left"), "Previous week") } },
                next = { IconButton(onClick = { weekStart = weekStart.plusWeeks(1) }) { Icon(MaterialSymbol("chevron-right"), "Next week") } },
                reset = { TextButton(onClick = { weekStart = todayWeek }, enabled = weekStart != todayWeek) { Text("This week") } }
            )
        }
        item {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(SchedulerSpacing.small)
            ) {
                FilterChip(selected = openOnly, onClick = { openOnly = !openOnly }, label = { Text("Open only") })
                if (departmentOptions.isNotEmpty()) {
                    FilterChip(selected = activeFilter == null, onClick = { departmentFilter = null }, label = { Text("All departments") })
                    departmentOptions.forEach { (id, label) ->
                        FilterChip(selected = activeFilter == id, onClick = { departmentFilter = id }, label = { Text(label) })
                    }
                }
            }
        }
        if (slots.isNotEmpty()) item {
            Column(verticalArrangement = Arrangement.spacedBy(SchedulerSpacing.small)) {
                Text("$filled of ${slots.size} assignments filled", style = MaterialTheme.typography.titleSmall)
                LinearProgressIndicator(progress = { filled.toFloat() / slots.size }, modifier = Modifier.fillMaxWidth())
            }
        }
        when {
            weekResult == null -> item { LoadingStatePanel("Loading schedule", "Getting meetings for the selected week.") }
            weekResult?.isFailure == true -> item {
                StatePanel("cloud-off", "Couldn’t load the schedule", weekResult?.exceptionOrNull()?.message ?: "Try loading the week again.",
                    isError = true, actionLabel = "Try again", onAction = { retry++ })
            }
            rows.isEmpty() -> item {
                Text(
                    when {
                        allMeetings.isEmpty() -> "No meetings scheduled this week"
                        meetingsWithSlots.isEmpty() -> "No assignments for this department"
                        else -> "No open assignments"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            else -> items(rows, key = { (meeting, _) -> "${meeting.date}|${meeting.type}" }) { (meeting, schedule) ->
                val key = "${meeting.date}|${meeting.type}"
                WeeklyMeetingCard(
                    meeting, expanded = key in expandedMeetings, openOnly = openOnly,
                    canEdit = { canEditSlot(store.user.value, it) },
                    onToggle = { expandedMeetings = if (key in expandedMeetings) expandedMeetings - key else expandedMeetings + key },
                    onAssign = { selected, slot -> onAssign(selected, slot, schedule) }
                )
            }
        }
    }

    if (weekPickerOpen) {
        val dayMillis = 86_400_000L
        val datePicker = rememberDatePickerState(initialSelectedDateMillis = weekStart.toEpochDay() * dayMillis)
        DatePickerDialog(
            onDismissRequest = { weekPickerOpen = false },
            confirmButton = {
                TextButton(enabled = datePicker.selectedDateMillis != null, onClick = {
                    datePicker.selectedDateMillis?.let { millis ->
                        val date = LocalDate.ofEpochDay(Math.floorDiv(millis, dayMillis))
                        weekStart = date.minusDays((date.dayOfWeek.value - 1).toLong())
                    }
                    weekPickerOpen = false
                }) { Text("Select week") }
            },
            dismissButton = { TextButton(onClick = { weekPickerOpen = false }) { Text("Cancel") } }
        ) {
            DatePicker(state = datePicker, title = { Text("Choose a date in the week", Modifier.padding(SchedulerSpacing.large)) })
        }
    }
}

private fun firstSunday(month: YearMonth): LocalDate {
    val first = month.atDay(1)
    return first.minusDays((first.dayOfWeek.value % 7).toLong())
}

@Composable
private fun WeeklyMeetingCard(meeting: Meeting, expanded: Boolean, openOnly: Boolean, canEdit: (String) -> Boolean, onToggle: () -> Unit, onAssign: (Meeting, Slot) -> Unit) {
    val visibleSlots = if (openOnly) meeting.slots.filter { !it.isAssigned() } else meeting.slots
    val haptic = LocalHapticFeedback.current
    OutlinedCard(shape = MaterialTheme.shapes.medium, modifier = Modifier.animateContentSize()) {
        val openCount = meeting.slots.count { !it.isAssigned() }
        val assignmentStatus = when {
            meeting.slots.isEmpty() -> "No assignments"
            openCount == 0 -> "All assigned"
            else -> "$openCount open"
        }
        val badgeContainer = when {
            meeting.slots.isEmpty() -> MaterialTheme.colorScheme.surfaceContainerHigh
            openCount == 0 -> MaterialTheme.colorScheme.primaryContainer
            else -> MaterialTheme.colorScheme.tertiaryContainer
        }
        val badgeContent = when {
            meeting.slots.isEmpty() -> MaterialTheme.colorScheme.onSurfaceVariant
            openCount == 0 -> MaterialTheme.colorScheme.onPrimaryContainer
            else -> MaterialTheme.colorScheme.onTertiaryContainer
        }
        MeetingSummaryRow(
            meeting,
            highlighted = expanded,
            onClick = {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onToggle()
            },
            supportingText = prettyTime(meeting.time)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Surface(shape = CircleShape, color = badgeContainer, contentColor = badgeContent) {
                    Text(
                        assignmentStatus,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
                Icon(MaterialSymbol(if (expanded) "chevron-up" else "chevron-down"), if (expanded) "Collapse meeting" else "Expand meeting")
            }
        }
        if (expanded && visibleSlots.isEmpty()) {
            ListItem(headlineContent = { Text("No assignments") })
        }
        if (expanded) visibleSlots.forEachIndexed { index, slot ->
            val action = if (canEdit(slot.department) && !slot.locked) {
                if (slot.isAssigned()) "Change" else "Assign"
            } else null
            AssignmentListRow(
                slot = slot,
                showLeadingIcon = false,
                onClick = action?.let { { onAssign(meeting, slot) } },
                trailing = when {
                    slot.locked -> ({ Icon(MaterialSymbol("lock-keyhole"), "Protected") })
                    action != null -> ({ Text(action, color = MaterialTheme.colorScheme.primary) })
                    else -> null
                }
            )
            if (index < visibleSlots.lastIndex) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
    }
}

@Composable
private fun MeetingSummaryRow(
    meeting: Meeting,
    highlighted: Boolean,
    onClick: (() -> Unit)? = null,
    supportingText: String,
    trailing: (@Composable () -> Unit)? = null
) {
    ListItem(
        headlineContent = { Text("${meetingTitle(meeting)}, ${friendlyDate(meeting.date)}") },
        supportingContent = { Text(supportingText) },
        trailingContent = trailing,
        modifier = if (onClick == null) Modifier else Modifier.clickable(onClick = onClick),
        colors = ListItemDefaults.colors(
            containerColor = if (highlighted) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainer,
            headlineColor = if (highlighted) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface
        )
    )
}

@Composable
private fun AssignmentListRow(
    slot: Slot,
    onClick: (() -> Unit)? = null,
    showLeadingIcon: Boolean = true,
    trailing: (@Composable () -> Unit)? = null
) {
    ListItem(
        headlineContent = { Text(slot.label) },
        supportingContent = { Text(slot.name ?: if (slot.isAssigned()) "Assigned member" else "Unassigned") },
        leadingContent = if (showLeadingIcon) ({ Icon(MaterialSymbol(slotIcon(slot)), null) }) else null,
        trailingContent = trailing,
        modifier = if (onClick == null) Modifier else Modifier.clickable(onClick = onClick)
    )
}
