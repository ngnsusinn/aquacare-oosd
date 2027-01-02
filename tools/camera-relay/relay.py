#!/usr/bin/env python3
"""AquaCare Edge Camera Relay.

Pulls local LAN cameras (RTSP/RTSPS), network media streams (HTTP/HTTPS HLS .m3u8,
MPEG-DASH .mpd, MPEG-TS .ts, MP4, RTMP/RTMPS, SRT, UDP/RTP/TCP), or local video
files (.mp4, .ts, .mpd, .mkv, .mov, .webm, .flv, etc.) and pushes them outbound to
the VPS MediaMTX ingest endpoint over encrypted RTSPS (:8322) using FFmpeg stream
copy (-c:v copy / -c copy) with zero video re-encoding.
"""

from __future__ import annotations

import json
import logging
import os
import random
import re
import signal
import subprocess
import sys
import threading
import time
from dataclasses import dataclass
from pathlib import Path
from typing import Any, Callable, Mapping, Sequence
from urllib.parse import quote, unquote, urlsplit

CAMERA_CODE_RE = re.compile(r"^[A-Z0-9][A-Z0-9_-]{2,63}$")
ENV_VAR_RE = re.compile(r"\$\{([A-Za-z_][A-Za-z0-9_]*)(?::-(.*?))?\}")
CREDENTIAL_URL_RE = re.compile(r"([a-z][a-z0-9+.-]*://)([^/\s@]+)@", re.IGNORECASE)
SENSITIVE_QUERY_RE = re.compile(
    r"([?&](?:token|password|pass|passphrase|key|publishkey|secret|auth|signature|sig)=)([^&\s'\"]+)",
    re.IGNORECASE,
)
WINDOWS_DRIVE_PATH_RE = re.compile(r"^[A-Za-z]:[\\/]")
INDEXED_CAMERA_ENV_RE = re.compile(r"^CAMERA_(\d+)_([A-Z0-9_]+)$")
FFMPEG_STATS_LINE_RE = re.compile(r"^\s*(frame|size)=\s*(\d+|N/A)")

VALID_SOURCE_TYPES = frozenset({"auto", "rtsp", "stream", "file"})
VALID_AUDIO_MODES = frozenset({"auto", "copy", "none", "aac"})
VALID_TRI_STATES = frozenset({"auto", "true", "false"})

SUPPORTED_NETWORK_SCHEMES = frozenset(
    {"rtsp", "rtsps", "http", "https", "rtmp", "rtmps", "srt", "udp", "rtp", "tcp"}
)
RTSP_SCHEMES = frozenset({"rtsp", "rtsps"})
HTTP_SCHEMES = frozenset({"http", "https"})
RW_TIMEOUT_SCHEMES = frozenset({"http", "https", "rtmp", "rtmps", "tcp"})

# Containers whose ADTS AAC audio lacks global headers required by FFmpeg's RTSP muxer.
ADTS_AUDIO_EXTENSIONS = frozenset({".ts", ".m2ts", ".mts", ".m3u8"})
# Finite container/VOD extensions paced in real-time by default over HTTP(S).
FINITE_HTTP_EXTENSIONS = frozenset(
    {".mp4", ".m4v", ".ts", ".m2ts", ".mts", ".mkv", ".mov", ".flv", ".webm", ".avi", ".mpg", ".mpeg"}
)
# Manifest extensions where FFmpeg demuxer may not support -stream_loop -1 reliably.
NON_LOOPING_MANIFEST_EXTENSIONS = frozenset({".m3u8"})


class ConfigError(ValueError):
    """Raised when relay configuration is invalid or incomplete."""


@dataclass(frozen=True)
class RelaySettings:
    """Global settings shared by all camera relay workers."""

    ingest_base_url: str
    tls_verify: bool = True
    tls_ca_file: str | None = None
    allow_insecure_rtsp: bool = False
    input_timeout_seconds: int = 10
    reconnect_initial_seconds: float = 2.0
    reconnect_max_seconds: float = 30.0
    reconnect_multiplier: float = 2.0
    reconnect_jitter_ratio: float = 0.2
    stable_session_seconds: float = 30.0
    stall_timeout_seconds: float = 60.0
    ffmpeg_bin: str = "ffmpeg"
    heartbeat_file: str = "/tmp/relay-healthy"
    heartbeat_interval_seconds: float = 5.0
    log_level: str = "INFO"


@dataclass(frozen=True)
class CameraConfig:
    """Per-camera relay configuration."""

    camera_code: str
    publish_key: str
    source_type: str = "auto"
    source_url: str = ""
    audio_mode: str = "auto"
    label: str = ""
    input_timeout_seconds: int | None = None
    loop: str = "auto"
    realtime: str = "auto"
    enabled: bool = True


def parse_tri_state(value: Any, *, field_name: str, default: str = "auto") -> str:
    """Parse an 'auto' | 'true' | 'false' option from env string or JSON value."""
    if value is None:
        return default
    if isinstance(value, bool):
        return "true" if value else "false"
    text = str(value).strip().lower()
    if text == "":
        return default
    if text == "auto":
        return "auto"
    if text in {"1", "true", "yes", "on"}:
        return "true"
    if text in {"0", "false", "no", "off"}:
        return "false"
    raise ConfigError(
        f"Invalid tri-state value for {field_name}: {value!r} (expected auto, true, or false)"
    )


def _extract_url_scheme(source_url: str) -> str:
    """Return lowercase URL scheme, treating Windows drive paths (C:\\...) as local paths."""
    if WINDOWS_DRIVE_PATH_RE.match(source_url):
        return ""
    return urlsplit(source_url).scheme.lower()


def _extract_source_extension(source_url: str) -> str:
    """Return lowercase file extension from a local path or URL path (ignoring query)."""
    scheme = _extract_url_scheme(source_url)
    path_part = urlsplit(source_url).path if scheme else source_url
    return Path(path_part).suffix.lower()


