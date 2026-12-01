package com.pup.seenior.detection

import java.io.File
import java.util.Locale
import kotlin.math.sqrt

/**
 * Replays recorded CSVs through the production [FallDetector] and scores it against labels.
 *
 * Pure Kotlin on purpose (no JUnit, no Android), so it runs two ways:
 *  - inside the unit tests: [RecordedFallReplayTest] with REPLAY_DIR set;
 *  - standalone, when the app does not build: compile FallDetector.kt, FallEvidence.kt,
 *    FallTrace.kt and this file with kotlinc and call [main]. See docs/evidence/how-to-replay-recordings.md.
 *
 * Input: the recorder's CSVs (Pre-fall recordings and FALLCHECK_ attempts) or phyphox exports,
 * searched recursively. Columns are found by name: "Time (s)", "Absolute acceleration" (or x/y/z),
 * "Absolute rotation" (or gyroscope x/y/z). A file with no gyroscope column is replayed with
 * requireRotation = false, as the app does on a phone without a gyroscope, and is flagged.
 *
 * Labels, first match wins:
 *  1. labels.csv in the folder: `file,case` per line (file name without folder). case is a
 *     volunteer-sheet code (1a-1i falls; 2a-4g not falls), a checklist code (D1-D5 falls; A, B, C,
 *     E not falls), FALL, NOT_FALL, or SKIP.
 *  2. The file name: walk-test activity codes (WALK..., REST..., SITHAND, CHAIRSTAND, BEDLIE) are
 *     not falls; a checklist prefix like `A_hand-to-tile_03` or `D2_backward_01` is read as above.
 *  3. Anything else is listed as unlabelled and not counted.
 *
 * Each file is one trial: the verdict is whether the detector confirmed a fall anywhere in it,
 * using a fresh detector with production thresholds (no [FallTolerance] raise).
 */
object FallReplay {

    enum class Truth { FALL, NOT_FALL }

    class Recording(
        val name: String,
        val timesS: FloatArray,
        val magnitude: FloatArray,
        /** Null entries are rows before the gyroscope's first reading; null array means no gyroscope. */
        val rotation: Array<Float?>?
    )

    data class Verdict(
        val confirmed: Boolean,
        /** How far the closest attempt got, in plain words. */
        val furthest: String,
        val evidence: FallEvidence?,
        val hz: Double,
        val seconds: Double,
        /** Largest acceleration in the file, m/s², to show how close it came to the 25.0 impact gate. */
        val peak: Float,
        /** Longest run below the free-fall line, ms. */
        val longestWeightlessMs: Long
    )

    data class Row(
        val file: String,
        val case: String,
        val truth: Truth,
        val verdict: Verdict,
        val hasGyro: Boolean,
        /** The phone's own verdict, read off a FALLCHECK_ file name; null when not one. */
        val liveConfirmed: Boolean?
    )

    class Result(val rows: List<Row>, val unlabelled: List<String>, val unreadable: List<String>, val report: String)

    /** Replays every CSV under [dir] and writes the report to [out]. */
    fun run(dir: File, out: File, exclude: Set<String> = emptySet()): Result {
        val labels = readLabels(File(dir, "labels.csv"))
        val files = dir.walkTopDown()
            .filter { it.isFile && it.extension.equals("csv", true) && !it.name.equals("labels.csv", true) }
            .filter { it.name !in exclude }
            .distinctBy { it.name }
            .sortedBy { it.name }
            .toList()

        val rows = mutableListOf<Row>()
        val unlabelled = mutableListOf<String>()
        val unreadable = mutableListOf<String>()
        for (f in files) {
            val case = labels[f.name] ?: caseFromName(f.name)
            if (case == null) { unlabelled += f.name; continue }
            if (case.equals("SKIP", true)) continue
            val truth = truthOf(case)
            if (truth == null) { unlabelled += "${f.name} (unknown case '$case')"; continue }
            val rec = try { load(f) } catch (e: Exception) { unreadable += "${f.name}: ${e.message}"; continue }
            rows += Row(f.name, case.uppercase(Locale.US), truth, replay(rec), rec.rotation != null, liveVerdict(f.name))
        }
        val report = render(dir, rows, unlabelled, unreadable, exclude)
        out.parentFile?.mkdirs()
        out.writeText(report)
        return Result(rows, unlabelled, unreadable, report)
    }

