@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.quarry.congregationscheduler

import android.content.Intent
import android.content.ClipData
import androidx.core.content.FileProvider
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Canvas
import android.graphics.Paint
import android.net.Uri
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.ui.platform.testTag
import androidx.core.content.res.ResourcesCompat
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.animation.AnimatedContent
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.twotone.*
import androidx.compose.material.icons.twotone.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.runtime.*
import androidx.compose.runtime.SideEffect
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import kotlin.math.roundToInt
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import java.io.ByteArrayOutputStream
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.time.format.DateTimeFormatter


class MainActivity : AppCompatActivity() {
    internal val taskNotification = mutableStateOf<TaskNotificationTarget?>(null)
    private lateinit var appLock: AppLockController
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        taskNotification.value = TaskPush.target(intent)
        appLock = AppLockController(this)
        setContent { AppSecurityShell(this, appLock) }
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Keep the original launch intent and its lifecycle metadata.
        taskNotification.value = TaskPush.target(intent)
    }
    override fun onStop() { appLock.onBackground(); super.onStop() }
    override fun onDestroy() { appLock.dispose(); super.onDestroy() }
}

internal const val WORKSPACE_CACHE_MS = 60_000L

internal data class TimedWorkspaceValue<T>(val value: T, val savedAt: Long = android.os.SystemClock.elapsedRealtime()) {
    fun isFresh() = android.os.SystemClock.elapsedRealtime() - savedAt < WORKSPACE_CACHE_MS
}

