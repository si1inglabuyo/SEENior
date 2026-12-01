package com.pup.seenior.detection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate
import java.util.Locale

/**
 * Replays a senior's real days through Layer 1 + Layer 3 ([MedianMadDetector.decide]) and scores
 * the result: "test the system on the data we gathered" for the routine detector.
 *
 * Inputs are the cloud copies exported with tools/routine_replay/export.sql into one folder:
 *  - aggregates.csv  day,time_block,inactivity_duration,screen_idle_duration,sample_count
 *                    (the phone's Daily_Aggregates: the longest still spell and the longest
 *                    screen-off spell in each block, already clipped to the block)
 *  - baselines.csv   day,time_block,feature_name,median,mad,is_seed,is_estimate
 *                    (routine_baseline_history: the fingerprint the phone held that day)
 *  - timing.csv      morning_start,afternoon_start,evening_start,night_start (minutes)
 *  - alerts.csv      day,time_block,trigger_type,z,outcome (what the phone really raised)
 *
 * Why the block maximum is enough: the stillness counters only grow until the senior moves, so
 * a block whose longest spell is over the limit is exactly a block in which some 5-minute poll
 * crossed it. Each block-day and signal is one trial.
 *
 * Run: ROUTINE_REPLAY_DIR="C:/.../data/45" ./gradlew :app:testDebugUnitTest --tests "*RoutineReplayTest*" --rerun
 * Writes routine-replay-results.md into that folder. Skipped without ROUTINE_REPLAY_DIR.
 */
class RoutineReplayTest {

    data class Agg(val day: String, val block: String, val inactivity: Double, val screenIdle: Double, val samples: Int?)
    data class Base(val median: Double, val mad: Double, val seed: Boolean, val estimate: Boolean)
    data class PhoneAlert(val day: String, val block: String, val trigger: String, val z: Double?, val outcome: String)

    data class Trial(
        val day: String, val block: String, val feature: String, val value: Double,
        val base: Base, val decision: MedianMadDetector.Decision, val limit: Double,
        val phoneAlerted: Boolean, val phoneOutcome: String?
    ) {
        val asks get() = decision.verdict == MedianMadDetector.Verdict.ASK
    }

    @Test
    fun `replay real days through the routine detector`() {
        val dirProp = System.getProperty("routine.replay.dir") ?: System.getenv("ROUTINE_REPLAY_DIR")
        assumeTrue("Set ROUTINE_REPLAY_DIR=<folder> to replay a senior's days", !dirProp.isNullOrBlank())
        val dir = File(dirProp!!)
        val report = run(dir)
        File(dir, "routine-replay-results.md").writeText(report)
        println(report)
    }

    /** The trigger type each feature raises, as in MedianMadDetector. */
    private val TRIGGER = mapOf("inactivity_duration" to "inactivity", "screen_idle_duration" to "screen_idle")