def resolve_source_kind(source_type: str, source_url: str) -> str:
    """Resolve effective source kind ('rtsp', 'stream', or 'file') from type and URL."""
    normalized_type = (source_type or "auto").strip().lower()
    scheme = _extract_url_scheme(source_url)
    if normalized_type == "file":
        return "file"
    if normalized_type == "rtsp":
        return "rtsp"
    if normalized_type == "stream":
        return "rtsp" if scheme in RTSP_SCHEMES else "stream"
    # auto
    if scheme in RTSP_SCHEMES:
        return "rtsp"
    if scheme in SUPPORTED_NETWORK_SCHEMES:
        return "stream"
    return "file"


def resolve_local_file_path(source_url: str) -> str:
    """Convert a local path or file:// URI into a filesystem path."""
    scheme = _extract_url_scheme(source_url)
    if scheme == "file":
        parsed = urlsplit(source_url)
        raw_path = unquote(parsed.path)
        if raw_path.startswith("/") and len(raw_path) >= 3 and raw_path[2] == ":":
            raw_path = raw_path[1:]
        return raw_path
    return source_url


def parse_bool(value: Any, *, field_name: str, default: bool = False) -> bool:
    """Parse a boolean from env string or JSON value."""
    if value is None:
        return default
    if isinstance(value, bool):
        return value
    text = str(value).strip().lower()
    if text == "":
        return default
    if text in {"1", "true", "yes", "on"}:
        return True
    if text in {"0", "false", "no", "off"}:
        return False
    raise ConfigError(f"Invalid boolean value for {field_name}: {value!r}")


def parse_int(value: Any, *, field_name: str, default: int, minimum: int = 0) -> int:
    """Parse an integer with lower-bound validation."""
    if value is None or str(value).strip() == "":
        return default
    try:
        parsed = int(str(value).strip())
    except ValueError as exc:
        raise ConfigError(f"Invalid integer value for {field_name}: {value!r}") from exc
    if parsed < minimum:
        raise ConfigError(f"{field_name} must be >= {minimum}, got {parsed}")
    return parsed


def parse_float(
    value: Any, *, field_name: str, default: float, minimum: float = 0.0
) -> float:
    """Parse a float with lower-bound validation."""
    if value is None or str(value).strip() == "":
        return default
    try:
        parsed = float(str(value).strip())
    except ValueError as exc:
        raise ConfigError(f"Invalid float value for {field_name}: {value!r}") from exc
    if parsed < minimum:
        raise ConfigError(f"{field_name} must be >= {minimum}, got {parsed}")
    return parsed


def validate_camera_code(camera_code: str) -> str:
    """Validate cameraCode against AquaCare's canonical regex."""
    if not isinstance(camera_code, str) or not CAMERA_CODE_RE.match(camera_code):
        raise ConfigError(
            f"Invalid cameraCode {camera_code!r}: must match {CAMERA_CODE_RE.pattern}"
        )
    return camera_code


def validate_ingest_base_url(
    raw_url: str, *, allow_insecure_rtsp: bool = False
) -> str:
    """Validate and normalize VPS_INGEST_BASE_URL."""
    if not isinstance(raw_url, str) or not raw_url.strip():
        raise ConfigError("VPS_INGEST_BASE_URL is required")

    url = raw_url.strip().rstrip("/")
    parsed = urlsplit(url)
    scheme = parsed.scheme.lower()

    if scheme == "rtsp":
        if not allow_insecure_rtsp:
            raise ConfigError(
                "Insecure rtsp:// ingest URL is rejected by default. "
                "Use rtsps:// or explicitly set ALLOW_INSECURE_RTSP=true for local dev."
            )
    elif scheme != "rtsps":
        raise ConfigError(
            f"Unsupported ingest URL scheme {scheme!r}; expected 'rtsps'"
        )

    if not parsed.hostname:
        raise ConfigError("VPS_INGEST_BASE_URL must include a valid hostname")

    if parsed.username is not None or parsed.password is not None:
        raise ConfigError(
            "VPS_INGEST_BASE_URL must not embed credentials; "
            "credentials are supplied per camera via cameraCode and publishKey"
        )

    if parsed.query or parsed.fragment:
        raise ConfigError("VPS_INGEST_BASE_URL must not contain query or fragment")

    return url


