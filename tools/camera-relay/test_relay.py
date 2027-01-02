#!/usr/bin/env python3
"""Unit tests for AquaCare Edge Camera Relay (relay.py)."""

from __future__ import annotations

import io
import json
import logging
import os
import tempfile
import threading
import time
import unittest
from pathlib import Path
from typing import Any

import relay


class _FakeClock:
    """Thread-safe deterministic monotonic clock for testing backoff & watchdog."""

    def __init__(self, start: float = 100.0) -> None:
        self._now = start
        self._lock = threading.Lock()

    def now(self) -> float:
        with self._lock:
            return self._now

    def advance(self, seconds: float) -> None:
        with self._lock:
            self._now += seconds


class _FakeProcess:
    """Minimal Popen double supporting stderr streaming, polling, and termination."""

    def __init__(
        self,
        *,
        returncode: int | None = 1,
        stderr_data: bytes | str = b"",
        stay_alive_event: threading.Event | None = None,
        exit_after_polls: int | None = None,
        on_start: Any = None,
    ) -> None:
        self._returncode = returncode
        self._stay_alive_event = stay_alive_event
        self._exit_after_polls = exit_after_polls
        self._poll_calls = 0
        self.terminated = False
        self.killed = False
        if isinstance(stderr_data, bytes):
            self.stderr: Any = io.BytesIO(stderr_data)
        else:
            self.stderr = io.StringIO(stderr_data)
        if on_start is not None:
            on_start(self)

    def poll(self) -> int | None:
        self._poll_calls += 1
        if self.terminated or self.killed:
            return self._returncode if self._returncode is not None else -15
        if self._stay_alive_event is not None:
            if not self._stay_alive_event.is_set():
                return None
            return self._returncode if self._returncode is not None else 0
        if self._exit_after_polls is not None:
            if self._poll_calls < self._exit_after_polls:
                return None
            return self._returncode
        return self._returncode

    def terminate(self) -> None:
        self.terminated = True
        if self._stay_alive_event is not None:
            self._stay_alive_event.set()
        if self._returncode is None:
            self._returncode = -15

    def kill(self) -> None:
        self.killed = True
        if self._stay_alive_event is not None:
            self._stay_alive_event.set()
        self._returncode = -9

    def wait(self, timeout: float | None = None) -> int:
        return self._returncode if self._returncode is not None else 0


