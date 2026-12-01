"""The phone's per-day summaries (local `Daily_Aggregates`), sent to the cloud (migration 0035).

One row per senior per day per time block: the five figures the Routine Fingerprint is learned
from, plus whether the phone was charging and how many readings the block was summarised from, and
whether the phone judged the block full enough to use. This is per-day behavioural data in the
cloud, under the CLAUDE.md section 11 amendment of 2026-12-01. `Sensor_Data` (the 5-minute
readings) still never leaves the phone.
"""

from datetime import date
from typing import Literal

from pydantic import BaseModel, Field

# What the cloud keeps. Older days are trimmed on every upload.
DAILY_AGGREGATE_DAYS = 90

# A block is at most 24 hours long; the bounds stop nonsense, not real days.
MAX_SECONDS = 24 * 60 * 60
MAX_UNLOCKS = 5_000
MAX_STEPS = 200_000
MAX_SAMPLES = 600

TimeBlock = Literal["morning", "afternoon", "evening", "night"]


class DailyAggregateIn(BaseModel):
    day: date
    time_block: TimeBlock
    movement_score: float = Field(ge=0.0, le=1.0)
    inactivity_duration: int = Field(ge=0, le=MAX_SECONDS)
    screen_idle_duration: int = Field(ge=0, le=MAX_SECONDS)
    screen_unlock_count: int = Field(ge=0, le=MAX_UNLOCKS)
    step_count: int = Field(ge=0, le=MAX_STEPS)
    is_charging_majority: bool
    sample_count: int | None = Field(default=None, ge=0, le=MAX_SAMPLES)
    used_in_baseline: bool


class DailyAggregateSync(BaseModel):
    # 4 blocks a day, plus slack for a timezone edge.
    rows: list[DailyAggregateIn] = Field(max_length=(DAILY_AGGREGATE_DAYS + 2) * 4)
