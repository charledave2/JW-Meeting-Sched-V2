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
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter

@Composable
internal fun PeopleScreen(store: AppStore) {
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val historyReviews = store.allTaskReviews.value ?: store.taskReviews.value
    val currentData = store.data.value.takeIf { store.dataMonth.value == store.month.value }
    val people = currentData?.people.orEmpty()
    LaunchedEffect(store.month.value) { if (store.dataMonth.value != store.month.value) runCatching { store.load() } }
    val admin = store.user.value?.role == "admin"
    var query by remember { mutableStateOf("") }; var filter by remember { mutableStateOf("All statuses") }
    var editorOpen by remember { mutableStateOf(false) }; var editingPerson by remember { mutableStateOf<Person?>(null) }
    val shown = remember(people, query, filter) {
        people.filter { it.name.contains(query, true) && (filter == "All statuses" || if (filter == "Active") it.status == "active" else it.status != "active") }
    }
    Column(
        Modifier.fillMaxSize().padding(horizontal = SchedulerSpacing.large),
        verticalArrangement = Arrangement.spacedBy(SchedulerSpacing.small)
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(top = SchedulerSpacing.medium)) {
            val stack = maxWidth < 320.dp || LocalDensity.current.fontScale > 1.2f
            val summary: @Composable () -> Unit = {
                val filtered = query.isNotBlank() || filter != "All statuses"
                Text(if (filtered) "${shown.size} of ${people.size} personnel" else "${people.size} personnel", style = MaterialTheme.typography.titleMedium)
                Text(workspaceGroupSummary(store.workspaceConfig?.groupCount), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            val add: @Composable () -> Unit = {
                if (admin) FilledTonalButton(onClick = { editingPerson = null; editorOpen = true }) {
                    Icon(MaterialSymbol("user-plus"), null, Modifier.size(18.dp))
                    Spacer(Modifier.width(SchedulerSpacing.small))
                    Text("Add person")
                }
            }
            if (stack) Column {
                summary()
                Box(Modifier.align(Alignment.End)) { add() }
            } else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(SchedulerSpacing.small)) {
                Column(Modifier.weight(1f)) { summary() }
                add()
            }
        }
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            label = { Text("Search people") },
            leadingIcon = { Icon(MaterialSymbol("search"), null) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(SchedulerSpacing.small)
        ) {
            listOf("All statuses", "Active", "Inactive / unavailable").forEach { label ->
                FilterChip(
                    selected = filter == label,
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        filter = label
                    },
                    label = { Text(label) }
                )
            }
        }
        when {
            currentData == null && store.loading.value -> Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) { LoadingStatePanel("Loading directory", "Getting personnel and group information.") }
            currentData == null -> Box(Modifier.weight(1f).fillMaxWidth().padding(SchedulerSpacing.xLarge), contentAlignment = Alignment.Center) { StatePanel("cloud-off", "Directory unavailable", store.error.value ?: "Check your connection and try again.", isError = true, actionLabel = "Try again", onAction = { scope.launch { runCatching { store.load() } } }) }
            shown.isEmpty() -> Box(Modifier.weight(1f).fillMaxWidth().padding(SchedulerSpacing.xLarge), contentAlignment = Alignment.Center) { StatePanel(if (people.isEmpty()) "groups" else "search", if (people.isEmpty()) "No personnel yet" else "No matching people", if (people.isEmpty()) "Add congregation members to make them available for scheduling." else "Try another name or status filter.", actionLabel = if (query.isNotBlank() || filter != "All statuses") "Clear filters" else null, onAction = { query = ""; filter = "All statuses" }) }
            else -> LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(SchedulerSpacing.xSmall), contentPadding = PaddingValues(bottom = SchedulerSpacing.large)) {
                items(shown, key = { it.id }) { person ->
                    LaunchedEffect(person.id, person.avatarUpdatedAt) { store.loadPersonPhoto(person) }
                    val status = person.status.replaceFirstChar(Char::uppercase)
                    val details = listOfNotNull(
                        "Group ${person.group}",
                        status,
                        "Thursday exempt".takeIf { person.noThursday },
                        person.eligibleSummary(store.workspaceConfig).takeIf { it.isNotBlank() }
                    ).joinToString(" · ")
                    RowCard(
                        title = person.name,
                        subtitle = details,
                        photoName = person.name,
                        photo = store.personPhotos.value[person.id],
                        onClick = if (admin) ({ editingPerson = person; editorOpen = true }) else null
                    )
                }
            }
        }
    }
    if (editorOpen && admin) {
        LaunchedEffect(editingPerson?.id) {
            if (editingPerson != null) {
                try { store.loadAllTaskReviews() }
                catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                catch (_: Exception) { /* Keep showing the month already loaded. */ }
            }
        }
        val personId = editingPerson?.id
        var personHistory by remember { mutableStateOf(emptyList<TaskReview>()) }
        LaunchedEffect(personId, historyReviews) {
            val result = if (personId == null) emptyList() else withContext(Dispatchers.Default) {
                historyReviews.filter { it.belongsToPersonHistory(personId) }.sortedByDescending { it.date }
            }
            personHistory = result
        }
        PersonEditorDialog(
            localConfig = store.workspaceConfig,
            person = editingPerson,
            photo = editingPerson?.let { store.personPhotos.value[it.id] },
            completedTasks = personHistory,
            completedMonth = store.month.value,
            onDismiss = { editorOpen = false },
            onSave = { person -> store.savePerson(person) },
            onDelete = { id -> store.deletePerson(id) },
            onPhotoSelected = { id, uri -> store.savePersonPhoto(id, uri) },
            onRemovePhoto = { id -> store.removePersonPhoto(id) }
        )
    }
}

