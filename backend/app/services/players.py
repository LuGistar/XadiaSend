"""Player upsert helpers shared by the write services."""

import uuid
from datetime import datetime

from sqlalchemy import select
from sqlalchemy.dialects.postgresql import insert
from sqlalchemy.orm import Session

from app.models import Player


def upsert_player(db: Session, player_uuid: uuid.UUID, name: str, now: datetime) -> None:
    stmt = insert(Player).values(uuid=player_uuid, name=name, first_seen=now)
    stmt = stmt.on_conflict_do_update(
        index_elements=[Player.uuid],
        set_={"name": stmt.excluded.name, "updated_at": now},
        where=Player.name.is_distinct_from(stmt.excluded.name),
    )
    db.execute(stmt)


def lock_player(db: Session, player_uuid: uuid.UUID) -> Player:
    """Load the player row with a row lock; serialises concurrent writes of the same player."""
    player = db.scalar(
        select(Player).where(Player.uuid == player_uuid).with_for_update().execution_options(populate_existing=True)
    )
    if player is None:  # pragma: no cover - upsert_player is always called first
        raise RuntimeError(f"player {player_uuid} vanished")
    return player


def touch_last_seen(player: Player, seen_at: datetime) -> None:
    if player.last_seen is None or seen_at > player.last_seen:
        player.last_seen = seen_at
    if player.first_seen is None or seen_at < player.first_seen:
        player.first_seen = seen_at
