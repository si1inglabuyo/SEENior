"""Runs SEENior's Layer 2 (Isolation Forest) on the dataset from build_dataset.py, the way the
phone does it, and shows every score next to the score the phone itself gave.

    python run_forest.py            # uses ./data/
    python run_forest.py --seed 7   # another random forest; scores move a little

Replays each night the phone ran (one "night" = the rows rolled up on one calendar day):
  1. Training rows: the newest 56 parts of days up to that night (14 days x 4), keeping only
     those built from at least 80% of their expected 5-minute readings. Fewer than 20 left:
     the phone scores nothing that night, and neither does this.
  2. Each row becomes 6 numbers (AggregateFeatures.vector): for 5 signals, how many spreads
     (MAD, with the phone's minimum floor) it sits from the senior's usual for that part of the
     day, keeping only the worrying side (less movement / unlocks / steps, more stillness /
     screen idle); plus 1 if the phone was mostly charging.
     "Usual" = the fingerprint the phone saved that night (Baseline_History), else the nearest
     earlier copy, else today's.
  3. 100 trees, each on a random 32 rows (scikit-learn IsolationForest; same algorithm and
     settings as IsolationForest.kt). Score 0-1; 0.64 or more = flagged.

Writes data/results.csv. Scores will not equal the phone's exactly: each forest is random, and
the phone used its own random trees. They should land close, on the same side of 0.64 most
of the time.
"""
import argparse
from datetime import datetime, timedelta, timezone
from pathlib import Path

import numpy as np
import pandas as pd
from sklearn.ensemble import IsolationForest

DATA = Path(__file__).parent / "data"
THRESHOLD = 0.64          # IsolationForestDetector.THRESHOLD
WINDOW_ROWS = 14 * 4      # getRecentDays(seniorId, 14) -> LIMIT 56
MIN_TRAINING_ROWS = 20    # IsolationForestDetector.MIN_TRAINING_ROWS
USABLE_FRACTION = 0.8     # AggregateFeatures.isUsable
MANILA = timezone(timedelta(hours=8))

# (feature name in Baseline, column in days.csv, keep which side, MAD floor from SeedBaselineGenerator)
SIGNALS = [
    ("movement_score", "movement_score", "below", 0.05),
    ("inactivity_duration", "inactivity_seconds", "above", 300.0),
    ("screen_idle_duration", "screen_idle_seconds", "above", 300.0),
    ("screen_unlock_count", "unlocks", "below", 1.0),
    ("step_count", "steps", "below", 50.0),
]
FEATURES = ["move_below", "still_above", "idle_above", "unlock_below", "steps_below", "charging"]


def night_of(ms) -> str:
    return datetime.fromtimestamp(ms / 1000, MANILA).date().isoformat()


def usual_for(baselines: pd.DataFrame, night: str) -> tuple[pd.DataFrame, str]:
    """The fingerprint the phone held that night, or the closest stand-in, and where it came from."""
    dated = baselines[baselines.date != "current"]
    exact = dated[dated.date == night]
    if len(exact) >= 20:
        return exact, "saved that night" if not exact.is_estimate.any() else "rebuilt for that night"
    earlier = dated[dated.date < night]
    if len(earlier):
        day = earlier.date.max()
        return dated[dated.date == day], f"nearest earlier copy ({day})"
    return baselines[baselines.date == "current"], "today's (no saved copy)"


def vector(row, usual: pd.DataFrame) -> list[float]:
    out = []
    for feature, column, side, floor in SIGNALS:
        cell = usual[(usual.feature == feature) & (usual.time_block == row.time_block)].iloc[0]
        z = (row[column] - cell["median"]) / max(cell["mad"], floor)
        out.append(min(z, 0.0) if side == "below" else max(z, 0.0))
    out.append(1.0 if row.charging else 0.0)
    return [abs(v) for v in out]


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--seed", type=int, default=0)
    args = parser.parse_args()

    days = pd.read_csv(DATA / "days.csv")
    baselines = pd.read_csv(DATA / "baselines.csv", dtype={"date": str})
    flags = pd.read_csv(DATA / "flags.csv")

    days["usable"] = days.readings.notna() & (days.readings >= days.expected_readings * USABLE_FRACTION)
    days["night"] = days.created_at.map(night_of)

    results = []
    for night in sorted(days.night.unique()):
        seen = days[days.night <= night].sort_values(["date", "time_block"], ascending=[False, True])
        training = seen.head(WINDOW_ROWS)
        training = training[training.usable]
        new_rows = days[(days.night == night) & days.usable]
        if len(training) < MIN_TRAINING_ROWS or new_rows.empty:
            for _, r in days[days.night == night].iterrows():
                results.append({**r.to_dict(), "training_rows": len(training), "score": None,
                                "flagged": None, "usual_from": "not scored (too few usable rows)"
                                if r.usable else "not scored (too few readings in this part)"})
            continue

        usual, usual_from = usual_for(baselines, night)
        X = np.array([vector(r, usual) for _, r in training.iterrows()])
        forest = IsolationForest(n_estimators=100, max_samples=min(32, len(X)), random_state=args.seed).fit(X)

        for _, r in days[days.night == night].iterrows():
            row = {**r.to_dict(), "training_rows": len(training), "usual_from": usual_from}
            if r.usable:
                v = vector(r, usual)
                row.update(dict(zip(FEATURES, v)))
                # scikit-learn returns minus the paper's score 2^(-E(h)/c(n)); flip it back.
                row["score"] = round(-forest.score_samples([v])[0], 4)
                row["flagged"] = row["score"] >= THRESHOLD
            else:
                row.update(score=None, flagged=None, usual_from="not scored (too few readings in this part)")
            results.append(row)

    out = pd.DataFrame(results)

    # Which row each phone alert came from: same part of day, newest rolled up before the alert.
    out["phone_alert"] = ""
    for _, f in flags.iterrows():
        match = out[(out.time_block == f.time_block) & (out.created_at <= f.triggered_at)]
        if len(match):
            i = match.created_at.idxmax()
            out.loc[i, "phone_alert"] = f"{f.risk_level}, {f.status}, {f.outcome_reason}"

    cols = ["date", "time_block", "readings", "expected_readings", "usable", "training_rows",
            *FEATURES, "score", "phone_score", "flagged", "phone_alert", "usual_from"]
    out[cols].to_csv(DATA / "results.csv", index=False)

    scored = out[out.score.notna()]
    print(f"Parts of days: {len(out)}, usable: {int(out.usable.sum())}, scored: {len(scored)}, "
          f"flagged (>= {THRESHOLD}): {int((scored.score >= THRESHOLD).sum())}")
    both = scored[scored.phone_score.notna()]
    if len(both):
        agree = ((both.score >= THRESHOLD) == (both.phone_score >= THRESHOLD)).mean()
        print(f"Same flag/no-flag verdict as the phone on {agree:.0%} of {len(both)} rows "
              f"(mean score gap {abs(both.score - both.phone_score).mean():.3f})")
    pd.set_option("display.width", 200)
    print("\nHighest scores:")
    print(scored.sort_values("score", ascending=False)
          .head(10)[["date", "time_block", *FEATURES, "score", "phone_score", "phone_alert"]]
          .round(2).to_string(index=False))
    if (out.phone_alert != "").any():
        print("\nThe phone's own forest alerts:")
        print(out[out.phone_alert != ""][["date", "time_block", "score", "phone_score", "phone_alert", "usual_from"]]
              .round(3).to_string(index=False))
    print(f"\nFull table: {DATA / 'results.csv'}")


if __name__ == "__main__":
    main()
