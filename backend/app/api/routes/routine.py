"""The Routine Fingerprint in the cloud: written by the senior's phone, read by family and barangay.

What syncs is the fingerprint only (a median and a MAD per feature per time block, 20 rows at
most). It is a statistical summary, not a sensor reading, so spec section 11 holds: raw
`Sensor_Data` and the per-day `Daily_Aggregates` never leave the phone.

Read access follows the same rules as everything else a senior owns: a family contact needs an
active pairing, a barangay responder needs the senior to be in their barangay. Sharing it with the
barangay rests on RA 10173 section 12(c) like the rest of what they see, and is shown on the
dashboard with the same access logging as the other details.
"""

from datetime import datetime, timedelta, timezone
from uuid import UUID

from fastapi import APIRouter, Depends, HTTPException, status
from sqlalchemy import delete, func, select
from sqlalchemy.dialects.postgresql import insert as pg_insert
from sqlalchemy.ext.asyncio import AsyncSession

from app.api.deps import get_authenticated_senior, get_current_user
from app.api.routes.barangay import _assigned_barangay, _in_barangay
from app.db.models import (
    Contact,
    ContactType,
    DailyAggregateRow,
    IsolationForestScore,
    RoutineBaseline,
    RoutineBaselineHistory,
    RoutineTiming as RoutineTimingRow,
    SamplingDay,
    Senior,
    TrainingRun,
    User,
    UserRole,
)
from app.db.session import get_db
from app.schemas.daily_aggregate import DAILY_AGGREGATE_DAYS, DailyAggregateSync
from app.schemas.isolation_forest import IF_DAYS, IsolationForestSync
from app.schemas.sampling import SAMPLING_DAYS, SamplingOut, SamplingSync
from app.schemas.training_run import TrainingRunSync
from app.schemas.routine import (
    HISTORY_DAYS,
    RoutineTiming,
    RoutineHistoryOut,
    RoutineHistoryRow,
    RoutineHistorySync,
    RoutineOut,
    RoutineRow,
    RoutineSync,
)

router = APIRouter(prefix="/seniors", tags=["routine"])

# An observed "usual" time needs at least this many days behind it (mirrors the phone's rule).
MIN_OBSERVED_DAYS = 3


@router.put("/{sync_id}/routine", response_model=RoutineOut)
async def sync_routine(
    payload: RoutineSync,
    senior: Senior = Depends(get_authenticated_senior),
    db: AsyncSession = Depends(get_db),
) -> RoutineOut:
    """Overwrites this senior's fingerprint with what the phone just computed.

    Upserts per (feature, time block); cells the phone doesn't send are left as they were, so a
    block the baseline updater skipped keeps its last good value instead of vanishing.
    """
    if senior.deleted_at is not None:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Senior not found")

    # A repeated cell would make Postgres refuse the whole statement; the last one wins.
    cells = {(r.feature_name, r.time_block): r for r in payload.rows}
    if cells:
        now = datetime.now(timezone.utc).replace(tzinfo=None)
        stmt = pg_insert(RoutineBaseline).values(
            [
                dict(
                    senior_id=senior.id,
                    feature_name=r.feature_name,
                    time_block=r.time_block,
                    median_value=r.median_value,
                    mad_value=r.mad_value,
                    sample_count=r.sample_count,
                    is_seed=r.is_seed,
                    updated_at=now,
                )
                for r in cells.values()
            ]
        )
        stmt = stmt.on_conflict_do_update(
            constraint="uq_routine_baseline_cell",
            set_={
                "median_value": stmt.excluded.median_value,
                "mad_value": stmt.excluded.mad_value,
                "sample_count": stmt.excluded.sample_count,
                "is_seed": stmt.excluded.is_seed,
                "updated_at": stmt.excluded.updated_at,
            },
        )
        await db.execute(stmt)
        await db.commit()
    return await _read_routine(senior, db)


