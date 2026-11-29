"""Authenticated write endpoints used by the Fabric mod."""

from fastapi import APIRouter

from app.api.deps import AppSettings, CurrentToken, DbSession, Now
from app.errors import ApiError
from app.schemas import (
    ClientConfigResponse,
    ErrorResponse,
    KillEventsRequest,
    KillEventsResponse,
    MenuLink,
    PlacementBatchResponse,
    PlayerWrite,
    SessionEndRequest,
    SessionHeartbeatRequest,
    SessionResponse,
    SessionStartRequest,
    StatisticsSyncRequest,
    StatisticsSyncResponse,
)
from app.server_address import normalize_server_address
from app.services import sessions, statistics
from app.services.auth import ensure_same_player

_AUTH_ERRORS: dict[int | str, dict[str, object]] = {
    401: {"model": ErrorResponse, "description": "Missing, unknown or disabled token"},
    403: {"model": ErrorResponse, "description": "Token belongs to another player"},
    422: {"model": ErrorResponse, "description": "Invalid request"},
}

router = APIRouter(prefix="/api/v1", tags=["write (mod)"], responses=_AUTH_ERRORS)


def _validate_upload(body: PlayerWrite, token: CurrentToken, settings: AppSettings) -> None:
    ensure_same_player(token, body.player_uuid)
    if not settings.minecraft_server_address:
        return
    try:
        reported_address = normalize_server_address(body.server_address or "")
    except ValueError:
        raise ApiError(422, "invalid_server_address", "Report the Minecraft server address with this upload.") from None
    if reported_address != normalize_server_address(settings.minecraft_server_address):
        raise ApiError(422, "server_mismatch", "This upload belongs to a different Minecraft server.")


@router.get("/client/config", response_model=ClientConfigResponse, summary="Server-side settings for the mod")
def client_config(token: CurrentToken, db: DbSession, settings: AppSettings):
    # Authentication may have bumped last_used_at; persist it like the write endpoints do.
    db.commit()
    link = settings.pause_menu_link
    return ClientConfigResponse(
        server_address=settings.minecraft_server_address or None,
        pause_menu_link=MenuLink(url=link[0], label=link[1]) if link else None,
    )


@router.post("/session/start", response_model=SessionResponse, summary="Register a game session")
def session_start(body: SessionStartRequest, token: CurrentToken, db: DbSession, now: Now, settings: AppSettings):
    _validate_upload(body, token, settings)
    session = sessions.start_session(
        db,
        session_id=body.session_id,
        player_uuid=body.player_uuid,
        player_name=body.player_name,
        joined_at=body.joined_at,
        now=now,
        offline_after_seconds=settings.offline_after_seconds,
    )
    return SessionResponse(
        session_id=session.session_id,
        status="ended" if session.left_at else "active",
        offline_after_seconds=settings.offline_after_seconds,
    )


@router.post(
    "/session/heartbeat",
    response_model=SessionResponse,
    summary="Keep a session online",
    responses={409: {"model": ErrorResponse, "description": "Session already ended"}},
)
def session_heartbeat(
    body: SessionHeartbeatRequest, token: CurrentToken, db: DbSession, now: Now, settings: AppSettings
):
    _validate_upload(body, token, settings)
    session = sessions.heartbeat(
        db,
        session_id=body.session_id,
        player_uuid=body.player_uuid,
        player_name=body.player_name,
        sent_at=body.sent_at,
        now=now,
    )
    return SessionResponse(
        session_id=session.session_id,
        status="ended" if session.left_at else "active",
        offline_after_seconds=settings.offline_after_seconds,
    )


@router.post("/session/end", response_model=SessionResponse, summary="End a game session")
def session_end(body: SessionEndRequest, token: CurrentToken, db: DbSession, now: Now, settings: AppSettings):
    _validate_upload(body, token, settings)
    session = sessions.end_session(
        db,
        session_id=body.session_id,
        player_uuid=body.player_uuid,
        player_name=body.player_name,
        left_at=body.left_at,
        now=now,
    )
    return SessionResponse(
        session_id=session.session_id, status="ended", offline_after_seconds=settings.offline_after_seconds
    )


@router.post(
    "/statistics/sync",
    response_model=StatisticsSyncResponse,
    summary="Store a complete snapshot of absolute native statistics",
    responses={409: {"model": ErrorResponse, "description": "A newer snapshot is already stored"}},
)
def statistics_sync(body: StatisticsSyncRequest, token: CurrentToken, db: DbSession, now: Now, settings: AppSettings):
    _validate_upload(body, token, settings)
    captured_at = statistics.sync_statistics(db, body, now)
    return StatisticsSyncResponse(applied=True, statistics_captured_at=captured_at)


@router.post("/events/kills", response_model=KillEventsResponse, summary="Report named PvP kills")
def events_kills(body: KillEventsRequest, token: CurrentToken, db: DbSession, now: Now, settings: AppSettings):
    _validate_upload(body, token, settings)
    accepted, duplicates = statistics.record_kills(
        db, player_uuid=body.player_uuid, player_name=body.player_name, events=body.events, now=now
    )
    return KillEventsResponse(accepted=accepted, duplicates=duplicates)


@router.post(
    "/events/placements",
    response_model=PlacementBatchResponse,
    include_in_schema=False,
    deprecated=True,
)
def events_placements(token: CurrentToken, db: DbSession):
    """Removed feature. Old mod versions still send queued batches; accept and discard them so their queue drains."""
    db.commit()  # persist last_used_at of per-player tokens
    return PlacementBatchResponse(applied=False, duplicate=True)
