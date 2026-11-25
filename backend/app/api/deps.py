"""Shared FastAPI dependencies."""

from datetime import UTC, datetime
from typing import Annotated

from fastapi import Depends
from fastapi.security import HTTPAuthorizationCredentials, HTTPBearer
from sqlalchemy.orm import Session

from app.config import Settings, get_settings
from app.database import get_db
from app.models import ApiToken
from app.services.auth import authenticate


def get_now() -> datetime:
    """Current UTC time. Overridden in tests to control the clock."""
    return datetime.now(UTC)


_bearer = HTTPBearer(auto_error=False, description="Per-player API token")

DbSession = Annotated[Session, Depends(get_db)]
Now = Annotated[datetime, Depends(get_now)]
AppSettings = Annotated[Settings, Depends(get_settings)]


def get_api_token(
    db: DbSession,
    now: Now,
    credentials: Annotated[HTTPAuthorizationCredentials | None, Depends(_bearer)],
) -> ApiToken:
    token = credentials.credentials if credentials and credentials.scheme.lower() == "bearer" else None
    return authenticate(db, token, now)


CurrentToken = Annotated[ApiToken, Depends(get_api_token)]
