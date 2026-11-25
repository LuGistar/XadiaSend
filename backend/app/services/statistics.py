"""Native statistics snapshots, confirmed placements and PvP events."""

import uuid
from collections.abc import Iterable, Iterator, Sequence
from datetime import datetime, timedelta
from typing import TypeVar

from sqlalchemy import String, all_, bindparam, delete, update
from sqlalchemy.dialects.postgresql import ARRAY, insert
from sqlalchemy.orm import Session

from app.errors import ApiError
from app.models import BlockStatistic, MobStatistic, PlacementBatch, PlayerKill
from app.schemas import KillEventIn, StatisticsSyncRequest
from app.services.players import lock_player, upsert_player

# psycopg allows 65535 bind parameters per statement; stay well below.
INSERT_CHUNK = 2_000
# Deduplication records of placement batches are only needed while a client may still resend a batch.
# Older records are pruned, and batches captured before this window are ignored so they cannot be counted twice.
PLACEMENT_BATCH_RETENTION = timedelta(days=30)

T = TypeVar("T")


def _chunks[T](items: Sequence[T], size: int) -> Iterator[Sequence[T]]:
    for start in range(0, len(items), size):
        yield items[start : start + size]


def _not_in(column, keys: Iterable[str]):
    """``column <> ALL(:keys)`` - true for every row if ``keys`` is empty."""
    return column != all_(bindparam(None, list(keys), type_=ARRAY(String)))


def _clamp_future(moment: datetime, now: datetime) -> datetime:
    """Client clocks may run ahead; never store timestamps from the future (and never reject the data)."""
    return min(moment, now)


def sync_statistics(db: Session, request: StatisticsSyncRequest, now: datetime) -> datetime:
    """Store a complete snapshot of absolute native statistics (replacement semantics)."""
    captured_at = _clamp_future(request.captured_at, now)
    upsert_player(db, request.player_uuid, request.player_name, now)
    player = lock_player(db, request.player_uuid)

    if player.statistics_captured_at is not None and captured_at < player.statistics_captured_at:
        db.rollback()
        raise ApiError(
            409,
            "stale_snapshot",
            "A newer statistics snapshot has already been stored.",
            {"stored_captured_at": player.statistics_captured_at.isoformat()},
        )

    player.playtime_ticks = request.playtime_ticks
    player.deaths = request.deaths
    player.player_kill_count = request.player_kills
    player.statistics_captured_at = captured_at
    player.last_statistics_sync = now

    # Blocks: upsert native counters; confirmed placements are left untouched.
    block_ids = sorted(set(request.blocks_mined) | set(request.blocks_placed_estimated))
    rows = [
        {
            "player_uuid": request.player_uuid,
            "block_id": block_id,
            "mined_count": request.blocks_mined.get(block_id, 0),
            "placed_count": request.blocks_placed_estimated.get(block_id, 0),
        }
        for block_id in block_ids
    ]
    for chunk in _chunks(rows, INSERT_CHUNK):
        stmt = insert(BlockStatistic).values(list(chunk))
        stmt = stmt.on_conflict_do_update(
            index_elements=[BlockStatistic.player_uuid, BlockStatistic.block_id],
            set_={
                "mined_count": stmt.excluded.mined_count,
                "placed_count": stmt.excluded.placed_count,
                "updated_at": now,
            },
            where=(BlockStatistic.mined_count != stmt.excluded.mined_count)
            | (BlockStatistic.placed_count != stmt.excluded.placed_count),
        )
        db.execute(stmt)
    # Native counters missing from the complete snapshot are zero (e.g. after a statistics reset). Rows that
    # would be all zero are deleted instead of kept; rows with confirmed placements keep those.
    db.execute(
        delete(BlockStatistic).where(
            BlockStatistic.player_uuid == request.player_uuid,
            _not_in(BlockStatistic.block_id, block_ids),
            BlockStatistic.placed_confirmed_count == 0,
        )
    )
    db.execute(
        update(BlockStatistic)
        .where(
            BlockStatistic.player_uuid == request.player_uuid,
            _not_in(BlockStatistic.block_id, block_ids),
            (BlockStatistic.mined_count != 0) | (BlockStatistic.placed_count != 0),
        )
        .values(mined_count=0, placed_count=0, updated_at=now)
    )

    # Mobs: replace.
    mob_rows = [
        {"player_uuid": request.player_uuid, "entity_id": entity_id, "kill_count": count}
        for entity_id, count in sorted(request.mobs_killed.items())
    ]
    for chunk in _chunks(mob_rows, INSERT_CHUNK):
        stmt = insert(MobStatistic).values(list(chunk))
        stmt = stmt.on_conflict_do_update(
            index_elements=[MobStatistic.player_uuid, MobStatistic.entity_id],
            set_={"kill_count": stmt.excluded.kill_count, "updated_at": now},
            where=MobStatistic.kill_count != stmt.excluded.kill_count,
        )
        db.execute(stmt)
    db.execute(
        delete(MobStatistic).where(
            MobStatistic.player_uuid == request.player_uuid,
            _not_in(MobStatistic.entity_id, request.mobs_killed.keys()),
        )
    )

    db.commit()
    return captured_at


