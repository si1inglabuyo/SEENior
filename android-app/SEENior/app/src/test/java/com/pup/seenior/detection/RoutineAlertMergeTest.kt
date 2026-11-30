package com.pup.seenior.detection

import com.pup.seenior.database.dao.AlertDao
import com.pup.seenior.database.dao.BaselineDao
import com.pup.seenior.database.entities.Alert
import com.pup.seenior.database.entities.Baseline
import com.pup.seenior.database.entities.SensorData
import com.pup.seenior.database.entities.SeniorOnboarding
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy
import java.util.Calendar

/**
 * One quiet spell trips stillness and the untouched phone together. They must share one open
 * alert (asked once, one family notice, one barangay incident), not open one each.
 */
class RoutineAlertMergeTest {

    private val onboarding = SeniorOnboarding(
        seniorId = 1, wakeTime = "06:00", sleepTime = "22:00", hasNap = false,
        activityLevel = "moderate", languagePreference = "en"
    )

    private val baselines = listOf(
        Baseline(seniorId = 1, featureName = "inactivity_duration", timeBlock = "morning", medianValue = 2753.0, madValue = 1108.0, sampleCount = 14),
        Baseline(seniorId = 1, featureName = "screen_idle_duration", timeBlock = "morning", medianValue = 2335.0, madValue = 412.5, sampleCount = 14),
        Baseline(seniorId = 1, featureName = "movement_score", timeBlock = "morning", medianValue = 0.0346, madValue = 0.05, sampleCount = 14),
    )

    private val baselineDao: BaselineDao = proxy { name, args ->
        when (name) {
            "getBaselineByFeatureAndTimeBlock" -> baselines.firstOrNull { it.featureName == args[1] && it.timeBlock == args[2] }
            else -> error("BaselineDao.$name not expected")
        }
    }

    /** An in-memory Alerts table holding only what the detector touches. */
    private class Table {
        val rows = mutableListOf<Alert>()
        private val open = setOf("pending", "acknowledged_family", "escalated_barangay")
        fun openOf(types: List<*>) = rows.lastOrNull { it.triggerType in types && it.status in open }
        fun set(id: Any?, f: (Alert) -> Alert) {
            val i = rows.indexOfFirst { it.alertId == id }
            rows[i] = f(rows[i])
        }
        /** Alerts someone is asked about, not the logged low-risk notes. */
        fun asked() = rows.filter { it.triggerType in MedianMadDetector.ROUTINE_TRIGGERS && it.riskLevel != "low" }
    }

    private fun alertDao(t: Table): AlertDao = proxy { name, args ->
        when (name) {
            "insert" -> {
                val a = args[0] as Alert
                t.rows += a.copy(alertId = t.rows.size + 1)
                t.rows.size.toLong()
            }
            "getToleratedDeviationScores" -> emptyList<Double>()
            "getConfirmedAlertCount" -> 0
            "getRecentLoggedAlert" -> null
            "getById" -> t.rows.firstOrNull { it.alertId == args[0] }
            "getActiveAlert" -> t.openOf(listOf(args[1]))
            "getActiveRoutineAlert" -> t.openOf(args[1] as List<*>)
            "updateSeverity" -> t.set(args[0]) { it.copy(riskLevel = args[1] as String, deviationScore = args[2] as Double) }
            "updateRiskLevel" -> t.set(args[0]) { it.copy(riskLevel = args[1] as String) }
            "updateReading" -> Unit
            "updateEscalationSteps" -> t.set(args[0]) { it.copy(escalationSteps = args[1] as String) }
            else -> error("AlertDao.$name not expected")
        }
    }

    @Suppress("UNCHECKED_CAST")
    private inline fun <reified T> proxy(crossinline answer: (String, Array<Any?>) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args ->
            when (method.name) {
                "toString" -> "fake"
                "hashCode" -> 0
                "equals" -> false
                else -> answer(method.name, args ?: emptyArray())
            }
        } as T

    private fun at(hour: Int, minute: Int): Long = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, hour); set(Calendar.MINUTE, minute)
        set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    private fun reading(hour: Int, minute: Int, stillMin: Long, screenIdleMin: Long) = SensorData(
        seniorId = 1, timestamp = at(hour, minute), timeBlock = "morning", movementScore = 0.0346,
        inactivityDuration = stillMin * 60, screenIdleDuration = screenIdleMin * 60,
        screenUnlockCount = 0, isCharging = false, stepCount = 0
    )

    private fun evaluate(t: Table, r: SensorData) = runBlocking {
        MedianMadDetector.evaluate(1, r, onboarding, baselineDao, alertDao(t))
    }

    @Test
    fun stillnessAndUntouchedPhoneInOneReadingOpenOneAlert() {
        val t = Table()
        val found = evaluate(t, reading(10, 0, stillMin = 180, screenIdleMin = 180))

        assertEquals(1, found.created.size)
        val alert = t.asked().single()
        assertEquals("inactivity", alert.triggerType)
        assertTrue(MedianMadDetector.hasJoined(alert.escalationSteps, "screen_idle"))
    }

    @Test
    fun aLaterSignalJoinsTheOpenAlertOnce() {
        val t = Table()
        // Stillness only: the screen was used 20 min ago, well inside its own usual.
        evaluate(t, reading(10, 0, stillMin = 180, screenIdleMin = 20))
        assertFalse(MedianMadDetector.hasJoined(t.asked().single().escalationSteps, "screen_idle"))

        // Later polls: the untouched phone now crosses too, twice.
        val later = evaluate(t, reading(10, 30, stillMin = 210, screenIdleMin = 180))
        evaluate(t, reading(10, 35, stillMin = 215, screenIdleMin = 185))

        assertTrue(later.created.isEmpty())
        val steps = t.asked().single().escalationSteps
        assertEquals(1, Regex(MedianMadDetector.STEP_SIGNAL_JOINED).findAll(steps).count())
    }

    @Test
    fun aJoiningSignalKeepsTheAlertsOwnTypeAndScore() {
        val t = Table()
        evaluate(t, reading(10, 0, stillMin = 180, screenIdleMin = 20))
        val opened = t.asked().single()

        evaluate(t, reading(10, 30, stillMin = 180, screenIdleMin = 240))

        val after = t.asked().single()
        assertEquals("inactivity", after.triggerType)
        assertEquals(opened.deviationScore!!, after.deviationScore!!, 0.0)
    }

    @Test
    fun aJoiningSignalNeverLowersTheLevel() {
        val t = Table()
        evaluate(t, reading(10, 0, stillMin = 180, screenIdleMin = 20))
        t.set(t.asked().single().alertId) { it.copy(riskLevel = "high") }

        evaluate(t, reading(10, 30, stillMin = 180, screenIdleMin = 180))

        assertEquals("high", t.asked().single().riskLevel)
    }

    @Test
    fun aClosedAlertDoesNotAbsorbTheNextQuietSpell() {
        val t = Table()
        evaluate(t, reading(10, 0, stillMin = 180, screenIdleMin = 180))
        t.set(t.asked().single().alertId) { it.copy(status = "self_cancelled") }

        val next = evaluate(t, reading(10, 30, stillMin = 180, screenIdleMin = 180))

        assertEquals(1, next.created.size)
        assertEquals(2, t.asked().size)
    }

    @Test
    fun fallsSosAndTheForestFlagAreNotRoutineSignals() {
        val routine = MedianMadDetector.ROUTINE_TRIGGERS
        assertEquals(setOf("inactivity", "movement", "screen_idle"), routine.toSet())
        listOf("fall_pattern", "sos", "ml_flag").forEach { assertFalse(it in routine) }
    }
}
