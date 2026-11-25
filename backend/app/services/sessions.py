"""Session lifecycle and online status.

Rules:
* A session is identified by its ``session_id``; start/end/heartbeat only ever touch that session.
* A player is online if one of their sessions has no ``left_at`` and a heartbeat that is at most
  ``offline_after_seconds`` old (server time).
* Starting a session closes *older* open sessions of the same player (by ``joined_at``); a delayed
  message of an old session therefore can never end a newer one.
"""

import uuid
from datetime import datetime, timedelta

from sqlalchemy import ColumnElement, and_, func, select, update
from sqlalchemy.orm import Session

from app.errors import ApiError
from app.models import PlayerSession
from app.services.players import lock_player, touch_last_seen, upsert_player


def online_condition(now: datetime, offline_after_seconds: int) -> ColumnElement[bool]:
    return and_(
        PlayerSession.left_at.is_(None),
        PlayerSession.last_heartbeat.is_not(None),
        PlayerSession.last_heartbeat >= now - timedelta(seconds=offline_after_seconds),
    )


def is_session_online(session: PlayerSession, now: datetime, offline_after_seconds: int) -> bool:
    return (
        session.left_at is None
        and session.last_heartbeat is not None
        and session.last_heartbeat >= now - timedelta(seconds=offline_after_seconds)
    )


def _close_superseded_sessions(db: Session, player_uuid: uuid.UUID, current: PlayerSession) -> None:
    """Close open sessions that started before ``current``; close ``current`` if a newer one exists."""
    db.execute(
        update(PlayerSession)
        .where(
            PlayerSession.player_uuid == player_uuid,
            PlayerSession.session_id != current.session_id,
            PlayerSession.left_at.is_(None),
            PlayerSession.joined_at <= current.joined_at,
        )
        .values(left_at=func.coalesce(PlayerSession.last_heartbeat, PlayerSession.joined_at))
    )
    newer_exists = db.scalar(
        select(func.count())
        .select_from(PlayerSession)
        .where(
            PlayerSession.player_uuid == player_uuid,
            PlayerSession.session_id != current.session_id,
            PlayerSession.joined_at > current.joined_at,
        )
    )
    if newer_exists and current.left_at is None:
        current.left_at = current.last_heartbeat or current.joined_at


def _get_session(db: Session, session_id: uuid.UUID, player_uuid: uuid.UUID) -> PlayerSession | None:
    session = db.get(PlayerSession, session_id, with_for_update=True)
    if session is not None and session.player_uuid != player_uuid:
        raise ApiError(403, "player_mismatch", "The session belongs to another player")
    return session


def start_session(
    db: Session,
    *,
    session_id: uuid.UUID,
    player_uuid: uuid.UUID,
    player_name: str,
    joined_at: datetime,
    now: datetime,
    offline_after_seconds: int,
) -> PlayerSession:
    joined_at = min(joined_at, now)
    upsert_player(db, player_uuid, player_name, now)
    player = lock_player(db, player_uuid)
    session = _get_session(db, session_id, player_uuid)
    if session is None:
        session = PlayerSession(session_id=session_id, player_uuid=player_uuid, joined_at=joined_at)
        # A fresh start counts as the first heartbeat; a start replayed long after the fact does not.
        if now - joined_at <= timedelta(seconds=offline_after_seconds):
            session.last_heartbeat = now
            touch_last_seen(player, now)
        else:
            touch_last_seen(player, joined_at)
        db.add(session)
        db.flush()
    elif joined_at < session.joined_at:
        # The session was created by an earlier heartbeat; the real start time is earlier.
        session.joined_at = joined_at
    _close_superseded_sessions(db, player_uuid, session)
    db.commit()
    return session


def heartbeat(
    db: Session,
    *,
    session_id: uuid.UUID,
    player_uuid: uuid.UUID,
    player_name: str,
    sent_at: datetime,
    now: datetime,
) -> PlayerSession:
    upsert_player(db, player_uuid, player_name, now)
    player = lock_player(db, player_uuid)
    session = _get_session(db, session_id, player_uuid)
    if session is None:
        session = PlayerSession(session_id=session_id, player_uuid=player_uuid, joined_at=min(sent_at, now))
        db.add(session)
        db.flush()
    elif session.left_at is not None:
        db.rollback()
        raise ApiError(409, "session_ended", "The session has already ended")
    session.last_heartbeat = now
    touch_last_seen(player, now)
    _close_superseded_sessions(db, player_uuid, session)
    db.commit()
    return session


def end_session(
    db: Session,
    *,
    session_id: uuid.UUID,
    player_uuid: uuid.UUID,
    player_name: str,
    left_at: datetime,
    now: datetime,
) -> PlayerSession:
    left_at = min(left_at, now)
    upsert_player(db, player_uuid, player_name, now)
    player = lock_player(db, player_uuid)
    session = _get_session(db, session_id, player_uuid)
    if session is None:
        session = PlayerSession(session_id=session_id, player_uuid=player_uuid, joined_at=left_at, left_at=left_at)
        db.add(session)
    elif session.left_at is None:
        session.left_at = max(left_at, session.joined_at)
    touch_last_seen(player, session.left_at or left_at)
    db.commit()
    return session
