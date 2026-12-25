"""Shared RS256 JWT verification, RBAC role checks, and pond ownership enforcement (OOP-27)."""

from __future__ import annotations

import json
import logging
import re
from collections.abc import Callable, Iterable
from dataclasses import dataclass
from enum import Enum
from pathlib import Path
from typing import Any
from uuid import UUID

import jwt
from fastapi import HTTPException, Request, status
from jwt import InvalidTokenError, PyJWKClient
from starlette.types import ASGIApp, Receive, Scope, Send

from .config import Settings
from .correlation import create_traced_http_client, get_correlation_id

_logger = logging.getLogger(__name__)

PUBLIC_HEALTH_PATHS = frozenset({"/health/live", "/health/ready"})
POND_PATH_PATTERN = re.compile(r"^/api/v1/ponds/([^/]+)(?:/.*)?$")
ALLOWED_ACCESS_TOKEN_TYPES = frozenset({"", "ACCESS", "ACCESS_TOKEN"})


class UserRole(str, Enum):
    """The 6 RBAC roles defined in AquaCare SRS FR-AUTH-001 and contracts/openapi.yaml."""

    CUSTOMER = "CUSTOMER"
    ADMIN = "ADMIN"
    WAREHOUSE = "WAREHOUSE"
    DELIVERY = "DELIVERY"
    MAINTENANCE = "MAINTENANCE"
    SUPPORT = "SUPPORT"

    @classmethod
    def from_claim(cls, raw_role: object) -> UserRole | None:
        if not isinstance(raw_role, str) or not raw_role.strip():
            return None
        normalized = raw_role.strip().upper()
        if normalized.startswith("ROLE_"):
            normalized = normalized[5:]
        try:
            return cls(normalized)
        except ValueError:
            return None


@dataclass(frozen=True)
class AuthenticatedUser:
    """Verified caller identity extracted from an RS256 AquaCare access JWT."""

    user_id: UUID
    role: UserRole
    raw_token: str
    claims: dict[str, Any]

    def has_role(self, *allowed_roles: UserRole) -> bool:
        return self.role in allowed_roles

    def is_owner_of(self, owner_user_id: UUID | None) -> bool:
        return owner_user_id is not None and owner_user_id == self.user_id


def _load_public_key_pem(settings: Settings) -> str | None:
    if settings.jwt_public_key:
        pem = settings.jwt_public_key.replace("\\n", "\n").replace("\r", "").strip()
        if "-----BEGIN PUBLIC KEY-----" not in pem or "-----END PUBLIC KEY-----" not in pem:
            raise ValueError("JWT_PUBLIC_KEY must be a valid PEM SubjectPublicKeyInfo")
        return pem
    if settings.jwt_public_key_location:
        location = settings.jwt_public_key_location.strip()
        if location.startswith("file:"):
            location = location[5:]
        pem = Path(location).read_text(encoding="utf-8").replace("\r", "").strip()
        if "-----BEGIN PUBLIC KEY-----" not in pem or "-----END PUBLIC KEY-----" not in pem:
            raise ValueError(f"Invalid PEM public key at JWT_PUBLIC_KEY_LOCATION: {location}")
        return pem
    return None


def _parse_strict_uuid(raw: object) -> UUID | None:
    if not isinstance(raw, str) or not raw.strip():
        return None
    trimmed = raw.strip()
    try:
        parsed = UUID(trimmed)
        return parsed if str(parsed).lower() == trimmed.lower() else None
    except ValueError:
        return None


def _is_allowed_token_type(raw_claim: object) -> bool:
    if raw_claim is None:
        return True
    if not isinstance(raw_claim, str):
        return False
    return raw_claim.strip().upper() in ALLOWED_ACCESS_TOKEN_TYPES


