import enum
import uuid
from datetime import date, datetime

from sqlalchemy import BigInteger, Enum, Float, ForeignKey, Integer, JSON, String, Text, UniqueConstraint
from sqlalchemy.orm import Mapped, mapped_column, relationship
from sqlalchemy.sql import func

from app.db.session import Base


def _enum_values(enum_cls: type[enum.Enum]) -> list[str]:
    """Enum() stores member names by default; the Postgres enums use the lowercase values,
    so every Enum column must be told to use .value."""
    return [member.value for member in enum_cls]


class UserRole(str, enum.Enum):
    FAMILY_CONTACT = "family_contact"
    BARANGAY_RESPONDER = "barangay_responder"


class ContactType(str, enum.Enum):
    FAMILY = "family"
    BARANGAY_RESPONDER = "barangay_responder"


class UnlinkActor(str, enum.Enum):
    """Which side ended a pairing — recorded so an unlink is attributable after the fact."""

    SENIOR = "senior"
    FAMILY = "family"


class SeniorStatus(str, enum.Enum):
    """Whether a barangay still lists this senior on its active roster.

    Not the same as `deleted_at`, which is the senior's own decision and wipes the phone.
    `status` is the responder's bookkeeping and does not touch the phone. Marking a senior
    INACTIVE must not stop their alerts reaching the barangay, since that is the last tier.
    """

    ACTIVE = "active"
    INACTIVE = "inactive"


class RiskLevel(str, enum.Enum):
    LOW = "low"
    MEDIUM = "medium"
    HIGH = "high"


class TriggerType(str, enum.Enum):
    INACTIVITY = "inactivity"
    MOVEMENT = "movement"
    SCREEN_IDLE = "screen_idle"
    CHARGING = "charging"
    SOS = "sos"
    ML_FLAG = "ml_flag"
    FALL_PATTERN = "fall_pattern"


class AlertStatus(str, enum.Enum):
    PENDING = "pending"
    ACKNOWLEDGED = "acknowledged"
    ESCALATED = "escalated"
    RESOLVED = "resolved"
    FALSE_POSITIVE = "false_positive"


class User(Base):
    """Cloud login for a family contact or barangay responder — seniors never log in here."""

    __tablename__ = "users"

    id: Mapped[int] = mapped_column(primary_key=True)
    username: Mapped[str] = mapped_column(String(64), unique=True, index=True)
    # Null for Google-only accounts, which have no password.
    password_hash: Mapped[str | None] = mapped_column(String(255), nullable=True)
    role: Mapped[UserRole] = mapped_column(
        Enum(UserRole, name="user_role", values_callable=_enum_values)
    )
    # Display name shown on the senior's Contacts screen. Null for barangay accounts.
    full_name: Mapped[str | None] = mapped_column(String(128), nullable=True)
    phone: Mapped[str | None] = mapped_column(String(20), nullable=True)
    # Family login identity. Barangay responders log in by username, so this stays null for them.
    email: Mapped[str | None] = mapped_column(String(255), unique=True, index=True, nullable=True)
    # Google's stable account ID, set only for Google-linked accounts.
    google_sub: Mapped[str | None] = mapped_column(String(255), unique=True, index=True, nullable=True)
    # Firebase Auth's stable account ID (family accounts only).
    firebase_uid: Mapped[str | None] = mapped_column(String(255), unique=True, index=True, nullable=True)
    # Scopes a barangay_responder's dashboard queries; unused for family contacts.
    barangay: Mapped[str | None] = mapped_column(String(128), nullable=True)
    # "en" / "fil", same codes as the senior app's language preference. Drives the family
    # app's language; barangay accounts never read it.
    language_preference: Mapped[str] = mapped_column(String(8), server_default="en")
    is_active: Mapped[bool] = mapped_column(default=True)
    # Migration 0020. When true, a correct password is not enough: the account must also
    # enter the 6-digit code texted to `phone`. Set by the OSCA officer; off by default so an
    # account without a working phone number can never be locked out by it.
    two_factor_enabled: Mapped[bool] = mapped_column(default=False, server_default="false")
    # Where the sign-in code is texted. Deliberately not `phone`: escalation texts every
    # responder's `phone` when an alert reaches the barangay, and a number kept only for
    # sign-in codes must never receive alerts.
    two_factor_phone: Mapped[str | None] = mapped_column(String(20), nullable=True)
    created_at: Mapped[datetime] = mapped_column(server_default=func.now())

    # Soft deletion (migration 0010): a null deleted_at means a live account. On delete the
    # account is deactivated, pairings are unlinked and username/email/google_sub are
    # tombstoned so they can be reused. deletion_reason is a stable code, not the label.
    deleted_at: Mapped[datetime | None] = mapped_column(nullable=True)
    deletion_reason: Mapped[str | None] = mapped_column(String(64), nullable=True)
    deletion_note: Mapped[str | None] = mapped_column(String(500), nullable=True)

    contacts: Mapped[list["Contact"]] = relationship(back_populates="user")
    # delete-orphan so a deactivated account's tokens stop receiving pushes.
    device_tokens: Mapped[list["DeviceToken"]] = relationship(
        back_populates="user", cascade="all, delete-orphan"
    )

    @property
    def has_password(self) -> bool:
        """True for Google-only accounts. The family app uses it to offer "Set a password"
        instead of "Change password"."""
        return self.password_hash is not None


