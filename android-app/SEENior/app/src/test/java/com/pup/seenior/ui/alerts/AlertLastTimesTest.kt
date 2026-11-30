package com.pup.seenior.ui.alerts

import com.pup.seenior.database.entities.Alert
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** "Last moved" and "Last used the phone" on the alert details, above "Phone asked". */
class AlertLastTimesTest {

    private val asked = 1_000_000_000L

    private fun alert(type: String, still: Long? = null, idle: Long? = null, reading: Double? = null) = Alert(
        seniorId = 1, syncId = "x", triggerType = type, riskLevel = "medium", timeBlock = "afternoon",
        triggeredAt = asked, stillSeconds = still, idleSeconds = idle, readingValue = reading
    )

    @Test
    fun bothTimesComeFromWhatTheAlertStored() {
        val a = alert("inactivity", still = 6420, idle = 6900)
        assertEquals(asked - 6420_000, lastMovedAt(a))
        assertEquals(asked - 6900_000, lastUsedAt(a))
    }

    @Test
    fun anOlderAlertShowsOnlyItsOwnSignal() {
        val still = alert("inactivity", reading = 3000.0)
        assertEquals(asked - 3000_000, lastMovedAt(still))
        assertNull(lastUsedAt(still))
        val idle = alert("screen_idle", reading = 4000.0)
        assertNull(lastMovedAt(idle))
        assertEquals(asked - 4000_000, lastUsedAt(idle))
    }

    @Test
    fun fallsAndSosHaveNeither() {
        assertNull(lastMovedAt(alert("fall_pattern", still = 100, idle = 100)))
        assertNull(lastUsedAt(alert("sos", still = 100, idle = 100)))
    }
}