internal data class SchedulePosterKey(
    val congregation: String,
    val meetings: List<Meeting>,
    val period: String,
    val departments: List<Pair<String, String>>
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SchedulerApp(appLock: AppLockController) {
    val context = LocalContext.current
    val store = remember { AppStore(context) }
    val scope = rememberCoroutineScope()
    val user by store.user
    val signedIn = user
    val workspaceMode by store.mode
    val page by store.page
    val loading by store.loading
    val error by store.error
    var assignmentTarget by remember { mutableStateOf<Triple<Meeting, Slot, ScheduleData>?>(null) }
    var confirmDelete by remember { mutableStateOf<ManagedUser?>(null) }
    var profileDialog by remember { mutableStateOf(false) }
    var createAccountDialog by remember { mutableStateOf(false) }
    var snack by remember { mutableStateOf<String?>(null) }
    val snackbar = remember { SnackbarHostState() }
    var showSplash by remember { mutableStateOf(true) }
    val backupWriter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) scope.launch { runCatching { val content = store.exportLocalBackup(); withContext(Dispatchers.IO) { context.contentResolver.openOutputStream(uri)?.bufferedWriter()?.use { it.write(content) } ?: error("Could not write backup file.") } }.onSuccess { snackbar.showSnackbar("Backup saved.") }.onFailure { snackbar.showSnackbar(it.message ?: "Could not save backup.") } }
    }
    val backupReader = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch { runCatching { withContext(Dispatchers.IO) { context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: error("Could not read backup file.") } }.onSuccess { content -> runCatching { store.importLocalBackup(content); store.load() }.onSuccess { snackbar.showSnackbar("Backup restored.") }.onFailure { snackbar.showSnackbar(it.message ?: "Could not restore backup.") } }.onFailure { snackbar.showSnackbar(it.message ?: "Could not read backup.") } }
    }
    val autoBackupFolderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) scope.launch {
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                store.configureAutoBackupFolder(uri)
            }.onSuccess { folder -> snackbar.showSnackbar("Automatic backup enabled · $folder · .bcdv") }
                .onFailure { snackbar.showSnackbar(it.message ?: "Could not enable automatic backup.") }
        }
    }
    val installPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (AppUpdater.canInstallPackages(context)) scope.launch {
            runCatching { store.downloadAndInstallUpdate(context) }
                .onFailure { snackbar.showSnackbar(it.message ?: "Could not download the update.") }
        }
    }

    var moreOpen by remember { mutableStateOf(false) }
    var calendarLoad by remember { mutableStateOf<Job?>(null) }
    fun loadCalendarMonth(month: YearMonth) {
        if (store.month.value == month && calendarLoad?.isActive == true) return
        store.selectCalendarMonth(month)
        calendarLoad?.cancel()
        if (store.dataMonth.value != month) {
            calendarLoad = scope.launch {
                try { store.load(useCachedSchedule = true) }
                catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                catch (_: Exception) { /* Calendar shows the retry state. */ }
            }
        }
    }
    fun showCalendar(date: LocalDate, showMeeting: Boolean) {
        store.calendarRequestedDate.value = date
        store.calendarShouldOpenDate.value = showMeeting
        store.page.value = "Schedule Calendar"
        loadCalendarMonth(YearMonth.from(date))
    }
    val openCalendar: (LocalDate?) -> Unit = { requestedDate ->
        if (store.canOpenPage("Schedule Calendar")) {
            showCalendar(requestedDate ?: LocalDate.now(), showMeeting = false)
        } else {
            scope.launch { snackbar.showSnackbar("This page is not available for your account.") }
        }
    }
    DisposableEffect(context) {
        val lifecycleOwner = context as? androidx.lifecycle.LifecycleOwner
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_START) {
                store.beginUpdateSession()
                scope.launch { store.checkAppUpdate() }
            }
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                scope.launch { store.refreshPageAccess(); store.syncPush() }
            }
        }
        lifecycleOwner?.lifecycle?.addObserver(observer)
        onDispose { lifecycleOwner?.lifecycle?.removeObserver(observer) }
    }
    DisposableEffect(context) {
        val manager = context.getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        val mainHandler = android.os.Handler(context.mainLooper)
        fun publish(network: android.net.Network?) {
            val validated = network?.let(manager::getNetworkCapabilities)?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
            mainHandler.post { store.setNetworkAvailable(validated) }
        }
        val callback = object : android.net.ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: android.net.Network) = publish(network)
            override fun onCapabilitiesChanged(network: android.net.Network, capabilities: android.net.NetworkCapabilities) {
                mainHandler.post { store.setNetworkAvailable(capabilities.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)) }
            }
            override fun onLost(network: android.net.Network) { publish(manager.activeNetwork) }
        }
        publish(manager.activeNetwork)
        runCatching { manager.registerDefaultNetworkCallback(callback) }
        onDispose { runCatching { manager.unregisterNetworkCallback(callback) } }
    }
    LaunchedEffect(Unit) {
        try { store.initialize() } finally {
            showSplash = false
            store.checkAppUpdate()
            store.consumeLocalRecoveryNotice()?.let { snackbar.showSnackbar(it, duration = SnackbarDuration.Long) }
        }
    }
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { store.syncPush() }
    LaunchedEffect(store.user.value?.id, showSplash, appLock.locked) {
        if (showSplash || appLock.locked || store.localMode || store.user.value == null || !BuildConfig.FCM_ENABLED) return@LaunchedEffect
        val pushPreferences = context.getSharedPreferences("task_push", android.content.Context.MODE_PRIVATE)
        if (android.os.Build.VERSION.SDK_INT >= 33 && !TaskPush.allowed(context) && !pushPreferences.getBoolean("permission_requested", false)) {
            pushPreferences.edit().putBoolean("permission_requested", true).apply()
            notificationPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        } else store.syncPush()
    }
    val notificationActivity = context as? MainActivity
    val taskTarget = notificationActivity?.taskNotification?.value
    LaunchedEffect(taskTarget, store.user.value?.id, showSplash, appLock.locked) {
        val target = taskTarget ?: return@LaunchedEffect
        if (showSplash || appLock.locked || store.user.value == null) return@LaunchedEffect
        notificationActivity?.taskNotification?.value = null
        if (store.localMode || store.user.value?.id != target.accountId) return@LaunchedEffect
        if (target.date != null && store.canOpenPage("Schedule Calendar")) {
            showCalendar(target.date, showMeeting = true)
        } else {
            store.page.value = "Home"
            if (target.date != null) snackbar.showSnackbar("Your account does not have access to Schedule Calendar.")
        }
    }
    LaunchedEffect(error) { error?.let { snackbar.showSnackbar(it) } }

    val systemDark = androidx.compose.foundation.isSystemInDarkTheme()
    val dark = when (store.themeMode.value) {
        "dark" -> true
        "light" -> false
        else -> systemDark
    }
    SchedulerTheme(dark = dark, palette = store.colorPalette.value) {
      val baseDensity = LocalDensity.current
      CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, baseDensity.fontScale * store.fontScale.value)) {
        if (showSplash) {
            LoadingSplashScreen()
        } else if (signedIn == null && workspaceMode == null) {
            WorkspaceModeScreen(onLocal = { name -> scope.launch { runCatching { store.createLocalWorkspace(name); store.load() }.onFailure { snackbar.showSnackbar(it.message ?: "Could not create local workspace.") } } }, onShared = { store.chooseSharedWorkspace() })
        } else if (signedIn == null && store.restoringSession.value) {
            Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(24.dp), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Reconnect to your workspace", style = MaterialTheme.typography.titleLarge)
                    Text(error ?: "Your saved sign-in is kept. Try connecting again.", style = MaterialTheme.typography.bodyMedium)
                    Button(enabled = !loading, onClick = { scope.launch { store.initialize() } }) { Text(if (loading) "Connecting…" else "Try again") }
                    TextButton(enabled = !loading, onClick = { scope.launch { store.signOut(); store.restoringSession.value = false } }) { Text("Sign out") }
                }
            }
        } else if (signedIn == null) {
            LoginScreen(loading = loading, error = error, onLogin = { u, p -> scope.launch { store.login(u, p) } }, onBackToSetup = { store.returnToWorkspaceSetup() })
        } else {
                Scaffold(
                    modifier=Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing),
                    bottomBar={ PreviewBottomNavigation(page=page,moreOpen=moreOpen,canOpen=store::canOpenPage,onMore={moreOpen=true},onNavigate={destination ->
                        if(store.canOpenPage(destination)) {
                            moreOpen=false
                            if(destination=="Schedule Calendar")openCalendar(null) else store.page.value=destination
                        }
                    }) },
                    containerColor = MaterialTheme.colorScheme.background,
                    topBar = {
                      Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        TopAppBar(
                            modifier = Modifier.widthIn(max = 840.dp).fillMaxWidth(),
                            title = { Text(when (page) { "Home" -> store.data.value?.settings?.name ?: "JW Task Scheduler"; else -> uiPageTitle(page) }, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            navigationIcon = { SchedulerBrandMark(32.dp, Modifier.padding(start = 16.dp, end = 10.dp)) },
                            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background)
                        )
                      }
                    },
                    snackbarHost = { SnackbarHost(snackbar) }
                ) { padding ->
                    Column(Modifier.fillMaxSize().padding(padding)) {
                      if (!store.localMode && !store.online.value) {
                          OfflineStatusBanner(store.data.value != null && store.dataMonth.value == store.month.value)
                      }
                      Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                        AnimatedContent(
                            targetState = page,
                            modifier = Modifier.widthIn(max = 840.dp).fillMaxSize(),
                            transitionSpec = { SchedulerMotion.fadeThrough() },
                            label = "app page transition"
                        ) { targetPage ->
                            if (!store.canOpenPage(targetPage)) {
                                LaunchedEffect(targetPage, signedIn.permissions) { store.page.value = "Home" }
                            } else when (targetPage) {
                                "Home" -> HomeScreen(store, onGo = { if(store.canOpenPage(it)) store.page.value = it else scope.launch { snackbar.showSnackbar("This page is not available for your account.") } }, onOpenCalendar = openCalendar)
                                "Schedule Calendar" -> ScheduleCalendarScreen(store, onMonthSelected = ::loadCalendarMonth)
                                "Schedule", "Manage Schedule" -> ScheduleScreen(store, onAssign = { meeting, slot, schedule -> assignmentTarget = Triple(meeting, slot, schedule) })
                                "People Directory" -> PeopleScreen(store)
                                "Reports" -> ReportsScreen(store.data.value, store.workspaceConfig)
                                "Task Review" -> if (store.canOpenPage("Task Review")) TaskReviewScreen(store, onViewTopPerformers = { store.page.value = "Top Performers" }, onReview = { meeting, slot, status, substitute, originalStatus -> try { store.reviewTask(meeting, slot, status, substitute, originalStatus); snackbar.showSnackbar("Task review saved.") } catch (e: Exception) { snackbar.showSnackbar(e.message ?: "Could not save task review.") } }) else TopPerformersScreen(store)
                                "Top Performers" -> TopPerformersScreen(store)
                                "Export Studio" -> ExportScreen(store)
                                "Settings & Accounts", "Settings & accounts" -> SettingsScreen(store, scope, snackbar, appLock = appLock, onDelete = { confirmDelete = it }, onAddAccount = { createAccountDialog = true }, onBackup = { backupWriter.launch("jw-task-scheduler-backup.bcdv") }, onRestore = { backupReader.launch(arrayOf("*/*")) }, onChooseAutoBackupFolder = { autoBackupFolderPicker.launch(null) }, onAutoBackupToggle = { enabled ->
                                    if (enabled && store.autoBackup.value.folderName == null) autoBackupFolderPicker.launch(null)
                                    else scope.launch {
                                        runCatching { store.setAutoBackupEnabled(enabled) }
                                            .onSuccess { snackbar.showSnackbar(if (enabled) "Automatic .bcdv backup enabled." else "Automatic backup turned off.") }
                                            .onFailure { error -> snackbar.showSnackbar(error.message ?: "Could not update automatic backup.") }
                                    }
                                })
                                else -> HomeScreen(store, onGo = { if(store.canOpenPage(it)) store.page.value = it else scope.launch { snackbar.showSnackbar("This page is not available for your account.") } }, onOpenCalendar = openCalendar)
                            }
                        }
                        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.TopCenter), color = MaterialTheme.colorScheme.primary)
                      }
                    }
                }
        }

        if(moreOpen && signedIn!=null && !appLock.locked) {
            ModalBottomSheet(
                onDismissRequest = { moreOpen = false; profileDialog = false },
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                containerColor = MaterialTheme.colorScheme.surface
            ) {
                Column(Modifier.fillMaxWidth().heightIn(max=(LocalConfiguration.current.screenHeightDp*.72f).dp).verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal=20.dp,vertical=12.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    Text("More", style = MaterialTheme.typography.headlineSmall)
                    val groups = listOf(
                        "Operations" to listOfNotNull(
                            "People Directory" to "users-round",
                            if (signedIn.role == "admin" || signedIn.role == "assistant") "Task Review" to "clipboard-check" else null
                        ),
                        "Insights" to listOf("Reports" to "chart"),
                        "System" to listOf("Settings & Accounts" to "settings")
                    ).map { (label, items) -> label to items.filter { store.canOpenPage(it.first) } }
                        .filter { (_, items) -> items.isNotEmpty() }
                    groups.forEachIndexed { index, (groupLabel, items) ->
                        if (index > 0) Spacer(Modifier.height(4.dp))
                        Text(
                            groupLabel,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp)
                        )
                        items.forEach { (destination, icon) ->
                            TextButton(
                                onClick = {
                                    moreOpen = false
                                    profileDialog = false
                                    store.page.value = destination
                                    if (destination == "Settings & Accounts" && signedIn.role == "admin") scope.launch { store.loadUsers() }
                                },
                                modifier = Modifier.fillMaxWidth(),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp)
                            ) {
                                Icon(MaterialSymbol(icon), null, Modifier.size(22.dp))
                                Spacer(Modifier.width(12.dp))
                                Text(destination, Modifier.weight(1f))
                                Icon(MaterialSymbol("chevron-right"), null, Modifier.size(18.dp))
                            }
                        }
                    }
                    HorizontalDivider(color=MaterialTheme.colorScheme.outlineVariant)
                    ListItem(
                        headlineContent = { Text("Profile") },
                        leadingContent = { Avatar(signedIn.displayName, SchedulerSpacing.avatarSize, store.avatar.value) },
                        trailingContent = { Icon(MaterialSymbol("chevron-right"), null) },
                        modifier = Modifier.clip(MaterialTheme.shapes.medium).clickable {
                            moreOpen = false
                            profileDialog = true
                        },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent)
                    )
                }
            }
        }
        if (profileDialog && signedIn != null) {
            ProfileDialog(
                user = signedIn,
                photo = store.avatar.value,
                visible = !appLock.locked,
                onDismiss = { profileDialog = false },
                onSaveName = store::saveProfile,
                onPreparePhoto = store::prepareProfilePhoto,
                onSavePhoto = store::saveAvatar,
                onSignOut = {
                    profileDialog = false
                    scope.launch { store.page.value = "Home"; store.signOut() }
                }
            )
        }
        if (!showSplash && !appLock.locked) {
                      store.availableUpdate.value?.let { update ->
                        AppUpdateDialog(
                            update = update,
                            downloading = store.updateDownloading.value,
                            progress = store.updateProgress.floatValue,
                            onUpdate = {
                                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O && !AppUpdater.canInstallPackages(context)) {
                                    installPermissionLauncher.launch(Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")))
                                } else scope.launch {
                                    runCatching { store.downloadAndInstallUpdate(context) }
                                        .onFailure { snackbar.showSnackbar(it.message ?: "Could not download the update.") }
                                }
                            },
                            error = store.updateError.value,
                            onLater = { store.dismissAppUpdate() }
                        )
                      }
        }
        if (!appLock.locked && assignmentTarget != null && store.canOpenPage("Manage Schedule")) {
            val (meeting, slot, schedule) = assignmentTarget!!
            val occupiedOnDate = schedule.meetings
                .filter { it.date == meeting.date }
                .flatMap { dayMeeting ->
                    dayMeeting.slots.filterNot { dayMeeting.type == meeting.type && it.key == slot.key && it.department == slot.department }
                }
                .mapNotNull { it.personId }
                .toSet()
            val candidates = schedule.people.filter { personEligible(it, meeting, slot) && it.id !in occupiedOnDate }
            AssignmentPickerSheet(
                meeting, slot, candidates,
                department = store.workspaceConfig?.departments?.firstOrNull { it.id == slot.department }?.label ?: deptLabel(slot.department),
                onDismiss = { assignmentTarget = null },
                onSelect = { person ->
                    val previousPerson = schedule.people.firstOrNull { it.id == slot.personId }
                    val canUndo = slot.personId != person?.id && (slot.personId == null || previousPerson != null)
                    store.assign(meeting, slot, person)
                    assignmentTarget = null
                    scope.launch {
                        if (canUndo) {
                            val result = snackbar.showSnackbar("Assignment saved.", actionLabel = "Undo", withDismissAction = true)
                            if (result == SnackbarResult.ActionPerformed) {
                                runCatching { store.assign(meeting, slot, previousPerson) }
                                    .onSuccess { snackbar.showSnackbar("Assignment restored.") }
                                    .onFailure { snackbar.showSnackbar(it.message ?: "Could not restore assignment.") }
                            }
                        } else snackbar.showSnackbar("Assignment saved.")
                    }
                }
            )
        }
        if (createAccountDialog && !appLock.locked) AccountCreateDialog(onDismiss = { createAccountDialog = false }, onCreate = { username, displayName, password, confirm, role, departments, actions -> store.createUser(username, displayName, password, confirm, role, departments, actions); snackbar.showSnackbar("Account created.") })
        confirmDelete?.takeIf { !appLock.locked }?.let { account -> AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Delete account?") },
            text = { Text("Permanently delete ${account.displayName}'s account? This cannot be undone.") },
            confirmButton = { TextButton(onClick = { confirmDelete = null; scope.launch { try { store.deleteUser(account) } catch(e:Exception) { snackbar.showSnackbar(e.message ?: "Could not delete account") } } }) { Text("Delete", color=MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Cancel") } }
        ) }
      }
    }
}

