package app.dayshift.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.dayshift.data.ActiveTimer
import app.dayshift.data.ActivityCategory
import app.dayshift.data.DayShiftJson
import app.dayshift.data.DayTimeSummary
import app.dayshift.data.Evaluation
import app.dayshift.data.ScorecardItem
import app.dayshift.data.ScorecardResponse
import app.dayshift.data.TimeBreakdownItem
import kotlinx.coroutines.delay
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

object TimeColors {
    val Work = Color(0xFF818CF8)        // Indigo
    val Development = Color(0xFF34D399) // Emerald
    val Physical = Color(0xFF38BDF8)    // Sky
    val Maintenance = Color(0xFF2DD4BF) // Teal
    val Personal = Color(0xFFFBBF24)    // Amber (separate from productive)
    val Leisure = Color(0xFFF472B6)     // Pink

    val Productive = Color(0xFF34D399)
    val Unlogged = Color(0xFF252C40)

    fun forCategory(cat: ActivityCategory): Color = when (cat) {
        ActivityCategory.WORK -> Work
        ActivityCategory.DEVELOPMENT -> Development
        ActivityCategory.PHYSICAL -> Physical
        ActivityCategory.MAINTENANCE -> Maintenance
        ActivityCategory.PERSONAL -> Personal
        ActivityCategory.LEISURE -> Leisure
    }

    fun forKey(key: String?): Color =
        ActivityCategory.of(key)?.let { forCategory(it) } ?: DSColors.Muted

    fun forEvalStatus(status: String): Color = when (status) {
        "good" -> DSColors.Green
        "warn" -> DSColors.Amber
        "bad" -> DSColors.Red
        else -> DSColors.Muted
    }
}

@Composable
fun EvaluationBadge(
    evaluation: Evaluation?,
    showImportance: Boolean = true,
) {
    if (evaluation == null) return
    val showLabel = evaluation.label.isNotBlank() && (evaluation.status != "flexible" || evaluation.mode == "weekly_volume")
    val showCore = showImportance && evaluation.importance == "core"
    if (!showLabel && !showCore) return

    Row(
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showCore) {
            Surface(
                color = DSColors.Accent.copy(alpha = 0.16f),
                shape = RoundedCornerShape(5.dp),
            ) {
                Text(
                    "CORE",
                    color = DSColors.Accent,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                )
            }
        }
        if (showLabel) {
            val c = TimeColors.forEvalStatus(evaluation.status)
            Surface(
                color = c.copy(alpha = 0.14f),
                shape = RoundedCornerShape(5.dp),
                border = BorderStroke(1.dp, c.copy(alpha = 0.35f)),
            ) {
                Text(
                    evaluation.label,
                    color = c,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                )
            }
        }
    }
}

