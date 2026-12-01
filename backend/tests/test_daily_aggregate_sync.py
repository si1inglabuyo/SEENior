"""The phone reports its per-day summaries, the data the fingerprint is learned from (migration 0035)."""

import asyncio
from datetime import datetime, timedelta, timezone
from types import SimpleNamespace
from unittest.mock import AsyncMock

import pytest
from fastapi import HTTPException
from pydantic import ValidationError

from app.api.routes import routine
from app.schemas.daily_aggregate import DAILY_AGGREGATE_DAYS, DailyAggregateIn, DailyAggregateSync


def _today():
    return datetime.now(timezone.utc).date()


def _row(offset, block="morning", **over):
    base = dict(
        day=_today() - timedelta(days=offset), time_block=block, movement_score=0.04,
        inactivity_duration=1461, screen_idle_duration=1765, screen_unlock_count=4, step_count=83,
        is_charging_majority=False, sample_count=60, used_in_baseline=True,
    )
    base.update(over)
    return DailyAggregateIn(**base)


def _sync(rows, deleted=False):
    senior = SimpleNamespace(id=7, deleted_at=object() if deleted else None)
    db = AsyncMock()
    out = asyncio.run(routine.sync_daily_aggregates(DailyAggregateSync(rows=rows), senior, db))
    return out, db


def test_four_blocks_a_day_for_two_weeks_are_stored():
    blocks = ["morning", "afternoon", "evening", "night"]
    out, db = _sync([_row(d, b) for d in range(1, 15) for b in blocks])
    assert out.stored == 56
    db.commit.assert_awaited_once()


def test_a_repeated_block_day_counts_once():
    out, _ = _sync([_row(1), _row(1, step_count=10)])
    assert out.stored == 1


def test_days_older_than_the_window_are_not_kept():
    out, _ = _sync([_row(1), _row(DAILY_AGGREGATE_DAYS + 5)])
    assert out.stored == 1


def test_a_row_with_unknown_sample_count_is_accepted():
    out, _ = _sync([_row(1, sample_count=None, used_in_baseline=False)])
    assert out.stored == 1


def test_a_future_day_is_refused():
    with pytest.raises(HTTPException) as e:
        _sync([_row(-5)])
    assert e.value.status_code == 422


def test_a_deleted_senior_gets_a_404():
    with pytest.raises(HTTPException) as e:
        _sync([_row(1)], deleted=True)
    assert e.value.status_code == 404


def test_bad_values_are_refused():
    with pytest.raises(ValidationError):
        _row(1, movement_score=1.5)
    with pytest.raises(ValidationError):
        _row(1, time_block="lunch")
    with pytest.raises(ValidationError):
        _row(1, step_count=-1)
    with pytest.raises(ValidationError):
        _row(1, inactivity_duration=90_000)
