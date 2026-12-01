package com.pup.seenior.detection

import com.pup.seenior.database.entities.Baseline
import com.pup.seenior.database.entities.BaselineHistory
import com.pup.seenior.database.entities.DailyAggregate
import java.util.Locale
import kotlin.math.abs

/**
 * What the Isolation Forest judged when it raised an `ml_flag` alert, written onto the alert
 * (`Alerts.ml_evidence`) and sent to the cloud with it (`alerts.ml_evidence` /
 * `alert_outcomes.ml_evidence`, migration 0032), so the database shows why the forest flagged.
 *
 * `score=0.6712;thr=0.64;rows=23;move=1.20;still=2.31;idle=0;unlock=0.50;steps=1.80;charging=0`
 *
 * - `score`: the forest's anomaly score for the flagged block (0-1); `thr` the flag threshold.
 * - `rows`: how many usable block-days the forest was trained on that night.
 * - The five signal figures are the forest's own one-sided z-features ([AggregateFeatures.vector]):
 *   how many MADs the block was on the *worrying* side of the senior's usual. `move`, `unlock`
 *   and `steps` mean *below* usual; `still` and `idle` mean *above* usual. 0 means "not worse
 *   than usual". Stored as positive numbers so the cloud's numbers-only pattern holds.
 * - `charging`: 1 when the phone was charging for most of the block.
 * - `est=1` (old alerts only): worked out afterwards by [reconstruct]. The score is the one the
 *   phone stored that night; the five figures are recomputed against the fingerprint saved for
 *   that day (or today's, if none), so they are close to, not exactly, what the forest saw.
 *
 * Summary figures for one block, never readings: `Sensor_Data` and `Daily_Aggregates` still
 * stay on the phone. A record, not a rule: nothing in detection or escalation reads it.
 */
object MlEvidence {

    private val SIGNAL_KEYS = listOf("move", "still", "idle", "unlock", "steps")

    fun encode(score: Double, features: DoubleArray, trainingRows: Int?, estimate: Boolean = false): String {
        val parts = mutableListOf("score=${fmt(score, 4)}", "thr=${fmt(IsolationForestDetector.THRESHOLD, 2)}")
        if (trainingRows != null) parts += "rows=$trainingRows"
        SIGNAL_KEYS.forEachIndexed { i, key -> parts += "$key=${fmt(abs(features[i]), 2)}" }
        parts += "charging=${if (features[5] >= 0.5) 1 else 0}"
        if (estimate) parts += "est=1"
        return parts.joinToString(";")
    }

    /**
     * Rebuilds the evidence for an `ml_flag` alert raised before this column existed.
     * [aggregate] is the block the forest scored (it must carry its stored score);
     * [historyForDay] the fingerprint saved on that day, if any; [currentBaselines] the fallback.
     * Returns null when the block has no stored score.
     */
    fun reconstruct(
        aggregate: DailyAggregate,
        historyForDay: List<BaselineHistory>,
        currentBaselines: List<Baseline>
    ): String? {
        val score = aggregate.isolationForestScore ?: return null
        val fromHistory = historyForDay
            .filter { it.timeBlock == aggregate.timeBlock }
            .map {
                Baseline(
                    seniorId = it.seniorId,
                    featureName = it.featureName,
                    timeBlock = it.timeBlock,
                    medianValue = it.medianValue,
                    madValue = it.madValue,
                    sampleCount = it.sampleCount,
                    isSeed = it.isSeed
                )
            }
        val baselines = if (fromHistory.size >= SIGNAL_KEYS.size) fromHistory else currentBaselines
        val features = try {
            AggregateFeatures.vector(aggregate, baselines)
        } catch (e: IllegalArgumentException) {
            return null
        }
        return encode(score, features, trainingRows = null, estimate = true)
    }

    private fun fmt(value: Double, decimals: Int): String =
        String.format(Locale.US, "%.${decimals}f", value)
}
