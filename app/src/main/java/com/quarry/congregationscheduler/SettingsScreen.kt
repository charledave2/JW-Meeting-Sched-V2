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
import androidx.compose.foundation.lazy.rememberLazyListState
import kotlin.math.roundToInt
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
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
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.time.format.DateTimeFormatter

@Composable
internal fun SettingsScreen(store: AppStore, scope: kotlinx.coroutines.CoroutineScope, snackbar: SnackbarHostState, appLock: AppLockController, onDelete: (ManagedUser) -> Unit, onAddAccount: () -> Unit, onBackup: () -> Unit, onRestore: () -> Unit, onChooseAutoBackupFolder: () -> Unit, onAutoBackupToggle: (Boolean) -> Unit) {
    var expanded by remember { mutableStateOf<String?>(null) }
    var name by remember(store.data.value?.settings?.name) { mutableStateOf(store.data.value?.settings?.name ?: "") }
    var thu by remember(store.data.value?.settings?.thursday) { mutableStateOf(store.data.value?.settings?.thursday ?: "18:00") }
    var sat by remember(store.data.value?.settings?.saturday) { mutableStateOf(store.data.value?.settings?.saturday ?: "15:30") }
    var sun by remember(store.data.value?.settings?.sunday) { mutableStateOf(store.data.value?.settings?.sunday ?: "07:45") }
    val admin = store.user.value?.role == "admin"
    var localConfigDialog by remember { mutableStateOf(false) }
    val canManageWorkspace = store.user.value?.role != "viewer"
    val workspaceName = store.data.value?.settings?.name ?: "Congregation"
    val workspaceMode = when {
        store.localMode -> "Local"
        store.online.value -> "Shared"
        else -> "Shared · Offline"
    }
    val workspaceSummary = "$workspaceName · $workspaceMode"
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(SchedulerSpacing.large)) {
        if (canManageWorkspace || !store.localMode) {
            SettingSection("Workspace", workspaceSummary, "building-2", expanded == "workspace", {
                expanded = if (expanded == "workspace") null else "workspace"
            }) {
                if (canManageWorkspace) {
                    OutlinedTextField(
                        name, { name = it }, label = { Text("Congregation name") },
                        modifier = Modifier.fillMaxWidth(), singleLine = true
                    )
                    Button(
                        enabled = name.isNotBlank() && name != store.data.value?.settings?.name,
                        onClick = {
                            scope.launch {
                                try {
                                    store.saveWorkspace(WorkspaceSettings(name.trim(), thu, sat, sun))
                                    snackbar.showSnackbar("Congregation name saved.")
                                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                    throw cancelled
                                } catch (failure: Exception) {
                                    snackbar.showSnackbar(failure.message ?: "Could not save the congregation name.")
                                }
                            }
                        },
                        modifier = Modifier.align(Alignment.End).padding(top = SchedulerSpacing.small)
                    ) { Text("Save name") }
                    if (admin) {
                        HorizontalDivider(Modifier.padding(vertical = SchedulerSpacing.small))
                        ListItem(
                            headlineContent = { Text("Groups, departments & meetings") },
                            trailingContent = { Icon(MaterialSymbol("chevron-right"), null) },
                            modifier = Modifier.clickable { localConfigDialog = true },
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent)
                        )
                    }
                }
                if (!store.localMode) {
                    val lastSync = syncTimeLabel(store.lastSyncedAt.value)
                    Text(
                        if (lastSync == null) "No successful sync yet" else "Last synced $lastSync",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            RowCard(icon = "building-2", title = "Workspace", subtitle = workspaceSummary)
        }
        SettingSection("Appearance", "Theme, palette and text size", "palette", expanded == "appearance", {
            expanded = if (expanded == "appearance") null else "appearance"
        }) {
            Text("Theme", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 6.dp, bottom = 4.dp))
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("system" to "Follow system", "light" to "Light", "dark" to "Dark").forEach { (mode, label) ->
                    FilterChip(
                        selected = store.themeMode.value == mode,
                        onClick = { store.setThemeMode(mode) },
                        label = { Text(label, maxLines = 1, style = MaterialTheme.typography.bodySmall) }
                    )
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 10.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .65f))
            Text("Color palette", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            androidx.compose.foundation.layout.FlowRow(
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                SchedulerPaletteOptions.forEach { option ->
                    FilterChip(
                        selected = store.colorPalette.value == option.id,
                        onClick = { store.setColorPalette(option.id) },
                        label = { Text(option.label, maxLines = 1, style = MaterialTheme.typography.bodySmall) },
                        leadingIcon = {
                            Box(Modifier.size(13.dp).clip(CircleShape).background(option.swatch))
                        }
                    )
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 10.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .65f))
            Text("App text size · ${(store.fontScale.value * 100).roundToInt()}%", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { store.setFontScale(store.fontScale.value - .05f) }, enabled = store.fontScale.value > .85f) { Text("A−", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary) }
                Slider(value = store.fontScale.value, onValueChange = store::setFontScale, valueRange = .85f..1.30f, steps = 8, modifier = Modifier.weight(1f))
                IconButton(onClick = { store.setFontScale(store.fontScale.value + .05f) }, enabled = store.fontScale.value < 1.30f) { Text("A+", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary) }
            }
        }
        SettingSection("Security", if (appLock.enabled) "App lock on" else "App lock off", "lock", expanded == "security", {
            expanded = if (expanded == "security") null else "security"
        }) {
            PreferenceRow(icon="fingerprint",title="Biometric app lock",subtitle=if(appLock.enabled) "On · Unlock when you reopen the app" else "Fingerprint / secure face or phone screen lock") {
                Switch(checked=appLock.enabled,onCheckedChange=appLock::changeEnabled,enabled=!appLock.busy,colors=appSwitchColors())
            }
        }
        if (!store.localMode) SettingSection("Notifications", "Task assignments and device settings", "notifications", expanded == "notifications", {
            expanded = if (expanded == "notifications") null else "notifications"
        }) {
            TaskNotificationSettings(store, scope, snackbar)
        }
        if (store.localMode && canManageWorkspace) SettingSection(
            "Backup", "Back up or restore this device", "database", expanded == "data",
            { expanded = if (expanded == "data") null else "data" }
        ) {
            SchedulerPairedControls(modifier = Modifier.padding(top = SchedulerSpacing.small), first = { modifier ->
                OutlinedButton(onClick = onBackup, modifier = modifier) { Text("Back up") }
            }, second = { modifier ->
                OutlinedButton(onClick = onRestore, modifier = modifier) { Text("Restore") }
            })
            val backup = store.autoBackup.value
            PreferenceRow(icon="download",title="Automatic backup",subtitle=when {
                backup.folderName != null -> backup.folderName
                else -> "Save a copy to a folder you choose"
            }) {
                Switch(checked=backup.enabled,onCheckedChange=onAutoBackupToggle,colors=appSwitchColors())
            }
            OutlinedButton(onClick=onChooseAutoBackupFolder,modifier=Modifier.fillMaxWidth()) {
                Icon(MaterialSymbol("file-down"),null,Modifier.size(17.dp)); Spacer(Modifier.width(7.dp))
                Text(if(backup.folderName==null) "Choose backup folder" else "Change backup folder")
            }
            backup.lastSaved?.let { Text("Last saved: $it",style = MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant,modifier=Modifier.padding(top=4.dp)) }
            backup.error?.let { Text("Backup issue: $it",style = MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.error,modifier=Modifier.padding(top=4.dp)) }
        }
        if (admin && !store.localMode) SettingSection("Accounts & Access", "Manage roles and permissions", "users-round", expanded=="accounts", { expanded=if(expanded=="accounts")null else "accounts" }) {
            var selectedAccount by remember { mutableStateOf<ManagedUser?>(null) }
            var passwordAccount by remember { mutableStateOf<ManagedUser?>(null) }
            var pageAccessAccount by remember { mutableStateOf<ManagedUser?>(null) }
            FilledTonalButton(onClick = onAddAccount, modifier = Modifier.align(Alignment.End)) {
                Icon(MaterialSymbol("user-plus"), null, Modifier.size(18.dp))
                Spacer(Modifier.width(SchedulerSpacing.small))
                Text("Add account")
            }
            if (store.users.value.isEmpty()) {
                if (store.accountsLoading.value) LinearProgressIndicator(Modifier.fillMaxWidth())
                else Text("No accounts found.", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 440.dp)) {
                items(store.users.value, key = { it.id }) { account ->
                    LaunchedEffect(account.id, account.avatarUpdatedAt, account.hasAvatar) {
                        try {
                            store.loadAccountPhoto(account)
                        } catch (cancelled: kotlinx.coroutines.CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            // The list displays initials if the account photo is unavailable.
                        }
                    }
                    val status = if (account.active) "" else " · Disabled"
                    ListItem(
                        headlineContent = { Text(account.displayName) },
                        supportingContent = { Text("@${account.username} · ${roleLabel(account.role)}$status") },
                        leadingContent = { Avatar(account.displayName, SchedulerSpacing.avatarSize, store.accountPhotos.value[account.id]) },
                        trailingContent = { Icon(MaterialSymbol("chevron-right"), null) },
                        modifier = Modifier.clickable { selectedAccount = account },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent)
                    )
                }
            }
            selectedAccount?.let { account ->
                SchedulerDialog(onDismissRequest={selectedAccount=null}) {
                    Card(shape=MaterialTheme.shapes.extraLarge,colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surface)) {
                        Column(Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(22.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                            Row(verticalAlignment=Alignment.CenterVertically) {
                                Avatar(account.displayName, size = 64.dp, photo = store.accountPhotos.value[account.id])
                                Spacer(Modifier.width(14.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(account.displayName,fontWeight=FontWeight.Bold,style = MaterialTheme.typography.titleLarge)
                                    Text("@${account.username} · ${roleLabel(account.role)}",color=MaterialTheme.colorScheme.onSurfaceVariant,style = MaterialTheme.typography.bodySmall)
                                }
                            }
                            HorizontalDivider(color=MaterialTheme.colorScheme.outlineVariant)
                            if (account.role != "admin") {
                                Text("Change role",style = MaterialTheme.typography.bodySmall,fontWeight=FontWeight.SemiBold,color=MaterialTheme.colorScheme.onSurfaceVariant)
                                Row(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                                    listOf("assistant" to "Editor", "viewer" to "Viewer").forEach { (role,label) ->
                                        FilterChip(selected=account.role==role,onClick={
                                            if(account.role != role) scope.launch {
                                                try { store.setRole(account,role); selectedAccount=null; snackbar.showSnackbar("Role changed to $label.") }
                                                catch(e:Exception) { snackbar.showSnackbar(e.message ?: "Could not change role.") }
                                            }
                                        },label={Text(label,style = MaterialTheme.typography.bodySmall)})
                                    }
                                }
                                OutlinedButton(onClick={pageAccessAccount=account;selectedAccount=null},modifier=Modifier.fillMaxWidth()) {
                                    Icon(MaterialSymbol("tune"),null,Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Page access")
                                }
                                OutlinedButton(onClick={passwordAccount=account;selectedAccount=null},modifier=Modifier.fillMaxWidth()) {
                                    Icon(MaterialSymbol("lock"),null,Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Reset password")
                                }
                                OutlinedButton(onClick={scope.launch {
                                    try { store.setActive(account,!account.active); selectedAccount=null; snackbar.showSnackbar(if(account.active)"Account disabled." else "Account enabled.") }
                                    catch(e:Exception) { snackbar.showSnackbar(e.message ?: "Could not update account status.") }
                                }},modifier=Modifier.fillMaxWidth()) {
                                    Icon(MaterialSymbol("block"),null,Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text(if(account.active)"Disable account" else "Enable account")
                                }
                            }
                            PersonnelNotificationActions(store, account)
                            if (account.role != "admin") {
                                HorizontalDivider()
                                TextButton(
                                    onClick = { selectedAccount = null; onDelete(account) },
                                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                                ) { Text("Delete account") }
                            }
                            TextButton(onClick={selectedAccount=null},modifier=Modifier.align(Alignment.End)){Text("Close")}
                        }
                    }
                }
            }
            pageAccessAccount?.let { account ->
                AccountPageAccessDialog(account,onDismiss={pageAccessAccount=null},onSave={pages ->
                    store.savePageAccess(account,pages)
                    snackbar.showSnackbar("Page access saved.")
                })
            }
            passwordAccount?.let { account ->
                AccountPasswordResetDialog(account,onDismiss={passwordAccount=null},onReset={password,confirm ->
                    store.resetPassword(account,password,confirm)
                    snackbar.showSnackbar("Password reset. This account must sign in again.")
                })
            }
        }
        SettingSection("About", "Version ${BuildConfig.VERSION_NAME}", "info", expanded == "about", {
            expanded = if (expanded == "about") null else "about"
        }) {
            SchedulerAbout()
        }
    }
    if (localConfigDialog && admin) LocalWorkspaceConfigDialog(
        initial = store.workspaceConfig ?: LocalWorkspaceConfig(0, emptyList(), emptyList()),
        maxGroups = if (store.localMode) 30 else 9,
        onDismiss = { localConfigDialog=false },
        onSave = { value ->
            if (store.localMode) store.saveLocalConfig(value) else store.saveCloudConfig(value)
            scope.launch { snackbar.showSnackbar("Workspace setup saved.") }
            scope.launch {
                try {
                    store.load()
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    snackbar.showSnackbar(failure.message ?: "Setup saved. Could not refresh the schedule.")
                }
            }
        }
    )
}

@Composable
private fun SchedulerAbout() {
    val context = LocalContext.current
    var showChangelog by remember { mutableStateOf(false) }
    val repository = "https://github.com/charledave2/jw-task-scheduler-android"
    val rowColors = ListItemDefaults.colors(containerColor = Color.Transparent)
    ListItem(
        headlineContent = { Text("Developer") },
        supportingContent = { Text("Charle Dave") },
        colors = rowColors
    )
    HorizontalDivider()
    ListItem(
        headlineContent = { Text("Changelog") },
        trailingContent = { Icon(MaterialSymbol("chevron-right"), null) },
        modifier = Modifier.clickable { showChangelog = true },
        colors = rowColors
    )
    HorizontalDivider()
    ListItem(
        headlineContent = { Text("GitHub repository") },
        supportingContent = { Text("charledave2/jw-task-scheduler-android") },
        trailingContent = { Icon(MaterialSymbol("chevron-right"), null) },
        modifier = Modifier.clickable {
            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(repository))) }
        },
        colors = rowColors
    )
    if (showChangelog) {
        var changelog by remember { mutableStateOf<List<String>?>(null) }
        LaunchedEffect(context) {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    context.assets.open("CHANGELOG.md").bufferedReader().use { reader ->
                        reader.readLines().filter { it.isNotBlank() && !it.startsWith("# ") }
                    }
                }.getOrDefault(emptyList())
            }
            changelog = result
        }
        SchedulerDialog(onDismissRequest = { showChangelog = false }) {
            Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Column(
                    Modifier.fillMaxWidth().heightIn(max = 620.dp).padding(SchedulerSpacing.xLarge),
                    verticalArrangement = Arrangement.spacedBy(SchedulerSpacing.medium)
                ) {
                    Text("Changelog", style = MaterialTheme.typography.headlineSmall)
                    LazyColumn(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(SchedulerSpacing.small)) {
                        val notes = changelog
                        if (notes == null) item { SchedulerProgressIndicator(label = "Loading changelog") }
                        else if (notes.isEmpty()) item { Text("Changelog unavailable.", style = MaterialTheme.typography.bodyMedium) }
                        items(notes.orEmpty()) { line ->
                            if (line.startsWith("## ")) {
                                Text(line.removePrefix("## "), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = SchedulerSpacing.small))
                            } else {
                                Text(if (line.startsWith("- ")) "• ${line.removePrefix("- ")}" else line, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                    TextButton(
                        onClick = { showChangelog = false },
                        modifier = Modifier.align(Alignment.End)
                    ) { Text("Close") }
                }
            }
        }
    }
}

