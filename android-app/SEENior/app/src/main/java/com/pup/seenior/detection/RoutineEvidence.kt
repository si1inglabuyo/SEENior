package com.pup.seenior.detection

import com.pup.seenior.database.entities.Alert
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

/**
 * The number behind a Layer 1 (Median-MAD) alert's Medium/High, sent to the cloud with it
 * (`alerts.routine_evidence` / `alert_outcomes.routine_evidence`, migration 0033).
 *
 * `z=2.84;gate=2.50;value=4320;usual=1800;mad=600`
 *
 * - `z`: the alert's Modified Z-Score (0.6745 scale). Medium/High comes from it via Layer 3.
 * - `gate`: the trigger gate in force when it fired: 2.5, or higher in a block raised by
 *   [FalseAlarmTolerance]. Absent on alerts made before the gate was stored (local 16 to 17).
 * - `value` / `usual` / `mad`: what the phone measured, the senior's usual for that block and
 *   how much it varies (effective MAD). Seconds for `inactivity` and `screen_idle`, a 0-1 score
 *   for `movement`. Absent on alerts made before local migration 13 to 14.
 *
 * - `old=1`: raised before 2026-11-16. Its `z` may be on the pre-0.6745 scale (about 1.48x
 *   higher than today's), so read it against the old gates or multiply by 0.6745. Sent as
 *   stored, never converted on the phone, because the exact day each phone changed scale is not
 *   recorded.
 *
 * For an alert another signal joined, these stay the opening signal's figures (the join is
 * its own `signal_joined` step). One summary line per alert, never the reading stream. A record,
 * not a rule: nothing in detection or escalation reads it.
 */
object RoutineEvidence {

    val TRIGGERS = setOf("inactivity", "movement", "screen_idle")

    /**
     * The pilot phones were all on the 0.6745 scale (2026-11-13/14) by the 2026-11-16 pilot
     * start; an alert before this moment is marked `old=1` because its score may not be.
     */
    private val OLD_SCALE_BEFORE: Long = LocalDate.of(2026, 11, 16)
        .atStartOfDay(ZoneId.of("Asia/Manila")).toInstant().toEpochMilli()

    fun encode(alert: Alert): String? {
        if (alert.triggerType !in TRIGGERS) return null
        val z = alert.deviationScore ?: return null
        val parts = mutableListOf("z=${fmt(z)}")
        alert.gateValue?.takeIf { !it.isNaN() }?.let { parts += "gate=${fmt(it)}" }
        val decimals = if (alert.triggerType == "movement") 3 else 0
        alert.readingValue?.let { parts += "value=${fmt(it, decimals)}" }
        alert.usualValue?.let { parts += "usual=${fmt(it, decimals)}" }
        alert.usualSpread?.let { parts += "mad=${fmt(it, decimals)}" }
        if (alert.triggeredAt < OLD_SCALE_BEFORE) parts += "old=1"
        return parts.joinToString(";")
    }

    private fun fmt(value: Double, decimals: Int = 2): String =
        String.format(Locale.US, "%.${decimals}f", kotlin.math.abs(value))
}
