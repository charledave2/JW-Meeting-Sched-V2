package com.quarry.congregationscheduler

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter

class AppStore(context: android.content.Context) {
    private val appContext = context.applicationContext
    private val api = ApiClient(context)
    private val local by lazy { LocalWorkspaceStore(appContext) }
    private suspend fun <T> localIo(block: LocalWorkspaceStore.() -> T): T = withContext(Dispatchers.IO) { local.block() }
    private val scheduleLoads = ScheduleLoadGate()
    private val monthlySchedules = android.util.LruCache<YearMonth, TimedWorkspaceValue<ScheduleData>>(6)
    private val monthlyReviews = android.util.LruCache<YearMonth, TimedWorkspaceValue<List<TaskReview>>>(6)
    private val reviewHistoryLock = Mutex()
    private var historyLoadedAt = 0L
    private var workspaceRevision = 0L
    private var reviewRevision = 0L
    private var accountRevision = 0L
    private val photoSlots = Semaphore(3)
    private val personPhotoVersions = mutableMapOf<String, String>()
    private val accountPhotoVersions = mutableMapOf<String, String>()
    private val pendingPhotoVersions = mutableMapOf<Pair<Boolean, String>, String>()
    private val renderedPosters = object : android.util.LruCache<SchedulePosterKey, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: SchedulePosterKey, value: Bitmap): Int = value.allocationByteCount
    }
    private val preferences = context.getSharedPreferences("scheduler_preferences", android.content.Context.MODE_PRIVATE)
    val user = mutableStateOf<UserInfo?>(null)
    val data = mutableStateOf<ScheduleData?>(null)
    val taskReviews = mutableStateOf<List<TaskReview>>(emptyList())
    val allTaskReviews = mutableStateOf<List<TaskReview>?>(null)
    val users = mutableStateOf<List<ManagedUser>>(emptyList())
    val accountsLoading = mutableStateOf(false)
    val loading = mutableStateOf(false)
    val restoringSession = mutableStateOf(false)
    val error = mutableStateOf<String?>(null)
    val online = mutableStateOf(false)
    val workspaceSyncFailed = mutableStateOf(false)
    val lastSyncedAt = mutableStateOf(preferences.getString("last_successful_sync", null))
    val page = mutableStateOf("Home")
    val month = mutableStateOf(YearMonth.now())
    val dataMonth = mutableStateOf<YearMonth?>(null)
    val themeMode = mutableStateOf(
        preferences.getString("theme_mode", null)
            ?: if (preferences.getBoolean("dark_appearance", false)) "dark" else "light"
    )
    val colorPalette = mutableStateOf(preferences.getString("color_palette", "forest") ?: "forest")
    val fontScale = mutableFloatStateOf(preferences.getFloat("font_scale", 1f))
    val avatar = mutableStateOf<ImageBitmap?>(null)
    val accountPhotos = mutableStateOf<Map<String, ImageBitmap>>(emptyMap())
    val personPhotos = mutableStateOf<Map<String, ImageBitmap>>(emptyMap())
    val calendarRequestedDate = mutableStateOf<LocalDate?>(null)
    val calendarShouldOpenDate = mutableStateOf(false)
    val mode = mutableStateOf(preferences.getString("workspace_mode", null))
    val localConfig = mutableStateOf<LocalWorkspaceConfig?>(null)
    val cloudConfig = mutableStateOf<LocalWorkspaceConfig?>(null)
    val autoBackup = mutableStateOf(LocalWorkspaceStore.AutoBackupInfo(false, null, null, null))
    val availableUpdate = mutableStateOf<AppUpdate?>(null)
    val updateError = mutableStateOf<String?>(null)
    val updateDownloading = mutableStateOf(false)
    val updateProgress = mutableFloatStateOf(0f)
    val localMode get() = mode.value == "local"
    val workspaceConfig get() = if (localMode) localConfig.value else cloudConfig.value

    private fun invalidateSchedules() {
        workspaceRevision++
        reviewRevision++
        monthlySchedules.evictAll()
        monthlyReviews.evictAll()
        renderedPosters.evictAll()
    }

    private fun clearWorkspaceCaches() {
        invalidateSchedules()
        accountRevision++
        accountsLoading.value = false
        workspaceSyncFailed.value = false
        allTaskReviews.value = null
        pendingPhotoVersions.clear()
        personPhotoVersions.clear()
        accountPhotoVersions.clear()
        personPhotos.value = emptyMap()
        accountPhotos.value = emptyMap()
    }

    suspend fun schedulePoster(congregation: String, meetings: List<Meeting>, period: String, departments: List<Pair<String, String>>): Bitmap {
        val key = SchedulePosterKey(congregation, meetings, period, departments)
        renderedPosters.get(key)?.let { return it }
        val revision = workspaceRevision
        val bitmap = withContext(Dispatchers.Default) { renderSchedulePoster(appContext, congregation, meetings, period, departments) }
        if (revision == workspaceRevision) renderedPosters.put(key, bitmap)
        return bitmap
    }

    suspend fun createLocalWorkspace(name: String) {
        mode.value = "local"
        preferences.edit().putString("workspace_mode", "local").putString("local_display_name", "Administrator").apply()
        localIo { settings(WorkspaceSettings(name.trim().ifBlank { "My Congregation" }, "18:00", "15:30", "07:45")) }
        user.value = UserInfo("local-admin", "local", preferences.getString("local_display_name", "Administrator") ?: "Administrator", "admin", "local")
    }
    suspend fun exportLocalBackup(): String = localIo { export() }
    suspend fun importLocalBackup(content: String) { localIo { import(content) }; clearWorkspaceCaches() }
    suspend fun configureAutoBackupFolder(uri: Uri): String {
        val folder = localIo { configureAutoBackupFolder(uri) }
        refreshAutoBackupInfo()
        return folder
    }
    suspend fun setAutoBackupEnabled(enabled: Boolean) { localIo { setAutoBackupEnabled(enabled) }; refreshAutoBackupInfo() }
    suspend fun refreshAutoBackupInfo() { autoBackup.value = localIo { autoBackupInfo() } }
    private val updatePromptSession = UpdatePromptSession()
    private var knownUpdate: AppUpdate? = null
    fun beginUpdateSession() {
        updatePromptSession.begin()
        if (!updateDownloading.value) availableUpdate.value = knownUpdate
    }
    suspend fun checkAppUpdate() {
        if (updatePromptSession.dismissed || updateDownloading.value) return
        val session = updatePromptSession.generation
        val found = runCatching { AppUpdater.checkForUpdate() }.getOrNull()
        if (!updatePromptSession.accepts(session) || updateDownloading.value) return
        if (found != null) knownUpdate = found
        availableUpdate.value = found ?: knownUpdate
    }
    fun dismissAppUpdate() { updatePromptSession.dismiss(); availableUpdate.value = null }
    suspend fun refreshPageAccess() {
        if (localMode || user.value == null) return
        try { user.value = api.getMe() } catch (e: Exception) {
            if (e is SessionExpiredException) user.value = api.cachedUser()
        }
    }
    fun syncPush() { if (!localMode && user.value != null) TaskPush.schedule(appContext) }
    suspend fun notificationStatus() = api.pushStatus()
    suspend fun retryNotifications() = api.retryPush()
    suspend fun personnelLinks() = api.personnelLinks()
    suspend fun linkPersonnel(userId: String, personId: String?) = api.linkPersonnel(userId, personId)

    fun canOpenPage(page: String): Boolean = localMode || accountCanOpenPage(user.value, page)
    suspend fun downloadAndInstallUpdate(context: android.content.Context) {
        val update = availableUpdate.value ?: return
        updateDownloading.value = true
        updateProgress.value = 0f
        updateError.value = null
        try {
            val apk = AppUpdater.download(context, update) { updateProgress.value = it }
            AppUpdater.install(context, apk)
        } catch(e:Exception) { updateError.value=e.message ?: "Could not download the update."; throw e }
        finally { updateDownloading.value = false }
    }
    suspend fun enableSharedWorkspace() { preferences.edit().putString("workspace_mode", "shared").apply(); mode.value = "shared"; load() }
    fun chooseSharedWorkspace() { mode.value = "shared"; preferences.edit().putString("workspace_mode", "shared").apply() }
    fun returnToWorkspaceSetup() { scheduleLoads.invalidate(); clearWorkspaceCaches(); mode.value = null; preferences.edit().remove("workspace_mode").apply() }
    suspend fun saveLocalConfig(config:LocalWorkspaceConfig) { localIo { saveConfig(config) }; invalidateSchedules(); localConfig.value=config; refreshAutoBackupInfo() }
    suspend fun saveCloudConfig(config:LocalWorkspaceConfig) { cloudConfig.value=api.saveWorkspaceConfig(config); invalidateSchedules() }

    suspend fun initialize() {
        loading.value = true
        restoringSession.value = false
        error.value = null
        try {
            if (mode.value == "local") {
                user.value = UserInfo("local-admin", "local", preferences.getString("local_display_name", "Administrator") ?: "Administrator", "admin", "local")
                refreshAvatar()
                load()
                return
            }
            val saved = withContext(Dispatchers.IO) { api.hasSession() to api.cachedUser() }
            if (mode.value == null && !saved.first) return
            if (saved.first) mode.value = "shared"
            user.value = saved.second
            user.value = api.getMe()
            mode.value = "shared"
            preferences.edit().putString("workspace_mode", "shared").apply()
            syncPush()
            refreshAvatar()
            load()
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            if (e is SessionExpiredException) user.value = api.cachedUser()
            else {
                restoringSession.value = user.value == null && mode.value == "shared"
                error.value = "Could not reconnect. Your saved sign-in is kept. Check your connection, unlock your device, and try again."
                if (user.value != null) {
                    mode.value = "shared"
                    preferences.edit().putString("workspace_mode", "shared").apply()
                }
            }
        } finally { loading.value = false }
    }
    suspend fun login(username: String, password: String) {
        loading.value = true; error.value = null
        try { mode.value = "shared"; preferences.edit().putString("workspace_mode", "shared").apply(); user.value = api.login(username.trim(), password); syncPush(); refreshAvatar(); load(); page.value = "Home" }
        catch (e: Exception) { error.value = e.message ?: "Could not sign in."; user.value = null }
        finally { loading.value = false }
    }
    suspend fun load(useCachedSchedule: Boolean = false) {
        val requestedMonth = month.value
        val requestedMode = mode.value
        val requestedUser = user.value?.id
        val ticket = scheduleLoads.begin()
        fun isCurrent() = scheduleLoads.accepts(ticket) && month.value == requestedMonth && mode.value == requestedMode && user.value?.id == requestedUser
        loading.value = true
        error.value = null
        try {
            coroutineScope {
                val revision = workspaceRevision
                val reviewsRevision = reviewRevision
                val reviews = async {
                    try {
                        loadReviewsMonth(requestedMonth, forceRefresh = !useCachedSchedule)
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        emptyList()
                    }
                }
                val cached = if (useCachedSchedule) monthlySchedules.get(requestedMonth)?.takeIf { it.isFresh() } else null
                val config = when {
                    cached != null && workspaceConfig != null -> checkNotNull(workspaceConfig)
                    requestedMode == "local" -> localIo { config() }
                    else -> api.loadWorkspaceConfig()
                }
                val loaded = cached?.value ?: if (requestedMode == "local") localIo { schedule(requestedMonth) } else api.loadSchedule(requestedMonth, config)
                if (!isCurrent() || workspaceRevision != revision) return@coroutineScope
                if (requestedMode == "local") localConfig.value = config
                else cloudConfig.value = config
                if (requestedMode != "local" && cached == null) {
                    workspaceSyncFailed.value = false
                    val syncedAt = java.time.Instant.now().toString()
                    lastSyncedAt.value = syncedAt
                    preferences.edit().putString("last_successful_sync", syncedAt).apply()
                }
                if (cached == null) monthlySchedules.put(requestedMonth, TimedWorkspaceValue(loaded))
                if (dataMonth.value != requestedMonth) taskReviews.value = emptyList()
                data.value = loaded
                dataMonth.value = requestedMonth
                if (requestedMode == "local") refreshAutoBackupInfo()
                val loadedReviews = reviews.await()
                if (!isCurrent() || workspaceRevision != revision) return@coroutineScope
                if (reviewsRevision == reviewRevision) taskReviews.value = loadedReviews
                if (requestedMonth == YearMonth.now()) {
                    if (canOpenPage("Schedule Calendar")) ScheduleWidgets.update(appContext, loaded)
                    else ScheduleWidgets.clear(appContext)
                }
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (e: Exception) {
            if (isCurrent()) {
                if (requestedMode == "shared") workspaceSyncFailed.value = true
                error.value = e.message ?: "Could not load the schedule."
            }
            throw e
        }
        finally { if (scheduleLoads.accepts(ticket)) loading.value = false }
    }
    fun setNetworkAvailable(value: Boolean) { online.value = value }
    suspend fun consumeLocalRecoveryNotice(): String? = localIo { consumeRecoveryNotice() }
    suspend fun reviewTask(meeting: Meeting, slot: Slot, status: String, substitute: Person? = null, originalStatus: String? = null) {
        val reason = if (status == "cancelled") "cancelled" else status
        val savedStatus = if (status == "cancelled") "excused" else status
        val historyStatus = originalStatus ?: status.takeIf { it in setOf("excused", "cancelled", "not_completed") }
        val note = org.json.JSONObject().put("reason", reason)
            .put("original_status", historyStatus ?: org.json.JSONObject.NULL)
            .put("substitute_person_id", substitute?.id ?: org.json.JSONObject.NULL)
            .put("substitute_person_name", substitute?.name ?: "").toString()
        val review = TaskReview(meeting.date, meeting.type, slot.department, slot.key.removePrefix("dept:"), slot.personId ?: "", slot.name ?: "", savedStatus, note)
        if (localMode) { localIo { review(review) }; refreshAutoBackupInfo() } else api.saveTaskReview(meeting, slot, status, substitute, reason, historyStatus)
        val revision = ++reviewRevision
        allTaskReviews.value = null
        val reviewedMonth = YearMonth.from(LocalDate.parse(meeting.date))
        monthlyReviews.remove(reviewedMonth)
        val refreshed = loadReviewsMonth(reviewedMonth, forceRefresh = true)
        if (reviewRevision == revision && dataMonth.value == reviewedMonth) taskReviews.value = refreshed
    }

    private suspend fun loadReviewsMonth(month: YearMonth, forceRefresh: Boolean = false): List<TaskReview> {
        if (!forceRefresh) monthlyReviews.get(month)?.takeIf { it.isFresh() }?.let { return it.value }
        val revision = reviewRevision
        val loaded = if (localMode) localIo { reviews(month) } else api.loadTaskReviews(month)
        if (revision == reviewRevision) monthlyReviews.put(month, TimedWorkspaceValue(loaded))
        return loaded
    }

    suspend fun loadReviewRange(start: LocalDate, end: LocalDate): Pair<List<Meeting>, List<TaskReview>> = coroutineScope {
        val months = generateSequence(YearMonth.from(start)) { it.plusMonths(1) }
            .takeWhile { it <= YearMonth.from(end) }.toList()
        val schedules = months.map { month -> async { loadMonthForExport(month) } }
        val reviews = months.map { month -> async { loadReviewsMonth(month) } }
        val loadedSchedules = schedules.awaitAll()
        val loadedReviews = reviews.awaitAll()
        withContext(Dispatchers.Default) {
            loadedSchedules.flatMap { it.meetings }.filter { runCatching { LocalDate.parse(it.date) in start..end }.getOrDefault(false) } to
                loadedReviews.flatten().filter { runCatching { LocalDate.parse(it.date) in start..end }.getOrDefault(false) }
        }
    }

    suspend fun loadAllTaskReviews(forceRefresh: Boolean = false): List<TaskReview> = reviewHistoryLock.withLock {
        val now = android.os.SystemClock.elapsedRealtime()
        if (!forceRefresh && now - historyLoadedAt < WORKSPACE_CACHE_MS) allTaskReviews.value?.let { return@withLock it }
        val revision = reviewRevision
        val loaded = if (localMode) localIo { allReviews() } else api.loadTaskReviews(allHistory = true)
        if (revision == reviewRevision) {
            allTaskReviews.value = loaded
            historyLoadedAt = android.os.SystemClock.elapsedRealtime()
        }
        loaded
    }
    fun selectCalendarMonth(next: YearMonth) {
        if (next == month.value) return
        error.value = null
        month.value = next
    }
    suspend fun loadMonthForExport(month: YearMonth): ScheduleData {
        monthlySchedules.get(month)?.takeIf { it.isFresh() }?.let { return it.value }
        val revision = workspaceRevision
        val loaded = if (localMode) localIo { schedule(month) } else api.loadSchedule(month, cloudConfig.value ?: api.loadWorkspaceConfig())
        if (revision == workspaceRevision) monthlySchedules.put(month, TimedWorkspaceValue(loaded))
        return loaded
    }
    suspend fun assign(meeting: Meeting, slot: Slot, person: Person?) { if (localMode) localIo { saveAssignment(meeting, slot, person) } else api.assign(meeting, slot, person); invalidateSchedules(); month.value = YearMonth.from(LocalDate.parse(meeting.date)); load() }
    suspend fun savePerson(person: Person) {
        loading.value = true
        try { if (localMode) localIo { savePerson(person) } else if (person.id.isBlank()) api.createPerson(person) else api.updatePerson(person); invalidateSchedules(); load() }
        finally { loading.value = false }
    }
    suspend fun deletePerson(id: String) {
        loading.value = true
        try {
            if (localMode) localIo { deletePerson(id) } else api.deletePerson(id)
            clearPersonPhoto(id)
            invalidateSchedules()
            load()
        }
        finally { loading.value = false }
    }
    suspend fun savePersonPhoto(id: String, uri: Uri) {
        val bytes = withContext(Dispatchers.IO) { encodeAvatar(uri) }
        if (localMode) { localIo { savePhoto("person:$id", bytes) }; data.value?.people?.firstOrNull { it.id == id }?.let { localIo { savePerson(it.copy(avatarUpdatedAt = System.currentTimeMillis().toString())) } } }
        else api.uploadPersonAvatar(id, bytes)
        clearPersonPhoto(id)
        invalidateSchedules()
        load()
    }
    suspend fun removePersonPhoto(id: String) {
        if (localMode) localIo { removePhoto("person:$id") } else api.deletePersonAvatar(id)
        clearPersonPhoto(id)
        invalidateSchedules()
        load()
    }
    private fun clearPersonPhoto(id: String) {
        pendingPhotoVersions.remove(false to id)
        personPhotoVersions.remove(id)
        if (id in personPhotos.value) personPhotos.value = personPhotos.value - id
    }

    suspend fun loadPersonPhoto(person: Person) {
        val version = person.avatarUpdatedAt
        if (version == null) {
            clearPersonPhoto(person.id)
            return
        }
        loadRowPhoto(person.id, version, account = false) {
            if (localMode) localIo { photo("person:${person.id}") } else api.downloadPersonAvatar(person.id)
        }
    }

    suspend fun loadUsers() {
        if (localMode) { users.value = emptyList(); return }
        val revision = accountRevision
        accountsLoading.value = true
        try {
            val accounts = api.loadUsers()
            if (revision == accountRevision) users.value = accounts
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (revision == accountRevision) error.value = failure.message
        } finally {
            if (revision == accountRevision) accountsLoading.value = false
        }
    }

    suspend fun loadAccountPhoto(account: ManagedUser) {
        if (!account.hasAvatar) {
            pendingPhotoVersions.remove(true to account.id)
            accountPhotoVersions.remove(account.id)
            accountPhotos.value = accountPhotos.value - account.id
            return
        }
        loadRowPhoto(account.id, account.avatarUpdatedAt ?: "", account = true) { api.downloadAccountAvatar(account.id) }
    }

    private suspend fun loadRowPhoto(id: String, version: String, account: Boolean, fetch: suspend () -> ByteArray?) {
        val versions = if (account) accountPhotoVersions else personPhotoVersions
        val photos = if (account) accountPhotos else personPhotos
        if (versions[id] == version) return
        val revision = accountRevision
        val request = account to id
        pendingPhotoVersions[request] = version
        fun isCurrent() = revision == accountRevision && pendingPhotoVersions[request] == version
        try {
            photoSlots.withPermit {
                if (!isCurrent() || versions[id] == version) return@withPermit
                val photo = fetch()?.let { bytes ->
                    withContext(Dispatchers.IO) { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }
                }
                if (isCurrent()) {
                    photos.value = if (photo == null) photos.value - id else photos.value + (id to photo)
                    versions[id] = version
                }
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Keep initials or the most recent photo if the request fails.
        }
    }
    suspend fun savePageAccess(account: ManagedUser, pages: Set<String>) { api.savePageAccess(account,pages); loadUsers() }
    suspend fun resetPassword(account: ManagedUser, password: String, confirm: String) { api.resetUserPassword(account,password,confirm) }
    suspend fun createUser(username: String, displayName: String, password: String, confirmPassword: String, role: String, departments: List<String>, actions: List<String>) {
        api.createUser(username, displayName, password, confirmPassword, role, departments, actions)
        loadUsers()
    }
    suspend fun setActive(user: ManagedUser, active: Boolean) { api.setUserActive(user, active); loadUsers() }
    suspend fun setRole(user: ManagedUser, role: String) { api.setUserRole(user, role); loadUsers() }
    suspend fun deleteUser(user: ManagedUser) { api.deleteUser(user); loadUsers() }
    suspend fun saveWorkspace(settings: WorkspaceSettings) {
        val saved = if (localMode) settings.also { localIo { settings(it) } } else api.saveWorkspace(settings)
        invalidateSchedules()
        data.value = data.value?.copy(settings = saved)
        load()
    }
    suspend fun saveProfile(name: String) { if (localMode) { preferences.edit().putString("local_display_name", name).apply(); user.value = user.value?.copy(displayName = name) } else { val updated = api.saveProfile(name); user.value = user.value?.copy(displayName = updated.displayName) } }
    internal suspend fun prepareProfilePhoto(uri: Uri): ProfilePhotoDraft = withContext(Dispatchers.IO) {
        val bytes = encodeAvatar(uri)
        val bitmap = checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size)) { "Could not preview that photo." }
        ProfilePhotoDraft(bytes, bitmap.asImageBitmap())
    }

    internal suspend fun saveAvatar(photo: ProfilePhotoDraft) {
        val revision = accountRevision
        if (localMode) localIo { savePhoto("local-admin", photo.bytes) } else api.uploadAvatar(photo.bytes)
        if (revision == accountRevision) avatar.value = photo.preview
    }
    suspend fun removeAvatar() { if (localMode) localIo { removePhoto("local-admin") } else api.deleteAvatar(); avatar.value = null }
    private suspend fun refreshAvatar() {
        avatar.value = try {
            val bytes = if (localMode) localIo { photo("local-admin") } else api.downloadAvatar()
            bytes?.let { withContext(Dispatchers.IO) { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() } }
        } catch (_: Exception) { null }
    }
    private fun encodeAvatar(uri: Uri): ByteArray {
        val resolver = appContext.contentResolver
        val decoded = if (android.os.Build.VERSION.SDK_INT >= 28) {
            runCatching {
                val source = ImageDecoder.createSource(resolver, uri)
                ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    val width = info.size.width
                    val height = info.size.height
                    val scale = minOf(1f, 1024f / maxOf(width, height))
                    decoder.setTargetSize((width * scale).toInt().coerceAtLeast(1), (height * scale).toInt().coerceAtLeast(1))
                }
            }.getOrNull()
        } else null
        val bitmap = decoded ?: run {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            runCatching { resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) } }.getOrNull()
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) runCatching {
                resolver.openFileDescriptor(uri, "r")?.use { BitmapFactory.decodeFileDescriptor(it.fileDescriptor, null, bounds) }
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                throw IllegalArgumentException("This image provider did not return a readable photo. Try saving the image to your device first, then select it again.")
            }
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 512) sample *= 2
            val options = BitmapFactory.Options().apply { inSampleSize = sample }
            val fromStream = runCatching { resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) } }.getOrNull()
            fromStream ?: runCatching {
                resolver.openFileDescriptor(uri, "r")?.use { BitmapFactory.decodeFileDescriptor(it.fileDescriptor, null, options) }
            }.getOrNull() ?: throw IllegalArgumentException("Could not read that photo. Try choosing a JPG or PNG image saved on your device.")
        }
        val cropSize = minOf(bitmap.width, bitmap.height)
        val square = Bitmap.createBitmap(bitmap, (bitmap.width-cropSize)/2, (bitmap.height-cropSize)/2, cropSize, cropSize)
        if (square !== bitmap) bitmap.recycle()
        val scaled = Bitmap.createScaledBitmap(square, 256, 256, true)
        if (scaled !== square) square.recycle()
        val format = if (android.os.Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP
        for (quality in listOf(84, 72, 60, 48)) {
            val output = ByteArrayOutputStream()
            scaled.compress(format, quality, output)
            if (output.size() <= 250_000 || quality == 48) { scaled.recycle(); return output.toByteArray() }
        }
        scaled.recycle()
        throw IllegalArgumentException("Could not prepare that photo.")
    }
    fun setFontScale(value: Float) { val next = value.coerceIn(.85f, 1.30f); fontScale.value = next; preferences.edit().putFloat("font_scale", next).apply() }
    fun setThemeMode(mode: String) {
        val value = mode.takeIf { it in setOf("system", "light", "dark") } ?: "system"
        themeMode.value = value
        preferences.edit().putString("theme_mode", value).apply()
    }
    fun setColorPalette(palette: String) {
        val value = SchedulerPaletteOptions.firstOrNull { it.id == palette }?.id ?: "forest"
        colorPalette.value = value
        preferences.edit().putString("color_palette", value).apply()
    }
    suspend fun signOut() { scheduleLoads.invalidate(); clearWorkspaceCaches(); taskReviews.value = emptyList(); ScheduleWidgets.clear(appContext); if (localMode) { user.value = null; data.value = null; mode.value = null; preferences.edit().remove("workspace_mode").apply() } else { api.logout(); user.value = null; data.value = null; users.value = emptyList(); accountPhotos.value = emptyMap(); avatar.value = null; mode.value = null; preferences.edit().remove("workspace_mode").apply() } }
}
