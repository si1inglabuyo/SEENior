package com.pup.seenior.ui.routine

import com.pup.seenior.baseline.SeedBaselineGenerator
import com.pup.seenior.database.entities.Baseline
import com.pup.seenior.detection.MedianMadDetector

/**
 * "When the app asks", on the senior's own My routine screen (2026-11-30).
 *
 * Per part of the day: after how long without moving, or without using the phone, the app asks
 * "Are you safe and well?". Unlike the family card this uses the phone's real gate, including
 * any raise earned from recent false alarms ([com.pup.seenior.detection.FalseAlarmTolerance]),
 * through [MedianMadDetector.limitSeconds], the same formula as [MedianMadDetector.decide].
 * Still "about" in one case only: near waking and bedtime the fuzzy step can stay quiet past it.
 * Nothing here leaves the phone. Display only: detection never reads it.
 */
object SeniorAsk {

    /** The working behind one limit. Seconds; [gate] is the z-score gate in force (2.5 or raised). */
    data class Working(val usual: Double, val spread: Double, val limit: Double, val gate: Double) {
        val room: Double get() = limit - usual
        val raised: Boolean get() = gate > MedianMadDetector.MODERATE_THRESHOLD
    }

    data class Ask(val block: String, val still: Working?, val idle: Working?, val napHere: Boolean)

    fun working(row: Baseline, gate: Double): Working {
        val floor = SeedBaselineGenerator.MIN_MAD_FLOOR[row.featureName] ?: 1.0
        return Working(
            usual = row.medianValue,
            spread = row.madValue.coerceAtLeast(floor),
            limit = MedianMadDetector.limitSeconds(row.featureName, row.medianValue, row.madValue, gate),
            gate = gate
        )
    }

    /**
     * The limits for [block], or null at night (not asked while asleep). [gates] maps a trigger
     * type (`inactivity`, `screen_idle`) to the gate in force for this block; missing means 2.5.
     */
    fun ask(block: String, baseline: List<Baseline>, gates: Map<String, Double>, napHere: Boolean): Ask? {
        if (block == "night") return null
        fun row(feature: String) = baseline.firstOrNull { it.featureName == feature && it.timeBlock == block }
        val still = row("inactivity_duration")?.let { working(it, gates["inactivity"] ?: MedianMadDetector.MODERATE_THRESHOLD) }
        val idle = row("screen_idle_duration")?.let { working(it, gates["screen_idle"] ?: MedianMadDetector.MODERATE_THRESHOLD) }
        if (still == null && idle == null) return null
        return Ask(block, still, idle, napHere)
    }

    /** True when the declared nap starts inside [window]. */
    fun napInWindow(window: SeniorRoutineModel.Window, hasNap: Boolean, napTime: String?): Boolean {
        if (!hasNap || napTime.isNullOrBlank()) return false
        val nap = runCatching { SeedBaselineGenerator.parseToMinuteOfDay(napTime) }.getOrNull() ?: return false
        val offset = ((nap - window.startMinute) % 1440 + 1440) % 1440
        return offset < window.durationMinutes
    }

    // ---------------------------------------------------------------- words

    private fun d(seconds: Double, fil: Boolean) = SeniorRoutineText.duration(seconds.toLong(), fil)

    /** "The app asks after 2 hr 19 min without moving, or 2 hr 11 min without using your phone." */
    fun line(a: Ask, fil: Boolean): String {
        val still = a.still?.let { d(it.limit, fil) }
        val idle = a.idle?.let { d(it.limit, fil) }
        val core = when {
            still != null && idle != null ->
                if (fil) "Magtatanong po ang app pagkalipas ng $still na hindi kayo gumagalaw, o $idle na hindi ginagamit ang phone."
                else "The app asks after $still without moving, or $idle without using your phone."
            still != null ->
                if (fil) "Magtatanong po ang app pagkalipas ng $still na hindi kayo gumagalaw."
                else "The app asks after $still without moving."
            else ->
                if (fil) "Magtatanong po ang app pagkalipas ng $idle na hindi ginagamit ang phone."
                else "The app asks after $idle without using your phone."
        }
        if (!a.napHere) return core
        return core + if (fil) " Hindi po sa oras ng inyong pag-idlip." else " Not during your nap."
    }

    fun nightLine(fil: Boolean) =
        if (fil) "Hindi po kayo tatanungin habang natutulog. Nag-aalerto pa rin po ang pagkahulog anumang oras."
        else "Not asked while you sleep. A fall still raises an alert at any hour."

    fun sheetTitle(w: Working, fil: Boolean) =
        if (fil) "Bakit ${d(w.limit, fil)}?" else "Why ${d(w.limit, fil)}?"

    fun sheetIntro(block: String, fil: Boolean): String {
        val name = SeniorRoutineText.blockName(block, fil).lowercase()
        return if (fil) "Natutunan ng app ang sarili ninyong $name. Hindi po kayo ikinukumpara sa iba."
        else "The app learned your own ${name}s. It does not compare you with anyone else."
    }

    /** The four lines of the working, label to value. */
    fun sheetLines(block: String, w: Working, fil: Boolean): List<Pair<String, String>> {
        val name = SeniorRoutineText.blockName(block, fil).lowercase()
        return listOf(
            (if (fil) "Karaniwan kayong hindi gumagalaw nang" else "You are usually still for") to d(w.usual, fil),
            (if (fil) "Nagbabago ang inyong $name nang mga" else "Your ${name}s change by about") to d(w.spread, fil),
            (if (fil) "Dagdag na palugit ng app" else "Extra room the app gives you") to d(w.room, fil),
            (if (fil) "Magtatanong ang app pagkalipas ng" else "The app asks after") to d(w.limit, fil)
        )
    }

    /** Only when this part of the day earned a raised gate from recent false alarms. */
    fun sheetRaisedNote(fil: Boolean) =
        if (fil) "Medyo mas mahaba po ito ngayon, dahil sinabi ninyong hindi kailangan ang mga kamakailang alerto sa bahaging ito ng araw."
        else "It is a little longer now, because you said recent alerts in this part of the day were not needed."

    /** [livesAlone] picks who is told; the barangay works only during duty hours (CLAUDE.md section 7). */
    fun sheetHowItAsks(livesAlone: Boolean, fil: Boolean): String {
        val who = when {
            livesAlone && fil -> "sasabihan ang barangay (tumutugon sila sa oras ng kanilang tungkulin)"
            livesAlone -> "the barangay is told (it responds during its duty hours)"
            fil -> "sasabihan ang inyong pamilya"
            else -> "your family is told"
        }
        return if (fil) "Kapag nagtanong ito, tutunog ang inyong phone. Pindutin ang \"Ligtas po ako\" at walang ibang sasabihan. Kung hindi kayo sumagot sa loob ng 10 minuto, $who."
        else "When it asks, your phone rings. Tap \"I'm safe\" and nobody else is told. If you do not answer within 10 minutes, $who."
    }

    fun sheetPhoneNote(fil: Boolean) =
        if (fil) "Ang paggamit ng phone ay itinuturing na gising kayo. Malapit sa oras ng paggising at pagtulog, maaaring maghintay pa nang kaunti ang app."
        else "Using your phone counts as being awake. Near waking and bedtime, the app may wait a little longer."

    fun sheetButton(fil: Boolean) = if (fil) "Naiintindihan ko po" else "I understand"
}
