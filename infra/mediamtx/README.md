# AquaCare MediaMTX Media Gateway (`infra/mediamtx/`)

MediaMTX (`bluenviron/mediamtx:1.12.2-ffmpeg`) provides low-latency live video streaming for AquaCare ponds (OOP-82 / `[S4-05]`):

- **Primary playback:** WebRTC via WHEP (`<= 2s` latency), signaling over HTTPS via Kong, media over DTLS-SRTP on port `8189` (UDP + TCP).
- **Fallback playback:** Low-Latency HLS (`LL-HLS`, 200ms parts / 1s segments) over HTTPS via Kong.
- **Ingest:** RTSP (`:8554`, internal `aquacare-net` / local dev loopback) and WHIP (`:8889` via Kong `/media/webrtc`), ready for the OOP-54 edge camera relay.

---

## 1. Stream Path Convention

All stream paths are strictly matched to a pond's lowercase UUID:

```text
pond-<pondId>
# Regex enforced in mediamtx.yml:
# ^pond-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$
```

Paths outside this format are rejected by MediaMTX.

---

## 2. Authentication Webhook Contract (`svc-pond-config`)

MediaMTX uses external HTTP authentication (`authMethod: http`) targeting the internal-only endpoint (never exposed through Kong):

```text
POST http://svc-pond-config:8082/internal/camera/auth
```

- **Playback (`action: read` only; `playback` is disabled and returns `403`):** Browser requests a short-lived HS256 camera token from `POST /api/v1/ponds/{pondId}/camera/token` (authenticated with RS256 user JWT and pond ownership check in `svc-pond-config`), then passes the token to WHEP or LL-HLS (`?token=<cameraToken>` or `Authorization: Bearer <cameraToken>`). MediaMTX forwards `{user, password, token, ip, action, path, protocol, id, query}` to `svc-pond-config`, which verifies the HS256 signature, expiration (`CAMERA_TOKEN_TTL_SECONDS`, default `300s`), `webrtc`/`hls` protocol allowlist, and exact lowercase `pond-<pondId>` binding.
- **Publish (`action: publish`):** Edge relay / local publisher authenticates with `MEDIA_PUBLISH_USERNAME` and `MEDIA_PUBLISH_SECRET` (Basic Auth on RTSP/WHIP).
- **Control API (`action: api`):** Excluded from HTTP auth **only** because the Control API is strictly bound to container loopback (`127.0.0.1:9997`) for the Docker healthcheck (`GET /v3/config/global/get`).

---

## 3. Playback URLs via Kong

Kong exposes two prefix-stripped routes on the API domain (`API_DOMAIN` on VPS, `https://localhost:8443` locally) with **strict CORS** enforced at Kong (`hlsAllowOrigins: []` and `webrtcAllowOrigins: []` in MediaMTX prevent duplicate CORS headers):

| Protocol | Public URL via Kong | Internal Upstream |
|----------|---------------------|-------------------|
| **WebRTC (WHEP)** | `https://<API_DOMAIN>/media/webrtc/pond-<pondId>/whep?token=<cameraToken>` | `http://media-gateway:8889/pond-<pondId>/whep` |
| **LL-HLS (Fallback)** | `https://<API_DOMAIN>/media/hls/pond-<pondId>/index.m3u8?token=<cameraToken>` | `http://media-gateway:8888/pond-<pondId>/index.m3u8` |

> **WHEP `Location` Header Rewrite:** Kong's `post-function` plugin on `media-gateway-webrtc-route` rewrites relative `Location` headers returned by MediaMTX (`/<path>/whep/<session>`) to `/media/webrtc/<path>/whep/<session>` so browser trickle-ICE `PATCH` and session teardown `DELETE` requests route back through Kong cleanly.

---

## 4. Publishing Streams (OOP-54 Edge Relay & Local Dev)

### OOP-54 Edge Camera Relay (Production / Internal)
- **WHIP over HTTPS (recommended across WAN/NAT):**
  `POST https://<API_DOMAIN>/media/webrtc/pond-<pondId>/whip` with HTTP Basic Auth (`MEDIA_PUBLISH_USERNAME:MEDIA_PUBLISH_SECRET`).
- **RTSP inside `aquacare-net` (or VPN/tunnel):**
  `rtsp://<MEDIA_PUBLISH_USERNAME>:<MEDIA_PUBLISH_SECRET>@media-gateway:8554/pond-<pondId>` (note: port `8554` is **not** published on the VPS host).

### Local Development Test Stream (FFmpeg)
In local dev, RTSP port `8554` is bound to loopback (`127.0.0.1:8554`). Push a low-latency synthetic H.264 stream with FFmpeg (replace `<pondId>` and `<secret>` from `.env`):

```bash
ffmpeg -re -f lavfi -i testsrc2=size=1280x720:rate=30 \
  -c:v libx264 -preset ultrafast -tune zerolatency -pix_fmt yuv420p \
  -bf 0 -g 30 -keyint_min 30 -sc_threshold 0 \
  -f rtsp -rtsp_transport tcp \
  "rtsp://aquacare-relay:<MEDIA_PUBLISH_SECRET>@127.0.0.1:8554/pond-<pondId>"
```

---

## 5. Power-Cycle / Network Drop Auto-Recovery

The path definition sets `overridePublisher: yes`. If an edge camera or OOP-54 relay loses power or drops its network connection and reconnects before the previous TCP/RTSP socket times out, MediaMTX immediately replaces the stale publisher session with the newly authenticated publisher instead of rejecting it with `already publishing`.
