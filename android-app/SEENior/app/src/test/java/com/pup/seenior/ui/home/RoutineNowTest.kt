package com.pup.seenior.ui.home

import com.pup.seenior.database.dao.AlertDao
import com.pup.seenior.database.dao.BaselineDao
import com.pup.seenior.database.entities.Baseline
import com.pup.seenior.database.entities.SensorData
import com.pup.seenior.database.entities.SeniorOnboarding
import com.pup.seenior.detection.MedianMadDetector
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy
import java.util.Calendar

/** Violeta's learned morning (2026-11-30); wake 06:00, sleep 01:30, so morning is 6:00-12:30. */
class RoutineNowTest {

    private val wake = "06:00"
    private val sleep = "01:30"

    private fun row(feature: String, block: String, median: Double, mad: Double) =
        Baseline(seniorId = 1, featureName = feature, timeBlock = block, medianValue = median, madValue = mad, sampleCount = 14)

    private val baseline = listOf(
        row("inactivity_duration", "morning", 4717.0, 970.0),
        row("screen_idle_duration", "morning", 4246.0, 976.0),
        row("movement_score", "morning", 0.0346, 0.05),
        row("inactivity_duration", "afternoon", 4154.0, 388.0),
        row("screen_idle_duration", "afternoon", 4411.0, 440.0),
        row("movement_score", "afternoon", 0.0346, 0.05),
    )