@Composable
internal fun PreviewBottomNavigation(
    page: String,
    moreOpen: Boolean,
    canOpen: (String) -> Boolean,
    onMore: () -> Unit,
    onNavigate: (String) -> Unit
) {
    if (WindowInsets.ime.getBottom(LocalDensity.current) > 0) return
    val compact = LocalConfiguration.current.screenHeightDp < 420
    val destinations = navigationDestinations(canOpen)
    val rows = if (LocalDensity.current.fontScale > 1.3f && LocalConfiguration.current.screenWidthDp < 600) destinations.chunked(3) else listOf(destinations)
    val primaryPage = remember(canOpen) { primaryNavigationPage(canOpen) }
    val multiRow = rows.size > 1
    Box(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth(),
            shape = if (multiRow) MaterialTheme.shapes.extraLarge else CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 3.dp,
            shadowElevation = 6.dp,
            border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
        ) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                rows.forEach { row ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
                        row.forEach { item ->
                            val selected = navigationSelected(item.page, page, moreOpen)
                            val isCenterPrimary = item.page == primaryPage
                            val interaction = remember(item.page) { MutableInteractionSource() }
                            val pressed by interaction.collectIsPressedAsState()
                            val scale by animateFloatAsState(
                                if (pressed) .94f else 1f,
                                SchedulerMotion.press(),
                                label = "navigation press"
                            )
                            val pillColor = when {
                                selected && isCenterPrimary -> MaterialTheme.colorScheme.primary
                                selected -> MaterialTheme.colorScheme.secondaryContainer
                                else -> Color.Transparent
                            }
                            val iconTint = when {
                                selected && isCenterPrimary -> MaterialTheme.colorScheme.onPrimary
                                selected -> MaterialTheme.colorScheme.onSecondaryContainer
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            }
                            Column(Modifier.weight(1f).clip(MaterialTheme.shapes.medium)
                                .testTag("nav-${item.page}")
                                .selectable(selected = selected, interactionSource = interaction, indication = null, role = Role.Tab,
                                    onClick = { if (item.page == "More") onMore() else onNavigate(item.page) })
                                .heightIn(min = 60.dp).padding(horizontal = 2.dp, vertical = 4.dp),
                                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Surface(
                                    Modifier.widthIn(max = 56.dp).fillMaxWidth().height(if (compact) 28.dp else 32.dp)
                                        .graphicsLayer(scaleX = scale, scaleY = scale),
                                    shape = CircleShape,
                                    color = pillColor
                                ) {
                                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                        Icon(MaterialSymbol(item.icon), null, Modifier.size(22.dp), tint = iconTint)
                                    }
                                }
                                Text(item.label, style = MaterialTheme.typography.labelMedium, letterSpacing = 0.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AppUpdateDialog(update: AppUpdate, downloading: Boolean, progress: Float, error: String?, onUpdate: ()->Unit, onLater: ()->Unit) {
    val maxHeight = (LocalConfiguration.current.screenHeightDp * .85f).dp
    SchedulerDialog(onDismissRequest={if(!downloading)onLater()}) {
        Card(Modifier.widthIn(max=480.dp).fillMaxWidth().heightIn(max=maxHeight),shape=MaterialTheme.shapes.extraLarge,colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surface)) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(24.dp),verticalArrangement=Arrangement.spacedBy(14.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                    Surface(shape=CircleShape,color=MaterialTheme.colorScheme.primaryContainer) {
                        Icon(MaterialSymbol("system_update"),null,Modifier.padding(14.dp).size(30.dp),MaterialTheme.colorScheme.onPrimaryContainer)
                    }
                }
                Text("Update available",style = MaterialTheme.typography.titleLarge,fontWeight=FontWeight.Bold)
                Text("JW Task Scheduler · ${update.version}",style = MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
                HorizontalDivider(color=MaterialTheme.colorScheme.outlineVariant)
                Text("What's new",style = MaterialTheme.typography.bodyMedium,fontWeight=FontWeight.SemiBold)
                val notes=update.notes.lineSequence().map { it.trim().trimStart('#').trim().removePrefix("- ").removePrefix("* ").replace("**", "") }.filter { it.isNotBlank() }.toList()
                if(notes.isEmpty()) Text("The latest app improvements are ready to install.",style = MaterialTheme.typography.bodyMedium)
                notes.forEach { note ->
                    Row(verticalAlignment=Alignment.Top) {
                        Icon(MaterialSymbol("check_circle"),null,Modifier.padding(top=2.dp).size(17.dp),MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(9.dp)); Text(note,style = MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if(downloading) {
                    LinearProgressIndicator(progress={progress},modifier=Modifier.fillMaxWidth())
                    Text("Downloading… ${(progress*100).toInt()}%",style = MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                }
                error?.let { Text(it,style = MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.error) }
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(onClick=onLater,enabled=!downloading,modifier=Modifier.weight(1f),contentPadding=PaddingValues(horizontal=12.dp,vertical=10.dp)) {
                        Icon(MaterialSymbol("schedule"),null,Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Later")
                    }
                    Button(onClick=onUpdate,enabled=!downloading,modifier=Modifier.weight(1f),contentPadding=PaddingValues(horizontal=12.dp,vertical=10.dp)) {
                        Icon(MaterialSymbol("download"),null,Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Update")
                    }
                }
            }
        }
    }
}

@Composable
private fun LoadingSplashScreen() {
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground
    ) {
        Column(
            Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(SchedulerSpacing.xxLarge),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(SchedulerSpacing.large, Alignment.CenterVertically)
        ) {
            SchedulerBrandMark(72.dp)
            Text(
                "JW Task Scheduler",
                style = MaterialTheme.typography.headlineSmall,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center
            )
            SchedulerProgressIndicator(label = "Loading workspace")
        }
    }
}

@Composable
private fun WorkspaceModeScreen(onLocal: (String) -> Unit, onShared: () -> Unit) {
    var name by remember { mutableStateOf("") }
    var creating by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).verticalScroll(rememberScrollState()).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        SchedulerBrandMark(68.dp)
        Text("JW Task Scheduler", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(top = 14.dp))
        Text("Choose how your congregation stores its schedule", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 6.dp, bottom = 22.dp))
        Card(shape = MaterialTheme.shapes.medium, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface), border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Local workspace", style = MaterialTheme.typography.titleLarge)
                Text("Keep schedules, people, and reviews on this device. Works offline. You can export a backup in Settings.", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                if (creating) {
                    OutlinedTextField(name, { name = it }, label = { Text("Congregation name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Button(onClick = { onLocal(name.trim()) }, enabled = name.isNotBlank(), modifier = Modifier.fillMaxWidth().height(48.dp), shape = CircleShape, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 9.dp)) {
                        Icon(MaterialSymbol("database"), null, Modifier.size(19.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Create local workspace")
                    }
                } else {
                    OutlinedButton(onClick = { creating = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = CircleShape, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 9.dp)) {
                        Icon(MaterialSymbol("database"), null, Modifier.size(19.dp), tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(8.dp))
                        Text("Set up local workspace")
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Text("Shared workspace", style = MaterialTheme.typography.titleLarge)
                Text("Sign in to a shared workspace to sync this congregation across devices. Your administrator provides the account.", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                FilledTonalButton(onClick = onShared, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = CircleShape, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 9.dp)) {
                    Icon(MaterialSymbol("cloud"), null, Modifier.size(19.dp), tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(8.dp))
                    Text("Connect shared workspace")
                }

            }
        }
    }
}
@Composable
private fun LoginScreen(loading: Boolean, error: String?, onLogin: (String, String) -> Unit, onBackToSetup: () -> Unit) {
    var username by remember { mutableStateOf("") }; var password by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).verticalScroll(rememberScrollState()).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        SchedulerBrandMark(68.dp)
        Spacer(Modifier.height(15.dp)); Text("JW Task Scheduler", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
        Spacer(Modifier.height(28.dp)); Card(shape = MaterialTheme.shapes.extraLarge, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(Modifier.padding(22.dp)) {
                Text("Welcome back", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.headlineSmall); Text("Sign in to your workspace", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp, bottom = 20.dp))
                OutlinedTextField(username, { username = it }, label = { Text("Username") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(12.dp)); PasswordField(password, { password = it }, "Password", modifier=Modifier.fillMaxWidth())
                if (!error.isNullOrBlank()) Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 10.dp))
                Spacer(Modifier.height(18.dp))
                Button(onClick = { onLogin(username, password) }, enabled = username.isNotBlank() && password.isNotBlank() && !loading, modifier = Modifier.fillMaxWidth().height(50.dp)) {
                    if (loading) SchedulerProgressIndicator(size = 18.dp, label = "Signing in")
                    else {
                        Icon(MaterialSymbol("log-in"), null, Modifier.size(19.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Sign In", fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        OutlinedButton(
            onClick = onBackToSetup,
            enabled = !loading,
            shape = MaterialTheme.shapes.small,
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)
        ) {
            Icon(MaterialSymbol("arrow-back"), null, Modifier.size(18.dp))
            Spacer(Modifier.width(7.dp))
            Text("Back to setup")
        }
    }
}

internal data class ProfilePhotoDraft(val bytes: ByteArray, val preview: ImageBitmap)

@Composable
internal fun ProfileDialog(
    user: UserInfo,
    photo: ImageBitmap?,
    visible: Boolean = true,
    onDismiss: () -> Unit,
    onSaveName: suspend (String) -> Unit,
    onPreparePhoto: suspend (Uri) -> ProfilePhotoDraft,
    onSavePhoto: suspend (ProfilePhotoDraft) -> Unit,
    onSignOut: () -> Unit
) {
    var editing by remember(user.id) { mutableStateOf(false) }
    var name by remember(user.id) { mutableStateOf(user.displayName) }
    var photoDraft by remember(user.id) { mutableStateOf<ProfilePhotoDraft?>(null) }
    var preparingPhoto by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var nameError by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val busy = preparingPhoto || saving
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null || !editing || busy) return@rememberLauncherForActivityResult
        preparingPhoto = true
        error = null
        scope.launch {
            try {
                photoDraft = onPreparePhoto(uri)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = failure.message ?: "Could not open that photo."
            } finally {
                preparingPhoto = false
            }
        }
    }
    if (!visible) return

    fun finishEditing() {
        editing = false
        photoDraft = null
        nameError = false
        error = null
    }
    SchedulerDialog(
        onDismissRequest = {
            if (!busy) {
                if (editing) finishEditing() else onDismiss()
            }
        },
        maxWidth = 360.dp
    ) {
        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerHigh
        ) {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(SchedulerSpacing.xLarge),
                verticalArrangement = Arrangement.spacedBy(SchedulerSpacing.small)
            ) {
                Text(if (editing) "Edit profile" else "Profile", style = MaterialTheme.typography.headlineSmall)
                if (editing) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(SchedulerSpacing.medium)
                    ) {
                        val displayedPhoto = photoDraft?.preview ?: photo
                        Avatar(user.displayName, SchedulerSpacing.controlHeight, displayedPhoto)
                        TextButton(enabled = !busy, onClick = { picker.launch("image/*") }) {
                            Text(if (displayedPhoto == null) "Add photo" else "Change photo")
                        }
                    }
                    if (preparingPhoto) LinearProgressIndicator(Modifier.fillMaxWidth())
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it; nameError = false; error = null },
                        label = { Text("Display name") },
                        singleLine = true,
                        enabled = !busy,
                        isError = nameError,
                        supportingText = if (nameError) ({ Text("Display name must contain 2–60 characters.") }) else null,
                        modifier = Modifier.fillMaxWidth()
                    )
                    error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                    SchedulerDialogActions {
                        TextButton(enabled = !busy, onClick = ::finishEditing) { Text("Cancel") }
                        Button(
                            enabled = !busy && (photoDraft != null || name.trim() != user.displayName),
                            onClick = {
                                val trimmed = name.trim()
                                if (trimmed != user.displayName && trimmed.length !in 2..60) {
                                    nameError = true
                                } else {
                                    saving = true
                                    error = null
                                    scope.launch {
                                        try {
                                            photoDraft?.let {
                                                onSavePhoto(it)
                                                photoDraft = null
                                            }
                                            if (trimmed != user.displayName) onSaveName(trimmed)
                                            finishEditing()
                                        } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                            throw cancelled
                                        } catch (failure: Exception) {
                                            error = failure.message ?: if (photoDraft == null) "Could not update the display name." else "Could not save the profile photo."
                                        } finally {
                                            saving = false
                                        }
                                    }
                                }
                            }
                        ) {
                            if (saving) SchedulerProgressIndicator(size = SchedulerSpacing.iconSize, label = "Saving profile")
                            else Text("Save changes")
                        }
                    }
                } else {
                    ProfileIdentityRow(user, photo) {
                        name = user.displayName
                        editing = true
                    }
                    HorizontalDivider()
                    TextButton(
                        onClick = onSignOut,
                        contentPadding = PaddingValues(horizontal = SchedulerSpacing.xSmall),
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                    ) { Text("Sign out") }
                }
            }
        }
    }
}