class JwtVerifier:
    """Verifies RS256 AquaCare access JWTs using inline PEM, PEM file, or JWKS URI."""

    def __init__(self, settings: Settings) -> None:
        self._issuer = settings.jwt_issuer
        self._public_key_pem = _load_public_key_pem(settings)
        self._jwk_client: PyJWKClient | None = None
        if self._public_key_pem is None and settings.jwt_jwk_set_uri:
            self._jwk_client = PyJWKClient(settings.jwt_jwk_set_uri, timeout=3)

    def verify_access_token(self, raw_token: str) -> AuthenticatedUser:
        token = raw_token.strip()
        if not token:
            raise ValueError("Missing JWT")

        key: Any
        if self._public_key_pem is not None:
            key = self._public_key_pem
        elif self._jwk_client is not None:
            try:
                key = self._jwk_client.get_signing_key_from_jwt(token).key
            except Exception as exc:
                raise ValueError("Unable to resolve JWT signing key") from exc
        else:
            raise ValueError("No JWT verification key configured")

        decode_kwargs: dict[str, Any] = {
            "algorithms": ["RS256"],
            "options": {"require": ["exp", "sub"], "verify_aud": False},
        }
        if self._issuer:
            decode_kwargs["issuer"] = self._issuer

        try:
            claims = jwt.decode(token, key, **decode_kwargs)
        except InvalidTokenError as exc:
            raise ValueError("Invalid or expired JWT") from exc

        user_id = _parse_strict_uuid(claims.get("sub"))
        if user_id is None:
            raise ValueError("JWT sub must be a valid UUID")

        role = UserRole.from_claim(claims.get("role"))
        if role is None:
            raise ValueError("JWT role is missing or invalid")

        if claims.get("purpose") is not None:
            raise ValueError("Step-up token cannot be used as API access token")

        if not _is_allowed_token_type(claims.get("token_type")) or not _is_allowed_token_type(
            claims.get("type")
        ):
            raise ValueError("Non-access token rejected")

        return AuthenticatedUser(user_id=user_id, role=role, raw_token=token, claims=claims)


class PondOwnershipVerifier:
    """Fail-closed pond ownership verifier delegating to svc-pond-config over HTTP."""

    def __init__(self, pond_config_base_url: str, timeout_seconds: float = 3.0) -> None:
        self._base_url = pond_config_base_url.rstrip("/")
        self._timeout = timeout_seconds

    async def is_owner(self, pond_id: UUID, user: AuthenticatedUser) -> bool:
        url = f"{self._base_url}/api/v1/ponds/{pond_id}"
        headers = {
            "Authorization": f"Bearer {user.raw_token}",
            "Accept": "application/json",
        }
        try:
            async with create_traced_http_client(timeout=self._timeout) as client:
                response = await client.get(url, headers=headers)
            if response.status_code == 200:
                return True
            if response.status_code not in {403, 404}:
                _logger.warning(
                    "Pond ownership check returned HTTP %d for pondId=%s",
                    response.status_code,
                    pond_id,
                )
            return False
        except Exception as exc:
            _logger.warning(
                "Pond ownership check failed closed for pondId=%s: %s",
                pond_id,
                type(exc).__name__,
            )
            return False


def _error_payload(code: str, message: str) -> dict[str, Any]:
    payload: dict[str, Any] = {"code": code, "message": message}
    correlation_id = get_correlation_id()
    if correlation_id:
        payload["correlationId"] = correlation_id
    return payload


def extract_bearer_token(authorization_header: str | None) -> str | None:
    if not authorization_header:
        return None
    parts = authorization_header.strip().split(None, 1)
    if len(parts) != 2 or parts[0].lower() != "bearer":
        return None
    token = parts[1].strip()
    return token or None


def get_current_user(request: Request) -> AuthenticatedUser:
    """FastAPI dependency returning the authenticated user (401 if unauthenticated)."""
    user = getattr(request.state, "user", None)
    if isinstance(user, AuthenticatedUser):
        return user
    token = extract_bearer_token(request.headers.get("authorization"))
    if token is None:
        raise HTTPException(
            status_code=status.HTTP_401_UNAUTHORIZED,
            detail=_error_payload(
                "UNAUTHORIZED", "Thiếu hoặc không hợp lệ thông tin xác thực JWT."
            ),
        )
    verifier: JwtVerifier = request.app.state.jwt_verifier
    try:
        verified = verifier.verify_access_token(token)
    except ValueError as exc:
        raise HTTPException(
            status_code=status.HTTP_401_UNAUTHORIZED,
            detail=_error_payload(
                "UNAUTHORIZED", "Thiếu hoặc không hợp lệ thông tin xác thực JWT."
            ),
        ) from exc
    request.state.user = verified
    return verified