async def _read_routine(senior: Senior, db: AsyncSession) -> RoutineOut:
    result = await db.execute(
        select(RoutineBaseline)
        .where(RoutineBaseline.senior_id == senior.id)
        .order_by(RoutineBaseline.time_block, RoutineBaseline.feature_name)
    )
    rows = list(result.scalars().all())
    timing = (
        await db.execute(select(RoutineTimingRow).where(RoutineTimingRow.senior_id == senior.id))
    ).scalar_one_or_none()
    return RoutineOut(
        rows=[RoutineRow.model_validate(r, from_attributes=True) for r in rows],
        updated_at=max((r.updated_at for r in rows), default=None),
        timing=RoutineTiming.model_validate(timing, from_attributes=True) if timing else None,
    )


@router.put("/{sync_id}/routine/timing", response_model=RoutineTiming)
async def sync_routine_timing(
    payload: RoutineTiming,
    senior: Senior = Depends(get_authenticated_senior),
    db: AsyncSession = Depends(get_db),
) -> RoutineTiming:
    """Stores when this senior's four time blocks start and when the phone usually saw them
    first and last active (migration 0025). One row per senior, overwritten in place.

    An observed time without at least 3 days behind it is dropped to null, so a single day can
    never be shown as a "usual" time even by a modified client. Display only: nothing here is
    read by detection or escalation.
    """
    if senior.deleted_at is not None:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Senior not found")

    values = payload.model_dump()
    if values["wake_days"] < MIN_OBSERVED_DAYS:
        values["wake_minute"] = None
    if values["evening_last_days"] < MIN_OBSERVED_DAYS:
        values["evening_last_minute"] = None
    if values["afternoon_last_days"] < MIN_OBSERVED_DAYS:
        values["afternoon_last_minute"] = None
    now = datetime.now(timezone.utc).replace(tzinfo=None)

    stmt = pg_insert(RoutineTimingRow).values(senior_id=senior.id, updated_at=now, **values)
    stmt = stmt.on_conflict_do_update(
        index_elements=["senior_id"], set_={**values, "updated_at": now}
    )
    await db.execute(stmt)
    await db.commit()
    return RoutineTiming(**values)


async def _viewable_senior(sync_id: UUID, db: AsyncSession, user: User) -> Senior:
    """The senior, if this user may see their routine; otherwise the same 404 as for a stranger."""
    senior = (await db.execute(select(Senior).where(Senior.sync_id == sync_id))).scalar_one_or_none()
    allowed = False
    if senior is not None and senior.deleted_at is None:
        if user.role == UserRole.BARANGAY_RESPONDER:
            allowed = _in_barangay(senior.barangay, _assigned_barangay(user))
        elif user.role == UserRole.FAMILY_CONTACT:
            paired = await db.execute(
                select(func.count(Contact.id)).where(
                    Contact.senior_id == senior.id,
                    Contact.user_id == user.id,
                    Contact.contact_type == ContactType.FAMILY,
                    Contact.is_active(),
                )
            )
            allowed = paired.scalar_one() > 0
    if not allowed:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Senior not found")
    return senior


@router.get("/{sync_id}/routine", response_model=RoutineOut)
async def read_routine(
    sync_id: UUID,
    db: AsyncSession = Depends(get_db),
    user: User = Depends(get_current_user),
) -> RoutineOut:
    """A senior's fingerprint for the family contact paired to them or the responder covering them.

    Anyone else gets the same 404 as for a senior that doesn't exist.
    """
    return await _read_routine(await _viewable_senior(sync_id, db, user), db)


def newest_history_days(rows: list) -> list:
    """Only the rows of the newest HISTORY_DAYS days in the upload; older ones are dropped.

    An older app sends one day too many (31). Dropping the oldest keeps its upload working
    instead of refusing all of it.
    """
    keep = set(sorted({r.day for r in rows}, reverse=True)[:HISTORY_DAYS])
    return [r for r in rows if r.day in keep]