class BuildCommandTests(unittest.TestCase):
    def setUp(self) -> None:
        self.settings = relay.RelaySettings(
            ingest_base_url="rtsps://api.example.com:8322",
            tls_verify=True,
            input_timeout_seconds=10,
        )

    def test_rtsp_command_generation_stream_copy_and_tls(self) -> None:
        cam = relay.CameraConfig(
            camera_code="CAM-01",
            publish_key="secret_key_1234567890",
            source_type="rtsp",
            source_url="rtsp://tapo_user:tapo_pass@192.168.1.50:554/stream1",
            audio_mode="copy",
        )
        cmd = relay.build_ffmpeg_command(self.settings, cam)

        self.assertEqual(cmd[0], "ffmpeg")
        # Input flags: TCP + 10s timeout in microseconds
        in_idx = cmd.index("-i")
        self.assertEqual(cmd[in_idx + 1], cam.source_url)
        self.assertEqual(cmd[in_idx - 4 : in_idx], ["-rtsp_transport", "tcp", "-timeout", "10000000"])
        # Zero re-encoding stream copy
        self.assertIn("-c", cmd)
        c_idx = cmd.index("-c")
        self.assertEqual(cmd[c_idx + 1], "copy")
        self.assertNotIn("-an", cmd)
        # Outbound RTSPS with TCP & strict TLS verification
        out_idx = cmd.index("-f")
        self.assertEqual(
            cmd[out_idx:],
            [
                "-f",
                "rtsp",
                "-rtsp_transport",
                "tcp",
                "-tls_verify",
                "1",
                "rtsps://CAM-01:secret_key_1234567890@api.example.com:8322/cameras/CAM-01",
            ],
        )

    def test_rtsp_command_with_ca_file_and_audio_none(self) -> None:
        settings = relay.RelaySettings(
            ingest_base_url="rtsps://api.example.com:8322",
            tls_verify=True,
            tls_ca_file="/config/custom-ca.crt",
            input_timeout_seconds=15,
        )
        cam = relay.CameraConfig(
            camera_code="CAM_02",
            publish_key="mykey",
            source_type="rtsp",
            source_url="rtsp://u:p@192.168.1.60:554/stream2",
            audio_mode="none",
        )
        cmd = relay.build_ffmpeg_command(settings, cam)

        self.assertIn("-timeout", cmd)
        self.assertEqual(cmd[cmd.index("-timeout") + 1], "15000000")
        self.assertIn("-c:v", cmd)
        self.assertEqual(cmd[cmd.index("-c:v") + 1], "copy")
        self.assertIn("-an", cmd)
        self.assertNotIn("-c", cmd)
        self.assertIn("-ca_file", cmd)
        self.assertEqual(cmd[cmd.index("-ca_file") + 1], "/config/custom-ca.crt")
        self.assertEqual(cmd[cmd.index("-tls_verify") + 1], "1")

    def test_file_command_generation_loop_realtime_copy(self) -> None:
        cam = relay.CameraConfig(
            camera_code="CAM-02",
            publish_key="pond2_secret_key",
            source_type="file",
            source_url="/videos/pond2-demo.mp4",
            audio_mode="copy",
        )
        cmd = relay.build_ffmpeg_command(self.settings, cam)

        in_idx = cmd.index("-i")
        self.assertEqual(cmd[in_idx - 3 : in_idx + 2], ["-re", "-stream_loop", "-1", "-i", "/videos/pond2-demo.mp4"])
        self.assertNotIn("-timeout", cmd)
        self.assertEqual(cmd[cmd.index("-c") + 1], "copy")
        self.assertEqual(
            cmd[-1],
            "rtsps://CAM-02:pond2_secret_key@api.example.com:8322/cameras/CAM-02",
        )

    def test_multiformat_stream_and_file_commands(self) -> None:
        # 1. Local MPEG-TS (.ts) with auto sourceType & auto audioMode -> -re -stream_loop -1, -c:v copy -an
        ts_cam = relay.CameraConfig(
            camera_code="CAM-TS-01",
            publish_key="key_ts_1234",
            source_type="auto",
            source_url="/videos/pond.ts",
            audio_mode="auto",
        )
        ts_cmd = relay.build_ffmpeg_command(self.settings, ts_cam)
        in_idx = ts_cmd.index("-i")
        self.assertEqual(ts_cmd[in_idx - 3 : in_idx + 2], ["-re", "-stream_loop", "-1", "-i", "/videos/pond.ts"])
        self.assertIn("-map", ts_cmd)
        self.assertIn("-c:v", ts_cmd)
        self.assertIn("-an", ts_cmd)

        # 2. Local MPEG-TS (.ts) with explicit audio_mode="aac" keeps video copy and encodes audio to AAC
        ts_aac_cam = relay.CameraConfig(
            camera_code="CAM-TS-02",
            publish_key="key_ts_5678",
            source_type="file",
            source_url="/videos/pond.ts",
            audio_mode="aac",
        )
        ts_aac_cmd = relay.build_ffmpeg_command(self.settings, ts_aac_cam)
        self.assertEqual(ts_aac_cmd[ts_aac_cmd.index("-c:v") + 1], "copy")
        self.assertEqual(ts_aac_cmd[ts_aac_cmd.index("-c:a") + 1], "aac")

        # 3. Remote HTTPS MPEG-DASH (.mpd) with auto sourceType -> stream, -rw_timeout, -c copy
        mpd_cam = relay.CameraConfig(
            camera_code="CAM-MPD-01",
            publish_key="key_mpd_1234",
            source_type="auto",
            source_url="https://media.example.com/live/pond1/stream.mpd?token=topsecret",
            audio_mode="auto",
        )
        mpd_cmd = relay.build_ffmpeg_command(self.settings, mpd_cam)
        self.assertIn("-rw_timeout", mpd_cmd)
        self.assertEqual(mpd_cmd[mpd_cmd.index("-rw_timeout") + 1], "10000000")
        self.assertNotIn("-stream_loop", mpd_cmd)
        self.assertNotIn("-re", mpd_cmd)
        self.assertEqual(mpd_cmd[mpd_cmd.index("-c") + 1], "copy")

        # 4. Remote HTTP progressive .ts / .mp4 -> -rw_timeout, -re, -stream_loop -1
        http_mp4_cam = relay.CameraConfig(
            camera_code="CAM-HTTP-MP4",
            publish_key="key_http_mp4",
            source_type="stream",
            source_url="http://192.168.1.90:8080/videos/pond2.mp4",
            audio_mode="auto",
        )
        http_mp4_cmd = relay.build_ffmpeg_command(self.settings, http_mp4_cam)
        self.assertIn("-rw_timeout", http_mp4_cmd)
        self.assertIn("-re", http_mp4_cmd)
        self.assertIn("-stream_loop", http_mp4_cmd)
        self.assertEqual(http_mp4_cmd[http_mp4_cmd.index("-c") + 1], "copy")

        # 5. Remote HLS (.m3u8) with auto -> -rw_timeout, no -stream_loop, -c:v copy -an
        hls_cam = relay.CameraConfig(
            camera_code="CAM-HLS-01",
            publish_key="key_hls_1234",
            source_type="stream",
            source_url="https://stream.example.com/pond/index.m3u8",
            audio_mode="auto",
        )
        hls_cmd = relay.build_ffmpeg_command(self.settings, hls_cam)
        self.assertIn("-rw_timeout", hls_cmd)
        self.assertNotIn("-stream_loop", hls_cmd)
        self.assertIn("-c:v", hls_cmd)
        self.assertIn("-an", hls_cmd)

        # 6. RTMP and SRT streams accepted cleanly
        rtmp_cam = relay.CameraConfig(
            camera_code="CAM-RTMP-01",
            publish_key="key_rtmp_1234",
            source_type="auto",
            source_url="rtmp://192.168.1.77/live/pond1",
        )
        rtmp_cmd = relay.build_ffmpeg_command(self.settings, rtmp_cam)
        self.assertIn("-rw_timeout", rtmp_cmd)
        self.assertEqual(rtmp_cmd[rtmp_cmd.index("-c") + 1], "copy")

        srt_cam = relay.CameraConfig(
            camera_code="CAM-SRT-01",
            publish_key="key_srt_1234",
            source_type="auto",
            source_url="srt://192.168.1.78:9000?mode=caller",
        )
        srt_cmd = relay.build_ffmpeg_command(self.settings, srt_cam)
        self.assertNotIn("-rw_timeout", srt_cmd)
        self.assertEqual(srt_cmd[srt_cmd.index("-c") + 1], "copy")

        # 7. Local Windows path (C:\videos\demo.mpd) treated as local file, NOT URL scheme 'c'
        win_cam = relay.CameraConfig(
            camera_code="CAM-WIN-01",
            publish_key="key_win_1234",
            source_type="auto",
            source_url=r"C:\videos\demo.mpd",
        )
        self.assertEqual(relay.resolve_source_kind(win_cam.source_type, win_cam.source_url), "file")
        win_cmd = relay.build_ffmpeg_command(self.settings, win_cam)
        self.assertIn("-re", win_cmd)
        self.assertIn("-stream_loop", win_cmd)
        self.assertEqual(win_cmd[win_cmd.index("-i") + 1], r"C:\videos\demo.mpd")

    def test_redaction_covers_http_rtmp_and_query_tokens(self) -> None:
        cam = relay.CameraConfig(
            camera_code="CAM-SEC-01",
            publish_key="pub_secret_xyz",
            source_type="auto",
            source_url="https://camuser:campass99@cdn.example.com/live/stream.mpd?token=BearerTokenSecret123",
        )
        secrets = relay.extract_secrets([cam])
        line = (
            "Opening https://camuser:campass99@cdn.example.com/live/stream.mpd?token=BearerTokenSecret123 "
            "and pushing rtmp://user:pass@host/live with BearerTokenSecret123"
        )
        redacted = relay.redact_secrets(line, secrets)
        self.assertNotIn("campass99", redacted)
        self.assertNotIn("BearerTokenSecret123", redacted)
        self.assertIn("https://***:***@cdn.example.com/live/stream.mpd?token=***", redacted)
        self.assertIn("rtmp://***:***@host/live", redacted)

    def test_url_encoding_special_characters_in_publish_key(self) -> None:
        cam = relay.CameraConfig(
            camera_code="CAM-99",
            publish_key="k+1/2=3@4:5?6#7%8 9",
            source_type="file",
            source_url="/videos/demo.mp4",
        )
        dest = relay.build_destination_url(self.settings, cam)
        self.assertEqual(
            dest,
            "rtsps://CAM-99:k%2B1%2F2%3D3%404%3A5%3F6%237%258%209@api.example.com:8322/cameras/CAM-99",
        )

    def test_reject_insecure_rtsp_by_default_and_allow_when_opted_in(self) -> None:
        cam = relay.CameraConfig(
            camera_code="CAM-01",
            publish_key="valid_key",
            source_type="file",
            source_url="/videos/demo.mp4",
        )
        insecure_default = relay.RelaySettings(
            ingest_base_url="rtsp://127.0.0.1:8554",
            allow_insecure_rtsp=False,
        )
        with self.assertRaises(relay.ConfigError):
            relay.build_ffmpeg_command(insecure_default, cam)

        insecure_opted_in = relay.RelaySettings(
            ingest_base_url="rtsp://127.0.0.1:8554",
            allow_insecure_rtsp=True,
        )
        cmd = relay.build_ffmpeg_command(insecure_opted_in, cam)
        self.assertNotIn("-tls_verify", cmd)
        self.assertEqual(cmd[-1], "rtsp://CAM-01:valid_key@127.0.0.1:8554/cameras/CAM-01")


