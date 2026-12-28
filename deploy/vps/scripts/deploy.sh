#!/usr/bin/env bash
set -euo pipefail

# =============================================================================
# Script triển khai và cập nhật hệ thống AquaCare trên VPS Ubuntu (S3-14)
# Mặc định PULL toàn bộ image dựng sẵn từ GHCR (GitHub Actions), KHÔNG build trên VPS.
#
# Các bước:
#   1. (Tùy chọn --update) Kéo cấu hình/migration mới từ Git (git pull --ff-only).
#   2. Kiểm tra chặt biến môi trường, mật khẩu, khóa JWT và chứng chỉ TLS.
#   3. Pull toàn bộ Docker images phiên bản chỉ định từ GHCR (hoặc --local-build nếu ép).
#   4. Nếu DB_MODE=vps: khởi động PostgreSQL nội bộ (không mở 5432) và đợi healthy.
#   5. Chạy Flyway migration bằng container tạm (--rm) từ /etc/aquacare/migration.env.
#   6. Khởi chạy stack (--no-build), chờ healthy và kiểm chứng không rò rỉ biến FLYWAY_*.
# =============================================================================

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/../../.." && pwd)"

VPS_ENV_FILE="${VPS_ENV_FILE:-/etc/aquacare/vps.env}"
MIGRATION_ENV_FILE="${MIGRATION_ENV_FILE:-/etc/aquacare/migration.env}"
DO_UPDATE=0
SKIP_MIGRATE=0
SKIP_PULL=0
LOCAL_BUILD=0
TAG_OVERRIDE=""

while [ $# -gt 0 ]; do
  case "$1" in
    --update) DO_UPDATE=1; shift ;;
    --tag) TAG_OVERRIDE="$2"; shift 2 ;;
    --env-file) VPS_ENV_FILE="$2"; shift 2 ;;
    --migration-env) MIGRATION_ENV_FILE="$2"; shift 2 ;;
    --skip-migrate) SKIP_MIGRATE=1; shift ;;
    --skip-pull) SKIP_PULL=1; shift ;;
    --local-build) LOCAL_BUILD=1; shift ;;
    -h|--help)
      cat <<EOF
Cách dùng:
  sudo $0 [--update] [--tag <version-tag>] [--env-file /etc/aquacare/vps.env] [--migration-env /etc/aquacare/migration.env] [--skip-migrate] [--skip-pull] [--local-build]

Ví dụ:
  sudo $0                           # Pull tag đang cấu hình trong vps.env và chạy
  sudo $0 --update --tag v0.3.0-rc1 # Cập nhật repo + pull đúng phiên bản v0.3.0-rc1
  sudo $0 --tag sha-1a2b3c4         # Rollback tức thì về đúng bản commit 1a2b3c4
EOF
      exit 0
      ;;
    *)
      echo "ERROR: Tham số không hợp lệ: $1" >&2
      exit 1
      ;;
  esac
done

cd "$REPO_ROOT"

# 1. Cập nhật mã nguồn/cấu hình nếu chạy chế độ --update
if [ "$DO_UPDATE" -eq 1 ]; then
  echo "=== [1/6] Cập nhật cấu hình & migration từ Git (git pull --ff-only) ==="
  git pull --ff-only
fi

# Nếu truyền --tag thì cập nhật IMAGE_TAG vào vps.env để lưu phiên bản đang triển khai
if [ -n "$TAG_OVERRIDE" ]; then
  if ! printf '%s' "$TAG_OVERRIDE" | grep -Eq '^[A-Za-z0-9._-]+$'; then
    echo "ERROR: Giá trị --tag không hợp lệ: '${TAG_OVERRIDE}'" >&2
    exit 1
  fi
  if [ -w "$VPS_ENV_FILE" ]; then
    if grep -q '^IMAGE_TAG=' "$VPS_ENV_FILE"; then
      sed -i "s|^IMAGE_TAG=.*|IMAGE_TAG=${TAG_OVERRIDE}|" "$VPS_ENV_FILE"
    else
      printf '\nIMAGE_TAG=%s\n' "$TAG_OVERRIDE" >> "$VPS_ENV_FILE"
    fi
    echo "Đã chốt IMAGE_TAG=${TAG_OVERRIDE} trong ${VPS_ENV_FILE}."
  fi