class LoginChallenge(Base):
    """One pending SMS sign-in code (migration 0020).

    Created after a correct password for a two-factor account. Only a keyed hash of the code
    is stored, and `attempts` counts wrong guesses across every resend, so asking for a new
    code never buys more guesses. The row is short-lived: it expires in minutes and is
    cleared whenever the account starts a new sign-in.
    """

    __tablename__ = "login_challenges"

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=lambda: str(uuid.uuid4()))
    user_id: Mapped[int] = mapped_column(ForeignKey("users.id"), index=True)
    code_hash: Mapped[str] = mapped_column(String(64))
    expires_at: Mapped[datetime]
    attempts: Mapped[int] = mapped_column(default=0, server_default="0")
    sends: Mapped[int] = mapped_column(default=1, server_default="1")
    last_sent_at: Mapped[datetime] = mapped_column(server_default=func.now())
    consumed: Mapped[bool] = mapped_column(default=False, server_default="false")
    created_at: Mapped[datetime] = mapped_column(server_default=func.now())


class DeviceToken(Base):
    """One FCM registration token (one app install on one device) for a user.

    Its own table because a user can have several devices, and FCM expires tokens
    individually. `token` is globally unique so a device handed to someone else moves to
    the new account. See register_device in api/routes/devices.py.
    """

    __tablename__ = "device_tokens"

    id: Mapped[int] = mapped_column(primary_key=True)
    user_id: Mapped[int] = mapped_column(ForeignKey("users.id"), index=True)
    token: Mapped[str] = mapped_column(String(255), unique=True, index=True)
    platform: Mapped[str] = mapped_column(String(16), server_default="android")
    created_at: Mapped[datetime] = mapped_column(server_default=func.now())
    # Refreshed whenever the app re-registers, so stale tokens can be pruned.
    last_seen_at: Mapped[datetime] = mapped_column(server_default=func.now())

    user: Mapped["User"] = relationship(back_populates="device_tokens")


class Pook(Base):
    """One of a barangay's political subdivisions (Barangay U.P. Campus has sixteen).

    Reference data, seeded by migration 0016. A senior's pook is a label the barangay
    dashboard shows so a responder knows which area an alert is in. It is never read by
    escalation: a missing or stale pook must not be able to misroute an alert.
    """

    __tablename__ = "pooks"

    id: Mapped[int] = mapped_column(primary_key=True)
    barangay: Mapped[str] = mapped_column(String(128), index=True)
    name: Mapped[str] = mapped_column(String(64))
    # The printed name from the barangay profile, e.g. "Pook Gen. Emilio Aguinaldo
    # (including Hardin ng Rosas and Hardin ng Bougainvilla)".
    description: Mapped[str | None] = mapped_column(String(255), nullable=True)
    sector: Mapped[str] = mapped_column(String(16))  # "north" or "south"
    # The designated responder the hall staff phone for an alert from this pook (migration 0022),
    # edited on the barangay dashboard. For the desk only: never sent to a senior's app and never
    # read by escalation.
    responder_name: Mapped[str | None] = mapped_column(String(64), nullable=True)
    responder_phone: Mapped[str | None] = mapped_column(String(32), nullable=True)


