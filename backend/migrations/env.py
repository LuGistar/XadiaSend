"""Alembic environment: runs migrations against DATABASE_URL."""

from alembic import context
from sqlalchemy import Connection, create_engine, pool

from app.config import get_settings
from app.models import Base
from app.server_address import statistics_schema

config = context.config
target_metadata = Base.metadata


def _database_url() -> str:
    # Allows tests to pass a URL explicitly via config.set_main_option("sqlalchemy.url", ...).
    return config.get_main_option("sqlalchemy.url") or get_settings().database_url


def _schemas() -> list[str]:
    address = get_settings().minecraft_server_address
    return ["public", statistics_schema(address)] if address else ["public"]


def run_migrations_offline() -> None:
    for schema in _schemas():
        context.configure(url=_database_url(), target_metadata=target_metadata, literal_binds=True, compare_type=True)
        with context.begin_transaction():
            if schema != "public":
                context.execute(f"CREATE SCHEMA IF NOT EXISTS {schema}")
            context.execute(f"SET LOCAL search_path TO {schema}")
            context.run_migrations()


def _migrate_schema(connection: Connection, schema: str) -> None:
    if schema != "public":
        connection.exec_driver_sql(f"CREATE SCHEMA IF NOT EXISTS {schema}")
        connection.commit()
    context.configure(connection=connection, target_metadata=target_metadata, compare_type=True)
    with context.begin_transaction():
        connection.exec_driver_sql(f"SET LOCAL search_path TO {schema}")
        context.run_migrations()


def run_migrations_online() -> None:
    for schema in _schemas():
        engine = create_engine(
            _database_url(), poolclass=pool.NullPool, connect_args={"options": f"-csearch_path={schema}"}
        )
        with engine.connect() as connection:
            _migrate_schema(connection, schema)


if context.is_offline_mode():
    run_migrations_offline()
else:
    run_migrations_online()
