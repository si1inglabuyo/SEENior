package com.pup.seenior.detection

import com.pup.seenior.alerts.AlertEscalator
import com.pup.seenior.baseline.SeedBaselineGenerator
import com.pup.seenior.database.dao.AlertDao
import com.pup.seenior.database.dao.BaselineDao
import com.pup.seenior.database.entities.Alert
import com.pup.seenior.database.entities.SensorData
import com.pup.seenior.database.entities.SeniorOnboarding
import java.util.UUID

object MedianMadDetector {

    /** Layer 1 trigger gate. Public so the family card can show the same limit. */
    const val MODERATE_THRESHOLD = 2.5

    /** Severity order, so [evaluate] can upgrade an open alert but never quietly downgrade one. */
    private val RISK_ORDER = listOf("low", "medium", "high")

    /**
     * How long one logged low-risk note stands in for repeats of the same quiet anomaly. A
     * senior lying still re-crosses the threshold every poll, which would write ~100 rows a
     * night. Longer than [com.pup.seenior.alerts.AlertEscalator.dedupeSecondsFor], since nobody
     * is waiting on these.
     */
    private const val LOGGED_DEDUPE_SECONDS = 3600L

    /** The status that keeps a low-risk alert out of every query that drives the response chain. */
    private const val STATUS_LOGGED = "logged"

    private val FEATURE_TO_TRIGGER = mapOf(
        "inactivity_duration" to "inactivity",
        "movement_score" to "movement",
        "screen_idle_duration" to "screen_idle"
    )

    /**
     * The routine signals that share one open alert. A quiet spell usually trips stillness and
     * the untouched phone together; before 2026-11-30 each opened its own alert, so the senior
     * was asked twice and the family and barangay saw two incidents. Falls, SOS and the
     * Isolation Forest flag stay separate.
     */
    val ROUTINE_TRIGGERS: List<String> = FEATURE_TO_TRIGGER.values.toList()

    /** Timeline step written when another routine signal joins an open alert. */
    const val STEP_SIGNAL_JOINED = "signal_joined"

    /** Which side of the median is the side worth acting on. See [FEATURE_CONCERN]. */
    private enum class Concern { ABOVE_MEDIAN, BELOW_MEDIAN }

    /**
     * The direction of deviation that means something may be wrong, per feature.
     *
     * The z-score has no sign, so a senior moving more than usual scores as high as one who
     * stopped. Only the second is a reason to ask. This matters because the seed baseline's
     * `madValue = median * 0.4` puts a reading of zero exactly on [MODERATE_THRESHOLD], so a
     * senior holding her phone used to be told she hadn't moved. The score itself is stored
     * unchanged; this only decides which half is worth acting on.
     */
    private val FEATURE_CONCERN = mapOf(
        // Unusually still, and unusually disengaged from the phone.
        "inactivity_duration" to Concern.ABOVE_MEDIAN,
        "screen_idle_duration" to Concern.ABOVE_MEDIAN,
        // Unusually little movement. Agitation is not what this system is watching for.
        "movement_score" to Concern.BELOW_MEDIAN,
    )

    /**
     * Features whose readings are running counters ("seconds since X"). They climb straight
     * across a time-block boundary and across the end of a declared nap while the baseline
     * changes, so readings are clipped. See [SeedBaselineGenerator.secondsSinceBlockStart] and
     * [FuzzyRiskClassifier.secondsSinceNapEnd].
     */
    private val RUNNING_COUNTER_FEATURES = setOf("inactivity_duration", "screen_idle_duration")

    /**
     * What one reading produced. [created] are new alerts whose chain the caller must start.
     * [upgraded] are ids of open alerts re-classified as more serious: their chain is already
     * running, but the caller must push the new level to the cloud (see
     * [com.pup.seenior.alerts.AlertEscalator.syncSeverity]). Low-risk anomalies appear in neither.
     */
    /** The reading behind a score, the usual it was compared with and the spread it was divided by. */
    private data class Figures(val reading: Double, val usual: Double, val spread: Double)

    data class Findings(val created: List<Alert>, val upgraded: List<Int>)