class HallClosedDay(Base):
    """A weekday the barangay hall is shut (holiday, power cut), marked by a responder (migration 0021).

    Weekends and the 8-to-5 hours are not rows: those live in `core/after_hours.py`. One row per
    (barangay, Manila calendar day). The apps and the dashboard read the days from today on, so
    an old row does nothing and needs no cleanup. It only changes what the apps *say* about when
    a responder is on duty; escalation never reads it, so a stale row cannot hold back an alert.
    """

    __tablename__ = "hall_closed_days"
    __table_args__ = (UniqueConstraint("barangay", "day", name="uq_hall_closed_day"),)

    id: Mapped[int] = mapped_column(primary_key=True)
    barangay: Mapped[str] = mapped_column(String(128), index=True)
    day: Mapped[date] = mapped_column()
    set_by_user_id: Mapped[int | None] = mapped_column(ForeignKey("users.id"), nullable=True)
    created_at: Mapped[datetime] = mapped_column(server_default=func.now())


class Senior(Base):
    """Cloud record for a senior: identity and device health. The fingerprint's summary lives in
    `RoutineBaseline`; raw sensor data and per-day aggregates stay on the phone."""

    __tablename__ = "seniors"

    id: Mapped[int] = mapped_column(primary_key=True)
    sync_id: Mapped[uuid.UUID] = mapped_column(
        default=uuid.uuid4, unique=True, index=True
    )
    first_name: Mapped[str] = mapped_column(String(64))
    last_name: Mapped[str] = mapped_column(String(64))
    age: Mapped[int] = mapped_column(server_default="0")
    gender: Mapped[str] = mapped_column(String(16), server_default="unknown")
    barangay: Mapped[str] = mapped_column(String(128))
    address: Mapped[str] = mapped_column(String(255))
    mobile_number: Mapped[str] = mapped_column(String(20))
    invite_code: Mapped[str | None ] = mapped_column(String(6), nullable=True)
    invite_code_expires_at: Mapped[datetime | None] = mapped_column(nullable=True)
    created_at: Mapped[datetime] = mapped_column(server_default=func.now())

    # Device health from POST /seniors/{sync_id}/heartbeat, overwritten each time. Kept as
    # single values, not a history, because a charge history would reveal routine. Null
    # means never heard from, which is different from 0%.
    last_seen_at: Mapped[datetime | None] = mapped_column(nullable=True)
    battery_percent: Mapped[int | None] = mapped_column(nullable=True)
    is_charging: Mapped[bool | None] = mapped_column(nullable=True)

    # The phone's FCM token, and when the server last used it to wake the phone. Stored on
    # `seniors` because a senior has no users row (see migration 0008). Refreshed on every
    # heartbeat. Null means this phone can't be woken.
    push_token: Mapped[str | None] = mapped_column(String(255), nullable=True)
    last_nudge_at: Mapped[datetime | None] = mapped_column(nullable=True)

    # SHA-256 of the key this senior's phone sends in X-Device-Key (migration 0014; see
    # app/core/device_key.py). Null until the phone has claimed a key.
    device_key_hash: Mapped[str | None] = mapped_column(String(64), nullable=True)

    # Soft deletion (migration 0010): a null deleted_at means a live record. Barangay
    # dashboard queries must exclude rows where deleted_at is set.
    deleted_at: Mapped[datetime | None] = mapped_column(nullable=True)
    deletion_reason: Mapped[str | None] = mapped_column(String(64), nullable=True)
    deletion_note: Mapped[str | None] = mapped_column(String(500), nullable=True)

    # Barangay roster state (migration 0012); see SeniorStatus. It controls whether a
    # responder counts this senior on their roster, never whether an alert reaches them.
    # Defaults to "active" so no row is left undefined.
    status: Mapped[SeniorStatus] = mapped_column(
        Enum(SeniorStatus, name="senior_status", values_callable=_enum_values),
        server_default=SeniorStatus.ACTIVE.value,
        nullable=False,
    )
    # Who last changed the status and when. Null for rows that were never changed.
    status_changed_at: Mapped[datetime | None] = mapped_column(nullable=True)
    status_changed_by: Mapped[int | None] = mapped_column(
        ForeignKey("users.id"), nullable=True
    )

    # Which pook the senior lives in (migration 0016). Optional, display only.
    pook_id: Mapped[int | None] = mapped_column(ForeignKey("pooks.id"), nullable=True)
    pook: Mapped["Pook | None"] = relationship(lazy="joined")

    contacts: Mapped[list["Contact"]] = relationship(back_populates="senior")
    alerts: Mapped[list["Alert"]] = relationship(back_populates="senior")


