package com.pup.seenior.network.dto

/** Mirrors backend AlertOut. escalationSteps is loosely typed since it is a free-form JSON timeline. */
data class AlertDto(
    val syncId: String,
    val riskLevel: String,
    val triggerType: String,
    val status: String,
    val locationClusterId: String?,
    val escalationSteps: List<Map<String, String>>?,
    val createdAt: String,
    val triggeredAt: String?,
    val resolvedAt: String?,
    // Fall alerts only: what the phone was doing before the drop, and the detector setting in
    // force. The family app turns these into plain sentences (FallContextSummary).
    val fallContext: String? = null,
    val fallTolerance: String? = null
)

/**
 * Mirrors backend AlertCreate: the senior's phone pushing one alert's metadata up. It carries
 * no sensor readings or deviation score (spec section 11). The backend mints its own
 * `sync_id`, so the returned [AlertDto.syncId] is the one both sides use afterwards.
 */
data class CreateAlertRequest(
    val seniorSyncId: String,
    val riskLevel: String,
    val triggerType: String,
    val locationClusterId: String? = null,
    val escalationSteps: List<Map<String, String>>? = null,
    // When this device's detector fired (Alert.triggeredAt), as an Instant so it always has an
    // explicit UTC offset. Different from created_at, which the server stamps on arrival (they
    // were 47 minutes apart once). Null only on the retry path, where the original moment is gone.
    val triggeredAt: String? = null,
    // For fall alerts only: the detector thresholds in force and the counts that earned them.
    // A setting and two numbers, never a sensor reading (spec section 11).
    val fallTolerance: String? = null,
    // For fall alerts only: what each detector gate measured (free fall, impact, stillness,
    // rotation), four summary figures. Never sensor samples (spec section 11).
    val fallEvidence: String? = null,
    // For fall alerts only: how much the phone moved in the 2 s before the drop and whether it
    // was the senior's night block. Two derived figures and a flag, never sensor samples.
    val fallContext: String? = null,
    // For fall alerts only: the readings behind pre_dev, one distance-from-1-g figure per reading
    // in the 2 s before the drop ("dev=0.0034,..."). Never the axes, orientation or timestamps.
    // The first per-reading series to leave the phone (spec section 11, amended 2026-11-10).
    val fallTrace: String? = null,
    // For ml_flag alerts only: the Isolation Forest's score and the six figures it judged
    // (MlEvidence). Summary figures for one block, never readings.
    val mlEvidence: String? = null,
    // For Median-MAD alerts only: the score, gate, reading and usual (RoutineEvidence).
    val routineEvidence: String? = null
)

/** Mirrors backend AlertDispatchRequest (family requesting a barangay welfare check). */
/** Mirrors backend AlertCancel. The senior's id travels with the alert's so the server can
 *  check they belong together; the senior has no account, so this pairing is the credential. */
data class CancelAlertRequest(
    val seniorSyncId: String,
    // "phone_use" when the senior only used their phone and said nothing: the server then closes
    // the alert only if nobody has started working on it. Null is the senior's own answer.
    val reason: String? = null
)

/** Mirrors backend AlertOutcome: the senior's one-tap answer to "what happened", a fixed code
 *  from [com.pup.seenior.alerts.OutcomeReasons], never free text. */
data class UpdateOutcomeRequest(
    val seniorSyncId: String,
    val outcomeReason: String,
    // What the senior typed after "Others"; null for every other answer.
    val outcomeDetail: String? = null
)

/** Mirrors backend OutcomeRecordCreate: the answer for an alert the senior closed inside the
 *  response window, which never reached the cloud. Just enough to count it: no location,
 *  fall evidence, score or steps. [alertSyncId] is the phone's own id, so a retry is safe. */
data class RecordOutcomeRequest(
    val seniorSyncId: String,
    val alertSyncId: String,
    val triggerType: String,
    val riskLevel: String,
    val timeBlock: String,
    val triggeredAt: String?,
    val outcomeReason: String,
    // Seconds from the alert firing to the senior closing it. For an SOS it tells an instant
    // slip of the finger from a deliberate change of mind.
    val cancelledAfterSeconds: Int? = null,
    val outcomeDetail: String? = null,
    // ml_flag only: the forest's score and six figures (MlEvidence), migration 0032.
    val mlEvidence: String? = null,
    // Median-MAD alerts only: score, gate, reading and usual (RoutineEvidence), migration 0033.
    val routineEvidence: String? = null
)

