package com.pup.seenior.alerts

import android.content.Context
import android.util.Log
import com.pup.seenior.database.SeniorAppDatabase
import com.pup.seenior.database.entities.Alert
import com.pup.seenior.detection.FallTolerance
import com.pup.seenior.detection.MlEvidence
import com.pup.seenior.detection.RoutineEvidence
import com.pup.seenior.network.RetrofitClient
import com.pup.seenior.network.SeniorCloudSync
import com.pup.seenior.network.dto.CancelAlertRequest
import com.pup.seenior.network.dto.CreateAlertRequest
import com.pup.seenior.network.dto.RecordOutcomeRequest
import com.pup.seenior.network.dto.UpdateLocationRequest
import com.pup.seenior.network.dto.UpdateMlEvidenceRequest
import com.pup.seenior.network.dto.UpdateRoutineEvidenceRequest
import com.pup.seenior.network.dto.UpdateOutcomeRequest
import com.pup.seenior.network.dto.UpdateSeverityRequest
import com.pup.seenior.database.dao.AlertDao
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.time.Instant

/**
 * The family tier of the escalation chain, independent of any screen.
 *
 * The wellness prompt calls this when the senior taps "I need help", and [EscalationWorker]
 * calls it when nobody answers. Both must produce the same audit trail and cloud row, and
 * they can race, so neither may create a duplicate timeline entry or a second cloud alert.
 */
object AlertEscalator {

    private const val TAG = "AlertEscalator"

    /**
     * Serialises the read-post-mark sequence in [escalateToFamily]. The `isSynced` check alone
     * let one SOS swipe create two cloud alerts 4 ms apart. Mirrors [AlertResponder.raiseLock].
     */
    private val escalateLock = Mutex()

    /** Marks the point in the audit timeline where the family tier was notified. */
    /** Written once the cloud accepted that the senior closed this alert; its absence makes a failed cancel retryable. */
    private const val STEP_CANCEL_SYNCED = "cancel_synced"

    private const val STEP_FAMILY = "escalated_family"

    /**
     * Marks the point where the cloud accepted the alert. Distinct from [STEP_FAMILY], which
     * only records that this device decided to escalate; offline the two can be hours apart.
     */
    private const val STEP_DELIVERED = "delivered_family"

    /** Written once the cloud accepted a raised risk level (carrying that level), so a failed upgrade is retryable. */
    private const val STEP_SEVERITY_SYNCED = "severity_synced"

    /** Written once the cloud accepted this alert's location cell, so a late fix is retryable. */
    private const val STEP_LOCATION_SYNCED = "location_synced"

    /** Written once the cloud accepted the senior's "what happened" answer, so a failed send is retryable. */
    private const val STEP_OUTCOME_SYNCED = "outcome_synced"
    private const val STEP_ML_EVIDENCE_SYNCED = "ml_evidence_synced"
    private const val STEP_ROUTINE_EVIDENCE_SYNCED = "routine_evidence_synced"

    sealed interface Outcome {
        /** The cloud row exists; the family app can see it. */
        data object Delivered : Outcome
        /** No connectivity. The alert is recorded locally and still needs to go out. */
        data object Offline : Outcome
        /** The backend was reachable but refused or failed. */
        data object Failed : Outcome
    }

    /**
     * How long the senior gets to answer before this fires, by trigger type. Used by both the
     * on-screen countdown and the background watchdog so they never disagree.
     */
    fun windowSecondsFor(triggerType: String, fallTolerance: String? = null): Int = when (triggerType) {
        // A conscious cry for help. Only long enough to catch a pocket press (spec §7).
        "sos" -> 10
        // Layer 0 gets a compressed window, since a detected fall already shows something happened.
        // After repeated cancelled falls it is lengthened (see FallTolerance.windowSeconds).
        "fall_pattern" -> FallTolerance.windowSeconds(fallTolerance)
        else -> 600
    }

    /**
     * How long an open alert absorbs new detections of the same kind instead of raising
     * another. Different from [windowSecondsFor], which is how long the senior has to answer.
     */
    fun dedupeSecondsFor(triggerType: String): Int = when (triggerType) {
        // Repeated swipes while help is coming are one emergency, not several.
        "sos" -> 600
        // Matches FallDetector's cooldown. Past it, a new fall is new information.
        "fall_pattern" -> 60
        else -> 600
    }

