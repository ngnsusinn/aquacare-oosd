#!/bin/sh
set -eu

if [ -z "${RABBITMQ_DEFAULT_USER:-}" ] || [ -z "${RABBITMQ_DEFAULT_PASS:-}" ]; then
  echo "ERROR: RABBITMQ_DEFAULT_USER and RABBITMQ_DEFAULT_PASS must be set in .env" >&2
  exit 1
fi

VHOST="${RABBITMQ_DEFAULT_VHOST:-/}"
OUT_FILE="/var/lib/rabbitmq/definitions.generated.json"

json_escape() {
  printf '%s' "$1" | awk '
    BEGIN { ORS = "" }
    {
      if (NR > 1) printf "\\n"
      gsub(/\\/, "\\\\")
      gsub(/"/, "\\\"")
      printf "%s", $0
    }
  '
}

USER_JSON=$(json_escape "$RABBITMQ_DEFAULT_USER")
VHOST_JSON=$(json_escape "$VHOST")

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

# Merge runtime credentials from .env with declarative topology in /etc/rabbitmq/definitions.json.
# Substitute ${RABBITMQ_DEFAULT_VHOST} using literal string indexing so characters like /, &, \ are safe.
TOPOLOGY_BODY=$(
  VHOST_JSON="$VHOST_JSON" awk '
    BEGIN {
      target = "${RABBITMQ_DEFAULT_VHOST}"
      repl = ENVIRON["VHOST_JSON"]
    }
    NR == 1 {
      sub(/^[[:space:]]*\{/, "")
    }
    {
      line = $0
      out = ""
      while ((idx = index(line, target)) > 0) {
        out = out substr(line, 1, idx - 1) repl
        line = substr(line, idx + length(target))
      }
      print out line
    }
  ' /etc/rabbitmq/definitions.json
)
rm -f "$OUT_FILE"
cat > "$OUT_FILE" <<EOF
{
  "users": [
    {
      "name": "${USER_JSON}",
      "password_hash": "${PASS_HASH}",
      "hashing_algorithm": "rabbit_password_hashing_sha256",
      "tags": ["administrator"]
    }
  ],
  "vhosts": [
    { "name": "${VHOST_JSON}" }
  ],
  "permissions": [
    {
      "user": "${USER_JSON}",
      "vhost": "${VHOST_JSON}",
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
