"""Environment-driven configuration for svc-feeding-vision (OOP-5)."""

from __future__ import annotations

import os
from dataclasses import dataclass


def _parse_int(name: str, default: int) -> int:
    raw = os.getenv(name, "").strip()
    if not raw:
        return default
    return int(raw)


@dataclass(frozen=True)
class Settings:
    """Runtime settings loaded strictly from environment variables."""

    service_name: str
    server_port: int
    log_level: str
    db_host: str
    db_port: int
    db_name: str
    db_user: str
    db_password: str
    db_schema: str
    db_search_path: str
    db_sslmode: str
    db_pool_min_size: int
    db_pool_max_size: int
    db_connect_timeout: float
    db_query_timeout: float

    @classmethod
    def from_env(cls) -> Settings:
        return cls(
            service_name=os.getenv("SERVICE_NAME", "svc-feeding-vision").strip()
            or "svc-feeding-vision",
            server_port=_parse_int("SERVER_PORT", 8084),
            log_level=os.getenv("LOG_LEVEL", "INFO").strip().upper() or "INFO",
            db_host=os.getenv("DB_HOST", "localhost").strip(),
            db_port=_parse_int("DB_PORT", 5432),
            db_name=os.getenv("DB_NAME", "postgres").strip() or "postgres",
            db_user=os.getenv("DB_USER", "svc_feeding_vision").strip() or "svc_feeding_vision",
            db_password=os.getenv("DB_PASSWORD", ""),
            db_schema="feeding_vision_schema",
            db_search_path="feeding_vision_schema",
            db_sslmode=os.getenv("DB_SSLMODE", "prefer").strip().lower() or "prefer",
            db_pool_min_size=_parse_int("DB_POOL_MIN_SIZE", 1),
            db_pool_max_size=_parse_int("DB_POOL_MAX_SIZE", 5),
            db_connect_timeout=float(os.getenv("DB_CONNECT_TIMEOUT", "3.0")),
            db_query_timeout=float(os.getenv("DB_QUERY_TIMEOUT", "2.0")),
        )