class ValidationTests(unittest.TestCase):
    def test_invalid_camera_codes_rejected(self) -> None:
        invalid_codes = [
            "",
            "AB",  # too short (<3)
            "cam-01",  # lowercase
            "-CAM01",  # starts with hyphen
            "CAM/01",  # slash
            "../CAM01",  # traversal
            "CAM 01",  # space
            "A" * 65,  # too long (>64)
        ]
        for bad in invalid_codes:
            with self.subTest(camera_code=bad):
                with self.assertRaises(relay.ConfigError):
                    relay.validate_camera_code(bad)

    def test_valid_camera_codes_accepted(self) -> None:
        for good in ("CAM-01", "A01", "POND_1-TAPO_C222", "9Z" + "0" * 62):
            with self.subTest(camera_code=good):
                self.assertEqual(relay.validate_camera_code(good), good)

    def test_missing_or_blank_publish_key_rejected(self) -> None:
        for bad_key in ("", "   ", "abc\ndef"):
            cam = relay.CameraConfig(
                camera_code="CAM-01",
                publish_key=bad_key,
                source_type="file",
                source_url="/videos/a.mp4",
            )
            with self.assertRaises(relay.ConfigError):
                relay.validate_camera_config(cam)

    def test_ingest_url_with_embedded_credentials_rejected(self) -> None:
        with self.assertRaises(relay.ConfigError):
            relay.validate_ingest_base_url("rtsps://user:pass@api.example.com:8322")

    def test_ingest_url_wrong_scheme_rejected(self) -> None:
        with self.assertRaises(relay.ConfigError):
            relay.validate_ingest_base_url("https://api.example.com:8322")


