package com.pup.seenior.ui.demo

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pup.seenior.baseline.BaselineUpdater
import com.pup.seenior.database.SeniorAppDatabase
import com.pup.seenior.database.entities.Baseline
import com.pup.seenior.database.entities.DailyAggregate
import com.pup.seenior.detection.IsolationForestDetector
import com.pup.seenior.ui.theme.SeniorColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** What the Routine data tab shows: read straight off the phone, nothing is sent anywhere. */
data class RoutineData(
    val aggregates: List<DailyAggregate>,
    val baselines: List<Baseline>
)

private val BLOCK_ORDER = listOf("morning", "afternoon", "evening", "night")
private val BLOCK_LABEL = mapOf("morning" to "Morning", "afternoon" to "Afternoon", "evening" to "Evening", "night" to "Night")

/** Feature rows in the baseline table, with how to print a value of each. */
private val FEATURES = listOf(
    "movement_score" to "Movement",
    "inactivity_duration" to "Inactive (min)",
    "screen_idle_duration" to "Screen idle (min)",
    "screen_unlock_count" to "Unlocks",
    "step_count" to "Steps"
)

private val HeaderBg = Color(0xFFE4F1E2)
private val ZebraBg = Color(0xFFF7F9F6)
private val FlagBg = Color(0xFFFDE8E6)
private val LineColor = Color(0xFFDCE3D9)

/**
 * Read-only view of the on-device history the detection engine actually uses: the per-day,
 * per-time-block summaries (`Daily_Aggregates`) and the learned fingerprint (`Baseline`).
 * The 5-minute `Sensor_Data` rows are purged each night once rolled up, so they are not here.
 *
 * Both tables follow the database live (Room re-emits on every write), so when the roll-up job
 * runs, or the button below is pressed, the numbers change on screen. Export writes CSVs to the
 * local recordings folder to be shared by hand; nothing syncs.
 */
@Composable
fun RoutineDataPanel(onShare: (List<File>) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val db = remember { SeniorAppDatabase.getInstance(context.applicationContext) }

    var seniorId by remember { mutableStateOf<Int?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        seniorId = withContext(Dispatchers.IO) { db.seniorDao().getOnboardedSenior()?.seniorId }
        loaded = true
    }

    val id = seniorId
    val aggregates by remember(id) {
        if (id != null) db.dailyAggregateDao().getAllBySenior(id) else kotlinx.coroutines.flow.flowOf(emptyList())
    }.collectAsState(initial = emptyList())
    val baselines by remember(id) {
        if (id != null) db.baselineDao().getAllBySenior(id) else kotlinx.coroutines.flow.flowOf(emptyList())
    }.collectAsState(initial = emptyList())

    val data = if (loaded) RoutineData(aggregates, baselines) else null

    RoutineDataContent(
        d = data,
        note = note,
        busy = busy,
        onExport = {
            val d = data ?: return@RoutineDataContent
            scope.launch {
                val files = withContext(Dispatchers.IO) { export(context, d) }
                note = "Saved ${files.size} files."
                onShare(files)
            }
        },
        onRecompute = {
            val sid = seniorId ?: return@RoutineDataContent
            scope.launch {
                busy = true
                note = withContext(Dispatchers.IO) {
                    val onboarding = db.seniorOnboardingDao().getBySeniorId(sid)
                    if (onboarding == null) "No onboarding answers on this phone, so nothing was recomputed."
                    else {
                        BaselineUpdater.updateForSenior(sid, onboarding, db.baselineDao(), db.dailyAggregateDao())
                        "Baseline recomputed from the daily summaries at ${SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())}."
                    }
                }
                busy = false
            }
        }
    )
}

