import hashlib
import http.server
import importlib.util
import os
import ssl
import stat
import subprocess
import tarfile
import tempfile
import threading
import unittest
import urllib.error
import zipfile
from unittest import mock

LIVE_PATH = os.path.join(os.path.dirname(os.path.abspath(__file__)), "live.py")


def load_live_module(module_name="opensim_live_test_mod"):
    spec = importlib.util.spec_from_file_location(module_name, LIVE_PATH)
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


live = load_live_module("opensim_live")


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


class DownloadVerificationTests(unittest.TestCase):
    def test_reuses_valid_cached_file_without_downloading(self):
        payload = b"valid cached archive bytes"
        digest = sha256_bytes(payload)
        with tempfile.TemporaryDirectory() as tmp:
            dest = os.path.join(tmp, "archive.zip")
            with open(dest, "wb") as f:
                f.write(payload)

            with mock.patch.object(live.shutil, "which", return_value="/usr/bin/curl"), \
                 mock.patch.object(live.subprocess, "call") as mock_call, \
                 mock.patch.object(live.urllib.request, "urlopen") as mock_urlopen:
                result = live.download("https://example.invalid/archive.zip", dest, digest)

            self.assertEqual(result, dest)
            mock_call.assert_not_called()
            mock_urlopen.assert_not_called()

    def test_downloads_and_verifies_fresh_file(self):
        payload = b"fresh verified archive bytes"
        digest = sha256_bytes(payload)
        with tempfile.TemporaryDirectory() as tmp:
            dest = os.path.join(tmp, "sub", "archive.zip")

            def fake_curl(cmd):
                out_path = cmd[cmd.index("-o") + 1]
                with open(out_path, "wb") as f:
                    f.write(payload)
                return 0

            with mock.patch.object(live.shutil, "which", return_value="/usr/bin/curl"), \
                 mock.patch.object(live.subprocess, "call", side_effect=fake_curl) as mock_call:
                result = live.download("https://example.invalid/archive.zip", dest, digest.upper())

            self.assertEqual(result, dest)
            self.assertEqual(mock_call.call_count, 1)
            cmd = mock_call.call_args[0][0]
            self.assertEqual(
                cmd,
                [
                    "curl",
                    "-fsSL",
                    "--connect-timeout", "30",
                    "--speed-limit", "32768",
                    "--speed-time", "60",
                    "-m", "1800",
                    "--retry", "0",
                    "-o", dest + ".part",
                    "https://example.invalid/archive.zip",
                ],
            )
            with open(dest, "rb") as f:
                self.assertEqual(f.read(), payload)
            self.assertFalse(os.path.exists(dest + ".part"))

    def test_tampered_cache_is_deleted_with_stale_ids_and_redownloaded(self):
        good_payload = b"authentic upstream archive"
        good_digest = sha256_bytes(good_payload)
        with tempfile.TemporaryDirectory() as tmp:
            dest = os.path.join(tmp, "OAR-Furniture_Vault(1X1).tgz")
            ids_path = dest + ".ids"
            with open(dest, "wb") as f:
                f.write(b"corrupted cached bytes")
            with open(ids_path, "w") as f:
                f.write("stale-asset-id\n")

            def fake_curl(cmd):
                out_path = cmd[cmd.index("-o") + 1]
                with open(out_path, "wb") as f:
                    f.write(good_payload)
                return 0

            with mock.patch.object(live.shutil, "which", return_value="/usr/bin/curl"), \
                 mock.patch.object(live.subprocess, "call", side_effect=fake_curl) as mock_call:
                result = live.download("https://example.invalid/oar.tgz", dest, good_digest)

            self.assertEqual(result, dest)
            self.assertEqual(mock_call.call_count, 1)
            with open(dest, "rb") as f:
                self.assertEqual(f.read(), good_payload)
            self.assertFalse(os.path.exists(ids_path))

    def test_tampered_fresh_download_fails_closed(self):
        expected_digest = sha256_bytes(b"expected content")
        tampered_payload = b"tampered upstream content"
        actual_digest = sha256_bytes(tampered_payload)
        with tempfile.TemporaryDirectory() as tmp:
            dest = os.path.join(tmp, "archive.zip")

            def fake_curl(cmd):
                out_path = cmd[cmd.index("-o") + 1]
                with open(out_path, "wb") as f:
                    f.write(tampered_payload)
                return 0

            with mock.patch.object(live.shutil, "which", return_value="/usr/bin/curl"), \
                 mock.patch.object(live.subprocess, "call", side_effect=fake_curl) as mock_call:
                with self.assertRaises(SystemExit) as ctx:
                    live.download("https://example.invalid/archive.zip", dest, expected_digest)

            msg = str(ctx.exception)
            self.assertIn(expected_digest, msg)
            self.assertIn(actual_digest, msg)
            self.assertEqual(mock_call.call_count, 1)
            self.assertFalse(os.path.exists(dest))
            self.assertFalse(os.path.exists(dest + ".part"))

    def test_tampered_cache_and_tampered_redownload_fails_closed_after_one_retry(self):
        expected_digest = sha256_bytes(b"expected content")
        bad_payload = b"still bad after redownload"
        actual_digest = sha256_bytes(bad_payload)
        with tempfile.TemporaryDirectory() as tmp:
            dest = os.path.join(tmp, "archive.zip")
            with open(dest, "wb") as f:
                f.write(b"bad cached content")

            def fake_curl(cmd):
                out_path = cmd[cmd.index("-o") + 1]
                with open(out_path, "wb") as f:
                    f.write(bad_payload)
                return 0

            with mock.patch.object(live.shutil, "which", return_value="/usr/bin/curl"), \
                 mock.patch.object(live.subprocess, "call", side_effect=fake_curl) as mock_call:
                with self.assertRaises(SystemExit) as ctx:
                    live.download("https://example.invalid/archive.zip", dest, expected_digest)

            msg = str(ctx.exception)
            self.assertIn(expected_digest, msg)
            self.assertIn(actual_digest, msg)
            self.assertEqual(mock_call.call_count, 1)
            self.assertFalse(os.path.exists(dest))
            self.assertFalse(os.path.exists(dest + ".part"))

    def test_rejects_missing_or_malformed_expected_digest(self):
        with tempfile.TemporaryDirectory() as tmp:
            dest = os.path.join(tmp, "archive.zip")
            for bad_digest in ("", "not-a-sha256", "a" * 63, "g" * 64):
                with self.subTest(bad_digest=bad_digest):
                    with mock.patch.object(live.subprocess, "call") as mock_call:
                        with self.assertRaises(SystemExit):
                            live.download("https://example.invalid/archive.zip", dest, bad_digest)
                    mock_call.assert_not_called()

    def test_env_digest_overrides_and_custom_url_requirement(self):
        custom_dist_sha = "a" * 64
        custom_oar_sha = "b" * 64
        with mock.patch.dict(os.environ, {
            "OPENSIM_DIST_URL": "https://mirror.example/custom.zip",
            "OPENSIM_DIST_SHA256": custom_dist_sha,
            "OPENSIM_BIG_OAR_SHA256": custom_oar_sha,
        }, clear=False):
            mod = load_live_module("opensim_live_override")
            self.assertEqual(mod.DIST, "https://mirror.example/custom.zip")
            self.assertEqual(mod.DIST_SHA256, custom_dist_sha)
            self.assertEqual(mod.BIG_OAR_SHA256, custom_oar_sha)

        env_without_dist_sha = dict(os.environ)
        env_without_dist_sha["OPENSIM_DIST_URL"] = "https://mirror.example/custom.zip"
        env_without_dist_sha.pop("OPENSIM_DIST_SHA256", None)
        with mock.patch.dict(os.environ, env_without_dist_sha, clear=True):
            mod = load_live_module("opensim_live_custom_no_sha")
            self.assertEqual(mod.DIST_SHA256, "")
            with tempfile.TemporaryDirectory() as tmp:
                with self.assertRaises(SystemExit):
                    mod.download(mod.DIST, os.path.join(tmp, "opensim.zip"), mod.DIST_SHA256)

    def test_single_url_retries_once_on_curl_error_and_resumes_part(self):
        prefix = b"partial-first-chunk-"
        suffix = b"resumed-second-chunk"
        payload = prefix + suffix
        digest = sha256_bytes(payload)
        with tempfile.TemporaryDirectory() as tmp:
            dest = os.path.join(tmp, "archive.zip")
            cmds = []

            def fake_curl(cmd):
                cmds.append(list(cmd))
                out_path = cmd[cmd.index("-o") + 1]
                if len(cmds) == 1:
                    self.assertNotIn("-C", cmd)
                    with open(out_path, "wb") as f:
                        f.write(prefix)
                    return 28
                self.assertIn("-C", cmd)
                self.assertEqual(cmd[cmd.index("-C") + 1], "-")
                self.assertTrue(os.path.exists(out_path))
                with open(out_path, "rb") as f:
                    self.assertEqual(f.read(), prefix)
                with open(out_path, "ab") as f:
                    f.write(suffix)
                return 0

            with mock.patch.object(live.shutil, "which", return_value="/usr/bin/curl"), \
                 mock.patch.object(live.subprocess, "call", side_effect=fake_curl), \
                 mock.patch.object(live.time, "sleep") as mock_sleep, \
                 mock.patch.object(live, "log") as mock_log:
                result = live.download("https://example.invalid/archive.zip", dest, digest)

            self.assertEqual(result, dest)
            self.assertEqual(len(cmds), 2)
            mock_sleep.assert_called_once_with(live.DOWNLOAD_RETRY_BACKOFF_SECONDS)
            with open(dest, "rb") as f:
                self.assertEqual(f.read(), payload)
            self.assertFalse(os.path.exists(dest + ".part"))
            logged = " ".join(" ".join(map(str, call.args)) for call in mock_log.call_args_list)
            self.assertIn("curl exit 28", logged)
            self.assertIn("https://example.invalid/archive.zip", logged)

    def test_resume_exit_33_deletes_part_and_retries_cleanly_from_byte_zero(self):
        payload = b"clean-full-archive-after-exit-33"
        digest = sha256_bytes(payload)
        with tempfile.TemporaryDirectory() as tmp:
            dest = os.path.join(tmp, "archive.zip")
            cmds = []

            def fake_curl(cmd):
                cmds.append(list(cmd))
                out_path = cmd[cmd.index("-o") + 1]
                if len(cmds) == 1:
                    self.assertNotIn("-C", cmd)
                    with open(out_path, "wb") as f:
                        f.write(b"partial-bytes")
                    return 28
                if len(cmds) == 2:
                    self.assertIn("-C", cmd)
                    self.assertEqual(cmd[cmd.index("-C") + 1], "-")
                    self.assertTrue(os.path.exists(out_path))
                    return 33
                self.assertNotIn("-C", cmd)
                self.assertFalse(os.path.exists(out_path))
                with open(out_path, "wb") as f:
                    f.write(payload)
                return 0

            with mock.patch.object(live.shutil, "which", return_value="/usr/bin/curl"), \
                 mock.patch.object(live.subprocess, "call", side_effect=fake_curl), \
                 mock.patch.object(live.time, "sleep") as mock_sleep, \
                 mock.patch.object(live, "log") as mock_log:
                result = live.download("https://example.invalid/archive.zip", dest, digest)

            self.assertEqual(result, dest)
            self.assertEqual(len(cmds), 3)
            mock_sleep.assert_called_once_with(live.DOWNLOAD_RETRY_BACKOFF_SECONDS)
            with open(dest, "rb") as f:
                self.assertEqual(f.read(), payload)
            self.assertFalse(os.path.exists(dest + ".part"))
            logged = " ".join(" ".join(map(str, call.args)) for call in mock_log.call_args_list)
            self.assertIn("curl exit 33", logged)

    def test_resumed_sha256_mismatch_deletes_part_and_fails_closed(self):
        expected_digest = sha256_bytes(b"expected-resumed-archive")
        with tempfile.TemporaryDirectory() as tmp:
            dest = os.path.join(tmp, "archive.zip")
            cmds = []

            def fake_curl(cmd):
                cmds.append(list(cmd))
                out_path = cmd[cmd.index("-o") + 1]
                if len(cmds) == 1:
                    with open(out_path, "wb") as f:
                        f.write(b"partial-")
                    return 28
                self.assertIn("-C", cmd)
                with open(out_path, "ab") as f:
                    f.write(b"corrupted-tail")
                return 0

            with mock.patch.object(live.shutil, "which", return_value="/usr/bin/curl"), \
                 mock.patch.object(live.subprocess, "call", side_effect=fake_curl), \
                 mock.patch.object(live.time, "sleep") as mock_sleep:
                with self.assertRaises(SystemExit) as ctx:
                    live.download("https://example.invalid/archive.zip", dest, expected_digest)

            self.assertIn("SHA-256 mismatch", str(ctx.exception))
            self.assertEqual(len(cmds), 2)
            mock_sleep.assert_called_once_with(live.DOWNLOAD_RETRY_BACKOFF_SECONDS)
            self.assertFalse(os.path.exists(dest))
            self.assertFalse(os.path.exists(dest + ".part"))

    def test_single_url_total_failure_cleans_part(self):
        expected_digest = sha256_bytes(b"expected-archive")
        with tempfile.TemporaryDirectory() as tmp:
            dest = os.path.join(tmp, "archive.zip")
            calls = []

            def fake_curl(cmd):
                calls.append(list(cmd))
                out_path = cmd[cmd.index("-o") + 1]
                with open(out_path, "ab") as f:
                    f.write(b"chunk")
                return 28 if len(calls) == 1 else 56

            with mock.patch.object(live.shutil, "which", return_value="/usr/bin/curl"), \
                 mock.patch.object(live.subprocess, "call", side_effect=fake_curl), \
                 mock.patch.object(live.time, "sleep") as mock_sleep:
                with self.assertRaises(SystemExit) as ctx:
                    live.download("https://example.invalid/archive.zip", dest, expected_digest)

            msg = str(ctx.exception)
            self.assertIn("curl exit 28", msg)
            self.assertIn("curl exit 56", msg)
            self.assertEqual(len(calls), 2)
            mock_sleep.assert_called_once_with(live.DOWNLOAD_RETRY_BACKOFF_SECONDS)
            self.assertIn("-C", calls[1])
            self.assertFalse(os.path.exists(dest))
            self.assertFalse(os.path.exists(dest + ".part"))

    def test_download_max_time_env(self):
        self.assertEqual(live.DOWNLOAD_MAX_TIME, 1800)

        base_env = {
            k: v for k, v in os.environ.items()
            if k not in ("OPENSIM_DOWNLOAD_MAX_TIME", "OPENSIM_CURL_MAX_TIME")
        }
        with mock.patch.dict(os.environ, dict(base_env, OPENSIM_DOWNLOAD_MAX_TIME="900"), clear=True):
            mod = load_live_module("opensim_live_custom_timeout")
            self.assertEqual(mod.DOWNLOAD_MAX_TIME, 900)
            self.assertEqual(mod.CURL_DOWNLOAD_FLAGS[mod.CURL_DOWNLOAD_FLAGS.index("-m") + 1], "900")

        with mock.patch.dict(os.environ, dict(base_env, OPENSIM_DOWNLOAD_MAX_TIME="   "), clear=True):
            mod = load_live_module("opensim_live_blank_timeout")
            self.assertEqual(mod.DOWNLOAD_MAX_TIME, 1800)
            self.assertEqual(mod.CURL_DOWNLOAD_FLAGS[mod.CURL_DOWNLOAD_FLAGS.index("-m") + 1], "1800")

        for bad_val in ("0", "-5", "abc"):
            with self.subTest(bad_val=bad_val):
                with mock.patch.dict(os.environ, dict(base_env, OPENSIM_DOWNLOAD_MAX_TIME=bad_val), clear=True):
                    with self.assertRaises(SystemExit):
                        load_live_module("opensim_live_bad_timeout")

    def test_mirror_fallback_retries_each_url_before_advancing_on_curl_failure(self):
        payload = b"good fallback archive bytes"
        digest = sha256_bytes(payload)
        urls = [
            "https://mirror1.invalid/oar.tgz",
            "https://origin.invalid/oar.tgz",
        ]
        with tempfile.TemporaryDirectory() as tmp:
            dest = os.path.join(tmp, "oar.tgz")
            seen_urls = []

            def fake_curl(cmd):
                url = cmd[-1]
                seen_urls.append(url)
                out_path = cmd[cmd.index("-o") + 1]
                if url == urls[0]:
                    with open(out_path, "wb") as f:
                        f.write(b"partial-mirror1")
                    return 28
                self.assertNotIn("-C", cmd)
                self.assertFalse(os.path.exists(out_path))
                with open(out_path, "wb") as f:
                    f.write(payload)
                return 0

            with mock.patch.object(live.shutil, "which", return_value="/usr/bin/curl"), \
                 mock.patch.object(live.subprocess, "call", side_effect=fake_curl), \
                 mock.patch.object(live.time, "sleep") as mock_sleep, \
                 mock.patch.object(live, "log") as mock_log:
                result = live.download(urls, dest, digest)

            self.assertEqual(result, dest)
            self.assertEqual(seen_urls, [urls[0], urls[0], urls[1]])
            mock_sleep.assert_called_once_with(live.DOWNLOAD_RETRY_BACKOFF_SECONDS)
            with open(dest, "rb") as f:
                self.assertEqual(f.read(), payload)
            self.assertFalse(os.path.exists(dest + ".part"))
            logged = " ".join(" ".join(map(str, call.args)) for call in mock_log.call_args_list)
            self.assertIn("curl exit 28", logged)
            self.assertIn(urls[0], logged)

    def test_mirror_recovers_on_second_attempt_without_falling_back(self):
        prefix = b"recovered "
        suffix = b"mirror1 bytes"
        payload = prefix + suffix
        digest = sha256_bytes(payload)
        urls = [
            "https://mirror1.invalid/oar.tgz",
            "https://mirror2.invalid/oar.tgz",
        ]
        with tempfile.TemporaryDirectory() as tmp:
            dest = os.path.join(tmp, "oar.tgz")
            seen_urls = []

            def fake_curl(cmd):
                url = cmd[-1]
                seen_urls.append(url)
                out_path = cmd[cmd.index("-o") + 1]
                if len(seen_urls) == 1:
                    self.assertNotIn("-C", cmd)
                    with open(out_path, "wb") as f:
                        f.write(prefix)
                    return 56
                self.assertIn("-C", cmd)
                self.assertTrue(os.path.exists(out_path))
                with open(out_path, "ab") as f:
                    f.write(suffix)
                return 0

            with mock.patch.object(live.shutil, "which", return_value="/usr/bin/curl"), \
                 mock.patch.object(live.subprocess, "call", side_effect=fake_curl), \
                 mock.patch.object(live.time, "sleep") as mock_sleep:
                result = live.download(urls, dest, digest)

            self.assertEqual(result, dest)
            self.assertEqual(seen_urls, [urls[0], urls[0]])
            mock_sleep.assert_called_once_with(live.DOWNLOAD_RETRY_BACKOFF_SECONDS)
            with open(dest, "rb") as f:
                self.assertEqual(f.read(), payload)

    def test_tls_curl_error_fails_fast_and_advances_to_next_url(self):
        payload = b"verified fallback bytes"
        digest = sha256_bytes(payload)
        urls = [
            "https://expired-cert.invalid/oar.tgz",
            "https://github-release.invalid/oar.tgz",
        ]
        for tls_code in (60, 35):
            with self.subTest(tls_code=tls_code):
                with tempfile.TemporaryDirectory() as tmp:
                    dest = os.path.join(tmp, "oar.tgz")
                    seen_urls = []

                    def fake_curl(cmd):
                        url = cmd[-1]
                        seen_urls.append(url)
                        out_path = cmd[cmd.index("-o") + 1]
                        if url == urls[0]:
                            return tls_code
                        with open(out_path, "wb") as f:
                            f.write(payload)
                        return 0

                    with mock.patch.object(live.shutil, "which", return_value="/usr/bin/curl"), \
                         mock.patch.object(live.subprocess, "call", side_effect=fake_curl), \
                         mock.patch.object(live.time, "sleep") as mock_sleep, \
                         mock.patch.object(live, "log") as mock_log:
                        result = live.download(urls, dest, digest)

                    self.assertEqual(result, dest)
                    self.assertEqual(seen_urls, urls)
                    mock_sleep.assert_not_called()
                    logged = " ".join(" ".join(map(str, call.args)) for call in mock_log.call_args_list)
                    self.assertIn(f"non-retryable TLS curl exit {tls_code}", logged)
                    self.assertIn(urls[0], logged)

    def test_urllib_tls_error_fails_fast_without_retry(self):
        payload = b"verified fallback bytes via urllib"
        digest = sha256_bytes(payload)
        urls = [
            "https://expired-cert.invalid/oar.tgz",
            "https://github-release.invalid/oar.tgz",
        ]
        with tempfile.TemporaryDirectory() as tmp:
            dest = os.path.join(tmp, "oar.tgz")
            seen_urls = []

            class FakeResponse:
                def __init__(self, data):
                    self._pos = 0
                    self._data = data

                def read(self, n=-1):
                    if self._pos >= len(self._data):
                        return b""
                    if n < 0:
                        chunk = self._data[self._pos:]
                        self._pos = len(self._data)
                        return chunk
                    chunk = self._data[self._pos:self._pos + n]
                    self._pos += len(chunk)
                    return chunk

                def __enter__(self):
                    return self

                def __exit__(self, *args):
                    return False

            def fake_urlopen(url, timeout=None):
                seen_urls.append(url)
                if url == urls[0]:
                    raise urllib.error.URLError(ssl.SSLCertVerificationError("certificate has expired"))
                return FakeResponse(payload)

            with mock.patch.object(live.shutil, "which", return_value=None), \
                 mock.patch.object(live.urllib.request, "urlopen", side_effect=fake_urlopen), \
                 mock.patch.object(live.time, "sleep") as mock_sleep:
                result = live.download(urls, dest, digest)

            self.assertEqual(result, dest)
            self.assertEqual(seen_urls, urls)
            mock_sleep.assert_not_called()
            with open(dest, "rb") as f:
                self.assertEqual(f.read(), payload)

    def test_mirror_sha256_mismatch_cleans_part_and_falls_back(self):
        good_payload = b"authentic mirror 2 bytes"
        good_digest = sha256_bytes(good_payload)
        urls = [
            "https://mirror-bad.invalid/oar.tgz",
            "https://mirror-good.invalid/oar.tgz",
        ]
        with tempfile.TemporaryDirectory() as tmp:
            dest = os.path.join(tmp, "oar.tgz")
            seen_urls = []

            def fake_curl(cmd):
                url = cmd[-1]
                seen_urls.append(url)
                out_path = cmd[cmd.index("-o") + 1]
                self.assertFalse(os.path.exists(out_path))
                with open(out_path, "wb") as f:
                    f.write(b"corrupted mirror 1 bytes" if url == urls[0] else good_payload)
                return 0

            with mock.patch.object(live.shutil, "which", return_value="/usr/bin/curl"), \
                 mock.patch.object(live.subprocess, "call", side_effect=fake_curl), \
                 mock.patch.object(live, "log") as mock_log:
                result = live.download(urls, dest, good_digest)

            self.assertEqual(result, dest)
            self.assertEqual(seen_urls, urls)
            with open(dest, "rb") as f:
                self.assertEqual(f.read(), good_payload)
            self.assertFalse(os.path.exists(dest + ".part"))
            logged = " ".join(" ".join(map(str, call.args)) for call in mock_log.call_args_list)
            self.assertIn("SHA-256 mismatch", logged)
            self.assertIn(urls[0], logged)

    def test_total_failure_across_mirrors_exits_nonzero_and_cleans_part(self):
        expected_digest = sha256_bytes(b"expected oar")
        urls = [
            "https://mirror1.invalid/oar.tgz",
            "https://mirror2.invalid/oar.tgz",
        ]
        with tempfile.TemporaryDirectory() as tmp:
            dest = os.path.join(tmp, "oar.tgz")
            seen_urls = []

            def fake_curl(cmd):
                url = cmd[-1]
                seen_urls.append(url)
                out_path = cmd[cmd.index("-o") + 1]
                with open(out_path, "wb") as f:
                    f.write(b"junk")
                return 28 if url == urls[0] else 56

            with mock.patch.object(live.shutil, "which", return_value="/usr/bin/curl"), \
                 mock.patch.object(live.subprocess, "call", side_effect=fake_curl), \
                 mock.patch.object(live.time, "sleep") as mock_sleep:
                with self.assertRaises(SystemExit) as ctx:
                    live.download(urls, dest, expected_digest)

            msg = str(ctx.exception)
            self.assertEqual(seen_urls, [urls[0], urls[0], urls[1], urls[1]])
            self.assertEqual(mock_sleep.call_count, 2)
            self.assertIn("curl exit 28", msg)
            self.assertIn("curl exit 56", msg)
            self.assertIn(urls[0], msg)
            self.assertIn(urls[1], msg)
            self.assertFalse(os.path.exists(dest))
            self.assertFalse(os.path.exists(dest + ".part"))

    def test_default_big_oar_targets_github_release_and_curl_flags_support_env_overrides(self):
        self.assertEqual(
            live.DEFAULT_BIG_OAR,
            "https://github.com/Kaleaon/Linkpoint-Android/releases/download/"
            f"{live.DEFAULT_BIG_OAR_TAG}/{live.BIG_OAR_FILENAME}",
        )
        self.assertEqual(
            live.build_curl_download_flags({}),
            (
                "-fsSL",
                "--connect-timeout", "30",
                "--speed-limit", "32768",
                "--speed-time", "60",
                "-m", "1800",
                "--retry", "0",
            ),
        )
        override_env = {
            "OPENSIM_CURL_CONNECT_TIMEOUT": "45",
            "OPENSIM_CURL_SPEED_LIMIT": "16384",
            "OPENSIM_CURL_SPEED_TIME": "90",
            "OPENSIM_CURL_MAX_TIME": "2400",
        }
        with mock.patch.dict(os.environ, override_env, clear=False):
            mod = load_live_module("opensim_live_curl_overrides")
            self.assertEqual(
                mod.CURL_DOWNLOAD_FLAGS,
                (
                    "-fsSL",
                    "--connect-timeout", "45",
                    "--speed-limit", "16384",
                    "--speed-time", "90",
                    "-m", "2400",
                    "--retry", "0",
                ),
            )
        for bad_val in ("0", "-10", "abc"):
            with self.subTest(bad_val=bad_val):
                with self.assertRaises(SystemExit):
                    live.build_curl_download_flags({"OPENSIM_CURL_MAX_TIME": bad_val})

    def test_big_oar_mirror_urls_parsing_and_fail_closed_custom_url(self):
        base_env = {
            k: v for k, v in os.environ.items()
            if k not in ("OPENSIM_BIG_OAR_URL", "OPENSIM_BIG_OAR_SHA256", "OPENSIM_BIG_OAR_MIRROR_URLS")
        }

        # Ordered mirrors before DEFAULT_BIG_OAR, ignoring blank tokens and duplicates, verified by DEFAULT_BIG_OAR_SHA256.
        mirror_env = dict(
            base_env,
            OPENSIM_BIG_OAR_MIRROR_URLS=(
                " , https://mirror1.example/oar.tgz ,\n"
                "   https://mirror2.example/oar.tgz  \n"
                "https://mirror1.example/oar.tgz, , "
                + live.DEFAULT_BIG_OAR
            ),
        )
        with mock.patch.dict(os.environ, mirror_env, clear=True):
            mod = load_live_module("opensim_live_mirrors")
            self.assertEqual(
                mod.BIG_OAR_URLS,
                (
                    "https://mirror1.example/oar.tgz",
                    "https://mirror2.example/oar.tgz",
                    mod.DEFAULT_BIG_OAR,
                ),
            )
            self.assertEqual(mod.BIG_OAR_SHA256, mod.DEFAULT_BIG_OAR_SHA256)

        # Empty or blank OPENSIM_BIG_OAR_MIRROR_URLS falls back cleanly to DEFAULT_BIG_OAR.
        blank_env = dict(base_env, OPENSIM_BIG_OAR_MIRROR_URLS="  , \n ,  ")
        with mock.patch.dict(os.environ, blank_env, clear=True):
            mod = load_live_module("opensim_live_blank_mirrors")
            self.assertEqual(mod.BIG_OAR_MIRROR_URLS, ())
            self.assertEqual(mod.BIG_OAR_URLS, (mod.DEFAULT_BIG_OAR,))
            self.assertEqual(mod.BIG_OAR_SHA256, mod.DEFAULT_BIG_OAR_SHA256)

        # Custom OPENSIM_BIG_OAR_URL without OPENSIM_BIG_OAR_SHA256 still fails closed even when mirrors are set.
        custom_no_sha_env = dict(
            base_env,
            OPENSIM_BIG_OAR_URL="https://custom.example/other.oar",
            OPENSIM_BIG_OAR_MIRROR_URLS="https://mirror1.example/oar.tgz",
        )
        with mock.patch.dict(os.environ, custom_no_sha_env, clear=True):
            mod = load_live_module("opensim_live_custom_oar_no_sha")
            self.assertEqual(mod.BIG_OAR_URLS, ("https://custom.example/other.oar",))
            self.assertEqual(mod.BIG_OAR_SHA256, "")
            with tempfile.TemporaryDirectory() as tmp:
                with self.assertRaises(SystemExit):
                    mod.prepare_big_oar(cache=tmp)

    def test_preflight_404_and_410_fail_fast_and_failover_to_mirror(self):
        payload = b"verified mirror payload after preflight failover"
        digest = sha256_bytes(payload)
        for status_code in (404, 410):
            with self.subTest(status_code=status_code):
                urls = [
                    f"https://missing-{status_code}.invalid/OAR-Furniture_Vault(1X1).tgz",
                    "https://mirror-ok.invalid/OAR-Furniture_Vault(1X1).tgz",
                ]
                with tempfile.TemporaryDirectory() as tmp:
                    dest = os.path.join(tmp, live.BIG_OAR_FILENAME)
                    preflight_urls = []
                    download_urls = []

                    def fake_run(cmd, **kwargs):
                        url = cmd[-1]
                        preflight_urls.append(url)
                        code = str(status_code) if url == urls[0] else "200"
                        return subprocess.CompletedProcess(cmd, 0, stdout=code, stderr="")

                    def fake_curl(cmd):
                        url = cmd[-1]
                        download_urls.append(url)
                        out_path = cmd[cmd.index("-o") + 1]
                        with open(out_path, "wb") as f:
                            f.write(payload)
                        return 0

                    with mock.patch.object(live.shutil, "which", return_value="/usr/bin/curl"), \
                         mock.patch.object(live.subprocess, "run", side_effect=fake_run), \
                         mock.patch.object(live.subprocess, "call", side_effect=fake_curl), \
                         mock.patch.object(live.time, "sleep") as mock_sleep, \
                         mock.patch.object(live, "log") as mock_log:
                        result = live.download(urls, dest, digest)

                    self.assertEqual(result, dest)
                    self.assertEqual(preflight_urls, urls)
                    self.assertEqual(download_urls, [urls[1]])
                    mock_sleep.assert_not_called()
                    with open(dest, "rb") as f:
                        self.assertEqual(f.read(), payload)
                    logged = " ".join(" ".join(map(str, call.args)) for call in mock_log.call_args_list)
                    self.assertIn(f"non-retryable HTTP {status_code}", logged)
                    self.assertIn(urls[0], logged)

    def test_preflight_405_method_not_allowed_falls_through_to_download(self):
        payload = b"head rejected but get succeeded"
        digest = sha256_bytes(payload)
        url = "https://get-only.invalid/OAR-Furniture_Vault(1X1).tgz"
        with tempfile.TemporaryDirectory() as tmp:
            dest = os.path.join(tmp, live.BIG_OAR_FILENAME)

            def fake_run(cmd, **kwargs):
                return subprocess.CompletedProcess(cmd, 0, stdout="405", stderr="")

            def fake_curl(cmd):
                out_path = cmd[cmd.index("-o") + 1]
                with open(out_path, "wb") as f:
                    f.write(payload)
                return 0

            with mock.patch.object(live.shutil, "which", return_value="/usr/bin/curl"), \
                 mock.patch.object(live.subprocess, "run", side_effect=fake_run), \
                 mock.patch.object(live.subprocess, "call", side_effect=fake_curl) as mock_call:
                result = live.download(url, dest, digest)

            self.assertEqual(result, dest)
            self.assertEqual(mock_call.call_count, 1)

    def test_urllib_404_and_410_fail_fast_and_failover_to_mirror(self):
        payload = b"verified urllib mirror payload"
        digest = sha256_bytes(payload)
        for status_code in (404, 410):
            with self.subTest(status_code=status_code):
                urls = [
                    f"https://missing-{status_code}.invalid/oar.tgz",
                    "https://mirror-ok.invalid/oar.tgz",
                ]
                with tempfile.TemporaryDirectory() as tmp:
                    dest = os.path.join(tmp, live.BIG_OAR_FILENAME)
                    seen_urls = []

                    class FakeResponse:
                        def __init__(self, data):
                            self._pos = 0
                            self._data = data

                        def read(self, n=-1):
                            if self._pos >= len(self._data):
                                return b""
                            if n < 0:
                                chunk = self._data[self._pos:]
                                self._pos = len(self._data)
                                return chunk
                            chunk = self._data[self._pos:self._pos + n]
                            self._pos += len(chunk)
                            return chunk

                        def __enter__(self):
                            return self

                        def __exit__(self, *args):
                            return False

                    def fake_urlopen(url, timeout=None):
                        seen_urls.append(url)
                        if url == urls[0]:
                            raise urllib.error.HTTPError(url, status_code, "Missing", hdrs=None, fp=None)
                        return FakeResponse(payload)

                    with mock.patch.object(live.shutil, "which", return_value=None), \
                         mock.patch.object(live.urllib.request, "urlopen", side_effect=fake_urlopen), \
                         mock.patch.object(live.time, "sleep") as mock_sleep:
                        result = live.download(urls, dest, digest)

                    self.assertEqual(result, dest)
                    self.assertEqual(seen_urls, urls)
                    mock_sleep.assert_not_called()
                    with open(dest, "rb") as f:
                        self.assertEqual(f.read(), payload)

    def test_all_urls_failing_preflight_emits_actionable_error_with_statuses_and_var_name(self):
        expected_digest = sha256_bytes(b"expected oar")
        urls = [
            "https://mirror1.invalid/OAR-Furniture_Vault(1X1).tgz",
            "https://github.invalid/Kaleaon/Linkpoint-Android/releases/download/opensim-oar-furniture-vault-497ff7cb/OAR-Furniture_Vault(1X1).tgz",
        ]
        with tempfile.TemporaryDirectory() as tmp:
            dest = os.path.join(tmp, live.BIG_OAR_FILENAME)

            def fake_run(cmd, **kwargs):
                url = cmd[-1]
                code = "410" if url == urls[0] else "404"
                return subprocess.CompletedProcess(cmd, 0, stdout=code, stderr="")

            with mock.patch.object(live.shutil, "which", return_value="/usr/bin/curl"), \
                 mock.patch.object(live.subprocess, "run", side_effect=fake_run), \
                 mock.patch.object(live.subprocess, "call") as mock_call, \
                 mock.patch.object(live.time, "sleep") as mock_sleep:
                with self.assertRaises(SystemExit) as ctx:
                    live.download(urls, dest, expected_digest)

            msg = str(ctx.exception)
            mock_call.assert_not_called()
            mock_sleep.assert_not_called()
            self.assertIn(urls[0], msg)
            self.assertIn(urls[1], msg)
            self.assertIn("HTTP 410", msg)
            self.assertIn("HTTP 404", msg)
            self.assertIn("OPENSIM_BIG_OAR_MIRROR_URLS", msg)

    def test_real_http_server_404_preflight_skips_retries_and_fails_over(self):
        if not live.shutil.which("curl"):
            self.skipTest("curl is required for local HTTP server preflight test")

        payload = b"real-http-mirror-oar-payload"
        digest = sha256_bytes(payload)
        requests_log = []

        class OarHandler(http.server.BaseHTTPRequestHandler):
            def do_HEAD(self):
                requests_log.append(("HEAD", self.path))
                if self.path == "/missing.tgz":
                    self.send_response(404)
                    self.end_headers()
                elif self.path == "/mirror.tgz":
                    self.send_response(200)
                    self.send_header("Content-Length", str(len(payload)))
                    self.end_headers()
                else:
                    self.send_response(410)
                    self.end_headers()

            def do_GET(self):
                requests_log.append(("GET", self.path))
                if self.path == "/mirror.tgz":
                    self.send_response(200)
                    self.send_header("Content-Length", str(len(payload)))
                    self.end_headers()
                    self.wfile.write(payload)
                else:
                    self.send_response(404)
                    self.end_headers()

            def log_message(self, format, *args):
                pass

        server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), OarHandler)
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        try:
            base = f"http://127.0.0.1:{server.server_port}"
            missing_url = f"{base}/missing.tgz"
            mirror_url = f"{base}/mirror.tgz"

            # 1) 404 primary skips GET/retry and fails over to 200 mirror.
            with tempfile.TemporaryDirectory() as tmp:
                dest = os.path.join(tmp, live.BIG_OAR_FILENAME)
                result = live.download([missing_url, mirror_url], dest, digest)
                self.assertEqual(result, dest)
                with open(dest, "rb") as f:
                    self.assertEqual(f.read(), payload)

            self.assertEqual(
                requests_log,
                [("HEAD", "/missing.tgz"), ("HEAD", "/mirror.tgz"), ("GET", "/mirror.tgz")],
            )

            # 2) Deliberate 404-only URL skips retry and prints HTTP 404 + OPENSIM_BIG_OAR_MIRROR_URLS.
            requests_log.clear()
            with tempfile.TemporaryDirectory() as tmp:
                dest = os.path.join(tmp, live.BIG_OAR_FILENAME)
                with self.assertRaises(SystemExit) as ctx:
                    live.download([missing_url], dest, digest)

            msg = str(ctx.exception)
            self.assertEqual(requests_log, [("HEAD", "/missing.tgz")])
            self.assertIn(missing_url, msg)
            self.assertIn("HTTP 404", msg)
            self.assertIn("OPENSIM_BIG_OAR_MIRROR_URLS", msg)
        finally:
            server.shutdown()
            server.server_close()
            thread.join(timeout=5)


