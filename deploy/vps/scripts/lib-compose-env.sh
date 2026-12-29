#!/usr/bin/env bash
# =============================================================================
# Thư viện dùng chung cho các script triển khai VPS (S3-14):
#   - Chuẩn hóa đường dẫn đa nền tảng (Linux / Git Bash)
#   - Đọc biến từ file dotenv khớp quy tắc Docker Compose (bỏ inline comment, last-wins)
#   - Tạo danh sách -u <VAR> thống nhất để lọc sạch biến môi trường từ shell
#     trước mọi lệnh `docker compose` (config, pull, build, up, ps)
# =============================================================================

ALL_VPS_ENV_KEYS=(
  WEB_DOMAIN API_DOMAIN MQTT_DOMAIN CERTBOT_EMAIL
  IMAGE_REGISTRY IMAGE_TAG
  VPS_SECRETS_DIR VPS_CERTS_DIR VPS_CERTBOT_WEBROOT
  VITE_KONG_BASE_URL KONG_CORS_ORIGINS WS_ALLOWED_ORIGIN_PATTERNS
  KONG_LOG_LEVEL KONG_RATE_LIMIT_MINUTE KONG_AUTH_RATE_LIMIT_MINUTE
  RABBITMQ_DEFAULT_USER RABBITMQ_DEFAULT_PASS RABBITMQ_DEFAULT_VHOST
  RABBITMQ_USERNAME RABBITMQ_PASSWORD
  MOSQUITTO_TLS_PORT MQTT_USERNAME MQTT_PASSWORD MQTT_TLS_HEALTHCHECK_HOST MQTT_NODE_ACCOUNTS
  DB_MODE POSTGRES_USER POSTGRES_DB POSTGRES_PASSWORD
  DB_HOST DB_PORT DB_NAME DB_SSLMODE
  DB_USER_IDENTITY DB_USER_POND_CONFIG DB_USER_IOT_DEVICE
  DB_USER_FEEDING_VISION DB_USER_AI_RAG DB_USER_COMMERCE_OPS DB_USER_NOTIFICATION
  DB_PASSWORD_IDENTITY DB_PASSWORD_POND_CONFIG DB_PASSWORD_IOT_DEVICE
  DB_PASSWORD_FEEDING_VISION DB_PASSWORD_AI_RAG DB_PASSWORD_COMMERCE_OPS DB_PASSWORD_NOTIFICATION
  FLYWAY_ENABLED FLYWAY_HISTORY_SCHEMA FLYWAY_URL FLYWAY_USER FLYWAY_PASSWORD
  JWT_ISSUER JWT_KEY_ID JWT_ALLOW_EPHEMERAL_KEY
  JWT_PUBLIC_KEY JWT_PUBLIC_KEY_LOCATION JWT_PRIVATE_KEY JWT_PRIVATE_KEY_LOCATION
  SEED_USERS_ENABLED SEED_USER_PASSWORD
)

# Các biến Compose bổ sung trong infra/ & services/ + biến điều khiển của Docker Compose CLI
EXTRA_COMPOSE_ENV_KEYS=(
  APP_LOG_LEVEL LOG_LEVEL
  AUDIT_CONSUMER_ENABLED LOGIN_MAX_FAILED_ATTEMPTS LOGIN_LOCKOUT_SECONDS
  DB_SEARCH_PATH_FEEDING_VISION DB_SEARCH_PATH_AI_RAG
  JWT_JWK_SET_URI POND_CONFIG_BASE_URL
  KONG_HTTP_PORT KONG_HTTPS_PORT KONG_WEB_DOMAIN KONG_API_DOMAIN KONG_WEB_UPSTREAM_URL
  KONG_SSL_CERT KONG_SSL_CERT_KEY KONG_PROXY_LISTEN
  MQTT_TLS_EXTRA_SAN MQTT_URL MQTT_CLIENT_ID
  RABBITMQ_HOST RABBITMQ_PORT RABBITMQ_VHOST
  SVC_IDENTITY_PORT SVC_POND_CONFIG_PORT SVC_IOT_DEVICE_PORT
  SVC_FEEDING_VISION_PORT SVC_AI_RAG_PORT SVC_COMMERCE_OPS_PORT SVC_NOTIFICATION_PORT
  COMPOSE_FILE COMPOSE_PROFILES COMPOSE_ENV_FILES COMPOSE_PROJECT_NAME
  COMPOSE_IGNORE_ORPHANS COMPOSE_COMPATIBILITY COMPOSE_PATH_SEPARATOR
  COMPOSE_REMOVE_ORPHANS COMPOSE_PARALLEL_LIMIT
)

