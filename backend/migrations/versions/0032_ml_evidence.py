"""ml_evidence: why the Isolation Forest flagged

An `ml_flag` alert now carries the forest's score and the six figures it judged, e.g.
`score=0.6712;thr=0.64;rows=23;move=1.20;still=2.31;idle=0;unlock=0.50;steps=1.80;charging=0`
(phone: `MlEvidence`). The five signal figures are one-sided z-features: how many MADs the block
was on the worrying side of the senior's usual (move/unlock/steps below, still/idle above).
`est=1` marks an older flag whose figures the phone rebuilt afterwards.

Two nullable columns, one per place an ml_flag lands: `alerts.ml_evidence` (escalated) and
`alert_outcomes.ml_evidence` (cancelled by the senior inside the window). This amends the
0027 rule that `alert_outcomes` carries no score (CLAUDE.md section 11, 2026-12-01): summary
figures for one block, never readings; `Sensor_Data` and `Daily_Aggregates` stay on the phone.
Shown in no app or dashboard, read by no detection or escalation code, deleted with the account.

Revision ID: 0032
Revises: 0031
Create Date: 2026-12-01
"""

from alembic import op
import sqlalchemy as sa

revision = "0032"
down_revision = "0031"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.add_column("alerts", sa.Column("ml_evidence", sa.String(length=200), nullable=True))
    op.add_column("alert_outcomes", sa.Column("ml_evidence", sa.String(length=200), nullable=True))


def downgrade() -> None:
    op.drop_column("alert_outcomes", "ml_evidence")
    op.drop_column("alerts", "ml_evidence")