@router.put("/{sync_id}/routine/history", response_model=RoutineHistoryOut)
async def sync_routine_history(
    payload: RoutineHistorySync,
    senior: Senior = Depends(get_authenticated_senior),
    db: AsyncSession = Depends(get_db),
) -> RoutineHistoryOut:
    """Stores the phone's daily copies of the fingerprint (migration 0024) and trims the old ones.

    Upserts per (day, feature, time block), so a re-send changes nothing and a day the phone
    saved that night replaces the same day it had only estimated. Only the last 30 days are
    kept: this is the trend of how a routine was learned, not a lifetime log.
    """
    if senior.deleted_at is not None:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Senior not found")

    today = datetime.now(timezone.utc).date()
    # A day that hasn't happened yet is a broken clock or someone probing the endpoint.
    if any(r.day > today + timedelta(days=1) for r in payload.rows):
        raise HTTPException(
            status_code=status.HTTP_422_UNPROCESSABLE_ENTITY, detail="day is in the future"
        )
    cutoff = today - timedelta(days=HISTORY_DAYS)

    # A repeated cell would make Postgres refuse the whole statement; the last one wins.
    cells = {
        (r.day, r.feature_name, r.time_block): r
        for r in newest_history_days([r for r in payload.rows if r.day >= cutoff])
    }
    now = datetime.now(timezone.utc).replace(tzinfo=None)
    if cells:
        stmt = pg_insert(RoutineBaselineHistory).values(
            [
                dict(
                    senior_id=senior.id,
                    day=r.day,
                    feature_name=r.feature_name,
                    time_block=r.time_block,
                    median_value=r.median_value,
                    mad_value=r.mad_value,
                    sample_count=r.sample_count,
                    is_seed=r.is_seed,
                    is_estimate=r.is_estimate,
                    updated_at=now,
                )
                for r in cells.values()
            ]
        )
        stmt = stmt.on_conflict_do_update(
            constraint="uq_routine_history_cell",
            set_={
                "median_value": stmt.excluded.median_value,
                "mad_value": stmt.excluded.mad_value,
                "sample_count": stmt.excluded.sample_count,
                "is_seed": stmt.excluded.is_seed,
                "is_estimate": stmt.excluded.is_estimate,
                "updated_at": stmt.excluded.updated_at,
            },
        )
        await db.execute(stmt)
    await db.execute(
        delete(RoutineBaselineHistory).where(
            RoutineBaselineHistory.senior_id == senior.id,
            RoutineBaselineHistory.day < cutoff,
        )
    )
    await db.commit()
    return await _read_routine_history(senior, db)


async def _read_routine_history(senior: Senior, db: AsyncSession) -> RoutineHistoryOut:
    result = await db.execute(
        select(RoutineBaselineHistory)
        .where(RoutineBaselineHistory.senior_id == senior.id)
        .order_by(
            RoutineBaselineHistory.day,
            RoutineBaselineHistory.time_block,
            RoutineBaselineHistory.feature_name,
        )
    )
    rows = list(result.scalars().all())
    return RoutineHistoryOut(
        rows=[RoutineHistoryRow.model_validate(r, from_attributes=True) for r in rows]
    )


@router.get("/{sync_id}/routine/history", response_model=RoutineHistoryOut)
async def read_routine_history(
    sync_id: UUID,
    db: AsyncSession = Depends(get_db),
    user: User = Depends(get_current_user),
) -> RoutineHistoryOut:
    """The last 30 days of a senior's fingerprint, under the same access rule as `read_routine`."""
    return await _read_routine_history(await _viewable_senior(sync_id, db, user), db)


