"""Total distance (sum of all minecraft:*_one_cm statistics) per player.

Revision ID: 0004
Revises: 0003
Create Date: 2026-11-25
"""

from collections.abc import Sequence

import sqlalchemy as sa
from alembic import op

revision: str = "0004"
down_revision: str | None = "0003"
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None


def upgrade() -> None:
    op.add_column("players", sa.Column("distance_total_cm", sa.BigInteger(), nullable=False, server_default="0"))
    op.create_check_constraint("ck_players_distance_total_non_negative", "players", "distance_total_cm >= 0")


def downgrade() -> None:
    op.drop_constraint("ck_players_distance_total_non_negative", "players", type_="check")
    op.drop_column("players", "distance_total_cm")
