package com.pup.seenior.detection

import com.pup.seenior.database.entities.Alert
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class RoutineEvidenceTest {

    /** The server's numbers-only pattern (backend `ROUTINE_EVIDENCE_PATTERN`). */
    private val serverPattern = Regex(
        "^(z|gate|value|usual|mad|old)=[0-9]+(\\.[0-9]+)?(;(z|gate|value|usual|mad|old)=[0-9]+(\\.[0-9]+)?)*$"
    )

    private val pilotStart =
        LocalDate.of(2026, 11, 16).atStartOfDay(ZoneId.of("Asia/Manila")).toInstant().toEpochMilli()

    private fun alert(trigger: String, z: Double? = 2.8412, gate: Double? = 2.5) = Alert(
        seniorId = 1, syncId = "x", triggerType = trigger, riskLevel = "medium", timeBlock = "morning",
        deviationScore = z, readingValue = 4320.4, usualValue = 1800.0, usualSpread = 600.0, gateValue = gate,
        triggeredAt = pilotStart + 1
    )

    @Test
    fun `a stillness alert sends its score, gate and minutes as seconds`() {
        val text = RoutineEvidence.encode(alert("inactivity"))!!
        assertEquals("z=2.84;gate=2.50;value=4320;usual=1800;mad=600", text)
        assertTrue(serverPattern.matches(text))
    }

    @Test
    fun `movement keeps its decimals`() {
        val a = alert("movement").copy(readingValue = 0.05, usualValue = 0.3, usualSpread = 0.05)
        val text = RoutineEvidence.encode(a)!!
        assertEquals("z=2.84;gate=2.50;value=0.050;usual=0.300;mad=0.050", text)
        assertTrue(serverPattern.matches(text))
    }

    @Test
    fun `an older alert leaves out what it never stored`() {
        val text = RoutineEvidence.encode(alert("screen_idle", gate = null).copy(readingValue = null, usualValue = null, usualSpread = null))
        assertEquals("z=2.84", text)
    }

    @Test
    fun `other triggers and alerts without a score send nothing`() {
        assertNull(RoutineEvidence.encode(alert("fall_pattern")))
        assertNull(RoutineEvidence.encode(alert("ml_flag")))
        assertNull(RoutineEvidence.encode(alert("sos")))
        assertNull(RoutineEvidence.encode(alert("inactivity", z = null)))
    }

    @Test
    fun `an alert from before the pilot start is sent as stored and marked old`() {
        val old = alert("inactivity", gate = null).copy(
            deviationScore = 5.2, readingValue = null, usualValue = null, usualSpread = null,
            triggeredAt = pilotStart - 1
        )
        val text = RoutineEvidence.encode(old)!!
        assertEquals("z=5.20;old=1", text)
        assertTrue(serverPattern.matches(text))
        assertFalse("old=1" in RoutineEvidence.encode(alert("inactivity"))!!)
    }
}
