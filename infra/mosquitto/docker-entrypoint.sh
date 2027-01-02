#!/bin/sh
set -eu

if [ -z "${MQTT_USERNAME:-}" ] || [ -z "${MQTT_PASSWORD:-}" ] \
  || [ -z "${MQTT_ADMIN_USERNAME:-}" ] || [ -z "${MQTT_ADMIN_PASSWORD:-}" ]; then
  echo "ERROR: MQTT_USERNAME, MQTT_PASSWORD, MQTT_ADMIN_USERNAME, and MQTT_ADMIN_PASSWORD must be set in .env" >&2
  exit 1
fi

if [ "$MQTT_ADMIN_USERNAME" = "$MQTT_USERNAME" ] && [ "$MQTT_ADMIN_PASSWORD" != "$MQTT_PASSWORD" ]; then
  echo "ERROR: MQTT_ADMIN_USERNAME equals MQTT_USERNAME but MQTT_ADMIN_PASSWORD differs from MQTT_PASSWORD." >&2
  exit 1
fi

case "$MQTT_USERNAME" in -*)
  echo "ERROR: MQTT_USERNAME must not start with '-'." >&2
  exit 1
  ;;
esac
case "$MQTT_PASSWORD" in -*)
  echo "ERROR: MQTT_PASSWORD must not start with '-'." >&2
  exit 1
  ;;
esac
case "$MQTT_ADMIN_USERNAME" in -*)
  echo "ERROR: MQTT_ADMIN_USERNAME must not start with '-'." >&2
  exit 1
  ;;
esac
case "$MQTT_ADMIN_PASSWORD" in -*)
  echo "ERROR: MQTT_ADMIN_PASSWORD must not start with '-'." >&2
  exit 1
  ;;
esac

DYNSEC_FILE="/mosquitto/data/dynamic-security.json"
CERT_DIR="/mosquitto/certs"
SAN_MARKER="$CERT_DIR/.dev-san"
SKIP_TLS_CERT_GEN="${MQTT_SKIP_TLS_CERT_GEN:-false}"

mkdir -p /mosquitto/data
if [ "$SKIP_TLS_CERT_GEN" != "true" ]; then
  mkdir -p "$CERT_DIR"
fi

# Remove legacy static password/ACL files from pre-OOP-52 volumes if present
rm -f /mosquitto/data/passwd /mosquitto/data/acl
rm -rf /mosquitto/data/.dynsec.* 2>/dev/null || true

# Bootstrap or idempotently update system roles/clients in Dynamic Security config
# while preserving 100% of dynamically provisioned device clients, device roles, and groups.
OLD_UMASK=$(umask)
umask 077
TMP_DYNSEC_DIR=$(mktemp -d /mosquitto/data/.dynsec.XXXXXX)
trap 'rm -rf "$TMP_DYNSEC_DIR"; umask "$OLD_UMASK"' EXIT INT TERM

mosquitto_ctrl dynsec init "$TMP_DYNSEC_DIR/admin.json" "$MQTT_ADMIN_USERNAME" "$MQTT_ADMIN_PASSWORD" >/dev/null
mosquitto_ctrl dynsec init "$TMP_DYNSEC_DIR/service.json" "$MQTT_USERNAME" "$MQTT_PASSWORD" >/dev/null

cat > "$TMP_DYNSEC_DIR/merge.jq" <<'JQEOF'
def acl($type; $topic):
  {acltype: $type, topic: $topic, priority: -1, allow: true};

def topic_sub_acls($topic):
  [
    acl("subscribeLiteral"; $topic),
    acl("subscribePattern"; $topic),
    acl("publishClientReceive"; $topic),
    acl("unsubscribeLiteral"; $topic),
    acl("unsubscribePattern"; $topic)
  ];

($admin[0].clients[0]) as $admin_cred |
($service[0].clients[0]) as $service_cred |

if ($admin_cred.password | type) != "string" or ($service_cred.password | type) != "string" then
  error("Failed to generate PBKDF2 password hashes via mosquitto_ctrl")
else
  .
end |

{
  publishClientSend: false,
  publishClientReceive: false,
  subscribe: false,
  unsubscribe: true
} as $default_acl |

