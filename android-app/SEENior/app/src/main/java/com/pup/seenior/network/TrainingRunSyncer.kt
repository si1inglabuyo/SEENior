package com.pup.seenior.network

import android.content.Context
import android.util.Log
import com.pup.seenior.database.SeniorAppDatabase
import com.pup.seenior.detection.IsolationForestDetector
import com.pup.seenior.network.dto.TrainingRunSyncRequest

/**
 * Sends each nightly Isolation Forest training run to the cloud (`ml_training_runs`, migration
 * 0036): the seed, the number of training rows, and the model version. The trees are never sent;
 * they are rebuilt from the seed and the training rows, so a past forest can be replayed.
 *
 * Rides the heartbeat like [IsolationForestSyncer]. The first time it runs, it sends the whole
 * backlog on the phone (the backfill). After that it sends only when the set of runs changes. The
 * cloud stores each seed once, so a repeated send is harmless. Never throws.
 *
 * Per-run metadata, not behavioural data (CLAUDE.md section 11 is not amended for it).
 */
object TrainingRunSyncer {

    private const val TAG = "TrainingRunSyncer"
    private const val PREFS = "training_run_sync"

    /** The cloud accepts at most this many runs in one request. */
    private const val CHUNK = 500

    suspend fun syncIfChanged(context: Context, db: SeniorAppDatabase) {
        try {
            val senior = db.seniorDao().getOnboardedSenior() ?: return
            val onboarding = db.seniorOnboardingDao().getBySeniorId(senior.seniorId) ?: return
            val runs = db.mlModelMetadataDao().getAllOfType(IsolationForestDetector.MODEL_TYPE)
            if (runs.isEmpty()) return

            val payload = TrainingRunPayload.build(
                runs = runs,
                aggregates = db.dailyAggregateDao().getAllOnce(senior.seniorId),
                onboarding = onboarding
            )
            if (payload.isEmpty()) return

            val signature = payload
                .joinToString("|") { "${it.seed}:${it.trainingRows}:${it.modelVersion}" }
                .hashCode()
                .toString()
            val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            SeniorCloudSync(db).withCachedSyncId { syncId ->
                val key = "sent_$syncId"
                if (prefs.getString(key, null) != signature) {
                    payload.chunked(CHUNK).forEach { chunk ->
                        RetrofitClient.api.syncTrainingRuns(syncId, TrainingRunSyncRequest(chunk))
                    }
                    prefs.edit().putString(key, signature).apply()
                    Log.i(TAG, "Training runs sent (${payload.size} runs)")
                }
            }
        } catch (e: Exception) {
            Log.i(TAG, "Training runs not delivered (${e.javaClass.simpleName})")
        }
    }
}
