#!/usr/bin/env python3
"""Công cụ ký và xác minh gói firmware AquaCare (OOP-57, FR-DEV-003, NFR-SEC-003).

Ưu tiên ủy quyền cho `bin_signing.py` có sẵn trong core `arduino-esp32` (nếu có trên máy),
hoặc thực thi đúng định dạng byte-identical (RSA-PSS SHA-256 salt MAX_LENGTH hoặc ECDSA SHA-256,
chữ ký đệm `0x00` đủ 512 byte ở cuối tệp `.bin`).

Khóa riêng (private key) tuyệt đối KHÔNG được lưu trong kho mã nguồn Git hoặc trên máy chủ.
"""

import argparse
import hashlib
import os
import subprocess
import sys
from pathlib import Path

from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec, padding, rsa

TRAILER_BYTES = 512


def sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        for chunk in iter(lambda: handle.read(8192), b""):
            digest.update(chunk)
    return digest.hexdigest()


def find_existing_ancestor(target: Path) -> Path:
    candidate = target
    while not candidate.exists():
        parent = candidate.parent
        if parent == candidate:
            return candidate
        candidate = parent
    return candidate if candidate.is_dir() else candidate.parent


def find_git_location(directory: Path) -> tuple[Path | None, bool]:
    """Trả về (worktree_root, inside_git_dir) kiểm tra từ thư mục tổ tiên đã tồn tại gần nhất."""
    top_root: Path | None = None
    try:
        out = subprocess.check_output(
            ["git", "rev-parse", "--show-toplevel"],
            cwd=str(directory),
            stderr=subprocess.DEVNULL,
            text=True,
        ).strip()
        top_root = Path(out).resolve() if out else None
    except (OSError, subprocess.CalledProcessError):
        pass

    inside_git_dir = False
    try:
        flag = subprocess.check_output(
            ["git", "rev-parse", "--is-inside-git-dir"],
            cwd=str(directory),
            stderr=subprocess.DEVNULL,
            text=True,
        ).strip()
        inside_git_dir = flag.lower() == "true"
    except (OSError, subprocess.CalledProcessError):
        pass

    return top_root, inside_git_dir


def guard_private_key_outside_repo(out_path: Path, allow_in_repo: bool) -> None:
    if allow_in_repo:
        return
    resolved = out_path.resolve(strict=False)
    ancestor = find_existing_ancestor(resolved)
    git_root, inside_git_dir = find_git_location(ancestor)
    if inside_git_dir:
        print(
            f"ERROR: Từ chối ghi khóa riêng vào bên trong thư mục .git ({ancestor}). "
            "Hãy chọn thư mục ngoài Git (ví dụ ~/.aquacare-keys/private_key.pem).",
            file=sys.stderr,
        )
        sys.exit(2)
    if git_root is not None:
        try:
            resolved.relative_to(git_root)
            print(
                f"ERROR: Từ chối ghi khóa riêng vào trong repo Git ({git_root}). "
                "Hãy chọn thư mục ngoài Git (ví dụ ~/.aquacare-keys/private_key.pem).",
                file=sys.stderr,
            )
            sys.exit(2)
        except ValueError:
            pass
    if ".git" in resolved.parts:
        print(
            f"ERROR: Từ chối ghi khóa riêng vào đường dẫn chứa .git ({resolved}). "
            "Hãy chọn thư mục ngoài Git (ví dụ ~/.aquacare-keys/private_key.pem).",
            file=sys.stderr,
        )
        sys.exit(2)


def locate_arduino_bin_signing(explicit: str | None) -> Path | None:
    if explicit:
        path = Path(explicit)
        return path if path.is_file() else None
    env_path = os.environ.get("ARDUINO_ESP32_BIN_SIGNING")
    if env_path:
        path = Path(env_path)
        if path.is_file():
            return path
    candidates = []
    local_app = os.environ.get("LOCALAPPDATA")
    if local_app:
        candidates.append(
            Path(local_app) / "Arduino15" / "packages" / "esp32" / "hardware" / "esp32"
        )
    candidates.append(Path.home() / ".arduino15" / "packages" / "esp32" / "hardware" / "esp32")
    for base in candidates:
        if not base.is_dir():
            continue
        found = sorted(base.glob("*/tools/bin_signing.py"), reverse=True)
        if found:
            return found[0]
    return None


