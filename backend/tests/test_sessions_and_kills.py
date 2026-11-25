import uuid
from concurrent.futures import ThreadPoolExecutor

from fastapi.testclient import TestClient

from tests.conftest import Clock, TestPlayer


def _post(client: TestClient, path: str, player: TestPlayer, **body: object):
    return client.post(f"/api/v1/{path}", json=player.body(**body), headers=player.headers)


def _online(client: TestClient, player: TestPlayer) -> bool:
    return client.get(f"/api/v1/players/{player.uuid}").json()["online"]


def test_session_start_heartbeat_end(client: TestClient, alice: TestPlayer, clock: Clock) -> None:
    session_id = str(uuid.uuid4())
    assert _post(client, "session/start", alice, session_id=session_id, joined_at=clock.iso()).status_code == 200
    assert _online(client, alice)

    clock.advance(15)
    heartbeat = _post(client, "session/heartbeat", alice, session_id=session_id, sent_at=clock.iso())
    assert heartbeat.status_code == 200
    assert heartbeat.json()["status"] == "active"

    status = client.get("/api/v1/status").json()
    assert status["online_count"] == 1
    assert status["online_players"][0]["session_id"] == session_id

    clock.advance(5)
    end = _post(client, "session/end", alice, session_id=session_id, left_at=clock.iso())
    assert end.json()["status"] == "ended"
    assert not _online(client, alice)

    sessions = client.get(f"/api/v1/players/{alice.uuid}/sessions").json()
    assert sessions["total"] == 1
    assert sessions["items"][0]["left_at"] is not None

    profile = client.get(f"/api/v1/players/{alice.uuid}").json()
    assert profile["last_seen"].startswith("2026-11-25T17:00:20")

    # Heartbeat after end never reopens the session.
    late = _post(client, "session/heartbeat", alice, session_id=session_id, sent_at=clock.iso())
    assert late.status_code == 409
    assert late.json()["error"]["code"] == "session_ended"
    assert not _online(client, alice)


def test_offline_after_45_seconds_without_heartbeat(client: TestClient, alice: TestPlayer, clock: Clock) -> None:
    session_id = str(uuid.uuid4())
    _post(client, "session/start", alice, session_id=session_id, joined_at=clock.iso())
    clock.advance(45)
    assert _online(client, alice)
    clock.advance(1)
    assert not _online(client, alice)
    assert client.get("/api/v1/status").json()["online_count"] == 0
    assert client.get("/api/v1/players", params={"online": "false"}).json()["total"] == 1

    _post(client, "session/heartbeat", alice, session_id=session_id, sent_at=clock.iso())
    assert _online(client, alice)


def test_late_end_of_old_session_does_not_end_new_session(client: TestClient, alice: TestPlayer, clock: Clock) -> None:
    old_session = str(uuid.uuid4())
    new_session = str(uuid.uuid4())
    _post(client, "session/start", alice, session_id=old_session, joined_at=clock.iso())
    old_left_at = clock.iso(10)
    clock.advance(20)
    _post(client, "session/start", alice, session_id=new_session, joined_at=clock.iso())

    clock.advance(5)
    late_end = _post(client, "session/end", alice, session_id=old_session, left_at=old_left_at)
    assert late_end.status_code == 200
    assert _online(client, alice)
    status = client.get("/api/v1/status").json()
    assert status["online_players"][0]["session_id"] == new_session

    # Late heartbeat of the old session is rejected as well.
    late_hb = _post(client, "session/heartbeat", alice, session_id=old_session, sent_at=clock.iso())
    assert late_hb.status_code == 409


def test_new_session_closes_older_open_session(client: TestClient, alice: TestPlayer, clock: Clock) -> None:
    first = str(uuid.uuid4())
    second = str(uuid.uuid4())
    _post(client, "session/start", alice, session_id=first, joined_at=clock.iso())
    clock.advance(30)
    _post(client, "session/start", alice, session_id=second, joined_at=clock.iso())
    sessions = {s["session_id"]: s for s in client.get(f"/api/v1/players/{alice.uuid}/sessions").json()["items"]}
    assert sessions[first]["left_at"] is not None
    assert sessions[second]["left_at"] is None
    assert sessions[second]["online"] is True

    # A delayed start of an even older session must not close the current one.
    clock.advance(1)
    ancient = str(uuid.uuid4())
    _post(client, "session/start", alice, session_id=ancient, joined_at=clock.iso(-3600))
    sessions = {s["session_id"]: s for s in client.get(f"/api/v1/players/{alice.uuid}/sessions").json()["items"]}
    assert sessions[second]["left_at"] is None
    assert sessions[ancient]["online"] is False
    assert sessions[ancient]["left_at"] is not None


def test_heartbeat_without_start_creates_session(client: TestClient, alice: TestPlayer, clock: Clock) -> None:
    session_id = str(uuid.uuid4())
    response = _post(client, "session/heartbeat", alice, session_id=session_id, sent_at=clock.iso())
    assert response.status_code == 200
    assert _online(client, alice)
    # The queued start arrives afterwards, is idempotent and corrects the join time.
    assert _post(client, "session/start", alice, session_id=session_id, joined_at=clock.iso(-5)).status_code == 200
    sessions = client.get(f"/api/v1/players/{alice.uuid}/sessions").json()
    assert sessions["total"] == 1
    assert sessions["items"][0]["joined_at"].startswith("2026-11-25T16:59:55")


