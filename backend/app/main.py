"""FastAPI application entry point (``uvicorn app.main:app``)."""

import logging

from fastapi import FastAPI
from fastapi.middleware.cors import CORSMiddleware

from app.api.errors import register_error_handlers
from app.api.read import health_router
from app.api.read import router as read_router
from app.api.write import router as write_router
from app.config import get_settings

API_VERSION = "1.0.0"


def create_app() -> FastAPI:
    settings = get_settings()
    logging.basicConfig(level=settings.log_level.upper(), format="%(asctime)s %(levelname)s %(name)s: %(message)s")
    app = FastAPI(
        title="XadiaSend API",
        version=API_VERSION,
        description=(
            "Collects Minecraft statistics sent by the XadiaSend client mod and serves them to a website. "
            "Write endpoints require a per-player bearer token (or the optional shared token); "
            "read endpoints are public. "
            "See docs/api.md for semantics (absolute snapshots, stale snapshot rejection, estimates)."
        ),
    )
    if settings.cors_origin_list:
        app.add_middleware(
            CORSMiddleware,
            allow_origins=settings.cors_origin_list,
            allow_methods=["GET", "OPTIONS"],
            allow_headers=["*"],
        )
    register_error_handlers(app)
    app.include_router(write_router)
    app.include_router(read_router)
    app.include_router(health_router)
    return app


app = create_app()