@Composable
internal fun PersonEditorDialog(localConfig: LocalWorkspaceConfig?, person: Person?, photo: ImageBitmap?, completedTasks: List<TaskReview>, completedMonth: YearMonth, onDismiss: () -> Unit, onSave: suspend (Person) -> Unit, onDelete: suspend (String) -> Unit, onPhotoSelected: suspend (String, Uri) -> Unit, onRemovePhoto: suspend (String) -> Unit) {
    val isNew = person == null
    var name by remember(person?.id) { mutableStateOf(person?.name ?: "") }
    val groupCount = (localConfig?.groupCount ?: 0).coerceAtLeast(0)
    var group by remember(person?.id, localConfig?.groupCount) { mutableIntStateOf(person?.group ?: 1) }
    var customDepartments by remember(person?.id, localConfig) { mutableStateOf(person?.customDepartmentIds ?: emptySet()) }
    var status by remember(person?.id) { mutableStateOf(person?.status ?: "active") }
    var noThursday by remember(person?.id) { mutableStateOf(person?.noThursday ?: false) }
    var mic by remember(person?.id) { mutableStateOf(person?.mic ?: false) }
    var audio by remember(person?.id) { mutableStateOf(person?.audio ?: false) }
    var video by remember(person?.id) { mutableStateOf(person?.video ?: false) }
    var platform by remember(person?.id) { mutableStateOf(person?.platform ?: false) }
    var groupPickerOpen by remember(person?.id) { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }; var error by remember { mutableStateOf<String?>(null) }; var confirmDelete by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var photoBusy by remember { mutableStateOf(false) }
    var photoError by remember { mutableStateOf<String?>(null) }
    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null && person != null) scope.launch { photoBusy = true; try { onPhotoSelected(person.id, uri); photoError = null } catch (e: Exception) { photoError = e.message ?: "Could not upload photo." } finally { photoBusy = false } }
    }
    val scrollWholeForm = LocalConfiguration.current.screenHeightDp < 420 || LocalDensity.current.fontScale > 1.3f
    val formScroll = rememberScrollState()
    val fieldsScroll = rememberScrollState()
    SchedulerDialog(onDismissRequest = { if (!saving) onDismiss() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxWidth().heightIn(max = 680.dp), shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Column(if (scrollWholeForm) Modifier.verticalScroll(formScroll) else Modifier) {
                Text(
                    if (isNew) "Add person" else "Personnel profile",
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.padding(horizontal = SchedulerSpacing.xxLarge, vertical = SchedulerSpacing.large)
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Column((if (scrollWholeForm) Modifier else Modifier.weight(1f, fill = false).verticalScroll(fieldsScroll)).fillMaxWidth().padding(horizontal = SchedulerSpacing.xxLarge, vertical = SchedulerSpacing.large), verticalArrangement = Arrangement.spacedBy(SchedulerSpacing.large)) {
                    if (!isNew) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Avatar(name, SchedulerSpacing.rowMinimumHeight, photo)
                            Column(Modifier.weight(1f).padding(start = SchedulerSpacing.medium)) {
                                Text("Profile photo", style = MaterialTheme.typography.titleSmall)
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(SchedulerSpacing.xSmall), verticalArrangement = Arrangement.spacedBy(SchedulerSpacing.xSmall)) {
                                    TextButton(onClick = { photoPicker.launch("image/*") }, enabled = !photoBusy) { Text(if (photo == null) "Add photo" else "Change photo") }
                                    if (photo != null) TextButton(colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error), onClick = { scope.launch { photoBusy = true; try { person?.let { onRemovePhoto(it.id) }; photoError = null } catch (e: Exception) { photoError = e.message ?: "Could not remove photo." } finally { photoBusy = false } } }, enabled = !photoBusy) { Text("Remove") }
                                }
                            }
                            if (photoBusy) SchedulerProgressIndicator(size = SchedulerSpacing.iconSize, label = "Updating profile photo")
                        }
                        photoError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                        OutlinedCard {
                            ListItem(
                                headlineContent = { Text("Task history") },
                                supportingContent = { Text(if (completedTasks.isEmpty()) "No reviewed tasks yet" else "All reviewed assignments") },
                                trailingContent = { Text(completedTasks.size.toString(), style = MaterialTheme.typography.titleMedium) },
                                colors = ListItemDefaults.colors(containerColor = Color.Transparent)
                            )
                            completedTasks.take(4).forEach { task ->
                                HorizontalDivider(Modifier.padding(horizontal = SchedulerSpacing.large))
                                ListItem(
                                    headlineContent = { Text(taskSlotLabel(task.slotKey)) },
                                    supportingContent = { Text("${task.displayStatusFor(person?.id.orEmpty())} · ${friendlyDate(task.date)}") },
                                    colors = ListItemDefaults.colors(containerColor = Color.Transparent)
                                )
                            }
                            if (completedTasks.size > 4) {
                                Text(
                                    "+${completedTasks.size - 4} more history items",
                                    style = MaterialTheme.typography.labelMedium,
                                    modifier = Modifier.padding(SchedulerSpacing.large)
                                )
                            }
                        }
                    }
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it; error = null },
                        label = { Text("Full name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        isError = error != null && name.trim().length < 2
                    )
                    Surface(
                        onClick = { groupPickerOpen = true },
                        enabled = groupCount > 0,
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surfaceContainer
                    ) {
                        ListItem(
                            headlineContent = { Text(if (groupCount == 0) "Groups not configured" else "Group $group") },
                            supportingContent = {
                                Text(if (groupCount == 0) "Configure groups in Workspace settings first." else groupAvailability(group, noThursday, localConfig))
                            },
                            trailingContent = if (groupCount > 0) ({ Icon(MaterialSymbol("chevron-right"), null) }) else null,
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent)
                        )
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(SchedulerSpacing.xSmall)) {
                        Text("Departments & roles", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (localConfig != null) {
                            localConfig.departments.filter { it.active }.forEach { dept ->
                                val checked = when (dept.id) { "mic" -> mic; "av" -> audio || video; "attendant" -> platform; else -> dept.id in customDepartments }
                                PersonRoleToggle(dept.label, checked) { enabled ->
                                    when (dept.id) { "mic" -> mic = enabled; "av" -> { audio = enabled; video = enabled }; "attendant" -> platform = enabled; else -> customDepartments = if (enabled) customDepartments + dept.id else customDepartments - dept.id }
                                }
                            }
                        } else {
                            PersonRoleToggle("Mic Men", mic) { mic = it }
                            PersonRoleToggle("Audio Operator", audio) { audio = it }
                            PersonRoleToggle("Video Operator", video) { video = it }
                            PersonRoleToggle("Platform", platform) { platform = it }
                        }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(SchedulerSpacing.xSmall)) {
                        Text("Status", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(SchedulerSpacing.small)) {
                            listOf("active" to "Active", "inactive" to "Inactive", "unavailable" to "Unavailable").forEach { (key, label) -> FilterChip(selected = status == key, onClick = { status = key }, label = { Text(label) }) }
                        }
                    }
                    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer) {
                        ListItem(
                            headlineContent = { Text("Exempt from Thursday assignments") },
                            supportingContent = { Text("Applies to all departments") },
                            trailingContent = { Switch(checked = noThursday, onCheckedChange = null) },
                            modifier = Modifier.toggleable(value = noThursday, role = Role.Switch, onValueChange = { noThursday = it }),
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent)
                        )
                    }
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                    if (!isNew) {
                        HorizontalDivider()
                        TextButton(
                            onClick = { confirmDelete = true }, enabled = !saving,
                            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                        ) { Text("Delete person") }
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                SchedulerDialogActions(Modifier.padding(horizontal = SchedulerSpacing.large, vertical = SchedulerSpacing.small)) {
                    TextButton(onClick = onDismiss, enabled = !saving) { Text("Cancel") }
                    Button(onClick = {
                        val updated = Person(person?.id ?: "", name.trim(), group, status, noThursday, mic, audio, video, platform,
                            person?.gate ?: false, person?.remarks.orEmpty(), person?.allowDuplicate ?: false, person?.ignoreMeetingConflict ?: false,
                            person?.neverAutoAssign ?: false, person?.assignmentPriority ?: "normal", person?.avatarUpdatedAt, customDepartments)
                        when {
                            groupCount == 0 -> error = "Set up at least one group in Workspace settings before adding personnel."
                            group !in workspaceGroupNumbers(groupCount) -> error = "Choose a group from the current Workspace setup."
                            name.trim().length < 2 -> error = "Enter a name with at least 2 characters."
                            !mic && !audio && !video && !platform && customDepartments.isEmpty() -> error = "Select at least one department role."
                            else -> { saving = true; error = null; scope.launch { try { onSave(updated); onDismiss() } catch (e: Exception) { error = e.message ?: "Could not save person." } finally { saving = false } } }
                        }
                    }, enabled = !saving) {
                        if (saving) SchedulerProgressIndicator(size = SchedulerSpacing.iconSize, label = "Saving person") else Text(if (isNew) "Add person" else "Save changes")
                    }
                }
            }
        }
    }
    if (groupPickerOpen && groupCount > 0) GroupPickerDialog(selected = group, groupCount = groupCount, onDismiss = { groupPickerOpen = false }, onSelect = { group = it; groupPickerOpen = false })
    if (confirmDelete && person != null) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text("Delete ${person.name}?") },
        text = { Text("This removes the person from the directory. Existing assignments for this person will become unassigned.") },
        confirmButton = { TextButton(onClick = { saving = true; scope.launch { try { onDelete(person.id); confirmDelete = false; onDismiss() } catch (e: Exception) { error = e.message ?: "Could not delete person."; confirmDelete = false } finally { saving = false } } }) { Text("Delete", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } }
    )
}

