package com.quarry.congregationscheduler

import android.content.ClipData
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.net.Uri
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.twotone.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import androidx.core.content.res.ResourcesCompat
import androidx.compose.foundation.shape.CircleShape
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ExportScreen(store: AppStore) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var month by remember { mutableStateOf(store.month.value) }
    var selectedWeek by remember(month) { mutableStateOf(exportWeeks(month).firstOrNull { LocalDate.now() in it.first..it.second }?.first ?: firstExportWeek(month)) }
    var exportData by remember(month) { mutableStateOf(store.data.value.takeIf { store.dataMonth.value == month }) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var weekPickerOpen by remember { mutableStateOf(false) }
    var monthPickerOpen by remember { mutableStateOf(false) }
    val weeks = remember(month) { exportWeeks(month) }
    LaunchedEffect(month) {
        loadError = null
        try { exportData = store.loadMonthForExport(month) }
        catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (failure: Exception) { loadError = failure.message ?: "Could not load this month." }
    }
    val chosenWeek = weeks.firstOrNull { it.first == selectedWeek } ?: weeks.first()
    val selectedMeetings = exportData?.meetings.orEmpty().filter { meeting ->
        val date = runCatching { LocalDate.parse(meeting.date) }.getOrNull()
        date != null && date in chosenWeek.first..chosenWeek.second && YearMonth.from(date) == month
    }.sortedBy { it.date }
    val period = "${chosenWeek.first.format(DateTimeFormatter.ofPattern("MMM d, yyyy"))} – ${chosenWeek.second.format(DateTimeFormatter.ofPattern("MMM d, yyyy"))}"
    val posterDepartments = store.workspaceConfig?.departments?.filter { department ->
        department.active || selectedMeetings.any { meeting -> meeting.slots.any { it.department == department.id } }
    }?.map { it.id to it.label }.orEmpty()
    val congregation = exportData?.settings?.name ?: "Congregation"
    val poster by key(exportData != null, congregation, selectedMeetings, period, posterDepartments) {
        produceState<Bitmap?>(null) {
            if (exportData == null) return@produceState
            try {
                value = store.schedulePoster(congregation, selectedMeetings, period, posterDepartments)
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (e: Exception) { loadError = e.message ?: "Could not render schedule image." }
        }
    }
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val selectedWeekNumber = (weeks.indexOfFirst { it.first == selectedWeek } + 1).coerceAtLeast(1)
            SchedulerPairedControls(firstWeight = .9f, secondWeight = 1.25f, first = { modifier ->
                ExportPickerField(
                    modifier = modifier,
                    label = "Month",
                    value = month.format(DateTimeFormatter.ofPattern("MMM yyyy")),
                    onClick = { monthPickerOpen = true }
                )
            }, second = { modifier ->
                ExportPickerField(
                    modifier = modifier,
                    label = "Week $selectedWeekNumber",
                    value = "${chosenWeek.first.format(DateTimeFormatter.ofPattern("MMM d"))} – ${chosenWeek.second.format(DateTimeFormatter.ofPattern("MMM d"))}",
                    onClick = { weekPickerOpen = true }
                )
            })
            val error = loadError
            if (error != null) {
                StatePanel("error", "Schedule preview unavailable", error, isError = true)
            } else {
                SchedulePosterPreview(poster, Modifier.fillMaxWidth())
            }
        }
        Surface(tonalElevation = 2.dp, color = MaterialTheme.colorScheme.background) {
            val canShare = poster != null && selectedMeetings.isNotEmpty() && loadError == null
            val shareLabel = when {
                canShare -> "Share PNG"
                loadError != null -> "Share unavailable"
                exportData != null && selectedMeetings.isEmpty() -> "No meetings this week"
                else -> "Preparing image…"
            }
            Button(onClick = {
                val image = poster
                if (image != null) scope.launch {
                    try {
                        val uri = withContext(Dispatchers.IO) { createPosterShareUri(context, image, selectedWeek) }
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = "image/png"
                            putExtra(Intent.EXTRA_STREAM, uri)
                            clipData = ClipData.newUri(context.contentResolver, "Schedule image", uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        context.startActivity(Intent.createChooser(send, "Share schedule"))
                    } catch (e: Exception) {
                        android.widget.Toast.makeText(context, e.message ?: "Could not prepare schedule image.", android.widget.Toast.LENGTH_LONG).show()
                    }
                }
            }, enabled = canShare, modifier = Modifier.fillMaxWidth().padding(horizontal = SchedulerSpacing.large, vertical = 10.dp).heightIn(min = 54.dp), shape = CircleShape) {
                Icon(MaterialSymbol("share-2"), null, Modifier.size(20.dp))
                Spacer(Modifier.width(SchedulerSpacing.small))
                Text(shareLabel)
            }
        }
    }
    if (monthPickerOpen) ExportMonthPickerDialog(month, onDismiss = { monthPickerOpen = false }, onSelect = { month = it; monthPickerOpen = false })
    if (weekPickerOpen) WeekPickerDialog(month, weeks, selectedWeek, onDismiss = { weekPickerOpen = false }, onSelect = { selectedWeek = it; weekPickerOpen = false })
}

