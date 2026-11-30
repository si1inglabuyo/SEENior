package com.pup.seenior.ui.family

import com.pup.seenior.detection.MedianMad
import com.pup.seenior.network.dto.RoutineRowDto
import com.pup.seenior.network.dto.RoutineTimingDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Figures from Violeta's learned routine in the cloud on 2026-11-30. */
class RoutineAskWordingTest {

    private fun row(feature: String, block: String, median: Double, mad: Double, seed: Boolean = false) =
        RoutineRowDto(feature, block, median, mad, 14, seed)

    private val rows = listOf(
        row("inactivity_duration", "morning", 4717.0, 970.0),
        row("screen_idle_duration", "morning", 4246.0, 976.0),
        row("inactivity_duration", "afternoon", 4154.0, 388.0),
        row("screen_idle_duration", "afternoon", 4411.0, 440.0),
        row("inactivity_duration", "evening", 4109.0, 1412.0),
        row("screen_idle_duration", "evening", 2478.0, 688.0),
        row("inactivity_duration", "night", 13896.0, 1345.0),
    )

    private val timing = RoutineTimingDto(
        morningStart = 360, afternoonStart = 750, eveningStart = 1140, nightStart = 90
    )

    @Test
    fun morningMatchesTheDesign() {
        assertEquals(
            "The app asks if the senior is safe and well after about 2 hr 19 min without moving, or 2 hr 11 min without using the phone.",
            RoutineAskWording.box(rows, "morning", learned = true, fil = false)
        )
    }

    @Test
    fun afternoonAndEveningMatchTheDatabase() {
        assertTrue(RoutineAskWording.box(rows, "afternoon", true, false)!!.contains("1 hr 33 min without moving, or 1 hr 41 min"))
        assertTrue(RoutineAskWording.box(rows, "evening", true, false)!!.contains("2 hr 36 min without moving, or 1 hr 24 min"))
    }

    @Test
    fun limitIsTheDetectorsGateInSeconds() {
        val w = RoutineAskWording.working(rows[0])
        // At the limit the modified z-score is exactly the 2.5 gate.
        assertEquals(2.5, MedianMad.MODIFIED_Z_SCALE * (w.limit - w.usual) / w.spread, 1e-9)
    }

    @Test
    fun aSmallMadIsFlooredAtFiveMinutes() {
        val w = RoutineAskWording.working(row("inactivity_duration", "afternoon", 3000.0, 60.0))
        assertEquals(300.0, w.spread, 0.0)
    }

    @Test
    fun nightHasNoBoxButASleepLine() {
        assertNull(RoutineAskWording.box(rows, "night", true, false))
        assertNull(RoutineAskWording.stillWorking(rows, "night", true))
        assertTrue(RoutineAskWording.nightLine(null, false).startsWith("Not asked during the senior's usual sleep"))
    }

    @Test
    fun hiddenWhileThePartOfTheDayIsStillTheSetupGuess() {
        assertNull(RoutineAskWording.box(rows, "morning", learned = false, fil = false))
        assertNull(RoutineAskWording.stillWorking(rows, "morning", learned = false))
    }

    @Test
    fun oneSignalOnlyDropsTheOr() {
        val onlyStill = rows.filter { it.featureName == "inactivity_duration" }
        val text = RoutineAskWording.box(onlyStill, "morning", true, false)!!
        assertFalse(text.contains(" or "))
    }

    @Test
    fun currentBlockFollowsTheSeniorsHoursAndWrapsPastMidnight() {
        assertEquals("morning", RoutineAskWording.currentBlock(timing, 9 * 60))
        assertEquals("afternoon", RoutineAskWording.currentBlock(timing, 12 * 60 + 30))
        assertEquals("evening", RoutineAskWording.currentBlock(timing, 23 * 60))
        assertEquals("evening", RoutineAskWording.currentBlock(timing, 60)) // 1:00 AM, before night starts at 1:30
        assertEquals("night", RoutineAskWording.currentBlock(timing, 3 * 60))
        assertNull(RoutineAskWording.currentBlock(null, 9 * 60))
    }

    @Test
    fun sheetShowsTheWorking() {
        val w = RoutineAskWording.stillWorking(rows, "morning", true)
        assertNotNull(w)
        assertEquals("Why about 2 hr 19 min?", RoutineAskWording.sheetTitle(w!!, false))
        val lines = RoutineAskWording.sheetLines(w, false).toMap()
        assertEquals("1 hr 19 min", lines["Usually still"])
        assertEquals("± 16 min", lines["Normal day-to-day change"])
        assertEquals("3.7 × 16 min = 60 min", lines["Extra room the app allows"])
        assertEquals("2 hr 19 min", lines["Asks after about"])
    }

    @Test
    fun everyLineHasFilipinoAndNoPronouns() {
        val en = listOf(
            RoutineAskWording.box(rows, "morning", true, false)!!,
            RoutineAskWording.nightLine(null, false),
            RoutineAskWording.sheetIntro("morning", false),
            RoutineAskWording.sheetHowItAsks(false),
            RoutineAskWording.sheetWhyAbout(false),
        )
        en.forEach { line ->
            listOf(" she ", " her ", " he ", " his ", " him ").forEach { assertFalse("$line has '$it'", " $line ".lowercase().contains(it)) }
        }
        assertTrue(RoutineAskWording.box(rows, "morning", true, true)!!.contains("Itatanong po"))
        assertEquals("NGAYON", RoutineAskWording.nowBadge(true))
    }
}