class SafeZipExtractionTests(unittest.TestCase):
    def test_extracts_valid_zip_with_dirs_and_executable_bit(self):
        with tempfile.TemporaryDirectory() as tmp:
            zpath = os.path.join(tmp, "good.zip")
            out = os.path.join(tmp, "work")
            with zipfile.ZipFile(zpath, "w") as z:
                dir_info = zipfile.ZipInfo("bin/")
                dir_info.external_attr = (stat.S_IFDIR | 0o755) << 16
                z.writestr(dir_info, b"")

                file_info = zipfile.ZipInfo("bin/OpenSim.dll")
                file_info.external_attr = (stat.S_IFREG | 0o644) << 16
                z.writestr(file_info, b"dll-bytes")

                exec_info = zipfile.ZipInfo("bin/run.sh")
                exec_info.external_attr = (stat.S_IFREG | 0o755) << 16
                z.writestr(exec_info, b"#!/bin/sh\necho ok\n")

            live.safe_extract_zip(zpath, out)

            with open(os.path.join(out, "bin", "OpenSim.dll"), "rb") as f:
                self.assertEqual(f.read(), b"dll-bytes")
            run_sh = os.path.join(out, "bin", "run.sh")
            self.assertTrue(os.path.isfile(run_sh))
            self.assertTrue(os.stat(run_sh).st_mode & 0o111)

    def test_rejects_zip_slip_paths_before_writing_any_files(self):
        bad_names = [
            "../escape.txt",
            "sub/../../escape.txt",
            "/etc/evil.txt",
            "\\evil.txt",
            "C:\\evil.txt",
            "sub\\..\\..\\escape.txt",
        ]
        for bad_name in bad_names:
            with self.subTest(bad_name=bad_name):
                with tempfile.TemporaryDirectory() as tmp:
                    zpath = os.path.join(tmp, "slip.zip")
                    out = os.path.join(tmp, "work")
                    with zipfile.ZipFile(zpath, "w") as z:
                        z.writestr("good.txt", b"should not be extracted")
                        z.writestr(bad_name, b"pwned")

                    with self.assertRaises(ValueError):
                        live.safe_extract_zip(zpath, out)

                    self.assertFalse(os.path.exists(os.path.join(out, "good.txt")))
                    self.assertFalse(os.path.exists(os.path.join(tmp, "escape.txt")))

    def test_rejects_zip_symlinks_before_writing_any_files(self):
        with tempfile.TemporaryDirectory() as tmp:
            zpath = os.path.join(tmp, "symlink.zip")
            out = os.path.join(tmp, "work")
            with zipfile.ZipFile(zpath, "w") as z:
                z.writestr("good.txt", b"should not be extracted")
                link_info = zipfile.ZipInfo("bin/evil-link")
                link_info.create_system = 3  # Unix
                link_info.external_attr = (stat.S_IFLNK | 0o777) << 16
                z.writestr(link_info, "/etc/passwd")

            with self.assertRaises(ValueError):
                live.safe_extract_zip(zpath, out)

            self.assertFalse(os.path.exists(os.path.join(out, "good.txt")))
            self.assertFalse(os.path.lexists(os.path.join(out, "bin", "evil-link")))

    def test_rejects_escape_through_preexisting_symlink_in_dest(self):
        with tempfile.TemporaryDirectory() as tmp:
            outside = os.path.join(tmp, "outside")
            os.makedirs(outside)
            out = os.path.join(tmp, "work")
            os.makedirs(out)
            os.symlink(outside, os.path.join(out, "linkdir"))

            zpath = os.path.join(tmp, "escape.zip")
            with zipfile.ZipFile(zpath, "w") as z:
                z.writestr("linkdir/pwned.txt", b"escaped")

            with self.assertRaises(ValueError):
                live.safe_extract_zip(zpath, out)

            self.assertFalse(os.path.exists(os.path.join(outside, "pwned.txt")))