class SecretRedactionTests(unittest.TestCase):
    def test_redact_plain_and_urlencoded_keys_and_rtsp_urls(self) -> None:
        raw_key = "Sup3r+Secr3t/Key==@!"
        encoded_key = "Sup3r%2BSecr3t%2FKey%3D%3D%40%21"
        cam = relay.CameraConfig(
            camera_code="CAM-01",
            publish_key=raw_key,
            source_type="rtsp",
            source_url="rtsp://tapo_admin:TapoPass!99@192.168.1.50:554/stream1",
        )
        secrets = relay.extract_secrets([cam])

        sample = (
            f"Input error on rtsp://tapo_admin:TapoPass!99@192.168.1.50:554/stream1; "
            f"output failed rtsps://CAM-01:{encoded_key}@api.example.com:8322/cameras/CAM-01; "
            f"raw={raw_key}; raw_pass=TapoPass!99"
        )
        redacted = relay.redact_secrets(sample, secrets)

        self.assertNotIn(raw_key, redacted)
        self.assertNotIn(encoded_key, redacted)
        self.assertNotIn("tapo_admin", redacted)
        self.assertNotIn("TapoPass!99", redacted)
        self.assertIn("rtsp://***:***@192.168.1.50:554/stream1", redacted)
        self.assertIn("rtsps://***:***@api.example.com:8322/cameras/CAM-01", redacted)

    def test_logging_redacting_filter_masks_args_and_message(self) -> None:
        secret = "TopSecretPublishKey+42/"
        logger = logging.getLogger("test.redacting.logger")
        logger.setLevel(logging.DEBUG)
        logger.propagate = False
        logger.handlers.clear()

        buf = io.StringIO()
        handler = logging.StreamHandler(buf)
        handler.addFilter(relay.RedactingFilter([secret]))
        logger.addHandler(handler)

        logger.warning(
            "Push failed for %s using key %s",
            f"rtsps://CAM-01:{secret}@vps.example.com:8322/cameras/CAM-01",
            secret,
        )
        output = buf.getvalue()
        self.assertNotIn(secret, output)
        self.assertIn("rtsps://***:***@vps.example.com:8322/cameras/CAM-01", output)
        self.assertIn("using key ***", output)

    def test_short_rtsp_password_redacted_in_url_without_corrupting_words(self) -> None:
        cam = relay.CameraConfig(
            camera_code="CAM-01",
            publish_key="publish-secret-key-01",
            source_type="rtsp",
            source_url="rtsp://u:p@192.168.1.50:554/stream1",
        )
        secrets = relay.extract_secrets([cam])
        redacted = relay.redact_secrets(
            "Worker stopped for rtsp://u:p@192.168.1.50:554/stream1", secrets
        )
        self.assertEqual(
            redacted,
            "Worker stopped for rtsp://***:***@192.168.1.50:554/stream1",
        )


