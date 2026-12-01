package com.pup.seenior.detection

import com.pup.seenior.baseline.SeedBaselineGenerator
import com.pup.seenior.database.SeniorAppDatabase
import com.pup.seenior.database.entities.SensorData
import java.util.Calendar

/**
 * Demo-only: plays one routine scenario from the panel's scenario table against this phone's
 * live baseline, through the same [MedianMadDetector.decide] the sensor service uses, and keeps
 * every step so the Demo page can show the working (block, clip, median, MAD, z, the false-alarm
 * gate, the screen excuse, the fuzzy risk).
 *
 * [check] writes nothing. [raise] hands the same reading to [MedianMadDetector.evaluate], which
 * writes the alert (or the logged note) exactly as a real reading would.
 */
object ScenarioCheck {

    /** A scenario: the clock time, how long the phone has been still, how long since the screen was on. */
    data class Input(
        val minuteOfDay: Int,
        val stillMinutes: Int,
        val screenLastOnMinutesAgo: Int
    )

    /** One signal's working. Minutes are whole-reading figures, before the 5-minute poll rounds them up. */
    data class SignalReport(
        val featureName: String,
        val rawMinutes: Double,
        /** What the detector actually scores: the raw counter clipped to the block and the nap. */
        val scoredMinutes: Double,
        val medianMinutes: Double,
        val madMinutes: Double,
        /** max(MAD, floor): the figure the score divides by. */
        val effectiveMadMinutes: Double,
        val tolerance: FalseAlarmTolerance.Breakdown,
        val verdict: MedianMadDetector.Decision,
        /** Where this signal first asks the senior at this hour, with the gate in force; null if it never does. */
        val asksFromMinutes: Double?,
        /** The same with the plain 2.5 gate, so a raised gate can be shown next to it. */
        val asksFromBaseGateMinutes: Double?,
        val highFromMinutes: Double?
    )

    data class Report(
        val timeBlock: String,
        val blockElapsedMinutes: Double,
        val napSuppressed: Boolean,
        val restExpectation: Double,
        val signals: List<SignalReport>,
        val fall: FallTolerance.Result
    )

    sealed interface Outcome {
        data class Checked(val report: Report) : Outcome
        data object NoSenior : Outcome
        data object NoBaseline : Outcome
    }

    private val FEATURES = listOf(
        "inactivity_duration" to "inactivity",
        "screen_idle_duration" to "screen_idle"
    )

