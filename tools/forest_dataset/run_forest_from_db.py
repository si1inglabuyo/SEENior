"""Runs SEENior's Layer 2 (Isolation Forest) on a senior's dataset straight from the cloud
database, and shows every score next to the score the phone stored there.

    python run_forest_from_db.py            # senior 45
    python run_forest_from_db.py 81         # another senior
    python run_forest_from_db.py 45 --seed 3

Reads two tables (read-only):
  isolation_forest_scores  the forest's dataset: one row per scored part of a day, with the six
                           inputs the phone gave the forest and the score it got (last 30 days)
  daily_aggregates         the day summaries those inputs were worked out from (last 90 days)

Then replays each day the way the phone does: train 100 trees (32 rows each) on the newest
56 rows up to that day, skip the day if fewer than 20, score that day's parts, flag at 0.64.
Writes data/db_results.csv. Scores land close to the phone's, not equal: every forest is random.

The database address comes from the DATABASE_URL environment variable, or else from Render
with the logged-in Render CLI key. It is never printed.
"""
import argparse
import json
import warnings
import os
import re
import urllib.request
from pathlib import Path

import numpy as np
import pandas as pd
import psycopg2
from sklearn.ensemble import IsolationForest

THRESHOLD = 0.64
WINDOW_ROWS = 56
MIN_TRAINING_ROWS = 20
FEATURES = ["z_movement", "z_inactivity", "z_screen_idle", "z_unlocks", "z_steps", "is_charging"]
RENDER_SERVICE = "srv-d9ouq8bm8hqs739upu00"
OUT = Path(__file__).parent / "data"
# pandas prefers SQLAlchemy connections; a plain psycopg2 one works fine for a read.
warnings.filterwarnings("ignore", message="pandas only supports SQLAlchemy")


def database_url() -> str:
    url = os.environ.get("DATABASE_URL")
    if not url:
        cfg = (Path.home() / ".render" / "cli.yaml").read_text()
        key = re.search(r"^\s*key:\s*['\"]?([^'\"\s]+)", cfg, re.M).group(1)
        req = urllib.request.Request(
            f"https://api.render.com/v1/services/{RENDER_SERVICE}/env-vars?limit=100",
            headers={"Authorization": f"Bearer {key}", "Accept": "application/json"},
        )
        env = json.load(urllib.request.urlopen(req))
        url = next(e["envVar"]["value"] for e in env if e["envVar"]["key"] == "DATABASE_URL")
    # The backend uses an async driver in the URL; psycopg2 wants the plain form.
    return re.sub(r"^postgres(ql)?(\+\w+)?://", "postgresql://", url)


def main():
    p = argparse.ArgumentParser()
    p.add_argument("senior_id", nargs="?", type=int, default=45)
    p.add_argument("--seed", type=int, default=0)
    a = p.parse_args()

    with psycopg2.connect(database_url()) as con:
        con.set_session(readonly=True)
        scores = pd.read_sql(
            "select day, time_block, score, threshold, flagged, " + ", ".join(FEATURES) +
            ", features_estimated from isolation_forest_scores where senior_id = %s", con, params=(a.senior_id,))
        days = pd.read_sql(
            "select day, time_block, movement_score, inactivity_duration, screen_idle_duration, "
            "screen_unlock_count, step_count, is_charging_majority, sample_count, used_in_baseline "
            "from daily_aggregates where senior_id = %s", con, params=(a.senior_id,))

    if scores.empty:
        raise SystemExit(f"No Isolation Forest rows for senior {a.senior_id}. Is their phone on v1.89 or later?")

    order = {"morning": 0, "afternoon": 1, "evening": 2, "night": 3}
    scores["day"] = pd.to_datetime(scores.day)
    scores["o"] = scores.time_block.map(order)
    scores["is_charging"] = scores.is_charging.fillna(False).astype(float)
    scores[FEATURES] = scores[FEATURES].fillna(0.0)

    print(f"Senior {a.senior_id}: {len(days)} day summaries in daily_aggregates, "
          f"{len(scores)} scored parts of days in isolation_forest_scores "
          f"({scores.day.min():%m-%d} to {scores.day.max():%m-%d})")

    out = []
    for day in sorted(scores.day.unique()):
        seen = scores[scores.day <= day].sort_values(["day", "o"], ascending=[False, True])
        training = seen.head(WINDOW_ROWS)
        today = scores[scores.day == day]
        if len(training) < MIN_TRAINING_ROWS:
            for _, r in today.iterrows():
                out.append({**r.to_dict(), "training_rows": len(training), "rerun_score": None})
            continue
        forest = IsolationForest(n_estimators=100, max_samples=min(32, len(training)),
                                 random_state=a.seed).fit(training[FEATURES].to_numpy())
        for _, r in today.iterrows():
            s = -forest.score_samples([r[FEATURES].to_numpy(dtype=float)])[0]
            out.append({**r.to_dict(), "training_rows": len(training), "rerun_score": round(s, 4)})

    res = pd.DataFrame(out).sort_values(["day", "o"]).drop(columns="o")
    res["rerun_flag"] = res.rerun_score >= THRESHOLD
    OUT.mkdir(exist_ok=True)
    res.to_csv(OUT / f"db_results_{a.senior_id}.csv", index=False)

    both = res[res.rerun_score.notna()]
    agree = ((both.rerun_score >= THRESHOLD) == both.flagged).mean() if len(both) else float("nan")
    print(f"Re-ran {len(both)} rows (days with at least {MIN_TRAINING_ROWS} rows in the table to learn from).")
    print(f"Same flag/no-flag verdict as the database on {agree:.0%}; "
          f"mean score gap {abs(both.rerun_score - both.score).mean():.3f}")
    print(f"Flagged in the database: {int(scores.flagged.sum())}\n")

    show = res.sort_values("score", ascending=False).head(8).copy()
    show["day"] = show.day.dt.strftime("%m-%d")
    pd.set_option("display.width", 200)
    print(show[["day", "time_block", *FEATURES[:5], "score", "rerun_score", "flagged"]]
          .rename(columns={"z_movement": "move", "z_inactivity": "still", "z_screen_idle": "idle",
                           "z_unlocks": "unlock", "z_steps": "steps", "score": "db_score"})
          .round(2).to_string(index=False))
    print(f"\nFull table: {OUT / f'db_results_{a.senior_id}.csv'}")


if __name__ == "__main__":
    main()
