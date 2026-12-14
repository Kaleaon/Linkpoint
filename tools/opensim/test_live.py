import hashlib
import importlib.util
import os
import stat
import tarfile
import tempfile
import unittest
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
                    "--speed-limit", "102400",
                    "--speed-time", "60",
                    "-m", "600",
                    "--retry", "2",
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
