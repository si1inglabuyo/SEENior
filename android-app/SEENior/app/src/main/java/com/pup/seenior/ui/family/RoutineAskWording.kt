package com.pup.seenior.ui.family

import com.pup.seenior.baseline.SeedBaselineGenerator
import com.pup.seenior.detection.MedianMad
import com.pup.seenior.detection.MedianMadDetector
import com.pup.seenior.network.dto.RoutineRowDto
import com.pup.seenior.network.dto.RoutineTimingDto
import com.pup.seenior.ui.routine.SeniorAsk
import com.pup.seenior.ui.routine.SeniorRoutineText

/**
 * "When the app asks", for the family's Daily routine card (2026-11-30).
 *
 * Per part of the day: after about how long without moving, or without using the phone, the
 * senior's phone asks "Are you safe and well?". Worked out from the median and MAD the card
 * already loads, with the detector's own constants:
 *
 *     limit = median + 2.5 / 0.6745 x max(MAD, 300 s)
 *
 * Always "about": the phone may hold a higher gate after recent false alarms
 * ([com.pup.seenior.detection.FalseAlarmTolerance]), the fuzzy step can stay quiet near waking
 * and bedtime, and the phone checks every 5 minutes. No live stillness count: that is a
 * per-reading figure and stays on the phone (CLAUDE.md section 11).
 *
 * Without pronouns, like the rest of the card, because the app does not know the senior's.
 * Display only: detection never reads any of this.
 */
object RoutineAskWording {

    /** 2.5 / 0.6745, about 3.7: how many MADs of room the app allows above the usual. */
    val ROOM_FACTOR: Double = MedianMadDetector.MODERATE_THRESHOLD / MedianMad.MODIFIED_Z_SCALE

    /** The working behind one limit, for the "?" sheet. Seconds throughout. */
    data class Working(val usual: Double, val spread: Double, val room: Double, val limit: Double)

    fun working(row: RoutineRowDto): Working {
        val floor = SeedBaselineGenerator.MIN_MAD_FLOOR[row.featureName] ?: 0.0
        val spread = maxOf(row.madValue, floor)
        val room = ROOM_FACTOR * spread
        return Working(row.medianValue, spread, room, row.medianValue + room)
    }

    private fun row(rows: List<RoutineRowDto>, feature: String, block: String) =
        rows.firstOrNull { it.featureName == feature && it.timeBlock == block }

    /** The stillness working for [block], or null at night, while learning, or with no row. */
    fun stillWorking(rows: List<RoutineRowDto>, block: String, learned: Boolean): Working? {
        if (block == "night" || !learned) return null
        return row(rows, "inactivity_duration", block)?.let(::working)
    }

    /**
     * The orange box: "The app asks if the senior is safe and well after about 2 hr 19 min
     * without moving, or 2 hr 11 min without using the phone." Null at night (see [nightLine]),
     * while the part of the day is still the setup guess, or when neither row is there.
     */
    fun box(rows: List<RoutineRowDto>, block: String, learned: Boolean, fil: Boolean): String? {
        if (block == "night" || !learned) return null
        val still = row(rows, "inactivity_duration", block)?.let { working(it).limit }
        val idle = row(rows, "screen_idle_duration", block)?.let { working(it).limit }
        fun d(s: Double) = RoutineWording.duration(s, fil)
        return when {
            still != null && idle != null ->
                if (fil) "Itatanong po ng app kung ligtas at maayos ang senior pagkalipas ng mga ${d(still)} na hindi gumagalaw, o ${d(idle)} na hindi ginagamit ang phone."
                else "The app asks if the senior is safe and well after about ${d(still)} without moving, or ${d(idle)} without using the phone."
            still != null ->
                if (fil) "Itatanong po ng app kung ligtas at maayos ang senior pagkalipas ng mga ${d(still)} na hindi gumagalaw."
                else "The app asks if the senior is safe and well after about ${d(still)} without moving."
            idle != null ->
                if (fil) "Itatanong po ng app kung ligtas at maayos ang senior pagkalipas ng mga ${d(idle)} na hindi ginagamit ang phone."
                else "The app asks if the senior is safe and well after about ${d(idle)} without using the phone."
            else -> null
        }
    }

    /**
     * The night's working from the cloud figures and the night's length (night start to morning
     * start, from the phone's block times). Uses the plain 2.5 gate, like the rest of this card,
     * so it is "about". Null while the night is still the setup guess or the times are unknown.
     */
    fun nightWorking(rows: List<RoutineRowDto>, learned: Boolean, timing: RoutineTimingDto?): SeniorAsk.NightWorking? {
        if (!learned || timing == null) return null
        val nightMinutes = ((timing.morningStart - timing.nightStart) % 1440 + 1440) % 1440
        if (nightMinutes == 0) return null
        return SeniorAsk.nightWorking(
            row(rows, "inactivity_duration", "night")?.let { it.medianValue to it.madValue },
            row(rows, "screen_idle_duration", "night")?.let { it.medianValue to it.madValue },
            emptyMap(), nightMinutes * 60L
        )
    }

    fun nightLine(n: SeniorAsk.NightWorking?, fil: Boolean): String {
        val limit = n?.limit
        return when {
            limit == null && fil -> "Hindi po nagtatanong sa karaniwang tulog ng senior. Nag-aalerto pa rin po ang pagkahulog anumang oras."
            limit == null -> "Not asked during the senior's usual sleep. A fall still raises an alert at any hour."
            fil -> "Sa gabi, magtatanong lang po ang app pagkalipas ng mga ${RoutineWording.duration(limit, fil)} na hindi gumagalaw ang senior. Nag-aalerto pa rin po ang pagkahulog anumang oras."
            else -> "At night the app asks only after about ${RoutineWording.duration(limit, fil)} without moving. A fall still raises an alert at any hour."
        }
    }

