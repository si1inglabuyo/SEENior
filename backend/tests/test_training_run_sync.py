"""The phone reports each nightly Isolation Forest training run (migration 0036)."""

import asyncio
from types import SimpleNamespace
from unittest.mock import AsyncMock

import pytest
from fastapi import HTTPException
from pydantic import ValidationError

from app.api.routes import routine
from app.schemas.training_run import MAX_TRAINING_ROWS, TrainingRunIn, TrainingRunSync


def _run(seed=1764547200000, rows=56, version="1.0.0"):
    return TrainingRunIn(seed=seed, training_rows=rows, model_version=version)


def _sync(runs, deleted=False):
    senior = SimpleNamespace(id=7, deleted_at=object() if deleted else None)
    db = AsyncMock()
    out = asyncio.run(routine.sync_training_runs(TrainingRunSync(runs=runs), senior, db))
    return out, db


def test_a_night_of_runs_is_stored():
    out, db = _sync([_run(seed=1000 + i) for i in range(5)])
    assert out.stored == 5
    db.commit.assert_awaited_once()


def test_a_repeated_seed_in_one_upload_counts_once():
    out, _ = _sync([_run(seed=1000), _run(seed=1000, rows=40)])
    assert out.stored == 1


def test_an_empty_upload_stores_nothing():
    out, db = _sync([])
    assert out.stored == 0
    db.commit.assert_awaited_once()


def test_a_deleted_senior_gets_a_404():
    with pytest.raises(HTTPException) as e:
        _sync([_run()], deleted=True)
    assert e.value.status_code == 404


def test_training_rows_must_be_within_the_window():
    with pytest.raises(ValidationError):
        _run(rows=19)  # fewer than the forest's minimum, so never trained
    with pytest.raises(ValidationError):
        _run(rows=MAX_TRAINING_ROWS + 1)


def test_the_seed_must_be_positive():
    with pytest.raises(ValidationError):
        _run(seed=0)


def test_the_model_version_is_required_and_short():
    with pytest.raises(ValidationError):
        _run(version="")
    with pytest.raises(ValidationError):
        _run(version="x" * 17)
