package com.pup.seenior.network

import com.pup.seenior.database.entities.DailyAggregate
import com.pup.seenior.database.entities.MlModelMetadata
import com.pup.seenior.database.entities.SeniorOnboarding
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

class TrainingRunPayloadTest {

    private val manila = ZoneId.of("Asia/Manila")
    private val onboarding = SeniorOnboarding(
        seniorId = 1,
        wakeTime = "06:00",
        sleepTime = "22:00",
        hasNap = false,
        activityLevel = "light",
        languagePreference = "en",
    )

    /** A run trained at 22:05 Manila time on [night], the way the nightly worker does. */
    private fun run(night: LocalDate, type: String = "isolation_forest"): MlModelMetadata {
        val trainedAt = LocalDateTime.of(night, java.time.LocalTime.of(22, 5)).atZone(manila).toInstant().toEpochMilli()
        return MlModelMetadata(
            modelType = type,
            modelVersion = "1.0.0",
            trainedAt = trainedAt,
            modelFilePath = "in-memory",
            featureNames = "[]",
        )
    }

    /** One usable block-day. Sample count 100 clears the 80% bar for every block length. */
    private fun block(date: LocalDate, timeBlock: String, sampleCount: Int = 100) = DailyAggregate(
        seniorId = 1,
        date = date.toString(),
        timeBlock = timeBlock,
        avgMovementScore = 0.1,
        totalInactivityDuration = 3600,
        avgScreenIdleDuration = 1800,
        totalScreenUnlocks = 2,
        totalSteps = 100,
        isChargingMajority = false,
        sampleCount = sampleCount,
    )

    /** The 14 days ending on [last], four parts each. */
    private fun fortnight(last: LocalDate, sampleCount: Int = 100): List<DailyAggregate> =
        (0 until 14).flatMap { back ->
            val day = last.minusDays(back.toLong())
            listOf("morning", "afternoon", "evening", "night").map { block(day, it, sampleCount) }
        }

    private val night = LocalDate.of(2026, 11, 25)

    @Test
    fun a_full_fortnight_gives_56_rows_and_the_seed_is_the_training_time() {
        val r = run(night)
        val out = TrainingRunPayload.build(listOf(r), fortnight(night), onboarding)
        assertEquals(1, out.size)
        assertEquals(r.trainedAt, out[0].seed)
        assertEquals(56, out[0].trainingRows)
        assertEquals("1.0.0", out[0].modelVersion)
    }

    @Test
    fun days_after_the_night_are_not_counted() {
        val later = fortnight(night.plusDays(1))
        val out = TrainingRunPayload.build(listOf(run(night)), later, onboarding)
        // Only the overlap with the window that ends on the night counts.
        assertEquals(LocalDate.of(2026, 11, 13).toString(), later.minOf { it.date })
        assertEquals(52, out[0].trainingRows)
    }

    @Test
    fun days_older_than_the_fortnight_are_not_counted() {
        val rows = fortnight(night) + block(night.minusDays(14), "morning") + block(night.minusDays(14), "night")
        val out = TrainingRunPayload.build(listOf(run(night)), rows, onboarding)
        assertEquals(56, out[0].trainingRows)
    }

    @Test
    fun thin_blocks_are_not_counted() {
        // Half the blocks are too thin to be usable (5 of 96 readings).
        val rows = fortnight(night).mapIndexed { i, a -> if (i % 2 == 0) a.copy(sampleCount = 5) else a }
        val out = TrainingRunPayload.build(listOf(run(night)), rows, onboarding)
        assertEquals(28, out[0].trainingRows)
    }

    @Test
    fun a_run_with_fewer_than_20_usable_rows_is_left_out() {
        val rows = fortnight(night).take(10)
        val out = TrainingRunPayload.build(listOf(run(night)), rows, onboarding)
        assertTrue(out.isEmpty())
    }

    @Test
    fun other_model_types_are_left_out() {
        val out = TrainingRunPayload.build(
            listOf(run(night, type = "routine")),
            fortnight(night),
            onboarding
        )
        assertTrue(out.isEmpty())
    }

    @Test
    fun runs_come_out_oldest_first_with_their_own_windows() {
        val earlier = LocalDate.of(2026, 11, 20)
        val rows = fortnight(night)
        val out = TrainingRunPayload.build(listOf(run(night), run(earlier)), rows, onboarding)
        assertEquals(2, out.size)
        assertTrue(out[0].seed < out[1].seed)
        assertTrue(out[0].trainingRows <= 56 && out[1].trainingRows <= 56)
    }
}