    /** Runs Layer 1 and Layer 3 over one reading. See [Findings] for what the caller owes each part. */
    suspend fun evaluate(
        seniorId: Int,
        sensorData: SensorData,
        onboarding: SeniorOnboarding,
        baselineDao: BaselineDao,
        alertDao: AlertDao,
        /**
         * Seconds of the current time block already elapsed, used to clip
         * [RUNNING_COUNTER_FEATURES]. [AnomalySimulator] passes null so an injected reading
         * isn't clipped.
         */
        blockElapsedSeconds: Long? = SeedBaselineGenerator.secondsSinceBlockStart(
            sensorData.timestamp, onboarding.wakeTime, onboarding.sleepTime
        )
    ): Findings {
        val minuteOfDay = FuzzyRiskClassifier.minuteOfDay(sensorData.timestamp)

        // The senior declared a nap here, so stillness is expected. Layer 0 and SOS don't come
        // through this function and are unaffected.
        if (FuzzyRiskClassifier.isWithinNapWindow(
                minuteOfDay,
                onboarding.napTime.takeIf { onboarding.hasNap },
                onboarding.napDurationMinutes
            )
        ) {
            return Findings(emptyList(), emptyList())
        }

        val restExpectation =
            FuzzyRiskClassifier.restExpectation(minuteOfDay, onboarding.wakeTime, onboarding.sleepTime)

        /*
         * How much of a running counter this reading may be scored on: the part of the streak
         * in this block and after the declared nap. Whichever excuses more applies, so it is a
         * min. Null (the simulator) means no clipping.
         */
        val clipCeilingSeconds = blockElapsedSeconds?.let { elapsed ->
            val sinceNapEnd = FuzzyRiskClassifier.secondsSinceNapEnd(
                sensorData.timestamp,
                onboarding.napTime.takeIf { onboarding.hasNap },
                onboarding.napDurationMinutes
            )
            if (sinceNapEnd == null) elapsed else minOf(elapsed, sinceNapEnd)
        }

        val created = mutableListOf<Alert>()
        val upgraded = mutableListOf<Int>()
        val readings = mapOf(
            "inactivity_duration" to sensorData.inactivityDuration.toDouble(),
            "movement_score" to sensorData.movementScore,
            "screen_idle_duration" to sensorData.screenIdleDuration.toDouble()
        ).mapValues { (featureName, value) ->
            // A streak from an earlier block or the nap isn't evidence about this one. Only
            // running counters are clipped.
            if (clipCeilingSeconds != null && featureName in RUNNING_COUNTER_FEATURES) {
                minOf(value, clipCeilingSeconds.toDouble())
            } else {
                value
            }
        }

        for ((featureName, currentValue) in readings) {
            val baseline = baselineDao.getBaselineByFeatureAndTimeBlock(seniorId, featureName, sensorData.timeBlock)
                ?: continue

            val triggerType = FEATURE_TO_TRIGGER.getValue(featureName)
            val madFloor = SeedBaselineGenerator.MIN_MAD_FLOOR[featureName] ?: 1.0

            // The whole per-signal decision, shared with the senior's "when the app asks" screens
            // so they can never disagree with the detector. The tolerance lookup runs only once
            // the reading clears 2.5, so ordinary polls skip it.
            val decision = decide(
                featureName, currentValue, baseline.medianValue, baseline.madValue,
                sensorData.screenIdleDuration, restExpectation
            ) {
                val since = FalseAlarmTolerance.windowStart(sensorData.timestamp)
                FalseAlarmTolerance.thresholdFor(
                    alertDao.getToleratedDeviationScores(seniorId, triggerType, sensorData.timeBlock, since),
                    alertDao.getConfirmedAlertCount(seniorId, triggerType, sensorData.timeBlock, since)
                )
            }
            val zScore = decision.zScore

            // What the alert details will say: the reading, the usual and how much the usual
            // varies (the same effective MAD the score was divided by). Stored, never read back.
            val figures = Figures(currentValue, baseline.medianValue, baseline.madValue.coerceAtLeast(madFloor))

            when (decision.verdict) {
                Verdict.SAFE_SIDE, Verdict.BELOW_GATE -> continue
                Verdict.BELOW_RAISED_GATE, Verdict.SCREEN_IN_USE, Verdict.LOW_RISK -> {
                    recordLowRisk(seniorId, triggerType, sensorData, zScore, alertDao, figures)
                    continue
                }
                Verdict.ASK -> Unit
            }
            val risk = decision.risk!!

            val active = alertDao.getActiveRoutineAlert(seniorId, ROUTINE_TRIGGERS)
            if (active != null) {
                val raises = RISK_ORDER.indexOf(risk.stored) > RISK_ORDER.indexOf(active.riskLevel)
                if (active.triggerType == triggerType) {
                    // Upgrade only: medium can become high, but an open alert is never talked down.
                    if (raises) {
                        alertDao.updateSeverity(active.alertId, risk.stored, zScore)
                        alertDao.updateReading(active.alertId, figures.reading, figures.usual, figures.spread)
                        if (!decision.gate.isNaN()) alertDao.updateGate(active.alertId, decision.gate)
                        // Reported so the cloud copy can be corrected.
                        upgraded += active.alertId
                    }
                } else {
                    // Another signal of the same quiet spell joins the open alert. It may raise
                    // the level, but the alert keeps its own type, score and figures, which
                    // describe the signal that opened it. The join is written once per signal.
                    if (raises) {
                        alertDao.updateRiskLevel(active.alertId, risk.stored)
                        upgraded += active.alertId
                    }
                    if (!hasJoined(active.escalationSteps, triggerType)) {
                        // Re-read under the escalation lock, so a family or barangay step written
                        // at the same moment is never overwritten by this older copy.
                        AlertEscalator.appendStepLocked(
                            alertDao, active.alertId, STEP_SIGNAL_JOINED, sensorData.timestamp,
                            mapOf("trigger" to triggerType, "risk" to risk.stored)
                        ) { hasJoined(it, triggerType) }
                    }
                }
                continue
            }

            val alert = Alert(
                seniorId = seniorId,
                syncId = UUID.randomUUID().toString(),
                triggerType = triggerType,
                riskLevel = risk.stored,
                timeBlock = sensorData.timeBlock,
                deviationScore = zScore,
                readingValue = figures.reading,
                usualValue = figures.usual,
                usualSpread = figures.spread,
                // The gate this reading had to clear, sent to the cloud with the score.
                gateValue = decision.gate.takeIf { !it.isNaN() },
                stillSeconds = readings["inactivity_duration"]?.toLong(),
                idleSeconds = readings["screen_idle_duration"]?.toLong()
            )
            created += alert.copy(alertId = alertDao.insert(alert).toInt())
        }

        return Findings(created, upgraded)
    }

