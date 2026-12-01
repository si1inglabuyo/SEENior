"""ml_training_runs: one row per nightly Isolation Forest training run on the phone

To rebuild a past forest from the cloud, the replay needs the seed the phone used, how many training
rows it had, and which model version built it. Until now those lived only on the phone, in
`ml_model_metadata`. This table keeps that per senior: the seed (training time in epoch milliseconds),
the row count, and the model version. It does not keep the trees, which are rebuilt from the seed
and the training rows.

Per-run metadata, not behavioural data, so CLAUDE.md section 11 needs no new amendment. Deleted
with the senior's account (delete_senior). Nothing in detection or escalation reads it.

Revision ID: 0036
Revises: 0035
Create Date: 2026-12-01
"""

from alembic import op
import sqlalchemy as sa

revision = "0036"
down_revision = "0035"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.create_table(
        "ml_training_runs",
        sa.Column("id", sa.Integer(), primary_key=True),
        sa.Column("senior_id", sa.Integer(), sa.ForeignKey("seniors.id"), nullable=False),
        sa.Column("seed", sa.BigInteger(), nullable=False),
        sa.Column("training_rows", sa.Integer(), nullable=False),
        sa.Column("model_version", sa.String(16), nullable=False),
        sa.Column("created_at", sa.DateTime(), server_default=sa.func.now(), nullable=False),
        sa.UniqueConstraint("senior_id", "seed", name="uq_training_run_seed"),
    )
    op.create_index("ix_ml_training_runs_senior_id", "ml_training_runs", ["senior_id"])


def downgrade() -> None:
    op.drop_index("ix_ml_training_runs_senior_id", table_name="ml_training_runs")
    op.drop_table("ml_training_runs")
