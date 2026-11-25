import uuid

from fastapi.testclient import TestClient
from sqlalchemy import select

from app.database import get_session_factory
from app.models import BlockStatistic
from tests.conftest import Clock, TestPlayer


def _sync(client: TestClient, player: TestPlayer, captured_at: str, **stats: object):
    payload = {
        "captured_at": captured_at,
        "playtime_ticks": 0,
        "deaths": 0,
        "player_kills": 0,
        "blocks_mined": {},
        "blocks_placed_estimated": {},
        "mobs_killed": {},
        **stats,
    }
    return client.post("/api/v1/statistics/sync", json=player.body(**payload), headers=player.headers)


def _stats(client: TestClient, player: TestPlayer) -> dict:
    response = client.get(f"/api/v1/players/{player.uuid}/statistics")
    assert response.status_code == 200, response.text
    return response.json()


def test_sync_stores_absolute_values(client: TestClient, alice: TestPlayer, clock: Clock) -> None:
    response = _sync(
        client,
        alice,
        clock.iso(),
        playtime_ticks=3_030_000,
        deaths=12,
        player_kills=8,
        blocks_mined={"minecraft:stone": 500, "minecraft:dirt": 20},
        blocks_placed_estimated={"minecraft:oak_planks": 42},
        mobs_killed={"minecraft:zombie": 7},
    )
    assert response.status_code == 200, response.text
    assert response.json()["applied"] is True

    stats = _stats(client, alice)
    assert stats["playtime_ticks"] == 3_030_000
    assert stats["playtime_seconds"] == 151_500
    assert stats["deaths"] == 12
    assert stats["player_kill_count"] == 8
    blocks = {b["block"]: b for b in stats["blocks"]}
    assert blocks["minecraft:stone"]["mined"] == 500
    assert blocks["minecraft:oak_planks"]["placed_estimated"] == 42
    assert stats["mobs"] == [{"mob": "minecraft:zombie", "count": 7}]


def test_repeated_identical_sync_does_not_add(client: TestClient, alice: TestPlayer, clock: Clock) -> None:
    captured = clock.iso()
    for _ in range(3):
        assert _sync(client, alice, captured, blocks_mined={"minecraft:stone": 500}).status_code == 200
    clock.advance(60)
    assert _sync(client, alice, clock.iso(), blocks_mined={"minecraft:stone": 500}).status_code == 200
    blocks = {b["block"]: b for b in _stats(client, alice)["blocks"]}
    assert blocks["minecraft:stone"]["mined"] == 500


def test_stale_snapshot_is_rejected(client: TestClient, alice: TestPlayer, clock: Clock) -> None:
    older = clock.iso()
    newer = clock.iso(60)
    clock.advance(120)
    assert _sync(client, alice, newer, deaths=5, blocks_mined={"minecraft:stone": 600}).status_code == 200

    response = _sync(client, alice, older, deaths=3, blocks_mined={"minecraft:stone": 400})
    assert response.status_code == 409
    assert response.json()["error"]["code"] == "stale_snapshot"

    stats = _stats(client, alice)
    assert stats["deaths"] == 5
    assert stats["blocks"][0]["mined"] == 600


def test_legitimate_reset_is_stored(client: TestClient, alice: TestPlayer, clock: Clock) -> None:
    _sync(
        client,
        alice,
        clock.iso(),
        deaths=9,
        playtime_ticks=10_000,
        blocks_mined={"minecraft:stone": 500, "minecraft:dirt": 5},
        mobs_killed={"minecraft:zombie": 3, "minecraft:skeleton": 1},
    )
    clock.advance(60)
    response = _sync(
        client,
        alice,
        clock.iso(),
        deaths=0,
        playtime_ticks=40,
        blocks_mined={"minecraft:dirt": 1},
        mobs_killed={},
    )
    assert response.status_code == 200
    stats = _stats(client, alice)
    assert stats["deaths"] == 0
    assert stats["playtime_ticks"] == 40
    assert stats["blocks"] == [{"block": "minecraft:dirt", "mined": 1, "placed_estimated": 0}]
    assert stats["mobs"] == []


def test_removed_placements_endpoint_accepts_and_discards(client: TestClient, alice: TestPlayer, clock: Clock) -> None:
    """Old mod versions still send queued placement batches; they must get 200 so their queue drains."""
    body = alice.body(batch_id=str(uuid.uuid4()), captured_at=clock.iso(), placements={"minecraft:torch": 3})
    response = client.post("/api/v1/events/placements", json=body, headers=alice.headers)
    assert response.json() == {"applied": False, "duplicate": True}
    assert client.post("/api/v1/events/placements", json=body).status_code == 401
    assert _stats(client, alice)["blocks"] == []


def test_top_three_sorted_with_tiebreak(client: TestClient, alice: TestPlayer, clock: Clock) -> None:
    _sync(
        client,
        alice,
        clock.iso(),
        player_kills=0,
        blocks_mined={
            "minecraft:stone": 100,
            "minecraft:dirt": 300,
            "minecraft:andesite": 100,
            "minecraft:granite": 100,
            "minecraft:diorite": 5,
            "minecraft:gravel": 0,
        },
        blocks_placed_estimated={"minecraft:oak_planks": 7, "minecraft:torch": 9},
        mobs_killed={"minecraft:zombie": 4, "minecraft:player": 99, "minecraft:creeper": 4, "minecraft:bat": 1},
    )
    profile = client.get(f"/api/v1/players/{alice.uuid}").json()
    assert profile["top_blocks_mined"] == [
        {"block": "minecraft:dirt", "count": 300},
        {"block": "minecraft:andesite", "count": 100},
        {"block": "minecraft:granite", "count": 100},
    ]
    assert profile["top_blocks_placed"] == [
        {"block": "minecraft:torch", "count": 9},
        {"block": "minecraft:oak_planks", "count": 7},
    ]
    assert profile["top_blocks_placed_is_estimate"] is True
    # minecraft:player is excluded from mob rankings.
    assert profile["top_mobs_killed"] == [
        {"mob": "minecraft:creeper", "count": 4},
        {"mob": "minecraft:zombie", "count": 4},
        {"mob": "minecraft:bat", "count": 1},
    ]
    larger = client.get(f"/api/v1/players/{alice.uuid}", params={"top": 5}).json()
    assert len(larger["top_blocks_mined"]) == 5