    private fun at(hour: Int, minute: Int): Long = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, hour); set(Calendar.MINUTE, minute)
        set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    private fun reading(ts: Long, stillSec: Long, idleSec: Long, block: String = "morning") = SensorData(
        seniorId = 1, timestamp = ts, timeBlock = block, movementScore = 0.0346,
        inactivityDuration = stillSec, screenIdleDuration = idleSec,
        screenUnlockCount = 0, isCharging = false, stepCount = 0
    )

    private fun inputs(now: Long, r: SensorData?, nap: Boolean = false, asked: Boolean = false, gates: Map<String, Double> = emptyMap(), napAt: String = "13:00") =
        RoutineNow.Inputs(
            now = now, reading = r, wakeTime = wake, sleepTime = sleep,
            hasNap = nap, napTime = if (nap) napAt else null, napDurationMinutes = if (nap) 60 else null,
            baseline = baseline, gates = gates, alreadyAsked = asked
        )

    // ---- the real detector, for comparison ----

    @Suppress("UNCHECKED_CAST")
    private inline fun <reified T> proxy(crossinline answer: (String, Array<Any?>) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, m, args ->
            when (m.name) {
                "toString" -> "fake"; "hashCode" -> 0; "equals" -> false
                else -> answer(m.name, args ?: emptyArray())
            }
        } as T

    private val baselineDao: BaselineDao = proxy { name, args ->
        when (name) {
            "getBaselineByFeatureAndTimeBlock" -> baseline.firstOrNull { it.featureName == args[1] && it.timeBlock == args[2] }
            else -> error(name)
        }
    }

    private fun alertDao(gateScores: List<Double> = emptyList()): AlertDao = proxy { name, _ ->
        when (name) {
            "insert" -> 1L
            "getToleratedDeviationScores" -> gateScores
            "getConfirmedAlertCount" -> 0
            "getActiveAlert", "getActiveRoutineAlert", "getRecentLoggedAlert" -> null
            "updateSeverity", "updateReading" -> Unit
            else -> error(name)
        }
    }

    private val onboarding = SeniorOnboarding(
        seniorId = 1, wakeTime = wake, sleepTime = sleep, hasNap = false,
        activityLevel = "moderate", languagePreference = "en"
    )

    /** Feeds the detector the same quiet spell, one reading every 5 minutes, and returns when it first asks. */
    private fun detectorAsksAt(
        first: SensorData,
        gateScores: List<Double> = emptyList(),
        onboardingFor: SeniorOnboarding = onboarding,
        block: String = "morning"
    ): Long? = runBlocking {
        var t = first.timestamp + RoutineNow.CYCLE_MS
        while (t < first.timestamp + 6 * 3600_000L) {
            val since = (t - first.timestamp) / 1000
            val now = com.pup.seenior.baseline.SeedBaselineGenerator.resolveTimeBlock(t, wake, sleep).name.lowercase()
            if (now != block) return@runBlocking null
            val r = reading(t, first.inactivityDuration + since, first.screenIdleDuration + since, block)
            val found = MedianMadDetector.evaluate(1, r, onboardingFor, baselineDao, alertDao(gateScores))
            if (found.created.isNotEmpty()) return@runBlocking t
            t += RoutineNow.CYCLE_MS
        }
        null
    }

    @Test
    fun cardTimeIsTheReadingAtWhichTheDetectorAsks() {
        // Still and phone untouched since 8:45; latest reading at 9:30.
        val r = reading(at(9, 30), 45 * 60, 45 * 60)
        val s = RoutineNow.build(inputs(at(9, 32), r)) as RoutineNow.State.Live
        val detector = detectorAsksAt(r)
        assertNotNull(s.askAt)
        assertEquals(detector, s.askAt)
        // About 2 hr after 8:45: the untouched phone (2 hr 11 min) crosses before stillness (2 hr 19 min).
        assertEquals(at(11, 0), s.askAt)
    }

    @Test
    fun aRaisedGateMovesTheCardTheSameWayAsTheDetector() {
        val scores = listOf(2.9, 3.0, 3.1)
        val gate = com.pup.seenior.detection.FalseAlarmTolerance.thresholdFor(scores)
        val r = reading(at(9, 30), 45 * 60, 45 * 60)
        val s = RoutineNow.build(inputs(at(9, 32), r, gates = mapOf("inactivity" to gate, "screen_idle" to gate))) as RoutineNow.State.Live
        assertEquals(detectorAsksAt(r, scores), s.askAt)
        assertTrue(s.askAt!! > at(11, 0))
    }

    @Test
    fun countIsClippedToThePartOfTheDay() {
        // Still since the small hours: at 6:40 only the 40 minutes of morning count.
        val r = reading(at(6, 40), 5 * 3600, 5 * 3600)
        val s = RoutineNow.build(inputs(at(6, 40), r)) as RoutineNow.State.Live
        assertEquals(40 * 60L, s.stillSeconds)
    }

    @Test
    fun aNapAheadIsNamedAndTheCountRestartsAfterItAsTheDetectorDoes() {
        // 1:54 PM, just moved; nap 2:00-3:00 PM. Afternoon limit is about 1 hr 33 min.
        val r = reading(at(13, 54), 0, 600, "afternoon")
        val withNap = RoutineNow.build(inputs(at(13, 55), r, nap = true, napAt = "14:00")) as RoutineNow.State.Live
        val noNap = RoutineNow.build(inputs(at(13, 55), r)) as RoutineNow.State.Live
        assertEquals(at(14, 0) to at(15, 0), withNap.napAhead)
        assertNull(noNap.napAhead)
        // The count starts again at 3:00, so the ask is after 3:00 + the limit, and later than without the nap.
        assertTrue(withNap.askAt!! >= at(15, 0) + (withNap.limitSeconds * 1000).toLong() - RoutineNow.CYCLE_MS)
        assertTrue(withNap.askAt!! > noNap.askAt!!)
        // And the real detector, told about the same nap, asks at the same reading.
        val napOnboarding = onboarding.copy(hasNap = true, napTime = "14:00", napDurationMinutes = 60)
        assertEquals(detectorAsksAt(r, onboardingFor = napOnboarding, block = "afternoon"), withNap.askAt)
        assertTrue(RoutineNowText.napAhead("2:00 PM", "3:00 PM", "4:39 PM", false).startsWith("Your nap (2:00 PM - 3:00 PM) is not counted"))
    }

    @Test
    fun liveCountTicksFromTheLastMovementAndResetsWhenMoving() {
        val r = reading(at(9, 30), 45 * 60, 45 * 60)
        // Last real movement at 8:45; at 9:33:10 that is 48 min 10 s, between readings.
        val live = at(8, 45)
        val s = RoutineNow.build(inputs(at(9, 33) + 10_000, r).copy(liveLastMovementAt = live)) as RoutineNow.State.Live
        assertTrue(s.live)
        assertEquals(48 * 60L + 10, s.stillSeconds)
        // Same quiet spell, so the same ask reading as from the 9:30 reading alone.
        val fromReading = RoutineNow.build(inputs(at(9, 33), r)) as RoutineNow.State.Live
        assertEquals(fromReading.askAt, s.askAt)
        // Moved at 9:33 with the phone used 10 min ago, so stillness decides: the count goes back
        // to 0 and the ask moves later. (Moving does not reset the untouched-phone signal.)
        val r2 = reading(at(9, 30), 45 * 60, 10 * 60)
        val before = RoutineNow.build(inputs(at(9, 33), r2).copy(liveLastMovementAt = live)) as RoutineNow.State.Live
        val moved = RoutineNow.build(inputs(at(9, 33) + 5_000, r2).copy(liveLastMovementAt = at(9, 33))) as RoutineNow.State.Live
        assertEquals(5L, moved.stillSeconds)
        assertTrue(moved.askAt!! > before.askAt!!)
        assertEquals("48:10", RoutineNowText.ticking(48 * 60L + 10))
        assertEquals("1:02:05", RoutineNowText.ticking(3725))
    }

    @Test
    fun aMovementStampedJustAfterTheCardsClockIsZeroNotTheLastReading() {
        // The old reading says 32 min; a touch stamped 300 ms "in the future" must show 0, not 32 min.
        val r = reading(at(9, 30), 32 * 60, 32 * 60)
        val s = RoutineNow.build(inputs(at(9, 33), r).copy(liveLastMovementAt = at(9, 33) + 300)) as RoutineNow.State.Live
        assertTrue(s.live)
        assertEquals(0L, s.stillSeconds)
    }

    @Test
    fun countDoesNotGrowBetweenReadings() {
        // The senior may have moved since 9:30; only the next reading can say so.
        val r = reading(at(9, 30), 45 * 60, 45 * 60)
        val a = RoutineNow.build(inputs(at(9, 31), r)) as RoutineNow.State.Live
        val b = RoutineNow.build(inputs(at(9, 34), r)) as RoutineNow.State.Live
        assertEquals(45 * 60L, a.stillSeconds)
        assertEquals(a.stillSeconds, b.stillSeconds)
        assertEquals(at(9, 30), b.readingAt)
    }

    @Test
    fun nightShowsNoCount() {
        assertTrue(RoutineNow.build(inputs(at(3, 0), reading(at(3, 0), 3600, 3600, "night"))) is RoutineNow.State.Night)
    }

    @Test
    fun theNapSuppressesTheCard() {
        val r = reading(at(13, 20), 1200, 1200, "afternoon")
        assertTrue(RoutineNow.build(inputs(at(13, 20), r, nap = true)) is RoutineNow.State.Nap)
    }

    @Test
    fun recentScreenUseIsSaid() {
        val r = reading(at(10, 0), 3 * 3600, 120)
        val s = RoutineNow.build(inputs(at(10, 1), r)) as RoutineNow.State.Live
        assertTrue(s.screenInUse)
        assertFalse(RoutineNowText.screenInUse(false).isEmpty())
    }

    @Test
    fun anOpenAlertMeansAlreadyAsked() {
        val r = reading(at(10, 0), 3 * 3600, 3 * 3600)
        val s = RoutineNow.build(inputs(at(10, 1), r, asked = true)) as RoutineNow.State.Live
        assertTrue(s.alreadyAsked)
    }

    @Test
    fun aStaleReadingShowsNothing() {
        val r = reading(at(9, 0), 600, 600)
        assertTrue(RoutineNow.build(inputs(at(9, 30), r)) is RoutineNow.State.Hidden)
        assertTrue(RoutineNow.build(inputs(at(9, 30), null)) is RoutineNow.State.Hidden)
    }

    @Test
    fun notAskedBeforeThePartOfTheDayEndsWhenTheLimitIsBeyondIt() {
        // 12:20, moving just now: 10 minutes of morning left, far short of the limit.
        val r = reading(at(12, 20), 0, 0)
        val s = RoutineNow.build(inputs(at(12, 21), r)) as RoutineNow.State.Live
        assertNull(s.askAt)
        assertEquals(at(12, 30), s.blockEnd / 60_000 * 60_000)
    }

    @Test
    fun everyLineHasFilipino() {
        assertTrue(RoutineNowText.askAt("11:00 AM", true).contains("ligtas at maayos"))
        assertTrue(RoutineNowText.nap(true).startsWith("Oras ng pahinga"))
        assertTrue(RoutineNowText.title(true).isNotBlank())
    }
}
