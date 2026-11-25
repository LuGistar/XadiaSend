"""Application settings loaded from environment variables."""

from functools import lru_cache

from pydantic import Field, field_validator
from pydantic_settings import BaseSettings, SettingsConfigDict


class Settings(BaseSettings):
    model_config = SettingsConfigDict(env_file=".env", env_file_encoding="utf-8", extra="ignore")

    # SQLAlchemy URL, e.g. postgresql+psycopg://user:pass@db:5432/xadiasend
    database_url: str = Field(..., alias="DATABASE_URL")
    # Comma separated list of allowed CORS origins. Empty = CORS disabled.
    cors_origins: str = Field("", alias="CORS_ORIGINS")
    # Seconds without heartbeat after which a player counts as offline.
    offline_after_seconds: int = Field(45, alias="OFFLINE_AFTER_SECONDS", ge=5, le=3600)
    log_level: str = Field("INFO", alias="LOG_LEVEL")

    @field_validator("database_url")
    @classmethod
    def _require_postgres(cls, value: str) -> str:
        if not value.startswith("postgresql"):
            raise ValueError("DATABASE_URL must be a PostgreSQL URL (postgresql+psycopg://...)")
        return value

    @property
    def cors_origin_list(self) -> list[str]:
        return [origin.strip() for origin in self.cors_origins.split(",") if origin.strip()]


@lru_cache
def get_settings() -> Settings:
    return Settings()  # type: ignore[call-arg]
