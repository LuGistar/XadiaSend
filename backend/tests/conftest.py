"""Test fixtures. Integration tests run against a real PostgreSQL database.

Set TEST_DATABASE_URL (e.g. postgresql+psycopg://xadia:xadia_test@127.0.0.1:55432/xadiasend_test).
The database is migrated with Alembic and all tables are truncated between tests - never point
this at a database holding real data.
"""

import os
import uuid
from collections.abc import Iterator
from datetime import UTC, datetime, timedelta
from pathlib import Path

import pytest

TEST_DATABASE_URL = os.environ.get("TEST_DATABASE_URL")
if not TEST_DATABASE_URL:
    pytest.exit("TEST_DATABASE_URL is not set; the backend tests require PostgreSQL", returncode=2)
os.environ["DATABASE_URL"] = TEST_DATABASE_URL
os.environ.setdefault("OFFLINE_AFTER_SECONDS", "45")

from alembic import command  # noqa: E402
from alembic.config import Config  # noqa: E402
from fastapi.testclient import TestClient  # noqa: E402
from sqlalchemy import text  # noqa: E402

from app.api.deps import get_now  # noqa: E402
from app.database import get_engine, get_session_factory  # noqa: E402
from app.main import app  # noqa: E402
from scripts.tokens import create_token  # noqa: E402

BACKEND_DIR = Path(__file__).resolve().parents[1]
TABLES = (
    "api_tokens",
    "placement_batches",
    "player_sessions",
    "player_kills",
    "mob_statistics",
    "block_statistics",
    "players",
)


@pytest.fixture(scope="session", autouse=True)
def _migrated_database() -> Iterator[None]:
    config = Config(str(BACKEND_DIR / "alembic.ini"))
    config.set_main_option("script_location", str(BACKEND_DIR / "migrations"))
    config.set_main_option("sqlalchemy.url", TEST_DATABASE_URL)
    command.downgrade(config, "base")
    command.upgrade(config, "head")
    yield
    get_engine().dispose()


@pytest.fixture(autouse=True)
def _clean_tables() -> Iterator[None]:
    yield
    with get_engine().begin() as conn:
        conn.execute(text(f"TRUNCATE {', '.join(TABLES)} CASCADE"))


class Clock:
    def __init__(self) -> None:
        self.now = datetime(2026, 11, 25, 17, 0, 0, tzinfo=UTC)

    def advance(self, seconds: float) -> datetime:
        self.now += timedelta(seconds=seconds)
        return self.now

    def iso(self, offset_seconds: float = 0) -> str:
        return (self.now + timedelta(seconds=offset_seconds)).isoformat().replace("+00:00", "Z")


@pytest.fixture
def clock() -> Iterator[Clock]:
    c = Clock()
    app.dependency_overrides[get_now] = lambda: c.now
    yield c
    app.dependency_overrides.pop(get_now, None)


@pytest.fixture
def client(clock: Clock) -> Iterator[TestClient]:
    with TestClient(app) as c:
        yield c


class TestPlayer:
    __test__ = False

    def __init__(self, player_uuid: uuid.UUID, name: str, token: str, token_id: int) -> None:
        self.uuid = player_uuid
        self.name = name
        self.token = token
        self.token_id = token_id

    @property
    def headers(self) -> dict[str, str]:
        return {"Authorization": f"Bearer {self.token}"}

    def body(self, **extra: object) -> dict[str, object]:
        return {"player_uuid": str(self.uuid), "player_name": self.name, **extra}


def make_player(name: str) -> TestPlayer:
    player_uuid = uuid.uuid4()
    with get_session_factory()() as db:
        api_token, token = create_token(db, player_uuid, name, label="test")
        return TestPlayer(player_uuid, name, token, api_token.id)


@pytest.fixture
def alice() -> TestPlayer:
    return make_player("Alice")


@pytest.fixture
def bob() -> TestPlayer:
    return make_player("Bob")
