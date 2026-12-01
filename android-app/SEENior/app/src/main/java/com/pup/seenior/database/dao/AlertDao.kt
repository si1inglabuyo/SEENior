package com.pup.seenior.database.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.pup.seenior.database.entities.Alert
import kotlinx.coroutines.flow.Flow

@Dao
interface AlertDao {

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(alert: Alert): Long

    @Update
    suspend fun update(alert: Alert)

    @Delete
    suspend fun delete(alert: Alert)

    @Query("SELECT * FROM Alerts WHERE senior_id = :seniorId ORDER BY triggered_at DESC")
    fun getAllBySenior(seniorId: Int): Flow<List<Alert>>

    @Query("SELECT * FROM Alerts WHERE alert_id = :alertId")
    suspend fun getById(alertId: Int): Alert?

    @Query("SELECT * FROM Alerts WHERE sync_id = :syncId LIMIT 1")
    suspend fun getBySyncId(syncId: String): Alert?

    /** Alerts still "pending" or "escalated_barangay" that haven't been acknowledged or resolved. Drives the escalation chain. */
    @Query("""
        SELECT * FROM Alerts
        WHERE senior_id = :seniorId
          AND status IN ('pending', 'escalated_barangay')
        ORDER BY triggered_at DESC
    """)
    fun getUnacknowledgedAlerts(seniorId: Int): Flow<List<Alert>>

    @Query("SELECT EXISTS(SELECT 1 FROM Alerts WHERE senior_id = :seniorId AND trigger_type = :triggerType AND status = 'pending')")
    suspend fun hasPendingAlert(seniorId: Int, triggerType: String): Boolean

    /**
     * An "active" alert is one still in the escalation chain (not self-cancelled, resolved or
     * false-positive). Used to fold a fresh anomaly of the same trigger_type into the existing
     * alert instead of creating a duplicate.
     */
    @Query("""
        SELECT * FROM Alerts
        WHERE senior_id = :seniorId AND trigger_type = :triggerType
          AND status IN ('pending', 'acknowledged_family', 'escalated_barangay')
        LIMIT 1
    """)
    suspend fun getActiveAlert(seniorId: Int, triggerType: String): Alert?

    /**
     * The open routine alert of any of [triggerTypes] (stillness, movement, untouched phone),
     * newest first. One quiet spell trips several of those signals; they share this one alert
     * so the senior is asked once and the family and barangay see one incident (2026-11-30).
     */
    @Query("""
        SELECT * FROM Alerts
        WHERE senior_id = :seniorId AND trigger_type IN (:triggerTypes)
          AND status IN ('pending', 'acknowledged_family', 'escalated_barangay')
        ORDER BY triggered_at DESC
        LIMIT 1
    """)
    suspend fun getActiveRoutineAlert(seniorId: Int, triggerTypes: List<String>): Alert?

    /** Raises an open alert's level only, leaving its own score and figures alone. */
    @Query("UPDATE Alerts SET risk_level = :riskLevel WHERE alert_id = :alertId")
    suspend fun updateRiskLevel(alertId: Int, riskLevel: String)

    /**
     * The same dedup check, but only against alerts raised at or after [notBefore].
     *
     * [getActiveAlert] suits signals that describe a state (inactivity), where one alert should
     * absorb every repeat. It is wrong for events like a fall: nothing on the device moves an
     * escalated alert out of the open set, so an unbounded check would block every fall after
     * the first.
     */
    @Query("""
        SELECT * FROM Alerts
        WHERE senior_id = :seniorId AND trigger_type = :triggerType
          AND status IN ('pending', 'acknowledged_family', 'escalated_barangay')
          AND triggered_at >= :notBefore
        LIMIT 1
    """)
    suspend fun getRecentActiveAlert(seniorId: Int, triggerType: String, notBefore: Long): Alert?

    /**
     * The most recent low-risk note for this signal, for collapsing repeats. Separate from
     * [getRecentActiveAlert], which looks at alerts somebody is told about; this looks only
     * among rows nobody was told about.
     */
    @Query("""
        SELECT * FROM Alerts
        WHERE senior_id = :seniorId AND trigger_type = :triggerType
          AND status = 'logged'
          AND triggered_at >= :notBefore
        ORDER BY triggered_at DESC
        LIMIT 1
    """)
    suspend fun getRecentLoggedAlert(seniorId: Int, triggerType: String, notBefore: Long): Alert?

    /**
     * Alerts the senior closed on this phone that also exist in the cloud, so a self-cancel
     * that couldn't reach the server can be retried. The caller decides from the audit
     * timeline whether each still needs sending (not expressible in SQL on a JSON column).
     */
    @Query("""
        SELECT * FROM Alerts
        WHERE senior_id = :seniorId AND status = 'self_cancelled' AND is_synced = 1
        ORDER BY triggered_at DESC
    """)
    suspend fun getSelfCancelledSyncedAlerts(seniorId: Int): List<Alert>

