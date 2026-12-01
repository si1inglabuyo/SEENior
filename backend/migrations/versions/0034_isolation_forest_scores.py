"""isolation_forest_scores: every block-day's Layer 2 score and the six features behind it

Until now the cloud saw the Isolation Forest only through the `ml_flag` alerts it raised; the
score of each block-day and the six numbers it was judged on stayed on the phone. This table keeps,
per senior per day per time block, the score (0-1), the threshold in force, whether it flagged, and
the six one-sided z-scores the forest saw (movement, inactivity, screen idle, unlocks, steps,
charging), so the team can show from the database how Layer 2 works. Ordinary days are included.

This is per-day behavioural data in the cloud: CLAUDE.md section 11 is amended for it (2026-12-01).
The raw Daily_Aggregates values and Sensor_Data still stay on the phone. Last 30 days only, deleted
with the senior's account. Nothing in detection or escalation reads it. For block-days scored before
the phone kept the features, it works them out afterwards against the baseline copy of the night
the block was scored and sends them with features_estimated = true; null only if that is impossible.

Revision ID: 0034
Revises: 0033
Create Date: 2026-12-01
"""

from alembic import op
import sqlalchemy as sa

revision = "0034"
down_revision = "0033"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.create_table(
        "isolation_forest_scores",
        sa.Column("id", sa.Integer(), primary_key=True),
        sa.Column("senior_id", sa.Integer(), sa.ForeignKey("seniors.id"), nullable=False),
        sa.Column("day", sa.Date(), nullable=False),
        sa.Column("time_block", sa.String(16), nullable=False),
        sa.Column("score", sa.Float(), nullable=False),
        sa.Column("threshold", sa.Float(), nullable=False),
        sa.Column("flagged", sa.Boolean(), nullable=False),
        sa.Column("z_movement", sa.Float(), nullable=True),
        sa.Column("z_inactivity", sa.Float(), nullable=True),
        sa.Column("z_screen_idle", sa.Float(), nullable=True),
        sa.Column("z_unlocks", sa.Float(), nullable=True),
        sa.Column("z_steps", sa.Float(), nullable=True),
        sa.Column("is_charging", sa.Boolean(), nullable=True),
        # True when the phone worked the z columns out afterwards (blocks scored before it kept
        # them), against the baseline copy of the night the block was scored. Close, not proven exact.
        sa.Column("features_estimated", sa.Boolean(), server_default=sa.false(), nullable=False),
        sa.Column("updated_at", sa.DateTime(), server_default=sa.func.now(), nullable=False),
        sa.UniqueConstraint("senior_id", "day", "time_block", name="uq_if_score_block_day"),
    )
    op.create_index("ix_isolation_forest_scores_senior_id", "isolation_forest_scores", ["senior_id"])


def downgrade() -> None:
    op.drop_index("ix_isolation_forest_scores_senior_id", table_name="isolation_forest_scores")
    op.drop_table("isolation_forest_scores")
