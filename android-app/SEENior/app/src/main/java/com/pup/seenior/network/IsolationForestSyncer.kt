package com.pup.seenior.network

import android.content.Context
import android.util.Log
import com.pup.seenior.database.SeniorAppDatabase
import com.pup.seenior.database.entities.DailyAggregate
import com.pup.seenior.detection.AggregateFeatures
import com.pup.seenior.detection.IsolationForestFeatureBackfill
import com.pup.seenior.detection.IsolationForestDetector
import com.pup.seenior.network.dto.IsolationForestScoreDto
import com.pup.seenior.network.dto.IsolationForestSyncRequest
import java.time.LocalDate

/**
 * Sends every scored block-day's Isolation Forest result to the cloud (`isolation_forest_scores`,
 * migration 0034), so the team can show from the database how Layer 2 judged each part of the day:
 * the score, the threshold in force, whether it flagged, and the six one-sided z-scores the forest
 * saw. Ordinary days go too, not only flagged ones.
 *
 * This is per-day behavioural data leaving the phone (CLAUDE.md §11, amendment of 2026-12-01).
 * The raw `Daily_Aggregates` values and `Sensor_Data` still stay; only the z-scores against the
 * senior's own baseline and the score are sent. Rides the heartbeat like [SamplingSyncer], with a
 * signature so it uploads only when something changed. Never throws.
 */
object IsolationForestSyncer {

    private const val TAG = "IsolationForestSyncer"
    private const val PREFS = "isolation_forest_sync"

    /** What the cloud keeps. */
    const val DAYS = 30L

    suspend fun syncIfChanged(context: Context, db: SeniorAppDatabase) {
        try {
            val senior = db.seniorDao().getOnboardedSenior() ?: return
            val dao = db.dailyAggregateDao()
            backfillFeatures(db, senior.seniorId)
            val scores = build(dao.getAllOnce(senior.seniorId), LocalDate.now())
            if (scores.isEmpty()) return

            val signature = signatureOf(scores)
            val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            SeniorCloudSync(db).withCachedSyncId { syncId ->
                val key = "sent_$syncId"
                if (prefs.getString(key, null) != signature) {
                    RetrofitClient.api.syncIsolationForest(syncId, IsolationForestSyncRequest(scores))
                    prefs.edit().putString(key, signature).apply()
                    Log.i(TAG, "Isolation Forest scores sent (${scores.size} block-days)")
                }
            }
        } catch (e: Exception) {
            Log.i(TAG, "Isolation Forest scores not delivered (${e.javaClass.simpleName})")
        }
    }

    /**
     * Works out, once, the features of blocks scored before the phone kept them, against the
     * baseline copy of the night each was scored ([IsolationForestFeatureBackfill]). Cheap after
     * the first run: it only touches rows still missing features.
     */
    private suspend fun backfillFeatures(db: SeniorAppDatabase, seniorId: Int) {
        val dao = db.dailyAggregateDao()
        val aggregates = dao.getAllOnce(seniorId)
        if (aggregates.none { it.isolationForestScore != null && it.isolationForestFeatures == null }) return
        val history = db.baselineHistoryDao().since(seniorId, "0000-01-01")
        val filled = IsolationForestFeatureBackfill.compute(aggregates, history)
        filled.forEach { (id, features) -> dao.fillIsolationForestFeatures(id, features) }
        if (filled.isNotEmpty()) Log.i(TAG, "Worked out features for ${filled.size} older block-days")
    }

    /**
     * One entry per scored block-day in the last [DAYS] days, oldest first. Unscored blocks (too
     * thin to judge, or not yet run) are left out. Features are null on rows scored before they
     * were kept (local v18).
     */
    internal fun build(aggregates: List<DailyAggregate>, today: LocalDate): List<IsolationForestScoreDto> {
        val earliest = today.minusDays(DAYS).toString()
        val threshold = IsolationForestDetector.THRESHOLD
        return aggregates
            .filter { it.isolationForestScore != null && it.date >= earliest }
            .map { a ->
                val score = a.isolationForestScore!!
                val f = AggregateFeatures.decode(a.isolationForestFeatures)
                IsolationForestScoreDto(
                    day = a.date,
                    timeBlock = a.timeBlock,
                    score = score,
                    threshold = threshold,
                    flagged = score >= threshold,
                    zMovement = f?.get("mov"),
                    zInactivity = f?.get("inact"),
                    zScreenIdle = f?.get("idle"),
                    zUnlocks = f?.get("unlock"),
                    zSteps = f?.get("steps"),
                    isCharging = f?.get("chg")?.let { it >= 0.5 },
                    featuresEstimated = AggregateFeatures.isEstimated(a.isolationForestFeatures)
                )
            }
            .sortedWith(compareBy({ it.day }, { it.timeBlock }))
    }

    internal fun signatureOf(scores: List<IsolationForestScoreDto>): String =
        scores.joinToString("|") { "${it.day}:${it.timeBlock}:${it.score}:${it.zMovement}:${it.zInactivity}:${it.featuresEstimated}:${it.threshold}" }
            .hashCode()
            .toString()
}
