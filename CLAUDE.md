# SEENior

**A Mobile-Based Passive Monitoring System for Seniors Using Routine Fingerprinting and Progressive Alert Escalation**

Capstone Project — Department of Information Technology, Polytechnic University of the Philippines (PUP)

---

## 1. What This System Does

SEENior passively monitors elderly individuals (seniors) who live alone or unaccompanied, using only their existing Android smartphone — no wearables required. The app silently learns each senior's daily behavioral routine ("Routine Fingerprint") over a 14-day baseline period, then continuously watches for deviations from that personal baseline. When a meaningful deviation is detected, the system runs through a progressive escalation chain: it first asks the senior directly if they are safe, then notifies a registered family contact if there's no response, and finally alerts an on-duty barangay (local community) responder if the family contact also doesn't respond.

The goal is to close the gap where elderly people living alone go unnoticed for days when something goes wrong — a documented problem in the Philippines — without requiring the senior to wear a device, perform daily check-ins, or learn anything new.

### Core Design Principles

- **Fully passive** — the senior does nothing after initial setup. No daily check-ins, no app interactions required.
- **Personalized, not population-based** — every senior is compared only against their own historical behavior, never against a generic "normal."
- **Privacy-first** — raw behavioral data never leaves the senior's phone. Only alert metadata syncs to the cloud.
- **Offline-first** — full detection works with zero internet connectivity. SMS fallback covers notification when data is unavailable.
- **Human-in-the-loop** — the senior always gets the first chance to self-cancel a false alarm before anyone else is notified.
- **Community-integrated** — the barangay responder is a first-class escalation tier, not an afterthought. This is the project's key local innovation.

---

## 2. The Three User Roles

| Role | Platform | What They Do |
|---|---|---|
| **Senior** | Android mobile app | Onboards once, then the app runs invisibly in the background. Receives wellness check-in prompts and can press a one-swipe SOS button. No login — account is auto-created locally. |
| **Family Contact** | Android mobile app | Pairs with a senior via a time-limited invite code. Receives push/SMS alerts, can acknowledge, escalate, contact the senior, or mark false positives. Can monitor up to 3 seniors. |
| **Barangay Responder** | Web dashboard (desktop browser) | Logs in with a pre-assigned username (credentials are hardcoded/issued by the OSCA officer, not self-registered). Views escalated high-risk alerts, incident logs, and senior records within their assigned barangay. |

Each senior can register up to **5 family contacts**.

---

## 3. System Architecture

```
┌─────────────────────┐     ┌─────────────────────┐     ┌─────────────────────┐
│   SENIOR'S PHONE     │     │  FAMILY CONTACT      │     │  BARANGAY RESPONDER  │
│   (Android, Kotlin)  │     │  PHONE (Android)     │     │  (Web, React)        │
│                      │     │                      │     │                      │
│  - Sensor collection │     │  - Push notifications│     │  - Incident dashboard│
│  - Local SQLite DB   │     │  - Alert dashboard    │     │  - Log history       │
│  - Detection engine  │     │  - Acknowledge/escalate│    │  - Senior management │
│    (on-device)       │     │                      │     │                      │
└──────────┬───────────┘     └──────────┬───────────┘     └──────────┬───────────┘
           │                            │                            │
           │  alert metadata sync       │  push (FCM) / SMS fallback │
           └────────────┬───────────────┴────────────┬───────────────┘
                         │                            │
                ┌────────▼────────────────────────────▼────────┐
                │         CLOUD BACKEND (Render/Railway)        │
                │                                               │
                │  FastAPI (Python) — REST API + auth           │
                │  PostgreSQL — Users, Seniors, Contacts, Alerts│
                │  Firebase Cloud Messaging — push delivery     │
                │  Semaphore PH — SMS fallback delivery         │
                └───────────────────────────────────────────────┘
```

### Why two databases (SQLite + PostgreSQL)?

These are **not duplicates** — they serve different purposes:

- **Local SQLite (on senior's phone)** = detection engine + privacy boundary. All raw sensor data lives and dies here. Runs fully offline. Never uploads raw behavioral data to the cloud.
- **Server PostgreSQL (cloud)** = coordination layer for multi-user access. Only stores alert *metadata* (risk level, timestamp, status) — never raw sensor readings — so family contacts and barangay responders can view status remotely.

Only 3 tables exist in both (`Seniors`, `Contacts`, `Alerts`), and even those have different field sets in each database (the cloud versions are privacy-stripped subsets).

---

## 4. Sensors Used

SEENior uses sensors built into every standard Android smartphone — no extra hardware:

| Sensor | What It Captures | Frequency |
|---|---|---|
| **Accelerometer** | Movement intensity (`movement_score`, 0.0–1.0) and inactivity duration. Also performs real-time **fall detection** via a 3-phase signature (free fall → impact spike → post-fall stillness). | Every 5 minutes (movement); real-time (fall detection) |
| **Gyroscope** | Confirms body rotation during a fall event — used alongside the accelerometer to improve fall detection accuracy. | Real-time during suspected fall events |
| **Step Counter** | Daily cumulative step count — a direct, low-power activity measure that complements the accelerometer. | Daily |
| **Screen State** | Screen idle duration and unlock count — reflects conscious device engagement. | Every 5 minutes |
| **Battery / Charging Status** | Whether the device is charging — gives context (e.g., resting-while-charging is less concerning than stationary-with-draining-battery). | Every 5 minutes |
| **GPS / Location** | Anonymous location cluster ID — **never raw coordinates, never continuous**. Captured only at the exact moment an alert fires. | Alert-trigger only |

**Deliberately excluded:** camera, microphone, continuous GPS, Bluetooth/Wi-Fi scanning — all rejected on privacy or battery grounds.

---

## 5. Detection Pipeline (Three Layers)

Detection runs entirely **on-device** inside the senior's app — no cloud round-trip needed for a detection decision.

### Layer 0 — Fall Detection (real-time, independent of baseline)
Watches raw accelerometer + gyroscope streams continuously for the fall signature. Operates from Day 1 — does not wait for the 14-day baseline. Immediately classified High-risk if detected, bypassing the normal wellness-prompt-first flow in favor of a compressed response window.

### Layer 1 — Median-MAD (every 5 minutes)
For each sensor signal (`inactivity_duration`, `movement_score`, `screen_idle`), compute a **Modified Z-Score** against the senior's personal 14-day rolling baseline, segmented into 4 time blocks (morning / afternoon / evening / night):

```
deviation_score = 0.6745 × |current_value − median_value| / mad_value
```

**Scale factor (added 2026-11-13).** This is the Iglewicz & Hoaglin (1993) Modified Z-Score, so the 2.5 and 3.5 gates sit on the scale that paper's 3.5 cutoff assumes (`MedianMad.MODIFIED_Z_SCALE`). Until 2026-11-13 the code omitted the 0.6745, which made every score ~1.48x high; the gates are unchanged, so the system now needs ~1.48x the deviation to alert. Seed baselines were rescaled with it (`SEED_MARGIN_RATIO` = 0.4 × 0.6745, nap 0.6 × 0.6745) so a seed still behaves as designed. Alerts stored before this date hold the old, higher scores; they age out of the 14-day tolerance window on their own. The demo's injected z = 4.0 is now placed at `median ± 4.0 / 0.6745 × MAD`. The Isolation Forest's own z-features (`AggregateFeatures`) are a separate calculation and did not change. **Not yet re-verified on a phone; the 0.58-era pilot thresholds and "fires 40 min after wake" seed notes were measured on the old scale.**

- `|z|` between 2.5 and 3.5 → moderate anomaly → triggers wellness prompt
- `|z|` ≥ 3.5 → extreme anomaly → triggers wellness prompt (same first step — see escalation flow below)

Median + MAD (not mean + standard deviation) is used because it's robust to outlier days (e.g., one bad week doesn't permanently skew the baseline).