    /**
     * Routine anomalies and falls. SOS alone is absent: it is the senior asking for help, so using
     * the phone proves nothing. A fall is included (2026-11-08) because the commonest false one is
     * a dropped phone, and picking it up is a real unlock.
     */
    private val PHONE_USE_CLEARABLE = setOf("inactivity", "movement", "screen_idle", "charging", "ml_flag", "fall_pattern")

    /** Whether this alert was closed by phone use, so a prompt still showing it should go away. Null (a missing row) is not. */
    fun closedByPhoneUse(alert: Alert?): Boolean = alert?.status == "auto_cleared"

    /** Whether using the phone may close an alert of this kind and state. Pure, so it can be unit tested. */
    fun clearableByPhoneUse(alert: Alert): Boolean =
        alert.status == "pending" &&
            alert.triggerType in PHONE_USE_CLEARABLE &&
            !hasEscalatedToFamily(alert) &&
            !alert.isSynced

    /**
     * The senior unlocked the phone while a routine anomaly was still waiting on them and the
     * family had not been told, so the alert is closed as `auto_cleared`.
     *
     * Deliberately NOT `self_cancelled`: the senior never said it was a mistake, so this must
     * not count as a false alarm for [com.pup.seenior.detection.FalseAlarmTolerance]. The row is
     * kept with a reason in its timeline, not deleted. Nothing goes to the cloud because the
     * alert never left the phone. Taken under [escalateLock] so it cannot race the escalation.
     * Returns the ids it closed.
     */
    suspend fun clearForPhoneUse(context: Context, db: SeniorAppDatabase, minAgeMs: Long = 0L): List<Int> =
        clearUnsentForPhoneUse(context, db, minAgeMs) + clearEscalatedForPhoneUse(context, db, minAgeMs)

    /**
     * Whether the alert is at least [minAgeMs] old. A phone with no lock screen sends no
     * `ACTION_USER_PRESENT`, so there the screen coming on stands in for an unlock. The alert's
     * own prompt lights the screen, so that event must not close the alert that caused it: only
     * a screen-on a few seconds after the alert counts.
     */
    fun oldEnough(alert: Alert, minAgeMs: Long, now: Long = System.currentTimeMillis()): Boolean =
        now - alert.triggeredAt >= minAgeMs

    /**
     * Whether using the phone may close an alert that has already reached the cloud, so the
     * family and the barangay know about it. Same triggers as [clearableByPhoneUse]; SOS
     * is never closed this way. The phone only asks: the server refuses if anyone has
     * started working on the alert, see [clearEscalatedForPhoneUse].
     */
    fun escalatedClearableByPhoneUse(alert: Alert): Boolean =
        (alert.status == "pending" || alert.status == "escalated_barangay") &&
            alert.triggerType in PHONE_USE_CLEARABLE &&
            alert.isSynced

    /**
     * The senior unlocked the phone while an alert the family or barangay already know about is
     * open. The server decides: it closes the alert only if no family member or responder has
     * taken it on, and answers with the alert either way. The phone closes its own row as
     * `auto_cleared` only when the server did, so the three screens never disagree. If the phone
     * is offline or the server refuses, nothing changes and the next unlock tries again.
     * The cloud call is made outside [escalateLock] so a slow network never stalls escalation.
     */
    private suspend fun clearEscalatedForPhoneUse(context: Context, db: SeniorAppDatabase, minAgeMs: Long): List<Int> {
        val senior = db.seniorDao().getOnboardedSenior() ?: return emptyList()
        val cleared = mutableListOf<Int>()
        for (alert in db.alertDao().getOpenAlerts()) {
            if (alert.seniorId != senior.seniorId || !escalatedClearableByPhoneUse(alert) || !oldEnough(alert, minAgeMs)) continue
            if (!askCloudToClearForPhoneUse(db, alert)) continue
            escalateLock.withLock {
                val current = db.alertDao().getById(alert.alertId) ?: return@withLock
                if (!escalatedClearableByPhoneUse(current)) return@withLock
                val now = System.currentTimeMillis()
                db.alertDao().updateEscalationSteps(
                    current.alertId,
                    appendStep(
                        appendStep(current.escalationSteps, "auto_cleared", now, mapOf("reason" to "phone_use")),
                        STEP_CANCEL_SYNCED,
                        now
                    )
                )
                db.alertDao().updateStatus(current.alertId, "auto_cleared", now)
                AlertAlarm.stop(current.alertId)
                AlertNotifier.cancel(context, current.alertId)
                EscalationScheduler.cancel(context, current.alertId)
                cleared += current.alertId
            }
        }
        return cleared
    }