/** Stateless layout, so it can be previewed without a database. */
@Composable
fun RoutineDataContent(
    d: RoutineData?,
    note: String?,
    busy: Boolean = false,
    onExport: () -> Unit,
    onRecompute: () -> Unit = {}
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Routine data", fontWeight = FontWeight.Bold, fontSize = 18.sp, color = SeniorColors.TextPrimary)
        Text(
            "Kept on this phone only. The 5-minute raw readings are deleted each night once they are " +
                "summarised; these summaries are what the detection runs on.",
            fontSize = 13.sp, color = SeniorColors.TextSecondary
        )
        if (d == null) {
            Text("Loading…", fontSize = 14.sp)
            return@Column
        }

        val days = d.aggregates.map { it.date }.distinct().sorted()
        val seedRows = d.baselines.count { it.isSeed }
        val lastUpdate = d.baselines.maxOfOrNull { it.lastUpdated }

        // ---- summary strip
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            Stat("Days", days.size.toString(), Modifier.weight(1f))
            Stat("Block summaries", d.aggregates.size.toString(), Modifier.weight(1f))
            Stat("Baseline", if (d.baselines.isEmpty()) "none" else if (seedRows == 0) "learned" else "$seedRows seed", Modifier.weight(1f))
        }
        Text(
            "Baseline last changed: " + (lastUpdate?.let { SimpleDateFormat("d MMM, HH:mm", Locale.US).format(Date(it)) } ?: "never"),
            fontSize = 12.sp, color = SeniorColors.TextSecondary
        )

        // ---- actions
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(
                onClick = onRecompute, enabled = !busy && d.aggregates.isNotEmpty(),
                modifier = Modifier.weight(1f), shape = RoundedCornerShape(10.dp)
            ) { Text(if (busy) "Working…" else "Recompute baseline", fontSize = 13.sp) }
            Button(
                onClick = onExport, enabled = d.aggregates.isNotEmpty() || d.baselines.isNotEmpty(),
                modifier = Modifier.weight(1f), shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(containerColor = SeniorColors.GreenDark)
            ) { Text("Export CSV", fontSize = 13.sp) }
        }
        note?.let { Text(it, fontSize = 12.sp, color = SeniorColors.GreenDark) }

        // ---- baseline: feature x time block
        SectionTitle("Baseline (the Routine Fingerprint)", "median ± MAD per time block. * = still the questionnaire's starting value.")
        if (d.baselines.isEmpty()) Text("No baseline rows yet.", fontSize = 13.sp)
        else BaselineTable(d.baselines)

        // ---- daily summaries
        SectionTitle(
            "Daily summaries",
            "One row per day and time block. Inactive and idle in minutes. IF = Isolation Forest score; " +
                "red when it reaches ${IsolationForestDetector.THRESHOLD}."
        )
        if (d.aggregates.isEmpty()) Text("No daily summaries yet. They appear after the first roll-up.", fontSize = 13.sp)
        else DailyTable(d.aggregates)
    }
}

// ----------------------------------------------------------------------------- tables

private val DAILY_WIDTHS = listOf(52.dp, 44.dp, 50.dp, 56.dp, 56.dp, 46.dp, 52.dp, 44.dp, 40.dp)
private val DAILY_HEAD = listOf("Date", "Block", "Move", "Inactive", "Idle", "Unlock", "Steps", "IF", "n")

@Composable
private fun DailyTable(aggregates: List<DailyAggregate>) {
    val sorted = aggregates.sortedWith(compareBy({ it.date }, { BLOCK_ORDER.indexOf(it.timeBlock) }))
    val dates = sorted.map { it.date }.distinct()
    TableFrame {
        TableRow(DAILY_HEAD, DAILY_WIDTHS, background = HeaderBg, bold = true)
        sorted.forEach { a ->
            val flagged = (a.isolationForestScore ?: 0.0) >= IsolationForestDetector.THRESHOLD
            TableRow(
                listOf(
                    a.date.takeLast(5),
                    a.timeBlock.take(3).replaceFirstChar { it.uppercase() },
                    "%.2f".format(a.avgMovementScore),
                    (a.totalInactivityDuration / 60).toString(),
                    (a.avgScreenIdleDuration / 60).toString(),
                    a.totalScreenUnlocks.toString(),
                    a.totalSteps.toString(),
                    a.isolationForestScore?.let { "%.2f".format(it) } ?: "–",
                    a.sampleCount?.toString() ?: "?"
                ),
                DAILY_WIDTHS,
                background = if (flagged) FlagBg else if (dates.indexOf(a.date) % 2 == 1) ZebraBg else Color.White
            )
        }
    }
}

private val BASE_WIDTHS = listOf(104.dp, 74.dp, 74.dp, 74.dp, 74.dp)

@Composable
private fun BaselineTable(baselines: List<Baseline>) {
    val byKey = baselines.associateBy { it.featureName to it.timeBlock }
    TableFrame {
        TableRow(listOf("Signal") + BLOCK_ORDER.map { BLOCK_LABEL.getValue(it) }, BASE_WIDTHS, background = HeaderBg, bold = true)
        FEATURES.forEachIndexed { i, (key, label) ->
            val cells = BLOCK_ORDER.map { block ->
                byKey[key to block]?.let { b ->
                    val (m, mad) = scaled(key, b.medianValue) to scaled(key, b.madValue)
                    "$m ± $mad" + if (b.isSeed) "*" else ""
                } ?: "–"
            }
            TableRow(listOf(label) + cells, BASE_WIDTHS, background = if (i % 2 == 1) ZebraBg else Color.White, firstBold = true)
        }
    }
}

/** Seconds become minutes for the two stillness signals; the rest print as they are. */
private fun scaled(feature: String, v: Double): String = when (feature) {
    "inactivity_duration", "screen_idle_duration" -> "%.0f".format(v / 60)
    "movement_score" -> "%.2f".format(v)
    else -> "%.0f".format(v)
}

@Composable
private fun TableFrame(content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, LineColor, RoundedCornerShape(8.dp))
            .horizontalScroll(rememberScrollState())
    ) { content() }
}

