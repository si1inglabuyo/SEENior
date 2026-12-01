"""SEENior Layer 2: the whole Isolation Forest, built from scratch and explained step by step.

    python isolation_forest_explained.py                      # senior 45, 11-25 morning
    python isolation_forest_explained.py --day 2026-11-30 --block night
    python isolation_forest_explained.py --senior 81 --day 2026-11-28 --block afternoon

No machine-learning library: every tree is grown here, in plain Python, the same way the phone's
IsolationTree.kt / IsolationForest.kt do it (Liu, Ting & Zhou 2008). It reads the senior's data
from the cloud database (read-only), explains one part of a day in detail, then scores the whole
dataset and compares with the scores the phone stored.

Database address: DATABASE_URL, or the logged-in Render CLI (see run_forest_from_db.py). Never printed.
"""
import argparse
import math
import random
import warnings
from datetime import date, timedelta

import pandas as pd
import psycopg2

from run_forest_from_db import database_url

warnings.filterwarnings("ignore")

# ---- The phone's settings ------------------------------------------------------------------
TREES = 100              # IsolationForest.DEFAULT_TREES
SUBSAMPLE = 32           # IsolationForest.DEFAULT_PSI: rows each tree is grown from
THRESHOLD = 0.64         # IsolationForestDetector.THRESHOLD
WINDOW_ROWS = 56         # 14 days x 4 parts of the day (getRecentDays(14))
MIN_TRAINING_ROWS = 20   # IsolationForestDetector.MIN_TRAINING_ROWS
MAX_SPLIT_ATTEMPTS = 10  # IsolationTree.MAX_SPLIT_ATTEMPTS
EULER = 0.5772156649015329

FEATURES = ["z_movement", "z_inactivity", "z_screen_idle", "z_unlocks", "z_steps", "is_charging"]
NAMES = ["moved", "still", "screen off", "unlocks", "steps", "charging"]
# Which way is worrying for each signal, and the smallest MAD the phone allows (SeedBaselineGenerator).
SIGNALS = [  # (feature in the tables, column in daily_aggregates, worrying side, MAD floor)
    ("movement_score", "movement_score", "below", 0.05),
    ("inactivity_duration", "inactivity_duration", "above", 300.0),
    ("screen_idle_duration", "screen_idle_duration", "above", 300.0),
    ("screen_unlock_count", "screen_unlock_count", "below", 1.0),
    ("step_count", "step_count", "below", 50.0),
]
ORDER = {"morning": 0, "afternoon": 1, "evening": 2, "night": 3}


def say(title):
    print("\n" + "=" * 78 + f"\n{title}\n" + "=" * 78)


# ---- The isolation tree (IsolationTree.kt) ---------------------------------------------------

def c(n):
    """Average path length of an unsuccessful search in a binary tree of n points: the yardstick
    for "how many cuts would an ordinary point need". Used for leaves and to normalise the score."""
    if n <= 1:
        return 0.0
    if n == 2:
        return 1.0
    return 2.0 * (math.log(n - 1) + EULER) - 2.0 * (n - 1) / n


def grow(rows, depth, limit, rng):
    """Grow one tree: pick a random signal, cut at a random value between its min and max,
    and repeat on both halves until every point is alone or the height limit is reached."""
    if depth >= limit or len(rows) <= 1 or all(r == rows[0] for r in rows):
        return {"leaf": len(rows)}
    for _ in range(MAX_SPLIT_ATTEMPTS):
        f = rng.randrange(len(rows[0]))
        lo, hi = min(r[f] for r in rows), max(r[f] for r in rows)
        if hi > lo:
            cut = lo + rng.random() * (hi - lo)
            left = [r for r in rows if r[f] < cut]
            right = [r for r in rows if r[f] >= cut]
            if left and right:
                return {"f": f, "cut": cut,
                        "left": grow(left, depth + 1, limit, rng),
                        "right": grow(right, depth + 1, limit, rng)}
    return {"leaf": len(rows)}


def path_length(point, node, depth=0, trail=None):
    """How many cuts it takes to isolate this point; a leaf holding several points adds c(size)."""
    if "leaf" in node:
        if trail is not None:
            trail.append(f"reached a group of {node['leaf']} -> add c({node['leaf']}) = {c(node['leaf']):.2f}")
        return depth + c(node["leaf"])
    go_left = point[node["f"]] < node["cut"]
    if trail is not None:
        trail.append(f"cut {depth + 1}: {NAMES[node['f']]} {point[node['f']]:+.2f} "
                     f"{'<' if go_left else '>='} {node['cut']:+.2f} -> {'left' if go_left else 'right'}")
    return path_length(point, node["left"] if go_left else node["right"], depth + 1, trail)