def validate_camera_config(camera: CameraConfig) -> CameraConfig:
    """Validate a single camera configuration."""
    validate_camera_code(camera.camera_code)

    if not isinstance(camera.publish_key, str) or not camera.publish_key.strip():
        raise ConfigError(
            f"Camera {camera.camera_code}: publishKey is required and cannot be empty"
        )
    if "\n" in camera.publish_key or "\r" in camera.publish_key:
        raise ConfigError(
            f"Camera {camera.camera_code}: publishKey must not contain newline characters"
        )

    source_type = (camera.source_type or "auto").strip().lower()
    if source_type not in VALID_SOURCE_TYPES:
        raise ConfigError(
            f"Camera {camera.camera_code}: sourceType must be one of {sorted(VALID_SOURCE_TYPES)}, "
            f"got {camera.source_type!r}"
        )

    source_url = (camera.source_url or "").strip()
    if not source_url:
        raise ConfigError(f"Camera {camera.camera_code}: sourceUrl is required")

    scheme = _extract_url_scheme(source_url)
    if source_type == "rtsp":
        parsed_src = urlsplit(source_url)
        if scheme not in RTSP_SCHEMES or not parsed_src.hostname:
            raise ConfigError(
                f"Camera {camera.camera_code}: RTSP sourceUrl must be a valid rtsp:// or rtsps:// URL"
            )
    elif source_type == "stream":
        parsed_src = urlsplit(source_url)
        if scheme not in SUPPORTED_NETWORK_SCHEMES or not parsed_src.hostname:
            raise ConfigError(
                f"Camera {camera.camera_code}: stream sourceUrl must use a supported scheme "
                f"{sorted(SUPPORTED_NETWORK_SCHEMES)} with a valid hostname"
            )
    elif source_type == "auto":
        if scheme and scheme != "file":
            parsed_src = urlsplit(source_url)
            if scheme not in SUPPORTED_NETWORK_SCHEMES or not parsed_src.hostname:
                raise ConfigError(
                    f"Camera {camera.camera_code}: unsupported sourceUrl scheme {scheme!r}; "
                    f"use a local file path or one of {sorted(SUPPORTED_NETWORK_SCHEMES)}"
                )
    elif source_type == "file":
        if scheme and scheme != "file":
            raise ConfigError(
                f"Camera {camera.camera_code}: file sourceUrl must be a local file path or file:// URI, "
                f"got scheme {scheme!r} (use sourceType='stream' or 'auto' for network URLs)"
            )

    audio_mode = (camera.audio_mode or "auto").strip().lower()
    if audio_mode not in VALID_AUDIO_MODES:
        raise ConfigError(
            f"Camera {camera.camera_code}: audioMode must be one of {sorted(VALID_AUDIO_MODES)}, "
            f"got {camera.audio_mode!r}"
        )

    loop_mode = parse_tri_state(camera.loop, field_name="loop", default="auto")
    realtime_mode = parse_tri_state(camera.realtime, field_name="realtime", default="auto")

    if camera.input_timeout_seconds is not None and camera.input_timeout_seconds < 1:
        raise ConfigError(
            f"Camera {camera.camera_code}: inputTimeoutSeconds must be >= 1"
        )

    return CameraConfig(
        camera_code=camera.camera_code,
        publish_key=camera.publish_key,
        source_type=source_type,
        source_url=source_url,
        audio_mode=audio_mode,
        label=camera.label.strip() if camera.label else "",
        input_timeout_seconds=camera.input_timeout_seconds,
        loop=loop_mode,
        realtime=realtime_mode,
        enabled=camera.enabled,
    )


def expand_env_placeholders(value: Any, env: Mapping[str, str]) -> Any:
    """Recursively expand ${ENV_VAR} and ${ENV_VAR:-default} in JSON structures."""
    if isinstance(value, str):
        def _replace(match: re.Match[str]) -> str:
            var_name = match.group(1)
            default_val = match.group(2)
            env_val = env.get(var_name)
            if env_val is not None and env_val != "":
                return env_val
            if default_val is not None:
                return default_val
            raise ConfigError(
                f"Missing required environment variable referenced in config: ${{{var_name}}}"
            )

        return ENV_VAR_RE.sub(_replace, value)
    if isinstance(value, list):
        return [expand_env_placeholders(item, env) for item in value]
    if isinstance(value, dict):
        return {k: expand_env_placeholders(v, env) for k, v in value.items()}
    return value


def _pick_field(data: Mapping[str, Any], *keys: str, default: Any = None) -> Any:
    for key in keys:
        if key in data and data[key] is not None:
            return data[key]
    return default


def _camera_from_dict(raw: Mapping[str, Any]) -> CameraConfig:
    enabled = parse_bool(
        _pick_field(raw, "enabled", default=True),
        field_name="enabled",
        default=True,
    )
    timeout_raw = _pick_field(raw, "inputTimeoutSeconds", "input_timeout_seconds")
    timeout_val = (
        parse_int(timeout_raw, field_name="inputTimeoutSeconds", default=10, minimum=1)
        if timeout_raw is not None and str(timeout_raw).strip() != ""
        else None
    )
    return CameraConfig(
        camera_code=str(_pick_field(raw, "cameraCode", "camera_code", default="")).strip(),
        publish_key=str(_pick_field(raw, "publishKey", "publish_key", default="")),
        source_type=str(_pick_field(raw, "sourceType", "source_type", default="auto")).strip(),
        source_url=str(_pick_field(raw, "sourceUrl", "source_url", default="")).strip(),
        audio_mode=str(_pick_field(raw, "audioMode", "audio_mode", default="auto")).strip(),
        label=str(_pick_field(raw, "label", default="")).strip(),
        input_timeout_seconds=timeout_val,
        loop=parse_tri_state(_pick_field(raw, "loop", default="auto"), field_name="loop"),
        realtime=parse_tri_state(
            _pick_field(raw, "realtime", default="auto"), field_name="realtime"
        ),
        enabled=enabled,
    )