    /** True only when the cloud reports the alert closed. Offline, refused or an error is false. */
    private suspend fun askCloudToClearForPhoneUse(db: SeniorAppDatabase, alert: Alert): Boolean = try {
        val reply = SeniorCloudSync(db).withCachedSyncId { seniorSyncId ->
            RetrofitClient.api.cancelAlert(alert.syncId, CancelAlertRequest(seniorSyncId, reason = "phone_use"))
        }
        reply.status == "resolved"
    } catch (e: Exception) {
        false
    }

    private suspend fun clearUnsentForPhoneUse(context: Context, db: SeniorAppDatabase, minAgeMs: Long): List<Int> = escalateLock.withLock {
        val senior = db.seniorDao().getOnboardedSenior() ?: return emptyList()
        val cleared = mutableListOf<Int>()
        for (alert in db.alertDao().getPendingAlerts()) {
            // Re-read under the lock: the state may have moved since the list was built.
            val current = db.alertDao().getById(alert.alertId) ?: continue
            if (current.seniorId != senior.seniorId || !clearableByPhoneUse(current) || !oldEnough(current, minAgeMs)) continue
            val now = System.currentTimeMillis()
            db.alertDao().updateEscalationSteps(
                current.alertId,
                appendStep(current.escalationSteps, "auto_cleared", now, mapOf("reason" to "phone_use"))
            )
            db.alertDao().updateStatus(current.alertId, "auto_cleared", now)
            AlertAlarm.stop(current.alertId)
            AlertNotifier.cancel(context, current.alertId)
            EscalationScheduler.cancel(context, current.alertId)
            cleared += current.alertId
        }
        cleared
    }

    /** Whether the family tier has already been notified for this alert. */
    fun hasEscalatedToFamily(alert: Alert): Boolean = steps(alert.escalationSteps)
        .let { steps -> (0 until steps.length()).any { steps.optJSONObject(it)?.optString("step") == STEP_FAMILY } }

    /**
     * Records the family escalation and pushes the alert's metadata to the cloud.
     *
     * The status stays "pending", since a pending alert is one awaiting the family tier and
     * changing it would drop it from [com.pup.seenior.database.dao.AlertDao.getUnacknowledgedAlerts],
     * which drives the chain.
     */
    suspend fun escalateToFamily(db: SeniorAppDatabase, alertId: Int): Outcome = escalateLock.withLock {
        val alert = db.alertDao().getById(alertId) ?: return Outcome.Failed

        // The alarm existed to get an answer from the senior; that window has closed. Other
        // alerts' alarms keep sounding.
        AlertAlarm.stop(alertId)

        // Carried forward so appending the delivery step doesn't drop the escalation step.
        var steps = alert.escalationSteps
        if (!hasEscalatedToFamily(alert)) {
            steps = appendStep(steps, STEP_FAMILY, System.currentTimeMillis())
            db.alertDao().updateEscalationSteps(alert.alertId, steps)
        }

        // Already up. A retry after a network failure must not create a second cloud alert.
        if (alert.isSynced) return Outcome.Delivered

        return try {
            // Re-read just before posting, since the severity or location may have changed
            // since the snapshot above.
            val current = db.alertDao().getById(alert.alertId)
            val cloudAlert = SeniorCloudSync(db).withSyncId { seniorSyncId ->
                RetrofitClient.api.postAlert(
                    CreateAlertRequest(
                        seniorSyncId = seniorSyncId,
                        riskLevel = current?.riskLevel ?: alert.riskLevel,
                        triggerType = alert.triggerType,
                        // Geohash cell captured at alert time, never coordinates. Null if no fix.
                        locationClusterId = current?.locationClusterId,
                        // Not re-read: the trigger moment never changes.
                        triggeredAt = Instant.ofEpochMilli(alert.triggeredAt).toString(),
                        fallTolerance = current?.fallTolerance ?: alert.fallTolerance,
                        fallEvidence = current?.fallEvidence ?: alert.fallEvidence,
                        fallContext = current?.fallContext ?: alert.fallContext,
                        fallTrace = current?.fallTrace ?: alert.fallTrace,
                        mlEvidence = current?.mlEvidence ?: alert.mlEvidence,
                        routineEvidence = RoutineEvidence.encode(current ?: alert)
                    )
                )
            }
            // Adopt the id the backend minted so both sides can refer to the same alert later.
            db.alertDao().updateSyncId(alert.alertId, cloudAlert.syncId)
            db.alertDao().markSynced(alert.alertId)
            db.alertDao().updateEscalationSteps(
                alert.alertId,
                appendStep(steps, STEP_DELIVERED, System.currentTimeMillis())
            )
            Outcome.Delivered
        } catch (e: IOException) {
            // Expected and common (no signal, server waking up), so logged at a quiet level.
            Log.w(TAG, "escalateToFamily offline for alert ${alert.alertId}", e)
            Outcome.Offline
        } catch (e: Exception) {
            // Anything else is worth a stack trace, since "Failed" alone gives the retry nothing to go on.
            Log.e(TAG, "escalateToFamily failed for alert ${alert.alertId}", e)
            Outcome.Failed
        }
    }

