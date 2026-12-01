package com.pup.seenior.network

import com.pup.seenior.database.entities.DailyAggregate
import com.pup.seenior.database.entities.MlModelMetadata
import com.pup.seenior.database.entities.SeniorOnboarding
import com.pup.seenior.detection.AggregateFeatures
import com.pup.seenior.detection.IsolationForestDetector
import com.pup.seenior.network.dto.TrainingRunDto
import java.time.Instant
import java.time.ZoneId

/**
 * Turns the phone's saved training runs into what the cloud keeps (`ml_training_runs`, migration
 * 0036): the seed, the number of training rows, and the model version.
 *
 * The phone does not store the row count with a run, so it is worked out again from the
 * daily summaries, using the same rule the detector applies at the time: the newest usable
 * block-days from the 14 days ending on the night of the run, at most 56. The replay recomputes
 * the same thing, so a count that is off by a row or two shows up there.
 *
 * A run with fewer than [IsolationForestDetector.MIN_TRAINING_ROWS] usable rows in its window is
 * left out, because such a forest could never have been trained. Pure: no database, no Android.
 */
object TrainingRunPayload {

    /** How far back the detector's training window reaches, in days (mirrors IsolationForestDetector). */
    private const val WINDOW_DAYS = 14

    /** The most rows a forest is trained on: 14 days times 4 parts of the day. */
    const val MAX_TRAINING_ROWS = 56

    private val MANILA: ZoneId = ZoneId.of("Asia/Manila")

    fun build(
        runs: List<MlModelMetadata>,
        aggregates: List<DailyAggregate>,
        onboarding: SeniorOnboarding
    ): List<TrainingRunDto> {
        val usable = aggregates.filter { AggregateFeatures.isUsable(it, onboarding) }
        return runs
            .filter { it.modelType == IsolationForestDetector.MODEL_TYPE }
            .sortedBy { it.trainedAt }
            .mapNotNull { run ->
                val night = Instant.ofEpochMilli(run.trainedAt).atZone(MANILA).toLocalDate()
                val earliest = night.minusDays(WINDOW_DAYS - 1L).toString()
                val latest = night.toString()
                val rows = usable
                    .filter { it.date >= earliest && it.date <= latest }
                    .sortedByDescending { it.date }
                    .take(MAX_TRAINING_ROWS)
                    .size
                if (rows < IsolationForestDetector.MIN_TRAINING_ROWS) {
                    null
                } else {
                    TrainingRunDto(
                        seed = run.trainedAt,
                        trainingRows = rows,
                        modelVersion = run.modelVersion
                    )
                }
            }
    }
}
