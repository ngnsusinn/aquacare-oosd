#!/bin/sh
set -eu

if [ -z "${RABBITMQ_DEFAULT_USER:-}" ] || [ -z "${RABBITMQ_DEFAULT_PASS:-}" ]; then
  echo "ERROR: RABBITMQ_DEFAULT_USER and RABBITMQ_DEFAULT_PASS must be set in .env" >&2
  exit 1
fi

VHOST="${RABBITMQ_DEFAULT_VHOST:-/}"
OUT_FILE="/var/lib/rabbitmq/definitions.generated.json"

# Compute RabbitMQ salted SHA-256 password hash (rabbit_password_hashing_sha256)
SALT_HEX=$(openssl rand -hex 4)
SALT_BIN=$(mktemp)
printf '%b' "$(echo "$SALT_HEX" | sed 's/../\\x&/g')" > "$SALT_BIN"
PASS_HASH=$(
  { cat "$SALT_BIN"; printf '%s' "$RABBITMQ_DEFAULT_PASS"; } \
    | openssl dgst -sha256 -binary \
    | { cat "$SALT_BIN"; cat; } \
    | base64 | tr -d '\n'
)
rm -f "$SALT_BIN"

# Merge runtime credentials from .env with declarative topology in /etc/rabbitmq/definitions.json
TOPOLOGY_BODY=$(sed '1s/^[[:space:]]*{//' /etc/rabbitmq/definitions.json)
rm -f "$OUT_FILE"
cat > "$OUT_FILE" <<EOF
{
  "users": [
    {
      "name": "${RABBITMQ_DEFAULT_USER}",
      "password_hash": "${PASS_HASH}",
      "hashing_algorithm": "rabbit_password_hashing_sha256",
      "tags": ["administrator"]
    }
  ],
  "vhosts": [
    { "name": "${VHOST}" }
  ],
  "permissions": [
    {
      "user": "${RABBITMQ_DEFAULT_USER}",
      "vhost": "${VHOST}",
      "configure": ".*",
      "write": ".*",
      "read": ".*"
    }
  ],
${TOPOLOGY_BODY}
EOF
chmod 0600 "$OUT_FILE"
chown rabbitmq:rabbitmq "$OUT_FILE" 2>/dev/null || true

exec docker-entrypoint.sh "$@"