    /**
     * Records a low-risk anomaly and tells nobody. The row is kept so the record shows what
     * the system saw and chose not to act on. Its [STATUS_LOGGED] status keeps it out of
     * [AlertDao.getUnacknowledgedAlerts] (no prompt) and [AlertDao.getActiveAlert].
     */
    private suspend fun recordLowRisk(
        seniorId: Int,
        triggerType: String,
        sensorData: SensorData,
        zScore: Double,
        alertDao: AlertDao,
        figures: Figures
    ) {
        val notBefore = sensorData.timestamp - LOGGED_DEDUPE_SECONDS * 1000
        val existing = alertDao.getRecentLoggedAlert(seniorId, triggerType, notBefore)
        if (existing != null) {
            // Keep the worst reading of the hour, not the newest.
            if (zScore > (existing.deviationScore ?: 0.0)) {
                alertDao.updateSeverity(existing.alertId, FuzzyRiskClassifier.Risk.LOW.stored, zScore)
                alertDao.updateReading(existing.alertId, figures.reading, figures.usual, figures.spread)
            }
            return
        }

        alertDao.insert(
            Alert(
                seniorId = seniorId,
                syncId = UUID.randomUUID().toString(),
                triggerType = triggerType,
                riskLevel = FuzzyRiskClassifier.Risk.LOW.stored,
                timeBlock = sensorData.timeBlock,
                deviationScore = zScore,
                readingValue = figures.reading,
                usualValue = figures.usual,
                usualSpread = figures.spread,
                status = STATUS_LOGGED
            )
        )
    }

    /** What [decide] concluded about one signal, in the order the checks run. */
    enum class Verdict {
        /** Deviates the harmless way (more movement, less stillness): never an anomaly. */
        SAFE_SIDE,
        /** Under the 2.5 gate: an ordinary reading. */
        BELOW_GATE,
        /** Over 2.5 but under this block's gate, raised after recent false alarms. Logged only. */
        BELOW_RAISED_GATE,
        /** A stillness signal while the screen was on in the last 5 minutes. Logged only. */
        SCREEN_IN_USE,
        /** Layer 3 judged it not worth asking about at this hour. Logged only. */
        LOW_RISK,
        /** Medium or High: the senior is asked. */
        ASK
    }