def apply_placement_batch(
    db: Session,
    *,
    player_uuid: uuid.UUID,
    player_name: str,
    batch_id: uuid.UUID,
    session_id: uuid.UUID | None,
    captured_at: datetime,
    placements: dict[str, int],
    now: datetime,
) -> bool:
    """Add confirmed placements exactly once per batch. Returns False for a duplicate or too old batch."""
    captured_at = _clamp_future(captured_at, now)
    cutoff = now - PLACEMENT_BATCH_RETENTION
    if captured_at < cutoff:
        # Its deduplication record may already be pruned: applying it could count it twice.
        return False
    upsert_player(db, player_uuid, player_name, now)
    lock_player(db, player_uuid)
    db.execute(
        delete(PlacementBatch).where(PlacementBatch.player_uuid == player_uuid, PlacementBatch.captured_at < cutoff)
    )
    inserted = db.scalar(
        insert(PlacementBatch)
        .values(batch_id=batch_id, player_uuid=player_uuid, session_id=session_id, captured_at=captured_at)
        .on_conflict_do_nothing(index_elements=[PlacementBatch.batch_id])
        .returning(PlacementBatch.batch_id)
    )
    if inserted is None:
        db.rollback()
        return False
    rows = [
        {"player_uuid": player_uuid, "block_id": block_id, "placed_confirmed_count": count}
        for block_id, count in sorted(placements.items())
    ]
    for chunk in _chunks(rows, INSERT_CHUNK):
        stmt = insert(BlockStatistic).values(list(chunk))
        stmt = stmt.on_conflict_do_update(
            index_elements=[BlockStatistic.player_uuid, BlockStatistic.block_id],
            set_={
                "placed_confirmed_count": BlockStatistic.placed_confirmed_count + stmt.excluded.placed_confirmed_count,
                "updated_at": now,
            },
        )
        db.execute(stmt)
    db.commit()
    return True


def record_kills(
    db: Session, *, player_uuid: uuid.UUID, player_name: str, events: list[KillEventIn], now: datetime
) -> tuple[int, int]:
    """Insert PvP events; already known event IDs are ignored. Returns (accepted, duplicates)."""
    upsert_player(db, player_uuid, player_name, now)
    unique_events = {event.event_id: event for event in events}
    stmt = (
        insert(PlayerKill)
        .values(
            [
                {
                    "event_id": event.event_id,
                    "killer_uuid": player_uuid,
                    "victim_uuid": event.victim_uuid,
                    "victim_name": event.victim_name,
                    "session_id": event.session_id,
                    "death_message_key": event.death_message_key,
                    "killed_at": _clamp_future(event.killed_at, now),
                }
                for event in unique_events.values()
            ]
        )
        .on_conflict_do_nothing(index_elements=[PlayerKill.event_id])
        .returning(PlayerKill.event_id)
    )
    accepted = len(db.scalars(stmt).all())
    db.commit()
    return accepted, len(events) - accepted
