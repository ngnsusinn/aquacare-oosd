#!/bin/sh
set -eu

if [ -z "${MQTT_USERNAME:-}" ] || [ -z "${MQTT_PASSWORD:-}" ]; then
  echo "ERROR: MQTT_USERNAME and MQTT_PASSWORD must be set in .env" >&2
  exit 1
fi

mkdir -p /mosquitto/data /mosquitto/certs

# Generate hashed Mosquitto password file from environment variables (never committed to git)
PASSWD_FILE="/mosquitto/data/passwd"
mosquitto_passwd -c -b "$PASSWD_FILE" "$MQTT_USERNAME" "$MQTT_PASSWORD"
chmod 0600 "$PASSWD_FILE"
chown mosquitto:mosquitto "$PASSWD_FILE"

# Build Subject Alternative Name (SAN) list for auto-generated dev TLS certificate.
# Base SAN covers local dev and internal Docker DNS; MQTT_TLS_EXTRA_SAN extends it for
# external/LAN/ESP32 clients (e.g. "DNS:mqtt.aquacare.local,IP:192.168.1.50").
SAN_VALUE="DNS:localhost,DNS:mqtt-broker,IP:127.0.0.1"
if [ -n "${MQTT_TLS_EXTRA_SAN:-}" ]; then
  EXTRA_SAN=""
  OLD_IFS="$IFS"
  IFS=','
  set -f
  for raw_entry in $MQTT_TLS_EXTRA_SAN; do
    entry=$(printf '%s' "$raw_entry" | sed 's/^[[:space:]]*//; s/[[:space:]]*$//')
    if [ -z "$entry" ]; then
      continue
    fi
    case "$entry" in
      DNS:*|IP:*)
        val="${entry#*:}"
        if [ -z "$val" ] || printf '%s' "$val" | grep -q '[[:space:],]'; then
          echo "ERROR: Invalid MQTT_TLS_EXTRA_SAN entry '$entry'. Expected DNS:<host> or IP:<addr>." >&2
          exit 1
        fi
        ;;
      *)
        echo "ERROR: Invalid MQTT_TLS_EXTRA_SAN entry '$entry'. Expected comma-separated DNS:<host> or IP:<addr> (e.g. DNS:mqtt.example.com,IP:192.168.1.50)." >&2
        exit 1
        ;;
    esac
    case ",$SAN_VALUE,$EXTRA_SAN," in
      *",$entry,"*) ;;
      *)
        if [ -n "$EXTRA_SAN" ]; then
          EXTRA_SAN="${EXTRA_SAN},${entry}"
        else
          EXTRA_SAN="${entry}"
        fi
        ;;
    esac
  done
  set +f
  IFS="$OLD_IFS"
  if [ -n "$EXTRA_SAN" ]; then
    SAN_VALUE="${SAN_VALUE},${EXTRA_SAN}"
  fi
fi

# Auto-generate or update self-signed development CA and server certificate if external certs are not provided
CERT_DIR="/mosquitto/certs"
SAN_MARKER="$CERT_DIR/.dev-san"

generate_server_cert() {
  echo "Generating Mosquitto development server TLS certificate (SAN: ${SAN_VALUE})..."
  openssl req -newkey rsa:2048 -nodes \
    -subj "/CN=mqtt-broker" \
    -keyout "$CERT_DIR/server.key" \
    -out "$CERT_DIR/server.csr"

  cat > "$CERT_DIR/server.ext" <<EOF
authorityKeyIdentifier=keyid,issuer
basicConstraints=CA:FALSE
keyUsage = digitalSignature, keyEncipherment
extendedKeyUsage = serverAuth
subjectAltName = ${SAN_VALUE}
EOF

  openssl x509 -req -sha256 -days 365 \
    -in "$CERT_DIR/server.csr" \
    -CA "$CERT_DIR/ca.crt" \
    -CAkey "$CERT_DIR/ca.key" \
    -CAcreateserial \
    -extfile "$CERT_DIR/server.ext" \
    -out "$CERT_DIR/server.crt"

  rm -f "$CERT_DIR/server.csr" "$CERT_DIR/server.ext" "$CERT_DIR/ca.srl"
  printf '%s\n' "$SAN_VALUE" > "$SAN_MARKER"
  chmod 0644 "$CERT_DIR/server.crt" "$SAN_MARKER"
  chmod 0600 "$CERT_DIR/server.key"
}

if [ ! -f "$CERT_DIR/ca.crt" ] || [ ! -f "$CERT_DIR/server.crt" ] || [ ! -f "$CERT_DIR/server.key" ]; then
  if [ ! -f "$CERT_DIR/ca.crt" ] || [ ! -f "$CERT_DIR/ca.key" ]; then
    echo "Generating self-signed development CA for Mosquitto..."
    openssl req -x509 -newkey rsa:2048 -nodes -sha256 -days 365 \
      -subj "/CN=AquaCare-Dev-CA" \
      -addext "basicConstraints=critical,CA:TRUE" \
      -addext "keyUsage=critical,keyCertSign,cRLSign" \
      -keyout "$CERT_DIR/ca.key" \
      -out "$CERT_DIR/ca.crt"
    chmod 0644 "$CERT_DIR/ca.crt"
    chmod 0600 "$CERT_DIR/ca.key"
  fi
  generate_server_cert
elif [ -f "$CERT_DIR/ca.key" ]; then
  CURRENT_SAN=""
  if [ -f "$SAN_MARKER" ]; then
    CURRENT_SAN=$(cat "$SAN_MARKER")
  fi
  if [ "$CURRENT_SAN" != "$SAN_VALUE" ]; then
    generate_server_cert
  fi
elif [ -n "${MQTT_TLS_EXTRA_SAN:-}" ]; then
  echo "INFO: External TLS certificates detected in $CERT_DIR (no ca.key); ignoring MQTT_TLS_EXTRA_SAN."
fi

chown -R mosquitto:mosquitto /mosquitto/data
if [ -w "$CERT_DIR" ]; then
  chown -R mosquitto:mosquitto "$CERT_DIR" 2>/dev/null || true
fi

exec /usr/sbin/mosquitto -c /mosquitto/config/mosquitto.conf