def cmd_generate_key(args: argparse.Namespace) -> None:
    out = Path(args.out)
    guard_private_key_outside_repo(out, args.allow_in_repo)
    out.parent.mkdir(parents=True, exist_ok=True)
    key_type = args.type.lower()
    if key_type.startswith("rsa-"):
        bits = int(key_type.split("-", 1)[1])
        if bits not in (2048, 3072, 4096):
            raise SystemExit("Loại khóa RSA chỉ hỗ trợ 2048, 3072 hoặc 4096.")
        private_key = rsa.generate_private_key(public_exponent=65537, key_size=bits)
    elif key_type == "ecdsa-p256":
        private_key = ec.generate_private_key(ec.SECP256R1())
    elif key_type == "ecdsa-p384":
        private_key = ec.generate_private_key(ec.SECP384R1())
    else:
        raise SystemExit(
            "Loại khóa không hợp lệ. Hỗ trợ: rsa-2048, rsa-3072, rsa-4096, ecdsa-p256, ecdsa-p384."
        )

    pem = private_key.private_bytes(
        encoding=serialization.Encoding.PEM,
        format=serialization.PrivateFormat.TraditionalOpenSSL,
        encryption_algorithm=serialization.NoEncryption(),
    )
    out.write_bytes(pem)
    try:
        os.chmod(out, 0o600)
    except OSError:
        pass
    print(f"Đã tạo khóa riêng {key_type.upper()} tại: {out}")
    print("LƯU Ý: Tuyệt đối không commit hoặc tải khóa riêng lên máy chủ.")


def cmd_extract_pubkey(args: argparse.Namespace) -> None:
    key_path = Path(args.key)
    out = Path(args.out)
    out.parent.mkdir(parents=True, exist_ok=True)
    private_key = serialization.load_pem_private_key(key_path.read_bytes(), password=None)
    pub_pem = private_key.public_key().public_bytes(
        encoding=serialization.Encoding.PEM,
        format=serialization.PublicFormat.SubjectPublicKeyInfo,
    )
    out.write_bytes(pub_pem)
    print(f"Đã trích khóa công khai (SubjectPublicKeyInfo PEM) tại: {out}")
    if args.c_header:
        header = Path(args.c_header)
        header.parent.mkdir(parents=True, exist_ok=True)
        pem_null = pub_pem + b"\x00"
        lines = [
            "// Khóa công khai xác minh chữ ký OTA (khớp arduino-esp32 bin_signing.py)",
            "const uint8_t PUBLIC_KEY[] PROGMEM = {",
        ]
        for idx in range(0, len(pem_null), 16):
            chunk = pem_null[idx : idx + 16]
            lines.append("  " + ", ".join(f"0x{b:02x}" for b in chunk) + ",")
        lines.append("};")
        lines.append(f"const size_t PUBLIC_KEY_LEN = {len(pem_null)};")
        header.write_text("\n".join(lines) + "\n", encoding="utf-8")
        print(f"Đã xuất header C tại: {header}")


def sign_with_cryptography(bin_path: Path, key_path: Path, out_path: Path) -> None:
    data = bin_path.read_bytes()
    private_key = serialization.load_pem_private_key(key_path.read_bytes(), password=None)
    digest = hashes.SHA256()
    if isinstance(private_key, rsa.RSAPrivateKey):
        sig = private_key.sign(
            data,
            padding.PSS(mgf=padding.MGF1(digest), salt_length=padding.PSS.MAX_LENGTH),
            digest,
        )
    elif isinstance(private_key, ec.EllipticCurvePrivateKey):
        sig = private_key.sign(data, ec.ECDSA(digest))
    else:
        raise SystemExit("Loại khóa riêng không được hỗ trợ (cần RSA hoặc ECDSA).")
    if len(sig) > TRAILER_BYTES:
        raise SystemExit(f"Chữ ký ({len(sig)} byte) vượt quá vùng đệm {TRAILER_BYTES} byte.")
    trailer = sig + b"\x00" * (TRAILER_BYTES - len(sig))
    out_path.parent.mkdir(parents=True, exist_ok=True)
    out_path.write_bytes(data + trailer)


def cmd_sign(args: argparse.Namespace) -> None:
    bin_path = Path(args.bin)
    key_path = Path(args.key)
    out_path = Path(args.out)
    if not bin_path.is_file():
        raise SystemExit(f"Không tìm thấy tệp firmware: {bin_path}")
    if bin_path.stat().st_size == 0:
        raise SystemExit("Tệp firmware đầu vào bị rỗng (0 byte).")
    if not key_path.is_file():
        raise SystemExit(f"Không tìm thấy tệp khóa riêng: {key_path}")

    tool = locate_arduino_bin_signing(args.bin_signing_path)
    if tool is not None:
        print(f"Ký bằng bin_signing.py của arduino-esp32: {tool}")
        out_path.parent.mkdir(parents=True, exist_ok=True)
        subprocess.check_call(
            [
                sys.executable,
                str(tool),
                "--bin",
                str(bin_path),
                "--key",
                str(key_path),
                "--out",
                str(out_path),
                "--hash",
                "sha256",
            ]
        )
    elif args.require_arduino_tool:
        raise SystemExit(
            "Không tìm thấy bin_signing.py của arduino-esp32 "
            "(truyền --bin-signing-path hoặc đặt ARDUINO_ESP32_BIN_SIGNING)."
        )
    else:
        print("Không thấy bin_signing.py cục bộ; ký bằng thuật toán tương thích cryptography.")
        sign_with_cryptography(bin_path, key_path, out_path)

    print(f"Đã ký: {out_path}")
    print(f"sizeBytes={out_path.stat().st_size}")
    print(f"sha256={sha256_file(out_path)}")


