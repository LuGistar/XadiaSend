"""Public read endpoints for the website, plus the health check."""

from typing import Annotated
from uuid import UUID

from fastapi import APIRouter, Query
from fastapi.responses import JSONResponse
from sqlalchemy import text

from app.api.deps import AppSettings, DbSession, Now
from app.schemas import (
    ErrorResponse,
    HealthResponse,
    KillPage,
    LeaderboardMetric,
    LeaderboardsResponse,
    Page,
    PlayerProfile,
    PlayerStatistics,
    PlayerSummary,
    SessionOut,
    StatusResponse,
)
from app.services import queries

router = APIRouter(prefix="/api/v1", tags=["read (website)"])

PageNumber = Annotated[int, Query(ge=1, description="Page number, starting at 1")]
PageSize = Annotated[int, Query(ge=1, le=100, description="Items per page")]
_NOT_FOUND: dict[int | str, dict[str, object]] = {404: {"model": ErrorResponse, "description": "Unknown player"}}


@router.get("/players", response_model=Page[PlayerSummary], summary="List tracked players")
def players(
    db: DbSession,
    now: Now,
    settings: AppSettings,
    page: PageNumber = 1,
    page_size: PageSize = 25,
    online: Annotated[bool | None, Query(description="Filter by online status")] = None,
):
    return queries.list_players(
        db, page=page, page_size=page_size, online=online, now=now, offline_after=settings.offline_after_seconds
    )


@router.get("/players/{uuid}", response_model=PlayerProfile, responses=_NOT_FOUND, summary="Player profile")
def player_profile(
    uuid: UUID,
    db: DbSession,
    now: Now,
    settings: AppSettings,
    top: Annotated[int, Query(ge=1, le=50, description="Entries per top list")] = 3,
):
    return queries.get_profile(db, uuid, top=top, now=now, offline_after=settings.offline_after_seconds)


@router.get(
    "/players/{uuid}/statistics",
    response_model=PlayerStatistics,
    responses=_NOT_FOUND,
    summary="All statistics of a player",
)
def player_statistics(uuid: UUID, db: DbSession):
    return queries.get_statistics(db, uuid)


@router.get("/players/{uuid}/kills", response_model=KillPage, responses=_NOT_FOUND, summary="Named PvP kills")
def player_kills(uuid: UUID, db: DbSession, page: PageNumber = 1, page_size: PageSize = 25):
    return queries.list_kills(db, uuid, page=page, page_size=page_size)


@router.get("/players/{uuid}/sessions", response_model=Page[SessionOut], responses=_NOT_FOUND, summary="Game sessions")
def player_sessions(
    uuid: UUID, db: DbSession, now: Now, settings: AppSettings, page: PageNumber = 1, page_size: PageSize = 25
):
    return queries.list_sessions(
        db, uuid, page=page, page_size=page_size, now=now, offline_after=settings.offline_after_seconds
    )


@router.get("/leaderboards", response_model=LeaderboardsResponse, summary="Leaderboards")
def leaderboards(
    db: DbSession,
    metric: Annotated[LeaderboardMetric | None, Query(description="Only this metric")] = None,
    limit: Annotated[int, Query(ge=1, le=100)] = 10,
):
    metrics = [metric] if metric else list(queries.LEADERBOARD_METRICS)
    return LeaderboardsResponse(limit=limit, leaderboards=[queries.leaderboard(db, m, limit) for m in metrics])


@router.get("/status", response_model=StatusResponse, summary="Players currently online with XadiaSend")
def status(db: DbSession, now: Now, settings: AppSettings):
    return queries.status(db, now=now, offline_after=settings.offline_after_seconds)


health_router = APIRouter(tags=["health"])


@health_router.get(
    "/health",
    response_model=HealthResponse,
    responses={503: {"model": HealthResponse, "description": "Database unavailable"}},
    summary="Liveness and database check",
)
def health(db: DbSession):
    try:
        db.execute(text("SELECT 1"))
    except Exception:  # noqa: BLE001 - any database failure means unhealthy
        return JSONResponse(status_code=503, content={"status": "error", "database": "unavailable"})
    return HealthResponse(status="ok", database="ok")
