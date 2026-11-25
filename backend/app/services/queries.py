"""Read-side queries for the public API."""

import uuid
from datetime import datetime

from sqlalchemy import Select, func, select, text
from sqlalchemy.orm import Session

from app.errors import not_found
from app.models import BlockStatistic, MobStatistic, Player, PlayerKill, PlayerSession
from app.schemas import (
    BlockCount,
    BlockStatisticOut,
    KillEventOut,
    KillPage,
    Leaderboard,
    LeaderboardEntry,
    LeaderboardMetric,
    MobCount,
    OnlinePlayer,
    Page,
    PlayerProfile,
    PlayerStatistics,
    PlayerSummary,
    SessionOut,
    StatusResponse,
    VictimCount,
)
from app.services.sessions import is_session_online, online_condition

PLAYER_ENTITY_ID = "minecraft:player"
TICKS_PER_SECOND = 20
CM_PER_METER = 100
DAMAGE_PER_HEALTH_POINT = 10  # native damage statistics are tenths of health points

LEADERBOARD_METRICS: tuple[LeaderboardMetric, ...] = (
    "playtime",
    "deaths",
    "player_kills",
    "blocks_mined",
    "blocks_placed",
    "mob_kills",
    "distance_walked",
    "distance_total",
    "damage_dealt",
    "damage_taken",
)
LEADERBOARD_UNITS: dict[LeaderboardMetric, str] = {
    "playtime": "seconds",
    "deaths": "count",
    "player_kills": "count",
    "blocks_mined": "count",
    "blocks_placed": "count_estimated",
    "mob_kills": "count",
    "distance_walked": "meters",
    "distance_total": "meters",
    "damage_dealt": "health_points",
    "damage_taken": "health_points",
}


def _ticks_to_seconds(ticks: int) -> int:
    return ticks // TICKS_PER_SECOND


def _movement_and_damage(player: Player) -> dict[str, int]:
    return {
        "distance_walked_m": player.distance_walked_cm // CM_PER_METER,
        "distance_total_m": player.distance_total_cm // CM_PER_METER,
        "damage_dealt": player.damage_dealt // DAMAGE_PER_HEALTH_POINT,
        "damage_taken": player.damage_taken // DAMAGE_PER_HEALTH_POINT,
    }


def _get_player(db: Session, player_uuid: uuid.UUID) -> Player:
    player = db.get(Player, player_uuid)
    if player is None:
        raise not_found("Player")
    return player


def _online_player_uuids(db: Session, now: datetime, offline_after: int) -> Select:
    return select(PlayerSession.player_uuid).where(online_condition(now, offline_after)).distinct()


def _is_online(db: Session, player_uuid: uuid.UUID, now: datetime, offline_after: int) -> bool:
    return bool(
        db.scalar(
            select(func.count())
            .select_from(PlayerSession)
            .where(PlayerSession.player_uuid == player_uuid, online_condition(now, offline_after))
        )
    )


def list_players(
    db: Session, *, page: int, page_size: int, online: bool | None, now: datetime, offline_after: int
) -> Page[PlayerSummary]:
    online_ids = _online_player_uuids(db, now, offline_after)
    base = select(Player)
    if online is True:
        base = base.where(Player.uuid.in_(online_ids))
    elif online is False:
        base = base.where(Player.uuid.not_in(online_ids))
    total = db.scalar(select(func.count()).select_from(base.subquery())) or 0
    players = db.scalars(
        base.order_by(func.lower(Player.name), Player.uuid).offset((page - 1) * page_size).limit(page_size)
    ).all()
    online_set = set(db.scalars(online_ids.where(PlayerSession.player_uuid.in_([p.uuid for p in players]))).all())
    items = [
        PlayerSummary(
            uuid=p.uuid,
            name=p.name,
            online=p.uuid in online_set,
            last_seen=p.last_seen,
            playtime_seconds=_ticks_to_seconds(p.playtime_ticks),
            deaths=p.deaths,
            player_kill_count=p.player_kill_count,
            **_movement_and_damage(p),
        )
        for p in players
    ]
    return Page[PlayerSummary](items=items, page=page, page_size=page_size, total=total)


def _top_blocks(db: Session, player_uuid: uuid.UUID, column, limit: int) -> list[BlockCount]:
    rows = db.execute(
        select(BlockStatistic.block_id, column)
        .where(BlockStatistic.player_uuid == player_uuid, column > 0)
        .order_by(column.desc(), BlockStatistic.block_id.asc())
        .limit(limit)
    ).all()
    return [BlockCount(block=block_id, count=count) for block_id, count in rows]


def _tracked_kill_count(db: Session, player_uuid: uuid.UUID) -> int:
    return db.scalar(select(func.count()).select_from(PlayerKill).where(PlayerKill.killer_uuid == player_uuid)) or 0


