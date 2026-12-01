# Routine replay: test Layer 1 on a senior's real days

"Test the system on the data we gathered," for the routine (Median-MAD) detector. Each senior's
real days, copied to the cloud since v1.87 (`daily_aggregates`), are run through the app's own
`MedianMadDetector.decide()`: z-score, 2.5 gate, the block's false-alarm gate, screen excuse and
fuzzy risk. Each block-day is judged against the fingerprint the phone held that day
(`routine_baseline_history`). Nothing is re-implemented.

The test is `android-app/SEENior/app/src/test/java/com/pup/seenior/detection/RoutineReplayTest.kt`.

## Run it for one senior

1. The senior's phone must be on v1.87 or later, so its days have reached `daily_aggregates`.
   Check: `select count(*) from daily_aggregates where senior_id = <id>;`
2. Open `export.sql`, replace `45` with the senior's id, run each of the four queries in the
   Supabase SQL editor, and **Download CSV** each one as `aggregates.csv`, `baselines.csv`,
   `timing.csv`, `alerts.csv` into `tools/routine_replay/data/<id>/`. That folder is git-ignored:
   it is a senior's personal data, never commit it.
3. Run:

   ```powershell
   cd C:\Users\Liezel\seenior\android-app\SEENior
   $env:ANDROID_HOME = "C:\Users\Liezel\AppData\Local\Android\Sdk"
   $env:ROUTINE_REPLAY_DIR = "C:\Users\Liezel\seenior\tools\routine_replay\data\45"
   .\gradlew :app:testDebugUnitTest --tests "*RoutineReplayTest*" --rerun
   ```

4. Read `routine-replay-results.md` in the same folder.

## How it decides, and why the daily summary is enough

A stillness counter only grows until the senior moves. So a block whose **longest** still spell
(what `daily_aggregates.inactivity_duration` holds) is over the senior's limit is exactly a block
in which some 5-minute check crossed it. One trial = one block of one day, for one signal
(inactivity, screen idle).

No emergency happened during the pilot, so every trial's true answer is "do not ask". Every
"ask" is a false positive. The report gives:

- the confusion matrix and the false-positive rate per trial (target ≤ 15%);
- days with at least one prompt;
- why the others did not alert (safe side, under the gate, raised gate, screen in use, low risk);
- **replay vs the phone**: the phone's real alerts next to the replay's, on all days and on the
  days whose fingerprint the phone saved that day. Only the second is a fair comparison:
  earlier fingerprints in the history are estimates rebuilt later with today's rules.

## Result so far: senior 45, 2026-11-01 to the 12-01 night (the only phone uploaded yet)

| | Value |
|---|---|
| Trials (31 days, 121 blocks x 2 signals) | 242 |
| Replay would ask | 32 (13.2%) |
| Days with at least one prompt | 18 of 31 |
| Agreement with the phone, saved-fingerprint days | 93.5% (129 of 138); replay 12 asks, phone 5, both 4 |

Most replay-only asks are in the **morning** against a setup-guess usual of 20 minutes
(11-01 to 11-13, estimated fingerprints). From 11-27 the morning and afternoon fingerprints are
learned, and the replay does not ask once from 11-27 to the 12-01 night.
Panel summary: `docs/evidence/routine-replay-senior45.md`. One phone alert (11-30 morning, reading 101 min)
does not show in that day's summary (longest spell 51 min). The live counter and the nightly
summary disagree there; check it before quoting agreement figures.

## Limits (state them)

- Inactivity and screen idle only. Movement is stored as a block average, not the 5-minute
  reading the detector scores, so it cannot be replayed this way. (It raised 1 of the pilot's
  191 alerts.)
- The fuzzy step is evaluated at the middle of the block (the crossing time is not in the
  summary). The screen excuse uses the block's longest screen-off spell. No nap window (nap times
  are not in the cloud).
- `alerts.csv` only holds alerts the cloud saw: escalated ones, and cancelled ones from 2026-11-16
  (v1.72). Before that, a cancelled alert left no record, so "phone did not alert" is uncertain.
- No emergency in the data: this measures false alarms, not missed emergencies. For those, use
  the simulated-collapse test in `docs/evidence/pilot-per-senior/`.

## Showing it live to the panel

1. **Before the panel:** run `run-live.ps1` once, so Gradle is warm (the first run of the day is
   slow; after that it takes about 10 seconds).
2. **In front of the panel:**
   ```powershell
   cd C:\Users\Liezel\seenior
   powershell -ExecutionPolicy Bypass -File tools\routine_replay\run-live.ps1
   ```
   The report opens in VS Code. Press **Ctrl+Shift+V** to show it as formatted tables.
3. **Let the panelist change the data.** Open `data\45\aggregates.csv`, find
   `2026-11-28,afternoon,1986,2816,69` and change `1986` to `14400` (a 4-hour still spell).
   Save and run the script again: that afternoon appears in the disagreement table as `ASK`,
   with its z-score. The result is decided by the app's code on whatever data it is given, not
   written in advance. **Change the value back afterwards.**
