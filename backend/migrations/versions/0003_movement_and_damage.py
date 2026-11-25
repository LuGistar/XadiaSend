"""Distance walked and damage dealt/taken per player.

Revision ID: 0003
Revises: 0002
Create Date: 2026-11-25
"""

from collections.abc import Sequence

import sqlalchemy as sa
from alembic import op

revision: str = "0003"
down_revision: str | None = "0002"
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None

COLUMNS = {
    "distance_walked_cm": "ck_players_walked_non_negative",
    "damage_dealt": "ck_players_damage_dealt_non_negative",
    "damage_taken": "ck_players_damage_taken_non_negative",
}


def upgrade() -> None:
    for column, check in COLUMNS.items():
        op.add_column("players", sa.Column(column, sa.BigInteger(), nullable=False, server_default="0"))
        op.create_check_constraint(check, "players", f"{column} >= 0")


def downgrade() -> None:
    for column, check in COLUMNS.items():
        op.drop_constraint(check, "players", type_="check")
        op.drop_column("players", column)
