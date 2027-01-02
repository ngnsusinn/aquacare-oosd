FROM alpine:3.21

RUN apk add --no-cache ffmpeg python3 ca-certificates \
 && addgroup -g 10001 -S aquacare \
 && adduser -u 10001 -S -G aquacare -h /app -s /sbin/nologin aquacare \
 && mkdir -p /app /config /videos \
 && chown -R aquacare:aquacare /app

WORKDIR /app

COPY --chown=aquacare:aquacare relay.py /app/relay.py

ENV PYTHONUNBUFFERED=1 \
    HEARTBEAT_FILE=/tmp/relay-healthy

USER 10001:10001

HEALTHCHECK --interval=15s --timeout=5s --start-period=10s --retries=3 \
  CMD python3 -c "import os, time, sys; p=os.environ.get('HEARTBEAT_FILE','/tmp/relay-healthy'); sys.exit(0 if os.path.isfile(p) and (time.time()-os.path.getmtime(p)) < 30 else 1)"

ENTRYPOINT ["python3", "/app/relay.py"]