    /** Today at [minuteOfDay] on the phone's clock. */
    fun timestampFor(minuteOfDay: Int, now: Long = System.currentTimeMillis()): Long =
        Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, minuteOfDay / 60)
            set(Calendar.MINUTE, minuteOfDay % 60)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    suspend fun check(db: SeniorAppDatabase, input: Input): Outcome {
        val senior = db.seniorDao().getOnboardedSenior() ?: return Outcome.NoSenior
        val onboarding = db.seniorOnboardingDao().getBySeniorId(senior.seniorId) ?: return Outcome.NoSenior
        val now = System.currentTimeMillis()
        val ts = timestampFor(input.minuteOfDay, now)
        val nap = onboarding.napTime.takeIf { onboarding.hasNap }

        val block = SeedBaselineGenerator.resolveTimeBlock(ts, onboarding.wakeTime, onboarding.sleepTime).name.lowercase()
        val elapsed = SeedBaselineGenerator.secondsSinceBlockStart(ts, onboarding.wakeTime, onboarding.sleepTime)
        val sinceNap = FuzzyRiskClassifier.secondsSinceNapEnd(ts, nap, onboarding.napDurationMinutes)
        val clip = if (sinceNap == null) elapsed else minOf(elapsed, sinceNap)
        val napSuppressed = FuzzyRiskClassifier.isWithinNapWindow(input.minuteOfDay, nap, onboarding.napDurationMinutes)
        val rest = FuzzyRiskClassifier.restExpectation(input.minuteOfDay, onboarding.wakeTime, onboarding.sleepTime)
        val screenSeconds = input.screenLastOnMinutesAgo * 60L

        val alertDao = db.alertDao()
        val since = FalseAlarmTolerance.windowStart(now)
        val signals = FEATURES.mapNotNull { (feature, trigger) ->
            val baseline = db.baselineDao().getBaselineByFeatureAndTimeBlock(senior.seniorId, feature, block)
                ?: return@mapNotNull null
            val tolerance = FalseAlarmTolerance.explain(
                alertDao.getToleratedDeviationScores(senior.seniorId, trigger, block, since),
                alertDao.getConfirmedAlertCount(senior.seniorId, trigger, block, since)
            )
            val raw = (if (feature == "inactivity_duration") input.stillMinutes * 60L else screenSeconds).toDouble()
            val scored = minOf(raw, clip.toDouble())
            // The screen excuse reads the same sample's screen idle, as the sensor service does.
            val verdict = MedianMadDetector.decide(
                feature, scored, baseline.medianValue, baseline.madValue, screenSeconds, rest
            ) { tolerance.gate }

            // Where this hour's limits sit, found by the same decide (screen not excused, no clip).
            fun firstRaise(gate: Double, high: Boolean): Double? {
                var s = baseline.medianValue.coerceAtLeast(0.0)
                val end = baseline.medianValue + 24 * 3600.0
                while (s <= end) {
                    val v = MedianMadDetector.decide(
                        feature, s, baseline.medianValue, baseline.madValue, Long.MAX_VALUE, rest
                    ) { gate }
                    if (v.verdict == MedianMadDetector.Verdict.ASK &&
                        (!high || v.risk == FuzzyRiskClassifier.Risk.HIGH)
                    ) return s / 60.0
                    s += 15.0
                }
                return null
            }

            val floor = SeedBaselineGenerator.MIN_MAD_FLOOR.getValue(feature)
            SignalReport(
                featureName = feature,
                rawMinutes = raw / 60.0,
                scoredMinutes = scored / 60.0,
                medianMinutes = baseline.medianValue / 60.0,
                madMinutes = baseline.madValue / 60.0,
                effectiveMadMinutes = maxOf(baseline.madValue, floor) / 60.0,
                tolerance = tolerance,
                verdict = verdict,
                asksFromMinutes = firstRaise(tolerance.gate, high = false),
                asksFromBaseGateMinutes = firstRaise(FalseAlarmTolerance.BASE_THRESHOLD, high = false),
                highFromMinutes = firstRaise(tolerance.gate, high = true)
            )
        }
        if (signals.isEmpty()) return Outcome.NoBaseline

        val fall = FallToleranceLoader.load(alertDao, senior.seniorId, FallDetector.Config(), now)
        return Outcome.Checked(
            Report(block, clip / 60.0, napSuppressed, rest, signals, fall)
        )
    }

    /**
     * Raises the scenario for real: the same reading goes to [MedianMadDetector.evaluate] at the
     * scenario's clock time, with the real clipping. Movement is held at its median so only the
     * two stillness signals can fire. Returns null when there is no senior.
     */
    suspend fun raise(db: SeniorAppDatabase, input: Input): MedianMadDetector.Findings? {
        val senior = db.seniorDao().getOnboardedSenior() ?: return null
        val onboarding = db.seniorOnboardingDao().getBySeniorId(senior.seniorId) ?: return null
        val ts = timestampFor(input.minuteOfDay)
        val block = SeedBaselineGenerator.resolveTimeBlock(ts, onboarding.wakeTime, onboarding.sleepTime).name.lowercase()
        if (FuzzyRiskClassifier.isWithinNapWindow(
                input.minuteOfDay, onboarding.napTime.takeIf { onboarding.hasNap }, onboarding.napDurationMinutes
            )
        ) return MedianMadDetector.Findings(emptyList(), emptyList())

        val movementMedian = db.baselineDao()
            .getBaselineByFeatureAndTimeBlock(senior.seniorId, "movement_score", block)?.medianValue ?: 0.0
        val reading = SensorData(
            seniorId = senior.seniorId,
            timestamp = ts,
            timeBlock = block,
            movementScore = movementMedian,
            inactivityDuration = input.stillMinutes * 60L,
            screenIdleDuration = input.screenLastOnMinutesAgo * 60L,
            screenUnlockCount = 0,
            isCharging = false,
            stepCount = 0
        )
        // The reading is never written to Sensor_Data, so the Routine Fingerprint is untouched.
        return MedianMadDetector.evaluate(senior.seniorId, reading, onboarding, db.baselineDao(), db.alertDao())
    }
}