class RoutineBaseline(Base):
    """A senior's Routine Fingerprint as the phone last computed it (migration 0018).

    One row per (feature, time block), so at most 20 per senior, overwritten in place on every
    sync: the current fingerprint, never a history. Each row is a median and a MAD over the
    trailing 14 days, a statistical summary and not a sensor reading, so the raw-data boundary in
    spec section 11 holds. Per-day aggregates and `Sensor_Data` are not synced.
    """

    __tablename__ = "routine_baseline"
    __table_args__ = (
        UniqueConstraint("senior_id", "feature_name", "time_block", name="uq_routine_baseline_cell"),
    )

    id: Mapped[int] = mapped_column(primary_key=True)
    senior_id: Mapped[int] = mapped_column(ForeignKey("seniors.id"), index=True)
    feature_name: Mapped[str] = mapped_column(String(32))
    time_block: Mapped[str] = mapped_column(String(16))
    median_value: Mapped[float] = mapped_column(Float)
    mad_value: Mapped[float] = mapped_column(Float)
    sample_count: Mapped[int] = mapped_column()
    # True while the row is still partly the onboarding questionnaire's answer.
    is_seed: Mapped[bool] = mapped_column()
    updated_at: Mapped[datetime] = mapped_column(server_default=func.now())


class AlertOutcomeRecord(Base):
    """The senior's one-tap "what happened" answer for an alert the phone closed itself
    (migration 0027), so alerts cancelled inside the response window can be counted.

    Such an alert never reaches `alerts` (the family is not told about a false alarm the senior
    cancelled), so its answer would otherwise stay on the phone. One row per alert: when it fired,
    its type, risk level and time block, and the answer code. NOT a copy of the alert: no location,
    no fall evidence or trace, no deviation score. It never notifies anyone and is not shown in the
    family app or the barangay dashboard; nothing in detection, escalation or false-alarm
    tolerance reads it. An alert that did escalate keeps its answer in `Alert.outcome_reason`.
    """

    __tablename__ = "alert_outcomes"
    __table_args__ = (UniqueConstraint("senior_id", "alert_sync_id", name="uq_alert_outcome_alert"),)

    id: Mapped[int] = mapped_column(primary_key=True)
    senior_id: Mapped[int] = mapped_column(ForeignKey("seniors.id"), index=True)
    # The phone's own id for the alert; the cloud never had an `alerts` row for it.
    alert_sync_id: Mapped[uuid.UUID] = mapped_column()
    trigger_type: Mapped[str] = mapped_column(String(20))
    risk_level: Mapped[str] = mapped_column(String(10))
    time_block: Mapped[str] = mapped_column(String(16))
    triggered_at: Mapped[datetime | None] = mapped_column(nullable=True)
    outcome_reason: Mapped[str] = mapped_column(String(32))
    # Seconds from the alert firing to the senior closing it (migration 0028). For an SOS this
    # separates an instant slip of the finger from a deliberate change of mind.
    cancelled_after_seconds: Mapped[int | None] = mapped_column(nullable=True)
    # The senior's typed reason when the code is `other` (migration 0029).
    outcome_detail: Mapped[str | None] = mapped_column(String(120), nullable=True)
    # ml_flag only (migration 0032): the Isolation Forest's score and the six figures it judged.
    # Amends this table's "no score" rule (CLAUDE.md section 11, 2026-12-01). See Alert.ml_evidence.
    ml_evidence: Mapped[str | None] = mapped_column(String(200), nullable=True)
    # Median-MAD triggers only (migration 0033): the score and figures. See Alert.routine_evidence.
    routine_evidence: Mapped[str | None] = mapped_column(String(200), nullable=True)
    created_at: Mapped[datetime] = mapped_column(server_default=func.now())