fi

# 2. Kiểm tra chặt cấu hình env, khóa JWT và chứng chỉ Let's Encrypt
echo "=== [2/6] Kiểm tra cấu hình môi trường & chứng chỉ TLS ==="
VALIDATE_ARGS=(--env-file "$VPS_ENV_FILE" --check-certs)
if [ "$SKIP_MIGRATE" -eq 0 ]; then
  VALIDATE_ARGS+=(--migration-env "$MIGRATION_ENV_FILE")
fi
bash "$SCRIPT_DIR/validate-env.sh" "${VALIDATE_ARGS[@]}"

read_env_val() {
  local key="$1"
  awk -F= -v k="$key" '$1 == k {sub(/^[^=]*=/, ""); gsub(/\r$/, ""); gsub(/^["\047]|["\047]$/, ""); print; exit}' "$VPS_ENV_FILE"
}

DB_MODE="$(read_env_val DB_MODE)"
IMAGE_REGISTRY_VAL="$(read_env_val IMAGE_REGISTRY)"
IMAGE_REGISTRY_VAL="${IMAGE_REGISTRY_VAL:-ghcr.io/ngnsusinn}"
IMAGE_TAG_VAL="${TAG_OVERRIDE:-$(read_env_val IMAGE_TAG)}"
IMAGE_TAG_VAL="${IMAGE_TAG_VAL:-latest}"

COMPOSE_CMD=(docker compose --env-file "$VPS_ENV_FILE" -f docker-compose.yml -f docker-compose.vps.yml)
if [ "$DB_MODE" = "vps" ]; then
  COMPOSE_CMD+=(--profile local-db)
fi

run_compose() {
  if [ "$DB_MODE" = "external" ]; then
    IMAGE_TAG="$IMAGE_TAG_VAL" POSTGRES_PASSWORD="unused_when_external_db" "${COMPOSE_CMD[@]}" "$@"
  else
    IMAGE_TAG="$IMAGE_TAG_VAL" "${COMPOSE_CMD[@]}" "$@"
  fi
}

wait_container_healthy() {
  local container="$1"
  local timeout="${2:-180}"
  local elapsed=0
  local status
  while [ "$elapsed" -lt "$timeout" ]; do
    status="$(docker inspect -f '{{if .State.Health}}{{.State.Health.Status}}{{else if .State.Running}}running{{else}}stopped{{end}}' "$container" 2>/dev/null || echo missing)"
    if [ "$status" = "healthy" ]; then
      return 0
    fi
    if [ "$status" = "stopped" ] || [ "$status" = "missing" ]; then
      echo "ERROR: Container ${container} đã dừng (trạng thái: ${status}). Xem log: docker logs --tail 50 ${container}" >&2
      return 1
    fi
    sleep 3
    elapsed=$((elapsed + 3))
  done
  echo "ERROR: Hết thời gian chờ ${container} healthy (${timeout}s, hiện tại: ${status})." >&2
  return 1
}

# 3. Kéo toàn bộ image dựng sẵn từ GHCR (không build trên VPS)
if [ "$LOCAL_BUILD" -eq 1 ]; then
  echo "=== [3/6] Chế độ dự phòng --local-build: build image cục bộ ==="
  run_compose build
elif [ "$SKIP_PULL" -eq 0 ]; then
  echo "=== [3/6] Kéo Docker images từ ${IMAGE_REGISTRY_VAL} (tag: ${IMAGE_TAG_VAL}) ==="
  if ! run_compose pull; then
    echo "" >&2
    echo "ERROR: Không kéo được image từ ${IMAGE_REGISTRY_VAL} với tag '${IMAGE_TAG_VAL}'." >&2
    echo "Kiểm tra lại:" >&2
    echo "  1. Workflow 'Publish Docker Images (GHCR)' trên GitHub Actions đã chạy thành công cho tag '${IMAGE_TAG_VAL}' chưa." >&2
    echo "  2. Nếu GHCR packages đang ở chế độ Private, đăng nhập 1 lần trên VPS:" >&2
    echo "     echo \"<GITHUB_PAT_read_packages>\" | sudo docker login ghcr.io -u <github_user> --password-stdin" >&2
    exit 1
  fi
