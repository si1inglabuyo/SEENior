package com.pup.seenior.ui.home

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.pup.seenior.database.SeniorAppDatabase
import com.pup.seenior.detection.FalseAlarmTolerance
import com.pup.seenior.detection.MedianMadDetector
import com.pup.seenior.ui.routine.SeniorAsk
import com.pup.seenior.ui.routine.SeniorAskSheet
import com.pup.seenior.ui.routine.SeniorNightSheet
import com.pup.seenior.ui.routine.SeniorRoutineModel
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.remember
import androidx.compose.ui.text.style.TextAlign
import com.pup.seenior.ui.routine.SeniorRoutineText
import com.pup.seenior.ui.theme.SeniorColors
import com.pup.seenior.ui.wellness.WellnessMessages
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Words for the Home card, English and Filipino (formal, as the wellness prompt). */
object RoutineNowText {
    fun title(fil: Boolean) = if (fil) "Ang aking routine ngayon" else "My routine right now"
    fun stillFor(fil: Boolean) = if (fil) "Hindi gumagalaw nang mga" else "Without moving for about"
    fun now(fil: Boolean) = if (fil) "Ngayon" else "Now"
    fun usual(fil: Boolean) = if (fil) "karaniwan" else "usual"
    fun askAt(time: String, fil: Boolean) =
        if (fil) "Kung hindi pa rin kayo gagalaw hanggang mga $time, itatanong po ng app kung ligtas at maayos kayo."
        else "If you stay still until about $time, the app will ask if you are safe and well."
    fun notBefore(end: String, fil: Boolean) =
        if (fil) "Hindi po magtatanong ang app bago matapos ang bahaging ito ng araw ($end)."
        else "The app will not ask before this part of the day ends ($end)."
    fun screenInUse(fil: Boolean) =
        if (fil) "Ang paggamit ng phone ay itinuturing na gising kayo."
        else "Using your phone counts as being awake."
    /** While the phone is in use: the ask time if nothing at all happens from now on. */
    fun screenInUseAskAt(time: String, fil: Boolean) =
        if (fil) "Ang paggamit ng phone ay itinuturing na gising kayo. Kung wala nang anumang galaw o paggamit ng phone, itatanong po ng app kung ligtas at maayos kayo bandang $time."
        else "Using your phone counts as being awake. If there is no interaction, the app will ask if you are safe and well at about $time."
    fun alreadyAsked(fil: Boolean) =
        if (fil) "Nagtanong na po ang app kung ligtas at maayos kayo."
        else "The app has already asked if you are safe and well."
    fun nap(fil: Boolean) =
        if (fil) "Oras ng pahinga na sinabi ninyo. Hindi po magtatanong ang app ngayon."
        else "Resting time you told us about. The app does not ask now."
    /** A nap comes before the ask time: it is not counted and the count starts again after it. */
    fun napAhead(start: String, end: String, askAt: String?, fil: Boolean): String = when {
        askAt != null && fil -> "Hindi po binibilang ang inyong pag-idlip ($start - $end). Pagkatapos nito, magsisimula ulit ang bilang, kaya magtatanong ang app kung ligtas at maayos kayo bandang $askAt."
        askAt != null -> "Your nap ($start - $end) is not counted. After your nap the count starts again, so the app will ask if you are safe and well at about $askAt."
        fil -> "Hindi po binibilang ang inyong pag-idlip ($start - $end). Pagkatapos nito, magsisimula ulit ang bilang."
        else -> "Your nap ($start - $end) is not counted. After your nap the count starts again."
    }

    /** "12:45" under an hour, "1:02:45" from an hour: a clock that visibly counts up. */
    fun ticking(seconds: Long): String {
        val h = seconds / 3600
        val m = (seconds % 3600) / 60
        val s = seconds % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }
    fun seeWholeDay(fil: Boolean) = if (fil) "Aking routine ›" else "My routine ›"

    fun clock(epochMs: Long): String =
        DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH).format(Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()))
}

class RoutineNowViewModel(application: Application) : AndroidViewModel(application) {
    private val db = SeniorAppDatabase.getInstance(application)

    /** Everything the card needs except the clock, re-read from the database once a minute. */
    var inputs by mutableStateOf<RoutineNow.Inputs?>(null)
        private set
    var fil by mutableStateOf(false)
        private set
    /** The working for this part of the day's stillness limit, for the "?" sheet; null at night. */
    var working by mutableStateOf<SeniorAsk.Working?>(null)
        private set
    var livesAlone by mutableStateOf(false)
        private set
    /** At night: when, if at all, the app asks during the night; for the night line and its "?". */
    var night by mutableStateOf<SeniorAsk.NightWorking?>(null)
        private set