def test_invalid_statistics_payloads(client: TestClient, alice: TestPlayer, clock: Clock) -> None:
    bad_payloads = [
        {"blocks_mined": {"Stone": 1}},  # not a registry id
        {"blocks_mined": {"minecraft:stone": -1}},  # negative
        {"deaths": "many"},
        {"captured_at": "2026-11-25T17:00:00"},  # naive timestamp
        {"unexpected": 1},
    ]
    for extra in bad_payloads:
        stats = {"captured_at": clock.iso(), **extra}
        captured_at = stats.pop("captured_at")
        response = _sync(client, alice, captured_at, **stats)
        assert response.status_code == 422, extra
        assert response.json()["error"]["code"] == "validation_error"
    # A client clock running ahead is clamped to server time instead of losing data.
    future = _sync(client, alice, clock.iso(3600), deaths=4)
    assert future.status_code == 200
    assert future.json()["statistics_captured_at"].startswith("2026-11-25T17:00:00")
    assert _stats(client, alice)["deaths"] == 4


def test_unknown_player_returns_404(client: TestClient) -> None:
    response = client.get(f"/api/v1/players/{uuid.uuid4()}")
    assert response.status_code == 404
    assert response.json()["error"]["code"] == "not_found"
    assert client.get("/api/v1/players/not-a-uuid").status_code == 422


def test_multiple_players_are_isolated(client: TestClient, alice: TestPlayer, bob: TestPlayer, clock: Clock) -> None:
    _sync(client, alice, clock.iso(), deaths=1, playtime_ticks=2000, blocks_mined={"minecraft:stone": 10})
    _sync(client, bob, clock.iso(), deaths=2, playtime_ticks=4000, blocks_mined={"minecraft:stone": 30})
    clock.advance(10)
    _sync(client, alice, clock.iso(), deaths=1, playtime_ticks=2200, blocks_mined={})

    assert _stats(client, bob)["blocks"][0]["mined"] == 30
    assert _stats(client, alice)["blocks"] == []

    boards = client.get("/api/v1/leaderboards", params={"metric": "playtime"}).json()
    entries = boards["leaderboards"][0]["entries"]
    assert [(e["name"], e["value"], e["rank"]) for e in entries] == [("Bob", 200, 1), ("Alice", 110, 2)]
    all_boards = client.get("/api/v1/leaderboards").json()["leaderboards"]
    assert {b["metric"] for b in all_boards} == {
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
    }


def test_snapshot_deletes_rows_that_drop_to_zero(client: TestClient, alice: TestPlayer, clock: Clock) -> None:
    _sync(client, alice, clock.iso(), blocks_mined={"minecraft:stone": 5, "minecraft:dirt": 2})
    clock.advance(60)
    _sync(client, alice, clock.iso(), blocks_mined={"minecraft:dirt": 3})
    with get_session_factory()() as db:
        ids = db.scalars(select(BlockStatistic.block_id).where(BlockStatistic.player_uuid == alice.uuid)).all()
    assert ids == ["minecraft:dirt"]


def test_distance_and_damage(client: TestClient, alice: TestPlayer, bob: TestPlayer, clock: Clock) -> None:
    _sync(
        client,
        alice,
        clock.iso(),
        distance_walked_cm=1_534_299,
        distance_total_cm=4_120_550,
        damage_dealt=48_219,
        damage_taken=23_115,
    )
    _sync(client, bob, clock.iso(), distance_walked_cm=99, damage_dealt=5, damage_taken=0)

    stats = _stats(client, alice)
    assert (stats["distance_walked_cm"], stats["distance_walked_m"]) == (1_534_299, 15_342)
    assert (stats["distance_total_cm"], stats["distance_total_m"]) == (4_120_550, 41_205)
    assert (stats["damage_dealt"], stats["damage_taken"]) == (4_821, 2_311)
    profile = client.get(f"/api/v1/players/{alice.uuid}").json()
    assert (profile["distance_walked_m"], profile["damage_dealt"], profile["damage_taken"]) == (15_342, 4_821, 2_311)
    summary = next(p for p in client.get("/api/v1/players").json()["items"] if p["name"] == "Alice")
    assert (summary["distance_walked_m"], summary["distance_total_m"]) == (15_342, 41_205)

    boards = {b["metric"]: b for b in client.get("/api/v1/leaderboards").json()["leaderboards"]}
    assert boards["distance_walked"]["unit"] == "meters"
    assert [e["value"] for e in boards["distance_walked"]["entries"]] == [15_342]  # bob's 0 m is omitted
    assert boards["distance_total"]["unit"] == "meters"
    assert [e["value"] for e in boards["distance_total"]["entries"]] == [41_205]
    assert boards["damage_dealt"]["unit"] == "health_points"
    assert [e["name"] for e in boards["damage_taken"]["entries"]] == ["Alice"]

    # Older mod versions omit the fields: stored values are kept, not reset to 0.
    clock.advance(60)
    _sync(client, alice, clock.iso(), playtime_ticks=40)
    assert _stats(client, alice)["damage_dealt"] == 4_821
    assert _stats(client, alice)["distance_total_cm"] == 4_120_550
