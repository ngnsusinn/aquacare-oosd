"""X-Correlation-ID middleware and propagation helpers matching Java OOP-4."""

from __future__ import annotations

import logging
import re
import time
import uuid
from collections.abc import Mapping
from contextvars import ContextVar
from datetime import UTC, datetime
from typing import Any

import httpx
from starlette.types import ASGIApp, Message, Receive, Scope, Send

CORRELATION_ID_HEADER = "X-Correlation-ID"
CORRELATION_ID_HEADER_LOWER = b"x-correlation-id"
MAX_CORRELATION_ID_LENGTH = 128
SAFE_HEADER_PATTERN = re.compile(r"^[\x21-\x7E]{1,128}$")

_correlation_id_ctx: ContextVar[str | None] = ContextVar("correlation_id", default=None)
_logger = logging.getLogger(__name__)


def get_correlation_id() -> str | None:
    """Return the active request's correlation ID from async context."""
    return _correlation_id_ctx.get()


def resolve_correlation_id(incoming: str | None) -> str:
    """Reuse a valid printable ASCII X-Correlation-ID or generate a fresh UUID v4."""
    if incoming is None:
        return str(uuid.uuid4())
    trimmed = incoming.strip()
    if (
        not trimmed
        or len(trimmed) > MAX_CORRELATION_ID_LENGTH
        or not SAFE_HEADER_PATTERN.match(trimmed)
    ):
        return str(uuid.uuid4())
    return trimmed


def inject_correlation_headers(headers: Mapping[str, str] | None = None) -> dict[str, str]:
    """Build outgoing HTTP headers with X-Correlation-ID propagated from current context."""
    result = dict(headers) if headers else {}
    existing = next((k for k in result if k.lower() == CORRELATION_ID_HEADER.lower()), None)
    if existing is None:
        result[CORRELATION_ID_HEADER] = get_correlation_id() or str(uuid.uuid4())
    return result


def create_traced_http_client(**kwargs: Any) -> httpx.AsyncClient:
    """Create an httpx.AsyncClient that propagates X-Correlation-ID on every outgoing request."""

    async def _attach_correlation_id(request: httpx.Request) -> None:
        if CORRELATION_ID_HEADER not in request.headers:
            request.headers[CORRELATION_ID_HEADER] = get_correlation_id() or str(uuid.uuid4())

    hooks = dict(kwargs.pop("event_hooks", None) or {})
    request_hooks = list(hooks.get("request", []))
    request_hooks.append(_attach_correlation_id)
    hooks["request"] = request_hooks
    return httpx.AsyncClient(event_hooks=hooks, **kwargs)


def build_event_envelope(event_type: str, payload: Mapping[str, Any]) -> dict[str, Any]:
    """Build an AsyncAPI EventEnvelope carrying the active correlationId."""
    envelope: dict[str, Any] = {
        "eventId": str(uuid.uuid4()),
        "eventType": event_type,
        "occurredAt": datetime.now(UTC).isoformat().replace("+00:00", "Z"),
        "correlationId": get_correlation_id() or str(uuid.uuid4()),
    }
    envelope.update(payload)
    return envelope


class CorrelationIdMiddleware:
    """Pure ASGI middleware enforcing X-Correlation-ID on requests, logs, and responses."""

    def __init__(self, app: ASGIApp) -> None:
        self.app = app

    async def __call__(self, scope: Scope, receive: Receive, send: Send) -> None:
        if scope["type"] != "http":
            await self.app(scope, receive, send)
            return

        incoming: str | None = None
        for key, value in scope.get("headers", []):
            if key.lower() == CORRELATION_ID_HEADER_LOWER:
                incoming = value.decode("latin-1")
                break

        correlation_id = resolve_correlation_id(incoming)
        token = _correlation_id_ctx.set(correlation_id)
        start = time.perf_counter()
        status_code = 500

        async def send_with_correlation_id(message: Message) -> None:
            nonlocal status_code
            if message["type"] == "http.response.start":
                status_code = message["status"]
                headers = [
                    (k, v)
                    for k, v in message.get("headers", [])
                    if k.lower() != CORRELATION_ID_HEADER_LOWER
                ]
                headers.append((CORRELATION_ID_HEADER_LOWER, correlation_id.encode("latin-1")))
                message["headers"] = headers
            await send(message)

        try:
            await self.app(scope, receive, send_with_correlation_id)
        finally:
            duration_ms = int((time.perf_counter() - start) * 1000)
            _logger.info(
                "HTTP %s %s -> %d (%d ms)",
                scope.get("method", "UNKNOWN"),
                scope.get("path", "/"),
                status_code,
                duration_ms,
            )
            _correlation_id_ctx.reset(token)