[
  {
    rolename: "admin",
    textname: "AquaCare Dynamic Security Admin Role",
    acls: [
      acl("publishClientSend"; "$CONTROL/dynamic-security/#"),
      acl("publishClientReceive"; "$CONTROL/dynamic-security/#"),
      acl("subscribePattern"; "$CONTROL/dynamic-security/#"),
      acl("subscribeLiteral"; "$CONTROL/dynamic-security/v1/response"),
      acl("unsubscribePattern"; "$CONTROL/dynamic-security/#"),
      acl("unsubscribeLiteral"; "$CONTROL/dynamic-security/v1/response")
    ]
  },
  {
    rolename: "service-iot",
    textname: "AquaCare IoT Backend Service Role",
    acls: (
      [
        acl("subscribeLiteral"; "$SYS/broker/version"),
        acl("publishClientReceive"; "$SYS/broker/version"),
        acl("unsubscribeLiteral"; "$SYS/broker/version")
      ]
      + topic_sub_acls("aquacare/nodes/+/telemetry")
      + topic_sub_acls("aquacare/nodes/+/heartbeat")
      + topic_sub_acls("aquacare/nodes/+/offline-sync")
      + topic_sub_acls("aquacare/nodes/+/ack")
      + [
        acl("publishClientSend"; "aquacare/nodes/+/commands")
      ]
    )
  }
] as $system_roles |

(
  if $admin_user == $service_user then
    [
      ($admin_cred + {
        username: $admin_user,
        textname: "AquaCare MQTT Admin & Service",
        roles: [
          {rolename: "admin", priority: -1},
          {rolename: "service-iot", priority: -1}
        ]
      }) | del(.disabled)
    ]
  else
    [
      ($admin_cred + {
        username: $admin_user,
        textname: "AquaCare Dynamic Security Admin",
        roles: [
          {rolename: "admin", priority: -1}
        ]
      }) | del(.disabled),
      ($service_cred + {
        username: $service_user,
        textname: "AquaCare IoT Backend Service",
        roles: [
          {rolename: "service-iot", priority: -1}
        ]
      }) | del(.disabled)
    ]
  end
) as $system_clients |

