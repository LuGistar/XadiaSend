"""Initial schema.

Revision ID: 0001
Revises:
Create Date: 2026-11-25
"""

from collections.abc import Sequence

import sqlalchemy as sa
from alembic import op
from sqlalchemy.dialects import postgresql

revision: str = "0001"
down_revision: str | None = None
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None

TS = sa.DateTime(timezone=True)
UUID = postgresql.UUID(as_uuid=True)


def upgrade() -> None:
    op.create_table(
        "players",
        sa.Column("uuid", UUID, primary_key=True),
        sa.Column("name", sa.String(64), nullable=False),
        sa.Column("playtime_ticks", sa.BigInteger(), nullable=False, server_default="0"),
        sa.Column("deaths", sa.BigInteger(), nullable=False, server_default="0"),
        sa.Column("player_kill_count", sa.BigInteger(), nullable=False, server_default="0"),
        sa.Column("first_seen", TS),
        sa.Column("last_seen", TS),
        sa.Column("last_statistics_sync", TS),
        sa.Column("statistics_captured_at", TS),
        sa.Column("created_at", TS, nullable=False, server_default=sa.func.now()),
        sa.Column("updated_at", TS, nullable=False, server_default=sa.func.now()),
        sa.CheckConstraint("playtime_ticks >= 0", name="ck_players_playtime_non_negative"),
        sa.CheckConstraint("deaths >= 0", name="ck_players_deaths_non_negative"),
        sa.CheckConstraint("player_kill_count >= 0", name="ck_players_kills_non_negative"),
    )
    op.create_index("ix_players_name_lower", "players", [sa.text("lower(name)")])

    op.create_table(
        "block_statistics",
        sa.Column("player_uuid", UUID, sa.ForeignKey("players.uuid", ondelete="CASCADE"), primary_key=True),
        sa.Column("block_id", sa.String(255), primary_key=True),
        sa.Column("mined_count", sa.BigInteger(), nullable=False, server_default="0"),
        sa.Column("placed_count", sa.BigInteger(), nullable=False, server_default="0"),
        sa.Column("placed_confirmed_count", sa.BigInteger(), nullable=False, server_default="0"),
        sa.Column("updated_at", TS, nullable=False, server_default=sa.func.now()),
        sa.CheckConstraint("mined_count >= 0", name="ck_block_statistics_mined_non_negative"),
        sa.CheckConstraint("placed_count >= 0", name="ck_block_statistics_placed_non_negative"),
        sa.CheckConstraint("placed_confirmed_count >= 0", name="ck_block_statistics_confirmed_non_negative"),
    )

    op.create_table(
        "mob_statistics",
        sa.Column("player_uuid", UUID, sa.ForeignKey("players.uuid", ondelete="CASCADE"), primary_key=True),
        sa.Column("entity_id", sa.String(255), primary_key=True),
        sa.Column("kill_count", sa.BigInteger(), nullable=False, server_default="0"),
        sa.Column("updated_at", TS, nullable=False, server_default=sa.func.now()),
        sa.CheckConstraint("kill_count >= 0", name="ck_mob_statistics_kill_non_negative"),
    )

    op.create_table(
        "player_kills",
        sa.Column("event_id", UUID, primary_key=True),
        sa.Column("killer_uuid", UUID, sa.ForeignKey("players.uuid", ondelete="CASCADE"), nullable=False),
        sa.Column("victim_uuid", UUID),
        sa.Column("victim_name", sa.String(64), nullable=False),
        sa.Column("session_id", UUID),
        sa.Column("death_message_key", sa.String(128)),
        sa.Column("killed_at", TS, nullable=False),
        sa.Column("created_at", TS, nullable=False, server_default=sa.func.now()),
    )
    op.create_index("ix_player_kills_killer_killed_at", "player_kills", ["killer_uuid", "killed_at"])

    op.create_table(
        "player_sessions",
        sa.Column("session_id", UUID, primary_key=True),
        sa.Column("player_uuid", UUID, sa.ForeignKey("players.uuid", ondelete="CASCADE"), nullable=False),
        sa.Column("joined_at", TS, nullable=False),
        sa.Column("last_heartbeat", TS),
        sa.Column("left_at", TS),
    )
    op.create_index("ix_player_sessions_player_joined", "player_sessions", ["player_uuid", "joined_at"])
    op.create_index(
        "ix_player_sessions_open_heartbeat",
        "player_sessions",
        ["last_heartbeat"],
        postgresql_where=sa.text("left_at IS NULL"),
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

    op.create_table(
        "api_tokens",
        sa.Column("id", sa.Integer(), primary_key=True, autoincrement=True),
        sa.Column("player_uuid", UUID, sa.ForeignKey("players.uuid", ondelete="CASCADE"), nullable=False),
        sa.Column("token_hash", sa.String(64), nullable=False, unique=True),
        sa.Column("token_prefix", sa.String(16), nullable=False),
        sa.Column("label", sa.String(128)),
        sa.Column("enabled", sa.Boolean(), nullable=False, server_default=sa.true()),
        sa.Column("created_at", TS, nullable=False, server_default=sa.func.now()),
        sa.Column("last_used_at", TS),
    )
    op.create_index("ix_api_tokens_player_uuid", "api_tokens", ["player_uuid"])


def downgrade() -> None:
    for table in (
        "api_tokens",
        "placement_batches",
        "player_sessions",
        "player_kills",
        "mob_statistics",
        "block_statistics",
        "players",
    ):
        op.drop_table(table)