@Composable
fun ActivityTimeCard(
    summary: DayTimeSummary,
    activeTimer: ActiveTimer?,
    timezone: String,
    onQuickAdd: (category: String, minutes: Int) -> Unit,
    onOpenCustomLog: (defaultCategory: ActivityCategory) -> Unit,
    onStartTimer: (category: String) -> Unit,
    onStopTimer: (discard: Boolean) -> Unit,
    onDeleteEntry: (id: String) -> Unit,
    onOpenGraphs: () -> Unit,
) {
    var selected by remember { mutableStateOf(ActivityCategory.of(activeTimer?.category) ?: ActivityCategory.LEISURE) }
    var showItems by remember { mutableStateOf(false) }

    val awakeTargetMin = 16 * 60
    val gapMin = (awakeTargetMin - summary.loggedMin).coerceAtLeast(0)

    Card(
        colors = CardDefaults.cardColors(containerColor = DSColors.Card),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, DSColors.Border),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Header row
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "Activity Time",
                        color = DSColors.Text,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        buildString {
                            append("Logged ${DayShiftJson.formatDurationOrZero(summary.loggedMin)}")
                            append(" · Gap ${DayShiftJson.formatDurationOrZero(gapMin)} (16h)")
                        },
                        color = DSColors.Muted,
                        fontSize = 11.sp,
                    )
                }
                Surface(
                    color = DSColors.Accent.copy(alpha = 0.16f),
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, DSColors.Accent.copy(alpha = 0.4f)),
                    modifier = Modifier.clickable(onClick = onOpenGraphs),
                ) {
                    Text(
                        "Graphs ›",
                        color = DSColors.Accent,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    )
                }
            }

            // Compact stacked bar (Productive + Personal + Leisure vs Unlogged gap)
            StackedDayProgressBar(summary = summary, baselineMin = awakeTargetMin)

            // Compact 3-bucket totals line
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                BucketMicroStat("Prod", summary.productiveMin, TimeColors.Productive)
                BucketMicroStat("Leisure", summary.leisureMin, TimeColors.Leisure)
                BucketMicroStat("Personal", summary.personalMin, TimeColors.Personal)
            }

            // Active live timer banner
            if (activeTimer != null) {
                LiveTimerBanner(
                    timer = activeTimer,
                    onStop = { onStopTimer(false) },
                    onDiscard = { onStopTimer(true) },
                )
            }

            // 2x3 Category selector pills
            val rows = ActivityCategory.entries.chunked(3)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                rows.forEach { rowCats ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        rowCats.forEach { cat ->
                            val isSelected = selected == cat
                            val isRunning = activeTimer?.category == cat.key
                            val color = TimeColors.forCategory(cat)
                            val mins = summary.minutesFor(cat)
                            Surface(
                                color = when {
                                    isSelected -> color.copy(alpha = 0.2f)
                                    isRunning -> color.copy(alpha = 0.12f)
                                    else -> DSColors.CardElevated
                                },
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(
                                    1.dp,
                                    if (isSelected || isRunning) color else DSColors.Border,
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .clickable { selected = cat },
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Box(
                                            modifier = Modifier
                                                .size(7.dp)
                                                .clip(CircleShape)
                                                .background(color),
                                        )
                                        Spacer(Modifier.width(5.dp))
                                        Text(
                                            cat.shortLabel,
                                            color = if (isSelected) DSColors.Text else DSColors.Muted,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Text(
                                        if (mins > 0) DayShiftJson.formatDuration(mins) else "0m",
                                        color = if (mins > 0) DSColors.Text else DSColors.Muted.copy(alpha = 0.65f),
                                        fontSize = 11.sp,
                                        fontWeight = if (mins > 0) FontWeight.Bold else FontWeight.Normal,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 1-tap action strip for selected category
            val selColor = TimeColors.forCategory(selected)
            val isSelectedRunning = activeTimer?.category == selected.key
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    color = if (isSelectedRunning) DSColors.Red.copy(alpha = 0.2f) else selColor.copy(alpha = 0.22f),
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, if (isSelectedRunning) DSColors.Red else selColor),
                    modifier = Modifier.clickable {
                        if (isSelectedRunning) onStopTimer(false) else onStartTimer(selected.key)
                    },
                ) {
                    Text(
                        when {
                            isSelectedRunning -> "■ Stop"
                            activeTimer != null -> "▶ Switch"
                            else -> "▶ Start"
                        },
                        color = if (isSelectedRunning) DSColors.Red else selColor,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }

                listOf(15 to "+15m", 30 to "+30m", 60 to "+1h", 120 to "+2h").forEach { (mins, label) ->
                    Surface(
                        color = DSColors.CardElevated,
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, DSColors.Border),
                        modifier = Modifier.clickable { onQuickAdd(selected.key, mins) },
                    ) {
                        Text(
                            label,
                            color = DSColors.Text,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                        )
                    }
                }

                Surface(
                    color = DSColors.CardElevated,
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, DSColors.Border),
                    modifier = Modifier.clickable { onOpenCustomLog(selected) },
                ) {
                    Text(
                        "Custom",
                        color = DSColors.Muted,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                    )
                }
            }

            // Expandable today breakdown list
            if (summary.items.isNotEmpty()) {
                Text(
                    if (showItems) "▾ Hide today's breakdown (${summary.items.size})"
                    else "▸ Today's breakdown (${summary.items.size})",
                    color = DSColors.Muted,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier
                        .clickable { showItems = !showItems }
                        .padding(top = 2.dp),
                )
                if (showItems) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        summary.items.forEach { item ->
                            TimeItemRow(
                                item = item,
                                timezone = timezone,
                                onDelete = if (item.source == "entry") ({ onDeleteEntry(item.id) }) else null,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BucketMicroStat(label: String, minutes: Int, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(color),
        )
        Spacer(Modifier.width(5.dp))
        Text(label, color = DSColors.Muted, fontSize = 11.sp)
        Spacer(Modifier.width(4.dp))
        Text(
            DayShiftJson.formatDurationOrZero(minutes),
            color = DSColors.Text,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun StackedDayProgressBar(summary: DayTimeSummary, baselineMin: Int) {
    val denom = max(baselineMin, summary.loggedMin).coerceAtLeast(1).toFloat()
    val prodFrac = summary.productiveMin / denom
    val persFrac = summary.personalMin / denom
    val leisFrac = summary.leisureMin / denom

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(9.dp)
            .clip(RoundedCornerShape(5.dp)),
    ) {
        drawRect(color = TimeColors.Unlogged, size = size)
        var x = 0f
        if (prodFrac > 0f) {
            val w = size.width * prodFrac
            drawRect(color = TimeColors.Productive, topLeft = Offset(x, 0f), size = Size(w, size.height))
            x += w
        }
        if (persFrac > 0f) {
            val w = size.width * persFrac
            drawRect(color = TimeColors.Personal, topLeft = Offset(x, 0f), size = Size(w, size.height))
            x += w
        }
        if (leisFrac > 0f) {
            val w = size.width * leisFrac
            drawRect(color = TimeColors.Leisure, topLeft = Offset(x, 0f), size = Size(w, size.height))
        }
    }
}

@Composable
fun LiveTimerBanner(
    timer: ActiveTimer,
    onStop: () -> Unit,
    onDiscard: () -> Unit,
) {
    var elapsedMin by remember(timer.startedAt) {
        mutableIntStateOf(DayShiftJson.elapsedMinutesSince(timer.startedAt))
    }
    LaunchedEffect(timer.startedAt) {
        while (true) {
            elapsedMin = DayShiftJson.elapsedMinutesSince(timer.startedAt)
            delay(15_000L)
        }
    }
    val cat = ActivityCategory.of(timer.category)
    val color = TimeColors.forKey(timer.category)

    Surface(
        color = color.copy(alpha = 0.14f),
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, color.copy(alpha = 0.5f)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(color),
            )
            Spacer(Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    "Running: ${cat?.label ?: timer.category}",
                    color = DSColors.Text,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    "${DayShiftJson.formatDurationOrZero(elapsedMin)} elapsed" +
                        if (timer.note.isNotBlank()) " · ${timer.note}" else "",
                    color = color,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Surface(
                color = color,
                shape = RoundedCornerShape(7.dp),
                modifier = Modifier.clickable(onClick = onStop),
            ) {
                Text(
                    "Stop & Log",
                    color = DSColors.Bg,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                )
            }
            Spacer(Modifier.width(6.dp))
            Text(
                "×",
                color = DSColors.Muted,
                fontSize = 16.sp,
                modifier = Modifier
                    .clickable(onClick = onDiscard)
                    .padding(horizontal = 4.dp),
            )
        }
    }
}

@Composable
private fun TimeItemRow(
    item: TimeBreakdownItem,
    timezone: String,
    onDelete: (() -> Unit)?,
) {
    val color = TimeColors.forKey(item.category)
    val catLabel = ActivityCategory.of(item.category)?.shortLabel ?: item.category
    val timeStr = DayShiftJson.formatLocalTime(item.loggedAt, timezone)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(color),
        )
        Spacer(Modifier.width(7.dp))
        Text(
            catLabel,
            color = color,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.width(58.dp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            item.label,
            color = DSColors.Text,
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (item.source != "entry") {
            Text(
                item.source,
                color = DSColors.Muted.copy(alpha = 0.7f),
                fontSize = 10.sp,
                modifier = Modifier.padding(end = 6.dp),
            )
        } else if (timeStr.isNotBlank()) {
            Text(
                timeStr,
                color = DSColors.Muted,
                fontSize = 10.sp,
                modifier = Modifier.padding(end = 6.dp),
            )
        }
        Text(
            DayShiftJson.formatDuration(item.durationMin),
            color = DSColors.Amber,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
        )
        if (onDelete != null) {
            Text(
                "×",
                color = DSColors.Muted,
                fontSize = 15.sp,
                modifier = Modifier
                    .clickable(onClick = onDelete)
                    .padding(start = 8.dp, end = 2.dp),
            )
        }
    }
}

@Composable
fun LogTimeDialog(
    initialCategory: ActivityCategory,
    onDismiss: () -> Unit,
    onSave: (category: String, minutes: Int, note: String) -> Unit,
) {
    var category by remember(initialCategory) { mutableStateOf(initialCategory) }
    var minutesText by remember { mutableStateOf("30") }
    var note by remember { mutableStateOf("") }
    val parsedMin = minutesText.trim().toIntOrNull()
    val valid = parsedMin != null && parsedMin in 1..1440

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = DSColors.Card,
        title = { Text("Log Activity Time", color = DSColors.Text) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                ActivityCategory.entries.chunked(3).forEach { rowCats ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        rowCats.forEach { cat ->
                            val active = category == cat
                            val c = TimeColors.forCategory(cat)
                            Surface(
                                color = if (active) c.copy(alpha = 0.22f) else DSColors.CardElevated,
                                shape = RoundedCornerShape(8.dp),
                                border = BorderStroke(1.dp, if (active) c else DSColors.Border),
                                modifier = Modifier
                                    .weight(1f)
                                    .clickable { category = cat },
                            ) {
                                Text(
                                    cat.shortLabel,
                                    color = if (active) c else DSColors.Muted,
                                    fontSize = 12.sp,
                                    fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                                    maxLines = 1,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 7.dp),
                                )
                            }
                        }
                    }
                }
                Text(category.examples, color = DSColors.Muted, fontSize = 11.sp)
                OutlinedTextField(
                    value = minutesText,
                    onValueChange = { minutesText = it },
                    label = { Text("Duration (minutes)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    listOf(15, 30, 45, 60, 120).forEach { preset ->
                        val active = parsedMin == preset
                        Surface(
                            color = if (active) DSColors.Accent.copy(alpha = 0.2f) else DSColors.CardElevated,
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(1.dp, if (active) DSColors.Accent else DSColors.Border),
                            modifier = Modifier.clickable { minutesText = preset.toString() },
                        ) {
                            Text(
                                DayShiftJson.formatDuration(preset),
                                color = if (active) DSColors.Accent else DSColors.Muted,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it },
                    label = { Text("Note (optional)") },
                    placeholder = { Text("e.g. Manhwa, MEXT draft, Frog refactor") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { if (valid && parsedMin != null) onSave(category.key, parsedMin, note) },
                enabled = valid,
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel", color = DSColors.Muted) }
        },
    )
}

@Composable
fun TimeGraphsScreen(
    vm: MainViewModel,
    onClose: () -> Unit,
    onLogTime: () -> Unit,
) {
    var activeTab by remember { mutableIntStateOf(0) } // 0 = Time Graphs, 1 = Weekly Scorecard
    var selectedRange by remember { mutableIntStateOf(vm.timeStatsDays) }
    var baselineHours by remember { mutableIntStateOf(16) } // 16h awake or 24h full day
    var selectedDayIndex by remember { mutableIntStateOf(-1) }

    LaunchedEffect(selectedRange) {
        vm.loadTimeStats(selectedRange)
        selectedDayIndex = -1
    }
    LaunchedEffect(activeTab) {
        if (activeTab == 1) vm.loadScorecard()
    }

    val stats = vm.timeStats
    val days = stats?.days.orEmpty()
    val totals = stats?.totals ?: DayTimeSummary()
    val dayCount = days.size.coerceAtLeast(1)
    val baselineMin = baselineHours * 60

    val avgLogged = (totals.loggedMin.toFloat() / dayCount).roundToInt()
    val avgGap = ((baselineMin * dayCount - totals.loggedMin).coerceAtLeast(0).toFloat() / dayCount).roundToInt()
    val avgProd = (totals.productiveMin.toFloat() / dayCount).roundToInt()
    val avgLeis = (totals.leisureMin.toFloat() / dayCount).roundToInt()
    val avgPers = (totals.personalMin.toFloat() / dayCount).roundToInt()
    val loggedDenom = totals.loggedMin.coerceAtLeast(1)

    Scaffold(containerColor = DSColors.Bg) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .statusBarsPadding()
                .navigationBarsPadding(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Top bar
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Surface(
                        color = DSColors.CardElevated,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, DSColors.Border),
                        modifier = Modifier.clickable(onClick = onClose),
                    ) {
                        Text(
                            "‹ Back",
                            color = DSColors.Text,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    Text(
                        if (activeTab == 0) "Time & Graphs" else "Weekly Scorecard",
                        color = DSColors.Text,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f),
                    )
                    if (activeTab == 0) {
                        Surface(
                            color = DSColors.Accent.copy(alpha = 0.18f),
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, DSColors.Accent.copy(alpha = 0.5f)),
                            modifier = Modifier.clickable(onClick = onLogTime),
                        ) {
                            Text(
                                "+ Time",
                                color = DSColors.Accent,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                            )
                        }
                        Spacer(Modifier.width(6.dp))
                    }
                    Surface(
                        color = DSColors.CardElevated,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, DSColors.Border),
                        modifier = Modifier.clickable {
                            if (activeTab == 0) vm.loadTimeStats(selectedRange) else vm.loadScorecard()
                        },
                    ) {
                        val busy = if (activeTab == 0) vm.isLoadingTimeStats else vm.isLoadingScorecard
                        Text(
                            if (busy) "…" else "↻",
                            color = DSColors.Text,
                            fontSize = 14.sp,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        )
                    }
                }
            }

            // Tab switcher: Time Graphs | Weekly Scorecard
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf(0 to "Time Graphs", 1 to "Weekly Scorecard").forEach { (idx, title) ->
                        val active = activeTab == idx
                        Surface(
                            color = if (active) DSColors.Accent.copy(alpha = 0.2f) else DSColors.Card,
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, if (active) DSColors.Accent else DSColors.Border),
                            modifier = Modifier
                                .weight(1f)
                                .clickable { activeTab = idx },
                        ) {
                            Box(
                                modifier = Modifier.padding(vertical = 8.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    title,
                                    color = if (active) DSColors.Accent else DSColors.Muted,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }
                }
            }

            if (activeTab == 1) {
                val sc = vm.scorecard
                if (sc == null && vm.isLoadingScorecard) {
                    item {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 48.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(color = DSColors.Accent)
                        }
                    }
                } else if (sc != null) {
                    item { ScorecardOverviewCard(sc) }
                    val tiers = listOf(
                        Triple("core", "CORE (3× weight)", DSColors.Accent),
                        Triple("standard", "STANDARD (2× weight)", DSColors.Text),
                        Triple("optional", "OPTIONAL / FLEXIBLE", DSColors.Muted),
                    )
                    tiers.forEach { (tierKey, tierLabel, tierColor) ->
                        val tierItems = sc.items.filter { it.evaluation.importance == tierKey }
                        if (tierItems.isNotEmpty()) {
                            item(key = "tier_$tierKey") {
                                ScorecardTierCard(
                                    title = tierLabel,
                                    titleColor = tierColor,
                                    items = tierItems,
                                )
                            }
                        }
                    }
                    item { Spacer(Modifier.height(36.dp)) }
                }
                return@LazyColumn
            }

            // Range + day baseline selectors
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    listOf(1 to "Today", 7 to "7D", 14 to "14D", 30 to "30D").forEach { (d, label) ->
                        val active = selectedRange == d
                        Surface(
                            color = if (active) DSColors.Accent.copy(alpha = 0.22f) else DSColors.Card,
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(1.dp, if (active) DSColors.Accent else DSColors.Border),
                            modifier = Modifier.clickable { selectedRange = d },
                        ) {
                            Text(
                                label,
                                color = if (active) DSColors.Accent else DSColors.Muted,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                            )
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    Surface(
                        color = DSColors.Card,
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, DSColors.Border),
                        modifier = Modifier.clickable {
                            baselineHours = if (baselineHours == 16) 24 else 16
                        },
                    ) {
                        Text(
                            "Gap vs ${baselineHours}h",
                            color = DSColors.Muted,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                        )
                    }
                }
            }

            // Active timer if running
            val running = stats?.activeTimer ?: vm.snapshot?.activeTimer
            if (running != null) {
                item {
                    LiveTimerBanner(
                        timer = running,
                        onStop = { vm.stopTimer(discard = false) },
                        onDiscard = { vm.stopTimer(discard = true) },
                    )
                }
            }

            if (stats == null && vm.isLoadingTimeStats) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 48.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(color = DSColors.Accent)
                    }
                }
            } else {
                // 2x2 Summary KPI cards
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            KpiCard(
                                title = if (selectedRange == 1) "Logged Today" else "Logged / Day",
                                primary = DayShiftJson.formatDurationOrZero(avgLogged),
                                sub = "Unlogged gap: ${DayShiftJson.formatDurationOrZero(avgGap)} (${((avgLogged * 100f) / baselineMin).roundToInt()}%)",
                                accent = DSColors.Accent,
                                modifier = Modifier.weight(1f),
                            )
                            KpiCard(
                                title = "Productive",
                                primary = DayShiftJson.formatDurationOrZero(if (selectedRange == 1) totals.productiveMin else avgProd),
                                sub = "${((totals.productiveMin * 100f) / loggedDenom).roundToInt()}% of logged" +
                                    if (selectedRange > 1) " · ${DayShiftJson.formatDurationOrZero(totals.productiveMin)} tot" else "",
                                accent = TimeColors.Productive,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            KpiCard(
                                title = "Leisure",
                                primary = DayShiftJson.formatDurationOrZero(if (selectedRange == 1) totals.leisureMin else avgLeis),
                                sub = "${((totals.leisureMin * 100f) / loggedDenom).roundToInt()}% of logged" +
                                    if (selectedRange > 1) " · ${DayShiftJson.formatDurationOrZero(totals.leisureMin)} tot" else "",
                                accent = TimeColors.Leisure,
                                modifier = Modifier.weight(1f),
                            )
                            KpiCard(
                                title = "Personal",
                                primary = DayShiftJson.formatDurationOrZero(if (selectedRange == 1) totals.personalMin else avgPers),
                                sub = "${((totals.personalMin * 100f) / loggedDenom).roundToInt()}% · not in productive",
                                accent = TimeColors.Personal,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }

                // Graph 1: Daily Logged vs Unlogged Gap (Stacked Bar Chart)
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = DSColors.Card),
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.dp, DSColors.Border),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        "Logged vs Unlogged Gap",
                                        color = DSColors.Text,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Bold,
                                    )
                                    Text(
                                        "Full bar = ${baselineHours}h · tap any day to inspect",
                                        color = DSColors.Muted,
                                        fontSize = 11.sp,
                                    )
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                LegendDot("Productive", TimeColors.Productive)
                                LegendDot("Personal", TimeColors.Personal)
                                LegendDot("Leisure", TimeColors.Leisure)
                                LegendDot("Gap", TimeColors.Unlogged)
                            }
                            LoggedVsGapBarChart(
                                days = days,
                                baselineMin = baselineMin,
                                selectedIndex = selectedDayIndex,
                                onSelectDay = { idx ->
                                    selectedDayIndex = if (selectedDayIndex == idx) -1 else idx
                                },
                            )
                            val inspected = days.getOrNull(selectedDayIndex) ?: days.lastOrNull()
                            if (inspected != null) {
                                val dayGap = (baselineMin - inspected.loggedMin).coerceAtLeast(0)
                                Surface(
                                    color = DSColors.CardElevated,
                                    shape = RoundedCornerShape(10.dp),
                                    border = BorderStroke(1.dp, DSColors.Border),
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(10.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Text(
                                            "${DayShiftJson.formatLogicalDate(inspected.logicalDate)} · Logged ${DayShiftJson.formatDurationOrZero(inspected.loggedMin)} · Gap ${DayShiftJson.formatDurationOrZero(dayGap)}",
                                            color = DSColors.Text,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                        Text(
                                            "Productive ${DayShiftJson.formatDurationOrZero(inspected.productiveMin)} · " +
                                                "Leisure ${DayShiftJson.formatDurationOrZero(inspected.leisureMin)} · " +
                                                "Personal ${DayShiftJson.formatDurationOrZero(inspected.personalMin)}",
                                            color = DSColors.Muted,
                                            fontSize = 11.sp,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Graph 2: Productive vs Leisure vs Personal Trend
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = DSColors.Card),
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.dp, DSColors.Border),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                if (days.size > 1) "Productive vs Leisure Trend" else "Today's Balance",
                                color = DSColors.Text,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                "Productive = Work + Dev + Physical + Maintenance (Personal excluded)",
                                color = DSColors.Muted,
                                fontSize = 11.sp,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                LegendDot("Productive (${DayShiftJson.formatDurationOrZero(avgProd)}/d)", TimeColors.Productive)
                                LegendDot("Leisure (${DayShiftJson.formatDurationOrZero(avgLeis)}/d)", TimeColors.Leisure)
                                LegendDot("Personal (${DayShiftJson.formatDurationOrZero(avgPers)}/d)", TimeColors.Personal)
                            }
                            if (days.size > 1) {
                                ProductiveVsLeisureLineChart(days = days)
                            } else {
                                val todaySum = days.firstOrNull() ?: totals
                                val maxVal = maxOf(todaySum.productiveMin, todaySum.leisureMin, todaySum.personalMin, 60)
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    HorizontalMetricBar("Productive", todaySum.productiveMin, maxVal, TimeColors.Productive)
                                    HorizontalMetricBar("Leisure", todaySum.leisureMin, maxVal, TimeColors.Leisure)
                                    HorizontalMetricBar("Personal interests", todaySum.personalMin, maxVal, TimeColors.Personal)
                                }
                            }
                        }
                    }
                }

                // Graph 3: Category Breakdown (Donut + 6-category bars)
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = DSColors.Card),
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.dp, DSColors.Border),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text(
                                "Category Breakdown",
                                color = DSColors.Text,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(16.dp),
                            ) {
                                CategoryDonutChart(
                                    totals = totals,
                                    modifier = Modifier.size(128.dp),
                                )
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        "Total Logged: ${DayShiftJson.formatDurationOrZero(totals.loggedMin)}",
                                        color = DSColors.Text,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold,
                                    )
                                    val prodPct = if (totals.loggedMin > 0) (totals.productiveMin * 100f / totals.loggedMin).roundToInt() else 0
                                    val leisPct = if (totals.loggedMin > 0) (totals.leisureMin * 100f / totals.loggedMin).roundToInt() else 0
                                    val persPct = if (totals.loggedMin > 0) (totals.personalMin * 100f / totals.loggedMin).roundToInt() else 0
                                    Text("Productive: $prodPct%", color = TimeColors.Productive, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                    Text("Leisure: $leisPct%", color = TimeColors.Leisure, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                    Text("Personal: $persPct%", color = TimeColors.Personal, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                }
                            }

                            HorizontalDivider(color = DSColors.Border)
                            Text("PRODUCTIVE", color = TimeColors.Productive, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            val maxCatMin = ActivityCategory.entries.maxOf { totals.minutesFor(it) }.coerceAtLeast(1)
                            ActivityCategory.entries.filter { it.isProductive }.forEach { cat ->
                                val mins = totals.minutesFor(cat)
                                val pct = if (totals.loggedMin > 0) (mins * 100f / totals.loggedMin).roundToInt() else 0
                                HorizontalMetricBar(
                                    label = cat.label,
                                    minutes = mins,
                                    maxMinutes = maxCatMin,
                                    color = TimeColors.forCategory(cat),
                                    suffix = " ($pct%)",
                                )
                            }

                            HorizontalDivider(color = DSColors.Border)
                            Text("NON-PRODUCTIVE", color = DSColors.Muted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            ActivityCategory.entries.filter { !it.isProductive }.forEach { cat ->
                                val mins = totals.minutesFor(cat)
                                val pct = if (totals.loggedMin > 0) (mins * 100f / totals.loggedMin).roundToInt() else 0
                                HorizontalMetricBar(
                                    label = cat.label,
                                    minutes = mins,
                                    maxMinutes = maxCatMin,
                                    color = TimeColors.forCategory(cat),
                                    suffix = " ($pct%)",
                                )
                            }
                        }
                    }
                }

                item { Spacer(Modifier.height(36.dp)) }
            }
        }
    }
}

