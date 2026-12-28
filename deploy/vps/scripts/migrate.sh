#!/usr/bin/env bash
set -euo pipefail

# =============================================================================
# Chạy Flyway migration độc lập bằng container tạm (--rm) trên aquacare-net.
# Container microservice runtime KHÔNG BAO GIỜ giữ tài khoản migration (S3-14).
# =============================================================================

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/../../.." && pwd)"
MIGRATION_ENV_FILE="${MIGRATION_ENV_FILE:-/etc/aquacare/migration.env}"
FLYWAY_IMAGE="${FLYWAY_IMAGE:-flyway/flyway:10}"

while [ $# -gt 0 ]; do
  case "$1" in
    --migration-env) MIGRATION_ENV_FILE="$2"; shift 2 ;;
    -h|--help)
      echo "Cách dùng: sudo $0 [--migration-env /etc/aquacare/migration.env]"
      exit 0
      ;;
    *)
      echo "ERROR: Tham số không hợp lệ: $1" >&2
      exit 1
      ;;
  esac
done

if [ ! -f "$MIGRATION_ENV_FILE" ]; then
  echo "ERROR: Không tìm thấy file cấu hình migration: ${MIGRATION_ENV_FILE}" >&2
  exit 1
fi

read_mig_val() {
  local key="$1"
  awk -F= -v k="$key" '$1 == k {sub(/^[^=]*=/, ""); gsub(/\r$/, ""); gsub(/^["'\'']|["'\'']$/, ""); print; exit}' "$MIGRATION_ENV_FILE"
}

FLYWAY_URL_VAL="$(read_mig_val FLYWAY_URL)"
FLYWAY_USER_VAL="$(read_mig_val FLYWAY_USER)"
FLYWAY_PASS_VAL="$(read_mig_val FLYWAY_PASSWORD)"
HISTORY_SCHEMA="$(read_mig_val FLYWAY_HISTORY_SCHEMA)"
HISTORY_SCHEMA="${HISTORY_SCHEMA:-flyway_admin}"

for req in FLYWAY_URL_VAL FLYWAY_USER_VAL FLYWAY_PASS_VAL; do
  if [ -z "${!req}" ]; then
    echo "ERROR: Thiếu biến ${req%_VAL} trong ${MIGRATION_ENV_FILE}" >&2
    exit 1
  fi
done

if ! docker network inspect aquacare-net >/dev/null 2>&1; then
  echo "ERROR: Chưa có mạng Docker 'aquacare-net'. Hãy chạy qua deploy.sh hoặc khởi động postgres trước." >&2
  exit 1
fi

MIGRATED_COUNT=0
for svc_dir in "${REPO_ROOT}"/services/svc-*; do
  [ -d "$svc_dir" ] || continue
  mig_dir="${svc_dir}/src/main/resources/db/migration"
  [ -d "$mig_dir" ] || continue
  if ! find "$mig_dir" -maxdepth 1 -type f -name 'V*.sql' | grep -q .; then
    continue
  fi

  svc_name="$(basename "$svc_dir")"
  history_table="flyway_history_$(printf '%s' "$svc_name" | tr '-' '_')"

  echo "Đang chạy Flyway migration cho ${svc_name} (bảng lịch sử: ${HISTORY_SCHEMA}.${history_table})..."
  docker run --rm \
    --network aquacare-net \
    --env-file "$MIGRATION_ENV_FILE" \
    -v "${mig_dir}:/flyway/sql:ro" \
    "$FLYWAY_IMAGE" \
    -defaultSchema="$HISTORY_SCHEMA" \
    -schemas="$HISTORY_SCHEMA" \
    -table="$history_table" \
    -baselineOnMigrate=true \
    -baselineVersion=0 \
    -createSchemas=false \
    migrate

  MIGRATED_COUNT=$((MIGRATED_COUNT + 1))
done

echo "OK: Đã hoàn tất Flyway migration cho ${MIGRATED_COUNT} dịch vụ (container tạm đã tự xóa)."
