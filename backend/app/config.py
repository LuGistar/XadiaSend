"""Application settings loaded from environment variables."""

from functools import lru_cache
from urllib.parse import urlsplit

from pydantic import Field, field_validator
from pydantic_settings import BaseSettings, SettingsConfigDict

from app.server_address import normalize_server_address


class Settings(BaseSettings):
    model_config = SettingsConfigDict(env_file=".env", env_file_encoding="utf-8", extra="ignore")

    # SQLAlchemy URL, e.g. postgresql+psycopg://user:pass@db:5432/xadiasend
    database_url: str = Field(..., alias="DATABASE_URL")
    # Comma separated list of allowed CORS origins. Empty = CORS disabled.
    cors_origins: str = Field("", alias="CORS_ORIGINS")
    # Seconds without heartbeat after which a player counts as offline.
    offline_after_seconds: int = Field(45, alias="OFFLINE_AFTER_SECONDS", ge=5, le=3600)
    log_level: str = Field("INFO", alias="LOG_LEVEL")
    # Optional token accepted for every player (closed groups, token built into the mod). Empty = disabled.
    shared_api_token: str = Field("", alias="SHARED_API_TOKEN")
    # Selects the statistics and the Minecraft server the mod tracks (host[:port]).
    minecraft_server_address: str = Field("", alias="MINECRAFT_SERVER_ADDRESS")
    # Optional link shown at the bottom of the mod's pause menu (Esc). Empty URL = no link; empty label = URL.
    pause_menu_link_url: str = Field("", alias="PAUSE_MENU_LINK_URL")
    pause_menu_link_label: str = Field("", alias="PAUSE_MENU_LINK_LABEL", max_length=100)

    @field_validator("database_url")
    @classmethod
    def _require_postgres(cls, value: str) -> str:
        if not value.startswith("postgresql"):
            raise ValueError("DATABASE_URL must be a PostgreSQL URL (postgresql+psycopg://...)")
        return value

    @field_validator("shared_api_token", "pause_menu_link_url", "pause_menu_link_label")
    @classmethod
    def _strip(cls, value: str) -> str:
        return value.strip()

    @field_validator("minecraft_server_address")
    @classmethod
    def _validate_server_address(cls, value: str) -> str:
        value = value.strip()
        if value:
            normalize_server_address(value)
        return value

    @field_validator("pause_menu_link_url")
    @classmethod
    def _require_web_url(cls, value: str) -> str:
        if not value:
            return value
        parts = urlsplit(value)
        if parts.scheme.lower() not in ("http", "https") or not parts.netloc or any(c <= " " for c in value):
            raise ValueError("PAUSE_MENU_LINK_URL must be an http(s) URL without spaces")
        if len(value) > 2000:
            raise ValueError("PAUSE_MENU_LINK_URL must be at most 2000 characters")
        return value

    @field_validator("shared_api_token")
    @classmethod
    def _require_long_shared_token(cls, value: str) -> str:
        if value and (len(value) < 24 or any(c < "!" or c > "~" for c in value)):
            raise ValueError("SHARED_API_TOKEN must be at least 24 printable ASCII characters without spaces")
        return value

    @property
    def pause_menu_link(self) -> tuple[str, str] | None:
        """(url, label) of the pause menu link, or None if no URL is configured."""
        if not self.pause_menu_link_url:
            return None
        return self.pause_menu_link_url, self.pause_menu_link_label or self.pause_menu_link_url

    @property
    def cors_origin_list(self) -> list[str]:
        return [origin.strip() for origin in self.cors_origins.split(",") if origin.strip()]


@lru_cache
def get_settings() -> Settings:
    return Settings()  # type: ignore[call-arg]