    fun run(dir: File): String {
        val aggs = rows(File(dir, "aggregates.csv")).map {
            Agg(it[0], it[1], it[2].toDouble(), it[3].toDouble(), it.getOrNull(4)?.toIntOrNull())
        }
        val bases = rows(File(dir, "baselines.csv")).associate {
            Triple(it[0], it[1], it[2]) to Base(it[3].toDouble(), it[4].toDouble(), it[5].toBoolean(), it[6].toBoolean())
        }
        val t = rows(File(dir, "timing.csv")).first().map { it.toInt() }
        val starts = mapOf("morning" to t[0], "afternoon" to t[1], "evening" to t[2], "night" to t[3])
        val alerts = rows(File(dir, "alerts.csv")).map {
            PhoneAlert(it[0], it[1], it[2], it.getOrNull(3)?.toDoubleOrNull(), it.getOrNull(4).orEmpty())
        }
        val wake = hhmm(starts.getValue("morning"))
        val sleep = hhmm(starts.getValue("night"))

        val trials = mutableListOf<Trial>()
        for (a in aggs) {
            for ((feature, value) in listOf("inactivity_duration" to a.inactivity, "screen_idle_duration" to a.screenIdle)) {
                val base = bases[Triple(a.day, a.block, feature)] ?: continue
                val trigger = TRIGGER.getValue(feature)
                // Layer 3 needs the clock time of the crossing, which a daily summary cannot give;
                // the middle of the block is used (rest expectation 0 by day, 1 at night).
                val mid = (starts.getValue(a.block) + blockLength(a.block, starts) / 2) % 1440
                val rest = FuzzyRiskClassifier.restExpectation(mid, wake, sleep)
                // The screen excuse needs the screen state at the crossing; the block's longest
                // screen-off spell stands in: under 5 minutes means the screen was in use throughout.
                val screenIdle = a.screenIdle.toLong()
                // The block's own false-alarm gate, from the phone's earlier alerts in the same
                // signal and block over the 14 days before this day.
                val d = LocalDate.parse(a.day)
                val evidence = alerts.filter {
                    it.trigger == trigger && it.block == a.block && it.z != null &&
                        LocalDate.parse(it.day).let { ad -> ad.isBefore(d) && !ad.isBefore(d.minusDays(14)) } &&
                        it.outcome in FALSE_ALARM
                }.map { it.z!! }
                val decision = MedianMadDetector.decide(feature, value, base.median, base.mad, screenIdle, rest) {
                    FalseAlarmTolerance.thresholdFor(evidence)
                }
                val phone = alerts.firstOrNull { it.day == a.day && it.block == a.block && it.trigger == trigger }
                trials += Trial(a.day, a.block, feature, value, base, decision,
                    MedianMadDetector.limitSeconds(feature, base.median, base.mad), phone != null, phone?.outcome)
            }
        }
        return render(dir, trials, aggs.size)
    }

