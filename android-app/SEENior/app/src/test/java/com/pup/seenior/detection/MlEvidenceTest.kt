package com.pup.seenior.detection

import com.pup.seenior.database.entities.Baseline
import com.pup.seenior.database.entities.BaselineHistory
import com.pup.seenior.database.entities.DailyAggregate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MlEvidenceTest {

    /** The server's numbers-only pattern (backend `ML_EVIDENCE_PATTERN`). */
    private val serverPattern = Regex(
        "^(score|thr|rows|move|still|idle|unlock|steps|charging|est)=[0-9]+(\\.[0-9]+)?" +
            "(;(score|thr|rows|move|still|idle|unlock|steps|charging|est)=[0-9]+(\\.[0-9]+)?)*$"
    )

    @Test
    fun `encodes the score and the six figures as positive numbers`() {
        val text = MlEvidence.encode(0.67123, doubleArrayOf(-1.2, 2.314, 0.0, -0.5, -1.8, 1.0), trainingRows = 23)
        assertEquals(
            "score=0.6712;thr=0.64;rows=23;move=1.20;still=2.31;idle=0.00;unlock=0.50;steps=1.80;charging=1",
            text
        )
        assertTrue(serverPattern.matches(text))
    }

    private fun baseline(feature: String, median: Double, mad: Double) =
        Baseline(seniorId = 1, featureName = feature, timeBlock = "afternoon", medianValue = median, madValue = mad, sampleCount = 10)

    private fun history(feature: String, median: Double, mad: Double) = BaselineHistory(
        seniorId = 1, date = "2026-11-21", featureName = feature, timeBlock = "afternoon",
        medianValue = median, madValue = mad, sampleCount = 10, isSeed = false, isEstimate = false
    )

    private val aggregate = DailyAggregate(
        seniorId = 1, date = "2026-11-21", timeBlock = "afternoon",
        avgMovementScore = 0.10, totalInactivityDuration = 7200, avgScreenIdleDuration = 3600,
        totalScreenUnlocks = 2, totalSteps = 100, isChargingMajority = false,
        sampleCount = 64, isolationForestScore = 0.6712
    )

    private val features = listOf(
        "movement_score" to (0.30 to 0.05),
        "inactivity_duration" to (3600.0 to 900.0),
        "screen_idle_duration" to (3600.0 to 600.0),
        "screen_unlock_count" to (6.0 to 2.0),
        "step_count" to (1000.0 to 300.0)
    )

    @Test
    fun `rebuilds an old flag from the fingerprint saved that day and marks it an estimate`() {
        val saved = features.map { (f, mv) -> history(f, mv.first, mv.second) }
        // Today's fingerprint differs; the day's copy must win.
        val today = features.map { (f, _) -> baseline(f, 0.0, 1000.0) }

        val text = MlEvidence.reconstruct(aggregate, saved, today)!!

        assertTrue(text.startsWith("score=0.6712;thr=0.64;move="))
        assertTrue(text.endsWith(";charging=0;est=1"))
        assertTrue("still=4.00" in text)  // (7200 - 3600) / 900
        assertTrue("rows=" !in text)       // not known afterwards
        assertTrue(serverPattern.matches(text))
    }

    @Test
    fun `falls back to today's fingerprint when no copy was saved that day`() {
        val today = features.map { (f, mv) -> baseline(f, mv.first, mv.second) }
        val text = MlEvidence.reconstruct(aggregate, emptyList(), today)!!
        assertTrue("still=4.00" in text)
    }

    @Test
    fun `a block the forest never scored has nothing to rebuild`() {
        val today = features.map { (f, mv) -> baseline(f, mv.first, mv.second) }
        assertNull(MlEvidence.reconstruct(aggregate.copy(isolationForestScore = null), emptyList(), today))
    }
}
