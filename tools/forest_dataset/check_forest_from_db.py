"""Checks that the Isolation Forest reacts correctly on a senior's real dataset in the cloud.

    python check_forest_from_db.py        # senior 45
    python check_forest_from_db.py 81

Trains the forest on the senior's newest 56 rows from isolation_forest_scores (as the phone
does), then scores made-up parts of a day from perfectly normal to very abnormal, 10 times each
with different random trees. A working forest scores normal low, one odd signal moderate, and
several odd signals at once over 0.64. The test rows are invented and never written anywhere;
the database is only read.
"""
import sys
import warnings

import numpy as np
import pandas as pd
import psycopg2
from sklearn.ensemble import IsolationForest

from run_forest_from_db import FEATURES, THRESHOLD, WINDOW_ROWS, database_url

warnings.filterwarnings("ignore")

# move, still, idle, unlock, steps, charging: spreads from her usual (worrying side only)
CASES = {
    "normal (everything at her usual)": [0, 0, 0, 0, 0, 0],
    "slightly quiet (1 spread off)": [-1, 1, 1, -1, -1, 0],
    "one signal off (still 4 spreads)": [0, 4, 0, 0, 0, 0],
    "several off (like her real flags)": [-2.4, 2.5, 3, -2, -2.5, 0],
    "very abnormal (still 6, no steps)": [-4, 6, 6, -3, -4, 0],
}


def main():
    senior = int(sys.argv[1]) if len(sys.argv) > 1 else 45
    with psycopg2.connect(database_url()) as con:
        con.set_session(readonly=True)
        rows = pd.read_sql(
            "select day, time_block, " + ", ".join(FEATURES) + ", score "
            "from isolation_forest_scores where senior_id = %s", con, params=(senior,))
    if len(rows) < 20:
        raise SystemExit(f"Senior {senior} has {len(rows)} rows; the forest needs at least 20.")

    rows["o"] = rows.time_block.map({"morning": 0, "afternoon": 1, "evening": 2, "night": 3})
    rows = rows.sort_values(["day", "o"], ascending=[False, True]).head(WINDOW_ROWS)
    rows["is_charging"] = rows.is_charging.fillna(False).astype(float)
    X = rows[FEATURES].fillna(0.0).to_numpy()

    print(f"Trained on senior {senior}'s newest {len(X)} rows from isolation_forest_scores\n")
    print(f"{'test part of a day':38s} {'mean':>6s} {'min':>6s} {'max':>6s}  flagged (>= {THRESHOLD})")
    for name, v in CASES.items():
        scores = [-IsolationForest(n_estimators=100, max_samples=min(32, len(X)), random_state=r)
                  .fit(X).score_samples([v])[0] for r in range(10)]
        print(f"{name:38s} {np.mean(scores):6.3f} {min(scores):6.3f} {max(scores):6.3f}  "
              f"{sum(s >= THRESHOLD for s in scores)}/10 runs")
    print(f"\nHer real rows in that window: median score {rows.score.median():.3f}, highest {rows.score.max():.3f}")


if __name__ == "__main__":
    main()