class ConfigLoadingTests(unittest.TestCase):
    def test_load_from_json_with_env_expansion(self) -> None:
        payload = {
            "cameras": [
                {
                    "cameraCode": "${CAMERA_1_CODE:-CAM-01}",
                    "sourceType": "rtsp",
                    "sourceUrl": "${CAMERA_1_SOURCE_URL}",
                    "publishKey": "${CAMERA_1_PUBLISH_KEY}",
                    "audioMode": "${CAMERA_1_AUDIO_MODE:-copy}",
                },
                {
                    "cameraCode": "${CAMERA_2_CODE:-CAM-02}",
                    "sourceType": "file",
                    "sourceUrl": "${CAMERA_2_VIDEO_FILE:-/videos/pond2-demo.mp4}",
                    "publishKey": "${CAMERA_2_PUBLISH_KEY}",
                    "audioMode": "none",
                },
                {
                    "cameraCode": "CAM-99",
                    "sourceType": "file",
                    "sourceUrl": "/videos/disabled.mp4",
                    "publishKey": "ignored-key",
                    "enabled": False,
                },
            ]
        }
        with tempfile.TemporaryDirectory() as tmpdir:
            cfg_path = Path(tmpdir) / "cameras.json"
            cfg_path.write_text(json.dumps(payload), encoding="utf-8")

            env = {
                "VPS_INGEST_BASE_URL": "rtsps://api.aquacare.vn:8322",
                "CAMERAS_CONFIG_FILE": str(cfg_path),
                "CAMERA_1_SOURCE_URL": "rtsp://user:pass@192.168.1.50:554/stream1",
                "CAMERA_1_PUBLISH_KEY": "key-cam-01-secret",
                "CAMERA_2_PUBLISH_KEY": "key-cam-02-secret",
                "INPUT_TIMEOUT_SECONDS": "12",
            }
            settings, cameras = relay.load_config(env)

        self.assertEqual(settings.ingest_base_url, "rtsps://api.aquacare.vn:8322")
        self.assertTrue(settings.tls_verify)
        self.assertEqual(settings.input_timeout_seconds, 12)
        self.assertEqual(len(cameras), 2)
        self.assertEqual(cameras[0].camera_code, "CAM-01")
        self.assertEqual(cameras[0].source_type, "rtsp")
        self.assertEqual(cameras[0].audio_mode, "copy")
        self.assertEqual(cameras[1].camera_code, "CAM-02")
        self.assertEqual(cameras[1].source_type, "file")
        self.assertEqual(cameras[1].source_url, "/videos/pond2-demo.mp4")
        self.assertEqual(cameras[1].audio_mode, "none")

    def test_load_from_json_missing_required_env_var_raises(self) -> None:
        with tempfile.TemporaryDirectory() as tmpdir:
            cfg_path = Path(tmpdir) / "cameras.json"
            cfg_path.write_text(
                json.dumps(
                    {
                        "cameras": [
                            {
                                "cameraCode": "CAM-01",
                                "sourceType": "file",
                                "sourceUrl": "/videos/demo.mp4",
                                "publishKey": "${MISSING_SECRET_VAR}",
                            }
                        ]
                    }
                ),
                encoding="utf-8",
            )
            with self.assertRaises(relay.ConfigError):
                relay.load_config(
                    {
                        "VPS_INGEST_BASE_URL": "rtsps://api.example.com:8322",
                        "CAMERAS_CONFIG_FILE": str(cfg_path),
                    }
                )

    def test_load_from_indexed_env_vars(self) -> None:
        env = {
            "VPS_INGEST_BASE_URL": "rtsps://api.example.com:8322/",
            "CAMERA_1_CODE": "CAM-01",
            "CAMERA_1_PUBLISH_KEY": "secret-key-1",
            "CAMERA_1_SOURCE_TYPE": "rtsp",
            "CAMERA_1_SOURCE_URL": "rtsp://u:p@192.168.1.10:554/stream1",
            "CAMERA_1_AUDIO_MODE": "copy",
            "CAMERA_2_CODE": "CAM-02",
            "CAMERA_2_PUBLISH_KEY": "secret-key-2",
            "CAMERA_2_SOURCE_TYPE": "file",
            "CAMERA_2_SOURCE_URL": "/videos/pond2-demo.mp4",
            "CAMERA_2_AUDIO_MODE": "none",
        }
        settings, cameras = relay.load_config(env)
        self.assertEqual(settings.ingest_base_url, "rtsps://api.example.com:8322")
        self.assertEqual([c.camera_code for c in cameras], ["CAM-01", "CAM-02"])
        self.assertEqual(cameras[1].audio_mode, "none")

    def test_load_from_single_camera_env_vars(self) -> None:
        env = {
            "VPS_INGEST_BASE_URL": "rtsps://api.example.com:8322",
            "CAMERA_CODE": "CAM-SINGLE",
            "CAMERA_PUBLISH_KEY": "single-secret-key",
            "CAMERA_SOURCE_TYPE": "rtsp",
            "CAMERA_SOURCE_URL": "rtsp://u:p@192.168.1.50:554/stream1",
        }
        _, cameras = relay.load_config(env)
        self.assertEqual(len(cameras), 1)
        self.assertEqual(cameras[0].camera_code, "CAM-SINGLE")

    def test_duplicate_camera_code_rejected(self) -> None:
        env = {
            "VPS_INGEST_BASE_URL": "rtsps://api.example.com:8322",
            "CAMERA_1_CODE": "CAM-01",
            "CAMERA_1_PUBLISH_KEY": "secret-1",
            "CAMERA_1_SOURCE_TYPE": "file",
            "CAMERA_1_SOURCE_URL": "/videos/a.mp4",
            "CAMERA_2_CODE": "CAM-01",
            "CAMERA_2_PUBLISH_KEY": "secret-2",
            "CAMERA_2_SOURCE_TYPE": "file",
            "CAMERA_2_SOURCE_URL": "/videos/b.mp4",
        }
        with self.assertRaises(relay.ConfigError):
            relay.load_config(env)


