"""Bearer token generation, hashing and lookup."""

import hashlib
import secrets
import uuid
from dataclasses import dataclass
from datetime import datetime

from sqlalchemy import MetaData, select, update
from sqlalchemy.orm import Session

from app.errors import ApiError
from app.models import ApiToken

TOKEN_PREFIX = "xs_"
# Token lookups use the original schema even when the connection is scoped to a Minecraft server.
_TOKENS = ApiToken.__table__.to_metadata(MetaData(), schema="public")


def generate_token() -> str:
    """Return a new random token (256 bits of entropy)."""
    return TOKEN_PREFIX + secrets.token_urlsafe(32)


def hash_token(token: str) -> str:
    # Tokens are long random values, so a fast unsalted hash is sufficient and allows an indexed lookup.
    return hashlib.sha256(token.encode("utf-8")).hexdigest()


def token_display_prefix(token: str) -> str:
    return token[:10]


@dataclass(frozen=True)
class Principal:
    """Authenticated caller. ``player_uuid`` is None for the shared token, which may write for any player."""

    player_uuid: uuid.UUID | None
    token_id: int | None


def authenticate(db: Session, token: str | None, now: datetime, shared_token: str = "") -> Principal:
    if not token:
        raise ApiError(401, "missing_token", "Authorization header with a bearer token is required")
    if shared_token and secrets.compare_digest(token.encode("utf-8"), shared_token.encode("utf-8")):
        return Principal(player_uuid=None, token_id=None)
    api_token = db.execute(
        select(_TOKENS.c.id, _TOKENS.c.player_uuid, _TOKENS.c.enabled).where(_TOKENS.c.token_hash == hash_token(token))
    ).one_or_none()
    if api_token is None or not api_token.enabled:
        raise ApiError(401, "invalid_token", "Token is unknown or disabled")
    db.execute(update(_TOKENS).where(_TOKENS.c.id == api_token.id).values(last_used_at=now))
    return Principal(player_uuid=api_token.player_uuid, token_id=api_token.id)


def ensure_same_player(principal: Principal, player_uuid: uuid.UUID) -> None:
    if principal.player_uuid is not None and principal.player_uuid != player_uuid:
        raise ApiError(403, "player_mismatch", "The token does not belong to this player UUID")