def _load_cameras_from_env(env: Mapping[str, str]) -> list[CameraConfig]:
    """Load camera definitions from CAMERA_<N>_* or single-camera CAMERA_* env vars."""
    indexed_groups: dict[int, dict[str, str]] = {}
    for key, value in env.items():
        match = INDEXED_CAMERA_ENV_RE.match(key)
        if match:
            idx = int(match.group(1))
            field = match.group(2)
            indexed_groups.setdefault(idx, {})[field] = value

    cameras: list[CameraConfig] = []
    if indexed_groups:
        for idx in sorted(indexed_groups):
            group = indexed_groups[idx]
            if not any(v.strip() for v in group.values()):
                continue
            enabled = parse_bool(
                group.get("ENABLED"),
                field_name=f"CAMERA_{idx}_ENABLED",
                default=True,
            )
            if not enabled:
                continue
            timeout_raw = group.get("INPUT_TIMEOUT_SECONDS")
            timeout_val = (
                parse_int(
                    timeout_raw,
                    field_name=f"CAMERA_{idx}_INPUT_TIMEOUT_SECONDS",
                    default=10,
                    minimum=1,
                )
                if timeout_raw is not None and timeout_raw.strip() != ""
                else None
            )
            cameras.append(
                CameraConfig(
                    camera_code=group.get("CODE", "").strip(),
                    publish_key=group.get("PUBLISH_KEY", ""),
                    source_type=group.get("SOURCE_TYPE", "auto").strip() or "auto",
                    source_url=group.get("SOURCE_URL", "").strip(),
                    audio_mode=group.get("AUDIO_MODE", "auto").strip() or "auto",
                    label=group.get("LABEL", "").strip(),
                    input_timeout_seconds=timeout_val,
                    loop=parse_tri_state(
                        group.get("LOOP"),
                        field_name=f"CAMERA_{idx}_LOOP",
                        default="auto",
                    ),
                    realtime=parse_tri_state(
                        group.get("REALTIME"),
                        field_name=f"CAMERA_{idx}_REALTIME",
                        default="auto",
                    ),
                    enabled=True,
                )
            )
        return cameras

    if any(
        env.get(k, "").strip()
        for k in ("CAMERA_CODE", "CAMERA_PUBLISH_KEY", "CAMERA_SOURCE_URL")
    ):
        timeout_raw = env.get("CAMERA_INPUT_TIMEOUT_SECONDS")
        timeout_val = (
            parse_int(
                timeout_raw,
                field_name="CAMERA_INPUT_TIMEOUT_SECONDS",
                default=10,
                minimum=1,
            )
            if timeout_raw is not None and timeout_raw.strip() != ""
            else None
        )
        cameras.append(
            CameraConfig(
                camera_code=env.get("CAMERA_CODE", "").strip(),
                publish_key=env.get("CAMERA_PUBLISH_KEY", ""),
                source_type=env.get("CAMERA_SOURCE_TYPE", "auto").strip() or "auto",
                source_url=env.get("CAMERA_SOURCE_URL", "").strip(),
                audio_mode=env.get("CAMERA_AUDIO_MODE", "auto").strip() or "auto",
                label=env.get("CAMERA_LABEL", "").strip(),
                input_timeout_seconds=timeout_val,
                loop=parse_tri_state(
                    env.get("CAMERA_LOOP"),
                    field_name="CAMERA_LOOP",
                    default="auto",
                ),
                realtime=parse_tri_state(
                    env.get("CAMERA_REALTIME"),
                    field_name="CAMERA_REALTIME",
                    default="auto",
                ),
                enabled=True,
            )
        )
    return cameras


def load_config(
    env: Mapping[str, str] | None = None,
) -> tuple[RelaySettings, list[CameraConfig]]:
    """Load and validate RelaySettings and CameraConfig list from JSON file or env."""
    source_env = os.environ if env is None else env

    config_file_raw = source_env.get("CAMERAS_CONFIG_FILE", "").strip()
    json_root: dict[str, Any] = {}
    raw_cameras: list[CameraConfig] = []

    if config_file_raw:
        config_path = Path(config_file_raw)
        if not config_path.is_file():
            raise ConfigError(f"CAMERAS_CONFIG_FILE not found: {config_file_raw}")
        try:
            parsed_json = json.loads(config_path.read_text(encoding="utf-8"))
        except json.JSONDecodeError as exc:
            raise ConfigError(f"Invalid JSON in {config_file_raw}: {exc}") from exc

        expanded = expand_env_placeholders(parsed_json, source_env)
        if isinstance(expanded, list):
            camera_items = expanded
        elif isinstance(expanded, dict):
            json_root = expanded
            camera_items = expanded.get("cameras")
            if not isinstance(camera_items, list):
                raise ConfigError(
                    f"JSON config {config_file_raw} must contain a 'cameras' list"
                )
        else:
            raise ConfigError(
                f"JSON config {config_file_raw} must be an object or array"
            )

        for idx, item in enumerate(camera_items):
            if not isinstance(item, dict):
                raise ConfigError(
                    f"Camera entry at index {idx} in {config_file_raw} must be an object"
                )
            cam = _camera_from_dict(item)
            if cam.enabled:
                raw_cameras.append(cam)
    else:
        raw_cameras = _load_cameras_from_env(source_env)

    allow_insecure = parse_bool(
        source_env.get("ALLOW_INSECURE_RTSP", json_root.get("allowInsecureRtsp")),
        field_name="ALLOW_INSECURE_RTSP",
        default=False,
    )
    ingest_raw = (
        source_env.get("VPS_INGEST_BASE_URL", "").strip()
        or str(json_root.get("ingestBaseUrl", "")).strip()
    )
    ingest_base_url = validate_ingest_base_url(
        ingest_raw, allow_insecure_rtsp=allow_insecure
    )

    tls_verify = parse_bool(
        source_env.get("TLS_VERIFY", json_root.get("tlsVerify")),
        field_name="TLS_VERIFY",
        default=True,
    )
    tls_ca_file_raw = (
        source_env.get("TLS_CA_FILE", "").strip()
        or str(json_root.get("tlsCaFile", "") or "").strip()
    )
    tls_ca_file = tls_ca_file_raw or None

    input_timeout_seconds = parse_int(
        source_env.get("INPUT_TIMEOUT_SECONDS", json_root.get("inputTimeoutSeconds")),
        field_name="INPUT_TIMEOUT_SECONDS",
        default=10,
        minimum=1,
    )
    reconnect_initial_seconds = parse_float(
        source_env.get(
            "RECONNECT_INITIAL_SECONDS", json_root.get("reconnectInitialSeconds")
        ),
        field_name="RECONNECT_INITIAL_SECONDS",
        default=2.0,
        minimum=0.1,
    )
    reconnect_max_seconds = parse_float(
        source_env.get("RECONNECT_MAX_SECONDS", json_root.get("reconnectMaxSeconds")),
        field_name="RECONNECT_MAX_SECONDS",
        default=30.0,
        minimum=reconnect_initial_seconds,
    )
    stable_session_seconds = parse_float(
        source_env.get("STABLE_SESSION_SECONDS", json_root.get("stableSessionSeconds")),
        field_name="STABLE_SESSION_SECONDS",
        default=30.0,
        minimum=0.0,
    )
    stall_timeout_seconds = parse_float(
        source_env.get("STALL_TIMEOUT_SECONDS", json_root.get("stallTimeoutSeconds")),
        field_name="STALL_TIMEOUT_SECONDS",
        default=60.0,
        minimum=0.0,
    )
    ffmpeg_bin = source_env.get("FFMPEG_BIN", "ffmpeg").strip() or "ffmpeg"
    heartbeat_file = (
        source_env.get("HEARTBEAT_FILE", "/tmp/relay-healthy").strip()
        or "/tmp/relay-healthy"
    )
    heartbeat_interval_seconds = parse_float(
        source_env.get("HEARTBEAT_INTERVAL_SECONDS"),
        field_name="HEARTBEAT_INTERVAL_SECONDS",
        default=5.0,
        minimum=0.5,
    )
    log_level = source_env.get("LOG_LEVEL", "INFO").strip().upper() or "INFO"

    if not raw_cameras:
        raise ConfigError(
            "No active cameras configured. Set CAMERAS_CONFIG_FILE or "
            "CAMERA_1_* / CAMERA_* environment variables."
        )

    validated_cameras: list[CameraConfig] = []
    seen_codes: set[str] = set()
    for cam in raw_cameras:
        validated = validate_camera_config(cam)
        if validated.camera_code in seen_codes:
            raise ConfigError(f"Duplicate cameraCode in config: {validated.camera_code}")
        seen_codes.add(validated.camera_code)
        validated_cameras.append(validated)

    settings = RelaySettings(
        ingest_base_url=ingest_base_url,
        tls_verify=tls_verify,
        tls_ca_file=tls_ca_file,
        allow_insecure_rtsp=allow_insecure,
        input_timeout_seconds=input_timeout_seconds,
        reconnect_initial_seconds=reconnect_initial_seconds,
        reconnect_max_seconds=reconnect_max_seconds,
        stable_session_seconds=stable_session_seconds,
        stall_timeout_seconds=stall_timeout_seconds,
        ffmpeg_bin=ffmpeg_bin,
        heartbeat_file=heartbeat_file,
        heartbeat_interval_seconds=heartbeat_interval_seconds,
        log_level=log_level,
    )
    return settings, validated_cameras


