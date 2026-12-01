#!/usr/bin/env bash
# Copies the SEENior database off the senior's phone (USB cable, USB debugging on).
# Works on our debug builds only (run-as). Read-only: nothing on the phone is changed.
# The copy holds the senior's personal data: it stays in ./phone/, which git ignores.
set -euo pipefail
cd "$(dirname "$0")"
mkdir -p phone
adb devices -l
for f in senior_app.db senior_app.db-wal senior_app.db-shm; do
  # -wal holds the newest writes; without it the copy can be hours out of date.
  adb exec-out run-as com.pup.seenior cat "databases/$f" > "phone/$f" 2>/dev/null || rm -f "phone/$f"
done
ls -l phone
echo "Next: python build_dataset.py"