class SamplingDay(Base):
    """How many 5-minute readings a phone collected on one day (migration 0028), so the team can
    show the sampling cycle ran and see which phones lose hours to the operating system.

    Counts only, per time block: it holds no reading and says nothing about what the senior did,
    only whether the phone was collecting (about 288 a day when it runs all day). Last 30 days.
    Nothing in detection or escalation reads it.
    """

    __tablename__ = "sampling_daily"
    __table_args__ = (UniqueConstraint("senior_id", "day", name="uq_sampling_day"),)

    id: Mapped[int] = mapped_column(primary_key=True)
    senior_id: Mapped[int] = mapped_column(ForeignKey("seniors.id"), index=True)
    day: Mapped[date] = mapped_column()
    morning: Mapped[int] = mapped_column()
    afternoon: Mapped[int] = mapped_column()
    evening: Mapped[int] = mapped_column()
    night: Mapped[int] = mapped_column()
    updated_at: Mapped[datetime] = mapped_column(server_default=func.now())


class IsolationForestScore(Base):
    """One block-day's Isolation Forest result (migration 0034): the score, the threshold in force,
    whether it flagged, and the six one-sided z-scores the forest was given.

    Per-day behavioural data, under the CLAUDE.md section 11 amendment of 2026-12-01. Last 30 days.
    The z columns are null for block-days scored before the phone kept them. Nothing in detection
    or escalation reads it.
    """

    __tablename__ = "isolation_forest_scores"
    __table_args__ = (
        UniqueConstraint("senior_id", "day", "time_block", name="uq_if_score_block_day"),
    )

    id: Mapped[int] = mapped_column(primary_key=True)
    senior_id: Mapped[int] = mapped_column(ForeignKey("seniors.id"), index=True)
    day: Mapped[date] = mapped_column()
    time_block: Mapped[str] = mapped_column(String(16))
    score: Mapped[float] = mapped_column(Float)
    threshold: Mapped[float] = mapped_column(Float)
    flagged: Mapped[bool] = mapped_column()
    z_movement: Mapped[float | None] = mapped_column(Float, nullable=True)
    z_inactivity: Mapped[float | None] = mapped_column(Float, nullable=True)
    z_screen_idle: Mapped[float | None] = mapped_column(Float, nullable=True)
    z_unlocks: Mapped[float | None] = mapped_column(Float, nullable=True)
    z_steps: Mapped[float | None] = mapped_column(Float, nullable=True)
    is_charging: Mapped[bool | None] = mapped_column(nullable=True)
    # Worked out afterwards against that night's baseline copy, not saved at scoring time.
    features_estimated: Mapped[bool] = mapped_column(default=False, server_default="false")
    updated_at: Mapped[datetime] = mapped_column(server_default=func.now())


class TrainingRun(Base):
    """One nightly Isolation Forest training run from the phone (migration 0036).

    The seed is the training time in epoch milliseconds, the same value the phone passed to
    `IsolationForest.train`, so a forest can be rebuilt from the cloud inputs. The trees
    themselves are never stored. Only the seed, the row count and the model version are kept.
    Per-run metadata, not behavioural data. Deleted with the senior's account.
    Nothing in detection or escalation reads it.
    """

    __tablename__ = "ml_training_runs"
    __table_args__ = (
        UniqueConstraint("senior_id", "seed", name="uq_training_run_seed"),
    )

    id: Mapped[int] = mapped_column(primary_key=True)
    senior_id: Mapped[int] = mapped_column(ForeignKey("seniors.id"), index=True)
    seed: Mapped[int] = mapped_column(BigInteger)
    training_rows: Mapped[int] = mapped_column(Integer)
    model_version: Mapped[str] = mapped_column(String(16))
    created_at: Mapped[datetime] = mapped_column(server_default=func.now())


