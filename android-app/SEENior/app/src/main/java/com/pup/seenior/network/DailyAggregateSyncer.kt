package com.pup.seenior.network

import android.content.Context
import android.util.Log
import com.pup.seenior.database.SeniorAppDatabase
import com.pup.seenior.database.entities.DailyAggregate
import com.pup.seenior.database.entities.SeniorOnboarding
import com.pup.seenior.detection.AggregateFeatures
import com.pup.seenior.network.dto.DailyAggregateDto
import com.pup.seenior.network.dto.DailyAggregateSyncRequest
import java.time.LocalDate

/**
 * Sends the phone's per-day summaries (`Daily_Aggregates`) to the cloud table `daily_aggregates`
 * (migration 0035), so the team can show from the database the exact days the Routine Fingerprint
 * was learned from: movement score, longest still spell, longest screen-off spell, unlocks and
 * steps per time block, plus charging, the readings behind them, and whether the block was full
 * enough to be used in the baseline (the same [AggregateFeatures.isUsable] rule the baseline uses).
 *
 * This is per-day behavioural data leaving the phone (CLAUDE.md §11, amendment of 2026-12-01).
 * `Sensor_Data` (the 5-minute readings) still stays. Rides the heartbeat like [SamplingSyncer],
 * with a signature so it uploads only when something changed. Never throws.
 */
object DailyAggregateSyncer {

    private const val TAG = "DailyAggregateSyncer"
    private const val PREFS = "daily_aggregate_sync"

    /** What the cloud keeps. */
    const val DAYS = 90L

    suspend fun syncIfChanged(context: Context, db: SeniorAppDatabase) {
        try {
            val senior = db.seniorDao().getOnboardedSenior() ?: return
            val onboarding = db.seniorOnboardingDao().getBySeniorId(senior.seniorId)
            val rows = build(db.dailyAggregateDao().getAllOnce(senior.seniorId), onboarding, LocalDate.now())
            if (rows.isEmpty()) return

            val signature = signatureOf(rows)
            val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            SeniorCloudSync(db).withCachedSyncId { syncId ->
                val key = "sent_$syncId"
                if (prefs.getString(key, null) != signature) {
                    RetrofitClient.api.syncDailyAggregates(syncId, DailyAggregateSyncRequest(rows))
                    prefs.edit().putString(key, signature).apply()
                    Log.i(TAG, "Daily summaries sent (${rows.size} block-days)")
                }
            }
        } catch (e: Exception) {
            // INFO, not WARN: being offline, or having no cloud id yet, is ordinary.
            Log.i(TAG, "Daily summaries not delivered (${e.javaClass.simpleName})")
        }
    }

    /**
     * One entry per block-day in the last [DAYS] days, oldest first. If a block-day was rolled up
     * twice, the newest row wins. Without onboarding hours nothing can be judged usable, so every
     * row is sent as not used rather than guessed.
     */
    internal fun build(
        aggregates: List<DailyAggregate>,
        onboarding: SeniorOnboarding?,
        today: LocalDate
    ): List<DailyAggregateDto> {
        val earliest = today.minusDays(DAYS).toString()
        return aggregates
            .filter { it.date >= earliest }
            .groupBy { it.date to it.timeBlock }
            .values
            .map { same -> same.maxBy { it.aggregateId } }
            .map { a ->
                DailyAggregateDto(
                    day = a.date,
                    timeBlock = a.timeBlock,
                    movementScore = a.avgMovementScore.coerceIn(0.0, 1.0),
                    inactivityDuration = a.totalInactivityDuration,
                    screenIdleDuration = a.avgScreenIdleDuration,
                    screenUnlockCount = a.totalScreenUnlocks,
                    stepCount = a.totalSteps,
                    isChargingMajority = a.isChargingMajority,
                    sampleCount = a.sampleCount,
                    usedInBaseline = onboarding != null && AggregateFeatures.isUsable(a, onboarding)
                )
            }
            .sortedWith(compareBy({ it.day }, { it.timeBlock }))
    }

    internal fun signatureOf(rows: List<DailyAggregateDto>): String =
        rows.joinToString("|") {
            "${it.day}:${it.timeBlock}:${it.movementScore}:${it.inactivityDuration}:${it.screenIdleDuration}:" +
                "${it.screenUnlockCount}:${it.stepCount}:${it.sampleCount}:${it.usedInBaseline}"
        }
            .hashCode()
            .toString()
}