to_tool_path() {
  local p="$1"
  if command -v cygpath >/dev/null 2>&1; then
    cygpath -m "$p"
  else
    printf '%s' "$p"
  fi
}

# Đọc giá trị của 1 biến trong file dotenv theo quy tắc Docker Compose:
# - Bỏ dòng trống, comment bắt đầu bằng #
# - Hỗ trợ khoảng trắng quanh key và tiền tố 'export '
# - Bỏ inline comment sau khoảng trắng ở giá trị không ngoặc, hoặc sau dấu ngoặc đóng
# - Nếu biến xuất hiện nhiều lần, lấy giá trị cuối cùng (last-wins)
read_dotenv_var() {
  local file_path="$1"
  local target_key="$2"
  local line k val found=""
  while IFS= read -r line || [ -n "$line" ]; do
    line="${line%$'\r'}"
    if [[ "$line" =~ ^[[:space:]]*$ ]] || [[ "$line" =~ ^[[:space:]]*# ]]; then
      continue
    fi
    if [[ "$line" != *"="* ]]; then
      continue
    fi
    k="${line%%=*}"
    val="${line#*=}"
    k="$(printf '%s' "$k" | sed -E 's/^[[:space:]]+//; s/^export[[:space:]]+//; s/^[[:space:]]+//; s/[[:space:]]+$//')"
    if [ "$k" != "$target_key" ]; then
      continue
    fi
    val="${val#"${val%%[![:space:]]*}"}"
    if [[ "$val" =~ ^\"(([^\"\\]|\\.)*)\"([[:space:]]*(#.*)?)?$ ]]; then
      val="${BASH_REMATCH[1]}"
    elif [[ "$val" =~ ^\'([^\']*)\'([[:space:]]*(#.*)?)?$ ]]; then
      val="${BASH_REMATCH[1]}"
    else
      val="$(printf '%s' "$val" | sed -E 's/[[:space:]]+#.*$//; s/[[:space:]]+$//')"
    fi
    found="$val"
  done < "$file_path"
  printf '%s' "$found"
}

# Xây dựng mảng tham số `-u <VAR>` để xóa mọi biến ứng dụng / Compose kế thừa từ shell,
# bảo đảm `validate-env.sh`, `deploy.sh` và `issue-certs.sh` chạy Docker Compose với
# CÙNG một môi trường đã lọc (100% bám theo --env-file).
collect_compose_unset_args() {
  local -n _out_args="$1"
  local env_file="${2:-}"
  local compose_dir="${3:-}"
  if [ "$#" -ge 3 ]; then
    shift 3
  else
    shift "$#"
  fi

  _out_args=()
  local -A _seen=()
  local k line cf ref

  for k in "${ALL_VPS_ENV_KEYS[@]}" "${EXTRA_COMPOSE_ENV_KEYS[@]}" "$@"; do
    if [[ "$k" =~ ^[A-Za-z_][A-Za-z0-9_]*$ ]]; then
      _seen["$k"]=1
    fi
  done

  if [ -n "$env_file" ] && [ -f "$env_file" ]; then
    while IFS= read -r line || [ -n "$line" ]; do
      line="${line%$'\r'}"
      if [[ "$line" =~ ^[[:space:]]*$ ]] || [[ "$line" =~ ^[[:space:]]*# ]]; then
        continue
      fi
      if [[ "$line" != *"="* ]]; then
        continue
      fi
      k="${line%%=*}"
      k="$(printf '%s' "$k" | sed -E 's/^[[:space:]]+//; s/^export[[:space:]]+//; s/^[[:space:]]+//; s/[[:space:]]+$//')"
      if [[ "$k" =~ ^[A-Za-z_][A-Za-z0-9_]*$ ]]; then
        _seen["$k"]=1
      fi
    done < "$env_file"
  fi

  if [ -n "$compose_dir" ] && [ -d "$compose_dir" ]; then
    for cf in \
      "${compose_dir}/docker-compose.yml" \
      "${compose_dir}/docker-compose.vps.yml" \
      "${compose_dir}/infra/docker-compose.yml" \
      "${compose_dir}/services/docker-compose.java.yml" \
      "${compose_dir}/services/docker-compose.python.yml"
    do
      [ -f "$cf" ] || continue
      while IFS= read -r ref; do
        k="${ref#\$\{}"
        if [[ "$k" =~ ^[A-Za-z_][A-Za-z0-9_]*$ ]]; then
          _seen["$k"]=1
        fi
      done < <(grep -Eo '\$\{[A-Za-z_][A-Za-z0-9_]*' "$cf" 2>/dev/null | sort -u || true)
    done
  fi

  for k in "${!_seen[@]}"; do
    _out_args+=(-u "$k")
  done
}