    /**
     * Open alerts that already have a cloud row, for repairing metadata the server wasn't told
     * about (like a severity upgrade made offline). Same three statuses as [getActiveAlert].
     */
    @Query("""
        SELECT * FROM Alerts
        WHERE senior_id = :seniorId
          AND is_synced = 1
          AND status IN ('pending', 'acknowledged_family', 'escalated_barangay')
        ORDER BY triggered_at DESC
    """)
    suspend fun getOpenSyncedAlerts(seniorId: Int): List<Alert>

    /**
     * The z-scores of this signal's recent alerts in one time block that were closed as false
     * alarms: the senior answered "Ligtas po ako" / "I'm fine now" (`self_cancelled`), or
     * family or the barangay marked it `false_positive` (carried back by the closed-alerts poll).
     *
     * Read by [com.pup.seenior.detection.FalseAlarmTolerance]. Derived from Alerts, not
     * False_Positives, to keep one source of truth. `logged` rows are excluded, or the
     * loosening could feed on itself.
     */
    @Query("""
        SELECT deviation_score FROM Alerts
        WHERE senior_id = :seniorId AND trigger_type = :triggerType AND time_block = :timeBlock
          AND status IN ('self_cancelled', 'false_positive')
          AND deviation_score IS NOT NULL
          AND triggered_at >= :since
    """)
    suspend fun getToleratedDeviationScores(
        seniorId: Int,
        triggerType: String,
        timeBlock: String,
        since: Long
    ): List<Double>

    /**
     * How many of this signal's recent alerts in one time block were real: they went past the
     * senior and family or the barangay acted on them, rather than being closed as false
     * alarms. Each one takes back its share of the slack [getToleratedDeviationScores] earned.
     */
    @Query("""
        SELECT COUNT(*) FROM Alerts
        WHERE senior_id = :seniorId AND trigger_type = :triggerType AND time_block = :timeBlock
          AND status IN ('acknowledged_family', 'escalated_barangay', 'resolved')
          AND triggered_at >= :since
    """)
    suspend fun getConfirmedAlertCount(
        seniorId: Int,
        triggerType: String,
        timeBlock: String,
        since: Long
    ): Int

    /**
     * Fall alerts in the window that were closed as false alarms (the senior cancelled, or family
     * or the barangay marked it). Read by [com.pup.seenior.detection.FallTolerance]. A fall has
     * no z-score, so unlike [getToleratedDeviationScores] this only counts, and it ignores the
     * time block: a dropped phone is not an hour-of-day habit.
     */
    @Query("""
        SELECT COUNT(*) FROM Alerts
        WHERE senior_id = :seniorId AND trigger_type = 'fall_pattern'
          AND status IN ('self_cancelled', 'false_positive')
          AND triggered_at >= :since
    """)
    suspend fun getFallFalseAlarmCount(seniorId: Int, since: Long): Int

    /** Fall alerts in the window that went past the senior and were acted on; each takes back its share of the raise. */
    @Query("""
        SELECT COUNT(*) FROM Alerts
        WHERE senior_id = :seniorId AND trigger_type = 'fall_pattern'
          AND status IN ('acknowledged_family', 'escalated_barangay', 'resolved')
          AND triggered_at >= :since
    """)
    suspend fun getFallConfirmedCount(seniorId: Int, since: Long): Int

    @Query("UPDATE Alerts SET risk_level = :riskLevel, deviation_score = :deviationScore WHERE alert_id = :alertId")
    suspend fun updateSeverity(alertId: Int, riskLevel: String, deviationScore: Double)

    /** Keeps the figures behind the score in step with it when an open alert is upgraded. */
    @Query("UPDATE Alerts SET reading_value = :reading, usual_value = :usual, usual_spread = :spread WHERE alert_id = :alertId")
    suspend fun updateReading(alertId: Int, reading: Double, usual: Double, spread: Double)


    /** Returns all alerts that haven't been synced to the cloud backend yet */
    @Query("SELECT * FROM Alerts WHERE is_synced = 0 ORDER BY triggered_at ASC")
    suspend fun getUnsyncedAlerts(): List<Alert>

    /** Alerts still awaiting an answer, oldest first. Used to re-arm deadlines after a reboot, since alarms don't survive one. */
    @Query("SELECT * FROM Alerts WHERE status = 'pending' ORDER BY triggered_at ASC")
    suspend fun getPendingAlerts(): List<Alert>

    /** Alerts still open, including ones the barangay tier has been told about. For the phone-use clear. */
    @Query("SELECT * FROM Alerts WHERE status IN ('pending', 'escalated_barangay') ORDER BY triggered_at ASC")
    suspend fun getOpenAlerts(): List<Alert>

    @Query("UPDATE Alerts SET status = :status, resolved_at = :resolvedAt WHERE alert_id = :alertId")
    suspend fun updateStatus(alertId: Int, status: String, resolvedAt: Long? = null)