/** Mirrors backend RoutineEvidenceUpdate: a Layer 1 alert's score and figures, sent after the
 *  alert or its cancelled-alert record already reached the cloud. Set once on the server. */
data class UpdateRoutineEvidenceRequest(
    val seniorSyncId: String,
    val routineEvidence: String
)

/** Mirrors backend MlEvidenceUpdate: an Isolation Forest flag's evidence sent after the alert or
 *  its cancelled-alert record already reached the cloud (older flags). Set once on the server. */
data class UpdateMlEvidenceRequest(
    val seniorSyncId: String,
    val mlEvidence: String
)

data class OutcomeRecordDto(
    val alertSyncId: String,
    val outcomeReason: String
)

/** Mirrors backend AlertSeverityUpdate: an already-sent alert that Layer 1 re-classified
 *  upwards. Carries the senior's id like [CancelAlertRequest]. */
data class UpdateSeverityRequest(
    val seniorSyncId: String,
    val riskLevel: String,
    // The upgraded score and figures, so the cloud's number matches the new level.
    val routineEvidence: String? = null
)

/** Mirrors backend AlertLocationUpdate: a fix that arrived after the alert was posted.
 *  Carries the senior's id like [CancelAlertRequest]. */
data class UpdateLocationRequest(
    val seniorSyncId: String,
    val locationClusterId: String
)

data class AlertDispatchRequest(
    val reason: String,
    val notes: String?
)

/** Mirrors backend ClosedAlertOut: an alert a family contact or the barangay closed. Just the
 *  id and status, never who closed it or why. */
data class ClosedAlertDto(
    val syncId: String,
    val status: String
)

/** Mirrors backend SamplingDayIn: how many 5-minute readings the phone collected on one day, per
 *  time block. Counts only: no reading and nothing about what the senior did. */
data class SamplingDayDto(
    val day: String,
    val morning: Int,
    val afternoon: Int,
    val evening: Int,
    val night: Int
)

data class SamplingSyncRequest(val days: List<SamplingDayDto>)

data class SamplingOutDto(val stored: Int)

/** Mirrors backend IsolationForestScoreIn: one block-day's Isolation Forest score and the six
 *  one-sided z-scores it was judged on. Features are null for blocks scored before v18. */
data class IsolationForestScoreDto(
    val day: String,
    val timeBlock: String,
    val score: Double,
    val threshold: Double,
    val flagged: Boolean,
    val zMovement: Double?,
    val zInactivity: Double?,
    val zScreenIdle: Double?,
    val zUnlocks: Double?,
    val zSteps: Double?,
    val isCharging: Boolean?,
    /** True when the features were worked out afterwards, not saved when the block was scored. */
    val featuresEstimated: Boolean = false
)

data class IsolationForestSyncRequest(val scores: List<IsolationForestScoreDto>)

/** Mirrors backend TrainingRunIn: one nightly Isolation Forest training run (migration 0036).
 *  The seed is the training time in epoch milliseconds, the value the forest was trained with. */
data class TrainingRunDto(val seed: Long, val trainingRows: Int, val modelVersion: String)

data class TrainingRunSyncRequest(val runs: List<TrainingRunDto>)

/** Mirrors backend DailyAggregateIn: one block-day of the phone's `Daily_Aggregates`, the figures
 *  the Routine Fingerprint is learned from. Durations in seconds. */
data class DailyAggregateDto(
    val day: String,
    val timeBlock: String,
    val movementScore: Double,
    val inactivityDuration: Long,
    val screenIdleDuration: Long,
    val screenUnlockCount: Int,
    val stepCount: Int,
    val isChargingMajority: Boolean,
    val sampleCount: Int?,
    val usedInBaseline: Boolean
)

data class DailyAggregateSyncRequest(val rows: List<DailyAggregateDto>)