    /**
     * Tells the cloud the senior answered the prompt themselves, so the family app stops
     * showing the alert as pending. A no-op for alerts that never reached the cloud. Returns
     * true when the cloud agrees; the step written on success is the only record that the two
     * databases are in step.
     */
    suspend fun cancelInCloud(db: SeniorAppDatabase, alertId: Int): Boolean {
        val alert = db.alertDao().getById(alertId) ?: return false
        if (!alert.isSynced) return true
        if (hasStep(alert, STEP_CANCEL_SYNCED)) return true

        return try {
            SeniorCloudSync(db).withCachedSyncId { seniorSyncId ->
                RetrofitClient.api.cancelAlert(alert.syncId, CancelAlertRequest(seniorSyncId))
            }
            db.alertDao().updateEscalationSteps(
                alert.alertId,
                appendStep(alert.escalationSteps, STEP_CANCEL_SYNCED, System.currentTimeMillis())
            )
            true
        } catch (e: Exception) {
            // Never rethrown: the local record is correct and the watchdog repairs the family's view.
            false
        }
    }

    /** Retries every self-cancel the cloud was never told about. Called from the watchdog. */
    suspend fun reconcileCancelledAlerts(db: SeniorAppDatabase, seniorId: Int) {
        db.alertDao().getSelfCancelledSyncedAlerts(seniorId)
            .filterNot { hasStep(it, STEP_CANCEL_SYNCED) }
            .forEach { cancelInCloud(db, it.alertId) }
        // The "what happened" answers the cloud has not heard yet, after the cancels so the alert is closed first.
        db.alertDao().getAlertsWithOutcome(seniorId)
            .filterNot { hasStep(it, STEP_OUTCOME_SYNCED) }
            .forEach { syncOutcome(db, it.alertId) }
        // Older prompts closed with no answer (before v1.71) or by unlocking the phone.
        syncUnansweredOutcomes(db, seniorId)
        // Isolation Forest evidence, after the outcomes so a cancelled flag's record exists first.
        syncMlEvidence(db, seniorId)
        // And the Layer 1 score behind each routine alert's Medium/High.
        syncRoutineEvidence(db, seniorId)
    }

