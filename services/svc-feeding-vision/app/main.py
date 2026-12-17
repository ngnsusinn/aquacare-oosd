"""FastAPI application entry point for svc-feeding-vision."""

from __future__ import annotations

from collections.abc import AsyncIterator
from contextlib import asynccontextmanager

from fastapi import FastAPI

from .api.health import router as health_router
from .core.config import Settings
from .core.correlation import CorrelationIdMiddleware
from .core.database import DatabaseManager
from .core.logging import configure_logging


def create_app() -> FastAPI:
    """Build and configure the svc-feeding-vision FastAPI application."""
    settings = Settings.from_env()
    configure_logging(settings.service_name, settings.log_level)
    db_manager = DatabaseManager(settings)

    @asynccontextmanager
    async def lifespan(application: FastAPI) -> AsyncIterator[None]:
        application.state.settings = settings
        application.state.db_manager = db_manager
        await db_manager.connect_initial()
        try:
            yield
        finally:
            await db_manager.close()

    application = FastAPI(
        title="AquaCare Feeding Vision Service",
        version="0.1.0",
        docs_url=None,
        redoc_url=None,
        openapi_url=None,
        lifespan=lifespan,
    )
    application.add_middleware(CorrelationIdMiddleware)
    application.include_router(health_router)
    return application


app = create_app()
