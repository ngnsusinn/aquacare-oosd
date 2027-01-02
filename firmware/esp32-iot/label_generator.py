#!/usr/bin/env python3
"""AquaCare ESP32-S3 printable device sticker label generator (S4-15 / OOP-53).

Zero external third-party dependencies (Python 3 standard library only).
Includes a standards-compliant ISO/IEC 18004 QR Code encoder (Byte mode,
Error Correction Level M, Versions 1..10) and renders print-ready 90mm x 60mm
SVG and printable HTML stickers.

CLI usage:
    python label_generator.py --mac 44:1B:F6:FD:CA:24 \\
        [--url https://app.aquacare.vn/activate] \\
        [--password <pass> | --password-stdin] \\
        [--format svg|html] \\
        [--output <path>]
"""

from __future__ import annotations

import argparse
from dataclasses import dataclass
import getpass
import html
from pathlib import Path
import re
import sys
from typing import Sequence
from urllib.parse import parse_qsl, urlsplit, urlunsplit

DEFAULT_ACTIVATION_URL = "https://app.aquacare.vn/activate"
SOFTAP_SSID_PREFIX = "AquaCare-Setup-"
QR_QUIET_ZONE = 4

# ---------------------------------------------------------------------------
# ISO/IEC 18004 QR Code Encoder (Byte Mode, ECC Level M, Versions 1..10)
# ---------------------------------------------------------------------------

# GF(256) with primitive polynomial x^8 + x^4 + x^3 + x^2 + 1 (0x11D)
_GF_EXP = [0] * 512
_GF_LOG = [0] * 256
_x = 1
for _i in range(255):
    _GF_EXP[_i] = _x
    _GF_LOG[_x] = _i
    _x <<= 1
    if _x & 0x100:
        _x ^= 0x11D
for _i in range(255, 512):
    _GF_EXP[_i] = _GF_EXP[_i - 255]

_RS_GEN_CACHE: dict[int, tuple[int, ...]] = {}


def _gf_mul(a: int, b: int) -> int:
    if a == 0 or b == 0:
        return 0
    return _GF_EXP[_GF_LOG[a] + _GF_LOG[b]]


def _rs_generator_poly(degree: int) -> tuple[int, ...]:
    cached = _RS_GEN_CACHE.get(degree)
    if cached is not None:
        return cached
    poly = [1]
    for i in range(degree):
        root = _GF_EXP[i]
        next_poly = [0] * (len(poly) + 1)
        for j, coeff in enumerate(poly):
            next_poly[j] ^= coeff
            next_poly[j + 1] ^= _gf_mul(coeff, root)
        poly = next_poly
    result = tuple(poly)
    _RS_GEN_CACHE[degree] = result
    return result


def _rs_compute_ecc(data: Sequence[int], ec_len: int) -> list[int]:
    """Compute Reed-Solomon error correction codewords in GF(256)."""
    gen = _rs_generator_poly(ec_len)
    rem = [0] * ec_len
    for byte in data:
        factor = byte ^ rem[0]
        rem = rem[1:] + [0]
        if factor != 0:
            for j in range(ec_len):
                rem[j] ^= _gf_mul(gen[j + 1], factor)
    return rem


@dataclass(frozen=True)
class _QrVersionSpec:
    version: int
    total_data_codewords: int
    ec_per_block: int
    g1_blocks: int
    g1_data_len: int
    g2_blocks: int
    g2_data_len: int
    remainder_bits: int
    alignment_centers: tuple[int, ...]

    @property
    def size(self) -> int:
        return 17 + 4 * self.version

    @property
    def char_count_bits(self) -> int:
        # ISO/IEC 18004 Table 3: Byte mode uses 8 bits for V1..9, 16 bits for V10..26
        return 8 if self.version <= 9 else 16

    @property
    def max_byte_payload(self) -> int:
        # 4-bit mode indicator + char_count_bits overhead
        return (self.total_data_codewords * 8 - 4 - self.char_count_bits) // 8


# ISO/IEC 18004 Table 7, Table 9, and Annex E Table E.1 (ECC Level M, V1..V10)
_QR_M_SPECS: tuple[_QrVersionSpec, ...] = (
    _QrVersionSpec(1, 16, 10, 1, 16, 0, 0, 0, ()),
    _QrVersionSpec(2, 28, 16, 1, 28, 0, 0, 7, (6, 18)),
    _QrVersionSpec(3, 44, 26, 1, 44, 0, 0, 7, (6, 22)),
    _QrVersionSpec(4, 64, 18, 2, 32, 0, 0, 7, (6, 26)),
    _QrVersionSpec(5, 86, 24, 2, 43, 0, 0, 7, (6, 30)),
    _QrVersionSpec(6, 108, 16, 4, 27, 0, 0, 7, (6, 34)),
    _QrVersionSpec(7, 124, 18, 4, 31, 0, 0, 0, (6, 22, 38)),
    _QrVersionSpec(8, 154, 22, 2, 38, 2, 39, 0, (6, 24, 42)),
    _QrVersionSpec(9, 182, 22, 3, 36, 2, 37, 0, (6, 26, 46)),
    _QrVersionSpec(10, 216, 26, 4, 43, 1, 44, 0, (6, 28, 50)),
)

