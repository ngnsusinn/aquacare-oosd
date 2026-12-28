#!/usr/bin/env bash
set -euo pipefail

# =============================================================================
# Kiểm tra cấu hình môi trường VPS trước khi triển khai (S3-14 AC #5)
# Dừng ngay với exit code 1 và báo rõ TÊN BIẾN nếu:
#   - Thiếu biến môi trường bắt buộc
#   - Còn mật khẩu mặc định / placeholder / mật khẩu yếu (< 12 ký tự)
#   - Cấu hình CORS / WebSocket / tên miền không đúng hoặc chứa wildcard '*'
#   - Container runtime còn bật Flyway hoặc giữ tài khoản migration
# =============================================================================

VPS_ENV_FILE="${VPS_ENV_FILE:-/etc/aquacare/vps.env}"
MIGRATION_ENV_FILE=""
SKIP_FILE_CHECKS=0
CHECK_CERTS=0

while [ $# -gt 0 ]; do
  case "$1" in
    --env-file)
      VPS_ENV_FILE="$2"
      shift 2
      ;;
    --migration-env)
      MIGRATION_ENV_FILE="$2"
      shift 2
      ;;
    --skip-file-checks)
      SKIP_FILE_CHECKS=1
      shift
      ;;
    --check-certs)
      CHECK_CERTS=1
      shift
      ;;
    -h|--help)
      echo "Cách dùng: $0 [--env-file /etc/aquacare/vps.env] [--migration-env /etc/aquacare/migration.env] [--skip-file-checks] [--check-certs]"
      exit 0
      ;;
    *)
      echo "ERROR: Tham số không hợp lệ: $1" >&2
      exit 1
      ;;
  esac
done

if [ ! -f "$VPS_ENV_FILE" ]; then
  echo "ERROR: Không tìm thấy file cấu hình VPS: $VPS_ENV_FILE" >&2
  echo "Hãy tạo từ deploy/vps/.env.vps.example hoặc chạy: sudo ./deploy/vps/scripts/init-vps-secrets.sh" >&2
  exit 1
fi

declare -A ENV_MAP=()
declare -A MIG_MAP=()
ERROR_COUNT=0

add_error() {
  local var_name="$1"
  local message="$2"
  echo "ERROR [${var_name}]: ${message}" >&2
  ERROR_COUNT=$((ERROR_COUNT + 1))
}

