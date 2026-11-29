"""Pydantic request and response models (see docs/api.md)."""

from datetime import datetime
from typing import Annotated, Literal
from uuid import UUID

from pydantic import AfterValidator, AwareDatetime, BaseModel, ConfigDict, Field, StringConstraints

REGISTRY_ID_PATTERN = r"^[a-z0-9_.-]+:[a-z0-9_./-]+$"
MAX_REGISTRY_ENTRIES = 20_000
MAX_COUNTER = 2**63 - 1

RegistryId = Annotated[str, StringConstraints(pattern=REGISTRY_ID_PATTERN, max_length=255)]
PlayerName = Annotated[str, StringConstraints(min_length=1, max_length=64, strip_whitespace=True)]
Counter = Annotated[int, Field(ge=0, le=MAX_COUNTER)]


def _limit_entries(value: dict[str, int]) -> dict[str, int]:
    if len(value) > MAX_REGISTRY_ENTRIES:
        raise ValueError(f"at most {MAX_REGISTRY_ENTRIES} entries allowed")
    return value


CounterMap = Annotated[dict[RegistryId, Counter], AfterValidator(_limit_entries)]


class StrictModel(BaseModel):
    model_config = ConfigDict(extra="forbid")


# --------------------------------------------------------------------------- errors


class ErrorBody(BaseModel):
    code: str
    message: str
    details: object | None = None


class ErrorResponse(BaseModel):
    error: ErrorBody


# --------------------------------------------------------------------------- writes


class PlayerWrite(StrictModel):
    player_uuid: UUID
    player_name: PlayerName
    server_address: Annotated[str, StringConstraints(max_length=512)] | None = None


class SessionStartRequest(PlayerWrite):
    session_id: UUID
    joined_at: AwareDatetime


class SessionHeartbeatRequest(PlayerWrite):
    session_id: UUID
    sent_at: AwareDatetime


class SessionEndRequest(PlayerWrite):
    session_id: UUID
    left_at: AwareDatetime


class SessionResponse(BaseModel):
    session_id: UUID
    status: Literal["active", "ended"]
    offline_after_seconds: int


class StatisticsSyncRequest(PlayerWrite):
    session_id: UUID | None = None
    captured_at: AwareDatetime
    playtime_ticks: Counter
    deaths: Counter
    player_kills: Counter
    # Optional for older mod versions; omitted values keep the stored ones.
    distance_walked_cm: Counter | None = None
    distance_total_cm: Counter | None = Field(None, description="Sum of all minecraft:*_one_cm statistics")
    damage_dealt: Counter | None = Field(None, description="Tenths of health points (native unit)")
    damage_taken: Counter | None = Field(None, description="Tenths of health points (native unit)")
    blocks_mined: CounterMap = Field(default_factory=dict)
    blocks_placed_estimated: CounterMap = Field(default_factory=dict)
    mobs_killed: CounterMap = Field(default_factory=dict)


class StatisticsSyncResponse(BaseModel):
    applied: bool
    statistics_captured_at: datetime


class KillEventIn(StrictModel):
    event_id: UUID
    session_id: UUID | None = None
    victim_uuid: UUID | None = None
    victim_name: PlayerName
    killed_at: AwareDatetime
    death_message_key: Annotated[str, StringConstraints(max_length=128)] | None = None


class KillEventsRequest(PlayerWrite):
    events: list[KillEventIn] = Field(min_length=1, max_length=100)


class KillEventsResponse(BaseModel):
    accepted: int
    duplicates: int


class PlacementBatchResponse(BaseModel):
    """Answer of the removed placements endpoint (kept so old mod versions can drain their queues)."""

    applied: bool
    duplicate: bool


# --------------------------------------------------------------------------- reads


class Page[T](BaseModel):
    items: list[T]
    page: int
    page_size: int
    total: int


class PlayerSummary(BaseModel):
    uuid: UUID
    name: str
    online: bool
    last_seen: datetime | None
    playtime_seconds: int
    deaths: int
    player_kill_count: int
    distance_walked_m: int
    distance_total_m: int
    damage_dealt: int = Field(description="Health points (2 HP = 1 heart)")
    damage_taken: int = Field(description="Health points (2 HP = 1 heart)")


class BlockCount(BaseModel):
    block: str
    count: int


class MobCount(BaseModel):
    mob: str
    count: int


class VictimCount(BaseModel):
    name: str
    uuid: UUID | None
    count: int


class PlayerProfile(BaseModel):
    uuid: UUID
    name: str
    online: bool
    last_seen: datetime | None
    first_seen: datetime | None
    last_statistics_sync: datetime | None
    playtime_seconds: int
    deaths: int
    player_kill_count: int
    distance_walked_m: int
    distance_total_m: int
    damage_dealt: int = Field(description="Health points (2 HP = 1 heart)")
    damage_taken: int = Field(description="Health points (2 HP = 1 heart)")
    tracked_player_kill_count: int
    untracked_player_kill_count: int
    top_blocks_mined: list[BlockCount]
    top_blocks_placed: list[BlockCount]
    top_blocks_placed_is_estimate: bool = True
    top_mobs_killed: list[MobCount]
    tracked_player_kills: list[VictimCount]


class BlockStatisticOut(BaseModel):
    block: str
    mined: int
    placed_estimated: int


class PlayerStatistics(BaseModel):
    uuid: UUID
    name: str
    statistics_captured_at: datetime | None
    last_statistics_sync: datetime | None
    playtime_ticks: int
    playtime_seconds: int
    deaths: int
    player_kill_count: int
    distance_walked_cm: int
    distance_walked_m: int
    distance_total_cm: int
    distance_total_m: int
    damage_dealt: int = Field(description="Health points (2 HP = 1 heart)")
    damage_taken: int = Field(description="Health points (2 HP = 1 heart)")
    blocks: list[BlockStatisticOut]
    mobs: list[MobCount]


class KillEventOut(BaseModel):
    event_id: UUID
    victim_uuid: UUID | None
    victim_name: str
    killed_at: datetime
    death_message_key: str | None


class KillPage(Page[KillEventOut]):
    player_kill_count: int
    tracked_player_kill_count: int
    untracked_player_kill_count: int


class SessionOut(BaseModel):
    session_id: UUID
    joined_at: datetime
    last_heartbeat: datetime | None
    left_at: datetime | None
    online: bool


LeaderboardMetric = Literal[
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
]


class LeaderboardEntry(BaseModel):
    rank: int
    uuid: UUID
    name: str
    value: int


class Leaderboard(BaseModel):
    metric: LeaderboardMetric
    unit: str
    entries: list[LeaderboardEntry]


class LeaderboardsResponse(BaseModel):
    limit: int
    leaderboards: list[Leaderboard]


class OnlinePlayer(BaseModel):
    uuid: UUID
    name: str
    session_id: UUID
    joined_at: datetime
    last_heartbeat: datetime | None


class StatusResponse(BaseModel):
    server_time: datetime
    offline_after_seconds: int
    tracked_player_count: int
    online_count: int
    online_players: list[OnlinePlayer]


class MenuLink(BaseModel):
    url: str = Field(description="http(s) URL opened in the browser")
    label: str = Field(description="Text shown in the pause menu")


class ClientConfigResponse(BaseModel):
    server_address: str | None = Field(description="Minecraft server the mod tracks (host[:port]), or null")
    pause_menu_link: MenuLink | None = Field(description="Link shown at the bottom of the pause menu, or null")


class HealthResponse(BaseModel):
    status: Literal["ok", "error"]
    database: Literal["ok", "unavailable"]