def require_roles(*allowed_roles: UserRole) -> Callable[[Request], AuthenticatedUser]:
    """FastAPI dependency factory enforcing that the caller holds one of the allowed RBAC roles."""

    def _dependency(request: Request) -> AuthenticatedUser:
        user = get_current_user(request)
        if not user.has_role(*allowed_roles):
            raise HTTPException(
                status_code=status.HTTP_403_FORBIDDEN,
                detail=_error_payload(
                    "FORBIDDEN", "Tài khoản không có quyền thực hiện thao tác này."
                ),
            )
        return user

    return _dependency


def require_owner(user: AuthenticatedUser, owner_user_id: UUID | None) -> None:
    """Enforce direct resource ownership against a locally stored owner_user_id."""
    if not user.is_owner_of(owner_user_id):
        raise HTTPException(
            status_code=status.HTTP_403_FORBIDDEN,
            detail=_error_payload("FORBIDDEN", "Tài khoản không phải chủ sở hữu tài nguyên này."),
        )


async def require_pond_owner(pond_id: UUID, request: Request) -> AuthenticatedUser:
    """FastAPI dependency enforcing CUSTOMER role and verified pond ownership."""
    user = require_roles(UserRole.CUSTOMER)(request)
    verifier: PondOwnershipVerifier = request.app.state.pond_ownership_verifier
    if not await verifier.is_owner(pond_id, user):
        raise HTTPException(
            status_code=status.HTTP_403_FORBIDDEN,
            detail=_error_payload("FORBIDDEN", "Tài khoản không phải chủ sở hữu ao nuôi này."),
        )
    return user


class AuthEnforcementMiddleware:
    """ASGI middleware enforcing JWT, RBAC roles, and pond ownership on all non-health routes."""

    def __init__(
        self,
        app: ASGIApp,
        jwt_verifier: JwtVerifier,
        pond_ownership_verifier: PondOwnershipVerifier,
        allowed_roles: Iterable[UserRole],
        enforce_pond_ownership: bool = True,
    ) -> None:
        self.app = app
        self._jwt_verifier = jwt_verifier
        self._pond_ownership_verifier = pond_ownership_verifier
        self._allowed_roles = frozenset(allowed_roles)
        self._enforce_pond_ownership = enforce_pond_ownership

    async def __call__(self, scope: Scope, receive: Receive, send: Send) -> None:
        if scope["type"] != "http":
            await self.app(scope, receive, send)
            return

        path = scope.get("path", "")
        if path in PUBLIC_HEALTH_PATHS:
            await self.app(scope, receive, send)
            return

        auth_header: str | None = None
        for key, value in scope.get("headers", []):
            if key.lower() == b"authorization":
                auth_header = value.decode("latin-1")
                break

        token = extract_bearer_token(auth_header)
        if token is None:
            await self._send_error(
                send, 401, "UNAUTHORIZED", "Thiếu hoặc không hợp lệ thông tin xác thực JWT."
            )
            return

        try:
            user = self._jwt_verifier.verify_access_token(token)
        except ValueError:
            await self._send_error(
                send, 401, "UNAUTHORIZED", "Thiếu hoặc không hợp lệ thông tin xác thực JWT."
            )
            return

        if user.role not in self._allowed_roles:
            await self._send_error(
                send, 403, "FORBIDDEN", "Tài khoản không có quyền thực hiện thao tác này."
            )
            return

        if self._enforce_pond_ownership:
            match = POND_PATH_PATTERN.match(path)
            if match is not None:
                pond_id = _parse_strict_uuid(match.group(1))
                if pond_id is None or not await self._pond_ownership_verifier.is_owner(
                    pond_id, user
                ):
                    await self._send_error(
                        send, 403, "FORBIDDEN", "Tài khoản không phải chủ sở hữu ao nuôi này."
                    )
                    return

        state = scope.setdefault("state", {})
        state["user"] = user
        await self.app(scope, receive, send)

    async def _send_error(self, send: Send, status_code: int, code: str, message: str) -> None:
        body = json.dumps(_error_payload(code, message), ensure_ascii=False).encode("utf-8")
        await send(
            {
                "type": "http.response.start",
                "status": status_code,
                "headers": [
                    (b"content-type", b"application/json; charset=utf-8"),
                    (b"content-length", str(len(body)).encode("latin-1")),
                ],
            }
        )
        await send({"type": "http.response.body", "body": body})