@Composable
private fun ProfileIdentityRow(user: UserInfo, photo: ImageBitmap?, onEdit: () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val avatarSize = SchedulerSpacing.controlHeight
        val nameStyle = MaterialTheme.typography.titleMedium
        val roleStyle = MaterialTheme.typography.bodyMedium
        val role = roleLabel(user.role)
        val density = LocalDensity.current
        val measurer = rememberTextMeasurer()
        val stackEdit = density.fontScale > 1.2f || with(density) {
            val available = (maxWidth - avatarSize - 64.dp - SchedulerSpacing.small * 2).roundToPx()
            val nameWidth = measurer.measure(AnnotatedString(user.displayName), nameStyle, maxLines = 1, softWrap = false).size.width
            val roleWidth = measurer.measure(AnnotatedString(role), roleStyle, maxLines = 1, softWrap = false).size.width
            maxOf(nameWidth, roleWidth) > available
        }
        Column {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(SchedulerSpacing.small)) {
                Avatar(user.displayName, avatarSize, photo)
                Column(Modifier.weight(1f)) {
                    Text(user.displayName, style = nameStyle)
                    Text(role, style = roleStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (!stackEdit) TextButton(onClick = onEdit) { Text("Edit") }
            }
            if (stackEdit) TextButton(onClick = onEdit, modifier = Modifier.align(Alignment.End)) { Text("Edit") }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AssignmentPickerSheet(
    meeting: Meeting, slot: Slot, candidates: List<Person>, department: String,
    onDismiss: () -> Unit, onSelect: suspend (Person?) -> Unit
) {
    var query by remember(meeting.date, meeting.type, slot.department, slot.key) { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val filtered = candidates.filter { it.name.contains(query.trim(), ignoreCase = true) }

    fun select(person: Person?) {
        if (saving) return
        if (slot.personId == person?.id) {
            onDismiss()
            return
        }
        saving = true
        error = null
        scope.launch {
            try {
                onSelect(person)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = failure.message ?: "Could not save assignment."
            } finally {
                saving = false
            }
        }
    }

    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = { !saving || it != SheetValue.Hidden })
    ModalBottomSheet(
        onDismissRequest = { if (!saving) onDismiss() },
        sheetState = sheet,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth().heightIn(max = (LocalConfiguration.current.screenHeightDp * .78f).dp),
            contentPadding = PaddingValues(bottom = SchedulerSpacing.large)
        ) {
            item {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = SchedulerSpacing.xLarge),
                    verticalArrangement = Arrangement.spacedBy(SchedulerSpacing.small)
                ) {
                    Text(slot.label, style = MaterialTheme.typography.headlineSmall)
                    Text("${meetingTitle(meeting)} · ${friendlyDate(meeting.date)} · $department",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedTextField(
                        value = query, onValueChange = { query = it }, enabled = !saving,
                        label = { Text("Search eligible people") },
                        leadingIcon = { Icon(MaterialSymbol("search"), null) },
                        singleLine = true, modifier = Modifier.fillMaxWidth()
                    )
                    if (saving) LinearProgressIndicator(Modifier.fillMaxWidth())
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
                }
            }
            item {
                AssignmentChoiceRow("Unassigned", "Leave this position empty", slot.personId == null, !saving) { select(null) }
            }
            if (filtered.isEmpty()) item {
                Text(
                    if (query.isBlank()) "No eligible people for this assignment" else "No people match your search",
                    Modifier.padding(horizontal = SchedulerSpacing.xLarge, vertical = SchedulerSpacing.medium),
                    style = MaterialTheme.typography.bodyMedium
                )
            }
            items(filtered, key = { it.id }) { person ->
                AssignmentChoiceRow(person.name, "Group ${person.group}", slot.personId == person.id, !saving, person) { select(person) }
            }
        }
    }
}

@Composable
private fun AssignmentChoiceRow(
    title: String, subtitle: String, selected: Boolean, enabled: Boolean, person: Person? = null,
    onClick: () -> Unit
) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(subtitle) },
        leadingContent = person?.let { { Avatar(it.name, SchedulerSpacing.avatarSize) } },
        trailingContent = if (selected) ({ Icon(MaterialSymbol("check"), null) }) else null,
        modifier = Modifier.selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick),
        colors = ListItemDefaults.colors(
            containerColor = if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent
        )
    )
}

