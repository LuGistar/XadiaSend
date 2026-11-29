import uuid

import pytest
from alembic import command
from alembic.config import Config
from fastapi.testclient import TestClient
from sqlalchemy.schema import DropSchema

from app.config import get_settings
from app.database import get_engine, get_session_factory
from app.server_address import statistics_schema
from tests.conftest import BACKEND_DIR, Clock, TestPlayer


def test_public_statistics_follow_configured_server(
    client: TestClient, alice: TestPlayer, clock: Clock, monkeypatch: pytest.MonkeyPatch
) -> None:
    suffix = uuid.uuid4().hex
    first_server = f"first-{suffix}.example.com"
    second_server = f"second-{suffix}.example.com"
    public_engine = get_engine()
    config = Config(str(BACKEND_DIR / "alembic.ini"))
    config.set_main_option("script_location", str(BACKEND_DIR / "migrations"))

    def reset_database_connections() -> None:
        get_engine().dispose()
        get_engine.cache_clear()
        get_session_factory.cache_clear()
        get_settings.cache_clear()

    def switch_to(address: str) -> None:
        reset_database_connections()
        monkeypatch.setenv("MINECRAFT_SERVER_ADDRESS", address)
        command.upgrade(config, "head")

    def report_statistics(address: str, deaths: int) -> None:
        response = client.post(
            "/api/v1/statistics/sync",
            headers=alice.headers,
            json=alice.body(
                server_address=address,
                captured_at=clock.iso(),
                playtime_ticks=20,
                deaths=deaths,
                player_kills=0,
            ),
        )
        assert response.status_code == 200, response.text

    try:
        switch_to(first_server)
        report_statistics(first_server, deaths=7)

        switch_to(second_server)
        assert client.get("/api/v1/players").json()["total"] == 0
        assert client.get("/api/v1/status").json()["tracked_player_count"] == 0
        assert client.get(f"/api/v1/players/{alice.uuid}").status_code == 404
        report_statistics(second_server, deaths=2)
        assert client.get(f"/api/v1/players/{alice.uuid}").json()["deaths"] == 2

        switch_to(first_server.upper() + ".:25565")
        assert client.get(f"/api/v1/players/{alice.uuid}").json()["deaths"] == 7
    finally:
        reset_database_connections()
        with public_engine.begin() as connection:
            for server in (first_server, second_server):
                connection.execute(DropSchema(statistics_schema(server), cascade=True, if_exists=True))
        public_engine.dispose()