    fun refresh() {
        viewModelScope.launch {
            inputs = try { load() } catch (e: Exception) { null }
        }
    }

    private suspend fun load(): RoutineNow.Inputs? {
        val senior = db.seniorDao().getOnboardedSenior() ?: return null
        val onboarding = db.seniorOnboardingDao().getBySeniorId(senior.seniorId) ?: return null
        fil = onboarding.languagePreference == WellnessMessages.FILIPINO
        val now = System.currentTimeMillis()
        val reading = db.sensorDataDao().getLatest(senior.seniorId)
        val block = com.pup.seenior.baseline.SeedBaselineGenerator
            .resolveTimeBlock(now, onboarding.wakeTime, onboarding.sleepTime).name.lowercase()
        val since = FalseAlarmTolerance.windowStart(now)
        suspend fun gate(trigger: String) = FalseAlarmTolerance.thresholdFor(
            db.alertDao().getToleratedDeviationScores(senior.seniorId, trigger, block, since),
            db.alertDao().getConfirmedAlertCount(senior.seniorId, trigger, block, since)
        )
        val alreadyAsked = db.alertDao().getActiveRoutineAlert(senior.seniorId, MedianMadDetector.ROUTINE_TRIGGERS) != null
        val baseline = db.baselineDao().getAllBySeniorOnce(senior.seniorId)
        val gates = mapOf("inactivity" to gate("inactivity"), "screen_idle" to gate("screen_idle"))
        livesAlone = senior.livingArrangement == com.pup.seenior.ui.onboarding.OnboardingOptions.LIVING_ALONE
        working = SeniorAsk.ask(block, baseline, gates, napHere = false)?.let { it.still ?: it.idle }
        night = if (block == "night") {
            SeniorRoutineModel.windows(onboarding.wakeTime, onboarding.sleepTime).firstOrNull { it.block == "night" }
                ?.let { SeniorAsk.nightWorking(baseline, gates, it.durationMinutes * 60L) }
        } else null
        return RoutineNow.Inputs(
                now = now,
                reading = reading,
                wakeTime = onboarding.wakeTime,
                sleepTime = onboarding.sleepTime,
                hasNap = onboarding.hasNap,
                napTime = onboarding.napTime,
                napDurationMinutes = onboarding.napDurationMinutes,
                baseline = baseline,
                gates = gates,
                alreadyAsked = alreadyAsked
            )
    }
}

private val AmberBg = Color(0xFFFDF3E7)
private val AmberText = Color(0xFF74540F)
private val AmberMark = Color(0xFFB07A1E)

/**
 * The Home card, below SOS. Refreshes every minute while Home is on screen; the count itself
 * moves with each 5-minute reading. Draws nothing when there is nothing honest to say.
 */
@Composable
fun RoutineNowCard(onSeeWholeDay: () -> Unit, viewModel: RoutineNowViewModel = viewModel()) {
    LaunchedEffect(Unit) {
        while (true) {
            viewModel.refresh()
            delay(60_000)
        }
    }
    // The live count: the clock and the service's last-movement time, every second.
    var tick by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000)
            tick = System.currentTimeMillis()
        }
    }
    val base = viewModel.inputs ?: return
    val liveMovement = com.pup.seenior.sensors.SensorCollectionService.liveLastMovementAt
        .takeIf { com.pup.seenior.sensors.SensorCollectionService.isRunning && it > 0 }
    val state = remember(base, tick) { RoutineNow.build(base.copy(now = tick, liveLastMovementAt = liveMovement)) }
    if (state is RoutineNow.State.Hidden) return
    val fil = viewModel.fil

    val window = when (state) {
        is RoutineNow.State.Night -> state.window
        is RoutineNow.State.Nap -> state.window
        is RoutineNow.State.Live -> state.window
        else -> return
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(SeniorColors.GreenLightBg)
            .border(1.5.dp, SeniorColors.GreenBorder, RoundedCornerShape(16.dp))
            .padding(horizontal = 16.dp, vertical = 14.dp)
    ) {
        var showWhy by remember { mutableStateOf(false) }
        val w = viewModel.working
        val n = viewModel.night.takeIf { state is RoutineNow.State.Night }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                RoutineNowText.title(fil), color = SeniorColors.TextPrimary, fontSize = 19.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            if (w != null || n != null) {
                Text(
                    "?",
                    color = SeniorColors.Green,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .border(2.dp, SeniorColors.Green, CircleShape)
                        .clickable { showWhy = true }
                        .wrapContentHeight(Alignment.CenterVertically)
                )
            }
        }
        if (showWhy && n != null) {
            SeniorNightSheet(n, fil) { showWhy = false }
        } else if (showWhy && w != null) {
            SeniorAskSheet(window.block, w, viewModel.livesAlone, fil) { showWhy = false }
        }
        Text(
            "${SeniorRoutineText.blockName(window.block, fil)} · ${SeniorRoutineText.hours(window)}",
            color = SeniorColors.Green, fontSize = 15.sp, fontWeight = FontWeight.SemiBold
        )
        Spacer(Modifier.height(10.dp))

        when (state) {
            is RoutineNow.State.Night -> Message(SeniorAsk.nightLine(viewModel.night, fil), night = true)
            is RoutineNow.State.Nap -> Message(RoutineNowText.nap(fil), night = true)
            is RoutineNow.State.Live -> LiveBody(state, fil)
            else -> Unit
        }

        Text(
            RoutineNowText.seeWholeDay(fil),
            color = SeniorColors.Green,
            fontSize = 16.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .align(Alignment.CenterHorizontally)
                .clip(RoundedCornerShape(8.dp))
                .clickable(onClick = onSeeWholeDay)
                .padding(horizontal = 12.dp, vertical = 10.dp)
        )
    }
}

