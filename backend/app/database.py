"""Database engine and session handling (synchronous SQLAlchemy 2.x with psycopg 3)."""

from collections.abc import Iterator
from functools import lru_cache

from sqlalchemy import Engine, create_engine
from sqlalchemy.orm import Session, sessionmaker

from app.config import get_settings
from app.server_address import statistics_schema


@lru_cache
def get_engine() -> Engine:
    settings = get_settings()
    address = settings.minecraft_server_address
    schema = statistics_schema(address) if address else "public"
    return create_engine(
        settings.database_url,
        connect_args={"options": f"-csearch_path={schema}"},
        pool_pre_ping=True,
        pool_size=5,
        max_overflow=10,
    )


@lru_cache
def get_token_session_factory() -> sessionmaker[Session]:
    """Token management uses the original database schema for all Minecraft servers."""
    engine = create_engine(get_settings().database_url, connect_args={"options": "-csearch_path=public"})
    return sessionmaker(bind=engine, expire_on_commit=False, autoflush=False)


@lru_cache
def get_session_factory() -> sessionmaker[Session]:
    return sessionmaker(bind=get_engine(), expire_on_commit=False, autoflush=False)


def get_db() -> Iterator[Session]:
    """FastAPI dependency: one session per request.

    Write services commit explicitly; anything left uncommitted is rolled back.
    """
    session = get_session_factory()()
    try:
        yield session
    except Exception:
        session.rollback()
        raise
    finally:
        session.close()