class DailyAggregateRow(Base):
    """One block-day of the phone's `Daily_Aggregates` (migration 0035): the five figures the
    Routine Fingerprint is learned from, charging, the readings behind them, and whether the phone
    used the block in the baseline.

    Per-day behavioural data, under the CLAUDE.md section 11 amendment of 2026-12-01. Last 90 days.
    `Sensor_Data` still never leaves the phone. Nothing in detection or escalation reads it.
    """

    __tablename__ = "daily_aggregates"
    __table_args__ = (
        UniqueConstraint("senior_id", "day", "time_block", name="uq_daily_aggregate_block_day"),
    )

    id: Mapped[int] = mapped_column(primary_key=True)
    senior_id: Mapped[int] = mapped_column(ForeignKey("seniors.id"), index=True)
    day: Mapped[date] = mapped_column()
    time_block: Mapped[str] = mapped_column(String(16))
    movement_score: Mapped[float] = mapped_column(Float)
    inactivity_duration: Mapped[int] = mapped_column()
    screen_idle_duration: Mapped[int] = mapped_column()
    screen_unlock_count: Mapped[int] = mapped_column()
    step_count: Mapped[int] = mapped_column()
    is_charging_majority: Mapped[bool] = mapped_column()
    sample_count: Mapped[int | None] = mapped_column(nullable=True)
    used_in_baseline: Mapped[bool] = mapped_column()
    updated_at: Mapped[datetime] = mapped_column(server_default=func.now())


class RoutineBaselineHistory(Base):
    """One day's copy of the Routine Fingerprint (migration 0024), so the family app and the
    dashboard can show how a routine was learned.

    Same shape as `RoutineBaseline` plus a calendar `day`: a median and a MAD per feature per time
    block, at most 20 rows a day, and only the last 30 days are kept (the sync trims older ones).
    A statistical summary, never a sensor reading; `Sensor_Data` and `Daily_Aggregates` still stay
    on the phone. This amends spec section 11 (see the 2026-11-14 note there).

    `is_estimate` is true for days the phone worked out afterwards from its stored daily summaries
    with today's rules, and false for a copy it saved that night. The apps say so in plain words.
    """

    __tablename__ = "routine_baseline_history"
    __table_args__ = (
        UniqueConstraint("senior_id", "day", "feature_name", "time_block", name="uq_routine_history_cell"),
    )

    id: Mapped[int] = mapped_column(primary_key=True)
    senior_id: Mapped[int] = mapped_column(ForeignKey("seniors.id"), index=True)
    day: Mapped[date] = mapped_column()
    feature_name: Mapped[str] = mapped_column(String(32))
    time_block: Mapped[str] = mapped_column(String(16))
    median_value: Mapped[float] = mapped_column(Float)
    mad_value: Mapped[float] = mapped_column(Float)
    sample_count: Mapped[int] = mapped_column()
    is_seed: Mapped[bool] = mapped_column()
    is_estimate: Mapped[bool] = mapped_column()
    updated_at: Mapped[datetime] = mapped_column(server_default=func.now())


class RoutineTiming(Base):
    """When each time block of a senior's day starts, and when the phone usually saw them first
    and last active (migration 0025). One row per senior, overwritten in place.

    The four `*_start` figures are minutes after midnight and come from the wake and sleep times
    the senior typed at setup, so the apps can say "Morning, 6:00 AM to 11:00 AM" instead of a bare
    "Morning". `wake_minute` / `evening_last_minute` are a median over the last 14 days (shown
    only once at least 3 days stand behind them, otherwise null): a statistical summary like the
    fingerprint, never a single day and never a reading. Display only: nothing in detection or
    escalation reads this table, so a wrong or missing row cannot misroute an alert.
    """

    __tablename__ = "routine_timing"

    id: Mapped[int] = mapped_column(primary_key=True)
    senior_id: Mapped[int] = mapped_column(ForeignKey("seniors.id"), unique=True)
    morning_start: Mapped[int] = mapped_column()
    afternoon_start: Mapped[int] = mapped_column()
    evening_start: Mapped[int] = mapped_column()
    night_start: Mapped[int] = mapped_column()
    wake_minute: Mapped[int | None] = mapped_column(nullable=True)
    wake_days: Mapped[int] = mapped_column(default=0)
    evening_last_minute: Mapped[int | None] = mapped_column(nullable=True)
    evening_last_days: Mapped[int] = mapped_column(default=0)
    # Migration 0031: when the phone usually saw the senior last active in the afternoon.
    afternoon_last_minute: Mapped[int | None] = mapped_column(nullable=True)
    afternoon_last_days: Mapped[int] = mapped_column(default=0)
    updated_at: Mapped[datetime] = mapped_column(server_default=func.now())