class BackoffTests(unittest.TestCase):
    def test_exponential_backoff_sequence_without_jitter(self) -> None:
        delays = [
            relay.compute_backoff(
                attempt,
                initial_seconds=2.0,
                max_seconds=30.0,
                multiplier=2.0,
                jitter_ratio=0.0,
            )
            for attempt in range(1, 8)
        ]
        self.assertEqual(delays, [2.0, 4.0, 8.0, 16.0, 30.0, 30.0, 30.0])

    def test_jitter_stays_within_bounds(self) -> None:
        low = relay.compute_backoff(
            2, initial_seconds=2.0, max_seconds=30.0, jitter_ratio=0.2, rng=lambda: 0.0
        )
        high = relay.compute_backoff(
            2, initial_seconds=2.0, max_seconds=30.0, jitter_ratio=0.2, rng=lambda: 1.0
        )
        self.assertAlmostEqual(low, 3.2)
        self.assertAlmostEqual(high, 4.8)

        capped = relay.compute_backoff(
            10, initial_seconds=2.0, max_seconds=30.0, jitter_ratio=0.2, rng=lambda: 1.0
        )
        self.assertEqual(capped, 30.0)


class WorkerSupervisorTests(unittest.TestCase):
    def test_worker_auto_reconnect_and_backoff_reset_after_stable_session(self) -> None:
        clock = _FakeClock(start=1000.0)
        stop_event = threading.Event()
        launch_cmds: list[list[str]] = []
        recorded_backoffs: list[float] = []

        settings = relay.RelaySettings(
            ingest_base_url="rtsps://api.example.com:8322",
            reconnect_initial_seconds=0.02,
            reconnect_max_seconds=0.10,
            reconnect_multiplier=2.0,
            reconnect_jitter_ratio=0.0,
            stable_session_seconds=30.0,
            stall_timeout_seconds=0.0,
        )
        cam = relay.CameraConfig(
            camera_code="CAM-01",
            publish_key="secret_cam_01_key",
            source_type="rtsp",
            source_url="rtsp://tapo:pass123@192.168.1.50:554/stream1",
        )
        secrets = relay.extract_secrets([cam])

        log_buf = io.StringIO()
        logger = logging.getLogger("test.worker.reconnect")
        logger.setLevel(logging.DEBUG)
        logger.propagate = False
        logger.handlers.clear()
        handler = logging.StreamHandler(log_buf)
        handler.addFilter(relay.RedactingFilter(secrets))
        logger.addHandler(handler)

        def fake_popen(cmd: list[str], **_kwargs: Any) -> _FakeProcess:
            launch_cmds.append(cmd)
            attempt = len(launch_cmds)
            if attempt == 1:
                # Short failure (2s < 30s stable)
                clock.advance(2.0)
                return _FakeProcess(
                    returncode=1,
                    stderr_data=b"Connection refused to rtsps://CAM-01:secret_cam_01_key@api.example.com:8322/cameras/CAM-01\n",
                )
            if attempt == 2:
                # Another short failure -> backoff doubles
                clock.advance(3.0)
                return _FakeProcess(returncode=1, stderr_data=b"I/O error\n")
            if attempt == 3:
                # Long stable session (45s >= 30s) -> backoff should reset back to initial!
                clock.advance(45.0)
                return _FakeProcess(returncode=1, stderr_data=b"Remote closed\n")
            # 4th launch stops the test
            stop_event.set()
            return _FakeProcess(returncode=0)

        worker = relay.CameraWorker(
            settings=settings,
            camera=cam,
            secrets=secrets,
            stop_event=stop_event,
            logger=logger,
            popen_factory=fake_popen,
            monotonic_fn=clock.now,
            poll_interval_seconds=0.01,
        )

        # Capture backoff values after each iteration via monkey-patching compute_backoff spy
        orig_compute = relay.compute_backoff

        def spy_compute(*args: Any, **kwargs: Any) -> float:
            val = orig_compute(*args, **kwargs)
            recorded_backoffs.append(val)
            return val

        relay.compute_backoff = spy_compute  # type: ignore[assignment]
        try:
            worker.start()
            worker.join(timeout=5.0)
        finally:
            relay.compute_backoff = orig_compute  # type: ignore[assignment]

        self.assertFalse(worker.is_alive())
        self.assertEqual(len(launch_cmds), 4)
        # Attempt 1 fail -> 0.02, Attempt 2 fail -> 0.04, Attempt 3 stable (45s) -> reset to 0.02
        self.assertEqual(recorded_backoffs, [0.02, 0.04, 0.02])

        logs = log_buf.getvalue()
        self.assertNotIn("secret_cam_01_key", logs)
        self.assertNotIn("pass123", logs)
        self.assertIn("rtsps://***:***@api.example.com:8322/cameras/CAM-01", logs)

    def test_watchdog_terminates_stalled_ffmpeg_and_reconnects(self) -> None:
        stop_event = threading.Event()
        stalled_procs: list[_FakeProcess] = []
        second_started = threading.Event()

        settings = relay.RelaySettings(
            ingest_base_url="rtsps://api.example.com:8322",
            reconnect_initial_seconds=0.01,
            reconnect_max_seconds=0.05,
            reconnect_jitter_ratio=0.0,
            stall_timeout_seconds=0.08,
        )
        cam = relay.CameraConfig(
            camera_code="CAM-WATCH",
            publish_key="watch_secret",
            source_type="rtsp",
            source_url="rtsp://u:p@192.168.1.99:554/stream1",
        )

        def fake_popen(_cmd: list[str], **_kwargs: Any) -> _FakeProcess:
            if not stalled_procs:
                # Never exits on its own and emits no stderr -> watchdog must kill it
                proc = _FakeProcess(returncode=None, stay_alive_event=threading.Event())
                stalled_procs.append(proc)
                return proc
            second_started.set()
            stop_event.set()
            return _FakeProcess(returncode=0)

        quiet_logger = logging.getLogger("test.worker.watchdog")
        quiet_logger.setLevel(logging.CRITICAL)
        quiet_logger.propagate = False
        quiet_logger.handlers.clear()
        quiet_logger.addHandler(logging.NullHandler())

        worker = relay.CameraWorker(
            settings=settings,
            camera=cam,
            secrets=relay.extract_secrets([cam]),
            stop_event=stop_event,
            logger=quiet_logger,
            popen_factory=fake_popen,
            poll_interval_seconds=0.02,
        )
        worker.start()
        self.assertTrue(second_started.wait(timeout=3.0))
        worker.join(timeout=3.0)

        self.assertEqual(len(stalled_procs), 1)
        self.assertTrue(stalled_procs[0].terminated)

    def test_stream_stderr_marks_activity_immediately_on_small_pipe_chunks(self) -> None:
        r_fd, w_fd = os.pipe()
        reader = os.fdopen(r_fd, "rb", buffering=0)
        writer = os.fdopen(w_fd, "wb", buffering=0)
        activity_event = threading.Event()
        activity_count = [0]

        def on_activity() -> None:
            activity_count[0] += 1
            activity_event.set()

        quiet_logger = logging.getLogger("test.stderr.pipe")
        quiet_logger.setLevel(logging.DEBUG)
        quiet_logger.propagate = False
        quiet_logger.handlers.clear()
        quiet_logger.addHandler(logging.NullHandler())

        thread = threading.Thread(
            target=relay._stream_stderr,
            kwargs={
                "stream": reader,
                "camera_code": "CAM-PIPE",
                "secrets": (),
                "logger": quiet_logger,
                "on_activity": on_activity,
            },
            daemon=True,
        )
        thread.start()
        try:
            # 75 bytes << 1024 bytes: must trigger activity immediately without waiting for 1024B
            writer.write(b"frame=  120 fps=25.0 q=-1.0 size=N/A time=00:00:05.00 bitrate=N/A speed=1.00x\r")
            writer.flush()
            self.assertTrue(
                activity_event.wait(timeout=1.5),
                "Small FFmpeg stats chunk blocked in pipe instead of updating watchdog activity",
            )
            self.assertGreaterEqual(activity_count[0], 1)
        finally:
            writer.close()
            thread.join(timeout=2.0)
            reader.close()

    def test_multi_camera_isolation_and_graceful_shutdown(self) -> None:
        with tempfile.TemporaryDirectory() as tmpdir:
            video_file = Path(tmpdir) / "pond2-demo.mp4"
            video_file.write_bytes(b"fake-mp4-data")
            heartbeat_file = Path(tmpdir) / "relay-healthy"

            settings = relay.RelaySettings(
                ingest_base_url="rtsps://api.example.com:8322",
                reconnect_initial_seconds=0.02,
                reconnect_max_seconds=0.05,
                reconnect_jitter_ratio=0.0,
                stall_timeout_seconds=0.0,
                heartbeat_file=str(heartbeat_file),
                heartbeat_interval_seconds=0.05,
            )
            cam1 = relay.CameraConfig(
                camera_code="CAM-01",
                publish_key="key-cam-01",
                source_type="rtsp",
                source_url="rtsp://u:p@192.168.1.50:554/stream1",
            )
            cam2 = relay.CameraConfig(
                camera_code="CAM-02",
                publish_key="key-cam-02",
                source_type="file",
                source_url=str(video_file),
            )

            cam1_attempts = 0
            cam2_launches = 0
            cam2_proc_holder: list[_FakeProcess] = []
            cam1_retried = threading.Event()
            cam2_started = threading.Event()
            lock = threading.Lock()

            def fake_popen(cmd: list[str], **_kwargs: Any) -> _FakeProcess:
                nonlocal cam1_attempts, cam2_launches
                dest = cmd[-1]
                if "/cameras/CAM-01" in dest:
                    with lock:
                        cam1_attempts += 1
                        if cam1_attempts >= 3:
                            cam1_retried.set()
                    return _FakeProcess(returncode=1, stderr_data=b"Camera power lost\n")
                else:
                    with lock:
                        cam2_launches += 1
                    proc = _FakeProcess(returncode=None, stay_alive_event=threading.Event())
                    cam2_proc_holder.append(proc)
                    cam2_started.set()
                    return proc

            quiet_logger = logging.getLogger("test.supervisor.isolation")
            quiet_logger.setLevel(logging.CRITICAL)
            quiet_logger.propagate = False
            quiet_logger.handlers.clear()
            quiet_logger.addHandler(logging.NullHandler())

            supervisor = relay.RelaySupervisor(
                settings=settings,
                cameras=[cam1, cam2],
                logger=quiet_logger,
                popen_factory=fake_popen,
                poll_interval_seconds=0.02,
            )

            sup_thread = threading.Thread(target=supervisor.run, daemon=True)
            sup_thread.start()

            # Wait until Camera 1 has failed & retried >= 3 times while Camera 2 stays running
            self.assertTrue(cam2_started.wait(timeout=3.0))
            self.assertTrue(cam1_retried.wait(timeout=3.0))
            # Wait briefly for heartbeat file to be written
            time.sleep(0.08)
            self.assertTrue(heartbeat_file.is_file())

            # Camera 2 must have stayed up continuously (launched exactly once, not disrupted by Camera 1)
            self.assertEqual(cam2_launches, 1)
            self.assertFalse(cam2_proc_holder[0].terminated)

            # Trigger graceful shutdown
            supervisor.stop()
            sup_thread.join(timeout=5.0)
            self.assertFalse(sup_thread.is_alive())
            # Camera 2 FFmpeg process must be terminated cleanly
            self.assertTrue(cam2_proc_holder[0].terminated)
            self.assertFalse(heartbeat_file.exists())


if __name__ == "__main__":
    unittest.main()
