"""SQLAlchemy ORM models.

The schema is owned by Alembic (see ``migrations/``); the application never creates
or alters tables at startup.
"""

from datetime import datetime
from uuid import UUID as PyUUID

from sqlalchemy import (
    BigInteger,
    Boolean,
    CheckConstraint,
    DateTime,
    ForeignKey,
    Index,
    Integer,
    String,
    func,
)
from sqlalchemy.dialects.postgresql import UUID as PG_UUID
from sqlalchemy.orm import DeclarativeBase, Mapped, mapped_column

REGISTRY_ID_LENGTH = 255
PLAYER_NAME_LENGTH = 64


class Base(DeclarativeBase):
    pass


class Player(Base):
    __tablename__ = "players"

    uuid: Mapped[PyUUID] = mapped_column(PG_UUID(as_uuid=True), primary_key=True)
    name: Mapped[str] = mapped_column(String(PLAYER_NAME_LENGTH), nullable=False)
    playtime_ticks: Mapped[int] = mapped_column(BigInteger, nullable=False, server_default="0")
    deaths: Mapped[int] = mapped_column(BigInteger, nullable=False, server_default="0")
    player_kill_count: Mapped[int] = mapped_column(BigInteger, nullable=False, server_default="0")
    first_seen: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))
    last_seen: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))
    # Server time when the last snapshot was stored.
    last_statistics_sync: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))
    # Client capture time of the stored snapshot; used to reject stale snapshots.
    statistics_captured_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), nullable=False, server_default=func.now())
    updated_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), nullable=False, server_default=func.now(), onupdate=func.now()
    )

    __table_args__ = (
        CheckConstraint("playtime_ticks >= 0", name="ck_players_playtime_non_negative"),
        CheckConstraint("deaths >= 0", name="ck_players_deaths_non_negative"),
        CheckConstraint("player_kill_count >= 0", name="ck_players_kills_non_negative"),
        Index("ix_players_name_lower", func.lower(name)),
    )


class BlockStatistic(Base):
    __tablename__ = "block_statistics"

    player_uuid: Mapped[PyUUID] = mapped_column(
        PG_UUID(as_uuid=True), ForeignKey("players.uuid", ondelete="CASCADE"), primary_key=True
    )
    block_id: Mapped[str] = mapped_column(String(REGISTRY_ID_LENGTH), primary_key=True)
    # Native minecraft:mined statistic (exact, server-authoritative).
    mined_count: Mapped[int] = mapped_column(BigInteger, nullable=False, server_default="0")
    # Native minecraft:used statistic of the block item(s) placing this block (estimate).
    placed_count: Mapped[int] = mapped_column(BigInteger, nullable=False, server_default="0")
    # Placements observed by the mod and confirmed by the server (exact, only since installation).
    placed_confirmed_count: Mapped[int] = mapped_column(BigInteger, nullable=False, server_default="0")
    updated_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), nullable=False, server_default=func.now(), onupdate=func.now()
    )

    __table_args__ = (
        CheckConstraint("mined_count >= 0", name="ck_block_statistics_mined_non_negative"),
        CheckConstraint("placed_count >= 0", name="ck_block_statistics_placed_non_negative"),
        CheckConstraint("placed_confirmed_count >= 0", name="ck_block_statistics_confirmed_non_negative"),
    )


class MobStatistic(Base):
    __tablename__ = "mob_statistics"

    player_uuid: Mapped[PyUUID] = mapped_column(
        PG_UUID(as_uuid=True), ForeignKey("players.uuid", ondelete="CASCADE"), primary_key=True
    )
    entity_id: Mapped[str] = mapped_column(String(REGISTRY_ID_LENGTH), primary_key=True)
    kill_count: Mapped[int] = mapped_column(BigInteger, nullable=False, server_default="0")
    updated_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), nullable=False, server_default=func.now(), onupdate=func.now()
    )

    __table_args__ = (CheckConstraint("kill_count >= 0", name="ck_mob_statistics_kill_non_negative"),)


class PlayerKill(Base):
    __tablename__ = "player_kills"

    event_id: Mapped[PyUUID] = mapped_column(PG_UUID(as_uuid=True), primary_key=True)
    killer_uuid: Mapped[PyUUID] = mapped_column(
        PG_UUID(as_uuid=True), ForeignKey("players.uuid", ondelete="CASCADE"), nullable=False
    )
    # Victims are not required to be XadiaSend users, therefore no foreign key.
    victim_uuid: Mapped[PyUUID | None] = mapped_column(PG_UUID(as_uuid=True))
    victim_name: Mapped[str] = mapped_column(String(PLAYER_NAME_LENGTH), nullable=False)
    session_id: Mapped[PyUUID | None] = mapped_column(PG_UUID(as_uuid=True))
    death_message_key: Mapped[str | None] = mapped_column(String(128))
    killed_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), nullable=False)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), nullable=False, server_default=func.now())

    __table_args__ = (Index("ix_player_kills_killer_killed_at", "killer_uuid", "killed_at"),)


class PlayerSession(Base):
    __tablename__ = "player_sessions"

    session_id: Mapped[PyUUID] = mapped_column(PG_UUID(as_uuid=True), primary_key=True)
    player_uuid: Mapped[PyUUID] = mapped_column(
        PG_UUID(as_uuid=True), ForeignKey("players.uuid", ondelete="CASCADE"), nullable=False
    )
    joined_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), nullable=False)
    last_heartbeat: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))
    left_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))

    __table_args__ = (
        Index("ix_player_sessions_player_joined", "player_uuid", "joined_at"),
        Index(
            "ix_player_sessions_open_heartbeat",
            "last_heartbeat",
            postgresql_where=left_at.is_(None),
        ),
    )


class PlacementBatch(Base):
    """Deduplication record for applied confirmed-placement batches."""

    __tablename__ = "placement_batches"

    batch_id: Mapped[PyUUID] = mapped_column(PG_UUID(as_uuid=True), primary_key=True)
    player_uuid: Mapped[PyUUID] = mapped_column(
        PG_UUID(as_uuid=True), ForeignKey("players.uuid", ondelete="CASCADE"), nullable=False, index=True
    )
    session_id: Mapped[PyUUID | None] = mapped_column(PG_UUID(as_uuid=True))
    captured_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), nullable=False)
    received_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), nullable=False, server_default=func.now())


class ApiToken(Base):
    __tablename__ = "api_tokens"

    id: Mapped[int] = mapped_column(Integer, primary_key=True, autoincrement=True)
    player_uuid: Mapped[PyUUID] = mapped_column(
        PG_UUID(as_uuid=True), ForeignKey("players.uuid", ondelete="CASCADE"), nullable=False, index=True
    )
    # SHA-256 hex digest of the token; the plain token is never stored.
    token_hash: Mapped[str] = mapped_column(String(64), nullable=False, unique=True)
    # First characters of the token for identification in the CLI (not secret on its own).
    token_prefix: Mapped[str] = mapped_column(String(16), nullable=False)
    label: Mapped[str | None] = mapped_column(String(128))
    enabled: Mapped[bool] = mapped_column(Boolean, nullable=False, server_default="true")
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), nullable=False, server_default=func.now())
    last_used_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))


__all__ = [
    "ApiToken",
    "Base",
    "BlockStatistic",
    "MobStatistic",
    "PlacementBatch",
    "Player",
    "PlayerKill",
    "PlayerSession",
]
