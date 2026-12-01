"""Layer 1 evidence (migration 0033): a Median-MAD alert carries its score, gate and figures, on the
alert or its cancelled-alert record, and a severity raise replaces them."""

import asyncio
from types import SimpleNamespace
from unittest.mock import AsyncMock
from uuid import uuid4

import pytest
from fastapi import HTTPException
from pydantic import ValidationError

from app.api.routes import alerts
from app.db.models import AlertStatus, RiskLevel, TriggerType
from app.schemas.alert import AlertSeverityUpdate, RoutineEvidenceUpdate

GOOD = "z=2.84;gate=2.50;value=4320;usual=1800;mad=600"
MOVEMENT = "z=3.10;gate=2.50;value=0.050;usual=0.300;mad=0.050"
OLD = "z=2.84;value=4320;usual=1800;mad=600"  # made before the gate was stored
OLD_SCALE = "z=5.20;old=1"  # before 2026-11-16: score may be on the pre-0.6745 scale


@pytest.mark.parametrize("value", [GOOD, MOVEMENT, OLD, OLD_SCALE, "z=2.84"])
def test_the_phone_shapes_are_accepted(value):
    assert RoutineEvidenceUpdate(senior_sync_id=uuid4(), routine_evidence=value).routine_evidence == value


@pytest.mark.parametrize("value", ["z=2.84;note=asleep", "z=-2.84", "score=0.67", "z=2.84;lat=14.6"])
def test_anything_else_is_refused(value):
    with pytest.raises(ValidationError):
        RoutineEvidenceUpdate(senior_sync_id=uuid4(), routine_evidence=value)


def _patch(monkeypatch, alert=None, record=None):
    senior = SimpleNamespace(id=45, sync_id=uuid4(), deleted_at=None)
    db = AsyncMock()
    db.execute.side_effect = [
        SimpleNamespace(scalar_one_or_none=lambda: senior),
        SimpleNamespace(scalar_one_or_none=lambda: alert),
        SimpleNamespace(scalar_one_or_none=lambda: record),
    ]
    monkeypatch.setattr(alerts, "check_device_key", lambda s, key: None)
    monkeypatch.setattr(alerts.ratelimit, "check", AsyncMock())
    body = RoutineEvidenceUpdate(senior_sync_id=senior.sync_id, routine_evidence=GOOD)
    asyncio.run(alerts.set_routine_evidence(uuid4(), body, None, db))
    return db


def test_it_lands_on_an_escalated_alert(monkeypatch):
    alert = SimpleNamespace(trigger_type=TriggerType.INACTIVITY, routine_evidence=None)
    _patch(monkeypatch, alert=alert)
    assert alert.routine_evidence == GOOD


def test_it_lands_on_a_cancelled_alerts_record(monkeypatch):
    record = SimpleNamespace(trigger_type="screen_idle", routine_evidence=None)
    _patch(monkeypatch, record=record)
    assert record.routine_evidence == GOOD


def test_the_first_value_stays(monkeypatch):
    record = SimpleNamespace(trigger_type="movement", routine_evidence="z=3.00")
    db = _patch(monkeypatch, record=record)
    assert record.routine_evidence == "z=3.00"
    db.commit.assert_not_awaited()


@pytest.mark.parametrize("kwargs", [
    {"alert": SimpleNamespace(trigger_type=TriggerType.FALL_PATTERN, routine_evidence=None)},
    {"alert": SimpleNamespace(trigger_type=TriggerType.SOS, routine_evidence=None)},
    {"record": SimpleNamespace(trigger_type="ml_flag", routine_evidence=None)},
])
def test_only_a_routine_alert_takes_it(monkeypatch, kwargs):
    with pytest.raises(HTTPException) as e:
        _patch(monkeypatch, **kwargs)
    assert e.value.status_code == 422


def test_an_unknown_alert_is_a_404(monkeypatch):
    with pytest.raises(HTTPException) as e:
        _patch(monkeypatch)
    assert e.value.status_code == 404


def _raise(monkeypatch, alert, evidence):
    db = AsyncMock()
    db.execute.return_value = SimpleNamespace(scalar_one_or_none=lambda: alert)
    monkeypatch.setattr(alerts, "check_device_key", lambda s, key: None)
    body = AlertSeverityUpdate(senior_sync_id=alert.senior.sync_id, risk_level="high", routine_evidence=evidence)
    return asyncio.run(alerts.update_alert_severity(uuid4(), body, None, db))


def _open_alert(trigger=TriggerType.INACTIVITY):
    return SimpleNamespace(
        trigger_type=trigger, status=AlertStatus.PENDING, risk_level=RiskLevel.MEDIUM,
        senior=SimpleNamespace(sync_id=uuid4()), escalation_steps=[],
        routine_evidence="z=2.60;gate=2.50;value=3000;usual=1800;mad=600",
    )


def test_a_severity_raise_brings_the_new_number(monkeypatch):
    out = _raise(monkeypatch, _open_alert(), "z=3.90;gate=2.50;value=5400;usual=1800;mad=600")
    assert out.risk_level == RiskLevel.HIGH
    assert out.routine_evidence.startswith("z=3.90")


def test_a_raise_without_a_number_keeps_the_old_one(monkeypatch):
    out = _raise(monkeypatch, _open_alert(), None)
    assert out.routine_evidence.startswith("z=2.60")