((.roles // []) | map(select(.rolename != "admin" and .rolename != "service-iot"))) as $preserved_roles |
(
  (.clients // [])
  | map(
      select(
        .username != $admin_user
        and .username != $service_user
        and (((.roles // []) | any(.rolename == "admin" or .rolename == "service-iot")) | not)
      )
    )
) as $preserved_clients |
(.groups // []) as $preserved_groups |

. + {
  defaultACLAccess: $default_acl,
  roles: ($system_roles + $preserved_roles),
  groups: $preserved_groups,
  clients: ($system_clients + $preserved_clients)
}
JQEOF

if [ -f "$DYNSEC_FILE" ] && [ -s "$DYNSEC_FILE" ]; then
  DYNSEC_INPUT="$DYNSEC_FILE"
else
  printf '{}\n' > "$TMP_DYNSEC_DIR/empty.json"
  DYNSEC_INPUT="$TMP_DYNSEC_DIR/empty.json"
fi

jq \
  --slurpfile admin "$TMP_DYNSEC_DIR/admin.json" \
  --slurpfile service "$TMP_DYNSEC_DIR/service.json" \
  --arg admin_user "$MQTT_ADMIN_USERNAME" \
  --arg service_user "$MQTT_USERNAME" \
  -f "$TMP_DYNSEC_DIR/merge.jq" \
  "$DYNSEC_INPUT" > "$TMP_DYNSEC_DIR/merged.json"

jq empty "$TMP_DYNSEC_DIR/merged.json"
chmod 0600 "$TMP_DYNSEC_DIR/merged.json"
chown mosquitto:mosquitto "$TMP_DYNSEC_DIR/merged.json"
mv -f "$TMP_DYNSEC_DIR/merged.json" "$DYNSEC_FILE"

rm -rf "$TMP_DYNSEC_DIR"
trap - EXIT INT TERM
umask "$OLD_UMASK"

if [ "$SKIP_TLS_CERT_GEN" != "true" ]; then
  # Clean up any leftover temporary certificate staging directories from interrupted runs
  if [ -w "$CERT_DIR" ]; then
    rm -rf "$CERT_DIR"/.gen.* 2>/dev/null || true
  fi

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

  certs_match() {
    [ -f "$CERT_DIR/ca.crt" ] && [ -f "$CERT_DIR/server.crt" ] && [ -f "$CERT_DIR/server.key" ] || return 1
    openssl verify -CAfile "$CERT_DIR/ca.crt" "$CERT_DIR/server.crt" >/dev/null 2>&1 || return 1
    CERT_PUB=$(openssl x509 -in "$CERT_DIR/server.crt" -pubkey -noout 2>/dev/null) || return 1
    KEY_PUB=$(openssl pkey -in "$CERT_DIR/server.key" -pubout 2>/dev/null) || return 1
    [ -n "$CERT_PUB" ] && [ "$CERT_PUB" = "$KEY_PUB" ]
  }

  generate_ca() {
    echo "Generating self-signed development CA for Mosquitto..."
    TMP_CA_DIR=$(mktemp -d "$CERT_DIR/.gen.XXXXXX")
    trap 'rm -rf "$TMP_CA_DIR"' EXIT INT TERM

    openssl req -x509 -newkey rsa:2048 -nodes -sha256 -days 365 \
      -subj "/CN=AquaCare-Dev-CA" \
      -addext "basicConstraints=critical,CA:TRUE" \
      -addext "keyUsage=critical,keyCertSign,cRLSign" \
      -keyout "$TMP_CA_DIR/ca.key" \
      -out "$TMP_CA_DIR/ca.crt"

    chmod 0644 "$TMP_CA_DIR/ca.crt"
    chmod 0600 "$TMP_CA_DIR/ca.key"
    mv -f "$TMP_CA_DIR/ca.key" "$CERT_DIR/ca.key"
    mv -f "$TMP_CA_DIR/ca.crt" "$CERT_DIR/ca.crt"

    rm -rf "$TMP_CA_DIR"
    trap - EXIT INT TERM
  }

  generate_server_cert() {
    echo "Generating Mosquitto development server TLS certificate (SAN: ${SAN_VALUE})..."
    TMP_DIR=$(mktemp -d "$CERT_DIR/.gen.XXXXXX")
    trap 'rm -rf "$TMP_DIR"' EXIT INT TERM

    openssl req -newkey rsa:2048 -nodes \
      -subj "/CN=mqtt-broker" \
      -keyout "$TMP_DIR/server.key" \
      -out "$TMP_DIR/server.csr"

    cat > "$TMP_DIR/server.ext" <<EOF
authorityKeyIdentifier=keyid,issuer
basicConstraints=CA:FALSE
keyUsage = digitalSignature, keyEncipherment
extendedKeyUsage = serverAuth
subjectAltName = ${SAN_VALUE}
EOF

    openssl x509 -req -sha256 -days 365 \
      -in "$TMP_DIR/server.csr" \
      -CA "$CERT_DIR/ca.crt" \
      -CAkey "$CERT_DIR/ca.key" \
      -CAcreateserial \
      -CAserial "$TMP_DIR/ca.srl" \
      -extfile "$TMP_DIR/server.ext" \
      -out "$TMP_DIR/server.crt"

    # Validate the staged key/cert pair before replacing active files in $CERT_DIR
    openssl verify -CAfile "$CERT_DIR/ca.crt" "$TMP_DIR/server.crt" >/dev/null
    NEW_CERT_PUB=$(openssl x509 -in "$TMP_DIR/server.crt" -pubkey -noout)
    NEW_KEY_PUB=$(openssl pkey -in "$TMP_DIR/server.key" -pubout)
    if [ -z "$NEW_CERT_PUB" ] || [ "$NEW_CERT_PUB" != "$NEW_KEY_PUB" ]; then
      echo "ERROR: Generated server certificate and private key do not match." >&2
      exit 1
    fi

    printf '%s\n' "$SAN_VALUE" > "$TMP_DIR/.dev-san"
    chmod 0644 "$TMP_DIR/server.crt" "$TMP_DIR/.dev-san"
    chmod 0600 "$TMP_DIR/server.key"

    mv -f "$TMP_DIR/server.key" "$CERT_DIR/server.key"
    mv -f "$TMP_DIR/server.crt" "$CERT_DIR/server.crt"
    mv -f "$TMP_DIR/.dev-san" "$SAN_MARKER"

    rm -rf "$TMP_DIR"
    trap - EXIT INT TERM
  }

  # Auto-generate or update self-signed development CA and server certificate if external certs are not provided
  if [ ! -f "$CERT_DIR/ca.crt" ] || [ ! -f "$CERT_DIR/server.crt" ] || [ ! -f "$CERT_DIR/server.key" ]; then
    if [ ! -f "$CERT_DIR/ca.crt" ] || [ ! -f "$CERT_DIR/ca.key" ]; then
      generate_ca
    fi
    generate_server_cert
  elif [ -f "$CERT_DIR/ca.key" ]; then
    CURRENT_SAN=""
    if [ -f "$SAN_MARKER" ]; then
      CURRENT_SAN=$(cat "$SAN_MARKER")
    fi
    if [ "$CURRENT_SAN" != "$SAN_VALUE" ] || ! certs_match; then
      generate_server_cert
    fi
  elif [ -n "${MQTT_TLS_EXTRA_SAN:-}" ]; then
    echo "INFO: External TLS certificates detected in $CERT_DIR (no ca.key); ignoring MQTT_TLS_EXTRA_SAN."
  fi
fi

chown -R mosquitto:mosquitto /mosquitto/data
if [ "$SKIP_TLS_CERT_GEN" != "true" ] && [ -w "$CERT_DIR" ]; then
  chown -R mosquitto:mosquitto "$CERT_DIR" 2>/dev/null || true
fi

exec /usr/sbin/mosquitto -c /mosquitto/config/mosquitto.conf