parse_env_file() {
  local file_path="$1"
  local -n target_map="$2"
  local line key val
  while IFS= read -r line || [ -n "$line" ]; do
    line="${line%$'\r'}"
    # Bỏ dòng trống và comment
    if [[ "$line" =~ ^[[:space:]]*$ ]] || [[ "$line" =~ ^[[:space:]]*# ]]; then
      continue
    fi
    if [[ "$line" != *"="* ]]; then
      continue
    fi
    key="${line%%=*}"
    val="${line#*=}"
    # Bỏ khoảng trắng quanh key (và prefix 'export ' nếu có)
    key="${key#export }"
    key="$(printf '%s' "$key" | sed 's/^[[:space:]]*//;s/[[:space:]]*$//')"
    if [[ ! "$key" =~ ^[A-Za-z_][A-Za-z0-9_]*$ ]]; then
      continue
    fi
    # Bỏ cặp dấu nháy bao ngoài nếu có
    if [[ "$val" =~ ^\"(.*)\"$ ]]; then
      val="${BASH_REMATCH[1]}"
    elif [[ "$val" =~ ^\'(.*)\'$ ]]; then
      val="${BASH_REMATCH[1]}"
    fi
    target_map["$key"]="$val"
  done < "$file_path"
}

get_env() {
  local key="$1"
  printf '%s' "${ENV_MAP[$key]:-}"
}

get_mig() {
  local key="$1"
  printf '%s' "${MIG_MAP[$key]:-}"
}

require_var() {
  local key="$1"
  local val
  val="$(get_env "$key")"
  if [ -z "$(printf '%s' "$val" | tr -d '[:space:]')" ]; then
    add_error "$key" "thiếu biến môi trường bắt buộc hoặc đang để trống"
    return 1
  fi
  return 0
}

is_weak_or_default_secret() {
  local val="$1"
  local lower
  lower="$(printf '%s' "$val" | tr '[:upper:]' '[:lower:]')"
  if [ "${#val}" -lt 12 ]; then
    return 0
  fi
  case "$lower" in
    change_me*|changeme*|replace_me*|your_*|default*|password*|pass123*|123456*|admin|root|postgres|guest|test|secret|aquacare|sim-dev-pass|iot-dev-pass|example*)
      return 0
      ;;
    *change_me*|*changeme*|*replace_me*)
      return 0
      ;;
  esac
  return 1
}

check_secret_var() {
  local key="$1"
  local val
  if ! require_var "$key"; then
    return
  fi
  val="$(get_env "$key")"
  if is_weak_or_default_secret "$val"; then
    add_error "$key" "còn mật khẩu mặc định/placeholder hoặc quá yếu (< 12 ký tự)"
  fi
}

check_domain_var() {
  local key="$1"
  local val lower
  if ! require_var "$key"; then
    return
  fi
  val="$(get_env "$key")"
  lower="$(printf '%s' "$val" | tr '[:upper:]' '[:lower:]')"
  if ! printf '%s' "$val" | grep -Eq '^[A-Za-z0-9]([A-Za-z0-9-]{0,61}[A-Za-z0-9])?(\.[A-Za-z0-9]([A-Za-z0-9-]{0,61}[A-Za-z0-9])?)+$'; then
    add_error "$key" "không phải tên miền hợp lệ ('$val')"
    return
  fi
  if printf '%s' "$val" | grep -Eq '^([0-9]{1,3}\.){3}[0-9]{1,3}$'; then
    add_error "$key" "phải là tên miền thật, không dùng địa chỉ IP ('$val')"
    return
  fi
  case "$lower" in
    localhost|*.localhost|*.local|example.com|*.example.com|example.org|*.example.org|example.net|*.example.net)
      add_error "$key" "còn giá trị mẫu/cục bộ ('$val'); hãy thay bằng tên miền thật trên Cloudflare"
      ;;
  esac
}

parse_env_file "$VPS_ENV_FILE" ENV_MAP

# 1. Tên miền & Certbot email
check_domain_var "WEB_DOMAIN"
check_domain_var "API_DOMAIN"
check_domain_var "MQTT_DOMAIN"

WEB_DOMAIN="$(get_env WEB_DOMAIN)"
API_DOMAIN="$(get_env API_DOMAIN)"
MQTT_DOMAIN="$(get_env MQTT_DOMAIN)"

if [ -n "$WEB_DOMAIN" ] && [ -n "$API_DOMAIN" ] && [ "$WEB_DOMAIN" = "$API_DOMAIN" ]; then
  add_error "API_DOMAIN" "đang trùng WEB_DOMAIN ('$WEB_DOMAIN'); cấu hình tách 2 tên miền yêu cầu WEB_DOMAIN và API_DOMAIN khác nhau"
fi
if [ -n "$MQTT_DOMAIN" ] && { [ "$MQTT_DOMAIN" = "$WEB_DOMAIN" ] || [ "$MQTT_DOMAIN" = "$API_DOMAIN" ]; }; then
  add_error "MQTT_DOMAIN" "tên miền MQTT phải tách riêng khỏi WEB_DOMAIN và API_DOMAIN"
fi

if require_var "CERTBOT_EMAIL"; then
  CERTBOT_EMAIL="$(get_env CERTBOT_EMAIL)"
  LOWER_EMAIL="$(printf '%s' "$CERTBOT_EMAIL" | tr '[:upper:]' '[:lower:]')"
  if ! printf '%s' "$CERTBOT_EMAIL" | grep -Eq '^[^[:space:]@]+@[^[:space:]@]+\.[^[:space:]@]+$'; then
    add_error "CERTBOT_EMAIL" "không phải địa chỉ email hợp lệ ('$CERTBOT_EMAIL')"
  elif [[ "$LOWER_EMAIL" == *"@example.com" ]] || [[ "$LOWER_EMAIL" == *"@example.org" ]]; then
    add_error "CERTBOT_EMAIL" "còn email mẫu ('$CERTBOT_EMAIL'); hãy điền email thật nhận thông báo Let's Encrypt"
  fi
fi

# 1b. Registry & version tag cho ảnh dựng sẵn từ GHCR (nếu khai báo)
IMG_REG="$(get_env IMAGE_REGISTRY)"
if [ -n "$IMG_REG" ] && ! printf '%s' "$IMG_REG" | grep -Eq '^[a-z0-9._/-]+$'; then
  add_error "IMAGE_REGISTRY" "định dạng registry không hợp lệ ('${IMG_REG}', chỉ chấp nhận chữ thường, số và . _ / -)"
fi
IMG_TAG="$(get_env IMAGE_TAG)"
if [ -n "$IMG_TAG" ] && ! printf '%s' "$IMG_TAG" | grep -Eq '^[A-Za-z0-9._-]+$'; then
  add_error "IMAGE_TAG" "tag phiên bản image không hợp lệ ('${IMG_TAG}')"
fi

# 2. Web / CORS / WebSocket origin chặt theo đúng tên miền HTTPS
EXPECTED_API_URL="https://${API_DOMAIN}"
EXPECTED_WEB_ORIGIN="https://${WEB_DOMAIN}"

if require_var "VITE_KONG_BASE_URL"; then
  VAL="$(get_env VITE_KONG_BASE_URL)"
  if [ -n "$API_DOMAIN" ] && [ "$VAL" != "$EXPECTED_API_URL" ]; then
    add_error "VITE_KONG_BASE_URL" "phải bằng chính xác '${EXPECTED_API_URL}' (hiện tại: '${VAL}')"
  fi
fi

if require_var "KONG_CORS_ORIGINS"; then
  VAL="$(get_env KONG_CORS_ORIGINS)"
  if [[ "$VAL" == *"*"* ]]; then
    add_error "KONG_CORS_ORIGINS" "không được chứa wildcard '*'"
  elif [ -n "$WEB_DOMAIN" ] && [ "$VAL" != "$EXPECTED_WEB_ORIGIN" ]; then
    add_error "KONG_CORS_ORIGINS" "phải bằng chính xác '${EXPECTED_WEB_ORIGIN}' (hiện tại: '${VAL}')"
  fi
fi

if require_var "WS_ALLOWED_ORIGIN_PATTERNS"; then
  VAL="$(get_env WS_ALLOWED_ORIGIN_PATTERNS)"
  if [[ "$VAL" == *"*"* ]]; then
    add_error "WS_ALLOWED_ORIGIN_PATTERNS" "không được chứa wildcard '*'"
  elif [ -n "$WEB_DOMAIN" ] && [ "$VAL" != "$EXPECTED_WEB_ORIGIN" ]; then
    add_error "WS_ALLOWED_ORIGIN_PATTERNS" "phải bằng chính xác '${EXPECTED_WEB_ORIGIN}' (hiện tại: '${VAL}')"
  fi
fi

MQTT_HC_HOST="$(get_env MQTT_TLS_HEALTHCHECK_HOST)"
if [ -n "$MQTT_HC_HOST" ] && [ -n "$MQTT_DOMAIN" ] && [ "$MQTT_HC_HOST" != "$MQTT_DOMAIN" ]; then
  add_error "MQTT_TLS_HEALTHCHECK_HOST" "phải khớp MQTT_DOMAIN ('${MQTT_DOMAIN}'), hiện tại: '${MQTT_HC_HOST}'"
fi

# 3. RabbitMQ & Mosquitto credentials
if require_var "RABBITMQ_DEFAULT_USER"; then
  if [ "$(printf '%s' "$(get_env RABBITMQ_DEFAULT_USER)" | tr '[:upper:]' '[:lower:]')" = "guest" ]; then
    add_error "RABBITMQ_DEFAULT_USER" "không được dùng tài khoản mặc định 'guest'"
  fi
fi
check_secret_var "RABBITMQ_DEFAULT_PASS"

if require_var "MQTT_USERNAME"; then
  if [ "$(printf '%s' "$(get_env MQTT_USERNAME)" | tr '[:upper:]' '[:lower:]')" = "guest" ]; then
    add_error "MQTT_USERNAME" "không được dùng tài khoản mặc định 'guest'"
  fi
fi
check_secret_var "MQTT_PASSWORD"

if require_var "MQTT_NODE_ACCOUNTS"; then
  RAW_NODES="$(get_env MQTT_NODE_ACCOUNTS)"
  IFS=',' read -r -a NODE_ITEMS <<< "$RAW_NODES"
  for item in "${NODE_ITEMS[@]}"; do
    node_mac="${item%%:*}"
    node_pass="${item#*:}"
    if ! printf '%s' "$node_mac" | grep -Eq '^[0-9A-F]{12}$' || [ -z "$node_pass" ] || [ "$node_pass" = "$item" ]; then
      add_error "MQTT_NODE_ACCOUNTS" "mục '${node_mac}' sai định dạng (phải là MAC_12_HEX_HOA:mat_khau)"
    elif is_weak_or_default_secret "$node_pass"; then
      add_error "MQTT_NODE_ACCOUNTS" "bo mạch '${node_mac}' đang dùng mật khẩu mặc định hoặc yếu (< 12 ký tự)"
    fi
  done
fi

# 4. Cơ sở dữ liệu & 7 role runtime
require_var "DB_MODE" || true
DB_MODE="$(get_env DB_MODE)"
require_var "DB_HOST" || true
require_var "DB_PORT" || true
require_var "DB_NAME" || true
require_var "DB_SSLMODE" || true

if [ "$DB_MODE" = "vps" ]; then
  require_var "POSTGRES_USER" || true
  require_var "POSTGRES_DB" || true
  check_secret_var "POSTGRES_PASSWORD"
  if [ "$(get_env DB_HOST)" != "postgres" ]; then
    add_error "DB_HOST" "khi DB_MODE=vps thì DB_HOST phải là 'postgres' (mạng nội bộ Docker)"
  fi
elif [ "$DB_MODE" = "external" ]; then
  if [ "$(get_env DB_HOST)" = "postgres" ] || [ "$(get_env DB_HOST)" = "localhost" ] || [ "$(get_env DB_HOST)" = "127.0.0.1" ]; then
    add_error "DB_HOST" "khi DB_MODE=external thì DB_HOST phải là máy chủ PostgreSQL/Supabase bên ngoài"
  fi
  case "$(get_env DB_SSLMODE)" in
    require|verify-ca|verify-full) ;;
    *)
      add_error "DB_SSLMODE" "khi DB_MODE=external thì DB_SSLMODE phải là require, verify-ca hoặc verify-full"
      ;;
  esac
elif [ -n "$DB_MODE" ]; then
  add_error "DB_MODE" "chỉ chấp nhận 'vps' hoặc 'external' (hiện tại: '${DB_MODE}')"
fi

for db_pw_var in \
  DB_PASSWORD_IDENTITY \
  DB_PASSWORD_POND_CONFIG \
  DB_PASSWORD_IOT_DEVICE \
  DB_PASSWORD_FEEDING_VISION \
  DB_PASSWORD_AI_RAG \
  DB_PASSWORD_COMMERCE_OPS \
  DB_PASSWORD_NOTIFICATION
do
  check_secret_var "$db_pw_var"
done

# 5. Cô lập tài khoản migration & tắt các cờ dev nguy hiểm trên runtime
require_var "JWT_ISSUER" || true

FLYWAY_ENABLED_VAL="$(printf '%s' "$(get_env FLYWAY_ENABLED)" | tr '[:upper:]' '[:lower:]')"
if [ -n "$FLYWAY_ENABLED_VAL" ] && [ "$FLYWAY_ENABLED_VAL" != "false" ]; then
  add_error "FLYWAY_ENABLED" "phải đặt là 'false' trên môi trường VPS (chạy migration riêng bằng migrate.sh)"
fi

for forbidden_mig_var in FLYWAY_USER FLYWAY_PASSWORD FLYWAY_URL; do
  if [ -n "$(get_env "$forbidden_mig_var")" ]; then
    add_error "$forbidden_mig_var" "không được lưu tài khoản/URL migration trong file env runtime; hãy chuyển sang /etc/aquacare/migration.env"
  fi
done

EPHEMERAL_VAL="$(printf '%s' "$(get_env JWT_ALLOW_EPHEMERAL_KEY)" | tr '[:upper:]' '[:lower:]')"
if [ -n "$EPHEMERAL_VAL" ] && [ "$EPHEMERAL_VAL" != "false" ]; then
  add_error "JWT_ALLOW_EPHEMERAL_KEY" "phải đặt là 'false' trên VPS"
fi

SEED_VAL="$(printf '%s' "$(get_env SEED_USERS_ENABLED)" | tr '[:upper:]' '[:lower:]')"
if [ -n "$SEED_VAL" ] && [ "$SEED_VAL" != "false" ]; then
  add_error "SEED_USERS_ENABLED" "phải đặt là 'false' trên VPS"
fi
if [ -n "$(get_env SEED_USER_PASSWORD)" ]; then
  add_error "SEED_USER_PASSWORD" "không được đặt mật khẩu seed dev trên VPS"
fi

# 6. Kiểm tra file migration.env nếu được truyền vào
if [ -n "$MIGRATION_ENV_FILE" ]; then
  if [ ! -f "$MIGRATION_ENV_FILE" ]; then
    add_error "MIGRATION_ENV_FILE" "không tìm thấy file cấu hình migration: ${MIGRATION_ENV_FILE}"
  else
    parse_env_file "$MIGRATION_ENV_FILE" MIG_MAP
    for mvar in FLYWAY_URL FLYWAY_USER FLYWAY_PASSWORD; do
      if [ -z "$(get_mig "$mvar")" ]; then
        add_error "${mvar}" "thiếu biến bắt buộc trong ${MIGRATION_ENV_FILE}"
      fi
    done
    if [ -n "$(get_mig FLYWAY_PASSWORD)" ] && is_weak_or_default_secret "$(get_mig FLYWAY_PASSWORD)"; then
      add_error "FLYWAY_PASSWORD" "trong ${MIGRATION_ENV_FILE} còn mật khẩu mặc định hoặc yếu (< 12 ký tự)"
    fi
  fi
fi

# 7. Kiểm tra tệp khóa JWT & chứng chỉ TLS trên VPS
if [ "$SKIP_FILE_CHECKS" -eq 0 ]; then
  SECRETS_DIR="${ENV_MAP[VPS_SECRETS_DIR]:-/etc/aquacare/secrets}"
  CERTS_DIR="${ENV_MAP[VPS_CERTS_DIR]:-/etc/aquacare/certs}"

  JWT_PRIV="${SECRETS_DIR}/jwt/jwt-private.pem"
  JWT_PUB="${SECRETS_DIR}/jwt/jwt-public.pem"

  if [ ! -r "$JWT_PRIV" ]; then
    add_error "VPS_SECRETS_DIR" "thiếu hoặc không đọc được khóa ký JWT: ${JWT_PRIV}"
  elif grep -q '^-----BEGIN RSA PRIVATE KEY-----$' "$JWT_PRIV"; then
    add_error "VPS_SECRETS_DIR" "${JWT_PRIV} ở định dạng PKCS#1; svc-identity yêu cầu PKCS#8 (-----BEGIN PRIVATE KEY-----)"
  elif ! grep -q '^-----BEGIN PRIVATE KEY-----$' "$JWT_PRIV"; then
    add_error "VPS_SECRETS_DIR" "${JWT_PRIV} không phải file PKCS#8 PEM hợp lệ"
  fi

  if [ ! -r "$JWT_PUB" ]; then
    add_error "VPS_SECRETS_DIR" "thiếu hoặc không đọc được khóa công khai JWT: ${JWT_PUB}"
  elif ! grep -q '^-----BEGIN PUBLIC KEY-----$' "$JWT_PUB"; then
    add_error "VPS_SECRETS_DIR" "${JWT_PUB} không phải file X.509 PEM PUBLIC KEY hợp lệ"
  fi

  if [ "$CHECK_CERTS" -eq 1 ]; then
    for cert_path in \
      "${CERTS_DIR}/kong/fullchain.pem" \
      "${CERTS_DIR}/kong/privkey.pem" \
      "${CERTS_DIR}/mosquitto/ca.crt" \
      "${CERTS_DIR}/mosquitto/server.crt" \
      "${CERTS_DIR}/mosquitto/server.key"
    do
      if [ ! -r "$cert_path" ]; then
        add_error "VPS_CERTS_DIR" "thiếu hoặc không đọc được tệp chứng chỉ TLS: ${cert_path} (chạy issue-certs.sh trước)"
      fi
    done
    if [ -e "${CERTS_DIR}/mosquitto/ca.key" ]; then
      add_error "VPS_CERTS_DIR" "phát hiện ${CERTS_DIR}/mosquitto/ca.key — không đặt ca.key khi dùng chứng chỉ CA công khai"
    fi
  fi
fi

if [ "$ERROR_COUNT" -gt 0 ]; then
  echo "FAIL: Phát hiện ${ERROR_COUNT} lỗi cấu hình môi trường VPS. Đã dừng triển khai." >&2
  exit 1
fi

echo "OK: Cấu hình môi trường VPS hợp lệ (${VPS_ENV_FILE})."