def extract_secrets(cameras: Sequence[CameraConfig]) -> list[str]:
    """Collect all sensitive tokens (publishKeys and source URL credentials) for redaction."""
    secrets: set[str] = set()
    for cam in cameras:
        if cam.publish_key:
            secrets.add(cam.publish_key)
            secrets.add(quote(cam.publish_key, safe=""))
        if cam.source_url and _extract_url_scheme(cam.source_url) in SUPPORTED_NETWORK_SCHEMES:
            parsed = urlsplit(cam.source_url)
            if parsed.password:
                for candidate in (
                    parsed.password,
                    unquote(parsed.password),
                    quote(parsed.password, safe=""),
                ):
                    if len(candidate) >= 4:
                        secrets.add(candidate)
            for match in SENSITIVE_QUERY_RE.finditer(cam.source_url):
                val = match.group(2)
                for candidate in (val, unquote(val)):
                    if len(candidate) >= 4:
                        secrets.add(candidate)
    return sorted((s for s in secrets if s), key=len, reverse=True)


def redact_secrets(text: str, secrets: Sequence[str] = ()) -> str:
    """Mask URL credentials, sensitive query params, and configured secrets in log text."""
    if not text:
        return text

    redacted = CREDENTIAL_URL_RE.sub(r"\1***:***@", text)
    redacted = SENSITIVE_QUERY_RE.sub(r"\1***", redacted)

    expanded_secrets: set[str] = set()
    for secret in secrets:
        if not secret:
            continue
        expanded_secrets.add(secret)
        expanded_secrets.add(quote(secret, safe=""))

    for secret in sorted(expanded_secrets, key=len, reverse=True):
        if secret and secret != "***":
            redacted = redacted.replace(secret, "***")

    # Run URL credential redaction again in case a secret containing '/' was
    # replaced above and left 'scheme://<user>:***@host' exposed.
    redacted = CREDENTIAL_URL_RE.sub(r"\1***:***@", redacted)
    redacted = SENSITIVE_QUERY_RE.sub(r"\1***", redacted)
    return redacted


class RedactingFilter(logging.Filter):
    """Logging filter that guarantees credentials never appear in emitted logs."""

    def __init__(self, secrets: Sequence[str]) -> None:
        super().__init__()
        self._secrets = tuple(secrets)

    def filter(self, record: logging.LogRecord) -> bool:
        rendered = record.getMessage()
        record.msg = redact_secrets(rendered, self._secrets)
        record.args = ()
        if record.exc_text:
            record.exc_text = redact_secrets(record.exc_text, self._secrets)
        return True


def build_destination_url(settings: RelaySettings, camera: CameraConfig) -> str:
    """Build the authenticated outbound RTSPS/RTSP destination URL for a camera."""
    validate_camera_code(camera.camera_code)
    normalized_base = validate_ingest_base_url(
        settings.ingest_base_url, allow_insecure_rtsp=settings.allow_insecure_rtsp
    )
    parsed = urlsplit(normalized_base)
    host = parsed.hostname or ""
    if ":" in host and not host.startswith("["):
        host = f"[{host}]"
    port_part = f":{parsed.port}" if parsed.port else ""
    base_path = parsed.path.rstrip("/")

    encoded_code = quote(camera.camera_code, safe="")
    encoded_key = quote(camera.publish_key, safe="")
    return (
        f"{parsed.scheme.lower()}://{encoded_code}:{encoded_key}"
        f"@{host}{port_part}{base_path}/cameras/{encoded_code}"
    )


