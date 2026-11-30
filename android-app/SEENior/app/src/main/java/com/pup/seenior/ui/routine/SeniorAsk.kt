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

    // ---------------------------------------------------------------- night

    /**
     * The night's working. At night the fuzzy step treats stillness as expected, so only an
     * extreme reading asks (Medium); [limit] is the stillness at which that first happens, found
     * by stepping [MedianMadDetector.decide] with full night rest, or null when the senior's night
     * ends first (stillness is counted from the start of the night, so it can never get there).
     */
    data class NightWorking(val usual: Double, val spread: Double, val limit: Double?, val nightSeconds: Long)

    /** Rest expectation for the whole night block (FuzzyRiskClassifier.restExpectation = 1.0 there). */
    private const val NIGHT_REST = 1.0
    private const val STEP_SECONDS = 60.0

    /** The first reading of [feature] at which the detector asks at night, within [nightSeconds]. */
    fun nightAskAt(feature: String, median: Double, mad: Double, gate: Double, nightSeconds: Long): Double? {
        var x = median
        while (x <= nightSeconds) {
            // Stillness alone: the screen is taken as unused, as it would be during sleep.
            val idle = if (feature == "screen_idle_duration") x.toLong() else Long.MAX_VALUE / 2
            val v = MedianMadDetector.decide(feature, x, median, mad, idle, NIGHT_REST) { gate }.verdict
            if (v == MedianMadDetector.Verdict.ASK) return x
            x += STEP_SECONDS
        }
        return null
    }

    /**
     * The night working from the stillness and untouched-phone figures (median, MAD) of the
     * night block. The earlier of the two asks; usual and spread are stillness's. Null without a
     * stillness figure.
     */
    fun nightWorking(
        still: Pair<Double, Double>?,
        idle: Pair<Double, Double>?,
        gates: Map<String, Double>,
        nightSeconds: Long
    ): NightWorking? {
        still ?: return null
        val floor = SeedBaselineGenerator.MIN_MAD_FLOOR["inactivity_duration"] ?: 1.0
        val stillAt = nightAskAt("inactivity_duration", still.first, still.second,
            gates["inactivity"] ?: MedianMadDetector.MODERATE_THRESHOLD, nightSeconds)
        val idleAt = idle?.let {
            nightAskAt("screen_idle_duration", it.first, it.second,
                gates["screen_idle"] ?: MedianMadDetector.MODERATE_THRESHOLD, nightSeconds)
        }
        val limit = listOfNotNull(stillAt, idleAt).minOrNull()
        return NightWorking(still.first, still.second.coerceAtLeast(floor), limit, nightSeconds)
    }

    /** The same, from the phone's own Baseline rows for the night block. */
    fun nightWorking(baseline: List<Baseline>, gates: Map<String, Double>, nightSeconds: Long): NightWorking? {
        fun row(feature: String) = baseline.firstOrNull { it.featureName == feature && it.timeBlock == "night" }
        return nightWorking(
            row("inactivity_duration")?.let { it.medianValue to it.madValue },
            row("screen_idle_duration")?.let { it.medianValue to it.madValue },
            gates, nightSeconds
        )
    }

    /** The night line: never asked during the usual sleep, or only after a long stillness. */
    fun nightLine(n: NightWorking?, fil: Boolean): String {
        val limit = n?.limit
        return when {
            limit == null && fil -> "Hindi po kayo tatanungin sa karaniwan ninyong tulog. Nag-aalerto pa rin po ang pagkahulog anumang oras."
            limit == null -> "Not asked during your usual sleep. A fall still raises an alert at any hour."
            fil -> "Sa gabi, magtatanong lang po ang app pagkalipas ng mga ${d(limit, fil)} na hindi kayo gumagalaw. Nag-aalerto pa rin po ang pagkahulog anumang oras."
            else -> "At night the app asks only after about ${d(limit, fil)} without moving. A fall still raises an alert at any hour."
        }
    }

    fun nightSheetTitle(fil: Boolean) = if (fil) "Bakit iba sa gabi?" else "Why is night different?"

    fun nightSheetIntro(fil: Boolean) =
        if (fil) "Normal po ang hindi paggalaw habang natutulog, kaya sa gabi mas mahaba ang palugit ng app kaysa sa araw. Ang bilang ay nagsisimula sa simula ng inyong gabi."
        else "Being still is normal while you sleep, so at night the app gives much more room than during the day. The count starts when your night begins."

    fun nightSheetLines(n: NightWorking, fil: Boolean): List<Pair<String, String>> = listOf(
        (if (fil) "Karaniwan kayong hindi gumagalaw sa gabi nang" else "You are usually still at night for") to d(n.usual, fil),
        (if (fil) "Nagbabago ang inyong gabi nang mga" else "Your nights change by about") to d(n.spread, fil),
        (if (fil) "Haba ng inyong gabi" else "Your night lasts") to d(n.nightSeconds.toDouble(), fil),
        (if (fil) "Magtatanong ang app pagkalipas ng" else "The app asks after") to
            (n.limit?.let { d(it, fil) } ?: if (fil) "hindi sa gabi" else "not during the night")
    )

    fun nightSheetNote(fil: Boolean) =
        if (fil) "Nag-aalerto pa rin po ang pagkahulog anumang oras, at gumagana ang SOS kahit kailan."
        else "A fall still raises an alert at any hour, and SOS works at any time."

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