    fun replay(rec: Recording, config: FallDetector.Config = FallDetector.Config(requireRotation = rec.rotation != null)): Verdict {
        val trace = mutableListOf<String>()
        val detector = FallDetector(config) { trace += it }
        var confirmed = false
        var evidence: FallEvidence? = null
        val t0 = rec.timesS.firstOrNull() ?: 0f
        var peak = 0f
        var run = 0f
        var longest = 0f
        for (i in rec.timesS.indices) {
            val nanos = ((rec.timesS[i] - t0) * 1e9).toLong()
            rec.rotation?.get(i)?.let { detector.onRotation(nanos, it) }
            val m = rec.magnitude[i]
            peak = maxOf(peak, m)
            // Each reading below the line counts for the time until the next one (one sample period).
            val dt = if (i + 1 < rec.timesS.size) rec.timesS[i + 1] - rec.timesS[i] else 0f
            if (m <= config.freeFallMax) {
                run += dt
                longest = maxOf(longest, run)
            } else run = 0f
            if (detector.onAcceleration(nanos, m) && !confirmed) {
                confirmed = true
                evidence = detector.lastEvidence
            }
        }
        val span = (rec.timesS.lastOrNull() ?: 0f) - t0
        val hz = if (span > 0) (rec.timesS.size - 1) / span.toDouble() else 0.0
        return Verdict(confirmed, if (confirmed) "confirmed" else furthest(trace), evidence, hz, span.toDouble(),
            peak, (longest * 1000).toLong())
    }

    /** The attempt that got furthest, in gate order free fall -> impact -> stillness -> rotation. */
    private fun furthest(trace: List<String>): String {
        if (trace.none { it.startsWith("1/4 free fall begins") }) return "never weightless (no free fall)"
        val ranked = listOf(
            "gate 3" to "stopped at rotation (fell flat)",
            "gate 4" to "stopped at stillness (moved within 9.5 s)",
            "gate 2" to "stopped at impact (too soft)",
            "gate 1" to "stopped at free fall (too short)",
            "weightless for" to "stopped: weightless too long",
        )
        for ((key, words) in ranked) if (trace.any { it.startsWith("ABANDONED") && it.contains(key) }) return words
        return "in progress when the recording ended"
    }

    fun readLabels(f: File): Map<String, String> {
        if (!f.isFile) return emptyMap()
        return f.readLines().mapNotNull { line ->
            val parts = line.split(',').map { it.trim().trim('"') }
            if (parts.size < 2 || parts[0].isBlank() || parts[0].equals("file", true)) null
            else parts[0] to parts[1]
        }.toMap()
    }

    // ------------------------------------------------------------------------------- report