class OarAssetIdsTests(unittest.TestCase):
    def test_regenerates_stale_ids_file_when_oar_is_newer(self):
        with tempfile.TemporaryDirectory() as tmp:
            oar_path = os.path.join(tmp, "sample.tgz")
            asset_file = os.path.join(tmp, "asset.bin")
            with open(asset_file, "wb") as f:
                f.write(b"asset-bytes")
            with tarfile.open(oar_path, "w:gz") as t:
                t.add(asset_file, arcname="assets/11111111-2222-3333-4444-555555555555_texture.jp2")

            ids_path = oar_path + ".ids"
            with open(ids_path, "w") as f:
                f.write("stale-id\n")
            oar_mtime = os.path.getmtime(oar_path)
            os.utime(ids_path, (oar_mtime - 60, oar_mtime - 60))

            result = live.oar_asset_ids(oar_path)
            self.assertEqual(result, ids_path)
            with open(ids_path) as f:
                self.assertEqual(f.read().strip(), "11111111-2222-3333-4444-555555555555")


class PrefetchBigOarTests(unittest.TestCase):
    def _build_sample_oar_bytes(self, tmp, asset_names):
        oar_src = os.path.join(tmp, "source.tgz")
        asset_file = os.path.join(tmp, "asset.bin")
        with open(asset_file, "wb") as f:
            f.write(b"asset-bytes")
        with tarfile.open(oar_src, "w:gz") as t:
            for name in asset_names:
                t.add(asset_file, arcname=name)
        with open(oar_src, "rb") as f:
            return f.read()

    def test_prefetch_big_oar_downloads_verifies_and_indexes_assets(self):
        with tempfile.TemporaryDirectory() as tmp:
            cache_dir = os.path.join(tmp, "cache")
            oar_bytes = self._build_sample_oar_bytes(
                tmp,
                [
                    "assets/aaaaaaaa-1111-2222-3333-444444444444_mesh.llmesh",
                    "assets/bbbbbbbb-1111-2222-3333-444444444444_texture.jp2",
                    "objects/chair.xml",
                ],
            )
            expected_sha = sha256_bytes(oar_bytes)

            def fake_curl(cmd):
                out_path = cmd[cmd.index("-o") + 1]
                with open(out_path, "wb") as f:
                    f.write(oar_bytes)
                return 0

            with mock.patch.object(live, "BIG_OAR", "https://example.invalid/OAR-Furniture_Vault(1X1).tgz"), \
                 mock.patch.object(live, "BIG_OAR_SHA256", expected_sha), \
                 mock.patch.object(live.shutil, "which", return_value="/usr/bin/curl"), \
                 mock.patch.object(live.subprocess, "call", side_effect=fake_curl) as mock_call:
                oar_path, ids_path = live.prefetch_big_oar(cache=cache_dir)

            self.assertEqual(mock_call.call_count, 1)
            self.assertEqual(oar_path, os.path.join(cache_dir, live.BIG_OAR_FILENAME))
            self.assertEqual(ids_path, oar_path + ".ids")
            self.assertTrue(os.path.isfile(oar_path))
            with open(ids_path, encoding="utf-8") as f:
                self.assertEqual(
                    f.read().splitlines(),
                    [
                        "aaaaaaaa-1111-2222-3333-444444444444",
                        "bbbbbbbb-1111-2222-3333-444444444444",
                    ],
                )

            # Second call reuses the verified cached OAR and .ids without re-downloading.
            with mock.patch.object(live, "BIG_OAR", "https://example.invalid/OAR-Furniture_Vault(1X1).tgz"), \
                 mock.patch.object(live, "BIG_OAR_SHA256", expected_sha), \
                 mock.patch.object(live.shutil, "which", return_value="/usr/bin/curl"), \
                 mock.patch.object(live.subprocess, "call") as mock_call_again:
                oar_path2, ids_path2 = live.prefetch_big_oar(cache=cache_dir)

            self.assertEqual((oar_path2, ids_path2), (oar_path, ids_path))
            mock_call_again.assert_not_called()


if __name__ == "__main__":
    unittest.main()
