package com.pup.seenior.network

import com.pup.seenior.database.entities.DailyAggregate
import com.pup.seenior.database.entities.SeniorOnboarding
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class DailyAggregateSyncerTest {

    private val today = LocalDate.of(2026, 12, 1)

    // Wake 06:00, sleep 22:00: a full morning block holds 64 five-minute readings, 80% is 52.
    private val onboarding = SeniorOnboarding(
        seniorId = 1, wakeTime = "06:00", sleepTime = "22:00", hasNap = false,
        activityLevel = "moderate", languagePreference = "en"
    )

    private fun row(date: String, block: String = "morning", samples: Int? = 60, steps: Int = 83, id: Int = 0) =
        DailyAggregate(
            aggregateId = id, seniorId = 1, date = date, timeBlock = block, avgMovementScore = 0.04,
            totalInactivityDuration = 1461, avgScreenIdleDuration = 1765, totalScreenUnlocks = 4,
            totalSteps = steps, isChargingMajority = false, sampleCount = samples
        )

    @Test
    fun `the figures the baseline learns from are sent as they are`() {
        val r = DailyAggregateSyncer.build(listOf(row("2026-11-30")), onboarding, today).single()
        assertEquals("2026-11-30", r.day)
        assertEquals("morning", r.timeBlock)
        assertEquals(83, r.stepCount)
        assertEquals(4, r.screenUnlockCount)
        assertEquals(1461L, r.inactivityDuration)
        assertEquals(1765L, r.screenIdleDuration)
        assertEquals(60, r.sampleCount)
    }

    @Test
    fun `a thin block is marked as not used, the same rule the baseline applies`() {
        val rows = DailyAggregateSyncer.build(
            listOf(row("2026-11-29", samples = 60), row("2026-11-30", samples = 10), row("2026-11-28", samples = null)),
            onboarding, today
        )
        assertEquals(listOf(false, true, false), rows.map { it.usedInBaseline })
    }

    @Test
    fun `without onboarding hours nothing is claimed as used`() {
        assertFalse(DailyAggregateSyncer.build(listOf(row("2026-11-30")), null, today).single().usedInBaseline)
    }

    @Test
    fun `a block-day rolled up twice sends the newest row`() {
        val r = DailyAggregateSyncer.build(
            listOf(row("2026-11-30", steps = 10, id = 1), row("2026-11-30", steps = 83, id = 2)), onboarding, today
        ).single()
        assertEquals(83, r.stepCount)
    }

    @Test
    fun `only the last ninety days are sent, oldest first`() {
        val rows = DailyAggregateSyncer.build(
            listOf(row("2026-08-01"), row("2026-09-15"), row("2026-11-30"), row("2026-11-20"), row("2026-11-20", block = "afternoon")),
            onboarding, today
        )
        assertEquals(
            listOf("2026-09-15:morning", "2026-11-20:afternoon", "2026-11-20:morning", "2026-11-30:morning"),
            rows.map { "${it.day}:${it.timeBlock}" }
        )
    }

    @Test
    fun `a changed day changes the signature`() {
        val a = DailyAggregateSyncer.build(listOf(row("2026-11-30")), onboarding, today)
        val b = DailyAggregateSyncer.build(listOf(row("2026-11-30", steps = 84)), onboarding, today)
        assertTrue(DailyAggregateSyncer.signatureOf(a) != DailyAggregateSyncer.signatureOf(b))
    }
}
