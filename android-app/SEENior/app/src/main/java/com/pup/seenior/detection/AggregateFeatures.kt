package com.pup.seenior.detection

import com.pup.seenior.baseline.SeedBaselineGenerator
import com.pup.seenior.database.entities.Baseline
import com.pup.seenior.database.entities.DailyAggregate
import com.pup.seenior.database.entities.SeniorOnboarding

/**
 * Layer 2 feature builder: turns one block-day into the six-number [DoubleArray] that
 * [IsolationForest] trains and scores on, and decides whether a block-day is trustworthy.
 *
 * It is the only class that knows what a `DailyAggregate` or `Baseline` row is;
 * [IsolationForest] and [IsolationTree] work on plain arrays so they can be unit tested.
 */
object AggregateFeatures {

    /** The order of every [DoubleArray] this object produces, kept in one place. */
    val FEATURE_NAMES = listOf(
        "movement_score",
        "inactivity_duration",
        "screen_idle_duration",
        "screen_unlock_count",
        "step_count",
        "is_charging"
    )

    /**
     * Builds the feature vector for [aggregate] from the baseline rows of the same senior and
     * time block. Takes the whole baseline set so filtering by block happens in one place.
     *
     * The first five numbers are signed Modified Z-Scores, `(value - median) / effectiveMad`,
     * not run through [MedianMad.deviationsScore] (which takes the absolute value), then
     * clipped to the worrying side: movement, unlocks and steps keep only z <= 0; inactivity
     * and screen idle keep only z >= 0. The sixth, `is_charging`, is 0.0/1.0.
     *
     * @throws IllegalArgumentException if a baseline row for one of the five features is
     *   missing for this senior and block; onboarding seeds all of them, so a gap is a bug.
     */
    fun vector(aggregate: DailyAggregate, allBaselines: List<Baseline>): DoubleArray {
        val byFeature = allBaselines
            .filter { it.seniorId == aggregate.seniorId && it.timeBlock == aggregate.timeBlock }
            .associateBy { it.featureName }

        fun signedZ(featureName: String, value: Double): Double {
            val baseline = byFeature[featureName]
                ?: throw IllegalArgumentException(
                    "No '$featureName' baseline for senior ${aggregate.seniorId}, " +
                        "block '${aggregate.timeBlock}'"
                )
            val floor = SeedBaselineGenerator.MIN_MAD_FLOOR.getValue(featureName)
            val effectiveMad = baseline.madValue.coerceAtLeast(floor)
            return (value - baseline.medianValue) / effectiveMad
        }

        // One-sided: only the worrying direction survives. More movement, steps or unlocks than
        // usual is a busy day (the market, a visitor), never the emergency; less stillness or
        // screen idle than usual is the same. Without this the forest flagged energetic
        // afternoons three nights running (z up to +26 on steps, 2026-10-10..12).
        return doubleArrayOf(
            minOf(signedZ("movement_score", aggregate.avgMovementScore), 0.0),
            maxOf(signedZ("inactivity_duration", aggregate.totalInactivityDuration.toDouble()), 0.0),
            maxOf(signedZ("screen_idle_duration", aggregate.avgScreenIdleDuration.toDouble()), 0.0),
            minOf(signedZ("screen_unlock_count", aggregate.totalScreenUnlocks.toDouble()), 0.0),
            minOf(signedZ("step_count", aggregate.totalSteps.toDouble()), 0.0),
            if (aggregate.isChargingMajority) 1.0 else 0.0
        )
    }

    /** Short keys for [encode], in [FEATURE_NAMES] order. */
    val ENCODED_KEYS = listOf("mov", "inact", "idle", "unlock", "steps", "chg")