def parse_der_length(buf: bytes) -> int:
    if len(buf) < 4 or buf[0] != 0x30:
        raise ValueError("Chữ ký ECDSA không đúng cấu trúc ASN.1 DER.")
    len_byte = buf[1]
    if len_byte & 0x80 == 0:
        header_len, body_len = 2, len_byte
    else:
        count = len_byte & 0x7F
        if count == 0 or count > 2 or 2 + count > len(buf):
            raise ValueError("Độ dài DER của chữ ký ECDSA không hợp lệ.")
        header_len = 2 + count
        body_len = int.from_bytes(buf[2 : 2 + count], "big")
    total = header_len + body_len
    if total <= 0 or total > len(buf):
        raise ValueError("Chữ ký ECDSA vượt quá trailer 512 byte.")
    return total


def cmd_verify(args: argparse.Namespace) -> None:
    signed_path = Path(args.file)
    pubkey_path = Path(args.pubkey)
    signed = signed_path.read_bytes()
    if len(signed) <= TRAILER_BYTES:
        raise SystemExit("Tệp quá nhỏ (<= 512 byte), không thể chứa firmware và chữ ký.")
    payload, trailer = signed[:-TRAILER_BYTES], signed[-TRAILER_BYTES:]
    pubkey = serialization.load_pem_public_key(pubkey_path.read_bytes())
    digest = hashes.SHA256()

    if isinstance(pubkey, rsa.RSAPublicKey):
        sig_len = (pubkey.key_size + 7) // 8
        sig, pad = trailer[:sig_len], trailer[sig_len:]
        if any(pad):
            raise SystemExit("Xác minh thất bại: vùng đệm chữ ký chứa byte lạ khác 0x00.")
        pubkey.verify(
            sig,
            payload,
            padding.PSS(mgf=padding.MGF1(digest), salt_length=padding.PSS.MAX_LENGTH),
            digest,
        )
    elif isinstance(pubkey, ec.EllipticCurvePublicKey):
        sig_len = parse_der_length(trailer)
        sig, pad = trailer[:sig_len], trailer[sig_len:]
        if any(pad):
            raise SystemExit("Xác minh thất bại: vùng đệm chữ ký chứa byte lạ khác 0x00.")
        pubkey.verify(sig, payload, ec.ECDSA(digest))
    else:
        raise SystemExit("Khóa công khai không được hỗ trợ.")

    print("Xác minh chữ ký thành công.")
    print(f"sizeBytes={len(signed)}")
    print(f"sha256={sha256_file(signed_path)}")


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        description="Công cụ ký và xác minh gói firmware OTA AquaCare (khớp bin_signing.py)."
    )
    sub = parser.add_subparsers(dest="command", required=True)

    p_gen = sub.add_parser("generate-key", help="Tạo khóa riêng ngoài kho mã nguồn Git.")
    p_gen.add_argument(
        "--type",
        default="rsa-2048",
        choices=["rsa-2048", "rsa-3072", "rsa-4096", "ecdsa-p256", "ecdsa-p384"],
    )
    p_gen.add_argument("--out", required=True, help="Đường dẫn tệp private_key.pem ngoài Git.")
    p_gen.add_argument(
        "--allow-in-repo",
        action="store_true",
        help="Chỉ dùng khi thử nghiệm đặc biệt (không khuyến nghị).",
    )
    p_gen.set_defaults(func=cmd_generate_key)

    p_pub = sub.add_parser("extract-pubkey", help="Trích khóa công khai PEM (và header C).")
    p_pub.add_argument("--key", required=True)
    p_pub.add_argument("--out", required=True)
    p_pub.add_argument("--c-header", help="Tùy chọn: xuất thêm tệp header C cho ESP32.")
    p_pub.set_defaults(func=cmd_extract_pubkey)

    p_sign = sub.add_parser("sign", help="Ký gói .bin bằng SHA-256 (trailer 512 byte).")
    p_sign.add_argument("--bin", required=True)
    p_sign.add_argument("--key", required=True)
    p_sign.add_argument("--out", required=True)
    p_sign.add_argument("--bin-signing-path", help="Đường dẫn bin_signing.py của arduino-esp32.")
    p_sign.add_argument(
        "--require-arduino-tool",
        action="store_true",
        help="Báo lỗi nếu không tìm thấy bin_signing.py cục bộ.",
    )
    p_sign.set_defaults(func=cmd_sign)

    p_ver = sub.add_parser("verify", help="Xác minh chữ ký và in SHA-256 của tệp đã ký.")
    p_ver.add_argument("--file", required=True)
    p_ver.add_argument("--pubkey", required=True)
    p_ver.set_defaults(func=cmd_verify)
    return parser


def main(argv: list[str] | None = None) -> None:
    if hasattr(sys.stderr, "reconfigure"):
        sys.stderr.reconfigure(encoding="utf-8")
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")
    args = build_parser().parse_args(argv)
    args.func(args)


if __name__ == "__main__":
    main()
