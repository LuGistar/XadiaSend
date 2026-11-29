# XadiaSend REST API

Base URL: `https://<your-host>` – all versioned endpoints use the prefix `/api/v1`.
Interactive documentation (OpenAPI/Swagger) is served by the backend at `/docs`,
the raw schema at `/openapi.json`.

All timestamps are ISO-8601 with timezone (UTC recommended, e.g. `2026-11-25T17:45:00Z`).
Naive timestamps without timezone are rejected with `422`.
All JSON field names are `snake_case`. UUIDs use the canonical hyphenated form.
Registry IDs (blocks, entities) must match `namespace:path`, e.g. `minecraft:stone`.

## Error format

Every error response has the same shape:

```json
{
  "error": {
    "code": "stale_snapshot",
    "message": "A newer statistics snapshot has already been stored.",
    "details": null
  }
}
```

| Status | `code` | Meaning |
|---|---|---|
| 401 | `missing_token` / `invalid_token` | No bearer token, unknown token or disabled token |
| 403 | `player_mismatch` | Token belongs to a different player UUID than `player_uuid` in the body |
| 404 | `not_found` | Unknown player |
| 409 | `stale_snapshot` | Statistics snapshot older than the stored one – client must drop it |
| 409 | `session_ended` | Heartbeat for a session that already ended – client must drop it |
| 422 | `validation_error` | Invalid request body or parameters (`details` contains the field errors) |
| 422 | `invalid_server_address` / `server_mismatch` | Upload has no valid Minecraft address or belongs to a different server |
| 500 | `internal_error` | Unexpected server error |

Client retry rule (implemented by the mod): `2xx` and `409` are final. Data is only dropped when the
response demonstrably comes from this backend (structured error body): `400`/`422` (invalid) and
`403 player_mismatch` (data of a player the token does not belong to). `401`, other `403` and `3xx`
(wrong `backendUrl`, e.g. HTTP→HTTPS redirect) keep the item and retry every 60 s. Everything else
(`404` from a proxy whose backend is down, `408`, `429`, `5xx`, network errors) is retried with
exponential backoff (5 s → 60 s).

## Authentication

Write endpoints require `Authorization: Bearer <token>`. A token is bound to exactly one player
UUID (the UUID the Minecraft client reports for the local player). Every write body contains
`player_uuid`; it must equal the token's UUID, otherwise `403 player_mismatch`.
Read endpoints are public.

When `MINECRAFT_SERVER_ADDRESS` is configured, upload bodies also require `server_address`
for the connection that produced the data. Public statistics use the configured address.
Address comparisons ignore host case, trailing dots and an explicit default port (25565).

Optionally the backend accepts one **shared token** (`SHARED_API_TOKEN`, disabled when empty). It is
sent the same way but may write for any `player_uuid`; players are created on first write. It is meant
for a closed group where the mod (with the token built in) is only handed out to trusted people.
Per-player tokens keep working alongside it.

### GET /api/v1/client/config

Requires a bearer token (per-player or shared). Lets the mod pick up server-side settings at startup.

```json
{
  "server_address": "play.example.com",
  "pause_menu_link": { "url": "https://stats.example.com/", "label": "Statistiken ansehen" }
}
```

`server_address` is the Minecraft server the mod should track (`host[:port]`, as entered in the server
list), or `null` if the backend has none configured (`MINECRAFT_SERVER_ADDRESS`).

`pause_menu_link` is a link the mod shows at the bottom of the pause menu (Esc) and opens in the browser
when clicked, or `null` if `PAUSE_MENU_LINK_URL` is empty. `url` is always `http`/`https`; `label` comes
from `PAUSE_MENU_LINK_LABEL` and falls back to the URL. Clients must treat a missing key as `null`
(older backends).

---

## Write endpoints

### POST /api/v1/session/start

```json
{
  "session_id": "7c4c1f0e-5f4c-4d6c-9a87-0f0d0a3b8c11",
  "player_uuid": "550e8400-e29b-41d4-a716-446655440000",
  "player_name": "LuLuksa",
  "joined_at": "2026-11-25T17:40:00Z"
}
```

Idempotent. Creates/updates the player and the session. Older sessions of the same player that
are still open are closed (their `left_at` is set to their last heartbeat), because a client can
only be in one session at a time.

Response `200`:
```json
{ "session_id": "7c4c…", "status": "active", "offline_after_seconds": 45 }
```

### POST /api/v1/session/heartbeat

```json
{
  "session_id": "7c4c1f0e-5f4c-4d6c-9a87-0f0d0a3b8c11",
  "player_uuid": "550e8400-e29b-41d4-a716-446655440000",
  "player_name": "LuLuksa",
  "sent_at": "2026-11-25T17:40:15Z"
}
```

Sets `last_heartbeat` of the session and `last_seen` of the player to the **server** time.
If the session is unknown (e.g. the start request is still queued on the client) it is created
with `joined_at = sent_at`. A heartbeat for an ended session returns `409 session_ended` and
never reopens it.

Response `200`: same shape as `session/start`.

### POST /api/v1/session/end

