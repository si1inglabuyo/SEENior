"""daily_aggregates: the phone's per-day summaries the Routine Fingerprint is learned from

Until now `Daily_Aggregates` never left the phone, so the cloud could show the fingerprint and its
daily history but not the days behind it. This table keeps, per senior per day per time block, the
five figures the baseline is learned from (movement score, longest still spell, longest screen-off
spell, unlocks, steps), whether the phone was mostly charging, how many readings the block was
summarised from, and whether the phone judged it full enough to use in the baseline.

This is per-day behavioural data in the cloud: CLAUDE.md section 11 is amended for it (2026-12-01).
`Sensor_Data` (the 5-minute readings) still stays on the phone. Last 90 days only, deleted with the
senior's account. Nothing in detection or escalation reads it.

Revision ID: 0035
Revises: 0034
Create Date: 2026-12-01
"""

from alembic import op
import sqlalchemy as sa

revision = "0035"
down_revision = "0034"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.create_table(
        "daily_aggregates",
        sa.Column("id", sa.Integer(), primary_key=True),
        sa.Column("senior_id", sa.Integer(), sa.ForeignKey("seniors.id"), nullable=False),
        sa.Column("day", sa.Date(), nullable=False),
        sa.Column("time_block", sa.String(16), nullable=False),
        sa.Column("movement_score", sa.Float(), nullable=False),
        sa.Column("inactivity_duration", sa.Integer(), nullable=False),
        sa.Column("screen_idle_duration", sa.Integer(), nullable=False),
        sa.Column("screen_unlock_count", sa.Integer(), nullable=False),
        sa.Column("step_count", sa.Integer(), nullable=False),
        sa.Column("is_charging_majority", sa.Boolean(), nullable=False),
        sa.Column("sample_count", sa.Integer(), nullable=True),
        sa.Column("used_in_baseline", sa.Boolean(), nullable=False),
        sa.Column("updated_at", sa.DateTime(), server_default=sa.func.now(), nullable=False),
        sa.UniqueConstraint("senior_id", "day", "time_block", name="uq_daily_aggregate_block_day"),
    )
    op.create_index("ix_daily_aggregates_senior_id", "daily_aggregates", ["senior_id"])


def downgrade() -> None:
    op.drop_index("ix_daily_aggregates_senior_id", table_name="daily_aggregates")
    op.drop_table("daily_aggregates")
