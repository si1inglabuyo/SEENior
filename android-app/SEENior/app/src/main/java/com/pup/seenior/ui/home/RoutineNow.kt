package com.pup.seenior.ui.home

import com.pup.seenior.baseline.SeedBaselineGenerator
import com.pup.seenior.database.entities.Baseline
import com.pup.seenior.database.entities.SensorData
import com.pup.seenior.detection.FuzzyRiskClassifier
import com.pup.seenior.detection.MedianMadDetector
import com.pup.seenior.detection.MedianMadDetector.Verdict
import com.pup.seenior.ui.routine.SeniorRoutineModel

/**
 * "My routine right now", the Home card (2026-11-30): how long the senior has been still in this
 * part of the day, and about when the app will ask if they are safe and well.
 *
 * Everything comes from this phone (the latest `Sensor_Data` reading, the local `Baseline`, the
 * block's gate from `Alerts`) and nothing leaves it (CLAUDE.md section 11). The ask time is not a
 * separate formula: it steps forward one sampling cycle at a time, from the latest reading, and
 * asks [MedianMadDetector.decide] the same question the detector will ask then, with the same
 * clipping, nap rule and time of day. It assumes the senior stays still and does not use the
 * phone. Pure, so it is unit-tested; display only, detection never reads it.
 */
object RoutineNow {

    /** The sampling cycle: the detector looks once per reading. */
    const val CYCLE_MS = 5 * 60_000L

    /** A reading older than this means the phone stopped collecting; the card then shows no count. */
    const val STALE_MS = 15 * 60_000L

    sealed interface State {
        /** Nothing to show: no setup yet, no baseline for this part of the day, or no fresh reading. */
        data object Hidden : State

        /** Night: not asked while asleep. */
        data class Night(val window: SeniorRoutineModel.Window) : State

        /** Inside the declared nap: the app does not ask now. */
        data class Nap(val window: SeniorRoutineModel.Window) : State

        data class Live(
            val window: SeniorRoutineModel.Window,
            /**
             * Still this long at the latest reading, clipped the way the detector clips it. Never
             * extrapolated between readings: the phone cannot know the senior stayed still since.
             */
            val stillSeconds: Long,
            /** When that reading was taken, epoch millis. */
            val readingAt: Long,
            /** The count is live from the service, not the reading's figure. */
            val live: Boolean = false,
            /** The usual (median) stillness for this part of the day. */
            val usualSeconds: Double,
            /** Stillness at which this part of the day's gate is crossed. */
            val limitSeconds: Double,
            /** About when the app would ask if nothing changes; null if not before the part of the day ends. */
            val askAt: Long?,
            /** The end of this part of the day, epoch millis. */
            val blockEnd: Long,
            /** The screen was on in the last 5 minutes: stillness does not count now. */
            val screenInUse: Boolean,
            /** A routine alert is already open, so the app has already asked. */
            val alreadyAsked: Boolean,
            /**
             * The declared nap, epoch millis start to end, when it falls before the ask time (or
             * before the part of the day ends). Stillness is not counted during it and starts
             * again from zero after it, so the card must say so or the time looks wrong.
             */
            val napAhead: Pair<Long, Long>? = null
        ) : State
    }

    data class Inputs(
        val now: Long,
        val reading: SensorData?,
        val wakeTime: String,
        val sleepTime: String,
        val hasNap: Boolean,
        val napTime: String?,
        val napDurationMinutes: Int?,
        val baseline: List<Baseline>,
        /** Gate in force for the current block, by trigger type; missing means 2.5. */
        val gates: Map<String, Double>,
        val alreadyAsked: Boolean,
        /**
         * The service's live last-movement time, or null when it is not running. When present
         * the count is live (now minus it) instead of the latest reading's figure, and the
         * look-ahead assumes stillness from that moment.
         */
        val liveLastMovementAt: Long? = null
    )

    /** The detector's clip: no more than the time since the block began, or since the nap ended. */
    fun clip(rawSeconds: Double, at: Long, i: Inputs): Double {
        val sinceBlock = SeedBaselineGenerator.secondsSinceBlockStart(at, i.wakeTime, i.sleepTime)
        val sinceNap = FuzzyRiskClassifier.secondsSinceNapEnd(at, i.napTime.takeIf { i.hasNap }, i.napDurationMinutes)
        val ceiling = if (sinceNap == null) sinceBlock else minOf(sinceBlock, sinceNap)
        return minOf(rawSeconds, ceiling.toDouble())
    }

    private fun blockAt(at: Long, i: Inputs) =
        SeedBaselineGenerator.resolveTimeBlock(at, i.wakeTime, i.sleepTime).name.lowercase()

