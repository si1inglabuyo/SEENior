package com.pup.seenior.detection

import com.pup.seenior.database.entities.Baseline
import com.pup.seenior.database.entities.BaselineHistory
import com.pup.seenior.database.entities.DailyAggregate
import java.time.Instant
import java.time.ZoneId

/**
 * Works out the six Isolation Forest features for block-days scored before the phone kept them
 * (before local v18), so the whole Layer 2 dataset can be shown, not only the days since.
 *
 * Every scored block-day was also a training row: the same [AggregateFeatures.isUsable] filter
 * picks both, and every usable row is scored. So the scored rows with their features are the
 * dataset the forest learned from.
 *
 * The features are z-scores against the baseline, which moves every night, so today's baseline
 * would give the wrong numbers. Instead each block is measured against the `Baseline_History`
 * copy for the night it was scored (the nightly job saves that copy just before it scores), the
 * latest copy on or before the day the block was rolled up. Results are marked `est=1`: close to
 * what the forest saw, not proven identical. Where the history copy was itself an estimate, or no
 * copy is old enough and the earliest one is used instead, they are further off.
 */
object IsolationForestFeatureBackfill {

    /**
     * Returns `aggregateId to encoded features` for every row that has a score but no features.
     * Pure, so it can be unit tested; the caller writes the result. Rows that cannot be worked
     * out (no history for that block at all) are left out and stay null.
     */
    fun compute(
        aggregates: List<DailyAggregate>,
        history: List<BaselineHistory>,
        zone: ZoneId = ZoneId.systemDefault()
    ): List<Pair<Int, String>> {
        if (history.isEmpty()) return emptyList()
        val historyByDate = history.groupBy { it.date }.toSortedMap()

        return aggregates
            .filter { it.isolationForestScore != null && it.isolationForestFeatures == null }
            .mapNotNull { aggregate ->
                val scoredOn = Instant.ofEpochMilli(aggregate.createdAt).atZone(zone).toLocalDate().toString()
                val copy = historyByDate.headMap(scoredOn + "\u0000").values.lastOrNull()
                    ?: historyByDate.values.first()
                val baselines = copy.map { it.toBaseline() }
                try {
                    aggregate.aggregateId to
                        AggregateFeatures.encode(AggregateFeatures.vector(aggregate, baselines), estimated = true)
                } catch (_: IllegalArgumentException) {
                    // That night's copy lacks a cell for this block: leave it null, not guessed.
                    null
                }
            }
    }

    private fun BaselineHistory.toBaseline() = Baseline(
        seniorId = seniorId,
        featureName = featureName,
        timeBlock = timeBlock,
        medianValue = medianValue,
        madValue = madValue,
        sampleCount = sampleCount,
        isSeed = isSeed
    )
}
