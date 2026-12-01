package com.pup.seenior.ui.demo

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pup.seenior.detection.FalseAlarmTolerance
import com.pup.seenior.detection.FuzzyRiskClassifier
import com.pup.seenior.detection.MedianMad
import com.pup.seenior.detection.MedianMadDetector.Decision
import com.pup.seenior.detection.MedianMadDetector.Verdict
import com.pup.seenior.detection.ScenarioCheck
import com.pup.seenior.ui.theme.SeniorColors
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Plays a row of the scenario table (docs/alerts-table-seniors.html) on this phone: pick the
 * clock time, how long the phone has been still and when the screen was last on, and the page
 * shows the detector's working against the live baseline. Checking writes nothing; "Raise it
 * for real" sends the same reading through the live detector and its escalation chain.
 */
@Composable
fun ScenarioSection(viewModel: DemoViewModel) {
    val input = viewModel.scenarioInput
    LaunchedEffect(Unit) { viewModel.checkScenario() }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            "Set the time and readings of a table row. The working below is the real detector on this " +
                "phone's latest learned routine. Checking writes nothing.",
            fontSize = 13.sp,
            color = SeniorColors.TextSecondary
        )

        Stepper("Time", clock(input.minuteOfDay), listOf(-60, -15, 15, 60)) {
            viewModel.setScenario(input.copy(minuteOfDay = input.minuteOfDay + it))
        }
        Stepper("Still for", duration(input.stillMinutes.toDouble()), listOf(-10, -1, 1, 10)) {
            viewModel.setScenario(input.copy(stillMinutes = input.stillMinutes + it))
        }
        Stepper("Screen last on", duration(input.screenLastOnMinutesAgo.toDouble()) + " ago", listOf(-10, -1, 1, 10)) {
            viewModel.setScenario(input.copy(screenLastOnMinutesAgo = input.screenLastOnMinutesAgo + it))
        }

        val checked = viewModel.scenarioOutcome as? ScenarioCheck.Outcome.Checked
        val stillness = checked?.report?.signals?.firstOrNull { it.featureName == "inactivity_duration" }
        Chip("Screen on 2 min ago") { viewModel.setScenario(input.copy(screenLastOnMinutesAgo = 2)) }
        Chip("Screen unused while still") { viewModel.setScenario(input.copy(screenLastOnMinutesAgo = input.stillMinutes)) }
        stillness?.asksFromMinutes?.let { limit ->
            Chip("Still: 1 min past normal (${duration(ceil(limit) + 1)})") {
                val m = ceil(limit).toInt() + 1
                viewModel.setScenario(input.copy(stillMinutes = m, screenLastOnMinutesAgo = maxOf(m, input.screenLastOnMinutesAgo)))
            }
        }

        when (val outcome = viewModel.scenarioOutcome) {
            null -> Text("Checking…", fontSize = 13.sp)
            ScenarioCheck.Outcome.NoSenior -> Text("No senior profile on this phone.", fontSize = 13.sp)
            ScenarioCheck.Outcome.NoBaseline -> Text("No baseline for this part of the day yet.", fontSize = 13.sp)
            is ScenarioCheck.Outcome.Checked -> Working(outcome.report)
        }

        Button(
            onClick = { viewModel.raiseScenario() },
            enabled = !viewModel.running,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(containerColor = SeniorColors.GreenDark)
        ) {
            Text("Raise it for real (real alert, notifies family)", fontSize = 14.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun Working(r: ScenarioCheck.Report) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(SeniorColors.GreenLightBg, RoundedCornerShape(12.dp))
            .border(1.dp, SeniorColors.GreenBorder, RoundedCornerShape(12.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        val restWord = when {
            r.restExpectation <= 0.0 -> "awake"
            r.restExpectation >= 1.0 -> "asleep"
            else -> "near wake or bed time"
        }
        Line(
            "${r.timeBlock.replaceFirstChar { it.uppercase() }} · ${duration(r.blockElapsedMinutes)} into this part of the day · " +
                "$restWord (rest %.2f)".format(r.restExpectation),
            bold = true
        )
        if (r.napSuppressed) {
            Line("Inside the declared nap. No routine alert.", bold = true, color = SeniorColors.GreenDark)
        }
        r.signals.forEach { s ->
            val name = if (s.featureName == "inactivity_duration") "Stillness" else "Phone untouched"
            Line(name, bold = true)
            val clipped = if (s.scoredMinutes < s.rawMinutes) " (counted only since ${clippedFrom(r)}: ${duration(s.scoredMinutes)})" else ""
            Line(
                "Reading ${duration(s.rawMinutes)}$clipped. Usual ${duration(s.medianMinutes)}, spread (MAD) " +
                    "${"%.1f".format(s.effectiveMadMinutes)} min" +
                    (if (s.effectiveMadMinutes > s.madMinutes + 0.01) " (floor)" else "")
            )
            s.verdict.takeIf { it.verdict != Verdict.SAFE_SIDE }?.zScore?.let { z ->
                Line(
                    "z = %.4f × (%s − %s) ÷ %.1f = %.2f".format(
                        MedianMad.MODIFIED_Z_SCALE, mins(s.scoredMinutes), mins(s.medianMinutes), s.effectiveMadMinutes, z
                    )
                )
            }
            Line(gateLine(s.tolerance))
            Line(limitsLine(s))
            Line("→ " + verdictText(s.verdict, r.napSuppressed), bold = true, color = verdictColor(s.verdict, r.napSuppressed))
        }
        Line("Falls (any hour)", bold = true)
        val f = r.fall
        Line(
            "Impact ≥ %.1f m/s², still ≥ %.1f s, senior has %d s to answer. %d false fall(s), %d real, last 14 days."
                .format(f.config.impactMin, f.config.stillnessMs / 1000.0, if (f.raised) 120 else 60, f.falseAlarms, f.realAlerts)
        )
    }
}

private fun clippedFrom(r: ScenarioCheck.Report): String =
    if (r.napSuppressed) "the nap" else "this part of the day began"

private fun gateLine(t: FalseAlarmTolerance.Breakdown): String = if (t.medianZ == null) {
    "Gate z 2.50 (${t.evidence.size} false alarm(s) here in 14 days; 2 needed to raise it)"
} else {
    "Gate z %.2f: %d false alarms here in 14 days, median z %.2f + 0.25 = %.2f, kept %.0f%% after %d real".format(
        t.gate, t.evidence.size, t.medianZ, t.gateBeforeRealAlerts, t.keptShare * 100, t.realAlertCount
    )
}

private fun limitsLine(s: ScenarioCheck.SignalReport): String {
    val asks = s.asksFromMinutes?.let { duration(it) } ?: "never"
    val high = s.highFromMinutes?.let { duration(it) } ?: "never"
    val base = s.asksFromBaseGateMinutes
    val raised = if (base != null && s.asksFromMinutes != null && s.asksFromMinutes - base >= 0.5) {
        " (${duration(base)} without the raised gate)"
    } else ""
    return "At this hour: senior asked from $asks$raised, High from $high"
}

private fun verdictText(v: Decision, nap: Boolean): String = when {
    nap -> "No alert (nap)"
    else -> when (v.verdict) {
        Verdict.SAFE_SIDE -> "Under the usual. No alert"
        Verdict.BELOW_GATE -> "Within this senior's normal (z < 2.5). No alert"
        Verdict.BELOW_RAISED_GATE -> "Past 2.5 but under this block's raised gate %.2f. Logged only, nobody asked".format(v.gate)
        Verdict.SCREEN_IN_USE -> "Past normal, but the screen was on within 5 min. Logged only, nobody asked"
        Verdict.LOW_RISK -> "Judged Low for this hour. Logged only, nobody asked"
        Verdict.ASK -> (if (v.risk == FuzzyRiskClassifier.Risk.HIGH) "High" else "Medium") +
            ". Wellness prompt, then family, then barangay"
    }
}

private fun verdictColor(v: Decision, nap: Boolean): Color =
    if (!nap && v.verdict == Verdict.ASK) Color(0xFFB3261E) else SeniorColors.GreenDark

@Composable
private fun Line(text: String, bold: Boolean = false, color: Color = SeniorColors.TextPrimary) {
    Text(text, fontSize = 13.sp, fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal, color = color)
}

@Composable
private fun Stepper(label: String, value: String, steps: List<Int>, onStep: (Int) -> Unit) {
    Text(label, fontSize = 12.sp, color = SeniorColors.TextSecondary)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        steps.filter { it < 0 }.forEach { StepButton(it, onStep) }
        Text(
            value,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            modifier = Modifier.width(96.dp)
        )
        steps.filter { it > 0 }.forEach { StepButton(it, onStep) }
    }
}

@Composable
private fun StepButton(step: Int, onStep: (Int) -> Unit) {
    OutlinedButton(
        onClick = { onStep(step) },
        // A fixed size overrides the Material 58 dp minimum, so four buttons fit a phone row.
        modifier = Modifier.width(48.dp).height(36.dp),
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(1.dp, SeniorColors.GreenBorder),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 6.dp, vertical = 2.dp)
    ) {
        Text(if (step > 0) "+$step" else "$step", fontSize = 11.sp, color = SeniorColors.TextPrimary)
    }
}

@Composable
private fun Chip(text: String, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
        border = BorderStroke(1.dp, SeniorColors.BlueBorder),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 2.dp)
    ) {
        Text(text, fontSize = 12.sp, color = SeniorColors.TextPrimary)
    }
}

private fun clock(minuteOfDay: Int): String {
    val h = minuteOfDay / 60
    val m = minuteOfDay % 60
    val h12 = if (h % 12 == 0) 12 else h % 12
    return "%d:%02d %s".format(h12, m, if (h < 12) "am" else "pm")
}

private fun duration(minutes: Double): String {
    val total = minutes.roundToInt()
    return if (total < 60) "$total min" else if (total % 60 == 0) "${total / 60} h" else "${total / 60} h ${total % 60} min"
}

private fun mins(minutes: Double): String = "%.1f".format(minutes)
