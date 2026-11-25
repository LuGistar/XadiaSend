import uuid

from fastapi.testclient import TestClient

from app.database import get_session_factory
from scripts.tokens import set_enabled
from tests.conftest import Clock, TestPlayer


def _start(client: TestClient, player: TestPlayer, clock: Clock, headers: dict[str, str] | None = None):
    return client.post(
        "/api/v1/session/start",
        json=player.body(session_id=str(uuid.uuid4()), joined_at=clock.iso()),
        headers=player.headers if headers is None else headers,
    )


def test_player_registration_via_session_start(client: TestClient, alice: TestPlayer, clock: Clock) -> None:
    response = _start(client, alice, clock)
    assert response.status_code == 200, response.text
    assert response.json()["status"] == "active"

    players = client.get("/api/v1/players").json()
    assert players["total"] == 1
    assert players["items"][0]["uuid"] == str(alice.uuid)
    assert players["items"][0]["name"] == "Alice"
    assert players["items"][0]["online"] is True


def test_missing_token_is_rejected(client: TestClient, alice: TestPlayer, clock: Clock) -> None:
    response = _start(client, alice, clock, headers={})
    assert response.status_code == 401
    assert response.json()["error"]["code"] == "missing_token"


def test_invalid_token_is_rejected(client: TestClient, alice: TestPlayer, clock: Clock) -> None:
    response = _start(client, alice, clock, headers={"Authorization": "Bearer xs_not-a-real-token"})
    assert response.status_code == 401
    assert response.json()["error"]["code"] == "invalid_token"


def test_disabled_token_is_rejected(client: TestClient, alice: TestPlayer, clock: Clock) -> None:
    with get_session_factory()() as db:
        set_enabled(db, alice.token_id, False)
    response = _start(client, alice, clock)
    assert response.status_code == 401
    assert response.json()["error"]["code"] == "invalid_token"


def test_token_cannot_write_for_other_player(
    client: TestClient, alice: TestPlayer, bob: TestPlayer, clock: Clock
) -> None:
    response = client.post(
        "/api/v1/statistics/sync",
        json=bob.body(captured_at=clock.iso(), playtime_ticks=1, deaths=0, player_kills=0),
        headers=alice.headers,
    )
    assert response.status_code == 403
    assert response.json()["error"]["code"] == "player_mismatch"


def test_read_endpoints_are_public(client: TestClient) -> None:
    assert client.get("/api/v1/players").status_code == 200
    assert client.get("/api/v1/status").status_code == 200
    assert client.get("/api/v1/leaderboards").status_code == 200
    assert client.get("/health").json() == {"status": "ok", "database": "ok"}


def test_token_is_stored_hashed(alice: TestPlayer) -> None:
    from sqlalchemy import text

    with get_session_factory()() as db:
        stored = db.execute(text("SELECT token_hash, token_prefix FROM api_tokens")).one()
    assert alice.token not in stored.token_hash
    assert len(stored.token_hash) == 64
    assert alice.token.startswith(stored.token_prefix)