**False-alarm tolerance (added 2026-09-30).** The baseline is never touched, but the 2.5 *trigger gate* can loosen for one signal in one time block. When 2+ alerts there in the last 14 days (`FalseAlarmTolerance.WINDOW_DAYS`, the same window as the baseline) were closed as false alarms — the senior answered "Ligtas po ako" / "I'm fine now" (`self_cancelled`), or a family contact or the barangay marked a false alarm (`false_positive`) — the gate becomes `clamp(median(their z) + 0.25, 2.5, 3.5)`. It can never reach 3.5, so an extreme reading always alerts; evidence with z ≥ 3.5 is discarded (so the demo's injected z = 4.0 cannot loosen anything); SOS, fall and Isolation Forest never pass through this gate; and nothing is stored, so it lapses on its own after 14 days. A reading that clears 2.5 but not the loosened gate is written as a `logged` note and nobody is asked. **Real alerts take the slack back (added 2026-10-05):** each alert in that same signal and block, in the same 14 days, that went past the senior and was acted on rather than closed as a false alarm (`acknowledged_family`, `escalated_barangay`, `resolved`) cancels its share of the raise — the raise is multiplied by `(F − R) / F` for F false alarms and R real ones, and is gone once R ≥ F. The raise converts to minutes as `(gate − 2.5) × effective MAD ÷ 0.6745 ÷ 60` for the two stillness signals; the Demo tab prints that working (`FalseAlarmTolerance.explain`). Evidence is read from `Alerts`, not the `False_Positives` table (which stays unused) — one source of truth, no migration.

**Where the Layer 0 thresholds come from (added 2026-10-14, after the panel asked).** They are engineering starting points, not values taken from one paper, and must not be described as validated. Against the literature (full table and verified citations in `docs/fall-detection-references.md`): impact 25.0 m/s² (2.55 g) sits inside the published upper-fall-threshold range of ~1.8–3.5 g (Bourke, O'Brien & Lyons 2007, *Gait & Posture* 26(2):194–199, doi:10.1016/j.gaitpost.2006.09.012, figures as reported by Bagalà et al. 2012, *PLoS ONE* 7(5):e37062; Li et al. 2009, doi:10.1109/BSN.2009.46); rotation 2.0 rad/s (115 °/s) is below Li et al.'s chest threshold of 200 °/s; free fall 0.31 g and stillness 8 s are **stricter** than published (0.41–0.73 g; a posture check 1–3 s after impact) and the stillness figure is not from a source. The papers use body-worn sensors, so they are a guide for a phone, not proof. Accuracy figures still need a dataset replay (SisFall, Sucerquia et al. 2017, *Sensors* 17(1):198).

**Screen activity excuses stillness (added 2026-10-14).** Inactivity and movement are accelerometer-only, so a senior lying in bed using the phone looks motionless for an hour while plainly awake. When the screen was on within the last 5 minutes (`ScreenEngagement.WINDOW_SECONDS`, read off the same sample's `screen_idle_duration`), an inactivity or movement anomaly is written as a `logged` note and nobody is asked. It applies to those two signals only, after the z-score is computed (the stored score is unchanged) and never to screen idle itself, falls, SOS or Isolation Forest. A real stillness problem alerts once the screen has been quiet for more than 5 minutes. **Unlocking ends a stillness streak (changed 2026-11-30, decided by the user).** A real unlock (`ACTION_USER_PRESENT`), or the screen coming on with no lock screen, now resets `inactivity_duration` the way moving the phone does (`SensorCollectionService.endStillnessForPhoneUse`), and so does a touch or scroll inside SEENior (`MainActivity.dispatchTouchEvent` → `SensorCollectionService.noteTouch`, at most once a second; a phone flat on a table being scrolled barely moves). A screen that is merely on and untouched does **not** reset it (an earlier same-day "screen on = in use" rule was dropped at the user's request). Touches in other apps are not seen: that would need the Accessibility permission, which can read the screen, against §11; the screen-use excuse above still keeps the app from asking while the screen is on. Someone using the phone is awake, and the Home card's live stillness timer must agree with the detector. So `inactivity_duration` now means "without moving, unlocking or touching SEENior", not accelerometer-only; `screen_idle` is unchanged and still its own signal. Readings before 2026-11-30 (the whole pilot) were taken under the old rule; baselines drift to the new one over 14 days, during which stillness scores read slightly low. Known limit: with no lock screen, the alert prompt lighting the screen also counts as an unlock. **Phone use closes a waiting routine alert (added 2026-11-03).** The same idea, applied to an alert that already exists: when the senior makes a real unlock (`ACTION_USER_PRESENT`, not the screen lighting up) (changed 2026-11-23: no longer skipped while the app is on screen, the prompt goes away with the alert, and a phone with no lock screen counts the screen coming on at least 5 s after the alert, since it sends no unlock broadcast. **Decided 2026-11-23:** the prompt covers the lock screen, so in practice the unlock happens after the countdown has ended and that is when the alert resolves; touching the prompt does not count as use), a `pending` alert of type `inactivity`, `movement`, `screen_idle`, `charging` or `ml_flag` that the family has not yet been told about (no `escalated_family` step, not synced) is closed as status `auto_cleared` with timeline step `auto_cleared` / `reason=phone_use` (`AlertEscalator.clearForPhoneUse`, under the escalation lock). SOS never passes through it (falls were added 2026-11-08, see below). It is **not** a false alarm: `auto_cleared` is outside the `self_cancelled` / `false_positive` sets that `FalseAlarmTolerance` reads, so it cannot loosen any gate. Nothing syncs, because the alert never left the phone. Once family has been told, nothing is auto-cleared. **Amended 2026-11-08: an alert the family or barangay already know about can be closed the same way, but only if the server agrees.** On the same real unlock, for a routine anomaly **or a fall** that has reached the cloud (local status `pending` or `escalated_barangay`, `is_synced`), the phone sends `PATCH /alerts/{sync_id}/cancel` with `reason: "phone_use"` (`AlertEscalator.clearEscalatedForPhoneUse`). Falls are included because the commonest false fall is a dropped phone, and picking it up is a real unlock; SOS never is. The server (`phone_use_may_close` in `routes/alerts.py`) closes it as `resolved` with timeline step `auto_cleared_phone_use`, **unless** the trigger is SOS, the family has acknowledged it (status `acknowledged` or step `acknowledged_family`), or a responder has acted on it (`acknowledged_barangay`, `team_sent`, `help_requested`, `responder_unavailable`, `call_result`). Then it stays open and the unchanged alert comes back. The phone closes its own row as `auto_cleared` only when the server reports `resolved`; offline or refused, nothing changes and the next unlock tries again. Still not a false alarm: `auto_cleared` is outside the `FalseAlarmTolerance` sets. A text already sent to family cannot be recalled. Nothing new is stored on the phone's unlock; the server learns only that the senior used the phone at the moment it closes the alert.

**Fall tolerance (added 2026-10-12).** A senior with a failing grip drops the phone, and a dropped phone looks like a fall. Layer 0 therefore adapts the way Layer 1's gate does, but only on two gates: when 2+ fall alerts in the last 14 days were closed as false alarms (`self_cancelled` / `false_positive`), `FallTolerance` raises `impactMin` and `stillnessMs` by 5% per false alarm, capped at +30% (impact 25.0 → at most 32.5 m/s², stillness 8 s → at most 10.4 s). Free fall and rotation never move, SOS never passes through it, and a textbook fall still confirms at the cap. Fall alerts acted on (`acknowledged_family`, `escalated_barangay`, `resolved`) take their share back by `(F − R) / F`. Nothing is stored as state: the raise is recomputed from `Alerts` on every poll and lapses after 14 days. Each fall alert records the thresholds it was judged against, plus the counts that earned them, in `Alerts.fall_tolerance` (local, migration 5→6) and, when the alert escalates, in the cloud `alerts.fall_tolerance` (migration 0015). That column is a setting and two counts, **not** a sensor reading, so it syncs; `fall_evidence` (what the gates measured) syncs too from 2026-10-14 (see below). **Longer answer window (added 2026-10-13).** While that raise is in force (`FallTolerance.Result.raised`, so net of real falls), a fall alert gives the senior 120 s to answer instead of 60 s, because a senior who keeps cancelling is likely across the room from a dropped phone. The alert stays High with the full alarm and still escalates to family and barangay when the time runs out. The window is read off the alert's own `fall_tolerance` note (`FallTolerance.windowSeconds`, mirrored by `senior_window()` in `escalation.py`), so nothing new is stored and no migration is needed. **Fall evidence in the cloud (added 2026-10-14, at the panel's request).** The defense panel asked to see in the database which phases satisfied a fall alert. The phone already stored what each gate measured in `Alerts.fall_evidence` (free fall ms, impact peak m/s², stillness ms, rotation peak rad/s); it now also sends that string when the alert escalates, into the cloud `alerts.fall_evidence` (migration 0017). It is four summary figures (durations, a peak magnitude, a peak angular speed), never the sample stream, so the raw-sensor boundary in §11 holds; the server accepts only `key=number;key=number` and only on `fall_pattern` alerts. The barangay dashboard's alert details show it as a phase checklist against the thresholds in force (`fall_tolerance`). Note the cloud only receives an alert once it escalates past the senior, so a fall the senior cancels is visible locally but not in Postgres. **Fall context (added 2026-10-21, at the panel's request):** the panel asked how the system treats a sleeping senior dropping the phone versus an active senior falling while walking, and to see it in the database. Each fall alert now records `fall_context` (local `Alerts`, migration 7→8; cloud `alerts.fall_context`, migration 0019): `pre_dev` (mean distance of the phone's acceleration from 1 g over the 2 s before the free fall), `active` (1 when `pre_dev` ≥ `FallContext.ACTIVE_MIN`, **1.0 m/s² since 2026-11-12, was 1.5**; an engineering starting point, read off an 8-person walk test in `docs/evidence`, not validated on seniors). The phone also derives a still (< 0.5) / gentle / moving (≥ 1.0) band from `pre_dev` (`FallContext.levelOf`) for the recorder's graphs; it is **not** written into `fall_context` (the cloud accepts only `key=number` pairs) and is not shown in the family app or dashboard yet, and `night` (1 in the senior's night block), e.g. `pre_dev=0.1;active=0;night=1`. Two derived figures and a flag, never samples, so the §11 boundary holds. **It is a record, not a rule:** the detector and `FallTolerance` do not read it (a test asserts that), so the honest answer to the panel is that the system adapts through the tolerance gates and *shows* the situation in the row, not that it classifies the scenario. The barangay dashboard does not display it yet (dashboard lane). Supporting reference: Luque et al. 2014 (`docs/fall-detection-references.md`, ref 7). **Fall trace (added 2026-11-10, at the panel's request):** the panel asked to see the working behind `pre_dev` in the database. A confirmed fall now also records `fall_trace` (local migration 8→9, cloud 0023): the 2 s of `|acceleration − 1 g|` figures, one per reading, oldest first. `sum` is their total and `pre_dev` is `sum ÷ n`. This amends the raw-data boundary in §11 (read that amendment before describing it); it is still a record, not a rule.

### Layer 2 — Isolation Forest (once daily)
Runs on the previous day's aggregated data (`Daily_Aggregates` table) across **all signals simultaneously**. Catches the case where no single signal crosses its individual threshold, but the *combined* pattern for the day is statistically unusual for that senior. Unsupervised — requires no labeled anomaly data (which can't ethically be collected for real emergencies).

**One-sided features and threshold (added 2026-10-14).** The forest scores "unusual", which is symmetric, and on 10-10..12 it flagged three busy afternoons (steps z +3 to +27). `AggregateFeatures.vector()` now keeps only the worrying side of each z-score: movement, unlocks and steps keep z <= 0; inactivity and screen idle keep z >= 0. The flag threshold moved from 0.58 to **0.64**, read off 200 simulated runs per scenario on days that vary like the pilot's (`AggregateSimulator.ORDINARY_SPREAD` = 1.5 z): about 90% of a long stillness flags, about 1% of an ordinary day. It stays one fixed number for every senior because false flags held at 1-2% across simulated seniors with 0.75, 1.5 and 3.0 z of day-to-day variation; stillness is caught less often for the most irregular (53%). Evidence and limits: `docs/isolation-forest-threshold.md`; reproduce with `ThresholdCalibrationTest`. These are simulated rates, not validated accuracy.

### Layer 3 — Fuzzy Logic (per detected anomaly)
Takes the Layer 1 and/or Layer 2 output plus contextual factors (time of day, onboarding profile) and assigns a final **risk level: Low / Medium / High**. Low-risk anomalies are logged only — no notification. Medium triggers the wellness prompt. High triggers immediate/faster escalation.

### Why three layers and not one
Each catches what the others miss: Median-MAD catches sudden single-signal spikes in real time; Isolation Forest catches gradual multi-signal drift that no individual threshold would flag; Fuzzy Logic turns raw anomaly signals into a graduated, proportionate response instead of a binary alarm.

---

## 6. The 14-Day Baseline & Cold-Start Solution

A senior's Routine Fingerprint requires 14 days of real sensor data to be statistically reliable (Median/MAD need enough samples per time block to be stable; 14 days = 2 full weekly cycles).

**Problem:** the senior is unprotected for those first 14 days if the system has no data yet.

**Solution — Onboarding Questionnaire (warm-start / seed baseline):**
During first-time setup, the senior answers a few simple questions:

- Wake time
- Sleep time
- Whether they nap, and if so, nap time + duration
- Self-reported activity level (low / moderate / high)

These answers are converted into **conservative, wide-margin seed values** that pre-populate the Baseline table before any real sensor data exists — e.g., wake time defines when "morning" monitoring starts; nap time + duration creates a suppression window so a normal nap never triggers a false alarm. Real sensor data progressively replaces these seed values starting Day 1, fully replacing them by Day 14 (`seed_baseline_generated` flag tracks this transition).

**The SOS button works from Day 1 regardless of baseline status** — passive detection ramps up conservatively over 14 days, but conscious emergency response is never gated behind the learning period.

---

## 7. Escalation Flow

```
Anomaly detected (any risk level ≥ Medium, or fall detected, or SOS pressed)
            │
            ▼
   Wellness prompt → senior's screen
   "Are you safe and well?" (formal phrasing — NOT "Are you okay?", flagged as slang by panel)
   Senior has a response window to self-cancel
            │
   ┌────────┴────────┐
   │                 │
Responds "safe"   No response / "I need help"
   │                 │
Alert cancelled       ▼
                Family contact notified
                (push notification + SMS fallback via Semaphore PH)
                Family has a response window to acknowledge
                   │
          ┌────────┴────────┐
          │                 │
   Acknowledges        No acknowledgment
          │                 │
   Escalation halted        ▼
                    Barangay responder notified (web dashboard only, no SMS)
                    Final tier — reached even if family is unreachable, but staffed
                    only during the hall's duty hours (see below)
```

**The barangay tier is not a 24-hour service (corrected 2026-11-05).** The alert always reaches the dashboard, even when family is unreachable, but a responder only works it while the hall is open. The dashboard's current setting is Monday to Friday, 8:00 to 17:00 Manila time, plus a "Hall closed today" switch (`HALL_OPEN_HOUR` / `HALL_CLOSE_HOUR` in `barangay-dashboard/src/dispatch.js`; the switch is kept per browser until a shared closed-days table exists). Outside those hours the alert is labelled "after hours" and **waits there until the hall opens**. Detection and escalation are unchanged. The apps must therefore never imply the barangay answers at any hour or promise a response time: the senior and family wording says the barangay responds during duty hours, and the Terms (section "Not an Emergency Service") say no response time is guaranteed. **After-hours notice (built 2026-11-05).** When the hall is shut, the senior and family apps show a card with the duty hours and tap-to-call hotlines (the dialler opens pre-filled; no call permission), on the SOS countdown, the senior Home and Alerts tab while an alert is open, and the family alert, acknowledged and welfare-check screens (`ui/AfterHoursNotice.kt`). The list and hours are served from the public `GET /config/after-hours` (`backend/app/core/after_hours.py`), cached on the phone and bundled as `AfterHoursConfig.DEFAULT`, which must carry the same numbers (a unit test compares the two). The hotline numbers came from the barangay's posted sheet and have **not been confirmed with each office**. **Closed days (built 2026-11-05, migration 0021, not yet applied to Supabase).** Table `hall_closed_days` (`barangay`, Manila `day`, `set_by_user_id`; unique per barangay and day). `GET /config/after-hours` now carries `closed_days` (today onward; optional `?barangay=`, otherwise every barangay's days, fine for the one-hall pilot), which the phones already parsed. A signed-in responder marks their own barangay's days with `GET/PUT/DELETE /config/hall-closed-days[/{day}]` (today to 60 days ahead). It changes what the apps say only; escalation never reads it (a test asserts that). Still to do on the dashboard lane: replace the per-browser `useHallClosed` localStorage with those endpoints.

**Seniors with no family contact.** Where a senior has no active family contact — they chose "Lives alone" at sign-up, or every pairing has been unlinked — tier 2 has no recipient and the chain compresses to **senior → barangay**, skipping the family response window rather than waiting it out on nobody. This is evaluated per alert from the live contact rows (`has_family_tier()` in `backend/app/api/escalation.py`), never from a stored flag, so a senior who pairs a family contact later is automatically restored to the full three-tier chain with nothing to reconfigure. The timeline records a `no_family_contact` step — deliberately *not* `escalated_family_server`, which would claim a notification that was never sent. The barangay dashboard shows a "Lives alone" badge on these incidents so the responder knows nobody else is on the way.

The senior app mirrors this in the UI only: a senior living alone gets **Home / Profile** instead of the four tabs, with Invite and Contacts re-parented under **Profile → Family contacts** so pairing later is still reachable. `Seniors.living_arrangement` drives *tab visibility only* — never escalation — and pairing a contact flips it back automatically. Keep those two decisions separate: a stale UI flag must never be able to misroute an alert.

**One quiet spell, one alert (added 2026-11-30).** Stillness (`inactivity`), low `movement` and the untouched phone (`screen_idle`) share one open alert per senior (`AlertDao.getActiveRoutineAlert`, `MedianMadDetector.ROUTINE_TRIGGERS`). Before this, a quiet spell usually opened two alerts, so the senior was asked twice and the family and barangay saw two incidents (9 such pairs in the cloud by 11-30). A later signal joins the open alert: it may raise the level, never lower it, and is written once as a `signal_joined` step (`trigger`, `risk`); the alert keeps the type, score and figures of the signal that opened it. Falls, SOS and `ml_flag` stay separate. Known cost: `FalseAlarmTolerance` counts a cancelled alert only for its own `trigger_type`, so the joined signal earns no slack from it. The pilot numbers in Chapter 4 were counted before this change.

**When the app will ask, shown to the senior and family (added 2026-11-30).** The detector's per-signal decision is one function, `MedianMadDetector.decide()` (safe side → z-score → 2.5 gate → raised gate → screen excuse → fuzzy risk), used by `evaluate()` and by the screens, so they cannot disagree. Senior Home, below SOS: a "My routine right now" card (`ui/home/RoutineNow*.kt`) with the part of the day, the stillness so far (latest `Sensor_Data`, clipped like the detector), a now → usual → limit bar, and "If you stay still until about X, the app will ask…". X is found by stepping the coming 5-minute readings through `decide()` with the block's real gate, and is the earlier of stillness and the untouched phone. Night, the declared nap, recent screen use and an already-open routine alert each replace the time with a plain line. **Night is not "never asked" (corrected 2026-11-30):** with full night rest the fuzzy step still answers Medium for an extreme reading, so the night line and its "?" are computed per senior by stepping `decide()` through the night block (`SeniorAsk.nightWorking`): "Not asked during your usual sleep" only when the night ends first, else "At night the app asks only after about X"; a reading over 15 min old hides the count. Senior My routine: an "asks after" box per part of the day with a "?" working (`ui/routine/SeniorAsk.kt`). Family Daily routine card: the same box, from the cloud fingerprint, always "about" because the raised gate is not in the cloud, hidden while a block is still the setup guess, no live count (`ui/family/RoutineAskWording.kt`). All display only; nothing new leaves the phone.

**SOS button** (one-swipe, senior-initiated) bypasses the normal wait times — it has only a short cancellation window (to catch accidental presses) and then notifies all parties simultaneously. The server's backstop for SOS waits the 10 s cancel window only, with none of the 30 s grace other alerts get (changed 2026-11-10 after a drill reached the barangay at +44 s).

**Important interface requirement (from panel feedback):** the senior-facing wellness prompt must show *why* it's asking — a plain-language reason derived from what triggered the alert (e.g., "We noticed you haven't moved in a while during your usual active hours") — not just a bare "are you okay" with no context. This is built from the `trigger_type` and `time_block` fields already in the Alerts table; no extra database fields needed.

**Language preference:** the senior app supports an English/Filipino toggle, set during onboarding, stored in `Senior_Onboarding`. All senior-facing prompts and buttons must exist in both languages.

---

## 8. Database Schema (Reference)

### Local SQLite (on senior's phone) — 10 tables
`Seniors`, `Contacts`, `Sensor_Data`, `Daily_Aggregates`, `Baseline`, `Alerts`, `Pending_Alerts`, `False_Positives`, `ML_Model_Metadata`, `Senior_Onboarding`

### Server PostgreSQL (cloud) — 4 core tables
`Users`, `Seniors`, `Contacts`, `Alerts` (plus `device_tokens`, `pooks`, `routine_baseline` added 2026-10-19, `routine_baseline_history` added 2026-11-14, `routine_timing` added 2026-11-15, `isolation_forest_scores` added 2026-12-01, and `daily_aggregates` added 2026-12-01)

### Tables that exist in both (with different field sets)
`Seniors`, `Contacts`, `Alerts` — local versions have full detection-relevant fields; cloud versions are privacy-stripped metadata-only subsets.

### Cloud PostgreSQL field lists (as of migration 0004; `alerts.fall_tolerance` added in 0015, `alerts.fall_evidence` in 0017; a fifth table, `routine_baseline`, in 0018)

- **`routine_baseline`** (migration 0018) — `id`, `senior_id`, `feature_name` (`inactivity_duration` / `movement_score` / `screen_idle_duration` / `screen_unlock_count` / `step_count`), `time_block` (`morning` / `afternoon` / `evening` / `night`), `median_value`, `mad_value`, `sample_count`, `is_seed`, `updated_at`. Unique on `(senior_id, feature_name, time_block)`, so at most 20 rows per senior. See the 2026-10-19 amendment in §11.

- **`users`** — `id`, `username`, `password_hash` (nullable — null for Google-only accounts), `role` (`family_contact` / `barangay_responder`), `full_name`, `phone`, `email` (nullable/unique — family sign-in identity; barangay responders log in by `username` instead and leave this null), `google_sub` (nullable/unique — Google's stable per-account ID), `barangay` (scopes a barangay responder's dashboard queries; unused for family contacts), `is_active`, `created_at`, `two_factor_enabled` + `two_factor_phone` (migration 0020, default false / null — see the 2026-11-02 note in §11), `deleted_at` / `deletion_reason` / `deletion_note` (nullable — soft account deletion, see §11a).
- **`seniors`** — `id`, `sync_id` (anonymous UUID used for all cloud-facing references, per §11), `first_name`, `last_name`, `age`, `gender`, `barangay`, `address` (joined PSGC-validated string), `mobile_number`, `invite_code` (nullable, 6-digit, time-limited), `invite_code_expires_at`, `created_at`, `deleted_at` / `deletion_reason` / `deletion_note` (nullable — soft account deletion, see §11a).
- **`pooks`** (migration 0016, reference data) — `id`, `barangay`, `name`, `description`, `sector` (`north`/`south`). Barangay U.P. Campus's 16 pooks, seeded by the migration. `seniors.pook_id` (nullable FK) records which one a senior lives in; the senior picks it, optionally, in sign-up or Edit Profile. **A label only:** the barangay dashboard shows it (badge on incidents and the roster, a roster filter, a line in Senior Details) so a responder knows which area an alert is in. Escalation never reads it, so a missing or stale pook cannot misroute an alert. No per-pook responder assignments exist yet.
- **`contacts`** — `id`, `senior_id`, `user_id`, `contact_type` (`family` / `barangay_responder`), `relationship_label` (nullable — e.g. "daughter", "son"; named `_label` to avoid colliding with SQLAlchemy's `relationship()`), `created_at`. Unique on `(senior_id, user_id)` — one contact row per senior/family pairing.
- **`alerts`** — `id`, `sync_id`, `senior_id`, `risk_level` (`low`/`medium`/`high`), `trigger_type` (`inactivity`/`movement`/`screen_idle`/`charging`/`sos`/`ml_flag`/`fall_pattern`), `status` (`pending`/`acknowledged`/`escalated`/`resolved`/`false_positive`), `location_cluster_id` (nullable — a precision-9 geohash, ~5 m; **precise, not anonymous**, despite the legacy column name. Older rows hold ~150 m precision-7 values. See §11), `escalation_steps` (JSON), `created_at`, `resolved_at`, `fall_evidence` (nullable, migration 0017 — fall alerts only: what each detector gate measured, e.g. `ff=400;imp=35.0;still=10500;rot=4.5`; four summary figures, never sensor samples), `fall_tolerance` (nullable, migration 0015 — fall alerts only: the detector thresholds in force and the false/real counts behind them, e.g. `impact_min=27.5;base_impact=25.0;still_ms=8800;base_still=8000;false=2;real=0`; settings and counts, never sensor readings), `fall_context` (nullable, migration 0019 — see §5), `fall_trace` (nullable `TEXT`, migration 0023 — confirmed falls only: the 2 s of per-reading distance-from-1-g figures behind `pre_dev`, e.g. `dev=0.0034,0.0034,...`; **the one per-reading series that leaves the phone, see the §11 amendment of 2026-11-10**), `ml_evidence` (nullable, migration 0032 — `ml_flag` alerts only: the Isolation Forest's score and the six figures it judged, e.g. `score=0.6712;thr=0.64;rows=23;move=1.20;still=2.31;idle=0;unlock=0.50;steps=1.80;charging=0`; also on `alert_outcomes`, see the §11 amendment of 2026-12-01), `routine_evidence` (nullable, migration 0033 — Median-MAD alerts only: the score behind Medium/High, e.g. `z=2.84;gate=2.50;value=4320;usual=1800;mad=600`; also on `alert_outcomes`).

None of the fields above are raw sensor/behavioral data — they're identity, pairing, and alert-metadata fields added as pairing/auth features were built (multi-senior linking, Google Sign-In, PH address validation). The privacy boundary from §11 (no raw sensor data leaves the senior's device) remains intact.

### Key fields worth knowing
- `Alerts.trigger_type` — what caused the alert: `inactivity`, `movement`, `screen_idle`, `charging`, `sos`, `ml_flag`, or `fall_pattern`
- `Alerts.risk_level` — `low` / `medium` / `high`, assigned by Fuzzy Logic
- `Alerts.deviation_score` — the Median-MAD z-score (NOT used for Isolation Forest output — IF uses `trigger_type = 'ml_flag'` instead, since its score mechanism is path-length-based, not z-score-based)
- `Alerts.escalation_steps` — JSON array logging the full escalation timeline for audit purposes
- `Alerts.outcome_reason` (added 2026-11-16; local migration 11→12, cloud migration 0026, applied to Supabase) — one fixed code the senior must tap *after* answering "I'm safe" / "I'm fine now" to an anomaly or fall alert, so the team can count dropped phones, real falls that turned out fine and explained quiet spells, which `self_cancelled` alone cannot tell apart. Falls: `phone_dropped` / `fell_fine` / `other`; routine anomalies: `unused_fine` / `left_behind_fine` / `other`. Fixed codes only, **except** `other`, which lets the senior type a reason of at most 120 characters (added 2026-11-16, v1.75, local migration 12→13, cloud migration 0029: `alerts.outcome_detail` and `alert_outcomes.outcome_detail`; the server refuses it with any other code, it is shown in no app or dashboard, and the consent form must mention it; it is the one free-text field on an alert). Never asked for SOS (`OutcomeReasons`, `OutcomeMessages`, `PromptStage.OUTCOME`). **It cannot be skipped and has no timer** (changed 2026-11-16, v1.71): closing the alert writes an `outcome_pending` step into `escalation_steps` (`AlertEscalator.selfCancelledSteps`), and `AlertDao.observeAwaitingOutcome` finds it, so the question returns on the next app start until a button is pressed. It also follows "I'm fine now" on the Home card. Limits: the Home button cannot be blocked and no notification reminds the senior, so it returns when the app is next opened; alerts closed before v1.71 carry no marker and are never asked. **A record, not a rule:** the answer comes after the alert is already closed, so it can neither reopen nor escalate it, and detection, escalation and `FalseAlarmTolerance` never read it. An alert that already escalated has its answer patched onto the `alerts` row (`PATCH /alerts/{sync_id}/outcome`, set once). **An alert the senior cancelled inside the response window now reports its answer too (changed 2026-11-16, v1.72, migration 0027, `alert_outcomes`; `POST /alerts/outcomes`).** That table holds only: the phone's own alert id, trigger type, risk level, time block, when it fired and the answer code. It is not a copy of the alert (no location, fall evidence, fall trace, deviation score or steps), it notifies no one, no app or dashboard shows it, and nothing reads it for any decision. Analysis therefore reads two places: `alerts.outcome_reason` (escalated) and `alert_outcomes` (cancelled in the window). **A cancelled SOS is recorded too (added 2026-11-16, v1.73, migration 0028):** no question is asked, the phone writes `sos_cancelled` by itself when the swipe is cancelled inside its 10 s window, so accidental swipes can be counted; every `alert_outcomes` row also carries `cancelled_after_seconds` (fired → closed), which for an SOS separates an instant slip from a deliberate change of mind. The alert route (`PATCH /alerts/{id}/outcome`) still refuses an SOS; only `POST /alerts/outcomes` takes `sos_cancelled`.
- `Baseline.median_value` / `Baseline.mad_value` — per feature, per time_block; this is the Routine Fingerprint
- `Senior_Onboarding.seed_baseline_generated` — flag tracking warm-start → real-baseline transition
- `Contacts.contact_type` — `family` or `barangay_responder`

---

## 9. Tech Stack

| Layer | Technology | Notes |
|---|---|---|
| Senior + Family mobile apps | **Kotlin / Java**, Android SDK, min API 26 (Android 8.0) | API 26 chosen specifically for Foreground Service support (continuous background sensor access without being killed by the OS) |
| Local on-device DB | **SQLite** (consider Room as the ORM layer over it) | Offline-first, no server dependency for detection |
| ML on-device or hybrid | **Scikit-learn** Isolation Forest, exported as `.pkl`, trained server-side and shipped to device, or run via lightweight inference | |
| Backend API | **Python + FastAPI** | REST endpoints, auth, alert routing |
| Cloud database | **PostgreSQL** | Multi-user concurrent access for dashboards |
| Push notifications | **Firebase Cloud Messaging (FCM)** | Free tier sufficient for pilot scale |
| SMS fallback | **Semaphore PH** | Philippine SMS gateway, ~₱0.50/SMS |
| Web dashboard (barangay) | **React** (Vite) | Desktop browser, not mobile |
| Hosting | **Render** or **Railway** | Free tier for pilot |
| Testing | **JUnit + Mockito + Espresso** (Android), **Pytest** (backend) | Mockito is used to *simulate* sensor data for accuracy testing — there is no waiting for real emergencies |
| Dev DB tools | **DB Browser for SQLite**, **pgAdmin 4** | |

---

## 10. Accuracy & Performance Targets (Pilot Validation Goals)

| Metric | Target |
|---|---|
| Anomaly detection accuracy | ≥ 85% |
| False-positive rate | ≤ 15% |
| Battery consumption increase | ≤ 10% (stretch goal documented elsewhere as < 5%/day) |
| Alert delivery time | ≤ 30 seconds |

Detection accuracy is validated via **simulated sensor data injection** in test cases, not by waiting for real senior emergencies — that would be unethical and impractical. Known sensor values are injected (e.g., simulate prolonged inactivity, simulate a fall) and the system's output is checked against the expected ground truth.

---

## 11. Privacy & Security Requirements (Non-Negotiable)

- Raw sensor data **never** leaves the senior's device. Period.
  - **Amended 2026-10-19, at the panel's request to see seniors' real routines.** The Routine Fingerprint (the local `Baseline` table: a median and a MAD per feature per time block over the trailing 14 days, 20 rows at most) now syncs to the cloud table `routine_baseline` (migration 0018), so the family app and the barangay dashboard can show it. It is a statistical summary, not a sensor reading. **Still never leaves the phone: `Sensor_Data` and `Daily_Aggregates`** (the per-day history), and no one may add them to this sync. One row per cell, overwritten in place on every sync: the current fingerprint (the daily copies kept since 2026-11-14 are a separate table, see the next amendment). The phone sends it from the heartbeat only when it changed (`RoutineSyncer`); the server accepts only the five known features and four time blocks (`schemas/routine.py`). Read access is the same scoping as everything else: `GET /seniors/{sync_id}/routine` needs an active family pairing or a responder covering that barangay, and anyone else gets a 404. The barangay dashboard shows it behind a "View routine" click that is written to its access log. Deleting a senior's account deletes their `routine_baseline` rows. Seed rows are flagged `is_seed` so a viewer can tell questionnaire guesses from learned values.
  - **Amended 2026-11-14, so the family and the barangay can see how a routine was learned.** The phone now keeps one copy of the fingerprint per day (local `Baseline_History`, migration 9->10) and sends the last 30 days to the cloud table `routine_baseline_history` (migration 0024): `day`, feature, time block, median, MAD, sample count, `is_seed`, `is_estimate`; at most 20 rows a day, 600 in all, older days trimmed on every upload. **This is the first time the fingerprint's history leaves the phone**, so "never a history" above no longer holds for it. It is still a statistical summary, not a sensor reading: `Sensor_Data` and `Daily_Aggregates` still never leave, and nothing per-day or per-reading is added. `is_estimate` marks days the phone worked out afterwards by replaying the nightly update over its stored `Daily_Aggregates` with *today's* rules (`BaselineHistoryRecorder`), because the older fingerprints were overwritten and never saved; `false` is a copy it saved that day. An estimate follows the same trend but is not what the detector used that day (the thin-block filter arrived 2026-09-17, the 0.6745 seed scale 2026-11-14), and the apps must say so in plain words, never as "reconstructed"/"recorded". Written by `PUT /seniors/{sync_id}/routine/history` (authenticated senior), read by `GET /seniors/{sync_id}/routine/history` under the same scoping as `/routine` (active family pairing, or a responder covering that barangay; anyone else 404). Deleted with the senior's account. A record, not a rule: detection never reads it. Say it plainly in the paper: "a 30-day series of daily fingerprint summaries is shared with the family and the barangay under RA 10173 §12(c); the readings behind them are not." Family app: the trend is drawn inside each block of the Daily routine card (`ui/family/FamilyRoutineHistory.kt`), only for blocks that real days have moved off the setup answer. Dashboard display is owed by the dashboard lane (`docs/handoff-routine-history.md`).
  - **Amended 2026-11-15, so the card can say when each part of the day runs and when the senior is usually active.** A single row per senior in the cloud table `routine_timing` (migration 0025, **not yet applied to Supabase**): the four block start times (minutes after midnight, from the wake and sleep times typed at setup, the same `SeedBaselineGenerator.computeTimeBlocks` detection uses) and two observed figures, the median time the phone first saw the senior sustainedly active in the **morning** block and last active in the **evening** block over the last 14 days (`wake_minute` / `evening_last_minute`, each with the number of days behind it). The observed pair is **never one day**: the phone sends it only from 3 days and the server drops it to null below 3 (`MIN_OBSERVED_DAYS`), so this is a summary like the fingerprint, not "what the senior did yesterday". Collecting it needed two nullable columns on the local `Daily_Aggregates` (`first_active_minute`, `last_active_minute`, local migration 10->11), filled at roll-up time by `ActiveTimes` because the raw readings are gone afterwards. **Still never leaves the phone: `Sensor_Data` and the per-day `Daily_Aggregates`; the per-day active minutes stay local, only their 14-day median is sent.** Written by `PUT /seniors/{sync_id}/routine/timing` (authenticated senior), read inside `GET /seniors/{sync_id}/routine` as `timing` under the same scoping; deleted with the senior's account. **A record, not a rule:** detection and escalation never read it, and the blocks do **not** move to follow it, so the honest description is "the hours come from the setup answers; the usual first/last active time is what the phone saw". Known limit: it only sees readings inside a block, so a senior who rises earlier than the wake time they typed shows the typed time, never an earlier one. Making the blocks themselves follow the observed times (re-bucketing the baseline) was considered and deliberately **not** built before the panel. Family app: `ui/family/RoutineTimingWording.kt`, plus a "Yesterday, the usual was ..." line from the 30-day history (`RoutineHistorySummary.previousDay`). Dashboard display is owed by the dashboard lane. **Afternoon added 2026-11-25 (migration 0031, applied to Supabase 2026-11-25):** `routine_timing.afternoon_last_minute` / `afternoon_last_days`, the median time the phone last saw the senior active in the afternoon block, under the same 3-day floor. No new phone column: `Daily_Aggregates.last_active_minute` already exists for every block. It exists so the barangay dashboard's routine card can say "Usually active until about ..." for the afternoon like the senior's own screen does; phones on an older app send nothing and the card shows no line for it. The seven test phones (81, 83, 90, 95, 98, 104, 105) carry a simulated value until their own app syncs.
  - **Amended 2026-11-10, at the panel's request to see the working behind a fall's `pre_dev`.** A *confirmed* fall alert now carries `fall_trace` (local `Alerts`, migration 8→9; cloud `alerts.fall_trace`, migration 0023): `dev=0.0034,0.0034,...`, one figure per accelerometer reading in the 2 s before the free fall, oldest first, each `|total acceleration − 9.80665|` in m/s² to four decimals. Adding them gives `fall_context`'s `sum`; dividing by `n` gives `pre_dev`. **This is the first per-reading series to leave the phone**, so the sentence above is no longer true without this exception. What stays on the phone: the three axes, orientation, timestamps, the gyroscope stream, `Sensor_Data` and `Daily_Aggregates`. It leaves only when a confirmed fall escalates past the senior (a cancelled fall stays local), never for any other trigger, and the server accepts only that exact shape (at most 256 figures; `schemas/alert.py`). It is deleted from the cloud when the senior deletes their account (`delete_senior`). A record, not a rule: no gate reads it (a test asserts the verdict is unchanged). Say it plainly in the paper: "the 2-second movement series around a confirmed fall is shared with the family and the barangay under RA 10173 §12(c); nothing else per-reading is." Still to do on the dashboard lane: show it in alert details behind a click that is written to the access log, as "View routine" is.
  - **Amended 2026-11-16, so the team can count the false alarms the senior cancels.** An alert the senior closes inside the response window used to stay entirely on the phone ("a cancelled fall stays local"). It still does, **except** for one small record written when the senior answers the required "what happened" question: cloud table `alert_outcomes` (migration 0027), one row per such alert with the phone's alert id, trigger type, risk level, time block, when it fired and the answer code. That discloses that a (cancelled) alert happened and what the senior said it was. It is **not** vital-interest sharing: it is for evaluating the system, so it rests on the participants' informed consent (Chapter 3, Ethical Considerations), which the consent form must therefore mention. Never in it: location, fall evidence or trace, deviation score, escalation steps, sensor readings. It notifies no one, is shown in no app or dashboard, is deleted with the senior's account, and no detection or escalation code reads it. Say it plainly in the paper: "for an alert the senior cancelled, the cloud keeps only its type, time and the senior's one-tap answer."
  - **Amended 2026-11-16 (second), so the 5-minute sampling cycle can be shown from the database.** Cloud table `sampling_daily` (migration 0028): per senior per finished day, how many 5-minute readings the phone collected in each time block (about 288 a day when it runs all day), last 30 days, written by `PUT /seniors/{sync_id}/sampling` from the heartbeat (`SamplingSyncer`, built from the `sample_count` already in local `Daily_Aggregates`). **Counts only:** no reading, and it says nothing about what the senior did, only whether the phone was collecting. It does show when a phone was off or frozen, which is the point (it explains why a baseline is not learning). `Sensor_Data` and `Daily_Aggregates` still never leave. A record, not a rule; deleted with the account. Today's blocks are left out until the day ends, so a day appears the next morning.
  - **Amended 2026-12-01, so the database shows why the Isolation Forest flagged (decided by the user).** An `ml_flag` alert now carries `ml_evidence` (local `Alerts`, migration 15→16; cloud `alerts.ml_evidence` **and** `alert_outcomes.ml_evidence`, migration 0032, applied to Supabase 2026-12-01): the forest's score, the 0.64 threshold, how many usable block-days it trained on (`rows`), and the five one-sided z-features of `AggregateFeatures.vector` as positive numbers (`move`/`unlock`/`steps` = MADs *below* usual, `still`/`idle` = MADs *above*), plus `charging` (`detection/MlEvidence.kt`). This **reverses the 2026-11-16 rule that `alert_outcomes` carries no score**, for `ml_flag` only, so a flag the senior cancelled is visible too. Summary figures for the one flagged block, never readings: `Sensor_Data` and `Daily_Aggregates` still never leave, and per-night scores for unflagged blocks are deliberately not sent. Flags raised before this are filled in by the phone afterwards (`AlertEscalator.syncMlEvidence`, from the watchdog) and sent with `PATCH /alerts/{sync_id}/ml-evidence` (set once, finds the `alerts` row or the `alert_outcomes` record); those carry `est=1`: the score is the one stored that night, the five figures are recomputed against the fingerprint saved for that day (`Baseline_History`), or today's if none, and `rows` is absent. The server accepts only that fixed key set with unsigned numbers. A record, not a rule; shown in no app or dashboard yet; the consent form must mention it alongside `alert_outcomes`.
  - **Amended 2026-12-01 (second), so the database shows the number behind a routine alert's Medium/High (decided by the user).** A Median-MAD alert (`inactivity`, `movement`, `screen_idle`) now carries `routine_evidence` (cloud `alerts.routine_evidence` and `alert_outcomes.routine_evidence`, migration 0033; phone `detection/RoutineEvidence.kt`): `z` (the Modified Z-Score), `gate` (the trigger gate in force, 2.5 or the raised gate; stored on the phone from local migration 16→17 as `Alerts.gate_value`, so older alerts lack it), and `value` / `usual` / `mad` (the reading, the senior's usual for that block and its effective MAD; seconds for stillness and screen idle, 0–1 for movement). **This is the first time a deviation score leaves the phone**, reversing the old "no deviation score" note on `CreateAlertRequest`. One summary line per alert, never the reading stream; `Sensor_Data` and `Daily_Aggregates` still never leave. A severity raise replaces it with the new figures (`PATCH /alerts/{id}/severity`); a joined signal keeps the opening signal's figures. Older alerts already in the cloud, of any age, are filled in by the watchdog (`AlertEscalator.syncRoutineEvidence`, `PATCH /alerts/{sync_id}/routine-evidence`, set once). **One raised before 2026-11-16 carries `old=1`**: its `z` is sent as stored and may be on the pre-0.6745 scale (about 1.48x high), so read it against the old gates or multiply by 0.6745; it is not converted on the phone because the day each phone changed scale was not recorded. Alerts that never reached the cloud (logged, or cancelled without an answer) are not created there. A record, not a rule; shown in no app or dashboard yet; the consent form must mention it.
  - **Amended 2026-12-01, at the user's decision, so Layer 2 can be shown from the database.** Cloud table `isolation_forest_scores` (migration 0034, applied to Supabase 2026-12-01): per senior per day per time block, the Isolation Forest `score`, the `threshold` in force (0.64), `flagged`, and the six one-sided z-scores the forest was given (`z_movement`, `z_inactivity`, `z_screen_idle`, `z_unlocks`, `z_steps`, `is_charging`), for **every scored block-day, ordinary ones included**, last 30 days, written by `PUT /seniors/{sync_id}/isolation-forest` from the heartbeat (`IsolationForestSyncer`). The phone keeps the features beside the score in `Daily_Aggregates.isolation_forest_features` (local migration 17->18), because the baseline moves nightly. Blocks scored before that are worked out afterwards (`IsolationForestFeatureBackfill`) against the `Baseline_History` copy of the night each was scored, stored with `est=1` and sent with `features_estimated = true`: close to what the forest saw, not proven identical (further off where that night's copy was itself an estimate), and the paper must call them estimated. Every scored block-day was also a training row (one `isUsable` filter picks both), so this table is the forest's dataset. **This is per-day behavioural data leaving the phone**: the z-scores say how far each part of the senior's day was from the senior's own normal, so the "never per-day" wording above no longer holds for them. A record, not a rule: detection and escalation never read it; deleted with the account (`delete_senior`). Say it plainly in the paper and the consent form: "each day's Layer 2 score and the six standardised features behind it are kept in the cloud for 30 days for evaluation."
  - **Amended 2026-12-01 (second), at the user's decision, so the days the Routine Fingerprint is learned from can be queried.** Cloud table `daily_aggregates` (migration 0035, applied to Supabase 2026-12-01): per senior per day per time block, the phone's own `Daily_Aggregates` figures, renamed to match `routine_baseline.feature_name`: `movement_score`, `inactivity_duration` (longest still spell, s), `screen_idle_duration` (longest screen-off spell, s; the local column is still called `avg_`), `screen_unlock_count`, `step_count`, plus `is_charging_majority`, `sample_count` and `used_in_baseline` (the phone's `AggregateFeatures.isUsable` verdict, the same rule `BaselineUpdater` applies). Last 90 days, the whole pilot: the phone never deletes its own `Daily_Aggregates`, so its first upload carries every stored day back to onboarding. Written by `PUT /seniors/{sync_id}/daily-aggregates` from the heartbeat (`DailyAggregateSyncer`). **This reverses "`Daily_Aggregates` never leaves the phone" in every amendment above:** the per-day summaries are now in the cloud. Still never leaves: `Sensor_Data` (the 5-minute readings), the per-day active minutes and `isolation_forest_features` beyond what 0031 sends. With it, the median of a block's `used_in_baseline` days over the trailing 14 reproduces the fingerprint, so the learning can be shown from Postgres alone. A record, not a rule: detection and escalation never read it; deleted with the account (`delete_senior`). No app or dashboard shows it. Say it plainly in the paper and the consent form: "each day's activity summary per part of the day (steps, unlocks, longest still and screen-off spells, movement) is kept in the cloud for 90 days for evaluation; the readings behind them are not."
- Cloud-synced alert data uses an anonymous `sync_id` (UUID) — not the local sequential `alert_id` — to avoid both ID collisions across devices and leaking volume information.
- GPS location is read **only at alert-trigger time**, never continuously. There is no location history: one fix per alert, nothing at all on an ordinary day, and no background location work of any kind. **This is the protection, and it is non-negotiable.**
- **The stored location is precise** — a precision-9 geohash (`android-app/.../location/Geohash.kt`), a ~5 m cell, finer than a handset's own GPS error. It identifies a place.
  - **Changed 2026-08-31, deliberately, reversing an earlier ~150 m design.** Two reasons. A responder has to be able to reach a senior who has fallen, and a 150 m cell in a dense barangay is several hundred households — an alert nobody can act on. And the system *already* discloses her registered street address to that same responder during an active alert, so the coarse cell was withholding far less than it appeared to while making the alert materially harder to act on.
  - The justification for holding it is **RA 10173 §12(c) vital interests** (below), plus the access controls above — **not** anonymisation. **Do not describe the alert location as anonymous, de-identified, or a "cluster" in the paper, the slides, or any UI string.** It is not, and a panelist who checks will find that out. The DB column is still named `location_cluster_id` in both databases for historical reasons only; renaming it would cost a migration on both sides for no behavioural gain.
  - Geohash is kept purely as a compact format that is self-describing about its own precision and decodes to bounds a map can draw. It hides nothing at this length.
  - `AlertLocationMap` reads the precision back off the cell and draws what it actually holds: a **pin** for a modern ~5 m cell, a **square** for the ~150 m cells older alerts still carry. Both kinds are live in the database. Do not collapse this into one shape.
  - The `Location` object itself is still never stored, logged, or transmitted — it exists only as a local inside `AlertLocationCapture.capture()`, which returns the encoded string.
- `Sensor_Data` raw records are purged nightly after being rolled into `Daily_Aggregates` — both for storage efficiency and data minimization.
- Role-based access control: family contacts only see their linked senior(s); barangay responders only see seniors within their assigned barangay.
- Legal basis for sharing senior name/location with barangay during an active alert: **RA 10173 (Philippine Data Privacy Act of 2012), Section 12(c) — vital interests provision**. This is the standard justification to cite — don't treat sharing this data during an emergency as a privacy violation; it's an explicitly permitted exception.
- Invite/pairing codes (used to link a family contact to a senior) expire after 5 minutes and have a 5-minute regeneration cooldown — standard short-lived-OTP security practice.
- **Crash reports leave the device (Firebase Crashlytics, added 2026-09-23).** A stack trace, the device model, the OS/app version, a Crashlytics install id, and three device-capability keys (`has_step_counter`, `battery_exempt`, `os_build`). This does **not** breach the raw-sensor-data boundary above: Crashlytics is handed nothing from the local database, it does not read logcat, and `setUserId` is deliberately never called — a report says *what broke on which model of phone*, never *who was using it*. Added because a crash on a tester's handset was otherwise invisible: the foreground-service crash fixed the same day had been live since the 09-18 rollout and was found only because a laptop happened to be plugged in five days later. Keep it that way — do not attach a senior's name, number, address, location, sync_id or any sensor reading to a crash report.

- **Barangay sign-in can require a texted code (added 2026-11-02).** An account with `users.two_factor_enabled` gets, after a correct password, a 6-digit code by SMS (Semaphore, to `users.two_factor_phone`, a separate field from `users.phone`) and `/auth/login` returns a `two_factor_required` challenge instead of a token; `/auth/login/verify` trades the code for the JWT and `/auth/login/resend` sends another. Table `login_challenges` (migration 0020) holds only an HMAC of the code, bound to the challenge id: 5-minute expiry, single use, 5 wrong guesses per challenge across all resends, 3 texts per challenge with a 30 s pause, 6 texts per account per hour. **Fails closed:** a two-factor account with no code phone is refused (403), and if the text cannot be sent nobody is let in (503). Off by default per account, switched by the OSCA officer with `python -m app.scripts.set_two_factor <username> on <phone>` / `off`; `off` is also the recovery path for a lost phone. Family accounts never use it. **Master switch (added 2026-11-08):** `settings.two_factor_enforced`, env `TWO_FACTOR_ENFORCED`, is **off unless set to `1`**, so while it is unset every account signs in on password alone and no code is texted. Account flags and code phones are untouched; set `TWO_FACTOR_ENFORCED=1` on Render to bring the code step back for exactly the accounts that had it. **Barangay responders are never texted about alerts (changed 2026-11-02):** the barangay tier is the dashboard only, and SMS is for the family tier, so the sign-in code is the only text a responder's phone receives. It protects against a stolen password, not a stolen SIM.

### §11a — Account deletion is soft, on both sides

Both apps have a **Delete account** flow (senior: Profile → Account; family: Profile, under Log Out). Each requires a **reason** — a stable code from a picker (`switching_phone`, `privacy`, …), never the translated label — plus an optional free-text note, stored on the row as `deletion_reason` / `deletion_note`.

- **Family account** (`POST /auth/me/delete`, JWT-authenticated): the `users` row is kept for audit with `deleted_at` set; `is_active` goes False (so `login()` / `get_current_user()` already reject it); every `contacts` pairing is soft-unlinked (`unlinked_by = family`); `device_tokens` rows are deleted; and `username` / `email` / `google_sub` are tombstoned with a `+del<id>.<ts>` tag (front-truncated to the column limit — `username` is only 64 chars) so those unique slots free up for a fresh sign-up — no constraint change, deliberately not a partial index.
- **Senior account** (`POST /seniors/{sync_id}/delete`, no auth — the `sync_id` is the credential): the `seniors` row is kept with `deleted_at` set; its `contacts` are soft-unlinked (`unlinked_by = senior`); `push_token` / `last_nudge_at` / `invite_code` are cleared. The phone then **wipes its entire local SQLite database** (`clearAllTables()`), stops the foreground monitoring service, cancels armed escalation alarms, and returns to the pre-onboarding welcome screen. Re-onboarding mints a brand-new `sync_id`. Known limitation: the cloud call is best-effort with no post-wipe retry, so an offline delete leaves the name/address-only cloud row until it is pruned by hand.
- **Every user-facing query must exclude `deleted_at IS NOT NULL`.** Done in `contacts.py` (invite-code lookup), `escalation.py` (sweep + nudge), `alerts.py` (create). **The barangay dashboard's queries in `backend/app/api/routes/barangay.py` still need this filter added — that file is the `dashboard` lane's (§15).**

---

## 12. Known Limitations (Documented, Not Bugs)

- Android-only. iOS's background execution restrictions are incompatible with continuous passive sensor monitoring at the depth this system requires.
- If the senior leaves their phone at home, the system cannot distinguish that from genuine inactivity — this is a fundamental limitation of phone-based (not wearable-based) passive monitoring.
- Not a medical diagnostic tool. It detects *behavioral deviation*, not specific medical conditions. It signals "something may be wrong," for human follow-up — it does not diagnose stroke, cardiac arrest, etc.
- Designed for cognitively intact seniors who can respond to a wellness prompt. Seniors with moderate-to-severe dementia are outside the primary target population for the self-cancellation mechanism (though the SOS button and passive detection still function).
- SMS fallback depends on Semaphore PH's gateway availability and cellular signal — not a 100% guarantee in zero-signal areas.
- **The barangay responds only during the hall's duty hours (added 2026-11-05).** After hours an escalated alert waits on the dashboard until the hall opens, and the system does not guarantee any response time. It is not an emergency service. Family contacts and the SOS screen are the only tiers that act at night and on weekends.
- **A senior who lives alone, cannot reach the phone after hours and has named no trusted person has nobody to help.** Pairing a family contact or a trusted person (a neighbour or caregiver, via the family app's Caregiver / Other relationship) closes the gap; the app now suggests it. This must also be stated in the paper.
- **A silent phone does not alert the family (decided 2026-11-10, deliberately not built).** Detection runs on the senior's phone, so a phone that is dead, off, out of signal or frozen by the OS raises nothing itself. What exists: the heartbeat (battery, last seen), a server FCM wake push, a badge on the barangay dashboard and a grey "not heard from" line in the family app. What does not: no push or SMS to family when a heartbeat goes missing. A family member learns of it only by opening the app. Building it would need a "notice sent" record (migration 0023), a tuned silence threshold and repeat rule (a phone left at home or switched off would otherwise trigger it) and SMS credit. Not a bug; do not add it without the user asking. State it in the paper.

---

## 13. Suggested Build Order

1. **Backend skeleton first** — FastAPI app + PostgreSQL schema (Users, Seniors, Contacts, Alerts) + basic auth
2. **Android project skeleton** — target API 26+, set up Room/SQLite schema matching the 10 local tables
3. **Onboarding flow** — senior questionnaire → seed baseline generation logic
4. **Sensor collection service** — Foreground Service, 5-minute polling, write to `Sensor_Data`
5. **Nightly aggregation job** — roll `Sensor_Data` → `Daily_Aggregates`, purge raw records
6. **Median-MAD detection engine** — compute rolling baseline, compute z-scores in real time
7. **Isolation Forest training pipeline** — Python/Scikit-learn, export model for device or server-side inference
8. **Fuzzy Logic risk classifier** — combine Layer 1 + Layer 2 outputs + time context → risk_level
9. **Wellness prompt + escalation chain** — including the context-message-before-prompt requirement and English/Filipino toggle
10. **Fall detection (Layer 0)** — accelerometer + gyroscope real-time signature detection
11. **FCM push integration** + **Semaphore PH SMS fallback**
12. **Family contact mobile app** — alert dashboard, acknowledge/escalate/mark-false-positive actions
13. **Barangay web dashboard (React)** — incident log, analytics (alerts-this-week chart, outcome donut chart), senior management
14. **Testing layer** — Mockito-based sensor simulation test cases for detection accuracy validation

---

## 14. Things AI Coding Agents Should NOT Do

- Do not suggest replacing Median-MAD with standard mean/stddev z-scores — Median-MAD's outlier-resistance is a deliberate, cited design choice.
- Do not suggest sending raw sensor data to the cloud "for better detection" — this directly violates a core privacy requirement of the system.
- Do not implement the wellness prompt with the literal text "Are you okay?" — this was specifically flagged during panel defense as inappropriate informal slang for elderly Filipino users. Use "Are you safe and well?" (English) or "Ligtas po ba kayo? Maayos po ba kayo?" (Filipino).
- Do not assume the barangay responder logs in with an email — they use a **pre-assigned username**, since credentials are issued/hardcoded by the OSCA officer, not self-registered.
- Do not collapse the three detection layers into one combined score — they are deliberately separate (z-score, path-length anomaly score, and fuzzy risk level are three different outputs serving three different purposes).
- Do not design the system to wait for real emergencies to validate detection accuracy — use simulated/injected sensor test data instead.
- Do not add continuous GPS tracking "for convenience" — location is alert-trigger-only by design. This is the location protection; the *precision* of the single captured fix is deliberately high (§11) and is not the thing guarding the senior's privacy.
- Do not call the alert location "anonymous" or "a cluster" — it is a precise position, held under RA 10173 §12(c). Saying otherwise in the paper is a factual error a panelist can catch.

---

## 15. Who Owns What (two people work on this repo)

SEENior is built by two people in parallel, so a change landing in the wrong lane costs somebody
a merge conflict on work they cannot see.

| Lane | Branch | Owns |
|---|---|---|
| Android + backend | `main` | `android-app/**`, `backend/**`, this file |
| Barangay dashboard | `dashboard` | `barangay-dashboard/**`, `backend/app/api/routes/barangay.py`, `backend/app/schemas/barangay.py` |

The dashboard lane has its own rules in `barangay-dashboard/CLAUDE.md`, which Claude Code loads
automatically when working on files in that directory. The short version: that lane may not touch
`db/models.py`, `migrations/`, escalation, auth or config, and must report rather than widen its
own scope.

**Migrations belong to `main`, always.** Two Alembic revisions written against one
`alembic_version` row have to be untangled by hand against a live database.

**Two Android builds (2026-11-16, v1.74).** `SHOW_DEMO_TOOLS` is now a build setting (`BuildConfig.SHOW_DEMO_TOOLS`, default `true`). A build for a real senior's phone is made with `./gradlew :app:assembleDebug -PdemoTools=false`, which removes the Demo page in Profile and the Sensor readings button on Home; the default build keeps them for the panel. Never hand the default build to a real senior: its buttons raise real alerts. The barangay password is changed with `python -m app.scripts.hash_password` (it prints an UPDATE with a bcrypt hash only; the password never leaves the laptop).

**One crossing of that line, 2026-11-16:** `barangay.py` gained a switch from `main`, `HIDDEN_SENIOR_TAG` (Render env var, empty by default). Any senior whose first name starts with it (the demo seniors are tagged `[DEMO]`) is left out of every dashboard query, through `_barangay_filter` and `_in_barangay`, so a real responder does not see them. Display only: the phone, escalation and the family app are untouched, **but a hidden senior's alert no longer reaches the barangay tier**, so tag demo seniors only. Unset it to show them again (the panel on 2026-11-19). The dashboard lane should keep both helpers as the only path to seniors.

The dashboard defaults to the **production** API (`barangay-dashboard/src/api.js`), so Acknowledge
and Resolve from either machine mutate real alert rows that the other lane may be testing against.

---

*This README is meant to be the single source of context for AI coding agents (Claude Code, Codex, etc.) working on this project. Update it as the system design evolves so agents always have current ground truth.*