private val accountPages = listOf("Home", "Schedule Calendar", "Manage Schedule", "People Directory", "Reports", "Task Review", "Export Studio", "Settings & Accounts")
private fun canonicalPage(page: String) = when(page) { "Schedule" -> "Manage Schedule"; "Top Performers" -> "Reports"; "Settings & accounts" -> "Settings & Accounts"; else -> page }
private fun accountVisiblePages(permissions: String): Set<String> {
    val parsed=runCatching { JSONObject(permissions) }.getOrElse { JSONObject() }
    val pages=parsed.optJSONArray("pages") ?: return accountPages.toSet()
    return (0 until pages.length()).map { pages.optString(it) }.filter { it in accountPages }.toSet()+"Home"
}
internal fun accountCanOpenPage(user: UserInfo?, page: String): Boolean {
    if(user==null)return false
    if(user.role=="admin")return true
    val canonical=canonicalPage(page)
    if(canonical=="Task Review" && user.role!="assistant")return false
    return canonical in accountVisiblePages(user.permissions)
}
@Composable
internal fun AccountPageAccessDialog(account: ManagedUser,onDismiss:()->Unit,onSave:suspend(Set<String>)->Unit) {
    var pages by remember(account.id) { mutableStateOf(accountVisiblePages(account.permissions)) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope=rememberCoroutineScope()
    SchedulerDialog(onDismissRequest={if(!saving)onDismiss()}) {
        Card(Modifier.fillMaxWidth().heightIn(max=(LocalConfiguration.current.screenHeightDp*.85f).dp),shape=MaterialTheme.shapes.extraLarge,colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surface)) {
            Column(Modifier.fillMaxWidth().padding(SchedulerSpacing.xLarge)) {
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(SchedulerSpacing.medium)) {
                    Icon(MaterialSymbol("tune"),null,tint=MaterialTheme.colorScheme.primary)
                    Text("Page access",style = MaterialTheme.typography.titleLarge,fontWeight=FontWeight.Bold)
                    Text("Home is always available. Role permissions still apply.",style = MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                    accountPages.filter { it != "Home" && (it != "Task Review" || account.role == "assistant") }.forEach { page ->
                        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                            Text(uiPageTitle(page),Modifier.weight(1f),style = MaterialTheme.typography.bodyMedium)
                            Switch(checked=page in pages,enabled=!saving,onCheckedChange={checked -> pages=if(checked)pages+page else pages-page},colors=appSwitchColors())
                        }
                    }
                    error?.let { Text(it,color=MaterialTheme.colorScheme.error,style = MaterialTheme.typography.bodySmall) }
                }
                SchedulerDialogActions(Modifier.padding(top = SchedulerSpacing.small)) {
                    TextButton(onClick=onDismiss,enabled=!saving){Text("Cancel")}
                    Button(enabled=!saving,onClick={saving=true;scope.launch { try { onSave(pages);onDismiss() } catch(e:Exception){error=e.message ?: "Could not save page access."} finally{saving=false} }}) {
                        Icon(MaterialSymbol("check"),null,Modifier.size(17.dp));Spacer(Modifier.width(6.dp));Text(if(saving)"Saving…" else "Save")
                    }
                }
            }
        }
    }
}