def build_safe_destination_label(settings: RelaySettings, camera: CameraConfig) -> str:
    """Build a credential-free display target for logs."""
    parsed = urlsplit(settings.ingest_base_url.rstrip("/"))
    host = parsed.hostname or ""
    if ":" in host and not host.startswith("["):
        host = f"[{host}]"
    port_part = f":{parsed.port}" if parsed.port else ""
    base_path = parsed.path.rstrip("/")
    return f"{parsed.scheme.lower()}://{host}{port_part}{base_path}/cameras/{camera.camera_code}"


def build_ffmpeg_command(settings: RelaySettings, camera: CameraConfig) -> list[str]:
    """Construct the FFmpeg command line for stream-copy outbound push."""
    validated_camera = validate_camera_config(camera)
    destination_url = build_destination_url(settings, validated_camera)
    dest_scheme = urlsplit(destination_url).scheme.lower()
    source_kind = resolve_source_kind(validated_camera.source_type, validated_camera.source_url)
    source_scheme = _extract_url_scheme(validated_camera.source_url)
    source_ext = _extract_source_extension(validated_camera.source_url)

    timeout_seconds = (
        validated_camera.input_timeout_seconds
        if validated_camera.input_timeout_seconds is not None
        else settings.input_timeout_seconds
    )
    timeout_microseconds = timeout_seconds * 1_000_000

    cmd: list[str] = [
        settings.ffmpeg_bin,
        "-hide_banner",
        "-nostdin",
        "-loglevel",
        "warning",
        "-stats",
        "-stats_period",
        "5",
    ]

    if source_kind == "rtsp":
        cmd.extend(
            [
                "-rtsp_transport",
                "tcp",
                "-timeout",
                str(timeout_microseconds),
                "-i",
                validated_camera.source_url,
            ]
        )
    elif source_kind == "stream":
        if source_scheme in RW_TIMEOUT_SCHEMES:
            cmd.extend(["-rw_timeout", str(timeout_microseconds)])
        use_realtime = (
            validated_camera.realtime == "true"
            or (
                validated_camera.realtime == "auto"
                and source_scheme in HTTP_SCHEMES
                and source_ext in FINITE_HTTP_EXTENSIONS
            )
        )
        use_loop = (
            validated_camera.loop == "true"
            or (
                validated_camera.loop == "auto"
                and source_scheme in HTTP_SCHEMES
                and source_ext in FINITE_HTTP_EXTENSIONS
            )
        )
        if use_realtime:
            cmd.append("-re")
        if use_loop:
            cmd.extend(["-stream_loop", "-1"])
        cmd.extend(["-i", validated_camera.source_url])
    else:
        local_path = resolve_local_file_path(validated_camera.source_url)
        use_realtime = validated_camera.realtime != "false"
        use_loop = validated_camera.loop == "true" or (
            validated_camera.loop == "auto"
            and source_ext not in NON_LOOPING_MANIFEST_EXTENSIONS
        )
        if use_realtime:
            cmd.append("-re")
        if use_loop:
            cmd.extend(["-stream_loop", "-1"])
        cmd.extend(["-i", local_path])

    effective_audio_mode = validated_camera.audio_mode
    if effective_audio_mode == "auto":
        if source_ext in ADTS_AUDIO_EXTENSIONS:
            # MPEG-TS/HLS ADTS AAC lacks global headers required by FFmpeg's RTSP muxer;
            # drop audio by default so video stays pure -c:v copy with zero re-encoding.
            effective_audio_mode = "none"
        else:
            effective_audio_mode = "copy"

    cmd.extend(["-map", "0:v:0"])
    if effective_audio_mode == "none":
        cmd.extend(["-c:v", "copy", "-an"])
    elif effective_audio_mode == "aac":
        cmd.extend(["-map", "0:a:0?", "-c:v", "copy", "-c:a", "aac"])
    else:
        cmd.extend(["-map", "0:a:0?", "-c", "copy"])

    cmd.extend(["-f", "rtsp", "-rtsp_transport", "tcp"])

    if dest_scheme == "rtsps":
        cmd.extend(["-tls_verify", "1" if settings.tls_verify else "0"])
        if settings.tls_ca_file:
            cmd.extend(["-ca_file", settings.tls_ca_file])

    cmd.append(destination_url)
    return cmd


def compute_backoff(
    attempt: int,
    *,
    initial_seconds: float = 2.0,
    max_seconds: float = 30.0,
    multiplier: float = 2.0,
    jitter_ratio: float = 0.2,
    rng: Callable[[], float] | None = None,
) -> float:
    """Compute bounded exponential backoff delay with optional jitter."""
    exponent = max(0, attempt - 1)
    base = min(max_seconds, initial_seconds * (multiplier**exponent))
    if jitter_ratio <= 0:
        return base
    rand_fn = random.random if rng is None else rng
    jitter = (rand_fn() * 2.0 - 1.0) * (base * jitter_ratio)
    return max(0.1, min(max_seconds, base + jitter))


def _terminate_process(proc: Any, grace_seconds: float = 5.0) -> None:
    """Terminate a child FFmpeg process gracefully, falling back to kill."""
    if proc.poll() is not None:
        return
    try:
        proc.terminate()
    except OSError:
        return
    try:
        proc.wait(timeout=grace_seconds)
    except subprocess.TimeoutExpired:
        try:
            proc.kill()
            proc.wait(timeout=2.0)
        except (OSError, subprocess.TimeoutExpired):
            pass


