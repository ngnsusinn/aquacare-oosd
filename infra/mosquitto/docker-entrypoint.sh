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

# Auto-generate self-signed development CA and server certificate if not provided
CERT_DIR="/mosquitto/certs"
if [ ! -f "$CERT_DIR/ca.crt" ] || [ ! -f "$CERT_DIR/server.crt" ] || [ ! -f "$CERT_DIR/server.key" ]; then
  echo "Generating self-signed development TLS certificates for Mosquitto..."
  openssl req -x509 -newkey rsa:2048 -nodes -sha256 -days 365 \
    -subj "/CN=AquaCare-Dev-CA" \
    -keyout "$CERT_DIR/ca.key" \
    -out "$CERT_DIR/ca.crt" 2>/dev/null

  openssl req -newkey rsa:2048 -nodes \
    -subj "/CN=mqtt-broker" \
    -keyout "$CERT_DIR/server.key" \
    -out "$CERT_DIR/server.csr" 2>/dev/null

  cat > "$CERT_DIR/server.ext" <<EOF
authorityKeyIdentifier=keyid,issuer
basicConstraints=CA:FALSE
keyUsage = digitalSignature, keyEncipherment
extendedKeyUsage = serverAuth
subjectAltName = DNS:localhost,DNS:mqtt-broker,IP:127.0.0.1
EOF

  openssl x509 -req -sha256 -days 365 \
    -in "$CERT_DIR/server.csr" \
    -CA "$CERT_DIR/ca.crt" \
    -CAkey "$CERT_DIR/ca.key" \
    -CAcreateserial \
    -extfile "$CERT_DIR/server.ext" \
    -out "$CERT_DIR/server.crt" 2>/dev/null

  rm -f "$CERT_DIR/server.csr" "$CERT_DIR/server.ext" "$CERT_DIR/ca.srl"
  chmod 0644 "$CERT_DIR/ca.crt" "$CERT_DIR/server.crt"
  chmod 0600 "$CERT_DIR/ca.key" "$CERT_DIR/server.key"
fi

chown -R mosquitto:mosquitto /mosquitto/data /mosquitto/certs

exec /usr/sbin/mosquitto -c /mosquitto/config/mosquitto.conf
