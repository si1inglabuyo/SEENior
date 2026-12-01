-- Export one senior's real days for RoutineReplayTest. Run each query in the Supabase SQL
-- editor with the senior's id in place of 45, then "Download CSV" and save it under the name
-- given, all four in one folder (tools/routine_replay/data/<id>/, git-ignored: personal data).
-- Timestamps in alerts / alert_outcomes are stored as UTC without a time zone, so they are
-- converted with (t at time zone 'UTC') at time zone 'Asia/Manila'.

-- 1. aggregates.csv
select day, time_block, inactivity_duration, screen_idle_duration, sample_count
from daily_aggregates where senior_id = 45 order by day, time_block;

-- 2. baselines.csv
select day, time_block, feature_name, median_value as median, mad_value as mad, is_seed, is_estimate
from routine_baseline_history
where senior_id = 45 and feature_name in ('inactivity_duration', 'screen_idle_duration')
order by day, time_block, feature_name;

-- 3. timing.csv
select morning_start, afternoon_start, evening_start, night_start from routine_timing where senior_id = 45;

-- 4. alerts.csv (what the phone really raised; z from routine_evidence when it was sent)
with ev as (
  select ((coalesce(triggered_at, created_at) at time zone 'UTC') at time zone 'Asia/Manila') t,
         null::text blk, trigger_type::text tt, routine_evidence::text re,
         coalesce(outcome_reason::text, status::text) outcome
  from alerts where senior_id = 45
  union all
  select ((triggered_at at time zone 'UTC') at time zone 'Asia/Manila'), time_block::text, trigger_type::text,
         routine_evidence::text, outcome_reason::text
  from alert_outcomes where senior_id = 45),
tm as (select morning_start m, afternoon_start a, evening_start e, night_start n from routine_timing where senior_id = 45)
select t::date as day,
       coalesce(blk, case  -- block from the clock time and the senior's block starts
         when ((extract(hour from t) * 60 + extract(minute from t))::int - tm.m + 1440) % 1440 < (tm.a - tm.m + 1440) % 1440 then 'morning'
         when ((extract(hour from t) * 60 + extract(minute from t))::int - tm.m + 1440) % 1440 < (tm.e - tm.m + 1440) % 1440 then 'afternoon'
         when ((extract(hour from t) * 60 + extract(minute from t))::int - tm.m + 1440) % 1440 < (tm.n - tm.m + 1440) % 1440 then 'evening'
         else 'night' end) as time_block,
       tt as trigger_type, substring(re from 'z=([0-9.]+)') as z, outcome
from ev, tm where tt in ('inactivity', 'screen_idle') order by t;