@Composable
private fun LiveBody(s: RoutineNow.State.Live, fil: Boolean) {
    // Always shown: it counts movement, not phone use; the message below says how phone use counts.
    run {
        Text(RoutineNowText.stillFor(fil), color = SeniorColors.TextSecondary, fontSize = 15.sp)
        Text(
            if (s.live) RoutineNowText.ticking(s.stillSeconds) else SeniorRoutineText.duration(s.stillSeconds, fil),
            color = SeniorColors.TextPrimary, fontSize = 30.sp, fontWeight = FontWeight.Bold
        )
        StillBar(s, fil)
        Spacer(Modifier.height(10.dp))
    }
    val nap = s.napAhead?.let { (start, end) ->
        val text = RoutineNowText.napAhead(
            RoutineNowText.clock(start), RoutineNowText.clock(end), s.askAt?.let { RoutineNowText.clock(it) }, fil
        )
        if (s.screenInUse) RoutineNowText.screenInUse(fil) + " " + text else text
    }
    val message = when {
        s.alreadyAsked -> RoutineNowText.alreadyAsked(fil)
        nap != null -> nap
        s.screenInUse && s.askAt != null -> RoutineNowText.screenInUseAskAt(RoutineNowText.clock(s.askAt), fil)
        s.screenInUse -> RoutineNowText.screenInUse(fil)
        s.askAt != null -> RoutineNowText.askAt(RoutineNowText.clock(s.askAt), fil)
        else -> RoutineNowText.notBefore(RoutineNowText.clock(s.blockEnd), fil)
    }
    Message(message, night = s.screenInUse && !s.alreadyAsked)
}

/** Now -> usual -> limit, on one scale that ends at the limit. */
@Composable
private fun StillBar(s: RoutineNow.State.Live, fil: Boolean) {
    val limit = s.limitSeconds.coerceAtLeast(1.0)
    val nowFrac = (s.stillSeconds / limit).toFloat().coerceIn(0f, 1f)
    val usualFrac = (s.usualSeconds / limit).toFloat().coerceIn(0f, 1f)
    BoxWithConstraints(modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
        val w = maxWidth
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(12.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(Color(0xFFE3E9E1))
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(nowFrac)
                    .height(12.dp)
                    .background(if (nowFrac >= usualFrac) AmberMark else SeniorColors.Green)
            )
        }
        Box(
            modifier = Modifier
                .offset(x = (w * usualFrac) - 2.dp, y = (-3).dp)
                .width(4.dp)
                .height(18.dp)
                .background(AmberMark)
        )
    }
    Row(modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
        Text(RoutineNowText.now(fil), color = SeniorColors.TextSecondary, fontSize = 12.sp, modifier = Modifier.weight(1f))
        Text(
            "${RoutineNowText.usual(fil)} ${SeniorRoutineText.duration(s.usualSeconds.toLong(), fil)}",
            color = SeniorColors.TextSecondary, fontSize = 12.sp, modifier = Modifier.weight(1.4f)
        )
        Text(
            SeniorRoutineText.duration(s.limitSeconds.toLong(), fil),
            color = SeniorColors.TextSecondary, fontSize = 12.sp
        )
    }
}

@Composable
private fun Message(text: String, night: Boolean) {
    Text(
        text,
        color = if (night) Color(0xFF2A6325) else AmberText,
        fontSize = 15.sp,
        lineHeight = 21.sp,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (night) Color(0xFFDFF1DC) else AmberBg)
            .padding(horizontal = 12.dp, vertical = 10.dp)
    )
}