    /**
     * Sends each Median-MAD alert's score, gate and figures ([RoutineEvidence]) to the cloud row
     * it already has (the `alerts` row, or its `alert_outcomes` record), the same way as
     * [syncMlEvidence]. Every age of alert is sent; one from before the pilot start is marked
     * `old=1` because its score may be on the pre-0.6745 scale. Never throws; the watchdog retries.
     */
    suspend fun syncRoutineEvidence(db: SeniorAppDatabase, seniorId: Int) {
        for (alert in db.alertDao().getRoutineAlerts(seniorId)) {
            if (hasStep(alert, STEP_ROUTINE_EVIDENCE_SYNCED)) continue
            if (!(alert.isSynced || hasStep(alert, STEP_OUTCOME_SYNCED))) continue
            val evidence = RoutineEvidence.encode(alert) ?: continue
            try {
                SeniorCloudSync(db).withCachedSyncId { seniorSyncId ->
                    RetrofitClient.api.updateRoutineEvidence(alert.syncId, UpdateRoutineEvidenceRequest(seniorSyncId, evidence))
                }
                val latest = db.alertDao().getById(alert.alertId) ?: continue
                db.alertDao().updateEscalationSteps(
                    alert.alertId,
                    appendStep(latest.escalationSteps, STEP_ROUTINE_EVIDENCE_SYNCED, System.currentTimeMillis())
                )
            } catch (e: Exception) {
                Log.i(TAG, "Routine evidence not delivered for alert ${alert.alertId} (${e.javaClass.simpleName})")
            }
        }
    }

    /**
     * Sends each Isolation Forest flag's evidence (score + six figures, [MlEvidence]) to the cloud
     * row it already has: the `alerts` row if it escalated, or its `alert_outcomes` record if the
     * senior cancelled it and answered "what happened". A flag that never reached the cloud is
     * left alone (nothing to attach it to). Flags raised before the `ml_evidence` column get it
     * rebuilt here first, marked `est=1`. Never throws; the watchdog retries.
     */
    suspend fun syncMlEvidence(db: SeniorAppDatabase, seniorId: Int) {
        for (flag in db.alertDao().getMlFlagAlerts(seniorId)) {
            if (hasStep(flag, STEP_ML_EVIDENCE_SYNCED)) continue
            val inCloud = flag.isSynced || hasStep(flag, STEP_OUTCOME_SYNCED)
            if (!inCloud) continue
            try {
                val evidence = flag.mlEvidence ?: rebuildMlEvidence(db, flag)?.also {
                    db.alertDao().updateMlEvidence(flag.alertId, it)
                } ?: continue
                SeniorCloudSync(db).withCachedSyncId { seniorSyncId ->
                    RetrofitClient.api.updateMlEvidence(flag.syncId, UpdateMlEvidenceRequest(seniorSyncId, evidence))
                }
                val latest = db.alertDao().getById(flag.alertId) ?: continue
                db.alertDao().updateEscalationSteps(
                    flag.alertId,
                    appendStep(latest.escalationSteps, STEP_ML_EVIDENCE_SYNCED, System.currentTimeMillis())
                )
            } catch (e: Exception) {
                Log.i(TAG, "ML evidence not delivered for alert ${flag.alertId} (${e.javaClass.simpleName})")
            }
        }
    }

    /** The block the forest scored for [flag], with the fingerprint saved that day; see [MlEvidence.reconstruct]. */
    private suspend fun rebuildMlEvidence(db: SeniorAppDatabase, flag: Alert): String? {
        val aggregate = db.dailyAggregateDao()
            .getMostRecentBefore(flag.seniorId, flag.timeBlock, flag.triggeredAt) ?: return null
        val day = java.time.Instant.ofEpochMilli(flag.triggeredAt)
            .atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString()
        return MlEvidence.reconstruct(
            aggregate,
            db.baselineHistoryDao().onDate(flag.seniorId, day),
            db.baselineDao().getAllBySeniorOnce(flag.seniorId)
        )
    }