    /**
     * Writes a [vector] result as `mov=-2.81;inact=3.40;idle=0.00;unlock=-1.20;steps=-2.44;chg=0`
     * for `Daily_Aggregates.isolation_forest_features`. Two decimals, `Locale.US` so a Filipino
     * locale cannot turn the point into a comma.
     */
    fun encode(vector: DoubleArray, estimated: Boolean = false): String {
        require(vector.size == ENCODED_KEYS.size) { "Expected ${ENCODED_KEYS.size} features, got ${vector.size}" }
        val body = ENCODED_KEYS.indices.joinToString(";") { i ->
            val v = vector[i]
            ENCODED_KEYS[i] + "=" + if (i == ENCODED_KEYS.lastIndex) v.toInt().toString()
            else String.format(java.util.Locale.US, "%.2f", v)
        }
        // `est=1` marks features worked out afterwards ([IsolationForestFeatureBackfill]), not
        // the ones the forest was given that night.
        return if (estimated) "$body;$ESTIMATED_KEY=1" else body
    }

    private const val ESTIMATED_KEY = "est"

    /**
     * Reads [encode]'s string back, keyed by short name, or null if it is missing or malformed.
     * The `est` marker, if present, is not in the map; read it with [isEstimated].
     */
    fun decode(encoded: String?): Map<String, Double>? {
        if (encoded.isNullOrBlank()) return null
        val pairs = encoded.split(";").map { it.split("=", limit = 2) }
        if (pairs.any { it.size != 2 }) return null
        val map = pairs.associate { (k, v) -> k to (v.toDoubleOrNull() ?: return null) } - ESTIMATED_KEY
        return map.takeIf { it.keys == ENCODED_KEYS.toSet() }
    }

    /** Whether [encoded] was recalculated afterwards rather than saved when the block was scored. */
    fun isEstimated(encoded: String?): Boolean =
        encoded?.split(";")?.any { it == "$ESTIMATED_KEY=1" } == true

    /**
     * Whether [aggregate] was summarised from enough raw readings to trust. Thin block-days are
     * excluded from training and scoring, since once `Sensor_Data` is purged a thin summary
     * looks like a full one, and a near-empty day would teach the model that empty is normal.
     *
     * @param expectedSampleCount how many 5-minute samples a full block should hold. It comes
     *   from the senior's own schedule ([SeedBaselineGenerator.computeTimeBlocks]), since a
     *   night can be five or eleven hours.
     * @param minimumFraction defaults to 0.8.
     */
    fun isUsable(
        aggregate: DailyAggregate,
        expectedSampleCount: Int,
        minimumFraction: Double = 0.8
    ): Boolean {
        // Null means the row predates the sample_count column: unknown, so not trusted.
        val count = aggregate.sampleCount ?: return false
        return count >= expectedSampleCount * minimumFraction
    }

    /**
     * The same judgement as above, but working out the expected count from [onboarding]. Both
     * detection layers call this, so a block Layer 2 refuses is not folded into the Layer 1
     * baseline either. (Frozen-phone nights with as few as 10 of 60 readings once inflated the
     * night inactivity median by 62%.)
     *
     * @return false if the block matches none of this senior's windows.
     */
    fun isUsable(aggregate: DailyAggregate, onboarding: SeniorOnboarding): Boolean {
        val expected = expectedSampleCount(onboarding, aggregate.timeBlock) ?: return false
        return isUsable(aggregate, expected)
    }

    /**
     * How many 5-minute readings a full block of this name should hold for this senior,
     * derived from their own declared hours by [SeedBaselineGenerator.computeTimeBlocks].
     */
    fun expectedSampleCount(onboarding: SeniorOnboarding, timeBlock: String): Int? =
        SeedBaselineGenerator.computeTimeBlocks(onboarding.wakeTime, onboarding.sleepTime)
            .firstOrNull { it.block.name.lowercase() == timeBlock }
            ?.let { it.durationMinutes / POLL_INTERVAL_MINUTES }

    /** The spec §4's sampling cadence, used to turn a block's length into an expected row count. */
    private const val POLL_INTERVAL_MINUTES = 5
}