    private fun render(dir: File, trials: List<Trial>, blockDays: Int): String {
        fun pct(a: Int, b: Int) = if (b == 0) "n/a" else String.format(Locale.US, "%.1f%%", 100.0 * a / b)
        fun min(s: Double) = String.format(Locale.US, "%.0f min", s / 60)
        fun signal(f: String) = if (f == "inactivity_duration") "Not moving" else "Phone not used"
        fun day(d: String) = LocalDate.parse(d).let {
            it.month.getDisplayName(java.time.format.TextStyle.SHORT, Locale.US) + " " + it.dayOfMonth
        }
        fun cap(b: String) = b.replaceFirstChar { it.uppercase() }
        val order = listOf("morning", "afternoon", "evening", "night")
        val asks = trials.count { it.asks }
        val quiet = trials.size - asks
        val days = trials.groupBy { it.day }
        val daysAsked = days.count { (_, ts) -> ts.any { it.asks } }
        val sorted = trials.map { it.day }.sorted()
        val saved = trials.filter { !it.base.estimate }
        val fair = if (saved.isNotEmpty() && saved.size < trials.size) saved else trials
        fun agree(ts: List<Trial>) = ts.count { it.asks == it.phoneAlerted }
        val sb = StringBuilder()

        sb.appendLine("# Routine test on senior ${dir.name}'s real days")
        sb.appendLine()
        sb.appendLine("${day(sorted.first())} to ${day(sorted.last())}, ${days.size} days.")
        sb.appendLine()
        sb.appendLine("## Summary")
        sb.appendLine()
        sb.appendLine("| | |")
        sb.appendLine("|---|---|")
        sb.appendLine("| Checks run | **${trials.size}** |")
        sb.appendLine("| App would ask the senior | **$asks** |")
        sb.appendLine("| App stays quiet | **$quiet** |")
        sb.appendLine("| False alarm rate | **${pct(asks, trials.size)}** (target: 15% or less) |")
        sb.appendLine("| Days with at least one question | **$daysAsked of ${days.size}** |")
        sb.appendLine("| Matches what the phone really did | **${pct(agree(fair), fair.size)}** (${agree(fair)} of ${fair.size} checks) |")
        sb.appendLine()

        sb.appendLine("## How the test works")
        sb.appendLine()
        sb.appendLine("1. Each day is split into four parts: morning, afternoon, evening and night.")
        sb.appendLine("2. For each part, the test takes two readings: the longest time the senior **did not move**, " +
            "and the longest time the **phone was not used**.")
        sb.appendLine("3. Each reading is given to the app's own detection code (`MedianMadDetector.decide()`), " +
            "together with the routine the phone had learned by that day.")
        sb.appendLine("4. The code answers **ask** (the senior would get \"Are you safe and well?\") or **stay quiet**.")
        sb.appendLine()
        sb.appendLine("One part of one day, for one reading, is one check. No emergency happened on any of these days, " +
            "so the right answer for every check is **stay quiet**. Every \"ask\" is a false alarm.")
        sb.appendLine()

        sb.appendLine("## Why the app stayed quiet")
        sb.appendLine()
        sb.appendLine("| Reason | Checks |")
        sb.appendLine("|---|---|")
        val reason = mapOf(
            MedianMadDetector.Verdict.SAFE_SIDE to "Shorter than usual, nothing to worry about",
            MedianMadDetector.Verdict.BELOW_GATE to "Longer than usual, but within the normal range",
            MedianMadDetector.Verdict.BELOW_RAISED_GATE to "Within the range widened after past false alarms",
            MedianMadDetector.Verdict.SCREEN_IN_USE to "Senior was using the phone",
            MedianMadDetector.Verdict.LOW_RISK to "Judged low risk for that time of day",
        )
        reason.forEach { (v, label) ->
            val n = trials.count { it.decision.verdict == v }
            if (n > 0) sb.appendLine("| $label | $n |")
        }
        sb.appendLine()

        sb.appendLine("## By part of the day")
        sb.appendLine()
        sb.appendLine("| Part of day | Reading | Checks | App would ask | Phone really asked | Asks after about |")
        sb.appendLine("|---|---|---|---|---|---|")
        trials.groupBy { it.block to it.feature }.toSortedMap(compareBy({ order.indexOf(it.first) }, { it.second }))
            .forEach { (k, ts) ->
                val lim = ts.map { it.limit }.sorted()[ts.size / 2]
                sb.appendLine("| ${cap(k.first)} | ${signal(k.second)} | ${ts.size} | ${ts.count { it.asks }} | " +
                    "${ts.count { it.phoneAlerted }} | ${min(lim)} |")
            }
        sb.appendLine()

        sb.appendLine("## Test compared with the phone")
        sb.appendLine()
        sb.appendLine("The phone ran the same code live on those days. This shows whether the test reaches the same answers.")
        if (fair !== trials) {
            sb.appendLine("Counted only on the ${fair.map { it.day }.distinct().size} days where the phone saved its routine that day; " +
                "the routine for earlier days was worked out afterwards.")
        }
        sb.appendLine()
        val b = fair.count { it.asks && it.phoneAlerted }
        val r = fair.count { it.asks && !it.phoneAlerted }
        val p = fair.count { !it.asks && it.phoneAlerted }
        sb.appendLine("| | Phone asked | Phone did not ask |")
        sb.appendLine("|---|---|---|")
        sb.appendLine("| **Test: ask** | $b | $r |")
        sb.appendLine("| **Test: stay quiet** | $p | ${fair.size - b - r - p} |")
        sb.appendLine()

        val byTime = compareBy<Trial>({ it.day }, { order.indexOf(it.block) }, { it.feature })
        val listed = trials.filter { it.asks }.sortedWith(byTime)
        val phoneOnly = trials.filter { !it.asks && it.phoneAlerted }.sortedWith(byTime)
        if (listed.isNotEmpty()) {
            sb.appendLine("## Every time the test would ask")
            sb.appendLine()
            sb.appendLine("| Day | Part of day | Reading | How long | Usual | Score | Phone |")
            sb.appendLine("|---|---|---|---|---|---|---|")
            listed.forEach {
                sb.appendLine("| ${day(it.day)} | ${cap(it.block)} | ${signal(it.feature)} | ${min(it.value)} | ${min(it.base.median)} | " +
                    "${String.format(Locale.US, "%.1f", it.decision.zScore)} | ${if (it.phoneAlerted) "Asked" else "Quiet"} |")
            }
            sb.appendLine()
            sb.appendLine("Score: how far the reading was from the senior's usual. The app asks from 2.5.")
            sb.appendLine("Phone: whether the senior's phone really asked at that time.")
        }
        if (phoneOnly.isNotEmpty()) {
            sb.appendLine()
            sb.appendLine("The phone also asked " + phoneOnly.joinToString("; ") {
                "on ${day(it.day)} ${it.block} (${signal(it.feature).lowercase()}, ${min(it.value)} in that day's summary)"
            } + ", where the test would not.")
        }
        return alignTables(sb.toString())
    }