class Contact(Base):
    """Links a Users account (family or barangay responder) to a senior.

    Unlinking is soft: the row keeps `unlinked_at` / `unlinked_by` for the audit trail, so
    user-facing queries must filter on `unlinked_at IS NULL` (see `active_contacts()` in
    api/routes/contacts.py). Uniqueness is a partial index over active rows only
    (`uq_contact_pair_active`, migration 0005), so a pair can link, unlink and link again.
    """

    __tablename__ = "contacts"

    id: Mapped[int] = mapped_column(primary_key=True)
    senior_id: Mapped[int] = mapped_column(ForeignKey("seniors.id"))
    user_id: Mapped[int] = mapped_column(ForeignKey("users.id"))
    contact_type: Mapped[ContactType] = mapped_column(
        Enum(ContactType, name="contact_type", values_callable=_enum_values)
    )
    # Per-pairing: how this family member relates to the senior ("daughter", "son", ...).
    relationship_label: Mapped[str | None] = mapped_column(String(32), nullable=True)
    created_at: Mapped[datetime] = mapped_column(server_default=func.now())
    # NULL means the pairing is live. Both set together, never one without the other.
    unlinked_at: Mapped[datetime | None] = mapped_column(nullable=True)
    unlinked_by: Mapped[UnlinkActor | None] = mapped_column(
        Enum(UnlinkActor, name="unlink_actor", values_callable=_enum_values), nullable=True
    )

    senior: Mapped["Senior"] = relationship(back_populates="contacts")
    user: Mapped["User"] = relationship(back_populates="contacts")

    @staticmethod
    def is_active():
        """WHERE clause for "this pairing is still live". Every query that decides what a
        user may see or do must include it, or a removed contact keeps access."""
        return Contact.unlinked_at.is_(None)