def _stream_stderr(
    stream: Any,
    *,
    camera_code: str,
    secrets: Sequence[str],
    logger: logging.Logger,
    on_activity: Callable[[], None],
) -> None:
    """Read FFmpeg stderr chunks (handling CR and LF), updating watchdog & logging safely."""
    buffer = ""
    try:
        read_fn = getattr(stream, "read1", None)
        if read_fn is None:
            read_fn = getattr(stream, "read", None)
        while True:
            if read_fn is not None:
                chunk = read_fn(1024)
            else:
                chunk = stream.readline()
            if not chunk:
                break
            on_activity()
            if isinstance(chunk, bytes):
                text = chunk.decode("utf-8", errors="replace")
            else:
                text = str(chunk)
            buffer += text
            while "\n" in buffer or "\r" in buffer:
                idx_n = buffer.find("\n")
                idx_r = buffer.find("\r")
                indices = [i for i in (idx_n, idx_r) if i != -1]
                split_idx = min(indices)
                line = buffer[:split_idx].strip()
                buffer = buffer[split_idx + 1 :]
                if not line:
                    continue
                safe_line = redact_secrets(line, secrets)
                if FFMPEG_STATS_LINE_RE.match(safe_line):
                    logger.debug("[%s] ffmpeg: %s", camera_code, safe_line)
                else:
                    logger.warning("[%s] ffmpeg: %s", camera_code, safe_line)
        trailing = buffer.strip()
        if trailing:
            on_activity()
            safe_line = redact_secrets(trailing, secrets)
            if FFMPEG_STATS_LINE_RE.match(safe_line):
                logger.debug("[%s] ffmpeg: %s", camera_code, safe_line)
            else:
                logger.warning("[%s] ffmpeg: %s", camera_code, safe_line)
    except Exception as exc:  # pragma: no cover - defensive guard for closed pipe
        logger.debug("[%s] stderr reader stopped: %s", camera_code, exc)


class CameraWorker:
    """Isolated supervisor worker managing one camera's FFmpeg relay lifecycle."""

    def __init__(
        self,
        settings: RelaySettings,
        camera: CameraConfig,
        secrets: Sequence[str],
        stop_event: threading.Event,
        *,
        logger: logging.Logger | None = None,
        popen_factory: Callable[..., Any] = subprocess.Popen,
        monotonic_fn: Callable[[], float] = time.monotonic,
        rng: Callable[[], float] | None = None,
        poll_interval_seconds: float = 0.25,
    ) -> None:
        self.settings = settings
        self.camera = camera
        self.secrets = tuple(secrets)
        self.stop_event = stop_event
        self.logger = logger or logging.getLogger("aquacare.camera_relay")
        self.popen_factory = popen_factory
        self.monotonic_fn = monotonic_fn
        self.rng = rng
        self.poll_interval_seconds = poll_interval_seconds
        self.thread = threading.Thread(
            target=self.run,
            name=f"cam-{camera.camera_code}",
            daemon=True,
        )
        self.attempts = 0
        self.consecutive_failures = 0
        self.last_backoff_seconds: float | None = None

    def start(self) -> None:
        self.thread.start()

    def join(self, timeout: float | None = None) -> None:
        self.thread.join(timeout=timeout)

    def is_alive(self) -> bool:
        return self.thread.is_alive()

    def run(self) -> None:
        code = self.camera.camera_code
        target_label = build_safe_destination_label(self.settings, self.camera)
        source_display = redact_secrets(self.camera.source_url, self.secrets)
        self.logger.info(
            "[%s] Worker started (type=%s, audio=%s, source=%s -> %s)",
            code,
            self.camera.source_type,
            self.camera.audio_mode,
            source_display,
            target_label,
        )

        while not self.stop_event.is_set():
            self.attempts += 1
            start_ts = self.monotonic_fn()
            proc = None
            stderr_thread: threading.Thread | None = None
            stalled = False

            try:
                source_kind = resolve_source_kind(
                    self.camera.source_type, self.camera.source_url
                )
                local_path = (
                    resolve_local_file_path(self.camera.source_url)
                    if source_kind == "file"
                    else ""
                )
                if source_kind == "file" and not os.path.isfile(local_path):
                    self.logger.error(
                        "[%s] Source video file not found: %s",
                        code,
                        source_display,
                    )
                    exit_code: int | None = -2
                else:
                    cmd = build_ffmpeg_command(self.settings, self.camera)
                    self.logger.info(
                        "[%s] Launching FFmpeg (attempt=%d) -> %s",
                        code,
                        self.attempts,
                        target_label,
                    )
                    popen_kwargs: dict[str, Any] = {
                        "stdin": subprocess.DEVNULL,
                        "stdout": subprocess.DEVNULL,
                        "stderr": subprocess.PIPE,
                        "bufsize": 0,
                    }
                    try:
                        proc = self.popen_factory(cmd, **popen_kwargs)
                    except TypeError:
                        popen_kwargs.pop("bufsize", None)
                        proc = self.popen_factory(cmd, **popen_kwargs)

                    last_activity = [start_ts]
                    activity_lock = threading.Lock()

                    def _mark_activity() -> None:
                        with activity_lock:
                            last_activity[0] = self.monotonic_fn()

                    if getattr(proc, "stderr", None) is not None:
                        stderr_thread = threading.Thread(
                            target=_stream_stderr,
                            kwargs={
                                "stream": proc.stderr,
                                "camera_code": code,
                                "secrets": self.secrets,
                                "logger": self.logger,
                                "on_activity": _mark_activity,
                            },
                            name=f"stderr-{code}",
                            daemon=True,
                        )
                        stderr_thread.start()

                    while True:
                        exit_code = proc.poll()
                        if exit_code is not None:
                            break
                        if self.stop_event.is_set():
                            self.logger.info(
                                "[%s] Stopping FFmpeg cleanly on shutdown", code
                            )
                            _terminate_process(proc)
                            exit_code = proc.poll()
                            break

                        if self.settings.stall_timeout_seconds > 0:
                            with activity_lock:
                                idle_seconds = self.monotonic_fn() - last_activity[0]
                            if idle_seconds > self.settings.stall_timeout_seconds:
                                stalled = True
                                self.logger.warning(
                                    "[%s] FFmpeg stalled for %.1fs (> %.1fs); terminating to reconnect",
                                    code,
                                    idle_seconds,
                                    self.settings.stall_timeout_seconds,
                                )
                                _terminate_process(proc)
                                exit_code = proc.poll()
                                break

                        self.stop_event.wait(self.poll_interval_seconds)

                    if stderr_thread is not None:
                        stderr_thread.join(timeout=2.0)

            except Exception as exc:
                self.logger.error(
                    "[%s] Worker error: %s",
                    code,
                    redact_secrets(str(exc), self.secrets),
                )
                if proc is not None:
                    _terminate_process(proc)
                exit_code = -1
            finally:
                if proc is not None and getattr(proc, "stderr", None) is not None:
                    try:
                        proc.stderr.close()
                    except OSError:
                        pass

            if self.stop_event.is_set():
                break

            duration = max(0.0, self.monotonic_fn() - start_ts)
            if duration >= self.settings.stable_session_seconds and not stalled:
                if self.consecutive_failures > 0:
                    self.logger.info(
                        "[%s] Session ran stably for %.1fs; resetting reconnect backoff",
                        code,
                        duration,
                    )
                self.consecutive_failures = 0

            self.consecutive_failures += 1
            delay = compute_backoff(
                self.consecutive_failures,
                initial_seconds=self.settings.reconnect_initial_seconds,
                max_seconds=self.settings.reconnect_max_seconds,
                multiplier=self.settings.reconnect_multiplier,
                jitter_ratio=self.settings.reconnect_jitter_ratio,
                rng=self.rng,
            )
            self.last_backoff_seconds = delay

            self.logger.warning(
                "[%s] Stream ended (exit=%s, duration=%.1fs, stalled=%s). "
                "Reconnecting in %.1fs (failure #%d)",
                code,
                exit_code,
                duration,
                stalled,
                delay,
                self.consecutive_failures,
            )
            self.stop_event.wait(delay)

        self.logger.info("[%s] Worker stopped", code)


