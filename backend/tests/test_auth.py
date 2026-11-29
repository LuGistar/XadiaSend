import uuid
from collections.abc import Iterator

import pytest
from fastapi.testclient import TestClient
from pydantic import ValidationError

from app.config import Settings, get_settings
from app.database import get_session_factory
from app.main import app
from scripts.tokens import set_enabled
from tests.conftest import Clock, TestPlayer


def _start(
    client: TestClient,
    player: TestPlayer,
    clock: Clock,
    headers: dict[str, str] | None = None,
    **extra: object,
):
    return client.post(
        "/api/v1/session/start",
        json=player.body(session_id=str(uuid.uuid4()), joined_at=clock.iso(), **extra),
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


SHARED = "shared-friends-token-0123456789abcdef"


@pytest.fixture
def shared_settings() -> Iterator[Settings]:
    settings = get_settings().model_copy(
        update={
            "shared_api_token": SHARED,
            "minecraft_server_address": "play.example.com:25566",
            "pause_menu_link_url": "https://stats.example.com/",
            "pause_menu_link_label": "Statistiken ansehen",
        }
    )
    app.dependency_overrides[get_settings] = lambda: settings
    yield settings
    app.dependency_overrides.pop(get_settings, None)


@pytest.fixture
def plain_settings() -> Iterator[Settings]:
    """Settings without shared token and server address, independent of the developer's environment."""
    settings = get_settings().model_copy(
        update={
            "shared_api_token": "",
            "minecraft_server_address": "",
            "pause_menu_link_url": "",
            "pause_menu_link_label": "",
        }
    )
    app.dependency_overrides[get_settings] = lambda: settings
    yield settings
    app.dependency_overrides.pop(get_settings, None)


def _anonymous(name: str) -> TestPlayer:
    """A player without a database row or own token."""
    return TestPlayer(uuid.uuid4(), name, SHARED, -1)


def test_shared_token_writes_for_any_player(client: TestClient, clock: Clock, shared_settings: Settings) -> None:
    carol, dave = _anonymous("Carol"), _anonymous("Dave")
    for player in (carol, dave):
        assert _start(client, player, clock, server_address="PLAY.EXAMPLE.COM.:25566").status_code == 200
        response = client.post(
            "/api/v1/statistics/sync",
            json=player.body(
                captured_at=clock.iso(),
                playtime_ticks=20,
                deaths=0,
                player_kills=0,
                server_address="play.example.com:25566",
            ),
            headers=player.headers,
        )
        assert response.status_code == 200, response.text
    names = {item["name"] for item in client.get("/api/v1/players").json()["items"]}
    assert names == {"Carol", "Dave"}


def test_per_player_token_still_bound_with_shared_token_enabled(
    client: TestClient, alice: TestPlayer, bob: TestPlayer, clock: Clock, shared_settings: Settings
) -> None:
    assert _start(client, alice, clock, server_address="play.example.com:25566").status_code == 200
    response = _start(client, bob, clock, headers=alice.headers)
    assert response.status_code == 403
    assert response.json()["error"]["code"] == "player_mismatch"


def test_configured_server_rejects_unassigned_and_other_server_uploads(
    client: TestClient, clock: Clock, shared_settings: Settings
) -> None:
    player = _anonymous("Carol")
    missing = _start(client, player, clock)
    assert missing.status_code == 422
    assert missing.json()["error"]["code"] == "invalid_server_address"
    wrong_server = _start(client, player, clock, server_address="play.example.com")
    assert wrong_server.status_code == 422
    assert wrong_server.json()["error"]["code"] == "server_mismatch"
    assert client.get("/api/v1/players").json()["total"] == 0


def test_shared_token_disabled_when_unset(client: TestClient, clock: Clock, plain_settings: Settings) -> None:
    response = _start(client, _anonymous("Carol"), clock)
    assert response.status_code == 401
    assert response.json()["error"]["code"] == "invalid_token"


def test_client_config_returns_server_address(client: TestClient, shared_settings: Settings) -> None:
    response = client.get("/api/v1/client/config", headers={"Authorization": f"Bearer {SHARED}"})
    assert response.status_code == 200, response.text
    assert response.json() == {
        "server_address": "play.example.com:25566",
        "pause_menu_link": {"url": "https://stats.example.com/", "label": "Statistiken ansehen"},
    }


def test_client_config_without_address_and_auth(
    client: TestClient, alice: TestPlayer, plain_settings: Settings
) -> None:
    response = client.get("/api/v1/client/config", headers=alice.headers)
    assert response.status_code == 200
    assert response.json() == {"server_address": None, "pause_menu_link": None}
    assert client.get("/api/v1/client/config").status_code == 401


def test_short_shared_token_is_rejected() -> None:
    with pytest.raises(ValidationError):
        Settings(DATABASE_URL="postgresql+psycopg://x@y/z", SHARED_API_TOKEN="short")


def test_pause_menu_link_label_defaults_to_url() -> None:
    settings = Settings(DATABASE_URL="postgresql+psycopg://x@y/z", PAUSE_MENU_LINK_URL=" https://example.com/x ")
    assert settings.pause_menu_link == ("https://example.com/x", "https://example.com/x")
    assert Settings(DATABASE_URL="postgresql+psycopg://x@y/z", PAUSE_MENU_LINK_URL="").pause_menu_link is None


@pytest.mark.parametrize("url", ["javascript:alert(1)", "file:///etc/passwd", "example.com", "https://a b.de"])
def test_pause_menu_link_must_be_web_url(url: str) -> None:
    with pytest.raises(ValidationError):
        Settings(DATABASE_URL="postgresql+psycopg://x@y/z", PAUSE_MENU_LINK_URL=url)
