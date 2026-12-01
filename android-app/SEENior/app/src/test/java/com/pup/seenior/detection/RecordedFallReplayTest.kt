package com.pup.seenior.detection

import com.pup.seenior.detection.FallReplay.Truth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.Locale

/**
 * The "test it on the data we gathered" check: replays real recordings through the production
 * [FallDetector] via [FallReplay]. The synthetic streams in [FallScenarioTest] show the logic
 * matches the design; this shows what it does on real movement.
 *
 * Run:
 *   REPLAY_DIR="C:/path/to/csvs" ./gradlew :app:testDebugUnitTest --tests "*RecordedFallReplayTest*" --rerun
 * Optional: REPLAY_OUT="C:/path/report.md" (default: <REPLAY_DIR>/fall-replay-results.md).
 * Without REPLAY_DIR the replay is skipped; the self-checks below always run.
 * Step-by-step guide: docs/evidence/how-to-replay-recordings.md.
 */
class RecordedFallReplayTest {

    @Test
    fun `replay recorded data through the real detector`() {
        val dirProp = System.getProperty("replay.dir") ?: System.getenv("REPLAY_DIR")
        assumeTrue("Set REPLAY_DIR=<folder> to replay recordings", !dirProp.isNullOrBlank())
        val dir = File(dirProp!!)
        assertTrue("Not a folder: $dir", dir.isDirectory)
        val out = (System.getProperty("replay.out") ?: System.getenv("REPLAY_OUT"))
            ?.takeIf { it.isNotBlank() }?.let(::File) ?: File(dir, "fall-replay-results.md")

        val result = FallReplay.run(dir, out)
        println(result.report)
        println("Written to ${out.absolutePath}")
        assertTrue("No labelled recordings found in $dir", result.rows.isNotEmpty())
    }

    /** The CSV route must give the same verdict as feeding the samples directly. */
    @Test
    fun `csv round trip keeps the detector verdict`() {
        val tmp = kotlin.io.path.createTempDirectory("replay").toFile()
        try {
            val fall = writeCsv(tmp, "fall.csv", FallSimulator.stream())
            val standsUp = writeCsv(tmp, "up.csv", FallSimulator.stream(standsUpAfterMs = 3_000))
            val flat = writeCsv(tmp, "flat.csv", FallSimulator.stream(rotationPeak = 0.5f))

            assertTrue(FallSimulator.replay(FallSimulator.stream()))
            assertTrue(FallReplay.replay(FallReplay.load(fall)).confirmed)
            assertFalse(FallReplay.replay(FallReplay.load(standsUp)).confirmed)
            val flatVerdict = FallReplay.replay(FallReplay.load(flat))
            assertFalse(flatVerdict.confirmed)
            assertTrue(flatVerdict.furthest.contains("rotation"))
        } finally {
            tmp.deleteRecursively()
        }
    }

    @Test
    fun `labels come from case codes and file names`() {
        assertEquals(Truth.FALL, FallReplay.truthOf("1a"))
        assertEquals(Truth.FALL, FallReplay.truthOf("1i"))
        assertEquals(Truth.NOT_FALL, FallReplay.truthOf("4a"))
        assertEquals(Truth.FALL, FallReplay.truthOf("D3"))
        assertEquals(Truth.NOT_FALL, FallReplay.truthOf("A1"))
        assertEquals(Truth.NOT_FALL, FallReplay.truthOf("not_fall"))
        assertEquals("A", FallReplay.caseFromName("A_hand-to-tile_03.csv"))
        assertEquals("D2", FallReplay.caseFromName("D2_backward_01.csv"))
        assertEquals("WALKPOCKET", FallReplay.caseFromName("P03_WALKPOCKET_R1.csv"))
        assertEquals("WALKBAG", FallReplay.caseFromName("P03_Test1_WALK_BAG_R1.csv"))
        assertEquals("REST", FallReplay.caseFromName("P04_REST_R1.csv"))
        assertEquals(null, FallReplay.caseFromName("FALLCHECK_20261115_031530_CONFIRMED.csv"))
        assertEquals(true, FallReplay.liveVerdict("FALLCHECK_20261115_031530_CONFIRMED.csv"))
        assertEquals(false, FallReplay.liveVerdict("FALLCHECK_20261115_031530_NOTFALL.csv"))
    }

    private fun writeCsv(dir: File, name: String, samples: List<FallSimulator.Sample>): File {
        val f = File(dir, name)
        f.bufferedWriter().use { w ->
            w.appendLine("\"Time (s)\",\"Absolute acceleration (m/s^2)\",\"Absolute rotation (rad/s)\"")
            samples.forEach {
                w.appendLine(String.format(Locale.US, "%.6f,%.6f,%.6f",
                    it.timestampNanos / 1e9, it.magnitude, it.angularSpeed))
            }
        }
        return f
    }
}