_VICTIMS_SQL = text(
    """
    SELECT victim_uuid,
           (array_agg(victim_name ORDER BY killed_at DESC, event_id))[1] AS victim_name,
           count(*) AS kills
    FROM player_kills
    WHERE killer_uuid = :killer
    GROUP BY victim_uuid, CASE WHEN victim_uuid IS NULL THEN lower(victim_name) END
    ORDER BY kills DESC, lower((array_agg(victim_name ORDER BY killed_at DESC, event_id))[1]) ASC,
             victim_uuid ASC NULLS LAST
    LIMIT :limit
    """
)


def get_profile(db: Session, player_uuid: uuid.UUID, *, top: int, now: datetime, offline_after: int) -> PlayerProfile:
    player = _get_player(db, player_uuid)
    tracked = _tracked_kill_count(db, player_uuid)
    mobs = db.execute(
        select(MobStatistic.entity_id, MobStatistic.kill_count)
        .where(
            MobStatistic.player_uuid == player_uuid,
            MobStatistic.kill_count > 0,
            MobStatistic.entity_id != PLAYER_ENTITY_ID,
        )
        .order_by(MobStatistic.kill_count.desc(), MobStatistic.entity_id.asc())
        .limit(top)
    ).all()
    victims = db.execute(_VICTIMS_SQL, {"killer": player_uuid, "limit": top}).all()
    return PlayerProfile(
        uuid=player.uuid,
        name=player.name,
        online=_is_online(db, player_uuid, now, offline_after),
        last_seen=player.last_seen,
        first_seen=player.first_seen,
        last_statistics_sync=player.last_statistics_sync,
        playtime_seconds=_ticks_to_seconds(player.playtime_ticks),
        deaths=player.deaths,
        player_kill_count=player.player_kill_count,
        **_movement_and_damage(player),
        tracked_player_kill_count=tracked,
        untracked_player_kill_count=max(0, player.player_kill_count - tracked),
        top_blocks_mined=_top_blocks(db, player_uuid, BlockStatistic.mined_count, top),
        top_blocks_placed=_top_blocks(db, player_uuid, BlockStatistic.placed_count, top),
        top_mobs_killed=[MobCount(mob=entity_id, count=count) for entity_id, count in mobs],
        tracked_player_kills=[VictimCount(uuid=v_uuid, name=name, count=count) for v_uuid, name, count in victims],
    )


def get_statistics(db: Session, player_uuid: uuid.UUID) -> PlayerStatistics:
    player = _get_player(db, player_uuid)
    blocks = db.scalars(
        select(BlockStatistic)
        .where(
            BlockStatistic.player_uuid == player_uuid,
            (BlockStatistic.mined_count > 0) | (BlockStatistic.placed_count > 0),
        )
        .order_by(BlockStatistic.block_id)
    ).all()
    mobs = db.scalars(
        select(MobStatistic)
        .where(MobStatistic.player_uuid == player_uuid, MobStatistic.kill_count > 0)
        .order_by(MobStatistic.entity_id)
    ).all()
    return PlayerStatistics(
        uuid=player.uuid,
        name=player.name,
        statistics_captured_at=player.statistics_captured_at,
        last_statistics_sync=player.last_statistics_sync,
        playtime_ticks=player.playtime_ticks,
        playtime_seconds=_ticks_to_seconds(player.playtime_ticks),
        deaths=player.deaths,
        player_kill_count=player.player_kill_count,
        distance_walked_cm=player.distance_walked_cm,
        distance_total_cm=player.distance_total_cm,
        **_movement_and_damage(player),
        blocks=[
            BlockStatisticOut(
                block=b.block_id,
                mined=b.mined_count,
                placed_estimated=b.placed_count,
            )
            for b in blocks
        ],
        mobs=[MobCount(mob=m.entity_id, count=m.kill_count) for m in mobs],
    )


def list_kills(db: Session, player_uuid: uuid.UUID, *, page: int, page_size: int) -> KillPage:
    player = _get_player(db, player_uuid)
    tracked = _tracked_kill_count(db, player_uuid)
    kills = db.scalars(
        select(PlayerKill)
        .where(PlayerKill.killer_uuid == player_uuid)
        .order_by(PlayerKill.killed_at.desc(), PlayerKill.event_id)
        .offset((page - 1) * page_size)
        .limit(page_size)
    ).all()
    return KillPage(
        items=[
            KillEventOut(
                event_id=k.event_id,
                victim_uuid=k.victim_uuid,
                victim_name=k.victim_name,
                killed_at=k.killed_at,
                death_message_key=k.death_message_key,
            )
            for k in kills
        ],
        page=page,
        page_size=page_size,
        total=tracked,
        player_kill_count=player.player_kill_count,
        tracked_player_kill_count=tracked,
        untracked_player_kill_count=max(0, player.player_kill_count - tracked),
    )