else
  echo "=== [3/6] Bỏ qua bước pull (--skip-pull) ==="
fi

# 4. Khởi động DB nội bộ (nếu DB_MODE=vps)
if [ "$DB_MODE" = "vps" ]; then
  echo "=== [4/6] Khởi động PostgreSQL 15 nội bộ trên VPS ==="
  run_compose up -d --no-build postgres
  wait_container_healthy "aquacare-postgres" 90
  echo "OK: aquacare-postgres đã sẵn sàng."
else
  echo "=== [4/6] DB_MODE=external: bỏ qua container PostgreSQL cục bộ ==="
  docker network inspect aquacare-net >/dev/null 2>&1 || docker network create aquacare-net >/dev/null
fi

# 5. Chạy Flyway migration độc lập (container tạm --rm)
if [ "$SKIP_MIGRATE" -eq 0 ]; then
  echo "=== [5/6] Chạy Flyway migration độc lập ==="
  bash "$SCRIPT_DIR/migrate.sh" --migration-env "$MIGRATION_ENV_FILE"
else
  echo "=== [5/6] Bỏ qua bước migration (--skip-migrate) ==="
fi

# 6. Khởi chạy toàn bộ stack từ ảnh đã pull (--no-build) và kiểm chứng bảo mật
echo "=== [6/6] Khởi chạy stack production (--no-build) & kiểm tra trạng thái ==="
if [ "$LOCAL_BUILD" -eq 1 ]; then
  run_compose up -d --remove-orphans
else
  run_compose up -d --no-build --remove-orphans
fi

EXPECTED_CONTAINERS=(
  aquacare-acme-http
  aquacare-web
  aquacare-event-bus
  aquacare-mqtt-broker
  aquacare-svc-identity
  aquacare-svc-pond-config
  aquacare-svc-iot-device
  aquacare-svc-commerce-ops
  aquacare-svc-notification
  aquacare-svc-feeding-vision
  aquacare-svc-ai-rag
  aquacare-api-gateway
)
if [ "$DB_MODE" = "vps" ]; then
  EXPECTED_CONTAINERS=(aquacare-postgres "${EXPECTED_CONTAINERS[@]}")
fi

for c in "${EXPECTED_CONTAINERS[@]}"; do
  wait_container_healthy "$c" 180
done

# Xác minh không container microservice nào giữ tài khoản migration
RUNTIME_SVCS=(
  aquacare-svc-identity
  aquacare-svc-pond-config
  aquacare-svc-iot-device
  aquacare-svc-commerce-ops
  aquacare-svc-notification
  aquacare-svc-feeding-vision
  aquacare-svc-ai-rag
)
for svc in "${RUNTIME_SVCS[@]}"; do
  env_dump="$(docker inspect -f '{{range .Config.Env}}{{println .}}{{end}}' "$svc")"
  if printf '%s\n' "$env_dump" | grep -Eq '^(FLYWAY_USER|FLYWAY_PASSWORD|FLYWAY_URL)=.+'; then
    echo "ERROR: Phát hiện biến migration trong container runtime ${svc}!" >&2
    exit 1
  fi
  if printf '%s\n' "$env_dump" | grep -Eq '^FLYWAY_ENABLED=true$'; then
    echo "ERROR: FLYWAY_ENABLED vẫn đang bật trong container runtime ${svc}!" >&2
    exit 1
  fi
done

echo ""
run_compose ps
echo ""
echo "OK: Triển khai AquaCare trên VPS thành công (version: ${IMAGE_TAG_VAL})!"
echo "  - Web : https://$(read_env_val WEB_DOMAIN)"
echo "  - API : https://$(read_env_val API_DOMAIN)"
echo "  - MQTT: tls://$(read_env_val MQTT_DOMAIN):8883"
