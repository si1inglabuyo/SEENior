"""Isolation Forest evidence (migration 0032): an ml_flag alert carries the forest's score and the
six figures it judged, in a numbers-only shape, on the alert or on its cancelled-alert record."""

import asyncio
from types import SimpleNamespace
from unittest.mock import AsyncMock
from uuid import uuid4

import pytest
from fastapi import HTTPException
from pydantic import ValidationError

from app.api.routes import alerts
from app.db.models import TriggerType
from app.schemas.alert import AlertCreate, MlEvidenceUpdate, OutcomeRecordCreate

GOOD = "score=0.6712;thr=0.64;rows=23;move=1.20;still=2.31;idle=0;unlock=0.50;steps=1.80;charging=0"
REBUILT = "score=0.6712;thr=0.64;move=1.20;still=2.31;idle=0;unlock=0.50;steps=1.80;charging=0;est=1"


@pytest.mark.parametrize("value", [GOOD, REBUILT])
def test_the_phone_shapes_are_accepted(value):
    assert MlEvidenceUpdate(senior_sync_id=uuid4(), ml_evidence=value).ml_evidence == value


@pytest.mark.parametrize("value", [
    "score=0.67;note=fell asleep",      # free text
    "score=0.67;lat=14.65",              # a key outside the fixed set
    "score=-0.67",                       # signs are not part of the shape
    "dev=0.0034,0.0034",                 # a trace is not evidence
])
def test_anything_else_is_refused(value):
    with pytest.raises(ValidationError):
        MlEvidenceUpdate(senior_sync_id=uuid4(), ml_evidence=value)


def test_create_and_record_accept_it():
    AlertCreate(senior_sync_id=uuid4(), risk_level="medium", trigger_type="ml_flag", ml_evidence=GOOD)
    OutcomeRecordCreate(
        senior_sync_id=uuid4(), alert_sync_id=uuid4(), trigger_type="ml_flag", risk_level="medium",
        time_block="afternoon", outcome_reason="unused_fine", ml_evidence=GOOD,
    )


def _patch(monkeypatch, alert=None, record=None, deleted=False):
    senior = SimpleNamespace(id=45, sync_id=uuid4(), deleted_at=object() if deleted else None)
    db = AsyncMock()
    db.execute.side_effect = [
        SimpleNamespace(scalar_one_or_none=lambda: senior),
        SimpleNamespace(scalar_one_or_none=lambda: alert),
        SimpleNamespace(scalar_one_or_none=lambda: record),
    ]
    monkeypatch.setattr(alerts, "check_device_key", lambda s, key: None)
    monkeypatch.setattr(alerts.ratelimit, "check", AsyncMock())
    body = MlEvidenceUpdate(senior_sync_id=senior.sync_id, ml_evidence=GOOD)
    asyncio.run(alerts.set_ml_evidence(uuid4(), body, None, db))
    return db


def test_it_lands_on_an_escalated_flag(monkeypatch):
    alert = SimpleNamespace(trigger_type=TriggerType.ML_FLAG, ml_evidence=None)
    db = _patch(monkeypatch, alert=alert)
    assert alert.ml_evidence == GOOD
    db.commit.assert_awaited_once()


def test_it_lands_on_a_cancelled_flags_record(monkeypatch):
    record = SimpleNamespace(trigger_type="ml_flag", ml_evidence=None)
    db = _patch(monkeypatch, record=record)
    assert record.ml_evidence == GOOD
    db.commit.assert_awaited_once()


def test_the_first_value_stays(monkeypatch):
    record = SimpleNamespace(trigger_type="ml_flag", ml_evidence="score=0.70;thr=0.64")
    db = _patch(monkeypatch, record=record)
    assert record.ml_evidence == "score=0.70;thr=0.64"
    db.commit.assert_not_awaited()


@pytest.mark.parametrize("kwargs", [
    {"alert": SimpleNamespace(trigger_type=TriggerType.FALL_PATTERN, ml_evidence=None)},
    {"record": SimpleNamespace(trigger_type="inactivity", ml_evidence=None)},
])
def test_only_an_ml_flag_takes_it(monkeypatch, kwargs):
    with pytest.raises(HTTPException) as e:
        _patch(monkeypatch, **kwargs)
    assert e.value.status_code == 422


def test_an_unknown_or_foreign_flag_is_a_404(monkeypatch):
    with pytest.raises(HTTPException) as e:
        _patch(monkeypatch)
    assert e.value.status_code == 404


def test_a_deleted_senior_is_a_404(monkeypatch):
    with pytest.raises(HTTPException) as e:
        _patch(monkeypatch, deleted=True)
    assert e.value.status_code == 404