    @Query("UPDATE Alerts SET escalation_steps = :steps WHERE alert_id = :alertId")
    suspend fun updateEscalationSteps(alertId: Int, steps: String)

    /**
     * Closed alerts that still owe the senior's "what happened" answer, oldest first. The question
     * may not be skipped, so this is what brings it back after the app was closed. Marked by the
     * `outcome_pending` timeline step (see [com.pup.seenior.alerts.AlertEscalator.STEP_OUTCOME_PENDING]).
     */
    @Query(
        """
        SELECT * FROM Alerts
        WHERE senior_id = :seniorId AND status = 'self_cancelled' AND outcome_reason IS NULL
          AND trigger_type != 'sos'
          AND escalation_steps LIKE '%"outcome_pending"%'
        ORDER BY triggered_at ASC
        """
    )
    fun observeAwaitingOutcome(seniorId: Int): Flow<List<Alert>>

    /** The senior's one-tap answer to "what happened". A record only; nothing reads it back to decide anything. */
    @Query("UPDATE Alerts SET outcome_reason = :reason WHERE alert_id = :alertId")
    suspend fun updateOutcomeReason(alertId: Int, reason: String)

    /** The same answer plus what the senior typed under "Others" (null for every other code). */
    @Query("UPDATE Alerts SET outcome_reason = :reason, outcome_detail = :detail WHERE alert_id = :alertId")
    suspend fun updateOutcome(alertId: Int, reason: String, detail: String?)

    /**
     * Self-cancelled alerts that carry an answer, escalated or not, for the retry. An alert the
     * senior closed inside the window never reached the cloud, so its answer is reported too.
     */
    @Query(
        """
        SELECT * FROM Alerts
        WHERE senior_id = :seniorId AND status = 'self_cancelled' AND outcome_reason IS NOT NULL
        """
    )
    suspend fun getAlertsWithOutcome(seniorId: Int): List<Alert>

    /**
     * Prompts the senior closed on the phone that the cloud never heard about and that carry no
     * "what happened" answer: closed with "I'm safe" before the question existed (v1.71), or by
     * the senior unlocking the phone (`auto_cleared`). Alerts still waiting for their answer
     * (`outcome_pending`) are left out, and so is SOS. See AlertEscalator.syncUnansweredOutcomes.
     */
    @Query(
        """
        SELECT * FROM Alerts
        WHERE senior_id = :seniorId AND is_synced = 0 AND outcome_reason IS NULL
          AND status IN ('self_cancelled', 'auto_cleared') AND trigger_type != 'sos'
          AND escalation_steps NOT LIKE '%"outcome_pending"%'
        ORDER BY triggered_at ASC
        """
    )
    suspend fun getUnansweredClosedAlerts(seniorId: Int): List<Alert>

    @Query("UPDATE Alerts SET is_synced = 1 WHERE alert_id = :alertId")
    suspend fun markSynced(alertId: Int)

    /** Every Isolation Forest flag, for sending its evidence to the cloud (and filling it in for old ones). */
    @Query("SELECT * FROM Alerts WHERE senior_id = :seniorId AND trigger_type = 'ml_flag' ORDER BY triggered_at ASC")
    suspend fun getMlFlagAlerts(seniorId: Int): List<Alert>

    @Query("UPDATE Alerts SET ml_evidence = :evidence WHERE alert_id = :alertId")
    suspend fun updateMlEvidence(alertId: Int, evidence: String)

    /** The Layer 1 gate in force, kept in step with the score when an open alert is upgraded. */
    @Query("UPDATE Alerts SET gate_value = :gate WHERE alert_id = :alertId")
    suspend fun updateGate(alertId: Int, gate: Double)

    /** Median-MAD alerts, for sending their score and figures to the cloud. */
    @Query("SELECT * FROM Alerts WHERE senior_id = :seniorId AND trigger_type IN ('inactivity', 'movement', 'screen_idle') AND deviation_score IS NOT NULL ORDER BY triggered_at ASC")
    suspend fun getRoutineAlerts(seniorId: Int): List<Alert>

    /**
     * Adopts the sync_id the backend minted for this alert. POST /alerts generates its own UUID
     * and ignores the device's, so this is needed to match the two copies later.
     */
    @Query("UPDATE Alerts SET sync_id = :syncId WHERE alert_id = :alertId")
    suspend fun updateSyncId(alertId: Int, syncId: String)

    @Query("UPDATE Alerts SET location_cluster_id = :clusterId WHERE alert_id = :alertId")
    suspend fun updateLocationCluster(alertId: Int, clusterId: String)

    @Query("SELECT * FROM Alerts WHERE senior_id = :seniorId AND risk_level = :riskLevel ORDER BY triggered_at DESC")
    fun getByRiskLevel(seniorId: Int, riskLevel: String): Flow<List<Alert>>

    /** Every alert id on this device, used to cancel armed alarms before the account is wiped. */
    @Query("SELECT alert_id FROM Alerts")
    suspend fun getAllAlertIds(): List<Int>
}