    private fun render(dir: File, rows: List<Row>, unlabelled: List<String>, unreadable: List<String>, exclude: Set<String>): String {
        val tp = rows.count { it.truth == Truth.FALL && it.verdict.confirmed }
        val fn = rows.count { it.truth == Truth.FALL && !it.verdict.confirmed }
        val fp = rows.count { it.truth == Truth.NOT_FALL && it.verdict.confirmed }
        val tn = rows.count { it.truth == Truth.NOT_FALL && !it.verdict.confirmed }
        fun pct(a: Int, b: Int) = if (b == 0) "n/a (no trials)" else String.format(Locale.US, "%.1f%% (%d of %d)", 100.0 * a / b, a, b)
        fun f1(v: Float?) = v?.let { String.format(Locale.US, "%.1f", it) } ?: "-"
        val minutes = rows.sumOf { it.verdict.seconds } / 60.0

        val sb = StringBuilder()
        sb.appendLine("# Fall detection replay on recorded data")
        sb.appendLine()
        sb.appendLine("Folder: `${dir.name}`. ${rows.size} recordings, ${String.format(Locale.US, "%.1f", minutes)} minutes in all. " +
            "Detector: production `FallDetector.Config()` (free fall ≤ 3.0 m/s² for 100-2000 ms, impact ≥ 25.0 m/s², " +
            "stillness 8 s after a 1.5 s settle, rotation ≥ 2.0 rad/s), fresh per file, no tolerance raise. One file = one trial.")
        sb.appendLine()
        sb.appendLine("## Confusion matrix")
        sb.appendLine()
        sb.appendLine("| | Detector: fall | Detector: no fall |")
        sb.appendLine("|---|---|---|")
        sb.appendLine("| **Real fall** | $tp (TP) | $fn (FN) |")
        sb.appendLine("| **Not a fall** | $fp (FP) | $tn (TN) |")
        sb.appendLine()
        sb.appendLine("| Measure | Value | Target (§10) |")
        sb.appendLine("|---|---|---|")
        sb.appendLine("| Accuracy | ${pct(tp + tn, rows.size)} | ≥ 85% |")
        sb.appendLine("| False-positive rate, FP / (FP + TN) | ${pct(fp, fp + tn)} | ≤ 15% |")
        sb.appendLine("| Recall (sensitivity), TP / (TP + FN) | ${pct(tp, tp + fn)} | |")
        sb.appendLine("| Specificity, TN / (TN + FP) | ${pct(tn, tn + fp)} | |")
        sb.appendLine("| Precision, TP / (TP + FP) | ${pct(tp, tp + fp)} | |")
        sb.appendLine()

        sb.appendLine("## By case")
        sb.appendLine()
        sb.appendLine("| Case | Expected | Trials | Detector said fall | Highest acceleration (m/s²) | Longest weightless (ms) | What stopped the others |")
        sb.appendLine("|---|---|---|---|---|---|---|")
        rows.groupBy { it.case }.toSortedMap().forEach { (case, rs) ->
            val stops = rs.filter { !it.verdict.confirmed }.groupingBy { it.verdict.furthest }.eachCount()
                .entries.joinToString("; ") { "${it.key} ×${it.value}" }.ifEmpty { "-" }
            val expected = if (rs.first().truth == Truth.FALL) "fall" else "no fall"
            sb.appendLine("| $case | $expected | ${rs.size} | ${rs.count { it.verdict.confirmed }} | " +
                "${f1(rs.maxOf { it.verdict.peak })} | ${rs.maxOf { it.verdict.longestWeightlessMs }} | $stops |")
        }
        sb.appendLine()

        val live = rows.filter { it.liveConfirmed != null }
        if (live.isNotEmpty()) {
            val agree = live.count { it.liveConfirmed == it.verdict.confirmed }
            sb.appendLine("## Replay vs the phone's own verdict (FALLCHECK files)")
            sb.appendLine()
            sb.appendLine("Agreement: ${pct(agree, live.size)}. A disagreement means the replay is not faithful " +
                "to the phone for that file (the CSV keeps only the newest gyroscope reading per accelerometer row, " +
                "so a short rotation peak can be lost). Investigate before quoting the figures above.")
            live.filter { it.liveConfirmed != it.verdict.confirmed }.forEach {
                sb.appendLine("- `${it.file}`: phone ${if (it.liveConfirmed == true) "confirmed" else "did not"}, replay ${it.verdict.furthest}")
            }
            sb.appendLine()
        }

        sb.appendLine("## Every file")
        sb.appendLine()
        sb.appendLine("| File | Case | Expected | Result | Correct | Seconds | Highest m/s² | Longest weightless ms | Hz | Gyro |")
        sb.appendLine("|---|---|---|---|---|---|---|---|---|---|")
        rows.forEach { r ->
            val ok = (r.truth == Truth.FALL) == r.verdict.confirmed
            val v = r.verdict
            sb.appendLine("| ${r.file} | ${r.case} | ${if (r.truth == Truth.FALL) "fall" else "no fall"} | ${v.furthest} | " +
                "${if (ok) "yes" else "**no**"} | ${String.format(Locale.US, "%.0f", v.seconds)} | ${f1(v.peak)} | ${v.longestWeightlessMs} | " +
                "${String.format(Locale.US, "%.0f", v.hz)} | ${if (r.hasGyro) "yes" else "**none**"} |")
        }
        if (exclude.isNotEmpty()) {
            sb.appendLine()
            sb.appendLine("Left out on purpose: ${exclude.sorted().joinToString(", ")}.")
        }
        if (unlabelled.isNotEmpty()) {
            sb.appendLine()
            sb.appendLine("## Not counted: no label (${unlabelled.size})")
            sb.appendLine()
            sb.appendLine("Add a line `file,case` to labels.csv for each.")
            unlabelled.forEach { sb.appendLine("- $it") }
        }
        if (unreadable.isNotEmpty()) {
            sb.appendLine()
            sb.appendLine("## Not counted: unreadable (${unreadable.size})")
            unreadable.forEach { sb.appendLine("- $it") }
        }
        sb.appendLine()
        sb.appendLine("## Limits")
        sb.appendLine()
        sb.appendLine("- Small observation set: report counts per case, not a headline percentage.")
        sb.appendLine("- Volunteers, not seniors; one or few phone models.")
        sb.appendLine("- A file with no gyroscope is replayed without the rotation gate (as on a phone without one), which is the stricter test for false alarms.")
        sb.appendLine("- A rate below 50 Hz (see Hz column) can miss the short free-fall and impact phases.")
        return sb.toString()
    }

    // ------------------------------------------------------------------------------- labels

    private val WALK_TEST = Regex("(WALK|REST|SITHAND|CHAIRSTAND|BEDLIE)", RegexOption.IGNORE_CASE)
    private val CHECKLIST = Regex("^([A-Ea-e][1-9]?)_")

    fun caseFromName(name: String): String? {
        if (name.startsWith("FALLCHECK_", true)) return null
        CHECKLIST.find(name)?.let { return it.groupValues[1].uppercase(Locale.US) }
        val upper = name.uppercase(Locale.US).substringBeforeLast('.').replace("_", "")
        WALK_TEST.find(upper)?.let { m ->
            // WALKPOCKET, WALK_BAG -> WALKBAG; REST -> REST. Drop the trailing repeat number (R1).
            val word = Regex("${m.value}[A-Z]*").find(upper)!!.value
            return word.removeSuffix("R").ifEmpty { m.value }
        }
        return null
    }