@Composable
internal fun AccountPasswordResetDialog(account: ManagedUser,onDismiss:()->Unit,onReset:suspend(String,String)->Unit) {
    var password by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope=rememberCoroutineScope()
    SchedulerDialog(onDismissRequest={if(!saving)onDismiss()}) {
        Card(shape=MaterialTheme.shapes.extraLarge,colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surface)) {
            Column(Modifier.fillMaxWidth().padding(SchedulerSpacing.xLarge)) {
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(SchedulerSpacing.medium)) {
                    Text("Reset password",style = MaterialTheme.typography.titleLarge,fontWeight=FontWeight.Bold)
                    Text("Set a new password for ${account.displayName}. They will need to sign in again on all devices.",style = MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                    PasswordField(password,{password=it;error=null},"New password",Modifier.fillMaxWidth(),supportingText="10–200 characters")
                    PasswordField(confirm,{confirm=it;error=null},"Confirm password",Modifier.fillMaxWidth())
                    error?.let { Text(it,color=MaterialTheme.colorScheme.error,style = MaterialTheme.typography.bodySmall) }
                }
                SchedulerDialogActions(Modifier.padding(top = SchedulerSpacing.small)) {
                    TextButton(enabled=!saving,onClick=onDismiss){Text("Cancel")}
                    Button(enabled=!saving,onClick={
                        when {
                            password.length !in 10..200 -> error="Password must contain 10–200 characters."
                            password!=confirm -> error="Password confirmation does not match."
                            else -> { saving=true; scope.launch { try { onReset(password,confirm); onDismiss() } catch(e:Exception) { error=e.message ?: "Could not reset password." } finally { saving=false } } }
                        }
                    }) { if(saving) SchedulerProgressIndicator(size = 18.dp) else Text("Reset") }
                }
            }
        }
    }
}

@Composable
private fun AccountCreateDialog(onDismiss: () -> Unit, onCreate: suspend (String, String, String, String, String, List<String>, List<String>) -> Unit) {
    var displayName by remember { mutableStateOf("") }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var role by remember { mutableStateOf("assistant") }
    var departments by remember { mutableStateOf(setOf("mic")) }
    var actions by remember { mutableStateOf(setOf("view", "edit", "preview", "apply", "export")) }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val departmentOptions = listOf("mic" to "Mic Men", "av" to "Audio / Video", "attendant" to "Platform")
    val actionOptions = listOf("view" to "View", "edit" to "Edit", "preview" to "Preview", "apply" to "Apply", "export" to "Export")

    SchedulerDialog(onDismissRequest={if(!saving)onDismiss()},properties=DialogProperties(usePlatformDefaultWidth=false)) {
        Surface(
            Modifier.fillMaxWidth().heightIn(max=760.dp),
            shape=MaterialTheme.shapes.extraLarge, color=MaterialTheme.colorScheme.surface,
            border=androidx.compose.foundation.BorderStroke(1.dp,MaterialTheme.colorScheme.outlineVariant), tonalElevation=8.dp
        ) {
            Column {
                Row(Modifier.fillMaxWidth().padding(start=20.dp,end=12.dp,top=17.dp,bottom=13.dp),verticalAlignment=Alignment.CenterVertically) {
                    Text("Add account", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    IconButton(onClick={if(!saving)onDismiss()}) { Icon(MaterialSymbol("close"),"Close",tint=MaterialTheme.colorScheme.onSurfaceVariant) }
                }
                HorizontalDivider(color=MaterialTheme.colorScheme.outlineVariant)
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal=20.dp,vertical=15.dp),verticalArrangement=Arrangement.spacedBy(9.dp)) {
                    Text("Account details", style = MaterialTheme.typography.titleSmall, color=MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedTextField(displayName,{displayName=it;error=null},label={Text("Display name")},singleLine=true,modifier=Modifier.fillMaxWidth())
                    OutlinedTextField(username,{username=it;error=null},label={Text("Username")},supportingText={Text("3–40 letters, numbers, dot, underscore, or hyphen")},singleLine=true,modifier=Modifier.fillMaxWidth())
                    Text("Account type", style = MaterialTheme.typography.titleSmall, color=MaterialTheme.colorScheme.onSurfaceVariant,modifier=Modifier.padding(top=2.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(SchedulerSpacing.small)) {
                        FilterChip(
                            selected = role == "assistant",
                            onClick = { role = "assistant"; actions = setOf("view", "edit", "preview", "apply", "export") },
                            label = { Text("Department editor") }
                        )
                        FilterChip(
                            selected = role == "viewer",
                            onClick = { role = "viewer"; actions = setOf("view", "export") },
                            label = { Text("Viewer") }
                        )
                    }
                    Text("Departments", style = MaterialTheme.typography.titleSmall, color=MaterialTheme.colorScheme.onSurfaceVariant,modifier=Modifier.padding(top=2.dp))
                    Column(Modifier.clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.surfaceVariant).padding(horizontal=10.dp,vertical=4.dp)) {
                        departmentOptions.forEach { (key,label) -> Row(Modifier.fillMaxWidth().heightIn(min=40.dp).clickable { departments=if(key in departments)departments-key else departments+key },verticalAlignment=Alignment.CenterVertically) { Checkbox(key in departments,{checked->departments=if(checked)departments+key else departments-key}); Text(label,Modifier.weight(1f),style = MaterialTheme.typography.bodyMedium) } }
                    }
                    Text("Allowed actions", style = MaterialTheme.typography.titleSmall, color=MaterialTheme.colorScheme.onSurfaceVariant,modifier=Modifier.padding(top=2.dp))
                    Column(Modifier.clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.surfaceVariant).padding(horizontal=10.dp,vertical=4.dp)) {
                        actionOptions.forEach { (key,label) ->
                            val enabled=role=="assistant"||key in listOf("view","export")
                            Row(Modifier.fillMaxWidth().heightIn(min=38.dp).clickable(enabled=enabled){actions=if(key in actions)actions-key else actions+key},verticalAlignment=Alignment.CenterVertically) {
                                Checkbox(key in actions,{checked->if(enabled)actions=if(checked)actions+key else actions-key},enabled=enabled)
                                Text(label,Modifier.weight(1f),style = MaterialTheme.typography.bodyMedium,color=if(enabled)MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    Text("Sign-in password", style = MaterialTheme.typography.titleSmall, color=MaterialTheme.colorScheme.onSurfaceVariant,modifier=Modifier.padding(top=2.dp))
                    PasswordField(password,{password=it;error=null},"Password",modifier=Modifier.fillMaxWidth(),supportingText="At least 10 characters")
                    PasswordField(confirm,{confirm=it;error=null},"Confirm password",modifier=Modifier.fillMaxWidth())
                    error?.let { Text(it,color=MaterialTheme.colorScheme.error,style = MaterialTheme.typography.bodySmall) }
                }
                HorizontalDivider(color=MaterialTheme.colorScheme.outlineVariant)
                SchedulerDialogActions(Modifier.padding(horizontal = SchedulerSpacing.xLarge, vertical = SchedulerSpacing.small)) {
                    TextButton(enabled=!saving,onClick=onDismiss){Text("Cancel")}
                    Button(enabled=!saving,onClick={
                        val normalizedUsername=username.trim()
                        when {
                            displayName.trim().length !in 2..60 -> error="Display name must contain 2–60 characters."
                            !Regex("^[A-Za-z0-9._-]{3,40}$").matches(normalizedUsername) -> error="Username must be 3–40 characters and use letters, numbers, dot, underscore, or hyphen."
                            password.length < 10 -> error="Password must contain at least 10 characters."
                            password != confirm -> error="Password confirmation does not match."
                            departments.isEmpty() -> error="Select at least one department."
                            actions.isEmpty() -> error="Select at least one allowed action."
                            else -> { saving=true; error=null; scope.launch { try { onCreate(normalizedUsername,displayName.trim(),password,confirm,role,departments.toList(),actions.toList()); onDismiss() } catch(e:Exception) { error=e.message ?: "Could not create account." } finally { saving=false } } }
                        }
                    },shape=MaterialTheme.shapes.small,contentPadding=PaddingValues(horizontal=18.dp,vertical=10.dp)){if(saving)SchedulerProgressIndicator(size = 17.dp)else Text("Create account")}
                }
            }
        }
    }
}

@Composable
private fun PasswordField(value:String,onValueChange:(String)->Unit,label:String,modifier:Modifier=Modifier,supportingText:String?=null){
    var visible by remember(label){mutableStateOf(false)}
    OutlinedTextField(value,onValueChange,label={Text(label)},singleLine=true,visualTransformation=if(visible)VisualTransformation.None else PasswordVisualTransformation(),trailingIcon={IconButton(onClick={visible=!visible}){Icon(MaterialSymbol(if(visible)"eye-off" else "eye"),if(visible)"Hide password" else "Show password",tint=MaterialTheme.colorScheme.onSurfaceVariant)}},supportingText=supportingText?.let{ { Text(it) } },modifier=modifier)
}

@Composable
internal fun PreferenceRow(icon: String, title: String, subtitle: String, trailing: @Composable () -> Unit) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(subtitle) },
        leadingContent = { Icon(MaterialSymbol(icon), null) },
        trailingContent = trailing,
        colors = ListItemDefaults.colors(containerColor = Color.Transparent)
    )
}