```json
{
  "session_id": "7c4c1f0e-5f4c-4d6c-9a87-0f0d0a3b8c11",
  "player_uuid": "550e8400-e29b-41d4-a716-446655440000",
  "player_name": "LuLuksa",
  "left_at": "2026-11-25T18:10:00Z"
}
```

Ends exactly this session. Idempotent – a repeated end does not change `left_at`. A delayed end
of an old session never affects a newer session.

Response `200`: `{ "session_id": "…", "status": "ended", "offline_after_seconds": 45 }`

### POST /api/v1/statistics/sync

Absolute values of the **complete** native statistics as received from the Minecraft server.

```json
{
  "player_uuid": "550e8400-e29b-41d4-a716-446655440000",
  "player_name": "LuLuksa",
  "session_id": "7c4c1f0e-5f4c-4d6c-9a87-0f0d0a3b8c11",
  "captured_at": "2026-11-25T17:41:00.123Z",
  "playtime_ticks": 3030000,
  "deaths": 12,
  "player_kills": 8,
  "distance_walked_cm": 1534200,
  "distance_total_cm": 4120500,
  "damage_dealt": 48210,
  "damage_taken": 23115,
  "blocks_mined": { "minecraft:stone": 12450, "minecraft:dirt": 870 },
  "blocks_placed_estimated": { "minecraft:oak_planks": 4200 },
  "mobs_killed": { "minecraft:zombie": 320 }
}
```

Semantics:

* `distance_walked_cm` = `minecraft:walk_one_cm` (walking only; sprinting, swimming, flying etc. are separate
  vanilla statistics and not included). `distance_total_cm` = sum of **all** native `minecraft:*_one_cm`
  statistics (walking, sprinting, sneaking, swimming, climbing, falling, flying, elytra, boats, minecarts,
  riding, …). `damage_dealt` / `damage_taken` = `minecraft:damage_dealt` /
  `minecraft:damage_taken` in the native unit **tenths of health points** (10 = 1 HP = half a heart).
  These fields are optional: if a client omits them (older mod versions), the stored values are kept.
* The snapshot **replaces** the stored native statistics of the player: values are stored as
  sent (no addition), blocks/mobs missing from the snapshot are set to `0`. This makes repeated
  transfers idempotent and represents legitimate resets.
* Snapshots whose `captured_at` is older than the stored `statistics_captured_at` are rejected
  with `409 stale_snapshot`. A snapshot with the same `captured_at` is re-applied (idempotent).
* Client timestamps in the future (`captured_at`, `killed_at`) are clamped to
  the server time; data is never rejected because of a fast client clock.
* `blocks_placed_estimated` comes from the native `minecraft:used` statistic of block items, mapped
  to the block the item places (see `limitations.md`).
* `minecraft:player` is a valid key in `mobs_killed` (Minecraft counts it); the read API excludes it
  from mob rankings because player kills are reported separately.

Response `200`:
```json
{ "applied": true, "statistics_captured_at": "2026-11-25T17:41:00.123Z" }
```

### POST /api/v1/events/kills

```json
{
  "player_uuid": "550e8400-e29b-41d4-a716-446655440000",
  "player_name": "LuLuksa",
  "events": [
    {
      "event_id": "0b6f6f5c-1d77-4b0a-a1a9-5b8f3e9c2e01",
      "session_id": "7c4c1f0e-5f4c-4d6c-9a87-0f0d0a3b8c11",
      "victim_uuid": "f81d4fae-7dec-11d0-a765-00a0c91e6bf6",
      "victim_name": "Player2",
      "killed_at": "2026-11-25T17:44:00Z",
      "death_message_key": "death.attack.player"
    }
  ]
}
```

1–100 events per request. Events whose `event_id` already exists are ignored.

Response `200`: `{ "accepted": 1, "duplicates": 0 }`

### POST /api/v1/events/placements (removed)

Confirmed placements are no longer tracked; placed blocks come only from the native statistics
(`blocks_placed_estimated`). The endpoint still exists (hidden from OpenAPI) so that old mod versions
can drain their queues: it requires a token, ignores the body and answers
`200 { "applied": false, "duplicate": true }`.

---

## Read endpoints

Pagination parameters (where supported): `page` (≥1, default 1), `page_size` (1–100, default 25).
Paginated responses contain `items`, `page`, `page_size`, `total`.

### GET /api/v1/players

Query: `page`, `page_size`, `online` (optional boolean filter).
Sorted by name (case-insensitive), then UUID.

```json
{
  "items": [
    {
      "uuid": "550e8400-e29b-41d4-a716-446655440000",
      "name": "LuLuksa",
      "online": true,
      "last_seen": "2026-11-25T17:45:00Z",
      "playtime_seconds": 151500,
      "deaths": 12,
      "player_kill_count": 8,
      "distance_walked_m": 15342,
      "distance_total_m": 41205,
      "damage_dealt": 4821,
      "damage_taken": 2311
    }
  ],
  "page": 1, "page_size": 25, "total": 1
}
```

### GET /api/v1/players/{uuid}