    /** [risk] is set only from Layer 3 on; [gate] is NaN when the reading never reached it. */
    data class Decision(val verdict: Verdict, val zScore: Double, val gate: Double, val risk: FuzzyRiskClassifier.Risk?)

    /**
     * Layer 1 and Layer 3 for one signal, with no database: safe side, z-score, 2.5 gate, the
     * block's tolerance gate, the screen excuse, then the fuzzy risk. [evaluate] uses it for
     * every reading, and the senior's "when the app asks" screens use it to find the limit, so
     * the two can never disagree. [gate] is called only once the reading clears 2.5.
     */
    inline fun decide(
        featureName: String,
        value: Double,
        median: Double,
        mad: Double,
        screenIdleSeconds: Long,
        restExpectation: Double,
        gate: () -> Double
    ): Decision {
        // Deviating the safe way is not an anomaly (see FEATURE_CONCERN). Checked before
        // scoring so such a reading never reaches Layer 3 or the log.
        if (!deviatesTowardConcern(featureName, value, median)) {
            return Decision(Verdict.SAFE_SIDE, 0.0, Double.NaN, null)
        }
        val madFloor = SeedBaselineGenerator.MIN_MAD_FLOOR[featureName] ?: 1.0
        val z = MedianMad.deviationsScore(value, median, mad, madFloor)
        if (z < MODERATE_THRESHOLD) return Decision(Verdict.BELOW_GATE, z, Double.NaN, null)

        // This block may have earned slack from two or more recent false alarms (see
        // [FalseAlarmTolerance]). The stored score and Layer 3 are unchanged.
        val threshold = gate()
        if (z < threshold) return Decision(Verdict.BELOW_RAISED_GATE, z, threshold, null)

        // The screen was on within the last few minutes, so a still phone is not a still
        // person (see [ScreenEngagement]). After the score and the gate, so the stored score is
        // the real one.
        if (ScreenEngagement.excuses(featureName, screenIdleSeconds)) {
            return Decision(Verdict.SCREEN_IN_USE, z, threshold, null)
        }

        // Layer 3: the classifier decides what the z-score is worth at this hour.
        val risk = FuzzyRiskClassifier.classify(
            FuzzyRiskClassifier.Inputs(deviationScore = z, restExpectation = restExpectation)
        )
        return if (risk == FuzzyRiskClassifier.Risk.LOW) Decision(Verdict.LOW_RISK, z, threshold, risk)
        else Decision(Verdict.ASK, z, threshold, risk)
    }

    /** True when [value] sits on the side of [median] worth acting on for [featureName]. */
    fun deviatesTowardConcern(featureName: String, value: Double, median: Double): Boolean =
        when (FEATURE_CONCERN.getValue(featureName)) {
            Concern.ABOVE_MEDIAN -> value > median
            Concern.BELOW_MEDIAN -> value < median
        }

    /**
     * The smallest reading of a seconds signal (inactivity or screen idle) that clears [gate]:
     * median + gate / 0.6745 x max(MAD, floor). What the senior's screens show as "the app asks
     * after"; the fuzzy step near waking and bedtime can still keep it quiet.
     */
    fun limitSeconds(featureName: String, median: Double, mad: Double, gate: Double = MODERATE_THRESHOLD): Double {
        val madFloor = SeedBaselineGenerator.MIN_MAD_FLOOR[featureName] ?: 1.0
        return median + gate / MedianMad.MODIFIED_Z_SCALE * mad.coerceAtLeast(madFloor)
    }

    /** Whether [triggerType] has already joined the alert whose timeline is [steps]. */
    internal fun hasJoined(steps: String, triggerType: String): Boolean = try {
        val arr = org.json.JSONArray(steps)
        (0 until arr.length()).any {
            val step = arr.optJSONObject(it)
            step?.optString("step") == STEP_SIGNAL_JOINED && step.optString("trigger") == triggerType
        }
    } catch (e: Exception) {
        false
    }
}