@Composable
internal fun appSwitchColors() = SwitchDefaults.colors(
    checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
    checkedTrackColor = MaterialTheme.colorScheme.primary,
    checkedBorderColor = MaterialTheme.colorScheme.primary,
    uncheckedThumbColor = MaterialTheme.colorScheme.surface,
    uncheckedTrackColor = MaterialTheme.colorScheme.outlineVariant,
    uncheckedBorderColor = MaterialTheme.colorScheme.outlineVariant
)
@Composable
internal fun MetricCard(value:String,label:String,modifier:Modifier=Modifier){Card(modifier,shape=MaterialTheme.shapes.medium,colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surfaceContainerLow),border=androidx.compose.foundation.BorderStroke(1.dp,MaterialTheme.colorScheme.outlineVariant.copy(alpha=.7f))){Column(Modifier.padding(SchedulerSpacing.cardPadding)){Text(value,style = MaterialTheme.typography.titleLarge,fontWeight=FontWeight.Bold);Text(label,style = MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant,modifier=Modifier.padding(top=3.dp))}}}
@Composable
internal fun RowCard(
    icon: String? = null,
    title: String,
    subtitle: String,
    trailing: String? = null,
    photoName: String? = null,
    photo: ImageBitmap? = null,
    onClick: (() -> Unit)? = null
) {
    val shape = MaterialTheme.shapes.medium
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(subtitle) },
        leadingContent = when {
            photoName != null -> ({ Avatar(photoName, SchedulerSpacing.avatarSize, photo) })
            icon != null -> ({ Icon(MaterialSymbol(icon), null) })
            else -> null
        },
        trailingContent = when {
            trailing != null -> ({ Text(trailing, style = MaterialTheme.typography.labelMedium) })
            onClick != null -> ({ Icon(MaterialSymbol("chevron-right"), null) })
            else -> null
        },
        modifier = Modifier.fillMaxWidth().padding(bottom = SchedulerSpacing.xSmall).clip(shape)
            .then(if (onClick == null) Modifier else Modifier.clickable(onClick = onClick)),
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
    )
}

@Composable
internal fun SectionTitle(title:String,action:String,onAction:()->Unit){Row(Modifier.fillMaxWidth().padding(top=SchedulerSpacing.xLarge,bottom=SchedulerSpacing.small),verticalAlignment=Alignment.CenterVertically){Text(title,Modifier.weight(1f),style = MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold,color=MaterialTheme.colorScheme.onSurface);TextButton(onClick=onAction,contentPadding=PaddingValues(horizontal=SchedulerSpacing.small,vertical=6.dp)){Text(action,style = MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.primary)}}}
@Composable
internal fun Avatar(name:String,size:androidx.compose.ui.unit.Dp=36.dp,photo:ImageBitmap?=null){Box(Modifier.size(size).clip(CircleShape).background(MaterialTheme.colorScheme.secondaryContainer),contentAlignment=Alignment.Center){if(photo!=null) Image(photo,contentDescription="Profile photo",modifier=Modifier.fillMaxSize().clip(CircleShape)) else Text(name.firstOrNull()?.uppercase()?:"?",style = MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.primary,fontWeight=FontWeight.Bold)}}
@Composable
internal fun EmptyCard(text:String){Card(Modifier.fillMaxWidth(),shape=MaterialTheme.shapes.medium,colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surfaceContainerLow),border=androidx.compose.foundation.BorderStroke(1.dp,MaterialTheme.colorScheme.outlineVariant)){Text(text,Modifier.padding(SchedulerSpacing.xLarge),style = MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)}}

internal fun syncTimeLabel(value: String?): String? = value?.let { raw ->
    runCatching { java.time.Instant.parse(raw).atZone(java.time.ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("MMM d · h:mm a")) }.getOrNull()
}

@Composable
private fun OfflineStatusBanner(hasSchedule: Boolean) {
    Surface(color = MaterialTheme.colorScheme.errorContainer, contentColor = MaterialTheme.colorScheme.onErrorContainer) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = SchedulerSpacing.large, vertical = SchedulerSpacing.small),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(SchedulerSpacing.small)
        ) {
            Icon(MaterialSymbol("cloud-off"), null, Modifier.size(SchedulerSpacing.iconSize))
            Text(
                if (hasSchedule) "Offline · Showing the last loaded schedule" else "Offline · Connect to load the schedule",
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}

@Composable
internal fun LoadingStatePanel(title: String, description: String, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        SchedulerProgressIndicator(label = title)
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 14.dp))
        Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 5.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
}

@Composable
internal fun StatePanel(icon: String, title: String, description: String, modifier: Modifier = Modifier, isError: Boolean = false, actionLabel: String? = null, onAction: (() -> Unit)? = null) {
    val iconColor = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Box(Modifier.size(58.dp).clip(CircleShape).background(if (isError) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer), contentAlignment = Alignment.Center) {
            Icon(MaterialSymbol(icon), null, modifier = Modifier.size(28.dp), tint = if (isError) MaterialTheme.colorScheme.onErrorContainer else iconColor)
        }
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 13.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 5.dp).fillMaxWidth(.88f), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        if (actionLabel != null && onAction != null) {
            FilledTonalButton(onClick = onAction, modifier = Modifier.padding(top = 13.dp), shape = MaterialTheme.shapes.medium) { Text(actionLabel) }
        }
    }
}

internal fun roleLabel(role:String)=when(role){"admin"->"Administrator";"assistant"->"Department Editor";else->"Viewer"}
internal fun canEditSlot(user: UserInfo?, department: String): Boolean {
    if (user?.role == "admin") return true
    if (user?.role != "assistant") return false
    val permissions = try { JSONObject(user.permissions) } catch (_: Exception) { JSONObject() }
    val departments = permissions.optJSONArray("departments")
    val actions = permissions.optJSONArray("actions")
    val mayApply = actions != null && (0 until actions.length()).any { actions.optString(it) in setOf("preview", "apply", "edit") }
    val hasDepartment = departments == null || (0 until departments.length()).any { departments.optString(it) == department }
    return mayApply && hasDepartment
}
internal fun Slot.isAssigned(): Boolean = !personId.isNullOrBlank()
internal fun deptLabel(dept:String)=when(dept){"mic"->"Mic Men";"av"->"Audio / Video";"attendant"->"Platform";else->dept}
internal fun slotIcon(slot: Slot): String = when (slot.department) {
    "mic" -> "mic"
    "av" -> if (slot.key.contains("video", ignoreCase = true) || slot.label.contains("video", ignoreCase = true)) "camera" else "audio-lines"
    else -> "podium"
}
internal fun meetingLabel(type:String)=when(type){"thursday"->"Thursday";"saturday"->"Saturday";"sunday"->"Sunday";else->type.replace('_',' ').split(' ').joinToString(" "){it.replaceFirstChar(Char::uppercase)}}
internal fun meetingTitle(meeting: Meeting): String = meeting.displayLabel?.takeIf { it.isNotBlank() } ?: meetingLabel(meeting.type)
internal fun friendlyDate(date:String)=try{LocalDate.parse(date).format(DateTimeFormatter.ofPattern("MMM d"))}catch(_:Exception){date}
internal fun prettyTime(time:String)=try{val parts=time.split(":");val h=parts[0].toInt();val m=parts.getOrElse(1){"00"};"${if(h%12==0)12 else h%12}:$m ${if(h<12)"AM" else "PM"}"}catch(_:Exception){time}
internal fun Person.eligibleSummary(config:LocalWorkspaceConfig?=null):String {
    val labels=if(config!=null) config.departments.filter { it.active }.mapNotNull { dept ->
        // Keep renamed built-in roles compatible with both current and older person records.
        val normalized=dept.label.trim().lowercase().replace("&","and").replace(Regex("[^a-z0-9]+")," ")
        val standardEligible=when {
            dept.id=="mic" || normalized in setOf("mic","mic men","microphone","microphones") -> mic
            dept.id=="av" || normalized in setOf("audio video","audio and video","audio","video","audio operator","video operator") -> audio||video
            dept.id=="attendant" || normalized in setOf("platform","platform operator") -> platform
            else -> false
        }
        dept.label.takeIf { standardEligible || dept.id in customDepartmentIds }
    } else buildList { if(mic)add("Mic Men");if(audio||video)add("Audio / Video");if(platform)add("Platform") }
    return labels.distinct().joinToString(" · ").ifBlank { "No eligible assignments" }
}
private fun personEligible(person:Person,meeting:Meeting,slot:Slot):Boolean {
    if(person.status!="active") return false
    if ((meeting.dayOfWeek == 4 || meeting.type=="thursday") && person.noThursday) return false
    val groupEligible = meeting.eligibleGroups?.contains(person.group) ?: when(meeting.type){"thursday"->true;"saturday"->person.group in 5..9;"sunday"->person.group in 1..4;else->true}
    if(!groupEligible) return false
    return when(slot.department){"mic"->person.mic;"av"->if(slot.key.contains("video"))person.video else person.audio;"attendant"->person.platform;else->slot.department in person.customDepartmentIds}
}
private fun shareText(context:android.content.Context,text:String){val intent=Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,text);context.startActivity(Intent.createChooser(intent,"Share Schedule"))}