    fun nightSheetTitle(fil: Boolean) = if (fil) "Bakit iba sa gabi?" else "Why is night different?"

    fun nightSheetIntro(fil: Boolean) =
        if (fil) "Normal po ang hindi paggalaw habang natutulog, kaya sa gabi mas mahaba ang palugit ng app kaysa sa araw. Ang bilang ay nagsisimula sa simula ng gabi ng senior."
        else "Being still is normal during sleep, so at night the app gives much more room than during the day. The count starts when the senior's night begins."

    fun nightSheetLines(n: SeniorAsk.NightWorking, fil: Boolean): List<Pair<String, String>> {
        fun d(s: Double) = RoutineWording.duration(s, fil)
        return listOf(
            (if (fil) "Karaniwang hindi gumagalaw sa gabi" else "Usually still at night") to d(n.usual),
            (if (fil) "Karaniwang pagbabago bawat gabi" else "Nights change by about") to "± ${d(n.spread)}",
            (if (fil) "Haba ng gabi" else "Night lasts") to d(n.nightSeconds.toDouble()),
            (if (fil) "Nagtatanong pagkalipas ng mga" else "Asks after about") to
                (n.limit?.let { d(it) } ?: if (fil) "hindi sa gabi" else "not during the night")
        )
    }

    fun nightSheetNote(fil: Boolean) =
        if (fil) "Nag-aalerto pa rin po ang pagkahulog anumang oras, at gumagana ang SOS kahit kailan."
        else "A fall still raises an alert at any hour, and SOS works at any time."

    fun nowBadge(fil: Boolean) = if (fil) "NGAYON" else "NOW"

    /**
     * The part of the day [minuteOfDay] falls in, from the block start times the phone sent, or
     * null until it has sent them. Night wraps past midnight.
     */
    fun currentBlock(timing: RoutineTimingDto?, minuteOfDay: Int): String? {
        timing ?: return null
        val starts = listOf(
            "morning" to timing.morningStart,
            "afternoon" to timing.afternoonStart,
            "evening" to timing.eveningStart,
            "night" to timing.nightStart
        )
        val m = ((minuteOfDay % 1440) + 1440) % 1440
        // The latest start at or before now; before the earliest start, the latest start of the day (wraps).
        return starts.filter { it.second <= m }.maxByOrNull { it.second }?.first
            ?: starts.maxByOrNull { it.second }?.first
    }

    // ---- the "?" sheet ----

    fun sheetTitle(w: Working, fil: Boolean) =
        if (fil) "Bakit mga ${RoutineWording.duration(w.limit, fil)}?" else "Why about ${RoutineWording.duration(w.limit, fil)}?"

    fun sheetIntro(block: String, fil: Boolean): String {
        val name = SeniorRoutineText.blockName(block, fil).lowercase()
        return if (fil) "Walang iisang limitasyon ang app para sa lahat. Natutunan nito mula sa sariling $name ng senior sa nakaraang 14 na araw kung gaano katagal siyang karaniwang hindi gumagalaw, at kung gaano ito nagbabago bawat araw."
        else "The app does not use one limit for everyone. It learned from the senior's own $name over the last 14 days how long the senior is usually still, and how much that changes from day to day."
    }

    /** The four lines of the working, label to value. */
    fun sheetLines(w: Working, fil: Boolean): List<Pair<String, String>> {
        fun d(s: Double) = RoutineWording.duration(s, fil)
        return listOf(
            (if (fil) "Karaniwang hindi gumagalaw" else "Usually still") to d(w.usual),
            (if (fil) "Karaniwang pagbabago bawat araw" else "Normal day-to-day change") to "± ${d(w.spread)}",
            (if (fil) "Dagdag na palugit ng app" else "Extra room the app allows") to
                "%.1f × %s = %s".format(ROOM_FACTOR, d(w.spread), d(w.room)),
            (if (fil) "Nagtatanong pagkalipas ng mga" else "Asks after about") to d(w.limit)
        )
    }

    fun sheetHowItAsks(fil: Boolean) =
        if (fil) "Nagsisimula ang bilang mula sa huling galaw. Kapag lumampas ito sa limitasyon, tutunog ang phone ng senior at magtatanong ng \"Ligtas po ba kayo? Maayos po ba kayo?\" Kung walang sagot sa loob ng 10 minuto, kayo po ay sasabihan."
        else "The count starts from the last movement. When it passes the limit, the senior's phone rings and asks \"Are you safe and well?\" If there is no answer within 10 minutes, you are told."

    fun sheetWhyAbout(fil: Boolean) =
        if (fil) "Nagbabago po ang limitasyon habang patuloy na natututo ang app. Medyo humahaba ito sa bahagi ng araw kung saan ang mga kamakailang alerto ay minarkahang maling alarma. Hindi ito binibilang habang ginagamit ang phone, o sa oras ng sinabing pag-idlip."
        else "The limit changes as the app keeps learning. It is a little longer in a part of the day where recent alerts were marked as false alarms. It is not counted while the phone is being used, or during a declared nap."

    fun sheetButton(fil: Boolean) = if (fil) "Sige po" else "Got it"
}