    private fun inNap(at: Long, i: Inputs) = FuzzyRiskClassifier.isWithinNapWindow(
        FuzzyRiskClassifier.minuteOfDay(at), i.napTime.takeIf { i.hasNap }, i.napDurationMinutes
    )

    /** The declared nap that contains [t], as epoch millis start to end. */
    private fun napWindowAround(t: Long, i: Inputs): Pair<Long, Long>? {
        val napTime = i.napTime?.takeIf { i.hasNap } ?: return null
        val minutes = i.napDurationMinutes ?: return null
        val startMinute = SeedBaselineGenerator.parseToMinuteOfDay(napTime)
        val cal = java.util.Calendar.getInstance().apply { timeInMillis = t }
        val minuteOfT = cal.get(java.util.Calendar.HOUR_OF_DAY) * 60 + cal.get(java.util.Calendar.MINUTE)
        // How far into the nap t is, so the start lands on the right day even past midnight.
        val into = ((minuteOfT - startMinute) % 1440 + 1440) % 1440
        cal.add(java.util.Calendar.MINUTE, -into)
        cal.set(java.util.Calendar.SECOND, 0)
        cal.set(java.util.Calendar.MILLISECOND, 0)
        val start = cal.timeInMillis
        return start to start + minutes * 60_000L
    }

    fun build(i: Inputs): State {
        val block = blockAt(i.now, i)
        val window = SeniorRoutineModel.windows(i.wakeTime, i.sleepTime).firstOrNull { it.block == block }
            ?: return State.Hidden
        if (block == "night") return State.Night(window)
        if (inNap(i.now, i)) return State.Nap(window)

        val r = i.reading ?: return State.Hidden
        if (i.now - r.timestamp > STALE_MS || r.timestamp > i.now + 60_000) return State.Hidden
        fun row(feature: String) = i.baseline.firstOrNull { it.featureName == feature && it.timeBlock == block }
        val still = row("inactivity_duration") ?: return State.Hidden
        val idle = row("screen_idle_duration")
        val stillGate = i.gates["inactivity"] ?: MedianMadDetector.MODERATE_THRESHOLD
        val idleGate = i.gates["screen_idle"] ?: MedianMadDetector.MODERATE_THRESHOLD

        val blockEnd = i.now + (window.durationMinutes * 60L -
            SeedBaselineGenerator.secondsSinceBlockStart(i.now, i.wakeTime, i.sleepTime)) * 1000L

        // The figure the detector itself scored at that reading; it moves only with a new reading.
        // A movement or touch stamped a moment after this card's clock is "now", never a reason
        // to fall back to the last reading (that made the timer flick between 0 and 32 min).
        val live = i.liveLastMovementAt?.takeIf { it > 0 }?.let { minOf(it, i.now) }
        val stillNow = if (live != null) {
            clip((i.now - live) / 1000.0, i.now, i).toLong()
        } else {
            clip(r.inactivityDuration.toDouble(), r.timestamp, i).toLong()
        }

        // Step through the coming readings and ask the detector's own question at each.
        var askAt: Long? = null
        var napAhead: Pair<Long, Long>? = null
        var t = r.timestamp + CYCLE_MS
        while (t < blockEnd) {
            if (blockAt(t, i) != block) break
            if (inNap(t, i)) {
                if (napAhead == null) napAhead = napWindowAround(t, i)
            } else {
                val since = (t - r.timestamp) / 1000.0
                val rawIdle = r.screenIdleDuration + since
                val rest = FuzzyRiskClassifier.restExpectation(FuzzyRiskClassifier.minuteOfDay(t), i.wakeTime, i.sleepTime)
                val stillAsks = MedianMadDetector.decide(
                    "inactivity_duration",
                    clip(if (live != null) (t - live) / 1000.0 else r.inactivityDuration + since, t, i),
                    still.medianValue, still.madValue, rawIdle.toLong(), rest
                ) { stillGate }.verdict == Verdict.ASK
                val idleAsks = idle != null && MedianMadDetector.decide(
                    "screen_idle_duration", clip(rawIdle, t, i),
                    idle.medianValue, idle.madValue, rawIdle.toLong(), rest
                ) { idleGate }.verdict == Verdict.ASK
                if (stillAsks || idleAsks) {
                    askAt = t
                    break
                }
            }
            t += CYCLE_MS
        }

        return State.Live(
            window = window,
            stillSeconds = stillNow,
            readingAt = r.timestamp,
            live = live != null,
            usualSeconds = still.medianValue,
            limitSeconds = MedianMadDetector.limitSeconds("inactivity_duration", still.medianValue, still.madValue, stillGate),
            askAt = askAt,
            blockEnd = blockEnd,
            screenInUse = r.screenIdleDuration <= com.pup.seenior.detection.ScreenEngagement.WINDOW_SECONDS,
            alreadyAsked = i.alreadyAsked,
            napAhead = napAhead
        )
    }
}