/** Maps the app's semantic icon names to Google's Material Two-Tone icon set. */
internal fun MaterialSymbol(name: String): String = when (name) {
    "house" -> "home"
    "log-in" -> "login"
    "log-out" -> "logout"
    "task-alt" -> "assignment_turned_in"
    "arrow-back" -> "arrow_back"
    "camera" -> "photo_camera"
    "circle-check" -> "check_circle"
    "circle-x" -> "cancel"
    "circle-minus" -> "do_not_disturb_on"
    "trophy" -> "trophy"
    "eye" -> "visibility"
    "eye-off" -> "visibility_off"
    "user-plus" -> "person_add"
    "calendar-check" -> "event_available"
    "calendar-off", "event-busy" -> "event_busy"
    "clipboard-check" -> "assignment_turned_in"
    "calendar-days" -> "calendar_month"
    "calendar-range" -> "date_range"
    "clock-3" -> "schedule"
    "users-round" -> "groups"
    "chart", "chart-no-axes-column-increasing" -> "bar_chart"
    "file-down" -> "download"
    "settings", "settings-2", "sliders-horizontal" -> "tune"
    "building", "building-2" -> "apartment"
    "user-round" -> "person"
    "audio-lines" -> "graphic_eq"
    "chevron-right" -> "chevron_right"
    "chevron-left" -> "chevron_left"
    "chevron-down" -> "keyboard_arrow_down"
    "chevron-up" -> "keyboard_arrow_up"
    "filter" -> "filter_list"
    "trash-2" -> "delete"
    "share-2" -> "share"
    "wand-sparkles" -> "auto_awesome"
    "lock-keyhole" -> "lock"
    "award" -> "workspace_premium"
    "moon" -> "dark_mode"
    "sun" -> "light_mode"
    "wifi-off" -> "wifi_off"
    "github" -> "code"
    else -> name.replace('-', '_')
}

/** Single global icon component: every app icon is rendered from Google's Two-Tone vectors. */
@Composable
internal fun Icon(
    symbol: String,
    contentDescription: String?,
    modifier: Modifier = Modifier.size(24.dp),
    tint: Color = LocalContentColor.current
) {
    androidx.compose.material3.Icon(
        imageVector = twoToneVector(symbol),
        contentDescription = contentDescription,
        modifier = modifier,
        tint = tint
    )
}

/** Resolves both semantic names and Material Symbol ligatures to a curated Two-Tone vector. */
private fun twoToneVector(name: String): ImageVector = when (name) {
    "login" -> Icons.AutoMirrored.TwoTone.Login
    "arrow_back" -> Icons.AutoMirrored.TwoTone.ArrowBack
    "home", "house" -> Icons.TwoTone.Home
    "logout", "log-out" -> Icons.AutoMirrored.TwoTone.ExitToApp
    "photo_camera", "camera", "camera_alt" -> Icons.TwoTone.PhotoCamera
    "check_circle", "circle-check" -> Icons.TwoTone.CheckCircle
    "cancel", "circle-x" -> Icons.TwoTone.Cancel
    "do_not_disturb_on", "circle-minus" -> Icons.TwoTone.DoNotDisturbOn
    "trophy" -> Icons.TwoTone.EmojiEvents
    "workspace_premium", "award" -> Icons.TwoTone.WorkspacePremium
    "visibility", "eye" -> Icons.TwoTone.Visibility
    "visibility_off", "eye-off" -> Icons.TwoTone.VisibilityOff
    "person_add", "user-plus" -> Icons.TwoTone.PersonAdd
    "event_available", "calendar-check" -> Icons.TwoTone.EventAvailable
    "event_busy", "calendar-off" -> Icons.TwoTone.EventBusy
    "assignment_turned_in", "clipboard-check" -> Icons.TwoTone.AssignmentTurnedIn
    "calendar_month", "calendar-days" -> Icons.TwoTone.CalendarMonth
    "date_range", "calendar-range" -> Icons.TwoTone.DateRange
    "schedule", "clock-3" -> Icons.TwoTone.Schedule
    "groups", "users-round" -> Icons.TwoTone.Groups
    "bar_chart", "chart" -> Icons.TwoTone.BarChart
    "fingerprint" -> Icons.TwoTone.Fingerprint
    "system_update" -> Icons.TwoTone.SystemUpdate
    "download", "file-down" -> Icons.TwoTone.Download
    "archive" -> Icons.TwoTone.Archive
    "unarchive" -> Icons.TwoTone.Unarchive
    "add" -> Icons.TwoTone.Add
    "database" -> Icons.TwoTone.Storage
    "cloud" -> Icons.TwoTone.Cloud
    "cloud_done" -> Icons.TwoTone.CloudDone
    "cloud_off" -> Icons.TwoTone.CloudOff
    "sync" -> Icons.TwoTone.Sync
    "upload" -> Icons.TwoTone.Upload
    "settings" -> Icons.TwoTone.Settings
    "tune", "settings-2", "sliders-horizontal" -> Icons.TwoTone.Tune
    "error" -> Icons.TwoTone.ErrorOutline
    "palette" -> Icons.TwoTone.Palette
    "notifications" -> Icons.TwoTone.Notifications
    "apartment", "building", "building-2" -> Icons.TwoTone.Apartment
    "person", "user-round" -> Icons.TwoTone.Person
    "graphic_eq", "audio-lines" -> Icons.TwoTone.GraphicEq
    "podium", "platform" -> Icons.TwoTone.CoPresent
    "chevron_right" -> Icons.TwoTone.ChevronRight
    "chevron_left" -> Icons.TwoTone.ChevronLeft
    "keyboard_arrow_down", "chevron-down" -> Icons.TwoTone.KeyboardArrowDown
    "keyboard_arrow_up", "chevron-up" -> Icons.TwoTone.KeyboardArrowUp
    "filter_list", "filter" -> Icons.TwoTone.FilterList
    "delete", "trash-2" -> Icons.TwoTone.Delete
    "share", "share-2" -> Icons.TwoTone.Share
    "edit", "edit-note" -> Icons.TwoTone.Edit
    "auto_awesome", "wand-sparkles" -> Icons.TwoTone.AutoAwesome
    "block" -> Icons.TwoTone.Block
    "lock", "lock-keyhole" -> Icons.TwoTone.Lock
    "dark_mode", "moon" -> Icons.TwoTone.DarkMode
    "light_mode", "sun" -> Icons.TwoTone.LightMode
    "wifi_off" -> Icons.TwoTone.WifiOff
    "code", "github" -> Icons.TwoTone.Code
    "mic" -> Icons.TwoTone.Mic
    "event", "calendar" -> Icons.TwoTone.Event
    "more_horiz" -> Icons.TwoTone.MoreHoriz
    "menu" -> Icons.TwoTone.Menu
    "search" -> Icons.TwoTone.Search
    "close" -> Icons.TwoTone.Close
    "check" -> Icons.TwoTone.Check
    else -> Icons.TwoTone.Info
}