    /**
     * Sends a record of every prompt the senior closed on the phone that the cloud never heard
     * about and that has no "what happened" answer (decided 2026-12-01, so the pilot's replay can
     * be checked against what the phone really asked). Two kinds: closed with "I'm safe" before the
     * question existed (v1.71) → `no_answer_safe`; closed by the senior unlocking the phone
     * (`auto_cleared`) → `no_answer_phone_use`. Same record and same fields as [syncOutcome]'s
     * cancelled-alert path (when it fired, type, risk level, time block, seconds to close, and the
     * score, `old=1` before 2026-11-16 as [RoutineEvidence.encode] marks it); no location, fall evidence, trace or steps, and
     * nobody is notified. SOS is never sent. The server allows 60 records an hour per senior, so a
     * long backlog goes over several watchdog runs. Never throws.
     */
    suspend fun syncUnansweredOutcomes(db: SeniorAppDatabase, seniorId: Int) {
        for (alert in db.alertDao().getUnansweredClosedAlerts(seniorId)) {
            if (hasStep(alert, STEP_OUTCOME_SYNCED)) continue
            val code = if (alert.status == "auto_cleared") "no_answer_phone_use" else "no_answer_safe"
            try {
                SeniorCloudSync(db).withCachedSyncId { seniorSyncId ->
                    RetrofitClient.api.recordAlertOutcome(
                        RecordOutcomeRequest(
                            seniorSyncId = seniorSyncId,
                            alertSyncId = alert.syncId,
                            triggerType = alert.triggerType,
                            riskLevel = alert.riskLevel,
                            timeBlock = alert.timeBlock,
                            triggeredAt = Instant.ofEpochMilli(alert.triggeredAt).toString(),
                            outcomeReason = code,
                            cancelledAfterSeconds = alert.resolvedAt?.let {
                                ((it - alert.triggeredAt) / 1000L).coerceIn(0L, 86_400L).toInt()
                            },
                            outcomeDetail = null,
                            mlEvidence = alert.mlEvidence,
                            routineEvidence = RoutineEvidence.encode(alert)
                        )
                    )
                }
                val latest = db.alertDao().getById(alert.alertId) ?: continue
                db.alertDao().updateEscalationSteps(
                    alert.alertId,
                    appendStep(latest.escalationSteps, STEP_OUTCOME_SYNCED, System.currentTimeMillis())
                )
            } catch (e: Exception) {
                Log.i(TAG, "Unanswered record not delivered for alert ${alert.alertId} (${e.javaClass.simpleName})")
                return  // offline or rate-limited: the next watchdog run carries on
            }
        }
    }

    /**
     * Tells the cloud what the senior said happened after "I'm safe", wherever the alert got to.
     *
     * An alert that already reached the cloud has its answer patched onto the `alerts` row. One the
     * senior closed inside the response window never did (nobody else is told about a false alarm
     * they cancelled), so its answer goes to its own record instead: when it fired, its type, risk
     * level, time block and the answer. Nothing else about that alert leaves the phone: no
     * location, fall evidence, score or steps, and nobody is notified. Returns true when nothing
     * more is owed (sent, or nothing to send). A failure is swallowed; the watchdog retries.
     */
    suspend fun syncOutcome(db: SeniorAppDatabase, alertId: Int): Boolean {
        val alert = db.alertDao().getById(alertId) ?: return false
        val reason = alert.outcomeReason ?: return true
        if (hasStep(alert, STEP_OUTCOME_SYNCED)) return true
        // A stray value is never sent; the server would refuse it anyway.
        if (!OutcomeReasons.isValid(alert.triggerType, reason)) return true
        // An SOS that reached the cloud is already there as an alert, and the alert route refuses
        // an SOS answer. Only a cancelled SOS, which never got there, is reported.
        if (alert.isSynced && alert.triggerType == "sos") return true

        return try {
            SeniorCloudSync(db).withCachedSyncId { seniorSyncId ->
                // Never re-registers: a 404 here is about one alert, not a stale identity (see
                // SeniorCloudSync). A phone with no cloud id simply retries later.
                if (alert.isSynced) {
                    RetrofitClient.api.updateAlertOutcome(alert.syncId, UpdateOutcomeRequest(seniorSyncId, reason, alert.outcomeDetail))
                } else {
                    RetrofitClient.api.recordAlertOutcome(
                        RecordOutcomeRequest(
                            seniorSyncId = seniorSyncId,
                            alertSyncId = alert.syncId,
                            triggerType = alert.triggerType,
                            riskLevel = alert.riskLevel,
                            timeBlock = alert.timeBlock,
                            triggeredAt = Instant.ofEpochMilli(alert.triggeredAt).toString(),
                            outcomeReason = reason,
                            cancelledAfterSeconds = alert.resolvedAt?.let {
                                ((it - alert.triggeredAt) / 1000L).coerceIn(0L, 86_400L).toInt()
                            },
                            outcomeDetail = alert.outcomeDetail,
                            mlEvidence = alert.mlEvidence,
                            routineEvidence = RoutineEvidence.encode(alert)
                        )
                    )
                }
            }
            db.alertDao().updateEscalationSteps(
                alert.alertId,
                appendStep(alert.escalationSteps, STEP_OUTCOME_SYNCED, System.currentTimeMillis())
            )
            true
        } catch (e: Exception) {
            false
        }
    }