    /** Pads every markdown table's cells with spaces so the columns line up in the raw file too. */
    private fun alignTables(md: String): String {
        val out = mutableListOf<String>()
        val table = mutableListOf<List<String>>()
        fun flush() {
            if (table.isEmpty()) return
            val widths = IntArray(table.maxOf { it.size }) { c ->
                table.filterNot { isRule(it) }.maxOf { it.getOrElse(c) { "" }.length }.coerceAtLeast(3)
            }
            table.forEach { row ->
                out += row.indices.joinToString(" | ", "| ", " |") { c ->
                    if (isRule(row)) "-".repeat(widths[c]) else row[c].padEnd(widths[c])
                }
            }
            table.clear()
        }
        for (line in md.lines()) {
            if (line.startsWith("|")) table += line.trim().removePrefix("|").removeSuffix("|").split("|").map { it.trim() }
            else { flush(); out += line }
        }
        flush()
        return out.joinToString("\n")
    }

    private fun isRule(row: List<String>) = row.all { it.isNotEmpty() && it.all { ch -> ch == '-' } }

    // ------------------------------------------------------------------------- self-check

    @Test
    fun `a still spell over the limit asks and one under it does not`() {
        val tmp = kotlin.io.path.createTempDirectory("routine").toFile()
        try {
            File(tmp, "timing.csv").writeText("morning_start,afternoon_start,evening_start,night_start\n480,800,1120,0\n")
            File(tmp, "aggregates.csv").writeText("day,time_block,inactivity_duration,screen_idle_duration,sample_count\n" +
                "2026-11-20,afternoon,9000,9000,60\n2026-11-21,afternoon,1500,1500,60\n")
            File(tmp, "baselines.csv").writeText("day,time_block,feature_name,median,mad,is_seed,is_estimate\n" +
                "2026-11-20,afternoon,inactivity_duration,1800,600,false,false\n2026-11-20,afternoon,screen_idle_duration,1800,600,false,false\n" +
                "2026-11-21,afternoon,inactivity_duration,1800,600,false,false\n2026-11-21,afternoon,screen_idle_duration,1800,600,false,false\n")
            File(tmp, "alerts.csv").writeText("day,time_block,trigger_type,z,outcome\n2026-11-20,afternoon,inactivity,8.1,unused_fine\n")
            val report = run(tmp)
            // 9000 s against 1800 + 2.5 / 0.6745 x 600 = 4024 s asks, on both signals; 1500 s is on the safe side.
            assertTrue(report, Regex("""\| App would ask the senior +\| \*\*2\*\* +\|""").containsMatchIn(report))
            assertTrue(report, Regex("""\| \*\*Test: ask\*\* +\| 1 +\| 1 +\|""").containsMatchIn(report))
        } finally {
            tmp.deleteRecursively()
        }
        assertEquals("08:00", hhmm(480))
    }

    // ---------------------------------------------------------------------------- helpers

    private fun rows(f: File): List<List<String>> {
        require(f.isFile) { "missing ${f.name}" }
        return f.readLines().drop(1).filter { it.isNotBlank() }.map { line -> line.split(',').map { it.trim().trim('"') } }
    }

    private fun hhmm(minute: Int) = String.format(Locale.US, "%02d:%02d", minute / 60, minute % 60)

    private fun blockLength(block: String, starts: Map<String, Int>): Int {
        val order = listOf("morning", "afternoon", "evening", "night")
        val next = order[(order.indexOf(block) + 1) % 4]
        return (starts.getValue(next) - starts.getValue(block) + 1440) % 1440
    }

    companion object {
        /** Closed as a false alarm, the evidence FalseAlarmTolerance reads. */
        private val FALSE_ALARM = setOf("unused_fine", "left_behind_fine", "phone_dropped", "other", "self_cancelled", "false_positive", "no_answer_safe")
    }
}