class RelaySupervisor:
    """Top-level coordinator managing all camera workers and health heartbeat."""

    def __init__(
        self,
        settings: RelaySettings,
        cameras: Sequence[CameraConfig],
        *,
        logger: logging.Logger | None = None,
        popen_factory: Callable[..., Any] = subprocess.Popen,
        monotonic_fn: Callable[[], float] = time.monotonic,
        rng: Callable[[], float] | None = None,
        poll_interval_seconds: float = 0.25,
    ) -> None:
        self.settings = settings
        self.cameras = list(cameras)
        self.secrets = extract_secrets(self.cameras)
        self.stop_event = threading.Event()
        self.logger = logger or configure_logging(settings.log_level, self.secrets)
        self.workers = [
            CameraWorker(
                settings=settings,
                camera=cam,
                secrets=self.secrets,
                stop_event=self.stop_event,
                logger=self.logger,
                popen_factory=popen_factory,
                monotonic_fn=monotonic_fn,
                rng=rng,
                poll_interval_seconds=poll_interval_seconds,
            )
            for cam in self.cameras
        ]

    def write_heartbeat(self) -> None:
        heartbeat_path = Path(self.settings.heartbeat_file)
        try:
            heartbeat_path.parent.mkdir(parents=True, exist_ok=True)
            alive_count = sum(1 for w in self.workers if w.is_alive())
            payload = f"{int(time.time())} workers={alive_count}/{len(self.workers)}\n"
            heartbeat_path.write_text(payload, encoding="utf-8")
        except OSError as exc:
            self.logger.warning("Failed to update heartbeat file: %s", exc)

    def remove_heartbeat(self) -> None:
        try:
            Path(self.settings.heartbeat_file).unlink(missing_ok=True)
        except OSError:
            pass

    def stop(self) -> None:
        self.stop_event.set()

    def run(self) -> int:
        self.logger.info(
            "Starting AquaCare Edge Camera Relay with %d camera(s) -> %s (tls_verify=%s)",
            len(self.workers),
            redact_secrets(self.settings.ingest_base_url, self.secrets),
            self.settings.tls_verify,
        )
        for worker in self.workers:
            worker.start()

        try:
            while not self.stop_event.is_set():
                if not any(w.is_alive() for w in self.workers):
                    self.logger.error("All camera workers exited unexpectedly")
                    return 1
                self.write_heartbeat()
                self.stop_event.wait(self.settings.heartbeat_interval_seconds)
        finally:
            self.stop_event.set()
            for worker in self.workers:
                worker.join(timeout=10.0)
            self.remove_heartbeat()
            self.logger.info("AquaCare Edge Camera Relay shut down cleanly")

        return 0


def configure_logging(level_name: str, secrets: Sequence[str]) -> logging.Logger:
    """Configure stdout logger with mandatory secret redaction."""
    level = getattr(logging, level_name.upper(), logging.INFO)
    logger = logging.getLogger("aquacare.camera_relay")
    logger.setLevel(level)
    logger.propagate = False
    logger.handlers.clear()

    handler = logging.StreamHandler(sys.stdout)
    handler.setLevel(level)
    handler.setFormatter(
        logging.Formatter(
            fmt="%(asctime)s %(levelname)s %(message)s",
            datefmt="%Y-%m-%dT%H:%M:%S%z",
        )
    )
    handler.addFilter(RedactingFilter(secrets))
    logger.addHandler(handler)
    return logger


def main(env: Mapping[str, str] | None = None) -> int:
    try:
        settings, cameras = load_config(env)
    except ConfigError as exc:
        print(f"Configuration error: {exc}", file=sys.stderr)
        return 2

    secrets = extract_secrets(cameras)
    logger = configure_logging(settings.log_level, secrets)
    supervisor = RelaySupervisor(settings, cameras, logger=logger)

    def _handle_signal(signum: int, _frame: Any) -> None:
        logger.info("Received signal %s; initiating graceful shutdown", signum)
        supervisor.stop()

    signal.signal(signal.SIGTERM, _handle_signal)
    signal.signal(signal.SIGINT, _handle_signal)
    return supervisor.run()


if __name__ == "__main__":
    sys.exit(main())
