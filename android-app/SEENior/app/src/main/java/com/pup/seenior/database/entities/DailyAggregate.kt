package com.pup.seenior.database.entities

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "Daily_Aggregates",
    foreignKeys = [
        ForeignKey(
            entity = Senior::class,
            parentColumns = ["senior_id"],
            childColumns = ["senior_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("senior_id"), Index("date")]
)
data class DailyAggregate(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "aggregate_id") val aggregateId: Int = 0,
    @ColumnInfo(name = "senior_id") val seniorId: Int,
    /** ISO date string "YYYY-MM-DD" */
    @ColumnInfo(name = "date") val date: String,
    /** "morning", "afternoon", "evening", or "night" */
    @ColumnInfo(name = "time_block") val timeBlock: String,
    @ColumnInfo(name = "avg_movement_score") val avgMovementScore: Double,
    @ColumnInfo(name = "total_inactivity_duration") val totalInactivityDuration: Long,
    /** Longest screen-idle stretch in the block, in seconds. Named `avg_` for historical
     *  reasons (it once held an average); renaming needs a table rebuild on API 26. */
    @ColumnInfo(name = "avg_screen_idle_duration") val avgScreenIdleDuration: Long,
    @ColumnInfo(name = "total_screen_unlocks") val totalScreenUnlocks: Int,
    @ColumnInfo(name = "total_steps") val totalSteps: Int,
    /** True if the device was charging for a majority of readings in this block */
    @ColumnInfo(name = "is_charging_majority") val isChargingMajority: Boolean,
    /**
     * How many `Sensor_Data` rows this block was summarised from. The raw rows are purged the
     * same night, so without this a summary of four readings looks like one of fifty-two.
     *
     * It matters for Layer 2: Isolation Forest learns "normal" from what it is given, so
     * near-empty blocks would teach it that near-empty is ordinary. Used to exclude thin blocks
     * from training, never as a feature. Expected at 5-minute sampling for wake 10:00 / sleep
     * 23:00: ~52 per waking block, ~132 for the night. Null means unknown (older rows) and must
     * not be trusted.
     */
    @ColumnInfo(name = "sample_count") val sampleCount: Int? = null,
    /** Isolation Forest path-length anomaly score — set after the daily IF run, null until then */
    @ColumnInfo(name = "isolation_forest_score") val isolationForestScore: Double? = null,
    @ColumnInfo(name = "created_at") val createdAt: Long = System.currentTimeMillis(),
    /**
     * Minute of the day (0-1439, local time) at which the senior first showed sustained activity
     * inside this block, or null when they did not (or the row predates the column). Taken at
     * roll-up time, the only moment the raw readings still exist. Used for the family card's
     * "usually first active about ..." line; detection never reads it.
     */
    @ColumnInfo(name = "first_active_minute") val firstActiveMinute: Int? = null,
    /** Same, for the last sustained activity inside the block. */
    @ColumnInfo(name = "last_active_minute") val lastActiveMinute: Int? = null,
    /**
     * The six numbers the Isolation Forest scored this block on, in [AggregateFeatures.encode]'s
     * `mov=..;inact=..;idle=..;unlock=..;steps=..;chg=..` form, written with the score so the cloud
     * can show what the forest saw (local migration 17->18). Null for blocks scored before it.
     */
    @ColumnInfo(name = "isolation_forest_features") val isolationForestFeatures: String? = null
)