private enum class WorkspaceEditorSection(val label: String) {
    Groups("Groups"), Departments("Departments"), Meetings("Meetings")
}

@Composable
private fun LocalWorkspaceConfigDialog(
    initial: LocalWorkspaceConfig,
    maxGroups: Int,
    onDismiss: () -> Unit,
    onSave: suspend (LocalWorkspaceConfig) -> Unit
) {
    var groupCount by remember { mutableIntStateOf(initial.groupCount) }
    var departments by remember { mutableStateOf(initial.departments) }
    var meetings by remember { mutableStateOf(initial.meetings) }
    var section by remember { mutableStateOf(WorkspaceEditorSection.Groups) }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var newDepartment by remember { mutableStateOf("") }
    var newMeeting by remember { mutableStateOf("") }
    var newMeetingDay by remember { mutableIntStateOf(0) }
    var newMeetingTime by remember { mutableStateOf("") }
    val groupsScroll = rememberLazyListState()
    val departmentsScroll = rememberLazyListState()
    val meetingsScroll = rememberLazyListState()
    val scope = rememberCoroutineScope()

    fun updateDepartment(value: LocalDepartment) {
        departments = departments.map { if (it.id == value.id) value else it }
    }
    fun updateMeeting(value: LocalMeetingRule) {
        meetings = meetings.map { if (it.id == value.id) value else it }
    }

    SchedulerDialog(onDismissRequest = { if (!saving) onDismiss() }) {
        Surface(
            Modifier.fillMaxWidth().heightIn(max = 720.dp),
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerLow
        ) {
            Column {
                Text(
                    "Workspace setup",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(horizontal = SchedulerSpacing.xLarge, vertical = SchedulerSpacing.large)
                )
                ScrollableTabRow(
                    selectedTabIndex = section.ordinal,
                    edgePadding = SchedulerSpacing.small,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                ) {
                    WorkspaceEditorSection.entries.forEach { tab ->
                        Tab(selected = tab == section, enabled = !saving, onClick = { section = tab }, text = { Text(tab.label) })
                    }
                }
                val scroll = when (section) {
                    WorkspaceEditorSection.Groups -> groupsScroll
                    WorkspaceEditorSection.Departments -> departmentsScroll
                    WorkspaceEditorSection.Meetings -> meetingsScroll
                }
                LazyColumn(
                    Modifier.weight(1f, fill = false),
                    state = scroll,
                    contentPadding = PaddingValues(SchedulerSpacing.large),
                    verticalArrangement = Arrangement.spacedBy(SchedulerSpacing.medium)
                ) {
                    when (section) {
                        WorkspaceEditorSection.Groups -> {
                            item {
                                Column(verticalArrangement = Arrangement.spacedBy(SchedulerSpacing.medium)) {
                                    ListItem(
                                        headlineContent = { Text("Number of groups") },
                                        supportingContent = { Text("Used for personnel and meeting eligibility") },
                                        colors = ListItemDefaults.colors(containerColor = Color.Transparent)
                                    )
                                    Row(
                                        Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(SchedulerSpacing.medium, Alignment.CenterHorizontally),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        OutlinedIconButton(
                                            enabled = !saving && groupCount > 0,
                                            onClick = { groupCount-- },
                                            modifier = Modifier.semantics { contentDescription = "Remove one group" }
                                        ) { Text("−", style = MaterialTheme.typography.titleLarge) }
                                        Text(groupCount.toString(), style = MaterialTheme.typography.headlineSmall)
                                        OutlinedIconButton(
                                            enabled = !saving && groupCount < maxGroups,
                                            onClick = { groupCount++ }
                                        ) { Icon(MaterialSymbol("add"), "Add one group") }
                                    }
                                    if (groupCount < initial.groupCount) Text(
                                        "Groups above $groupCount will be removed from meeting eligibility when you save.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                        WorkspaceEditorSection.Departments -> {
                            items(departments, key = { it.id }) { dept ->
                                OutlinedCard {
                                    Column(
                                        Modifier.fillMaxWidth().padding(SchedulerSpacing.large),
                                        verticalArrangement = Arrangement.spacedBy(SchedulerSpacing.small)
                                    ) {
                                        WorkspaceEntryField("Department", dept.label, dept.active, saving,
                                            onChange = { updateDepartment(dept.copy(label = it)) },
                                            onToggle = { updateDepartment(dept.copy(active = !dept.active)) },
                                            onRemove = { departments = departments.filterNot { it.id == dept.id } })
                                        dept.roles.forEach { role ->
                                            key(role.id) {
                                                WorkspaceEntryField("Assignment role", role.label, role.active, saving,
                                                    onChange = { text -> updateDepartment(dept.copy(roles = dept.roles.map { if (it.id == role.id) it.copy(label = text) else it })) },
                                                    onToggle = { updateDepartment(dept.copy(roles = dept.roles.map { if (it.id == role.id) it.copy(active = !it.active) else it })) },
                                                    onRemove = { updateDepartment(dept.copy(roles = dept.roles.filterNot { it.id == role.id })) })
                                            }
                                        }
                                        TextButton(enabled = !saving, onClick = {
                                            updateDepartment(dept.copy(roles = dept.roles + LocalAssignmentRole("role_${java.util.UUID.randomUUID()}", "")))
                                        }) { Text("Add role") }
                                    }
                                }
                            }
                            item {
                                Column(verticalArrangement = Arrangement.spacedBy(SchedulerSpacing.medium)) {
                                    OutlinedTextField(
                                        newDepartment, { newDepartment = it }, enabled = !saving,
                                        label = { Text("New department") }, singleLine = true, modifier = Modifier.fillMaxWidth()
                                    )
                                    FilledTonalButton(enabled = !saving && newDepartment.isNotBlank(), onClick = {
                                        departments = departments + LocalDepartment("dept_${java.util.UUID.randomUUID()}", newDepartment.trim(), emptyList())
                                        newDepartment = ""
                                    }) { Text("Add department") }
                                }
                            }
                        }
                        WorkspaceEditorSection.Meetings -> {
                            items(meetings, key = { it.id }) { meeting ->
                                OutlinedCard {
                                    Column(
                                        Modifier.fillMaxWidth().padding(SchedulerSpacing.large),
                                        verticalArrangement = Arrangement.spacedBy(SchedulerSpacing.small)
                                    ) {
                                        WorkspaceEntryField("Meeting name", meeting.label, meeting.active, saving,
                                            onChange = { updateMeeting(meeting.copy(label = it)) },
                                            onToggle = { updateMeeting(meeting.copy(active = !meeting.active)) },
                                            onRemove = { meetings = meetings.filterNot { it.id == meeting.id } })
                                        FlowRow(horizontalArrangement = Arrangement.spacedBy(SchedulerSpacing.small)) {
                                            WorkspaceDayPicker(meeting.dayOfWeek, !saving) { updateMeeting(meeting.copy(dayOfWeek = it)) }
                                            WorkspaceTimePicker(meeting.time, !saving) { updateMeeting(meeting.copy(time = it)) }
                                        }
                                        if (groupCount > 0) {
                                            Text("Eligible groups", style = MaterialTheme.typography.titleSmall)
                                            FlowRow(horizontalArrangement = Arrangement.spacedBy(SchedulerSpacing.small)) {
                                                (1..groupCount).forEach { group ->
                                                    val selected = group in meeting.eligibleGroups
                                                    FilterChip(
                                                        selected = selected,
                                                        enabled = !saving,
                                                        onClick = {
                                                            val groups = if (selected) meeting.eligibleGroups - group else meeting.eligibleGroups + group
                                                            updateMeeting(meeting.copy(eligibleGroups = groups))
                                                        },
                                                        label = { Text("Group $group") }
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            item {
                                Column(verticalArrangement = Arrangement.spacedBy(SchedulerSpacing.medium)) {
                                    OutlinedTextField(
                                        newMeeting, { newMeeting = it }, enabled = !saving,
                                        label = { Text("New meeting name") }, singleLine = true, modifier = Modifier.fillMaxWidth()
                                    )
                                    FlowRow(horizontalArrangement = Arrangement.spacedBy(SchedulerSpacing.small)) {
                                        WorkspaceDayPicker(newMeetingDay, !saving) { newMeetingDay = it }
                                        WorkspaceTimePicker(newMeetingTime, !saving) { newMeetingTime = it }
                                    }
                                    FilledTonalButton(
                                        enabled = !saving && newMeeting.isNotBlank() && newMeetingDay in 1..7 && newMeetingTime.isNotBlank(),
                                        onClick = {
                                            meetings = meetings + LocalMeetingRule(
                                                "meeting_${java.util.UUID.randomUUID()}", newMeeting.trim(),
                                                newMeetingDay, newMeetingTime, (1..groupCount).toSet()
                                            )
                                            newMeeting = ""
                                            newMeetingDay = 0
                                            newMeetingTime = ""
                                        }
                                    ) { Text("Add meeting") }
                                    if (newMeeting.isNotBlank() || newMeetingDay != 0 || newMeetingTime.isNotBlank()) {
                                        TextButton(enabled = !saving, onClick = {
                                            newMeeting = ""
                                            newMeetingDay = 0
                                            newMeetingTime = ""
                                        }) { Text("Clear new meeting") }
                                    }
                                }
                            }
                        }
                    }
                }
                HorizontalDivider()
                error?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(horizontal = SchedulerSpacing.large, vertical = SchedulerSpacing.small))
                }
                SchedulerDialogActions(Modifier.padding(SchedulerSpacing.medium)) {
                    TextButton(enabled = !saving, onClick = onDismiss) { Text("Cancel") }
                    Button(enabled = !saving, onClick = {
                        val cleanDepartments = departments.map { dept ->
                            dept.copy(label = dept.label.trim(), roles = dept.roles.map { it.copy(label = it.label.trim()) })
                        }
                        val cleanMeetings = meetings.map { meeting ->
                            meeting.copy(label = meeting.label.trim(), eligibleGroups = meeting.eligibleGroups.filter { it in 1..groupCount }.toSet())
                        }
                        val invalidDepartment = cleanDepartments.any { it.label.isBlank() || it.roles.any { role -> role.label.isBlank() } }
                        val invalidMeeting = cleanMeetings.any { it.label.isBlank() || (groupCount > 0 && it.eligibleGroups.isEmpty()) }
                        when {
                            newDepartment.isNotBlank() -> {
                                section = WorkspaceEditorSection.Departments
                                error = "Add the new department or clear its name before saving."
                            }
                            newMeeting.isNotBlank() || newMeetingDay != 0 || newMeetingTime.isNotBlank() -> {
                                section = WorkspaceEditorSection.Meetings
                                error = "Add the new meeting or clear its details before saving."
                            }
                            invalidDepartment -> {
                                section = WorkspaceEditorSection.Departments
                                error = "Enter a name for each department and role."
                            }
                            invalidMeeting -> {
                                section = WorkspaceEditorSection.Meetings
                                error = "Enter a name and select eligible groups for each meeting."
                            }
                            else -> {
                                saving = true
                                error = null
                                scope.launch {
                                    try {
                                        onSave(LocalWorkspaceConfig(groupCount, cleanDepartments, cleanMeetings))
                                        onDismiss()
                                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                        throw cancelled
                                    } catch (failure: Exception) {
                                        error = failure.message ?: "Could not save workspace setup."
                                    } finally {
                                        saving = false
                                    }
                                }
                            }
                        }
                    }) {
                        if (saving) SchedulerProgressIndicator(size = 18.dp, label = "Saving workspace setup")
                        else Text("Save setup")
                    }
                }
            }
        }
    }
}

@Composable
private fun WorkspaceEntryField(
    label: String, value: String, active: Boolean, saving: Boolean,
    onChange: (String) -> Unit, onToggle: () -> Unit, onRemove: () -> Unit
) {
    var menuOpen by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value, onChange, enabled = !saving, modifier = Modifier.weight(1f),
            singleLine = true, label = { Text(label) },
            supportingText = if (active) null else ({ Text("Archived") })
        )
        Box {
            IconButton(enabled = !saving, onClick = { menuOpen = true }) {
                Icon(MaterialSymbol("more_horiz"), "$label options")
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(text = { Text(if (active) "Archive" else "Restore") }, onClick = {
                    menuOpen = false
                    onToggle()
                })
                DropdownMenuItem(text = { Text("Remove", color = MaterialTheme.colorScheme.error) }, onClick = {
                    menuOpen = false
                    onRemove()
                })
            }
        }
    }
}

@Composable
private fun WorkspaceDayPicker(day: Int, enabled: Boolean, onChange: (Int) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(enabled = enabled, onClick = { expanded = true }) {
            Text(if (day in 1..7) dayName(day) else "Choose day")
            Icon(MaterialSymbol("chevron-down"), null, Modifier.size(18.dp))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            (1..7).forEach { option ->
                DropdownMenuItem(text = { Text(dayName(option)) }, onClick = { expanded = false; onChange(option) })
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WorkspaceTimePicker(value: String, enabled: Boolean, onChange: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    OutlinedButton(enabled = enabled, onClick = { open = true }) {
        Text(if (value.isBlank()) "Choose time" else prettyTime(value))
    }
    if (open) {
        val parsed = remember(value) { runCatching { LocalTime.parse(value) }.getOrDefault(LocalTime.of(9, 0)) }
        val time = rememberTimePickerState(initialHour = parsed.hour, initialMinute = parsed.minute)
        SchedulerDialog(onDismissRequest = { open = false }) {
            Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Column(
                    Modifier.verticalScroll(rememberScrollState()).padding(SchedulerSpacing.large),
                    verticalArrangement = Arrangement.spacedBy(SchedulerSpacing.large)
                ) {
                    Text("Meeting time", style = MaterialTheme.typography.titleLarge)
                    androidx.compose.material3.TimeInput(state = time)
                    SchedulerDialogActions {
                        TextButton(onClick = { open = false }) { Text("Cancel") }
                        Button(onClick = {
                            onChange(LocalTime.of(time.hour, time.minute).format(DateTimeFormatter.ofPattern("HH:mm")))
                            open = false
                        }) { Text("Set time") }
                    }
                }
            }
        }
    }
}

private fun dayName(day: Int): String = when(day) { 1->"Monday";2->"Tuesday";3->"Wednesday";4->"Thursday";5->"Friday";6->"Saturday";7->"Sunday";else->"Day" }

@Composable
private fun SettingSection(title: String, subtitle: String, icon: String, open: Boolean, onClick: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth().padding(bottom = SchedulerSpacing.small)
    ) {
        Column {
            ListItem(
                headlineContent = { Text(title) },
                supportingContent = { Text(subtitle) },
                leadingContent = { Icon(MaterialSymbol(icon), null) },
                trailingContent = { Icon(MaterialSymbol(if (open) "chevron-down" else "chevron-right"), null) },
                modifier = Modifier.clickable(onClickLabel = if (open) "Collapse" else "Expand", onClick = onClick),
                colors = ListItemDefaults.colors(containerColor = Color.Transparent)
            )
            if (open) Column(
                Modifier.padding(horizontal = SchedulerSpacing.large).padding(bottom = SchedulerSpacing.large),
                content = content
            )
        }
    }
}

