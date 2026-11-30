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
    fun asOf(time: String, fil: Boolean) =
        if (fil) "Sukat noong $time. Nag-a-update tuwing 5 minuto." else "Measured at $time. Updates every 5 minutes."
    /** A nap comes before the ask time: it is not counted and the count starts again after it. */
    fun napAhead(start: String, end: String, askAt: String?, fil: Boolean): String = when {
        askAt != null && fil -> "Hindi po binibilang ang inyong pag-idlip ($start - $end). Pagkatapos nito, magsisimula ulit ang bilang, kaya magtatanong ang app kung ligtas at maayos kayo bandang $askAt."
        askAt != null -> "Your nap ($start - $end) is not counted. After your nap the count starts again, so the app will ask if you are safe and well at about $askAt."
        fil -> "Hindi po binibilang ang inyong pag-idlip ($start - $end). Pagkatapos nito, magsisimula ulit ang bilang."
        else -> "Your nap ($start - $end) is not counted. After your nap the count starts again."
    }
    fun seeWholeDay(fil: Boolean) = if (fil) "Tingnan ang buong araw ko ›" else "See my whole day ›"

    fun clock(epochMs: Long): String =
        DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH).format(Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()))
}

class RoutineNowViewModel(application: Application) : AndroidViewModel(application) {
    private val db = SeniorAppDatabase.getInstance(application)

    var state by mutableStateOf<RoutineNow.State>(RoutineNow.State.Hidden)
        private set
    var fil by mutableStateOf(false)
        private set

    fun refresh() {
        viewModelScope.launch {
            state = try { build() } catch (e: Exception) { RoutineNow.State.Hidden }
        }
    }

    private suspend fun build(): RoutineNow.State {
        val senior = db.seniorDao().getOnboardedSenior() ?: return RoutineNow.State.Hidden
        val onboarding = db.seniorOnboardingDao().getBySeniorId(senior.seniorId) ?: return RoutineNow.State.Hidden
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
        return RoutineNow.build(
            RoutineNow.Inputs(
                now = now,
                reading = reading,
                wakeTime = onboarding.wakeTime,
                sleepTime = onboarding.sleepTime,
                hasNap = onboarding.hasNap,
                napTime = onboarding.napTime,
                napDurationMinutes = onboarding.napDurationMinutes,
                baseline = db.baselineDao().getAllBySeniorOnce(senior.seniorId),
                gates = mapOf("inactivity" to gate("inactivity"), "screen_idle" to gate("screen_idle")),
                alreadyAsked = alreadyAsked
            )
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
    val state = viewModel.state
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
        Text(RoutineNowText.title(fil), color = SeniorColors.TextPrimary, fontSize = 19.sp, fontWeight = FontWeight.Bold)
        Text(
            "${SeniorRoutineText.blockName(window.block, fil)} · ${SeniorRoutineText.hours(window)}",
            color = SeniorColors.Green, fontSize = 15.sp, fontWeight = FontWeight.SemiBold
        )
        Spacer(Modifier.height(10.dp))

        when (state) {
            is RoutineNow.State.Night -> Message(SeniorAsk.nightLine(fil), night = true)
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
            SeniorRoutineText.duration(s.stillSeconds, fil),
            color = SeniorColors.TextPrimary, fontSize = 30.sp, fontWeight = FontWeight.Bold
        )
        Text(RoutineNowText.asOf(RoutineNowText.clock(s.readingAt), fil), color = SeniorColors.TextSecondary, fontSize = 13.sp)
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
