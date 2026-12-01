package com.pup.seenior.database.entities

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "Alerts",
    foreignKeys = [
        ForeignKey(
            entity = Senior::class,
            parentColumns = ["senior_id"],
            childColumns = ["senior_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("senior_id"), Index("status"), Index("triggered_at"), Index("sync_id")]
)
data class Alert(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "alert_id") val alertId: Int = 0,
    @ColumnInfo(name = "senior_id") val seniorId: Int,
    /** UUID for cloud sync. Anonymous, not the sequential alert_id, to avoid ID collisions and leaking alert volume. */
    @ColumnInfo(name = "sync_id") val syncId: String,
    /** What triggered this alert: "inactivity", "movement", "screen_idle", "charging", "sos", "ml_flag", "fall_pattern" */
    @ColumnInfo(name = "trigger_type") val triggerType: String,
    /** "low", "medium", or "high" — assigned by the Fuzzy Logic layer */
    @ColumnInfo(name = "risk_level") val riskLevel: String,
    /** "morning", "afternoon", "evening" or "night"; used for the wellness prompt's context message. */
    @ColumnInfo(name = "time_block") val timeBlock: String,
    /** Modified Z-Score from Median-MAD (Layer 1). Null for "ml_flag", which uses a path-length score instead. */
    @ColumnInfo(name = "deviation_score") val deviationScore: Double? = null,
    /**
     * Where the phone was when this alert fired, as a geohash cell. Captured only at alert
     * time, never continuously, and never stored as raw coordinates.
     *
     * Not anonymous: a precision-9 cell is ~5 m, finer than GPS error, and identifies a place.
     * It is held under RA 10173 section 12(c) (vital interests). The column keeps its
     * `location_cluster_id` name only because renaming it would need a migration on both
     * databases. Null if GPS was unavailable or not yet captured.
     */
    @ColumnInfo(name = "location_cluster_id") val locationClusterId: String? = null,
    /**
     * "pending", "logged", "self_cancelled", "acknowledged_family", "escalated_barangay",
     * "resolved", "false_positive" or "auto_cleared".
     *
     * "auto_cleared": a routine anomaly closed because the senior unlocked the phone before the
     * family was told. Never counted as a false alarm (it is outside the tolerance queries).
     *
     * "logged" is the low-risk tier: an anomaly Layer 3 judged not worth telling anyone about.
     * It sits outside every status set the response chain queries, so it raises no prompt,
     * arms no alarm and can't dedupe a real alert away.
     */
    @ColumnInfo(name = "status") val status: String = "pending",
    /** JSON array string logging the full escalation timeline for audit purposes */
    @ColumnInfo(name = "escalation_steps") val escalationSteps: String = "[]",
    @ColumnInfo(name = "triggered_at") val triggeredAt: Long = System.currentTimeMillis(),
    @ColumnInfo(name = "resolved_at") val resolvedAt: Long? = null,
    /** Whether this alert's metadata has been synced to the cloud PostgreSQL backend */
    @ColumnInfo(name = "is_synced") val isSynced: Boolean = false,
    /**
     * For `fall_pattern` only: what each detector gate measured (see
     * [com.pup.seenior.detection.FallEvidence]). Four summary figures, never sensor samples.
     * Sent to the cloud with the alert once it escalates (cloud `alerts.fall_evidence`). Null for
     * every other trigger and for falls recorded before this column existed.
     */
    @ColumnInfo(name = "fall_evidence") val fallEvidence: String? = null,
    /**
     * For `fall_pattern` only: the thresholds the detector was set to when this fall was
     * judged, and how many false and real fall alerts earned them (see
     * [com.pup.seenior.detection.FallTolerance.Result.encode]). Unlike [fallEvidence] this one
     * is synced to the cloud: it is a setting and two counts, never a sensor reading.
     */
    @ColumnInfo(name = "fall_tolerance") val fallTolerance: String? = null,
    /**
     * For `fall_pattern` only: what the senior was doing when the fall was judged (see
     * [com.pup.seenior.detection.FallContext]): how much the phone moved in the two seconds
     * before the drop and whether it was their night block. Two derived figures and a flag,
     * never sensor samples, so it syncs to the cloud (`alerts.fall_context`, migration 0019).
     * A record, not a rule: no detection gate reads it.
     */
    @ColumnInfo(name = "fall_context") val fallContext: String? = null,
    /**
     * For `fall_pattern` only: the working behind [fallContext]'s `pre_dev` (see
     * [com.pup.seenior.detection.FallTrace]): `dev=0.0034,0.0034,...`, one figure per reading in
     * the two seconds before the drop, oldest first. Each is the distance of the total
     * acceleration from 1 g, never the axes. Syncs to the cloud only when a confirmed fall
     * escalates (`alerts.fall_trace`, migration 0023): the first per-reading series to leave the
     * phone, added at the panel's request (CLAUDE.md section 11). A record, not a rule.
     */
    @ColumnInfo(name = "fall_trace") val fallTrace: String? = null,
    /**
     * What the senior said happened, asked once after they answered "I'm safe" (see
     * [com.pup.seenior.alerts.OutcomeReasons]): one fixed code, never free text. Falls take
     * `phone_dropped` / `fell_fine`, the other routine alerts `unused_fine` / `left_behind_fine`,
     * both `other`. Null when the senior skipped it, and for older rows. Synced to the cloud
     * (`alerts.outcome_reason`, migration 0026) only for an alert that already reached it. A
     * record, not a rule: detection, escalation and [com.pup.seenior.detection.FalseAlarmTolerance]
     * never read it.
     */
    @ColumnInfo(name = "outcome_reason") val outcomeReason: String? = null,
    /**
     * What the senior typed after choosing "Others" (120 characters at most), only ever set
     * with `outcome_reason = 'other'`. The one free-text field on an alert. Synced with the code
     * (`alerts.outcome_detail` / `alert_outcomes.outcome_detail`, migration 0029). A record, not a
     * rule: nothing reads it to decide anything.
     */
    @ColumnInfo(name = "outcome_detail") val outcomeDetail: String? = null,
    /**
     * For Median-MAD alerts only: what the phone measured when it asked (seconds for stillness
     * and screen idle, a 0-1 score for movement), the senior's usual for that block, and how
     * much their ordinary days vary around it (the effective MAD). Kept so the alert details can
     * say "usual 45 min, this time 1 h 10 min" without rebuilding it from a routine that has
     * moved since. Local only, never synced. A record, not a rule: nothing reads it to decide
     * anything. Null for other triggers and for alerts made before migration 13 to 14.
     */
    @ColumnInfo(name = "reading_value") val readingValue: Double? = null,
    @ColumnInfo(name = "usual_value") val usualValue: Double? = null,
    @ColumnInfo(name = "usual_spread") val usualSpread: Double? = null,
    /**
     * For routine alerts: how long the phone had been still, and how long since the screen was
     * last used, in seconds, when the alert was raised (both clipped as the detector clips them).
     * Kept so the alert details can say "Last moved" and "Last used the phone" whichever signal
     * raised it. Local only, never synced; a record, not a rule. Null for other triggers and for
     * alerts made before migration 14 to 15.
     */
    @ColumnInfo(name = "still_seconds") val stillSeconds: Long? = null,
    @ColumnInfo(name = "idle_seconds") val idleSeconds: Long? = null,
    /**
     * For `ml_flag` only: the Isolation Forest's score and the six figures it judged (see
     * [com.pup.seenior.detection.MlEvidence]). Summary figures for one block, never readings.
     * Synced with the alert (`alerts.ml_evidence`) or with the cancelled-alert record
     * (`alert_outcomes.ml_evidence`), migration 0032. A record, not a rule. Null for other
     * triggers; older flags get it filled in afterwards, marked `est=1` (migration 15 to 16).
     */
    @ColumnInfo(name = "ml_evidence") val mlEvidence: String? = null,
    /**
     * For Median-MAD alerts only: the trigger gate in force when the alert was raised (2.5, or
     * higher where [com.pup.seenior.detection.FalseAlarmTolerance] raised it). Sent with the
     * score in [com.pup.seenior.detection.RoutineEvidence]. Null for other triggers and for
     * alerts made before migration 16 to 17. A record, not a rule.
     */
    @ColumnInfo(name = "gate_value") val gateValue: Double? = null
)
