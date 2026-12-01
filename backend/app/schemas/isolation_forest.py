"""Isolation Forest results per block-day, sent by the senior's phone (migration 0034).

The score (0-1), the threshold it was compared with, whether it flagged, and the six one-sided
z-scores the forest was given. Per-day behavioural data under the CLAUDE.md section 11 amendment
of 2026-12-01; the raw readings and daily totals behind the z-scores stay on the phone.
"""

from datetime import date
from typing import Literal

from pydantic import BaseModel, Field

# What the cloud keeps. Older days are trimmed on every upload.
IF_DAYS = 30

# A z-score this large is a broken baseline, not a day; the bound stops nonsense being stored.
MAX_ABS_Z = 1000.0

TimeBlock = Literal["morning", "afternoon", "evening", "night"]


class IsolationForestScoreIn(BaseModel):
    day: date
    time_block: TimeBlock
    score: float = Field(gt=0.0, le=1.0)
    threshold: float = Field(gt=0.0, le=1.0)
    flagged: bool
    # One-sided on the phone: movement, unlocks and steps are <= 0; inactivity and idle are >= 0.
    z_movement: float | None = Field(default=None, ge=-MAX_ABS_Z, le=0.0)
    z_inactivity: float | None = Field(default=None, ge=0.0, le=MAX_ABS_Z)
    z_screen_idle: float | None = Field(default=None, ge=0.0, le=MAX_ABS_Z)
    z_unlocks: float | None = Field(default=None, ge=-MAX_ABS_Z, le=0.0)
    z_steps: float | None = Field(default=None, ge=-MAX_ABS_Z, le=0.0)
    is_charging: bool | None = None
    # True when the phone worked the features out afterwards, not when the block was scored.
    features_estimated: bool = False


class IsolationForestSync(BaseModel):
    # 4 blocks a day, plus slack for a timezone edge.
    scores: list[IsolationForestScoreIn] = Field(max_length=(IF_DAYS + 2) * 4)