    /**
     * Tells the cloud an already-sent alert was re-classified as more serious. Layer 1
     * re-scores every sample, and [com.pup.seenior.detection.MedianMadDetector] only raises the
     * local row. A no-op for an alert that never reached the cloud, since
     * [escalateToFamily] reads the current level when it posts. Returns true when the cloud agrees.
     */
    suspend fun syncSeverity(db: SeniorAppDatabase, alertId: Int): Boolean {
        val alert = db.alertDao().getById(alertId) ?: return false
        if (!alert.isSynced) return true
        if (lastSyncedSeverity(alert) == alert.riskLevel) return true

        return try {
            SeniorCloudSync(db).withCachedSyncId { seniorSyncId ->
                RetrofitClient.api.updateAlertSeverity(
                    alert.syncId,
                    UpdateSeverityRequest(seniorSyncId, alert.riskLevel, RoutineEvidence.encode(alert))
                )
            }
            db.alertDao().updateEscalationSteps(
                alert.alertId,
                appendStep(
                    alert.escalationSteps,
                    STEP_SEVERITY_SYNCED,
                    System.currentTimeMillis(),
                    mapOf("level" to alert.riskLevel)
                )
            )
            true
        } catch (e: Exception) {
            // Never rethrown, same as cancelInCloud; the watchdog repairs a stale severity.
            false
        }
    }

    /** Retries every severity upgrade the cloud was never told about. Called from the watchdog. */
    suspend fun reconcileSeverity(db: SeniorAppDatabase, seniorId: Int) {
        db.alertDao().getOpenSyncedAlerts(seniorId).forEach { syncSeverity(db, it.alertId) }
    }

    /**
     * Sends a location cell that arrived after its alert had been posted. An SOS goes out at
     * the end of its 10 s cancel window while GPS gets up to 20 s, so a slow fix lands late.
     * A no-op until there is both a cloud row and a cell. Returns true when the cloud has it.
     */
    suspend fun syncLocation(db: SeniorAppDatabase, alertId: Int): Boolean {
        val alert = db.alertDao().getById(alertId) ?: return false
        if (!alert.isSynced) return true
        val cell = alert.locationClusterId ?: return true
        if (hasSyncedLocation(alert)) return true

        return try {
            SeniorCloudSync(db).withCachedSyncId { seniorSyncId ->
                RetrofitClient.api.updateAlertLocation(
                    alert.syncId,
                    UpdateLocationRequest(seniorSyncId, cell)
                )
            }
            db.alertDao().updateEscalationSteps(
                alert.alertId,
                appendStep(alert.escalationSteps, STEP_LOCATION_SYNCED, System.currentTimeMillis())
            )
            true
        } catch (e: Exception) {
            // Swallowed, same as syncSeverity; the watchdog retries a missing pin.
            false
        }
    }

    /** Retries every location cell the cloud was never told about. Called from the watchdog. */
    suspend fun reconcileLocation(db: SeniorAppDatabase, seniorId: Int) {
        db.alertDao().getOpenSyncedAlerts(seniorId).forEach { syncLocation(db, it.alertId) }
    }

    /** Whether the cloud has already confirmed this alert's cell. */
    private fun hasSyncedLocation(alert: Alert): Boolean {
        val arr = steps(alert.escalationSteps)
        return (0 until arr.length())
            .mapNotNull { arr.optJSONObject(it) }
            .any { it.optString("step") == STEP_LOCATION_SYNCED }
    }

