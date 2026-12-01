"""Turns the phone's database copy into the runnable Isolation Forest dataset (three CSVs).

    python build_dataset.py [phone/senior_app.db]

Writes, into ./data/ (git-ignored, personal data):
  days.csv       one row per part of a day: the summary the forest reads, how many 5-minute
                 readings it was built from, and the score the phone itself gave it
  baselines.csv  the senior's usual (median) and spread (MAD) per signal and part of day:
                 one copy per day from Baseline_History, plus today's as date "current"
  flags.csv      the forest's alerts on the phone (ml_flag), with the senior's answer

Nothing is computed here; run_forest.py does the forest. Read-only on the copy.
"""
import csv
import sqlite3
import sys
from pathlib import Path

HERE = Path(__file__).parent
DB = Path(sys.argv[1]) if len(sys.argv) > 1 else HERE / "phone" / "senior_app.db"
OUT = HERE / "data"


def block_lengths(wake: str, sleep: str) -> dict:
    """Minutes per part of day, exactly as SeedBaselineGenerator.computeTimeBlocks."""
    def minute(hhmm):
        h, m = hhmm.split(":")
        return int(h) * 60 + int(m)
    awake = (minute(sleep) - minute(wake) + 1440) % 1440
    each = awake // 3
    return {"morning": each, "afternoon": each, "evening": awake - 2 * each, "night": 1440 - awake}


def main():
    if not DB.exists():
        sys.exit(f"No database at {DB}. Plug the phone in and run export_from_phone.sh first.")
    OUT.mkdir(exist_ok=True)
    con = sqlite3.connect(f"file:{DB}?mode=ro", uri=True)
    con.row_factory = sqlite3.Row

    onboarding = con.execute("SELECT wake_time, sleep_time FROM Senior_Onboarding LIMIT 1").fetchone()
    lengths = block_lengths(onboarding["wake_time"], onboarding["sleep_time"])

    days = con.execute("""
        SELECT aggregate_id, date, time_block, avg_movement_score, total_inactivity_duration,
               avg_screen_idle_duration, total_screen_unlocks, total_steps, is_charging_majority,
               sample_count, isolation_forest_score, created_at
        FROM Daily_Aggregates ORDER BY date, time_block
    """).fetchall()
    with open(OUT / "days.csv", "w", newline="") as f:
        w = csv.writer(f)
        w.writerow(["aggregate_id", "date", "time_block", "movement_score", "inactivity_seconds",
                     "screen_idle_seconds", "unlocks", "steps", "charging",
                     "readings", "expected_readings", "phone_score", "created_at"])
        for d in days:
            w.writerow([d["aggregate_id"], d["date"], d["time_block"], d["avg_movement_score"],
                        d["total_inactivity_duration"], d["avg_screen_idle_duration"],
                        d["total_screen_unlocks"], d["total_steps"], d["is_charging_majority"],
                        d["sample_count"], lengths[d["time_block"]] // 5,
                        d["isolation_forest_score"], d["created_at"]])

    with open(OUT / "baselines.csv", "w", newline="") as f:
        w = csv.writer(f)
        w.writerow(["date", "time_block", "feature", "median", "mad", "is_seed", "is_estimate"])
        for b in con.execute("""SELECT date, time_block, feature_name, median_value, mad_value,
                                       is_seed, is_estimate FROM Baseline_History ORDER BY date"""):
            w.writerow(list(b))
        for b in con.execute("SELECT time_block, feature_name, median_value, mad_value, is_seed FROM Baseline"):
            w.writerow(["current", b[0], b[1], b[2], b[3], b[4], 0])

    with open(OUT / "flags.csv", "w", newline="") as f:
        w = csv.writer(f)
        w.writerow(["sync_id", "triggered_at", "time_block", "risk_level", "status", "outcome_reason"])
        for a in con.execute("""SELECT sync_id, triggered_at, time_block, risk_level, status, outcome_reason
                                FROM Alerts WHERE trigger_type = 'ml_flag' ORDER BY triggered_at"""):
            w.writerow(list(a))

    print(f"{len(days)} parts of days, setup wake {onboarding['wake_time']} / sleep {onboarding['sleep_time']}")
    print(f"Wrote {OUT / 'days.csv'}, baselines.csv, flags.csv")
    print("Next: python run_forest.py")


if __name__ == "__main__":
    main()
