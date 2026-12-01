"""routine_evidence: the number behind a Layer 1 alert's Medium/High

A Median-MAD alert (`inactivity`, `movement`, `screen_idle`) now carries its score and figures,
e.g. `z=2.84;gate=2.50;value=4320;usual=1800;mad=600` (phone: `RoutineEvidence`): the Modified
Z-Score, the trigger gate in force (2.5, or higher where false-alarm tolerance raised it), the
reading, the senior's usual for that block and its spread (effective MAD). Seconds for stillness
and screen idle, a 0-1 score for movement.

Two nullable columns, as for ml_evidence (0032): `alerts.routine_evidence` (escalated) and
`alert_outcomes.routine_evidence` (cancelled by the senior inside the window). Amends CLAUDE.md
section 11 (2026-12-01): until now no deviation score left the phone. One summary line per
alert, never readings. Shown in no app or dashboard, read by no detection or escalation code,
deleted with the account.

Revision ID: 0033
Revises: 0032
Create Date: 2026-12-01
"""

from alembic import op
import sqlalchemy as sa

revision = "0033"
down_revision = "0032"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.add_column("alerts", sa.Column("routine_evidence", sa.String(length=200), nullable=True))
    op.add_column("alert_outcomes", sa.Column("routine_evidence", sa.String(length=200), nullable=True))


def downgrade() -> None:
    op.drop_column("alert_outcomes", "routine_evidence")
    op.drop_column("alerts", "routine_evidence")