@Composable
private fun TableRow(
    cells: List<String>,
    widths: List<Dp>,
    background: Color,
    bold: Boolean = false,
    firstBold: Boolean = false
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.background(background).padding(vertical = 7.dp)
    ) {
        cells.forEachIndexed { i, text ->
            Box(Modifier.width(widths[i]).padding(horizontal = 4.dp)) {
                Text(
                    text,
                    fontSize = 11.sp,
                    fontWeight = if (bold || (firstBold && i == 0)) FontWeight.Bold else FontWeight.Normal,
                    color = SeniorColors.TextPrimary,
                    textAlign = if (i == 0) TextAlign.Start else TextAlign.Center,
                    maxLines = 1,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

@Composable
private fun SectionTitle(title: String, caption: String) {
    Column(Modifier.padding(top = 8.dp)) {
        Text(title, fontWeight = FontWeight.Bold, fontSize = 15.sp, color = SeniorColors.TextPrimary)
        Text(caption, fontSize = 12.sp, color = SeniorColors.TextSecondary)
    }
}

@Composable
private fun Stat(label: String, value: String, modifier: Modifier) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .background(SeniorColors.GreenLightBg, RoundedCornerShape(10.dp))
            .border(1.dp, SeniorColors.GreenBorder, RoundedCornerShape(10.dp))
            .padding(vertical = 8.dp)
    ) {
        Text(value, fontWeight = FontWeight.Bold, fontSize = 17.sp, color = SeniorColors.TextPrimary)
        Text(label, fontSize = 11.sp, color = SeniorColors.TextSecondary)
    }
}

// ----------------------------------------------------------------------------- export

private fun export(context: Context, d: RoutineData): List<File> {
    val dir = context.getExternalFilesDir("recordings") ?: File(context.filesDir, "recordings")
    dir.mkdirs()
    val daily = File(dir, "routine_daily_aggregates.csv")
    daily.bufferedWriter().use { out ->
        out.appendLine("date,time_block,avg_movement_score,total_inactivity_s,avg_screen_idle_s,screen_unlocks,steps,charging_majority,sample_count,isolation_forest_score")
        for (a in d.aggregates.sortedWith(compareBy({ it.date }, { BLOCK_ORDER.indexOf(it.timeBlock) }))) {
            out.appendLine(
                listOf(
                    a.date, a.timeBlock, a.avgMovementScore, a.totalInactivityDuration, a.avgScreenIdleDuration,
                    a.totalScreenUnlocks, a.totalSteps, a.isChargingMajority, a.sampleCount ?: "",
                    a.isolationForestScore ?: ""
                ).joinToString(",")
            )
        }
    }
    val base = File(dir, "routine_baseline.csv")
    base.bufferedWriter().use { out ->
        out.appendLine("feature,time_block,median,mad,sample_count,is_seed")
        for (b in d.baselines.sortedWith(compareBy({ it.featureName }, { BLOCK_ORDER.indexOf(it.timeBlock) }))) {
            out.appendLine("${b.featureName},${b.timeBlock},${b.medianValue},${b.madValue},${b.sampleCount},${b.isSeed}")
        }
    }
    return listOf(daily, base)
}

// ----------------------------------------------------------------------------- previews

private fun sampleData(): RoutineData {
    val aggs = (1..3).flatMap { day ->
        BLOCK_ORDER.mapIndexed { i, b ->
            DailyAggregate(
                seniorId = 1, date = "2026-11-0$day", timeBlock = b,
                avgMovementScore = 0.30 + 0.05 * i, totalInactivityDuration = 900L + 300 * i,
                avgScreenIdleDuration = 600L + 120 * i, totalScreenUnlocks = 6 + i, totalSteps = 800 + 150 * i,
                isChargingMajority = i == 3, sampleCount = 52,
                isolationForestScore = if (day == 3 && i == 1) 0.67 else 0.45
            )
        }
    }
    val feats = FEATURES.map { it.first }
    val bases = feats.flatMap { f ->
        BLOCK_ORDER.mapIndexed { i, b ->
            Baseline(seniorId = 1, featureName = f, timeBlock = b, medianValue = 900.0 + 300 * i, madValue = 120.0 + 60 * i,
                sampleCount = 14, isSeed = f == "step_count")
        }
    }
    return RoutineData(aggs, bases)
}

@Preview(showBackground = true, widthDp = 400, heightDp = 1200, name = "Routine data: filled")
@Composable
private fun RoutineDataFilledPreview() {
    Column(Modifier.padding(16.dp)) { RoutineDataContent(d = sampleData(), note = "Baseline recomputed from the daily summaries at 14:02:11.", onExport = {}) }
}

@Preview(showBackground = true, widthDp = 400, heightDp = 400, name = "Routine data: empty")
@Composable
private fun RoutineDataEmptyPreview() {
    Column(Modifier.padding(16.dp)) { RoutineDataContent(d = RoutineData(emptyList(), emptyList()), note = null, onExport = {}) }
}