Query: `top` (1–50, default 3) – number of entries in every `top_*` list.

```json
{
  "uuid": "550e8400-e29b-41d4-a716-446655440000",
  "name": "LuLuksa",
  "online": true,
  "last_seen": "2026-11-25T17:45:00Z",
  "first_seen": "2026-11-20T10:00:00Z",
  "last_statistics_sync": "2026-11-25T17:45:01Z",
  "playtime_seconds": 151500,
  "deaths": 12,
  "player_kill_count": 8,
  "distance_walked_m": 15342,
  "distance_total_m": 41205,
  "damage_dealt": 4821,
  "damage_taken": 2311,
  "tracked_player_kill_count": 4,
  "untracked_player_kill_count": 4,
  "top_blocks_mined": [ { "block": "minecraft:stone", "count": 12450 } ],
  "top_blocks_placed": [ { "block": "minecraft:oak_planks", "count": 4200 } ],
  "top_blocks_placed_is_estimate": true,
  "top_mobs_killed": [ { "mob": "minecraft:zombie", "count": 320 } ],
  "tracked_player_kills": [ { "name": "Player2", "uuid": "f81d4fae-…", "count": 4 } ]
}
```

* `playtime_seconds = playtime_ticks / 20` (rounded down).
* `distance_walked_m = distance_walked_cm / 100`, `distance_total_m = distance_total_cm / 100` and `damage_dealt` / `damage_taken` in health points
  (native value / 10, as in the in-game statistics screen; 2 HP = 1 heart), all rounded down.
* `player_kill_count` is the native total. `tracked_player_kill_count` is the number of kills with a
  recognised victim name. `untracked_player_kill_count = max(0, player_kill_count − tracked)` –
  historical or unrecognised kills.
* `top_blocks_placed` is based on the native `minecraft:used` statistic (an estimate, see limitations).
* Sorting of every `top_*` list: count descending, then id ascending. Entries with count `0` are
  omitted. `top_mobs_killed` excludes `minecraft:player`.
* `online` is `true` if the player has a session without `left_at` whose last heartbeat is at most
  45 s old. Only players with the XadiaSend mod can be online.

### GET /api/v1/players/{uuid}/statistics

All stored statistics of one player (bounded by the size of the game registries, therefore not paginated).

```json
{
  "uuid": "…", "name": "LuLuksa",
  "statistics_captured_at": "…", "last_statistics_sync": "…",
  "playtime_ticks": 3030000, "playtime_seconds": 151500,
  "deaths": 12, "player_kill_count": 8,
  "distance_walked_cm": 1534200, "distance_walked_m": 15342,
  "distance_total_cm": 4120500, "distance_total_m": 41205, "damage_dealt": 4821, "damage_taken": 2311,
  "blocks": [ { "block": "minecraft:stone", "mined": 12450, "placed_estimated": 3 } ],
  "mobs":   [ { "mob": "minecraft:zombie", "count": 320 } ]
}
```

Rows where every counter is `0` are omitted. Lists are sorted by id.

### GET /api/v1/players/{uuid}/kills

Paginated named PvP events (newest first) plus a summary.

```json
{
  "items": [ { "event_id": "…", "victim_uuid": "…", "victim_name": "Player2",
               "killed_at": "…", "death_message_key": "death.attack.player" } ],
  "page": 1, "page_size": 25, "total": 4,
  "player_kill_count": 8, "tracked_player_kill_count": 4, "untracked_player_kill_count": 4
}
```

### GET /api/v1/players/{uuid}/sessions

Paginated sessions, newest first.

```json
{
  "items": [ { "session_id": "…", "joined_at": "…", "last_heartbeat": "…", "left_at": null, "online": true } ],
  "page": 1, "page_size": 25, "total": 1
}
```

### GET /api/v1/leaderboards

Query: `metric` (optional, one of `playtime`, `deaths`, `player_kills`, `blocks_mined`,
`blocks_placed`, `mob_kills`, `distance_walked`, `distance_total`, `damage_dealt`, `damage_taken`),
`limit` (1–100, default 10). Units: `distance_walked` / `distance_total` in `meters`, `damage_dealt` / `damage_taken` in `health_points`.
Without `metric` all metrics are returned. Ties are broken by player name, then UUID.
`blocks_placed` uses the estimated native values; `mob_kills` excludes `minecraft:player`.

```json
{
  "limit": 10,
  "leaderboards": [
    { "metric": "playtime", "unit": "seconds",
      "entries": [ { "rank": 1, "uuid": "…", "name": "LuLuksa", "value": 151500 } ] }
  ]
}
```

### GET /api/v1/status

```json
{
  "server_time": "2026-11-25T17:45:10Z",
  "offline_after_seconds": 45,
  "tracked_player_count": 5,
  "online_count": 1,
  "online_players": [ { "uuid": "…", "name": "LuLuksa", "session_id": "…",
                        "joined_at": "…", "last_heartbeat": "…" } ]
}
```

Only players running the XadiaSend mod are reported.

### GET /health

`200 {"status": "ok", "database": "ok"}` or `503 {"status": "error", "database": "unavailable"}`.