def test_session_of_other_player_cannot_be_touched(
    client: TestClient, alice: TestPlayer, bob: TestPlayer, clock: Clock
) -> None:
    session_id = str(uuid.uuid4())
    _post(client, "session/start", alice, session_id=session_id, joined_at=clock.iso())
    response = _post(client, "session/end", bob, session_id=session_id, left_at=clock.iso())
    assert response.status_code == 403
    assert _online(client, alice)


def _kill(victim_name: str, victim_uuid: str | None, at: str, event_id: str | None = None) -> dict:
    return {
        "event_id": event_id or str(uuid.uuid4()),
        "victim_uuid": victim_uuid,
        "victim_name": victim_name,
        "killed_at": at,
        "death_message_key": "death.attack.player",
    }


def test_duplicate_kill_events_are_ignored(client: TestClient, alice: TestPlayer, clock: Clock) -> None:
    victim = str(uuid.uuid4())
    event = _kill("Player2", victim, clock.iso())
    first = _post(client, "events/kills", alice, events=[event])
    assert first.json() == {"accepted": 1, "duplicates": 0}
    second = _post(client, "events/kills", alice, events=[event, _kill("Player2", victim, clock.iso(-5))])
    assert second.json() == {"accepted": 1, "duplicates": 1}
    third = _post(client, "events/kills", alice, events=[event, event])
    assert third.json() == {"accepted": 0, "duplicates": 2}

    kills = client.get(f"/api/v1/players/{alice.uuid}/kills").json()
    assert kills["total"] == 2
    assert kills["tracked_player_kill_count"] == 2


def test_tracked_and_untracked_kill_counts(client: TestClient, alice: TestPlayer, clock: Clock) -> None:
    p2, p3 = str(uuid.uuid4()), str(uuid.uuid4())
    _post(
        client,
        "events/kills",
        alice,
        events=[
            _kill("Player2", p2, clock.iso(-30)),
            _kill("Player2", p2, clock.iso(-20)),
            _kill("Player3", p3, clock.iso(-10)),
            _kill("Renamed2", p2, clock.iso(-5)),
        ],
    )
    client.post(
        "/api/v1/statistics/sync",
        json=alice.body(captured_at=clock.iso(), playtime_ticks=0, deaths=0, player_kills=7),
        headers=alice.headers,
    )
    profile = client.get(f"/api/v1/players/{alice.uuid}").json()
    assert profile["player_kill_count"] == 7
    assert profile["tracked_player_kill_count"] == 4
    assert profile["untracked_player_kill_count"] == 3
    # Grouped by victim UUID, latest name wins.
    assert profile["tracked_player_kills"] == [
        {"name": "Renamed2", "uuid": p2, "count": 3},
        {"name": "Player3", "uuid": p3, "count": 1},
    ]


def test_invalid_kill_payloads(client: TestClient, alice: TestPlayer, clock: Clock) -> None:
    assert _post(client, "events/kills", alice, events=[]).status_code == 422
    bad = _kill("", None, clock.iso())
    assert _post(client, "events/kills", alice, events=[bad]).status_code == 422
    too_many = [_kill("P", None, clock.iso()) for _ in range(101)]
    assert _post(client, "events/kills", alice, events=too_many).status_code == 422


def test_concurrent_writes_of_multiple_players(
    client: TestClient, alice: TestPlayer, bob: TestPlayer, clock: Clock
) -> None:
    def work(player: TestPlayer, i: int) -> int:
        stats = {
            "captured_at": clock.iso(i - 20),
            "playtime_ticks": i,
            "deaths": 0,
            "player_kills": 0,
            "blocks_mined": {"minecraft:stone": i},
        }
        return client.post("/api/v1/statistics/sync", json=player.body(**stats), headers=player.headers).status_code

    clock.advance(60)
    with ThreadPoolExecutor(max_workers=8) as pool:
        codes = list(pool.map(lambda args: work(*args), [(p, i) for i in range(1, 11) for p in (alice, bob)]))
    assert set(codes) <= {200, 409}
    for player in (alice, bob):
        stats = client.get(f"/api/v1/players/{player.uuid}/statistics").json()
        # Whatever order the requests ran in, the newest snapshot (i=10) must win.
        assert stats["playtime_ticks"] == 10
        assert stats["blocks"][0]["mined"] == 10


def test_pagination(client: TestClient, alice: TestPlayer, clock: Clock) -> None:
    for _i in range(5):
        _post(client, "session/start", alice, session_id=str(uuid.uuid4()), joined_at=clock.iso())
        clock.advance(60)
    page = client.get(f"/api/v1/players/{alice.uuid}/sessions", params={"page": 2, "page_size": 2}).json()
    assert page["total"] == 5
    assert page["page"] == 2
    assert len(page["items"]) == 2
    assert client.get("/api/v1/players", params={"page_size": 0}).status_code == 422