@router.put("/{sync_id}/sampling", response_model=SamplingOut)
async def sync_sampling(
    payload: SamplingSync,
    senior: Senior = Depends(get_authenticated_senior),
    db: AsyncSession = Depends(get_db),
) -> SamplingOut:
    """Stores how many 5-minute readings the phone collected per day (migration 0028).

    Counts per time block, so the team can show the sampling cycle ran and see which phones lose
    hours to the operating system. Not a reading and nothing about the senior's behaviour. Upserts
    per day, so a re-send changes nothing, and only the last 30 days are kept. Nothing in detection
    or escalation reads it. No JWT; the phone proves itself with its device key.
    """
    if senior.deleted_at is not None:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Senior not found")

    today = datetime.now(timezone.utc).date()
    if any(d.day > today + timedelta(days=1) for d in payload.days):
        raise HTTPException(
            status_code=status.HTTP_422_UNPROCESSABLE_ENTITY, detail="day is in the future"
        )
    cutoff = today - timedelta(days=SAMPLING_DAYS)

    # A repeated day would make Postgres refuse the whole statement; the last one wins.
    days = {d.day: d for d in payload.days if d.day >= cutoff}
    now = datetime.now(timezone.utc).replace(tzinfo=None)
    if days:
        stmt = pg_insert(SamplingDay).values(
            [
                dict(
                    senior_id=senior.id,
                    day=d.day,
                    morning=d.morning,
                    afternoon=d.afternoon,
                    evening=d.evening,
                    night=d.night,
                    updated_at=now,
                )
                for d in days.values()
            ]
        )
        stmt = stmt.on_conflict_do_update(
            constraint="uq_sampling_day",
            set_={
                "morning": stmt.excluded.morning,
                "afternoon": stmt.excluded.afternoon,
                "evening": stmt.excluded.evening,
                "night": stmt.excluded.night,
                "updated_at": stmt.excluded.updated_at,
            },
        )
        await db.execute(stmt)
    await db.execute(
        delete(SamplingDay).where(SamplingDay.senior_id == senior.id, SamplingDay.day < cutoff)
    )
    await db.commit()
    return SamplingOut(stored=len(days))


@router.put("/{sync_id}/isolation-forest", response_model=SamplingOut)
async def sync_isolation_forest(
    payload: IsolationForestSync,
    senior: Senior = Depends(get_authenticated_senior),
    db: AsyncSession = Depends(get_db),
) -> SamplingOut:
    """Stores each scored block-day's Isolation Forest result (migration 0034).

    The score, threshold, flag and the six one-sided z-scores the forest saw, so the team can show
    how Layer 2 works from the database. Upserts per day and block, keeps the last 30 days. Nothing
    in detection or escalation reads it. No JWT; the phone proves itself with its device key.
    """
    if senior.deleted_at is not None:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Senior not found")

    today = datetime.now(timezone.utc).date()
    if any(s.day > today + timedelta(days=1) for s in payload.scores):
        raise HTTPException(
            status_code=status.HTTP_422_UNPROCESSABLE_ENTITY, detail="day is in the future"
        )
    cutoff = today - timedelta(days=IF_DAYS)

    # A repeated block-day would make Postgres refuse the whole statement; the last one wins.
    rows = {(s.day, s.time_block): s for s in payload.scores if s.day >= cutoff}
    now = datetime.now(timezone.utc).replace(tzinfo=None)
    fields = (
        "score", "threshold", "flagged", "z_movement", "z_inactivity",
        "z_screen_idle", "z_unlocks", "z_steps", "is_charging", "features_estimated",
    )
    if rows:
        stmt = pg_insert(IsolationForestScore).values(
            [
                dict(
                    senior_id=senior.id,
                    day=s.day,
                    time_block=s.time_block,
                    updated_at=now,
                    **{f: getattr(s, f) for f in fields},
                )
                for s in rows.values()
            ]
        )
        stmt = stmt.on_conflict_do_update(
            constraint="uq_if_score_block_day",
            set_={f: getattr(stmt.excluded, f) for f in (*fields, "updated_at")},
        )
        await db.execute(stmt)
    await db.execute(
        delete(IsolationForestScore).where(
            IsolationForestScore.senior_id == senior.id, IsolationForestScore.day < cutoff
        )
    )
    await db.commit()
    return SamplingOut(stored=len(rows))