@Composable
private fun GroupPickerDialog(selected: Int, groupCount: Int, onDismiss: () -> Unit, onSelect: (Int) -> Unit) {
    SchedulerDialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier.fillMaxWidth().heightIn(max = 560.dp),
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerHigh
        ) {
            Column {
                Text(
                    "Choose a group",
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.padding(SchedulerSpacing.xxLarge)
                )
                LazyColumn(Modifier.weight(1f, fill = false).selectableGroup()) {
                    items(workspaceGroupNumbers(groupCount).toList(), key = { it }) { number ->
                        SchedulerChoiceRow("Group $number", number == selected, onClick = { onSelect(number) })
                    }
                }
                SchedulerDialogActions(Modifier.padding(horizontal = SchedulerSpacing.large, vertical = SchedulerSpacing.small)) {
                    TextButton(onClick = onDismiss) { Text("Cancel") }
                }
            }
        }
    }
}

private fun groupAvailability(group: Int, noThursday: Boolean, config: LocalWorkspaceConfig?): String {
    val labels=config?.meetings.orEmpty().filter { it.active && group in it.eligibleGroups && !(noThursday && it.dayOfWeek==4) }.map { it.label }.distinct()
    return if(labels.isEmpty()) "No eligible meeting days" else labels.joinToString(" · ")
}

@Composable
internal fun PersonRoleToggle(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    ListItem(
        headlineContent = { Text(label) },
        leadingContent = { Checkbox(checked = checked, onCheckedChange = null) },
        modifier = Modifier.fillMaxWidth().toggleable(value = checked, role = Role.Checkbox, onValueChange = onChange),
        colors = ListItemDefaults.colors(containerColor = Color.Transparent)
    )
}

@Composable
internal fun SchedulerChoiceRow(
    label: String,
    selected: Boolean,
    supportingContent: @Composable (() -> Unit)? = null,
    leadingContent: @Composable (() -> Unit)? = null,
    onClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    ListItem(
        headlineContent = { Text(label) },
        supportingContent = supportingContent,
        leadingContent = leadingContent,
        trailingContent = { RadioButton(selected = selected, onClick = null) },
        modifier = Modifier.fillMaxWidth().selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
        colors = ListItemDefaults.colors(
            containerColor = if (selected) colors.secondaryContainer else Color.Transparent,
            headlineColor = if (selected) colors.onSecondaryContainer else colors.onSurface,
            supportingColor = if (selected) colors.onSecondaryContainer else colors.onSurfaceVariant
        )
    )
}