@Composable
private fun ExportPickerField(modifier: Modifier = Modifier, label: String, value: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        modifier = modifier.heightIn(min = 54.dp),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Row(Modifier.fillMaxWidth().heightIn(min = 54.dp).padding(horizontal = 11.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
                Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = FontWeight.Medium, maxLines = 1)
                Text(value, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.width(4.dp))
            Icon(MaterialSymbol("chevron-down"), "Choose $label", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
        }
    }
}

@Composable
private fun ExportMonthPickerDialog(month: YearMonth, onDismiss: () -> Unit, onSelect: (YearMonth) -> Unit) {
    var year by remember(month) { mutableIntStateOf(month.year) }
    val months = (1..12).map { YearMonth.of(year, it) }
    SchedulerDialog(onDismissRequest = onDismiss) {
        Card(shape = MaterialTheme.shapes.extraLarge, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface), border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
            Column(Modifier.padding(18.dp)) {
                Text("Choose month", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
                Row(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    IconButton(onClick = { year-- }, modifier = Modifier.size(48.dp)) { Icon(MaterialSymbol("chevron-left"), "Previous year", tint = MaterialTheme.colorScheme.primary) }
                    Text(year.toString(), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    IconButton(onClick = { year++ }, modifier = Modifier.size(48.dp)) { Icon(MaterialSymbol("chevron-right"), "Next year", tint = MaterialTheme.colorScheme.primary) }
                }
                months.chunked(3).forEach { rowMonths ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        rowMonths.forEach { option ->
                            val selected = option == month
                            Surface(onClick = { onSelect(option) }, modifier = Modifier.weight(1f).padding(bottom = SchedulerSpacing.small).heightIn(min = SchedulerSpacing.controlHeight), shape = MaterialTheme.shapes.small, color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant, border = androidx.compose.foundation.BorderStroke(1.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant)) {
                                Box(contentAlignment = Alignment.Center) { Text(option.format(DateTimeFormatter.ofPattern("MMM")), style = MaterialTheme.typography.bodySmall, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium, color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface) }
                            }
                        }
                    }
                }
                TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) { Text("Cancel") }
            }
        }
    }
}

@Composable
private fun WeekPickerDialog(month: YearMonth, weeks: List<Pair<LocalDate, LocalDate>>, selected: LocalDate, onDismiss: () -> Unit, onSelect: (LocalDate) -> Unit) {
    SchedulerDialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Card(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface), border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
            Column(Modifier.padding(16.dp)) {
                Text("Choose a week", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(month.format(DateTimeFormatter.ofPattern("MMMM yyyy")), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 3.dp, bottom = 12.dp))
                weeks.forEachIndexed { index, range ->
                    val active = range.first == selected
                    Surface(onClick = { onSelect(range.first) }, modifier = Modifier.fillMaxWidth().padding(bottom = 7.dp), shape = MaterialTheme.shapes.small, color = if (active) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant, border = androidx.compose.foundation.BorderStroke(1.dp, if (active) MaterialTheme.colorScheme.primary.copy(alpha = .4f) else MaterialTheme.colorScheme.outlineVariant)) {
                        Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("Week ${index + 1}", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                                Text("${range.first.format(DateTimeFormatter.ofPattern("MMM d"))} – ${range.second.format(DateTimeFormatter.ofPattern("MMM d, yyyy"))}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (active) Icon(MaterialSymbol("check"), "Selected week", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                        }
                    }
                }
                TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) { Text("Cancel") }
            }
        }
    }
}

