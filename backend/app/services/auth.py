"""Bearer token generation, hashing and lookup."""

import hashlib
import secrets
import uuid
from datetime import datetime

from sqlalchemy import select, update
from sqlalchemy.orm import Session

from app.errors import ApiError
from app.models import ApiToken

TOKEN_PREFIX = "xs_"


def generate_token() -> str:
    """Return a new random token (256 bits of entropy)."""
    return TOKEN_PREFIX + secrets.token_urlsafe(32)


def hash_token(token: str) -> str:
    # Tokens are long random values, so a fast unsalted hash is sufficient and allows an indexed lookup.
    return hashlib.sha256(token.encode("utf-8")).hexdigest()


def token_display_prefix(token: str) -> str:
    return token[:10]


def authenticate(db: Session, token: str | None, now: datetime) -> ApiToken:
    if not token:
        raise ApiError(401, "missing_token", "Authorization header with a bearer token is required")
    api_token = db.scalar(select(ApiToken).where(ApiToken.token_hash == hash_token(token)))
    if api_token is None or not api_token.enabled:
        raise ApiError(401, "invalid_token", "Token is unknown or disabled")
    db.execute(update(ApiToken).where(ApiToken.id == api_token.id).values(last_used_at=now))
    return api_token


def ensure_same_player(api_token: ApiToken, player_uuid: uuid.UUID) -> None:
    if api_token.player_uuid != player_uuid:
        raise ApiError(403, "player_mismatch", "The token does not belong to this player UUID")