def list_sessions(
    db: Session, player_uuid: uuid.UUID, *, page: int, page_size: int, now: datetime, offline_after: int
) -> Page[SessionOut]:
    _get_player(db, player_uuid)
    total = (
        db.scalar(select(func.count()).select_from(PlayerSession).where(PlayerSession.player_uuid == player_uuid)) or 0
    )
    sessions = db.scalars(
        select(PlayerSession)
        .where(PlayerSession.player_uuid == player_uuid)
        .order_by(PlayerSession.joined_at.desc(), PlayerSession.session_id)
        .offset((page - 1) * page_size)
        .limit(page_size)
    ).all()
    return Page[SessionOut](
        items=[
            SessionOut(
                session_id=s.session_id,
                joined_at=s.joined_at,
                last_heartbeat=s.last_heartbeat,
                left_at=s.left_at,
                online=is_session_online(s, now, offline_after),
            )
            for s in sessions
        ],
        page=page,
        page_size=page_size,
        total=total,
    )


def _leaderboard_value_query(metric: LeaderboardMetric) -> Select:
    match metric:
        case "playtime":
            value = (Player.playtime_ticks // TICKS_PER_SECOND).label("value")
            return select(Player.uuid, Player.name, value)
        case "deaths":
            return select(Player.uuid, Player.name, Player.deaths.label("value"))
        case "player_kills":
            return select(Player.uuid, Player.name, Player.player_kill_count.label("value"))
        case "distance_walked":
            return select(Player.uuid, Player.name, (Player.distance_walked_cm // CM_PER_METER).label("value"))
        case "distance_total":
            return select(Player.uuid, Player.name, (Player.distance_total_cm // CM_PER_METER).label("value"))
        case "damage_dealt":
            return select(Player.uuid, Player.name, (Player.damage_dealt // DAMAGE_PER_HEALTH_POINT).label("value"))
        case "damage_taken":
            return select(Player.uuid, Player.name, (Player.damage_taken // DAMAGE_PER_HEALTH_POINT).label("value"))
        case "blocks_mined" | "blocks_placed":
            column = BlockStatistic.mined_count if metric == "blocks_mined" else BlockStatistic.placed_count
            return (
                select(Player.uuid, Player.name, func.sum(column).label("value"))
                .join(BlockStatistic, BlockStatistic.player_uuid == Player.uuid)
                .group_by(Player.uuid, Player.name)
            )
        case "mob_kills":
            return (
                select(Player.uuid, Player.name, func.sum(MobStatistic.kill_count).label("value"))
                .join(MobStatistic, MobStatistic.player_uuid == Player.uuid)
                .where(MobStatistic.entity_id != PLAYER_ENTITY_ID)
                .group_by(Player.uuid, Player.name)
            )
    raise ValueError(metric)  # pragma: no cover


def leaderboard(db: Session, metric: LeaderboardMetric, limit: int) -> Leaderboard:
    sub = _leaderboard_value_query(metric).subquery()
    ranked = (
        select(
            sub.c.uuid,
            sub.c.name,
            sub.c.value,
            func.rank().over(order_by=sub.c.value.desc()).label("rank"),
        )
        .where(sub.c.value > 0)
        .order_by(sub.c.value.desc(), func.lower(sub.c.name), sub.c.uuid)
        .limit(limit)
    )
    entries = [
        LeaderboardEntry(rank=row.rank, uuid=row.uuid, name=row.name, value=int(row.value))
        for row in db.execute(ranked).all()
    ]
    return Leaderboard(metric=metric, unit=LEADERBOARD_UNITS[metric], entries=entries)


def status(db: Session, *, now: datetime, offline_after: int) -> StatusResponse:
    rows = db.execute(
        select(
            Player.uuid, Player.name, PlayerSession.session_id, PlayerSession.joined_at, PlayerSession.last_heartbeat
        )
        .join(PlayerSession, PlayerSession.player_uuid == Player.uuid)
        .where(online_condition(now, offline_after))
        .order_by(func.lower(Player.name), Player.uuid, PlayerSession.joined_at.desc())
    ).all()
    seen: set[uuid.UUID] = set()
    online: list[OnlinePlayer] = []
    for row in rows:
        if row.uuid in seen:
            continue
        seen.add(row.uuid)
        online.append(
            OnlinePlayer(
                uuid=row.uuid,
                name=row.name,
                session_id=row.session_id,
                joined_at=row.joined_at,
                last_heartbeat=row.last_heartbeat,
            )
        )
    total = db.scalar(select(func.count()).select_from(Player)) or 0
    return StatusResponse(
        server_time=now,
        offline_after_seconds=offline_after,
        tracked_player_count=total,
        online_count=len(online),
        online_players=online,
    )
