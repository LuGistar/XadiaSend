"""Drop confirmed placements (placed blocks come only from the native statistics).

Revision ID: 0002
Revises: 0001
Create Date: 2026-11-25
"""

from collections.abc import Sequence

import sqlalchemy as sa
from alembic import op
from sqlalchemy.dialects import postgresql

revision: str = "0002"
down_revision: str | None = "0001"
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None

TS = sa.DateTime(timezone=True)
UUID = postgresql.UUID(as_uuid=True)


def upgrade() -> None:
    op.drop_index("ix_placement_batches_player_uuid", table_name="placement_batches")
    op.drop_table("placement_batches")
    op.drop_constraint("ck_block_statistics_confirmed_non_negative", "block_statistics", type_="check")
    op.drop_column("block_statistics", "placed_confirmed_count")
    # Rows that only existed for confirmed placements are now empty.
    op.execute("DELETE FROM block_statistics WHERE mined_count = 0 AND placed_count = 0")


def downgrade() -> None:
    op.add_column(
        "block_statistics",
        sa.Column("placed_confirmed_count", sa.BigInteger(), nullable=False, server_default="0"),
    )
    op.create_check_constraint(
        "ck_block_statistics_confirmed_non_negative", "block_statistics", "placed_confirmed_count >= 0"
    )
    op.create_table(
        "placement_batches",
        sa.Column("batch_id", UUID, primary_key=True),
        sa.Column("player_uuid", UUID, sa.ForeignKey("players.uuid", ondelete="CASCADE"), nullable=False),
        sa.Column("session_id", UUID),
        sa.Column("captured_at", TS, nullable=False),
        sa.Column("received_at", TS, nullable=False, server_default=sa.func.now()),
    )
    op.create_index("ix_placement_batches_player_uuid", "placement_batches", ["player_uuid"])