private fun exportWeeks(month: YearMonth): List<Pair<LocalDate, LocalDate>> {
    var monday = firstExportWeek(month)
    val weeks = mutableListOf<Pair<LocalDate, LocalDate>>()
    while (monday <= month.atEndOfMonth()) { weeks += monday to monday.plusDays(6); monday = monday.plusDays(7) }
    return weeks
}

internal fun firstExportWeek(month: YearMonth): LocalDate {
    val first = month.atDay(1)
    return first.minusDays((first.dayOfWeek.value - 1).toLong())
}

internal fun renderSchedulePoster(
    context: android.content.Context,
    congregation: String,
    meetings: List<Meeting>,
    period: String,
    departments: List<Pair<String, String>>
): Bitmap {
    val width = 1080
    val margin = 62f
    val headerHeight = 209f
    val meetingTop = 22f
    val cardHeader = 74f
    val slotHeight = 80f
    // Extra bottom breathing room keeps the last personnel name away from the card rule.
    val columns = departments.ifEmpty { listOf("none" to "No departments configured") }
    val layouts = meetings.map { meeting -> posterSectionRows(columns.map { it.first }, meeting.slots.groupingBy { it.department }.eachCount()) }
    val cardHeights = layouts.map { rows -> cardHeader + rows.sumOf { it.height.toDouble() }.toFloat() }
    val footerHeight = 72f
    val height = (headerHeight + cardHeights.sum() + meetings.size * meetingTop + footerHeight + 24).toInt().coerceAtLeast(800)
    require(height <= 16384 && width.toLong() * height * 4 <= Runtime.getRuntime().maxMemory() / 4) {
        "This weekly card is too large. Reduce the active departments or roles before exporting."
    }
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    // The exported image has a fixed print palette, independent of app appearance.
    val paper = android.graphics.Color.rgb(244, 240, 224)
    val ink = android.graphics.Color.rgb(39, 38, 32)
    val muted = android.graphics.Color.rgb(105, 100, 85)
    val border = android.graphics.Color.rgb(207, 199, 174)
    val accent = android.graphics.Color.rgb(43, 108, 99)
    val bandColors = mapOf(
        java.time.DayOfWeek.MONDAY to android.graphics.Color.rgb(57, 104, 137),
        java.time.DayOfWeek.TUESDAY to android.graphics.Color.rgb(163, 83, 61),
        java.time.DayOfWeek.WEDNESDAY to android.graphics.Color.rgb(46, 113, 102),
        java.time.DayOfWeek.THURSDAY to android.graphics.Color.rgb(75, 103, 78),
        java.time.DayOfWeek.FRIDAY to android.graphics.Color.rgb(111, 101, 49),
        java.time.DayOfWeek.SATURDAY to android.graphics.Color.rgb(157, 112, 56),
        java.time.DayOfWeek.SUNDAY to android.graphics.Color.rgb(156, 126, 52)
    )
    canvas.drawColor(paper)
    fun p(color: Int, size: Float, bold: Boolean = false) = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; textSize = size; typeface = ResourcesCompat.getFont(context, if (bold) R.font.google_sans_bold else R.font.google_sans_regular) }
    val title = p(ink, 43f, true)
    val header = p(android.graphics.Color.WHITE, 22f, true)
    val date = p(android.graphics.Color.WHITE, 18f)
    val deptTitle = p(accent, 19f, true)
    val rolePaint = p(muted, 14f, true)
    val namePaint = p(ink, 19f, true)
    val emptyPaint = p(muted, 19f)
    canvas.drawText("CONGREGATION ASSIGNMENT SCHEDULE", margin, 80f, title)
    val pill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent }
    canvas.drawRoundRect(android.graphics.RectF(margin, 112f, margin + 365f, 160f), 24f, 24f, pill)
    canvas.drawText(period.uppercase(), margin + 20f, 143f, p(android.graphics.Color.WHITE, 17f, true))
    canvas.drawLine(margin, 190f, width - margin, 190f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ink; strokeWidth = 5f })
    var y = headerHeight
    meetings.forEachIndexed { meetingIndex, meeting ->
        val cardHeight = cardHeights[meetingIndex]
        val cardRect = android.graphics.RectF(margin, y, width - margin, y + cardHeight)
        canvas.drawRect(cardRect, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = paper })
        canvas.drawRect(cardRect, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = border; style = Paint.Style.STROKE; strokeWidth = 4f })
        val meetingDay = runCatching { LocalDate.parse(meeting.date).dayOfWeek }.getOrNull()
        val band = bandColors[meetingDay] ?: accent
        canvas.drawRect(margin + 3f, y + 3f, width - margin - 3f, y + cardHeader, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = band })
        canvas.drawText("${meetingTitle(meeting).uppercase()} MEETING", margin + 22f, y + 47f, header)
        val meetingDate = runCatching { LocalDate.parse(meeting.date).format(DateTimeFormatter.ofPattern("MMM d, yyyy")) }.getOrDefault(meeting.date)
        val meta = "$meetingDate · ${prettyTime(meeting.time)}"
        val metaWidth = date.measureText(meta)
        canvas.drawText(meta, width - margin - 22f - metaWidth, y + 46f, date)
        val innerLeft = margin + 24f
        val innerRight = width - margin - 24f
        var sectionTop = y + cardHeader
        layouts[meetingIndex].forEach { section ->
            val colWidth = (innerRight - innerLeft) / section.departments.size
            section.departments.forEachIndexed { index, deptId ->
                val left = innerLeft + index * colWidth
                if (index > 0) canvas.drawLine(left - 16f, sectionTop + 24f, left - 16f, sectionTop + section.height - 24f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = border; strokeWidth = 3f })
                val label = columns.first { it.first == deptId }.second.uppercase().take(22)
                canvas.drawText(label, left, sectionTop + 42f, deptTitle)
                meeting.slots.filter { it.department == deptId }.forEachIndexed { slotIndex, slot ->
                    val slotY = sectionTop + 80f + slotIndex * slotHeight
                    canvas.drawText(slot.label.uppercase().take(28), left, slotY, rolePaint)
                    val person = slot.name?.takeIf { it.isNotBlank() } ?: "—"
                    canvas.drawText(person, left, slotY + 27f, if (person == "—") emptyPaint else namePaint)
                }
            }
            sectionTop += section.height
        }
        y += cardHeight + meetingTop
    }
    val footerY = height - footerHeight
    canvas.drawLine(margin, footerY, width - margin, footerY, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ink; strokeWidth = 4f })
    val footerName = congregation.uppercase()
    val footerPaint = p(muted, 22f, true).apply { letterSpacing = .12f }
    val nameWidth = footerPaint.measureText(footerName)
    val availableWidth = width - 2 * margin
    if (nameWidth > availableWidth) footerPaint.textScaleX = availableWidth / nameWidth
    canvas.drawText(footerName, margin, footerY + 43f, footerPaint)
    return bitmap
}

private fun createPosterShareUri(context: android.content.Context, poster: Bitmap, week: LocalDate): Uri {
    val folder = File(context.cacheDir, "shared-schedules").apply { mkdirs() }
    val file = File(folder, "Congregation-Schedule-${week}.png")
    file.outputStream().use { output -> if (!poster.compress(Bitmap.CompressFormat.PNG, 100, output)) error("Could not create PNG image.") }
    return FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
}