@Composable
private fun KpiCard(
    title: String,
    primary: String,
    sub: String,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(containerColor = DSColors.Card),
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, DSColors.Border),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(title, color = DSColors.Muted, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            Text(primary, color = accent, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Text(sub, color = DSColors.Muted, fontSize = 10.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun LegendDot(label: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(color),
        )
        Spacer(Modifier.width(4.dp))
        Text(label, color = DSColors.Muted, fontSize = 10.sp)
    }
}

@Composable
private fun LoggedVsGapBarChart(
    days: List<DayTimeSummary>,
    baselineMin: Int,
    selectedIndex: Int,
    onSelectDay: (Int) -> Unit,
) {
    if (days.isEmpty()) {
        Text("No data yet", color = DSColors.Muted, fontSize = 12.sp)
        return
    }
    val maxScaleMin = max(baselineMin, days.maxOf { it.loggedMin }).coerceAtLeast(60)
    val dash = PathEffect.dashPathEffect(floatArrayOf(8f, 8f), 0f)
    val gridSteps = if (baselineMin >= 1440) listOf(6, 12, 18, 24) else listOf(4, 8, 12, 16)

    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(175.dp),
        ) {
            // Y-axis hour labels
            Column(
                modifier = Modifier
                    .width(28.dp)
                    .height(175.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                gridSteps.reversed().forEach { h ->
                    Text("${h}h", color = DSColors.Muted, fontSize = 9.sp)
                }
                Text("0h", color = DSColors.Muted, fontSize = 9.sp)
            }

            Canvas(
                modifier = Modifier
                    .weight(1f)
                    .height(175.dp)
                    .pointerInput(days) {
                        detectTapGestures { offset ->
                            if (days.isNotEmpty()) {
                                val slotW = size.width.toFloat() / days.size
                                val idx = (offset.x / slotW).toInt().coerceIn(0, days.lastIndex)
                                onSelectDay(idx)
                            }
                        }
                    },
            ) {
                val h = size.height
                val w = size.width
                // Reference horizontal lines
                gridSteps.forEach { hrs ->
                    val y = h * (1f - (hrs * 60f) / maxScaleMin.toFloat())
                    if (y in 0f..h) {
                        drawLine(
                            color = DSColors.Border,
                            start = Offset(0f, y),
                            end = Offset(w, y),
                            strokeWidth = 1f,
                            pathEffect = dash,
                        )
                    }
                }
                val n = days.size
                val slotW = w / n.toFloat()
                val barW = (slotW * if (n > 16) 0.68f else 0.58f).coerceIn(4f, 38f)

                days.forEachIndexed { idx, day ->
                    val left = idx * slotW + (slotW - barW) / 2f
                    val baseH = (baselineMin.toFloat() / maxScaleMin) * h
                    // Unlogged gap backdrop up to baseline
                    drawRoundRect(
                        color = TimeColors.Unlogged,
                        topLeft = Offset(left, h - baseH),
                        size = Size(barW, baseH),
                        cornerRadius = CornerRadius(4f, 4f),
                    )

                    // Stacked logged segments from bottom up
                    var curBottom = h
                    val segs = listOf(
                        day.productiveMin to TimeColors.Productive,
                        day.personalMin to TimeColors.Personal,
                        day.leisureMin to TimeColors.Leisure,
                    )
                    segs.forEach { (mins, color) ->
                        if (mins > 0) {
                            val segH = ((mins.toFloat() / maxScaleMin) * h).coerceAtLeast(2f)
                            drawRect(
                                color = color,
                                topLeft = Offset(left, (curBottom - segH).coerceAtLeast(0f)),
                                size = Size(barW, segH.coerceAtMost(curBottom)),
                            )
                            curBottom -= segH
                        }
                    }

                    if (idx == selectedIndex) {
                        drawRoundRect(
                            color = DSColors.Text.copy(alpha = 0.7f),
                            topLeft = Offset(left - 1.5f, h - baseH - 1.5f),
                            size = Size(barW + 3f, baseH + 3f),
                            cornerRadius = CornerRadius(5f, 5f),
                            style = Stroke(width = 2f),
                        )
                    }
                }
            }
        }

        // X-axis labels
        Spacer(Modifier.height(4.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 28.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            val step = when {
                days.size <= 7 -> 1
                days.size <= 14 -> 2
                else -> 5
            }
            days.forEachIndexed { idx, day ->
                if (idx % step == 0 || idx == days.lastIndex) {
                    Text(
                        shortDayLabel(day.logicalDate, days.size <= 7),
                        color = if (idx == selectedIndex) DSColors.Text else DSColors.Muted,
                        fontSize = 9.sp,
                        fontWeight = if (idx == selectedIndex) FontWeight.Bold else FontWeight.Normal,
                    )
                }
            }
        }
    }
}

@Composable
private fun ProductiveVsLeisureLineChart(days: List<DayTimeSummary>) {
    val peakMin = days.maxOfOrNull { maxOf(it.productiveMin, it.leisureMin, it.personalMin) } ?: 60
    val maxHours = max(2, ((peakMin + 59) / 60).coerceAtLeast(2))
    val maxScaleMin = maxHours * 60f
    val dash = PathEffect.dashPathEffect(floatArrayOf(8f, 8f), 0f)

    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(155.dp),
        ) {
            Column(
                modifier = Modifier
                    .width(28.dp)
                    .height(155.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("${maxHours}h", color = DSColors.Muted, fontSize = 9.sp)
                Text("${maxHours / 2}h", color = DSColors.Muted, fontSize = 9.sp)
                Text("0h", color = DSColors.Muted, fontSize = 9.sp)
            }

            Canvas(
                modifier = Modifier
                    .weight(1f)
                    .height(155.dp),
            ) {
                val h = size.height
                val w = size.width
                val padY = 8f
                val usableH = (h - padY * 2).coerceAtLeast(1f)

                listOf(0f, 0.5f, 1f).forEach { frac ->
                    val y = padY + usableH * frac
                    drawLine(
                        color = DSColors.Border,
                        start = Offset(0f, y),
                        end = Offset(w, y),
                        strokeWidth = 1f,
                        pathEffect = dash,
                    )
                }

                val stepX = if (days.size > 1) w / (days.size - 1).toFloat() else w

                fun drawSeries(values: List<Int>, color: Color) {
                    val path = Path()
                    values.forEachIndexed { i, mins ->
                        val x = i * stepX
                        val y = padY + usableH * (1f - (mins / maxScaleMin).coerceIn(0f, 1f))
                        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                    }
                    drawPath(
                        path = path,
                        color = color,
                        style = Stroke(width = 4f, cap = StrokeCap.Round, join = StrokeJoin.Round),
                    )
                    if (days.size <= 16) {
                        values.forEachIndexed { i, mins ->
                            val x = i * stepX
                            val y = padY + usableH * (1f - (mins / maxScaleMin).coerceIn(0f, 1f))
                            drawCircle(color = DSColors.Card, radius = 6f, center = Offset(x, y))
                            drawCircle(color = color, radius = 4f, center = Offset(x, y))
                        }
                    }
                }

                drawSeries(days.map { it.personalMin }, TimeColors.Personal)
                drawSeries(days.map { it.leisureMin }, TimeColors.Leisure)
                drawSeries(days.map { it.productiveMin }, TimeColors.Productive)
            }
        }

        Spacer(Modifier.height(4.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 28.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(shortDayLabel(days.first().logicalDate, false), color = DSColors.Muted, fontSize = 9.sp)
            if (days.size >= 3) {
                Text(shortDayLabel(days[days.size / 2].logicalDate, false), color = DSColors.Muted, fontSize = 9.sp)
            }
            Text(shortDayLabel(days.last().logicalDate, false), color = DSColors.Muted, fontSize = 9.sp)
        }
    }
}

@Composable
private fun CategoryDonutChart(
    totals: DayTimeSummary,
    modifier: Modifier = Modifier,
) {
    val total = totals.loggedMin
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val strokeW = 20.dp.toPx()
            val inset = strokeW / 2f
            val arcSize = Size(size.width - strokeW, size.height - strokeW)
            val topLeft = Offset(inset, inset)
            if (total <= 0) {
                drawArc(
                    color = TimeColors.Unlogged,
                    startAngle = 0f,
                    sweepAngle = 360f,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = strokeW),
                )
                return@Canvas
            }
            var start = -90f
            ActivityCategory.entries.forEach { cat ->
                val mins = totals.minutesFor(cat)
                if (mins > 0) {
                    val sweep = (mins.toFloat() / total.toFloat()) * 360f
                    drawArc(
                        color = TimeColors.forCategory(cat),
                        startAngle = start,
                        sweepAngle = (sweep - 1.5f).coerceAtLeast(1f),
                        useCenter = false,
                        topLeft = topLeft,
                        size = arcSize,
                        style = Stroke(width = strokeW, cap = StrokeCap.Butt),
                    )
                    start += sweep
                }
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                DayShiftJson.formatDurationOrZero(total),
                color = DSColors.Text,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
            )
            Text("logged", color = DSColors.Muted, fontSize = 10.sp)
        }
    }
}

