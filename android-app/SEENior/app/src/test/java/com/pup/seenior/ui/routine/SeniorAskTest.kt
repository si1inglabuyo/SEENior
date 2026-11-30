package com.pup.seenior.ui.routine

import com.pup.seenior.database.entities.Baseline
import com.pup.seenior.detection.FalseAlarmTolerance
import com.pup.seenior.detection.FuzzyRiskClassifier
import com.pup.seenior.detection.MedianMadDetector
import com.pup.seenior.detection.MedianMadDetector.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Figures from Violeta's learned routine on 2026-11-30 (wake 06:00, sleep 01:30). */
class SeniorAskTest {

    private fun row(feature: String, block: String, median: Double, mad: Double) =
        Baseline(seniorId = 1, featureName = feature, timeBlock = block, medianValue = median, madValue = mad, sampleCount = 14)

    private val baseline = listOf(
        row("inactivity_duration", "morning", 4717.0, 970.0),
        row("screen_idle_duration", "morning", 4246.0, 976.0),
        row("inactivity_duration", "afternoon", 4154.0, 388.0),
        row("screen_idle_duration", "afternoon", 4411.0, 440.0),
        row("inactivity_duration", "night", 13896.0, 1345.0),
    )

    private val plain = emptyMap<String, Double>()

    /** The first reading, stepping up 15 s at a time, at which the detector's own decision says ASK. */
    private fun firstAsk(feature: String, median: Double, mad: Double, gate: Double, minuteOfDay: Int): Double {
        val rest = FuzzyRiskClassifier.restExpectation(minuteOfDay, "06:00", "01:30")
        var v = median
        while (v < median + 6 * 3600) {
            // Screen idle long enough that the screen excuse never applies.
            val d = MedianMadDetector.decide(feature, v, median, mad, 3600, rest) { gate }
            if (d.verdict == Verdict.ASK) return v
            v += 15.0
        }
        error("never asked")
    }

    @Test
    fun theShownLimitIsWhenTheDetectorActuallyAsks() {
        val a = SeniorAsk.ask("morning", baseline, plain, napHere = false)!!
        val asked = firstAsk("inactivity_duration", 4717.0, 970.0, 2.5, minuteOfDay = 10 * 60)
        assertTrue("limit ${a.still!!.limit}, asked at $asked", asked >= a.still.limit && asked < a.still.limit + 15)
    }

    @Test
    fun aRaisedGateMovesTheLimitExactlyAsItMovesTheDetector() {
        val gate = FalseAlarmTolerance.thresholdFor(listOf(2.9, 3.0, 3.1))
        assertTrue(gate > 2.5)
        val a = SeniorAsk.ask("morning", baseline, mapOf("inactivity" to gate), napHere = false)!!
        assertTrue(a.still!!.raised)
        val asked = firstAsk("inactivity_duration", 4717.0, 970.0, gate, minuteOfDay = 10 * 60)
        assertTrue("limit ${a.still.limit}, asked at $asked", asked >= a.still.limit && asked < a.still.limit + 15)
    }

    @Test
    fun morningLineMatchesTheDesign() {
        val a = SeniorAsk.ask("morning", baseline, plain, napHere = false)!!
        assertEquals("The app asks after 2 hr 19 min without moving, or 2 hr 11 min without using your phone.", SeniorAsk.line(a, false))
    }

    @Test
    fun napIsMentionedOnlyInItsOwnPartOfTheDay() {
        val windows = SeniorRoutineModel.windows("06:00", "01:30")
        val afternoon = windows.first { it.block == "afternoon" }
        val morning = windows.first { it.block == "morning" }
        assertTrue(SeniorAsk.napInWindow(afternoon, true, "13:00"))
        assertFalse(SeniorAsk.napInWindow(morning, true, "13:00"))
        assertFalse(SeniorAsk.napInWindow(afternoon, false, "13:00"))
        val a = SeniorAsk.ask("afternoon", baseline, plain, napHere = true)!!
        assertTrue(SeniorAsk.line(a, false).endsWith("Not during your nap."))
    }

    @Test
    fun nightHasNoDaytimeBoxAndSaysWhenItAsks() {
        assertNull(SeniorAsk.ask("night", baseline, plain, napHere = false))
        // Senior's own night: usual 3 hr 52 min, night 4 hr 30 min. The night ends long before
        // the stillness could be extreme, so the app never asks during it.
        val n = SeniorAsk.nightWorking(13896.0 to 1345.0, null, plain, 4 * 3600L + 1800)!!
        assertNull(n.limit)
        assertTrue(SeniorAsk.nightLine(n, false).startsWith("Not asked during your usual sleep"))
    }

    @Test
    fun aShortUsualNightCanStillAskAndTheDetectorAgrees() {
        // Usual night stillness 1 hr (MAD 10 min) in an 8-hour night: an extreme stillness asks.
        val night = 8 * 3600L
        val limit = SeniorAsk.nightAskAt("inactivity_duration", 3600.0, 600.0, 2.5, night)!!
        val ask = { x: Double -> MedianMadDetector.decide("inactivity_duration", x, 3600.0, 600.0, Long.MAX_VALUE / 2, 1.0) { 2.5 }.verdict }
        assertEquals(MedianMadDetector.Verdict.ASK, ask(limit))
        assertTrue(ask(limit - 60) != MedianMadDetector.Verdict.ASK)
        // Later than the daytime gate (2.5 alone asks at about 1 hr 37 min; at night about 2 hr 3 min).
        assertTrue(limit > MedianMadDetector.limitSeconds("inactivity_duration", 3600.0, 600.0))
        val n = SeniorAsk.nightWorking(3600.0 to 600.0, null, plain, night)!!
        assertTrue(SeniorAsk.nightLine(n, false).startsWith("At night the app asks only after about"))
        assertEquals(n.limit!!, limit, 0.0)
    }

    @Test
    fun sheetShowsTheWorking() {
        val w = SeniorAsk.ask("morning", baseline, plain, false)!!.still!!
        assertEquals("Why 2 hr 19 min?", SeniorAsk.sheetTitle(w, false))
        val lines = SeniorAsk.sheetLines("morning", w, false).toMap()
        assertEquals("1 hr 19 min", lines["You are usually still for"])
        assertEquals("16 min", lines["Your mornings change by about"])
        assertEquals("60 min", lines["Extra room the app gives you"])
        assertEquals("2 hr 19 min", lines["The app asks after"])
    }

    @Test
    fun whoIsToldFollowsLivingAlone() {
        assertTrue(SeniorAsk.sheetHowItAsks(livesAlone = false, fil = false).endsWith("your family is told."))
        val alone = SeniorAsk.sheetHowItAsks(livesAlone = true, fil = false)
        assertTrue(alone.contains("the barangay is told") && alone.contains("duty hours"))
    }

    @Test
    fun everyLineHasFilipino() {
        val a = SeniorAsk.ask("morning", baseline, plain, false)!!
        assertTrue(SeniorAsk.line(a, true).startsWith("Magtatanong po ang app"))
        assertNotNull(SeniorAsk.nightLine(null, true))
        assertTrue(SeniorAsk.sheetHowItAsks(true, true).contains("barangay"))
        assertEquals("Naiintindihan ko po", SeniorAsk.sheetButton(true))
    }
}
