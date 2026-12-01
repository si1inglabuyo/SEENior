"""The phone reports each scored block-day's Isolation Forest result (migration 0034)."""

import asyncio
from datetime import datetime, timedelta, timezone
from types import SimpleNamespace
from unittest.mock import AsyncMock

import pytest
from fastapi import HTTPException
from pydantic import ValidationError

from app.api.routes import routine
from app.schemas.isolation_forest import IF_DAYS, IsolationForestScoreIn, IsolationForestSync


def _today():
    return datetime.now(timezone.utc).date()


def _row(offset, block="morning", **over):
    base = dict(
        day=_today() - timedelta(days=offset), time_block=block, score=0.71, threshold=0.64,
        flagged=True, z_movement=-2.81, z_inactivity=3.4, z_screen_idle=0.0, z_unlocks=-1.2,
        z_steps=-2.44, is_charging=False,
    )
    base.update(over)
    return IsolationForestScoreIn(**base)


def _sync(rows, deleted=False):
    senior = SimpleNamespace(id=7, deleted_at=object() if deleted else None)
    db = AsyncMock()
    out = asyncio.run(routine.sync_isolation_forest(IsolationForestSync(scores=rows), senior, db))
    return out, db


def test_four_blocks_a_day_for_a_week_are_stored():
    blocks = ["morning", "afternoon", "evening", "night"]
    out, db = _sync([_row(d, b) for d in range(1, 8) for b in blocks])
    assert out.stored == 28
    db.commit.assert_awaited_once()


def test_a_repeated_block_day_counts_once():
    out, _ = _sync([_row(1), _row(1, score=0.5, flagged=False)])
    assert out.stored == 1


def test_days_older_than_the_window_are_not_kept():
    out, _ = _sync([_row(1), _row(IF_DAYS + 5)])
    assert out.stored == 1


def test_rows_scored_before_features_were_kept_are_accepted():
    out, _ = _sync([_row(1, z_movement=None, z_inactivity=None, z_screen_idle=None,
                         z_unlocks=None, z_steps=None, is_charging=None)])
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
        _row(1, score=1.5)
    with pytest.raises(ValidationError):
        _row(1, time_block="lunch")
    # One-sided: more movement than usual is never sent as a positive z.
    with pytest.raises(ValidationError):
        _row(1, z_movement=2.0)
    with pytest.raises(ValidationError):
        _row(1, z_inactivity=-1.0)


def test_features_worked_out_afterwards_are_marked():
    assert _row(1).features_estimated is False
    assert _row(1, features_estimated=True).features_estimated is True
