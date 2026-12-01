package com.pup.seenior.network

import com.pup.seenior.database.entities.Baseline
import com.pup.seenior.database.entities.BaselineHistory
import com.pup.seenior.database.entities.DailyAggregate
import com.pup.seenior.detection.IsolationForestFeatureBackfill
import com.pup.seenior.detection.AggregateFeatures
import com.pup.seenior.detection.IsolationForestDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Locale

class IsolationForestSyncerTest {

    private val today = LocalDate.of(2026, 12, 1)

    private fun aggregate(
        date: String,
        block: String = "afternoon",
        score: Double? = 0.71,
        features: String? = "mov=-2.81;inact=3.40;idle=0.00;unlock=-1.20;steps=-2.44;chg=0"
    ) = DailyAggregate(
        seniorId = 1,
        date = date,
        timeBlock = block,
        avgMovementScore = 0.1,
        totalInactivityDuration = 3600,
        avgScreenIdleDuration = 1800,
        totalScreenUnlocks = 2,
        totalSteps = 100,
        isChargingMajority = false,
        sampleCount = 60,
        isolationForestScore = score,
        isolationForestFeatures = features
    )

    @Test
    fun encodeAndDecodeRoundTrip() {
        val encoded = AggregateFeatures.encode(doubleArrayOf(-2.814, 3.4, 0.0, -1.2, -2.44, 1.0))
        assertEquals("mov=-2.81;inact=3.40;idle=0.00;unlock=-1.20;steps=-2.44;chg=1", encoded)
        val decoded = AggregateFeatures.decode(encoded)!!
        assertEquals(-2.81, decoded.getValue("mov"), 1e-9)
        assertEquals(1.0, decoded.getValue("chg"), 1e-9)
    }

    @Test
    fun encodeUsesAPointWhateverTheLocale() {
        val saved = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            assertTrue(AggregateFeatures.encode(doubleArrayOf(-1.5, 0.0, 0.0, 0.0, 0.0, 0.0)).startsWith("mov=-1.50;"))
        } finally {
            Locale.setDefault(saved)
        }
    }

    @Test
    fun malformedFeaturesDecodeToNull() {
        assertNull(AggregateFeatures.decode(null))
        assertNull(AggregateFeatures.decode("mov=x;inact=1"))
        assertNull(AggregateFeatures.decode("mov=1"))
    }

    @Test
    fun scoredBlocksAreSentWithTheirFeaturesAndFlag() {
        val sent = IsolationForestSyncer.build(listOf(aggregate("2026-11-30")), today).single()
        assertEquals("afternoon", sent.timeBlock)
        assertEquals(IsolationForestDetector.THRESHOLD, sent.threshold, 1e-9)
        assertTrue(sent.flagged)
        assertEquals(-2.81, sent.zMovement!!, 1e-9)
        assertEquals(3.40, sent.zInactivity!!, 1e-9)
        assertEquals(false, sent.isCharging)
    }

    @Test
    fun anOrdinaryBlockIsSentUnflagged() {
        val sent = IsolationForestSyncer.build(listOf(aggregate("2026-11-30", score = 0.48)), today).single()
        assertFalse(sent.flagged)
    }

    @Test
    fun unscoredAndOldBlocksAreLeftOut() {
        val sent = IsolationForestSyncer.build(
            listOf(aggregate("2026-11-30", score = null), aggregate("2026-10-01")),
            today
        )
        assertTrue(sent.isEmpty())
    }

    @Test
    fun blocksScoredBeforeFeaturesWereKeptGoWithoutThem() {
        val sent = IsolationForestSyncer.build(listOf(aggregate("2026-11-30", features = null)), today).single()
        assertNull(sent.zMovement)
        assertNull(sent.isCharging)
    }

    private val features = listOf(
        "movement_score", "inactivity_duration", "screen_idle_duration", "screen_unlock_count", "step_count"
    )

    /** One night's baseline copy for the afternoon block; [median] shifts every feature. */
    private fun copy(date: String, median: Double, estimate: Boolean = false) = features.map {
        BaselineHistory(
            seniorId = 1, date = date, featureName = it, timeBlock = "afternoon",
            medianValue = median, madValue = 1000.0, sampleCount = 14, isSeed = false, isEstimate = estimate
        )
    }

    private fun scoredOn(date: String) = aggregate("2026-11-19", features = null).copy(
        aggregateId = 5,
        createdAt = LocalDate.parse(date).atTime(1, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
    )

    @Test
    fun backfillUsesTheBaselineOfTheNightTheBlockWasScored() {
        val history = copy("2026-11-18", 0.0) + copy("2026-11-20", 500.0) + copy("2026-11-25", 900.0)
        val (id, encoded) = IsolationForestFeatureBackfill.compute(
            listOf(scoredOn("2026-11-20")), history, ZoneOffset.UTC
        ).single()

        val thatNight = copy("2026-11-20", 500.0).map {
            Baseline(seniorId = 1, featureName = it.featureName, timeBlock = it.timeBlock,
                medianValue = it.medianValue, madValue = it.madValue, sampleCount = it.sampleCount)
        }
        val expected = AggregateFeatures.encode(
            AggregateFeatures.vector(scoredOn("2026-11-20"), thatNight), estimated = true
        )
        assertEquals(5, id)
        assertEquals(expected, encoded)
        assertTrue(AggregateFeatures.isEstimated(encoded))
    }

    @Test
    fun backfillNeverTouchesFeaturesSavedAtScoringTime() {
        val saved = scoredOn("2026-11-20").copy(isolationForestFeatures = "mov=-1.00;inact=0.00;idle=0.00;unlock=0.00;steps=0.00;chg=0")
        assertTrue(IsolationForestFeatureBackfill.compute(listOf(saved), copy("2026-11-20", 0.0), ZoneOffset.UTC).isEmpty())
    }

    @Test
    fun estimatedFeaturesAreSentMarked() {
        val row = aggregate("2026-11-30", features = "mov=-1.00;inact=2.00;idle=0.00;unlock=0.00;steps=0.00;chg=1;est=1")
        val sent = IsolationForestSyncer.build(listOf(row), today).single()
        assertTrue(sent.featuresEstimated)
        assertEquals(-1.0, sent.zMovement!!, 1e-9)
        assertEquals(true, sent.isCharging)
        assertFalse(IsolationForestSyncer.build(listOf(aggregate("2026-11-30")), today).single().featuresEstimated)
    }
}