@router.put("/{sync_id}/training-runs", response_model=SamplingOut)
async def sync_training_runs(
    payload: TrainingRunSync,
    senior: Senior = Depends(get_authenticated_senior),
    db: AsyncSession = Depends(get_db),
) -> SamplingOut:
    """Stores each nightly Isolation Forest training run's seed, row count and model version
    (migration 0036), so past forests can be rebuilt from the cloud.

    Each run is written once: a seed already stored is left as it is, so a repeated backfill does
    no harm. Nothing is deleted here; runs go when the senior's account is deleted. Nothing in
    detection or escalation reads it. No JWT; the phone proves itself with its device key.
    """
    if senior.deleted_at is not None:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Senior not found")

    # One seed can appear twice in a single upload only if the phone sent it twice; keep the first.
    runs = {}
    for run in payload.runs:
        runs.setdefault(run.seed, run)
    if runs:
        stmt = pg_insert(TrainingRun).values(
            [
                dict(
                    senior_id=senior.id,
                    seed=run.seed,
                    training_rows=run.training_rows,
                    model_version=run.model_version,
                )
                for run in runs.values()
            ]
        )
        stmt = stmt.on_conflict_do_nothing(constraint="uq_training_run_seed")
        await db.execute(stmt)
    await db.commit()
    return SamplingOut(stored=len(runs))


@router.put("/{sync_id}/daily-aggregates", response_model=SamplingOut)
async def sync_daily_aggregates(
    payload: DailyAggregateSync,
    senior: Senior = Depends(get_authenticated_senior),
    db: AsyncSession = Depends(get_db),
) -> SamplingOut:
    """Stores the phone's per-day summaries the fingerprint is learned from (migration 0035).

    One row per day and time block: movement score, longest still spell, longest screen-off spell,
    unlocks, steps, charging, the readings behind them and whether the phone used the block in the
    baseline. Upserts per day and block, keeps the last 90 days. Nothing in detection or escalation
    reads it. No JWT; the phone proves itself with its device key.
    """
    if senior.deleted_at is not None:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Senior not found")

    today = datetime.now(timezone.utc).date()
    if any(r.day > today + timedelta(days=1) for r in payload.rows):
        raise HTTPException(
            status_code=status.HTTP_422_UNPROCESSABLE_ENTITY, detail="day is in the future"
        )
    cutoff = today - timedelta(days=DAILY_AGGREGATE_DAYS)

    # A repeated block-day would make Postgres refuse the whole statement; the last one wins.
    rows = {(r.day, r.time_block): r for r in payload.rows if r.day >= cutoff}
    now = datetime.now(timezone.utc).replace(tzinfo=None)
    fields = (
        "movement_score", "inactivity_duration", "screen_idle_duration", "screen_unlock_count",
        "step_count", "is_charging_majority", "sample_count", "used_in_baseline",
    )
    if rows:
        stmt = pg_insert(DailyAggregateRow).values(
            [
                dict(
                    senior_id=senior.id,
                    day=r.day,
                    time_block=r.time_block,
                    updated_at=now,
                    **{f: getattr(r, f) for f in fields},
                )
                for r in rows.values()
            ]
        )
        stmt = stmt.on_conflict_do_update(
            constraint="uq_daily_aggregate_block_day",
            set_={f: getattr(stmt.excluded, f) for f in (*fields, "updated_at")},
        )
        await db.execute(stmt)
    await db.execute(
        delete(DailyAggregateRow).where(
            DailyAggregateRow.senior_id == senior.id, DailyAggregateRow.day < cutoff
        )
    )
    await db.commit()
    return SamplingOut(stored=len(rows))