class Alert(Base):
    """Alert metadata only — never raw sensor readings; `sync_id` avoids cross-device ID collisions."""

    __tablename__ = "alerts"

    id: Mapped[int] = mapped_column(primary_key=True)
    sync_id: Mapped[uuid.UUID] = mapped_column(
        default=uuid.uuid4, unique=True, index=True
    )
    senior_id: Mapped[int] = mapped_column(ForeignKey("seniors.id"))
    risk_level: Mapped[RiskLevel] = mapped_column(
        Enum(RiskLevel, name="risk_level", values_callable=_enum_values)
    )
    trigger_type: Mapped[TriggerType] = mapped_column(
        Enum(TriggerType, name="trigger_type", values_callable=_enum_values)
    )
    status: Mapped[AlertStatus] = mapped_column(
        Enum(AlertStatus, name="alert_status", values_callable=_enum_values),
        default=AlertStatus.PENDING,
    )
    # Anonymous cluster ID captured only at alert-trigger time — never raw coordinates.
    location_cluster_id: Mapped[str | None] = mapped_column(String(64), nullable=True)
    escalation_steps: Mapped[list | None] = mapped_column(JSON, nullable=True)
    created_at: Mapped[datetime] = mapped_column(server_default=func.now())
    # When the phone's detector actually fired (sent by the client, null on older rows).
    # Escalation deadlines still use created_at, since a client clock can't be trusted. This
    # is only for showing the real time and for the delivery-time metric.
    triggered_at: Mapped[datetime | None] = mapped_column(nullable=True)
    resolved_at: Mapped[datetime | None] = mapped_column(nullable=True)
    # Fall alerts only (migration 0015): the detector thresholds in force and how many false and
    # real fall alerts earned them, e.g. "impact_min=27.5;base_impact=25.0;still_ms=8800;
    # base_still=8000;false=2;real=0". A setting and two counts, never a sensor reading, so it
    # stays inside the privacy boundary. Null for every other trigger and older rows.
    fall_tolerance: Mapped[str | None] = mapped_column(String(200), nullable=True)
    # Fall alerts only (migration 0017): what each detector gate measured on the fall that
    # confirmed, e.g. "ff=400;imp=35.0;still=10500;rot=4.5" (free fall ms, impact peak m/s2,
    # stillness ms, rotation peak rad/s; rot absent when the phone has no gyroscope). Four summary
    # figures, never the sample stream, so the privacy boundary holds. Shows the panel which
    # phases satisfied the alert. Null for every other trigger and older rows.
    fall_evidence: Mapped[str | None] = mapped_column(String(200), nullable=True)
    # Fall alerts only (migration 0019): what the senior was doing when the fall was judged, e.g.
    # "pre_dev=2.8;active=1;night=0" (mean movement of the phone in the 2 s before the free fall,
    # m/s2 off 1 g; active=1 when that is at least 1.5; night=1 when the alert fell in the
    # senior's night block). Two derived figures and a flag, never the sample stream. Recorded so
    # a dropped phone at rest can be told apart from a fall while moving; it does not change the
    # detector's decision. Null for every other trigger and older rows.
    fall_context: Mapped[str | None] = mapped_column(String(200), nullable=True)
    # Fall alerts only (migration 0023): the working behind fall_context's pre_dev, at the panel's
    # request. One figure per accelerometer reading in the 2 s before the free fall, oldest first:
    # "dev=0.0034,0.0034,..." where each is |magnitude - 9.80665| in m/s2. Adding them gives
    # fall_context's sum; dividing by n gives pre_dev. AMENDS the raw-data boundary (CLAUDE.md
    # section 11, 2026-11-10): this is the first per-reading series to leave the phone. It is the
    # distance of the total acceleration from 1 g, never the three axes, never orientation, never
    # a timestamp. Confirmed falls only; cleared when the senior deletes their account. Null for
    # every other trigger and older rows.
    fall_trace: Mapped[str | None] = mapped_column(Text, nullable=True)
    # What the senior said happened after answering "I'm safe" (migration 0026), one fixed code:
    # phone_dropped / fell_fine (falls), unused_fine / left_behind_fine (anomalies), other. Never
    # free text. A record, not a rule: nothing in detection, escalation or false-alarm tolerance
    # reads it. Null when the senior skipped the question, and for older rows.
    outcome_reason: Mapped[str | None] = mapped_column(String(32), nullable=True)
    # The senior's typed reason when the code is `other` (migration 0029), 120 characters at most.
    # The one free-text field on an alert; only the team reads it. A record, not a rule.
    outcome_detail: Mapped[str | None] = mapped_column(String(120), nullable=True)
    # ml_flag alerts only (migration 0032): why the Isolation Forest flagged, e.g.
    # "score=0.6712;thr=0.64;rows=23;move=1.20;still=2.31;idle=0;unlock=0.50;steps=1.80;charging=0".
    # The score, the threshold, how many usable block-days it trained on, and how many MADs the
    # block sat on the worrying side of the senior's usual per signal (move/unlock/steps below,
    # still/idle above). est=1: an older flag rebuilt afterwards. Summary figures for one block,
    # never readings. A record, not a rule. Null for every other trigger and older rows.
    ml_evidence: Mapped[str | None] = mapped_column(String(200), nullable=True)
    # Median-MAD alerts only (inactivity / movement / screen_idle, migration 0033): the number
    # behind Medium/High, e.g. "z=2.84;gate=2.50;value=4320;usual=1800;mad=600": the Modified
    # Z-Score, the trigger gate in force, the reading, the senior's usual for that block and its
    # spread (seconds for stillness and screen idle, 0-1 for movement). Follows a severity raise.
    # One summary line, never readings. A record, not a rule. Null for other triggers.
    routine_evidence: Mapped[str | None] = mapped_column(String(200), nullable=True)

    senior: Mapped["Senior"] = relationship(back_populates="alerts")
