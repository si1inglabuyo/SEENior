"""Nightly Isolation Forest training runs, sent by the senior's phone (migration 0036).

Per run: the seed the phone trained with (the training time in epoch milliseconds), how many
training rows it had, and the model version. The trees are not sent; they are rebuilt from the seed
and the training rows. Per-run metadata, not behavioural data.
"""

from pydantic import BaseModel, Field

# A run's rows are the newest 56 usable block-days, so a stored run always has at least the 20 the
# forest needs and never more than the window holds.
MIN_TRAINING_ROWS = 20
MAX_TRAINING_ROWS = 56

# The cloud receives every run the phone still holds. A pilot phone has a few hundred at most.
MAX_RUNS_PER_UPLOAD = 500


class TrainingRunIn(BaseModel):
    seed: int = Field(gt=0)
    training_rows: int = Field(ge=MIN_TRAINING_ROWS, le=MAX_TRAINING_ROWS)
    model_version: str = Field(min_length=1, max_length=16)


class TrainingRunSync(BaseModel):
    runs: list[TrainingRunIn] = Field(max_length=MAX_RUNS_PER_UPLOAD)