# ECC Level M format indicator bits = 0b00 (ISO/IEC 18004 Table 12)
_EC_LEVEL_M_FORMAT_BITS = 0b00

_FINDER_PENALTY_A = (True, False, True, True, True, False, True, False, False, False, False)
_FINDER_PENALTY_B = (False, False, False, False, True, False, True, True, True, False, True)


def _compute_format_bits(mask_id: int) -> int:
    """Compute 15-bit BCH(15, 5) format info for ECC Level M and mask 0..7."""
    data = (_EC_LEVEL_M_FORMAT_BITS << 3) | (mask_id & 0x07)
    rem = data << 10
    for bit_pos in range(14, 9, -1):
        if (rem >> bit_pos) & 1:
            rem ^= 0x537 << (bit_pos - 10)
    return ((data << 10) | rem) ^ 0x5412


def _compute_version_bits(version: int) -> int:
    """Compute 18-bit BCH(18, 6) version info for QR Versions 7..40."""
    rem = version << 12
    for bit_pos in range(17, 11, -1):
        if (rem >> bit_pos) & 1:
            rem ^= 0x1F25 << (bit_pos - 12)
    return (version << 12) | rem


def _mask_condition(mask_id: int, row: int, col: int) -> bool:
    if mask_id == 0:
        return (row + col) % 2 == 0
    if mask_id == 1:
        return row % 2 == 0
    if mask_id == 2:
        return col % 3 == 0
    if mask_id == 3:
        return (row + col) % 3 == 0
    if mask_id == 4:
        return ((row // 2) + (col // 3)) % 2 == 0
    if mask_id == 5:
        return ((row * col) % 2) + ((row * col) % 3) == 0
    if mask_id == 6:
        return (((row * col) % 2) + ((row * col) % 3)) % 2 == 0
    if mask_id == 7:
        return (((row + col) % 2) + ((row * col) % 3)) % 2 == 0
    raise ValueError(f"Unsupported mask id: {mask_id}")


def _select_version_spec(byte_len: int) -> _QrVersionSpec:
    for spec in _QR_M_SPECS:
        if byte_len <= spec.max_byte_payload:
            return spec
    max_cap = _QR_M_SPECS[-1].max_byte_payload
    raise ValueError(
        f"QR payload too long ({byte_len} bytes); maximum supported for "
        f"Versions 1..10 Level M is {max_cap} bytes"
    )


def _encode_data_codewords(payload: bytes, spec: _QrVersionSpec) -> list[int]:
    """Encode payload bytes into padded QR Byte-mode data codewords."""
    bits: list[int] = []

    def append_bits(value: int, count: int) -> None:
        for shift in range(count - 1, -1, -1):
            bits.append((value >> shift) & 1)

    # Mode indicator: Byte mode (0100)
    append_bits(0b0100, 4)
    # Character count indicator (8 bits for V1..9, 16 bits for V10)
    append_bits(len(payload), spec.char_count_bits)
    # Payload bytes
    for b in payload:
        append_bits(b, 8)

    max_bits = spec.total_data_codewords * 8
    # Terminator: up to 4 zero bits
    terminator_len = min(4, max_bits - len(bits))
    bits.extend([0] * terminator_len)
    # Pad to byte boundary
    while len(bits) % 8 != 0:
        bits.append(0)

    codewords: list[int] = []
    for idx in range(0, len(bits), 8):
        byte_val = 0
        for bit in bits[idx : idx + 8]:
            byte_val = (byte_val << 1) | bit
        codewords.append(byte_val)

    # Pad codewords alternating 0xEC and 0x11
    pad_bytes = (0xEC, 0x11)
    pad_idx = 0
    while len(codewords) < spec.total_data_codewords:
        codewords.append(pad_bytes[pad_idx & 1])
        pad_idx += 1

    return codewords


def _interleave_codewords(data_codewords: Sequence[int], spec: _QrVersionSpec) -> list[int]:
    """Split data codewords into RS blocks, compute ECC, and interleave."""
    data_blocks: list[list[int]] = []
    ec_blocks: list[list[int]] = []

    offset = 0
    for _ in range(spec.g1_blocks):
        block = list(data_codewords[offset : offset + spec.g1_data_len])
        offset += spec.g1_data_len
        data_blocks.append(block)
        ec_blocks.append(_rs_compute_ecc(block, spec.ec_per_block))

    for _ in range(spec.g2_blocks):
        block = list(data_codewords[offset : offset + spec.g2_data_len])
        offset += spec.g2_data_len
        data_blocks.append(block)
        ec_blocks.append(_rs_compute_ecc(block, spec.ec_per_block))

    interleaved: list[int] = []
    max_data_len = max(spec.g1_data_len, spec.g2_data_len)
    for i in range(max_data_len):
        for block in data_blocks:
            if i < len(block):
                interleaved.append(block[i])

    for i in range(spec.ec_per_block):
        for ec in ec_blocks:
            interleaved.append(ec[i])

    return interleaved


def _draw_format_bits(modules: list[list[bool]], mask_id: int) -> None:
    size = len(modules)
    bits = _compute_format_bits(mask_id)

    # Copy 1 around top-left finder
    for i in range(6):
        modules[i][8] = bool((bits >> i) & 1)
    modules[7][8] = bool((bits >> 6) & 1)
    modules[8][8] = bool((bits >> 7) & 1)
    modules[8][7] = bool((bits >> 8) & 1)
    for i in range(9, 15):
        modules[8][14 - i] = bool((bits >> i) & 1)

    # Copy 2 across top-right and bottom-left
    for i in range(8):
        modules[8][size - 1 - i] = bool((bits >> i) & 1)
    for i in range(8, 15):
        modules[size - 15 + i][8] = bool((bits >> i) & 1)
    # Dark module (ISO/IEC 18004 Section 8.9)
    modules[size - 8][8] = True


def _build_base_matrix(spec: _QrVersionSpec) -> tuple[list[list[bool]], list[list[bool]]]:
    """Construct QR matrix with all function patterns placed and marked."""
    size = spec.size
    modules = [[False] * size for _ in range(size)]
    is_function = [[False] * size for _ in range(size)]

    def set_fn(r: int, c: int, dark: bool) -> None:
        modules[r][c] = dark
        is_function[r][c] = True

    # Timing patterns (row 6 and col 6)
    for i in range(size):
        dark = (i % 2 == 0)
        set_fn(6, i, dark)
        set_fn(i, 6, dark)

    # Finder patterns (7x7) + 1-module separators
    finder_origins = ((0, 0), (0, size - 7), (size - 7, 0))
    for top, left in finder_origins:
        for dr in range(-1, 8):
            r = top + dr
            if not (0 <= r < size):
                continue
            for dc in range(-1, 8):
                c = left + dc
                if not (0 <= c < size):
                    continue
                in_finder = 0 <= dr <= 6 and 0 <= dc <= 6
                if not in_finder:
                    dark = False
                else:
                    dist = max(abs(dr - 3), abs(dc - 3))
                    dark = dist != 2
                set_fn(r, c, dark)

    # Alignment patterns (5x5), skipping overlaps with the 3 finders
    centers = spec.alignment_centers
    if centers:
        last_idx = len(centers) - 1
        for ri, cr in enumerate(centers):
            for ci, cc in enumerate(centers):
                if (ri == 0 and ci == 0) or (ri == 0 and ci == last_idx) or (ri == last_idx and ci == 0):
                    continue
                for dr in range(-2, 3):
                    for dc in range(-2, 3):
                        dist = max(abs(dr), abs(dc))
                        set_fn(cr + dr, cc + dc, dist != 1)

    # Reserve format info modules + dark module (actual values drawn per mask)
    for i in range(9):
        if i != 6:
            set_fn(8, i, False)
            set_fn(i, 8, False)
    for i in range(8):
        set_fn(8, size - 1 - i, False)
    for i in range(8):
        set_fn(size - 1 - i, 8, i == 7)  # (size - 8, 8) is always dark

    # Version info (Versions 7..10)
    if spec.version >= 7:
        ver_bits = _compute_version_bits(spec.version)
        for i in range(18):
            bit = bool((ver_bits >> i) & 1)
            a = size - 11 + (i % 3)
            b = i // 3
            set_fn(b, a, bit)  # Top-right 6x3
            set_fn(a, b, bit)  # Bottom-left 3x6

    return modules, is_function


def _place_codeword_bits(
    modules: list[list[bool]],
    is_function: list[list[bool]],
    codewords: Sequence[int],
    remainder_bits: int,
) -> None:
    """Place interleaved data+ECC bitstream in standard zigzag order."""
    size = len(modules)
    bitstream: list[bool] = []
    for cw in codewords:
        for shift in range(7, -1, -1):
            bitstream.append(bool((cw >> shift) & 1))
    bitstream.extend([False] * remainder_bits)

    bit_idx = 0
    upward = True
    right = size - 1
    while right >= 1:
        if right == 6:
            right -= 1
        row_range = range(size - 1, -1, -1) if upward else range(size)
        for r in row_range:
            for c in (right, right - 1):
                if not is_function[r][c]:
                    modules[r][c] = bitstream[bit_idx] if bit_idx < len(bitstream) else False
                    bit_idx += 1
        upward = not upward
        right -= 2

    if bit_idx != len(bitstream):
        raise RuntimeError(
            f"QR matrix bit placement mismatch: placed {bit_idx}, expected {len(bitstream)}"
        )


def _evaluate_penalty(modules: list[list[bool]]) -> int:
    """Compute ISO/IEC 18004 Section 8.8.2 4-rule mask evaluation penalty."""
    size = len(modules)
    penalty = 0

    # Rule 1 (N1 = 3): runs of >= 5 identical modules in rows and columns
    for r in range(size):
        row = modules[r]
        run_color = row[0]
        run_len = 1
        for c in range(1, size):
            if row[c] == run_color:
                run_len += 1
            else:
                if run_len >= 5:
                    penalty += 3 + (run_len - 5)
                run_color = row[c]
                run_len = 1
        if run_len >= 5:
            penalty += 3 + (run_len - 5)

    for c in range(size):
        run_color = modules[0][c]
        run_len = 1
        for r in range(1, size):
            if modules[r][c] == run_color:
                run_len += 1
            else:
                if run_len >= 5:
                    penalty += 3 + (run_len - 5)
                run_color = modules[r][c]
                run_len = 1
        if run_len >= 5:
            penalty += 3 + (run_len - 5)

    # Rule 2 (N2 = 3): 2x2 blocks of identical modules
    for r in range(size - 1):
        row0 = modules[r]
        row1 = modules[r + 1]
        for c in range(size - 1):
            color = row0[c]
            if color == row0[c + 1] == row1[c] == row1[c + 1]:
                penalty += 3

    # Rule 3 (N3 = 40): 1:1:3:1:1 finder-like pattern with 4-module light margin
    for r in range(size):
        row_t = tuple(modules[r])
        for c in range(size - 10):
            window = row_t[c : c + 11]
            if window == _FINDER_PENALTY_A or window == _FINDER_PENALTY_B:
                penalty += 40

    for c in range(size):
        col_t = tuple(modules[r][c] for r in range(size))
        for r in range(size - 10):
            window = col_t[r : r + 11]
            if window == _FINDER_PENALTY_A or window == _FINDER_PENALTY_B:
                penalty += 40

    # Rule 4 (N4 = 10): balance of dark vs light modules
    dark = sum(1 for row in modules for cell in row if cell)
    total = size * size
    k = abs(dark * 20 - total * 10) // total
    penalty += k * 10

    return penalty


@dataclass(frozen=True)
class QrCodeSymbol:
    """Encoded ISO/IEC 18004 QR Code matrix with metadata."""

    version: int
    mask_id: int
    modules: tuple[tuple[bool, ...], ...]

    @property
    def size(self) -> int:
        return len(self.modules)


def encode_qr(data: str | bytes) -> QrCodeSymbol:
    """Encode UTF-8 text or raw bytes into an ISO/IEC 18004 QR symbol (ECC M)."""
    payload = data.encode("utf-8") if isinstance(data, str) else bytes(data)
    spec = _select_version_spec(len(payload))
    data_cw = _encode_data_codewords(payload, spec)
    interleaved = _interleave_codewords(data_cw, spec)

    base_modules, is_function = _build_base_matrix(spec)
    _place_codeword_bits(base_modules, is_function, interleaved, spec.remainder_bits)

    size = spec.size
    best_mask = 0
    best_penalty: int | None = None
    best_matrix: list[list[bool]] | None = None

    for mask_id in range(8):
        candidate = [row[:] for row in base_modules]
        for r in range(size):
            for c in range(size):
                if not is_function[r][c] and _mask_condition(mask_id, r, c):
                    candidate[r][c] = not candidate[r][c]
        _draw_format_bits(candidate, mask_id)
        score = _evaluate_penalty(candidate)
        if best_penalty is None or score < best_penalty:
            best_penalty = score
            best_mask = mask_id
            best_matrix = candidate

    assert best_matrix is not None
    return QrCodeSymbol(
        version=spec.version,
        mask_id=best_mask,
        modules=tuple(tuple(row) for row in best_matrix),
    )


def qr_symbol_to_svg_path(symbol: QrCodeSymbol, quiet_zone: int = QR_QUIET_ZONE) -> str:
    """Convert QR modules into a compact integer-coordinate SVG path string.

    Adjacent dark modules along each row are merged into single horizontal runs
    to eliminate subpixel rendering seams and keep the SVG compact.
    """
    segments: list[str] = []
    size = symbol.size
    for r in range(size):
        row = symbol.modules[r]
        c = 0
        while c < size:
            if row[c]:
                start = c
                while c < size and row[c]:
                    c += 1
                run_w = c - start
                segments.append(f"M{quiet_zone + start} {quiet_zone + r}h{run_w}v1h-{run_w}z")
            else:
                c += 1
    return "".join(segments)


# ---------------------------------------------------------------------------
# AquaCare Device Label Validation & Payload Builders
# ---------------------------------------------------------------------------

_MAC_COLON_RE = re.compile(r"^([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}$")
_MAC_HYPHEN_RE = re.compile(r"^([0-9A-Fa-f]{2}-){5}[0-9A-Fa-f]{2}$")
_MAC_COMPACT_RE = re.compile(r"^[0-9A-Fa-f]{12}$")
_HOST_LABEL_RE = re.compile(r"^[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?$")
_IPV4_RE = re.compile(r"^(\d{1,3}\.){3}\d{1,3}$")


def normalize_mac(mac: str) -> tuple[str, str]:
    """Validate and normalize MAC address.

    Accepts colon-separated (44:1B:F6:FD:CA:24), hyphen-separated
    (44-1B-F6-FD-CA-24), or compact (441BF6FDCA24) uppercase/lowercase formats.

    Returns:
        (canonical_colon_upper, compact_upper)
    """
    if not isinstance(mac, str):
        raise ValueError("MAC address must be a string")
    raw = mac.strip()
    if _MAC_COLON_RE.match(raw):
        compact = raw.replace(":", "").upper()
    elif _MAC_HYPHEN_RE.match(raw):
        compact = raw.replace("-", "").upper()
    elif _MAC_COMPACT_RE.match(raw):
        compact = raw.upper()
    else:
        raise ValueError(
            "Invalid MAC address: expected 12 hex chars in XX:XX:XX:XX:XX:XX, "
            "XX-XX-XX-XX-XX-XX, or XXXXXXXXXXXX format"
        )
    colon = ":".join(compact[i : i + 2] for i in range(0, 12, 2))
    return colon, compact


def build_ap_ssid(mac: str) -> str:
    """Build SoftAP SSID ``AquaCare-Setup-<last4MAC>``."""
    _, compact = normalize_mac(mac)
    return f"{SOFTAP_SSID_PREFIX}{compact[-4:]}"


def validate_ap_password(password: str) -> str:
    """Validate WPA2-PSK SoftAP password (8..63 printable ASCII characters).

    Never echoes the password value in error messages.
    """
    if not isinstance(password, str):
        raise ValueError("SoftAP password must be a string")
    if not (8 <= len(password) <= 63):
        raise ValueError("SoftAP password must be between 8 and 63 characters long")
    for ch in password:
        code = ord(ch)
        if not (0x20 <= code <= 0x7E):
            raise ValueError(
                "SoftAP password must contain only printable ASCII characters (0x20..0x7E)"
            )
    return password


def escape_wifi_qr_field(value: str) -> str:
    """Escape special characters per ZXing / Wi-Fi QR Code specification.

    Escapes ``\\``, ``;``, ``,``, ``:``, and ``"`` with a leading backslash.
    """
    escaped = value.replace("\\", "\\\\")
    for ch in (";", ",", ":", '"'):
        escaped = escaped.replace(ch, f"\\{ch}")
    return escaped


def build_wifi_qr_payload(ssid: str, password: str) -> str:
    """Build WPA Wi-Fi QR URI ``WIFI:T:WPA;S:<ssid>;P:<pass>;H:false;;``."""
    if not isinstance(ssid, str) or not ssid or len(ssid.encode("utf-8")) > 32:
        raise ValueError("SoftAP SSID must be 1..32 bytes")
    if any(not (0x20 <= ord(ch) <= 0x7E) for ch in ssid):
        raise ValueError("SoftAP SSID must contain only printable ASCII characters")
    validate_ap_password(password)
    return (
        f"WIFI:T:WPA;S:{escape_wifi_qr_field(ssid)};"
        f"P:{escape_wifi_qr_field(password)};H:false;;"
    )


def _is_valid_hostname(host: str) -> bool:
    if not host or len(host) > 253:
        return False
    if _IPV4_RE.match(host):
        return all(0 <= int(part) <= 255 for part in host.split("."))
    labels = host.split(".")
    if any(not label or not _HOST_LABEL_RE.match(label) for label in labels):
        return False
    return True


def build_activation_url(mac: str, base_url: str = DEFAULT_ACTIVATION_URL) -> str:
    """Validate HTTPS activation base URL and append canonical ``mac`` parameter."""
    mac_colon, _ = normalize_mac(mac)

    if not isinstance(base_url, str) or not base_url:
        raise ValueError("Activation URL must be a non-empty HTTPS URL")
    if any(ord(ch) <= 0x20 or ord(ch) == 0x7F for ch in base_url):
        raise ValueError("Activation URL must not contain whitespace or control characters")

    parsed = urlsplit(base_url)
    if parsed.scheme.lower() != "https":
        raise ValueError("Activation URL must use the https:// scheme")
    if parsed.username is not None or parsed.password is not None:
        raise ValueError("Activation URL must not embed credentials")
    if "#" in base_url or parsed.fragment:
        raise ValueError("Activation URL must not include a #fragment")

    # Validate hostname and optional port
    try:
        _ = parsed.port
    except ValueError as exc:
        raise ValueError(f"Activation URL has an invalid port: {exc}") from exc

    hostname = parsed.hostname
    if not hostname or not _is_valid_hostname(hostname):
        raise ValueError("Activation URL must contain a valid hostname")

    # Reject pre-existing mac query parameter conflict
    existing_params = parse_qsl(parsed.query, keep_blank_values=True)
    if any(key.lower() == "mac" for key, _ in existing_params):
        raise ValueError("Activation base URL must not already include a 'mac' query parameter")

    mac_param = f"mac={mac_colon}"
    new_query = f"{parsed.query}&{mac_param}" if parsed.query else mac_param
    return urlunsplit(("https", parsed.netloc, parsed.path, new_query, ""))


@dataclass(frozen=True)
class DeviceLabelData:
    mac_colon: str
    mac_compact: str
    ap_ssid: str
    ap_password: str
    wifi_qr_payload: str
    activation_url: str


def build_label_data(
    mac: str,
    password: str,
    activation_base_url: str = DEFAULT_ACTIVATION_URL,
) -> DeviceLabelData:
    """Validate inputs and construct all payloads needed for a device sticker."""
    mac_colon, mac_compact = normalize_mac(mac)
    validate_ap_password(password)
    ap_ssid = build_ap_ssid(mac_compact)
    wifi_qr_payload = build_wifi_qr_payload(ap_ssid, password)
    activation_url = build_activation_url(mac_colon, activation_base_url)
    return DeviceLabelData(
        mac_colon=mac_colon,
        mac_compact=mac_compact,
        ap_ssid=ap_ssid,
        ap_password=password,
        wifi_qr_payload=wifi_qr_payload,
        activation_url=activation_url,
    )


# ---------------------------------------------------------------------------
# Print-Ready 90mm x 60mm SVG & HTML Renderers
# ---------------------------------------------------------------------------

def _password_font_size(password_len: int) -> int:
    if password_len <= 28:
        return 22
    if password_len <= 40:
        return 18
    if password_len <= 52:
        return 15
    return 13


def _short_url_caption(activation_url: str) -> str:
    parsed = urlsplit(activation_url)
    caption = f"{parsed.netloc}{parsed.path}"
    if len(caption) > 42:
        caption = caption[:39] + "..."
    return caption


def _render_nested_qr_svg(
    symbol: QrCodeSymbol,
    x: int,
    y: int,
    box_size: int,
    title: str,
) -> str:
    total = symbol.size + 2 * QR_QUIET_ZONE
    path_d = qr_symbol_to_svg_path(symbol, quiet_zone=QR_QUIET_ZONE)
    escaped_title = html.escape(title, quote=True)
    return (
        f'<svg x="{x}" y="{y}" width="{box_size}" height="{box_size}" '
        f'viewBox="0 0 {total} {total}" shape-rendering="crispEdges" role="img" '
        f'aria-label="{escaped_title}">'
        f"<title>{escaped_title}</title>"
        f'<rect x="0" y="0" width="{total}" height="{total}" fill="#ffffff"/>'
        f'<path d="{path_d}" fill="#000000"/>'
        f"</svg>"
    )


def render_label_svg(label: DeviceLabelData) -> str:
    """Render a print-ready 90mm x 60mm SVG sticker for an AquaCare ESP32-S3."""
    wifi_qr = encode_qr(label.wifi_qr_payload)
    activate_qr = encode_qr(label.activation_url)

    esc_mac = html.escape(label.mac_colon, quote=True)
    esc_ssid = html.escape(label.ap_ssid, quote=True)
    esc_pass = html.escape(label.ap_password, quote=True)
    esc_url_caption = html.escape(_short_url_caption(label.activation_url), quote=True)
    esc_footer = html.escape(
        "1. Quét QR 1 vào WiFi mạch -> 2. Nhập WiFi nhà (2,4 GHz) -> 3. Đèn xanh lá, quét QR 2 kích hoạt",
        quote=True,
    )
    pass_font_size = _password_font_size(len(label.ap_password))

    qr1_svg = _render_nested_qr_svg(
        wifi_qr, x=121, y=262, box_size=224, title="QR 1: Kết nối WiFi mạch AquaCare"
    )
    qr2_svg = _render_nested_qr_svg(
        activate_qr, x=555, y=262, box_size=224, title="QR 2: Kích hoạt thiết bị AquaCare"
    )

    sans_font = "Inter, 'Segoe UI', Roboto, Arial, sans-serif"
    mono_font = "'JetBrains Mono', 'Cascadia Mono', Consolas, 'Courier New', monospace"

    return (
        '<?xml version="1.0" encoding="UTF-8"?>\n'
        '<svg xmlns="http://www.w3.org/2000/svg" width="90mm" height="60mm" '
        'viewBox="0 0 900 600">\n'
        "  <defs>\n"
        '    <clipPath id="card-clip">\n'
        '      <rect x="8" y="8" width="884" height="584" rx="18"/>\n'
        "    </clipPath>\n"
        "  </defs>\n"
        '  <rect x="0" y="0" width="900" height="600" fill="#ffffff"/>\n'
        '  <g clip-path="url(#card-clip)">\n'
        '    <rect x="8" y="8" width="884" height="584" fill="#ffffff"/>\n'
        '    <rect x="8" y="8" width="884" height="86" fill="#087f83"/>\n'
        "  </g>\n"
        '  <rect x="8" y="8" width="884" height="584" rx="18" fill="none" '
        'stroke="#087f83" stroke-width="4"/>\n'
        "\n"
        "  <!-- Brand Header -->\n"
        '  <g transform="translate(26, 28)">\n'
        '    <path d="M18 2 C18 2 4 19 4 30 a14 14 0 0 0 28 0 C32 19 18 2 18 2 Z" '
        'fill="#ffffff" fill-opacity="0.95"/>\n'
        '    <circle cx="13" cy="31" r="3" fill="#087f83"/>\n'
        "  </g>\n"
        f'  <text x="72" y="54" font-family="{sans_font}" font-size="30" '
        'font-weight="700" fill="#ffffff">AquaCare IoT</text>\n'
        f'  <text x="72" y="77" font-family="{sans_font}" font-size="14" '
        'font-weight="500" fill="#d2f4f5">ESP32-S3 Smart Aquaculture Node</text>\n'
        "\n"
        "  <!-- Canonical MAC Badge -->\n"
        '  <rect x="516" y="25" width="358" height="52" rx="10" fill="#065f62"/>\n'
        f'  <text x="695" y="59" text-anchor="middle" font-family="{mono_font}" '
        f'font-size="22" font-weight="700" fill="#ffffff">MAC: {esc_mac}</text>\n'
        "\n"
        "  <!-- SoftAP Credentials Box -->\n"
        '  <rect x="26" y="106" width="560" height="108" rx="10" fill="#f4fafb" '
        'stroke="#cce7e8" stroke-width="1.5"/>\n'
        f'  <text x="42" y="137" font-family="{sans_font}" font-size="17" '
        'font-weight="600" fill="#355659">WiFi mạch:</text>\n'
        f'  <text x="148" y="137" font-family="{mono_font}" font-size="21" '
        f'font-weight="700" fill="#0c2d30">{esc_ssid}</text>\n'
        f'  <text x="42" y="167" font-family="{sans_font}" font-size="17" '
        'font-weight="600" fill="#355659">Mật khẩu WiFi:</text>\n'
        f'  <text x="42" y="198" font-family="{mono_font}" font-size="{pass_font_size}" '
        f'font-weight="700" fill="#0c2d30" xml:space="preserve">{esc_pass}</text>\n'
        "\n"
        "  <!-- Prominent 2.4 GHz WiFi Warning Pill -->\n"
        '  <rect x="600" y="106" width="274" height="108" rx="12" fill="#fff3e0" '
        'stroke="#d84315" stroke-width="2.5"/>\n'
        '  <rect x="616" y="118" width="242" height="30" rx="8" fill="#d84315"/>\n'
        f'  <text x="737" y="138" text-anchor="middle" font-family="{sans_font}" '
        'font-size="14" font-weight="700" fill="#ffffff">LƯU Ý QUAN TRỌNG</text>\n'
        f'  <text x="737" y="176" text-anchor="middle" font-family="{sans_font}" '
        'font-size="20" font-weight="700" fill="#b71c1c">Chỉ hỗ trợ WiFi 2,4 GHz</text>\n'
        f'  <text x="737" y="200" text-anchor="middle" font-family="{sans_font}" '
        'font-size="13" font-weight="600" fill="#7f2b0d">Không hỗ trợ băng tần 5 GHz</text>\n'
        "\n"
        "  <!-- QR 1: SoftAP WiFi -->\n"
        '  <rect x="26" y="226" width="414" height="292" rx="12" fill="#ffffff" '
        'stroke="#cfe3e4" stroke-width="1.5"/>\n'
        f'  <text x="233" y="251" text-anchor="middle" font-family="{sans_font}" '
        'font-size="18" font-weight="700" fill="#087f83">1. Quét vào WiFi mạch</text>\n'
        f"  {qr1_svg}\n"
        f'  <text x="233" y="505" text-anchor="middle" font-family="{sans_font}" '
        'font-size="13" font-weight="500" fill="#4a6366">Tự động kết nối SoftAP cấu hình WiFi</text>\n'
        "\n"
        "  <!-- QR 2: Web Activation -->\n"
        '  <rect x="460" y="226" width="414" height="292" rx="12" fill="#ffffff" '
        'stroke="#cfe3e4" stroke-width="1.5"/>\n'
        f'  <text x="667" y="251" text-anchor="middle" font-family="{sans_font}" '
        'font-size="18" font-weight="700" fill="#087f83">2. Quét kích hoạt thiết bị</text>\n'
        f"  {qr2_svg}\n"
        f'  <text x="667" y="505" text-anchor="middle" font-family="{mono_font}" '
        f'font-size="12" font-weight="500" fill="#4a6366">{esc_url_caption}</text>\n'
        "\n"
        "  <!-- 3-Step Onboarding Guide Footer -->\n"
        '  <rect x="26" y="528" width="848" height="52" rx="10" fill="#eaf6f6" '
        'stroke="#b8dfe0" stroke-width="1.5"/>\n'
        f'  <text x="450" y="560" text-anchor="middle" font-family="{sans_font}" '
        f'font-size="15.5" font-weight="700" fill="#074f52">{esc_footer}</text>\n'
        "</svg>\n"
    )


def render_label_html(label: DeviceLabelData) -> str:
    """Render a self-contained print-ready HTML page embedding the 90mm x 60mm SVG."""
    svg_markup = render_label_svg(label)
    # Strip leading XML declaration when embedding inline in HTML5
    if svg_markup.startswith("<?xml"):
        _, _, svg_markup = svg_markup.partition("\n")

    esc_mac = html.escape(label.mac_colon, quote=True)
    esc_ssid = html.escape(label.ap_ssid, quote=True)

    return f"""<!DOCTYPE html>
<html lang="vi">
<head>
  <meta charset="UTF-8">
  <meta name="viewport" content="width=device-width, initial-scale=1.0">
  <title>AquaCare Label - {esc_mac}</title>
  <style>
    @page {{
      size: 90mm 60mm;
      margin: 0;
    }}
    * {{
      box-sizing: border-box;
    }}
    html, body {{
      margin: 0;
      padding: 0;
      font-family: Inter, 'Segoe UI', Roboto, Arial, sans-serif;
      background: #eef4f5;
      color: #0c2d30;
    }}
    .toolbar {{
      display: flex;
      align-items: center;
      justify-content: space-between;
      gap: 16px;
      max-width: 640px;
      margin: 24px auto 16px;
      padding: 12px 16px;
      background: #ffffff;
      border: 1px solid #cce7e8;
      border-radius: 10px;
      box-shadow: 0 2px 8px rgba(8, 127, 131, 0.08);
    }}
    .meta {{
      font-size: 13px;
      line-height: 1.45;
    }}
    .meta strong {{
      color: #087f83;
    }}
    .print-btn {{
      padding: 10px 18px;
      border: 0;
      border-radius: 8px;
      background: #087f83;
      color: #ffffff;
      font-size: 14px;
      font-weight: 600;
      cursor: pointer;
      white-space: nowrap;
    }}
    .print-btn:hover {{
      background: #066366;
    }}
    .preview-stage {{
      display: flex;
      justify-content: center;
      padding: 12px 16px 32px;
    }}
    .sticker-sheet {{
      width: 90mm;
      height: 60mm;
      background: #ffffff;
      box-shadow: 0 8px 24px rgba(12, 45, 48, 0.14);
      line-height: 0;
    }}
    .sticker-sheet > svg {{
      display: block;
      width: 90mm;
      height: 60mm;
    }}
    @media print {{
      html, body {{
        width: 90mm;
        height: 60mm;
        background: #ffffff;
      }}
      .toolbar {{
        display: none !important;
      }}
      .preview-stage {{
        display: block;
        padding: 0;
        margin: 0;
      }}
      .sticker-sheet {{
        box-shadow: none;
        margin: 0;
        padding: 0;
        page-break-inside: avoid;
      }}
    }}
  </style>
</head>
<body>
  <div class="toolbar">
    <div class="meta">
      <div><strong>AquaCare Device Sticker (90mm &times; 60mm)</strong></div>
      <div>MAC: <code>{esc_mac}</code> &middot; SoftAP: <code>{esc_ssid}</code></div>
    </div>
    <button type="button" class="print-btn" onclick="window.print()">In tem nhãn (Ctrl+P)</button>
  </div>
  <main class="preview-stage">
    <div class="sticker-sheet">
{svg_markup}    </div>
  </main>
</body>
</html>
"""


# ---------------------------------------------------------------------------
# Command-Line Interface
# ---------------------------------------------------------------------------

def _build_arg_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        prog="label_generator.py",
        description=(
            "Generate a print-ready 90mm x 60mm AquaCare ESP32-S3 device sticker "
            "with dual QR codes (SoftAP WiFi + HTTPS activation URL)."
        ),
    )
    parser.add_argument(
        "--mac",
        required=True,
        help="Device MAC address (e.g. 44:1B:F6:FD:CA:24, 44-1B-F6-FD-CA-24, or 441BF6FDCA24)",
    )
    parser.add_argument(
        "--url",
        default=DEFAULT_ACTIVATION_URL,
        help=f"HTTPS activation base URL (default: {DEFAULT_ACTIVATION_URL})",
    )
    pwd_group = parser.add_mutually_exclusive_group()
    pwd_group.add_argument(
        "--password",
        default=None,
        help="SoftAP WiFi WPA2 password (8..63 printable ASCII chars)",
    )
    pwd_group.add_argument(
        "--password-stdin",
        action="store_true",
        help="Read SoftAP WiFi password from a single line on stdin",
    )
    parser.add_argument(
        "--format",
        choices=("svg", "html"),
        default="svg",
        help="Output format: svg (default) or html (printable page)",
    )
    parser.add_argument(
        "--output",
        default=None,
        help="Output file path (default: build/label-<COMPACT_MAC>.<format>)",
    )
    return parser


def _resolve_password(args: argparse.Namespace) -> str:
    if args.password is not None:
        return args.password
    if args.password_stdin:
        line = sys.stdin.readline()
        if not line:
            raise ValueError("No password received on stdin")
        return line.rstrip("\r\n")
    return getpass.getpass("SoftAP WiFi Password (8-63 chars): ")


def main(argv: Sequence[str] | None = None) -> int:
    parser = _build_arg_parser()
    args = parser.parse_args(argv)

    try:
        # Validate MAC and URL before prompting interactively for password
        mac_colon, mac_compact = normalize_mac(args.mac)
        _ = build_activation_url(mac_colon, args.url)

        password = _resolve_password(args)
        label = build_label_data(
            mac=mac_colon,
            password=password,
            activation_base_url=args.url,
        )

        content = (
            render_label_svg(label)
            if args.format == "svg"
            else render_label_html(label)
        )

        output_path = (
            Path(args.output)
            if args.output
            else Path("build") / f"label-{mac_compact}.{args.format}"
        )
        output_path.parent.mkdir(parents=True, exist_ok=True)
        output_path.write_text(content, encoding="utf-8", newline="\n")
    except (ValueError, OSError, KeyboardInterrupt) as exc:
        print(f"Error: {exc}", file=sys.stderr)
        return 2

    # Print ONLY output path and non-secret metadata (NEVER print password!)
    print(f"Output:         {output_path}")
    print(f"Format:         {args.format}")
    print(f"MAC:            {label.mac_colon}")
    print(f"SoftAP SSID:    {label.ap_ssid}")
    print(f"Activation URL: {label.activation_url}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