@Composable
private fun HorizontalMetricBar(
    label: String,
    minutes: Int,
    maxMinutes: Int,
    color: Color,
    suffix: String = "",
) {
    val frac = (minutes.toFloat() / maxMinutes.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(color),
            )
            Spacer(Modifier.width(7.dp))
            Text(label, color = DSColors.Text, fontSize = 12.sp, modifier = Modifier.weight(1f))
            Text(
                "${DayShiftJson.formatDurationOrZero(minutes)}$suffix",
                color = if (minutes > 0) DSColors.Text else DSColors.Muted,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(TimeColors.Unlogged),
        ) {
            if (frac > 0f) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(frac)
                        .height(6.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(color),
                )
            }
        }
    }
}

private fun shortDayLabel(isoDate: String, useWeekday: Boolean): String = runCatching {
    val d = LocalDate.parse(isoDate)
    if (useWeekday) d.format(DateTimeFormatter.ofPattern("EEE", Locale.US))
    else d.format(DateTimeFormatter.ofPattern("d", Locale.US))
}.getOrDefault(isoDate.takeLast(2))

@Composable
private fun ScorecardOverviewCard(sc: ScorecardResponse) {
    val score = sc.overallScore
    val ringColor = when {
        score == null -> DSColors.Muted
        score >= 80 -> DSColors.Green
        score >= 55 -> DSColors.Amber
        else -> DSColors.Red
    }
    Card(
        colors = CardDefaults.cardColors(containerColor = DSColors.Card),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, DSColors.Border),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Box(modifier = Modifier.size(92.dp), contentAlignment = Alignment.Center) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val strokeW = 10.dp.toPx()
                    val inset = strokeW / 2f
                    val arcSize = Size(size.width - strokeW, size.height - strokeW)
                    val topLeft = Offset(inset, inset)
                    drawArc(
                        color = TimeColors.Unlogged,
                        startAngle = 0f,
                        sweepAngle = 360f,
                        useCenter = false,
                        topLeft = topLeft,
                        size = arcSize,
                        style = Stroke(width = strokeW),
                    )
                    if (score != null && score > 0) {
                        drawArc(
                            color = ringColor,
                            startAngle = -90f,
                            sweepAngle = (score.coerceIn(0, 100) / 100f) * 360f,
                            useCenter = false,
                            topLeft = topLeft,
                            size = arcSize,
                            style = Stroke(width = strokeW, cap = StrokeCap.Round),
                        )
                    }
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        score?.toString() ?: "—",
                        color = ringColor,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Text("7d score", color = DSColors.Muted, fontSize = 9.sp)
                }
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Text("Rolling 7-Day Health", color = DSColors.Text, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                Text(
                    buildString {
                        append("Core: ${sc.coreScore?.let { "$it%" } ?: "—"}")
                        append("  ·  Standard: ${sc.standardScore?.let { "$it%" } ?: "—"}")
                    },
                    color = DSColors.Muted,
                    fontSize = 12.sp,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("✓ ${sc.goodCount}", color = DSColors.Green, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Text("⚠ ${sc.warnCount}", color = DSColors.Amber, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Text("✗ ${sc.badCount}", color = DSColors.Red, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Text("~ ${sc.flexibleCount}", color = DSColors.Muted, fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
private fun ScorecardTierCard(
    title: String,
    titleColor: Color,
    items: List<ScorecardItem>,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = DSColors.Card),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, DSColors.Border),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(title, color = titleColor, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            items.forEachIndexed { idx, item ->
                if (idx > 0) HorizontalDivider(color = DSColors.Border.copy(alpha = 0.6f))
                val ev = item.evaluation
                val c = TimeColors.forEvalStatus(ev.status)
                val modeTag = when (ev.mode) {
                    "weekly_budget" -> "Weekly budget"
                    "weekly_volume" -> "Weekly volume"
                    "daily_strict" -> "Daily strict"
                    "cadence" -> "Cadence"
                    else -> "Flexible"
                }
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                item.name,
                                color = DSColors.Text,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                "$modeTag · ${ev.detail}",
                                color = DSColors.Muted,
                                fontSize = 11.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Surface(
                            color = c.copy(alpha = 0.14f),
                            shape = RoundedCornerShape(7.dp),
                            border = BorderStroke(1.dp, c.copy(alpha = 0.4f)),
                        ) {
                            Text(
                                ev.label.ifBlank { ev.status },
                                color = c,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                            )
                        }
                    }
                    if (ev.score != null) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(5.dp)
                                .clip(RoundedCornerShape(3.dp))
                                .background(TimeColors.Unlogged),
                        ) {
                            val frac = (ev.score.coerceIn(0, 100) / 100f)
                            if (frac > 0f) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(frac)
                                        .height(5.dp)
                                        .clip(RoundedCornerShape(3.dp))
                                        .background(c),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