    /** The risk level the cloud last confirmed, or null if it has never confirmed one. */
    private fun lastSyncedSeverity(alert: Alert): String? {
        val arr = steps(alert.escalationSteps)
        return (0 until arr.length())
            .mapNotNull { arr.optJSONObject(it) }
            .lastOrNull { it.optString("step") == STEP_SEVERITY_SYNCED }
            ?.optString("level")
    }

    private fun hasStep(alert: Alert, step: String): Boolean = steps(alert.escalationSteps)
        .let { arr -> (0 until arr.length()).any { arr.optJSONObject(it)?.optString("step") == step } }

    /**
     * Written when the senior closes an anomaly or fall alert, to say the "what happened" question
     * is still owed. The question may not be skipped, so this is what brings it back if the app is
     * closed before an answer. Lives in the audit timeline so no column or migration is needed; the
     * DAO finds it with a LIKE on the quoted name, so keep the name free of regex or quote characters.
     */
    const val STEP_OUTCOME_PENDING = "outcome_pending"

    /** Whether this closed alert still owes the senior's "what happened" answer. */
    fun awaitingOutcome(alert: Alert): Boolean =
        alert.status == "self_cancelled" &&
            alert.outcomeReason == null &&
            OutcomeReasons.isAsked(alert.triggerType) &&
            hasStep(alert, STEP_OUTCOME_PENDING)

    /**
     * The timeline after the senior closes an alert themselves: the `self_cancelled` step, plus
     * [STEP_OUTCOME_PENDING] when this kind of alert asks the question (never SOS).
     */
    /**
     * Writes the self-cancel steps onto the stored alert, re-read under the escalation lock.
     * The prompt holds the copy it was opened with, which can be older than the stored row (a
     * routine signal that joined it, a family step written meanwhile); building on that copy
     * would erase those steps (seen 2026-11-30: a joined screen_idle step lost on "I'm safe").
     */
    suspend fun writeSelfCancelledSteps(alertDao: AlertDao, alertId: Int, triggerType: String, at: Long) {
        escalateLock.withLock {
            val current = alertDao.getById(alertId) ?: return@withLock
            alertDao.updateEscalationSteps(alertId, selfCancelledSteps(current.escalationSteps, triggerType, at))
        }
    }

    fun selfCancelledSteps(existing: String, triggerType: String, at: Long): String {
        val closed = appendStep(existing, "self_cancelled", at)
        return if (OutcomeReasons.isAsked(triggerType)) appendStep(closed, STEP_OUTCOME_PENDING, at) else closed
    }

    /** When the cloud accepted this alert, or null if it has not yet. */
    fun deliveredAt(alert: Alert): Long? {
        val arr = steps(alert.escalationSteps)
        return (0 until arr.length())
            .mapNotNull { arr.optJSONObject(it) }
            .lastOrNull { it.optString("step") == STEP_DELIVERED }
            ?.optString("at")
            ?.toLongOrNull()
    }

    /**
     * Appends one step to a stored alert under the escalation lock, re-reading it first so a
     * step the chain wrote meanwhile is kept. Skipped when [alreadyThere] says the current
     * timeline has it. Used by the detector when another routine signal joins an open alert.
     */
    suspend fun appendStepLocked(
        alertDao: AlertDao,
        alertId: Int,
        step: String,
        at: Long,
        extra: Map<String, String> = emptyMap(),
        alreadyThere: (String) -> Boolean = { false }
    ) {
        escalateLock.withLock {
            val current = alertDao.getById(alertId) ?: return@withLock
            if (alreadyThere(current.escalationSteps)) return@withLock
            alertDao.updateEscalationSteps(alertId, appendStep(current.escalationSteps, step, at, extra))
        }
    }

    /**
     * Appends one entry to the alert's audit timeline (`escalation_steps`). [extra] carries any
     * keys beyond step/at, like `reason`.
     */
    fun appendStep(
        existing: String,
        step: String,
        at: Long,
        extra: Map<String, String> = emptyMap()
    ): String =
        steps(existing)
            .put(
                JSONObject().put("step", step).put("at", at.toString()).also { entry ->
                    extra.forEach { (key, value) -> entry.put(key, value) }
                }
            )
            .toString()

    private fun steps(raw: String): JSONArray = try {
        JSONArray(raw)
    } catch (e: Exception) {
        JSONArray()
    }
}