    fun truthOf(case: String): Truth? {
        val c = case.trim().uppercase(Locale.US)
        return when {
            c == "FALL" -> Truth.FALL
            c == "NOT_FALL" || c == "NOTFALL" -> Truth.NOT_FALL
            Regex("^1[A-Z]?$").matches(c) -> Truth.FALL
            Regex("^[2-9][A-Z]?$").matches(c) -> Truth.NOT_FALL
            Regex("^D[1-9]?$").matches(c) -> Truth.FALL
            Regex("^[ABCE][1-9]?$").matches(c) -> Truth.NOT_FALL
            WALK_TEST.containsMatchIn(c) -> Truth.NOT_FALL
            else -> null
        }
    }

    fun liveVerdict(name: String): Boolean? = when {
        !name.startsWith("FALLCHECK_", true) -> null
        name.contains("_CONFIRMED", true) -> true
        name.contains("_NOTFALL", true) -> false
        else -> null
    }

    // ------------------------------------------------------------------------------- reading

    /** Reads a recorder or phyphox CSV by column name. */
    fun load(f: File): Recording {
        val lines = f.readLines().filter { it.isNotBlank() }
        require(lines.size > 1) { "empty" }
        val header = splitCsv(lines[0].removePrefix("﻿")).map { it.trim().lowercase(Locale.US) }
        fun col(pred: (String) -> Boolean) = header.indexOfFirst(pred).takeIf { it >= 0 }
        val t = col { it.startsWith("time") } ?: error("no Time column")
        val abs = col { it.startsWith("absolute acceleration") }
        val ax = col { it.startsWith("acceleration x") }
        val ay = col { it.startsWith("acceleration y") }
        val az = col { it.startsWith("acceleration z") }
        require(abs != null || (ax != null && ay != null && az != null)) { "no acceleration columns" }
        val rot = col { it.startsWith("absolute rotation") }
        val gx = col { it.startsWith("gyroscope x") }
        val gy = col { it.startsWith("gyroscope y") }
        val gz = col { it.startsWith("gyroscope z") }
        val hasGyroCols = rot != null || (gx != null && gy != null && gz != null)

        val times = ArrayList<Float>(lines.size)
        val mags = ArrayList<Float>(lines.size)
        val rots = ArrayList<Float?>(lines.size)
        for (line in lines.drop(1)) {
            val c = splitCsv(line)
            fun num(i: Int?) = i?.let { c.getOrNull(it)?.trim()?.toFloatOrNull() }
            val time = num(t) ?: continue
            val mag = num(abs) ?: run {
                val x = num(ax); val y = num(ay); val z = num(az)
                if (x == null || y == null || z == null) null else sqrt(x * x + y * y + z * z)
            } ?: continue
            times += time
            mags += mag
            rots += num(rot) ?: run {
                val x = num(gx); val y = num(gy); val z = num(gz)
                if (x == null || y == null || z == null) null else sqrt(x * x + y * y + z * z)
            }
        }
        require(times.isNotEmpty()) { "no readings" }
        val anyGyro = hasGyroCols && rots.any { it != null }
        return Recording(f.name, times.toFloatArray(), mags.toFloatArray(), if (anyGyro) rots.toTypedArray() else null)
    }

    private fun splitCsv(line: String): List<String> {
        val out = mutableListOf<String>()
        val cur = StringBuilder()
        var quoted = false
        for (ch in line) {
            when {
                ch == '"' -> quoted = !quoted
                ch == ',' && !quoted -> { out += cur.toString(); cur.clear() }
                else -> cur.append(ch)
            }
        }
        out += cur.toString()
        return out
    }

    /**
     * Standalone entry: `<folder> [report.md] [--exclude a.csv,b.csv]`.
     * Prints the report and writes it (default <folder>/fall-replay-results.md).
     */
    @JvmStatic
    fun main(args: Array<String>) {
        require(args.isNotEmpty()) { "usage: <folder of CSVs> [report.md] [--exclude a.csv,b.csv]" }
        val exIdx = args.indexOf("--exclude")
        val exclude = if (exIdx >= 0) args.getOrNull(exIdx + 1)?.split(',')?.map { it.trim() }?.toSet().orEmpty() else emptySet()
        val positional = args.filterIndexed { i, _ -> exIdx < 0 || (i != exIdx && i != exIdx + 1) }
        val dir = File(positional[0])
        val out = positional.getOrNull(1)?.let(::File) ?: File(dir, "fall-replay-results.md")
        val result = run(dir, out, exclude)
        println(result.report)
        println("Written to ${out.absolutePath}")
    }
}
