"""Async PostgreSQL connection pool scoped strictly to the service's own schema and role."""

from __future__ import annotations

import asyncio
import logging
import ssl as ssl_module

import asyncpg

from .config import Settings

_logger = logging.getLogger(__name__)


def _resolve_ssl(sslmode: str) -> bool | str | ssl_module.SSLContext:
    if sslmode == "disable":
        return False
    if sslmode == "require":
        ctx = ssl_module.create_default_context()
        ctx.check_hostname = False
        ctx.verify_mode = ssl_module.CERT_NONE
        return ctx
    if sslmode in {"verify-ca", "verify-full"}:
        return True
    return "prefer"


def _sanitize_error(exc: Exception) -> str:
    detail = str(exc).replace("\r", " ").replace("\n", " ").strip()
    if not detail:
        return type(exc).__name__
    return f"{type(exc).__name__} - {detail}"


class DatabaseManager:
    """Manages an asyncpg pool using only the service's dedicated DML-only DB role."""

    def __init__(self, settings: Settings) -> None:
        self._settings = settings
        self._pool: asyncpg.Pool | None = None
        self._lock = asyncio.Lock()

    async def _ensure_pool(self) -> asyncpg.Pool:
        if self._pool is not None:
            return self._pool
        async with self._lock:
            if self._pool is not None:
                return self._pool
            self._pool = await asyncpg.create_pool(
                host=self._settings.db_host,
                port=self._settings.db_port,
                database=self._settings.db_name,
                user=self._settings.db_user,
                password=self._settings.db_password,
                ssl=_resolve_ssl(self._settings.db_sslmode),
                min_size=self._settings.db_pool_min_size,
                max_size=self._settings.db_pool_max_size,
                timeout=self._settings.db_connect_timeout,
                command_timeout=self._settings.db_query_timeout,
                statement_cache_size=0,
                server_settings={"search_path": self._settings.db_search_path},
            )
            return self._pool

    async def connect_initial(self) -> None:
        """Attempt initial pool creation without blocking liveness if DB is temporarily down."""
        try:
            await self._ensure_pool()
            _logger.info(
                "Connected to PostgreSQL schema '%s' as role '%s'",
                self._settings.db_schema,
                self._settings.db_user,
            )
        except Exception as exc:
            _logger.warning(
                "Initial database connection failed (service stays alive for /health/live): %s",
                _sanitize_error(exc),
            )

    async def check_ready(self) -> bool:
        """Execute a lightweight SELECT 1 against the service's own DB role."""
        try:
            pool = await self._ensure_pool()
            async with pool.acquire(timeout=self._settings.db_connect_timeout) as conn:
                result = await conn.fetchval("SELECT 1", timeout=self._settings.db_query_timeout)
                if result == 1:
                    return True
            _logger.error("Database readiness check returned unexpected result")
            return False
        except Exception as exc:
            _logger.error("Database readiness check failed: %s", _sanitize_error(exc))
            return False

    async def close(self) -> None:
        """Close the asyncpg pool gracefully on shutdown."""
        async with self._lock:
            if self._pool is not None:
                await self._pool.close()
                self._pool = None