def grow_forest(rows, seed):
    """IsolationForest.train: 100 trees, each from a random 32 rows, height limit log2(32) = 5."""
    rng = random.Random(seed)
    n = min(SUBSAMPLE, len(rows))
    limit = max(1, math.ceil(math.log2(n)))
    return [grow(rng.sample(rows, n), 0, limit, rng) for _ in range(TREES)], n, limit


def score(point, forest, n):
    """Anomaly score s = 2^(-E[h] / c(n)): about 1 = isolated very fast (unusual),
    0.5 = average, well below 0.5 = takes many cuts (ordinary)."""
    avg = sum(path_length(point, t) for t in forest) / len(forest)
    return 2 ** (-avg / c(n)), avg


def vec(row):
    v = [float(row[f]) if pd.notna(row[f]) else 0.0 for f in FEATURES]
    v[5] = 1.0 if row["is_charging"] is True else 0.0
    return v


# ---- Main ------------------------------------------------------------------------------------

def main():
    p = argparse.ArgumentParser()
    p.add_argument("--senior", type=int, default=45)
    p.add_argument("--day", default="2026-11-25")
    p.add_argument("--block", default="morning")
    p.add_argument("--seed", type=int, default=0)
    a = p.parse_args()
    target_day = date.fromisoformat(a.day)

    say("STEP 1  Load the dataset from the database")
    with psycopg2.connect(database_url()) as con:
        con.set_session(readonly=True)
        q = lambda sql: pd.read_sql(sql, con, params=(a.senior,))
        data = q("select day, time_block, " + ", ".join(FEATURES) + ", score, flagged "
                 "from isolation_forest_scores where senior_id = %s")
        days = q("select * from daily_aggregates where senior_id = %s")
        hist = q("select day, feature_name, time_block, median_value, mad_value, is_seed "
                 "from routine_baseline_history where senior_id = %s")
    if data.empty:
        raise SystemExit(f"Senior {a.senior} has no Isolation Forest rows (phone needs v1.89+).")
    data["o"] = data.time_block.map(ORDER)
    print(f"isolation_forest_scores: {len(data)} scored parts of days ({data.day.min()} to {data.day.max()})")
    print(f"daily_aggregates:        {len(days)} day summaries (what she actually did)")
    print(f"routine_baseline_history:{len(hist)} copies of her usual, one set per day")

    target = data[(data.day == target_day) & (data.time_block == a.block)]
    if target.empty:
        raise SystemExit(f"No scored row for {a.day} {a.block}. Pick one from isolation_forest_scores.")
    t = target.iloc[0]
    point = vec(t)

    say(f"STEP 2  Turn {a.day} {a.block} into the forest's 6 numbers")
    d = days[(days.day == target_day) & (days.time_block == a.block)]
    print("For each signal: z = (what she did - her usual) / her usual spread (MAD, with a floor).")
    print("Only the worrying side is kept (less movement/unlocks/steps, more stillness/screen-off);")
    print("the other side becomes 0, so a busy day is never 'unusual'.\n")
    usual = pd.DataFrame()
    for offset in (1, 0):  # the usual the phone saved the night it scored this part of the day
        usual = hist[(hist.day == target_day + timedelta(days=offset)) & (hist.time_block == a.block)]
        if len(usual):
            print(f"Her usual: the copy saved on {target_day + timedelta(days=offset)}")
            break
    print(f"{'signal':12s} {'she did':>9s} {'usual':>9s} {'spread':>8s} {'z worked out':>13s} {'z in table':>11s}")
    for i, (feat, col, side, floor) in enumerate(SIGNALS):
        if d.empty or usual.empty:
            print(f"{NAMES[i]:12s} {'':>9s} {'':>9s} {'':>8s} {'':>13s} {point[i]:+11.2f}")
            continue
        did = float(d.iloc[0][col])
        u = usual[usual.feature_name == feat]
        if u.empty:
            continue
        med, mad = float(u.iloc[0].median_value), max(float(u.iloc[0].mad_value), floor)
        z = (did - med) / mad
        z = min(z, 0.0) if side == "below" else max(z, 0.0)
        print(f"{NAMES[i]:12s} {did:9.1f} {med:9.1f} {mad:8.1f} {z:+13.2f} {point[i]:+11.2f}")
    print(f"{'charging':12s} {'':>9s} {'':>9s} {'':>8s} {'':>13s} {point[5]:+11.0f}")
    print("\n(Seconds for still / screen off. Small differences: the table's z were worked out by the")
    print(" phone against the exact copy of that night; this re-derivation is a check, not the source.)")

    say("STEP 3  Choose what the forest learns from")
    seen = data[data.day <= target_day].sort_values(["day", "o"], ascending=[False, True])
    window = seen.head(WINDOW_ROWS)
    rows = [vec(r) for _, r in window.iterrows()]
    print(f"Her newest {WINDOW_ROWS} parts of days up to {a.day} (14 days x 4): {len(rows)} available.")
    print(f"Minimum to run: {MIN_TRAINING_ROWS}.", "OK." if len(rows) >= MIN_TRAINING_ROWS else "Too few: no score.")
    if len(rows) < MIN_TRAINING_ROWS:
        return
    print("No labels: nobody tells the forest which days were emergencies. It only learns what")
    print("her ordinary days look like, so anything that stands apart from them is 'unusual'.")

    say("STEP 4  Grow the trees")
    forest, n, limit = grow_forest(rows, a.seed)
    print(f"{TREES} trees. Each takes a random {n} of the {len(rows)} rows and keeps cutting them:")
    print("  pick a random signal -> pick a random cut between its lowest and highest value ->")
    print(f"  split the rows in two -> repeat, at most {limit} cuts deep (log2 of {n}).")
    first = forest[0]
    print(f"\nTree 1 starts by cutting on '{NAMES[first['f']]}' at {first['cut']:+.2f}.")

    say(f"STEP 5  Follow {a.day} {a.block} down tree 1")
    trail = []
    h = path_length(point, first, trail=trail)
    for line in trail:
        print("  " + line)
    print(f"  path length in tree 1 = {h:.2f}")
    normal = [0.0] * 6
    trail = []
    hn = path_length(normal, first, trail=trail)
    print(f"\nA perfectly normal part of a day (all zeros) in the same tree: path length {hn:.2f}")
    print("Unusual points get cut off near the top (short path); ordinary ones sit deep in a crowd.")
    shorter = sum(path_length(point, tr) < path_length(normal, tr) for tr in forest)
    print(f"One tree is luck: its cuts are random. Across all {TREES} trees, {a.day} {a.block} was")
    print(f"isolated faster than the normal part of a day in {shorter} of them. That is why we average.")

    say("STEP 6  Average over all 100 trees, then turn it into a score")
    s, avg = score(point, forest, n)
    sn, avgn = score(normal, forest, n)
    print(f"Average path length: {avg:.2f} cuts   (normal part of a day: {avgn:.2f})")
    print(f"Yardstick c({n}) = {c(n):.2f} cuts: how deep an ordinary point usually sits.")
    print(f"Score = 2^(-{avg:.2f} / {c(n):.2f}) = {s:.3f}   (normal part of a day: {sn:.3f})")

    say("STEP 7  Decide")
    print(f"Threshold {THRESHOLD}: {s:.3f} is {'>=' if s >= THRESHOLD else '<'} {THRESHOLD} -> "
          f"{'FLAGGED: the phone asks the senior' if s >= THRESHOLD else 'not flagged'}")
    print(f"What her phone stored in the database: score {float(t.score):.3f}, "
          f"{'flagged' if t.flagged else 'not flagged'}")
    print("(Close, not equal: every forest is grown from random choices.)")

    say("STEP 8  Run the whole dataset, night by night, like the phone")
    agree = total = 0
    gaps = []
    for day in sorted(data.day.unique()):
        win = data[data.day <= day].sort_values(["day", "o"], ascending=[False, True]).head(WINDOW_ROWS)
        if len(win) < MIN_TRAINING_ROWS:
            continue
        f, nn, _ = grow_forest([vec(r) for _, r in win.iterrows()], a.seed)
        for _, r in data[data.day == day].iterrows():
            sc, _ = score(vec(r), f, nn)
            total += 1
            agree += (sc >= THRESHOLD) == bool(r.flagged)
            gaps.append(abs(sc - float(r.score)))
    print(f"Re-scored {total} parts of days (days with at least {MIN_TRAINING_ROWS} rows to learn from).")
    print(f"Same flag / no-flag as the phone: {agree}/{total} = {agree / total:.0%}; "
          f"average score gap {sum(gaps) / len(gaps):.3f}")
    print(f"Flagged by the phone in this dataset: {int(data.flagged.sum())} of {len(data)}")


if __name__ == "__main__":
    main()
