#!/usr/bin/env python3
"""Unit tests for tools/opensim/live.py and tools/opensim/report_junit.py."""
import hashlib
import io
import os
import sys
import tarfile
import tempfile
import unittest
import zipfile
from unittest import mock

sys.path.insert(0, os.path.dirname(__file__))
import live
import report_junit


class LiveHarnessTest(unittest.TestCase):
    def test_download_verifies_cached_file_and_deletes_corrupted_cache(self):
        with tempfile.TemporaryDirectory() as tmp:
            dest = os.path.join(tmp, "archive.zip")
            good_bytes = b"valid-opensim-archive"
            good_sha = hashlib.sha256(good_bytes).hexdigest()
            with open(dest, "wb") as f:
                f.write(good_bytes)

            self.assertEqual(live.download("https://example.invalid/a.zip", dest, expected_sha256=good_sha), dest)

            # Corrupt the cached file and verify download() deletes it, retries once, and fails closed if tampered.
            with open(dest, "wb") as f:
                f.write(b"corrupted-payload")

            def fake_curl(cmd):
                out_path = cmd[cmd.index("-o") + 1]
                with open(out_path, "wb") as f:
                    f.write(b"still-corrupted-payload")
                return 0

            with mock.patch.object(live.shutil, "which", return_value="/usr/bin/curl"), \
                 mock.patch.object(live.subprocess, "call", side_effect=fake_curl):
                with self.assertRaises(SystemExit) as ctx:
                    live.download("https://example.invalid/a.zip", dest, expected_sha256=good_sha)
            self.assertIn("SHA-256 mismatch", str(ctx.exception))
            self.assertFalse(os.path.exists(dest))

    def test_replace_ini_fails_fast_when_pattern_missing(self):
        with self.assertRaises(RuntimeError) as ctx:
            live._replace_ini("PublicPort = \"8000\"", r'PublicPort = "9000"', 'PublicPort = "9002"', "PublicPort")
        self.assertIn("PublicPort", str(ctx.exception))

    def test_configure_applies_ports_and_passes_subn_checks(self):
        with tempfile.TemporaryDirectory() as tmp:
            cache = os.path.join(tmp, "cache")
            work = os.path.join(tmp, "work")
            os.makedirs(cache)
            os.makedirs(work)
            archive = os.path.join(cache, f"opensim-{live.VERSION}.zip")
            with zipfile.ZipFile(archive, "w") as z:
                z.writestr(
                    "bin/OpenSim.ini.example",
                    '    Include-Architecture = "config-include/Standalone.ini"\n'
                    '    PublicPort = "9000"\n'
                    '    ; http_listener_port = 9000\n'
                    '  ;; ProfileServiceURL = ${Const|BaseURL}:${Const|PublicPort}\n',
                )
                z.writestr(
                    "bin/config-include/StandaloneCommon.ini.example",
                    '    Region_Welcome_Area = "DefaultRegion, DefaultHGRegion"\n'
                    '[UserProfilesService]\n'
                    '    ;; comment\n'
                    '    Enabled = false\n',
                )
            archive_sha = live.sha256_file(archive)

            with mock.patch.object(live, "DIST_SHA256", archive_sha):
                sim = live.OpenSim(work=work, cache=cache, login_port=9099, udp_port=9200, neighbour_udp=9201)
                sim.configure()

            with open(os.path.join(sim.bin, "OpenSim.ini"), encoding="utf-8") as f:
                ini = f.read()
            self.assertIn('PublicPort = "9099"', ini)
            self.assertIn("http_listener_port = 9099", ini)
            self.assertIn('ProfileServiceURL = "http://127.0.0.1:9099"', ini)

            with open(os.path.join(sim.bin, "config-include", "StandaloneCommon.ini"), encoding="utf-8") as f:
                common = f.read()
            self.assertIn('Region_Test_Isle = "DefaultRegion, DefaultHGRegion, FallbackRegion"', common)
            self.assertIn("Enabled = true", common)

            with open(os.path.join(sim.bin, "Regions", "Regions.ini"), encoding="utf-8") as f:
                regions = f.read()
            self.assertIn("InternalPort = 9200", regions)
            self.assertIn("InternalPort = 9201", regions)

    def test_stop_closes_log_file_handle(self):
        with tempfile.TemporaryDirectory() as tmp:
            sim = live.OpenSim(work=tmp, cache=tmp)
            sim._log_fp = open(sim.logfile, "w", encoding="utf-8")
            fp = sim._log_fp
            sim.stop()
            self.assertTrue(fp.closed)
            self.assertIsNone(sim._log_fp)

    def test_resolve_test_selection_and_probe_quarantine(self):
        tests, probe = live.resolve_test_selection(None, include_probes=False)
        self.assertEqual(tests, live.STABLE_LIVE_TESTS)
        self.assertFalse(probe)
        self.assertNotIn("app.linkpoint.core.MaterialIdsOpenSimLiveTest", tests)

        tests, probe = live.resolve_test_selection(None, include_probes=True)
        self.assertEqual(tests, live.STABLE_LIVE_TESTS + live.PROBE_LIVE_TESTS)
        self.assertTrue(probe)

        tests, probe = live.resolve_test_selection(["*MaterialIdsOpenSimLiveTest*"], include_probes=False)
        self.assertEqual(tests, ["*MaterialIdsOpenSimLiveTest*"])
        self.assertTrue(probe)

    def test_cli_port_overrides_and_validation(self):
        args = live.build_arg_parser().parse_args([
            "--login-port", "9050",
            "--udp-port", "9150",
            "--neighbour-udp-port", "9151",
            "--include-probes",
        ])
        self.assertEqual(args.login_port, 9050)
        self.assertEqual(args.udp_port, 9150)
        self.assertEqual(args.neighbour_udp_port, 9151)
        self.assertTrue(args.include_probes)

        with self.assertRaises(SystemExit):
            live.validate_ports(9002, 9100, 9100)

    def test_gradle_passes_no_daemon_and_jvm_only(self):
        with mock.patch.object(live.subprocess, "call", return_value=0) as mock_call:
            rc = live.gradle(":core:liveTest", "--rerun", env={"OPENSIM_LOGIN_URL": "http://127.0.0.1:9002/"})

        self.assertEqual(rc, 0)
        mock_call.assert_called_once()
        cmd = mock_call.call_args[0][0]
        kwargs = mock_call.call_args[1]
        self.assertEqual(cmd[0], os.path.join(live.ROOT, "gradlew"))
        self.assertIn("--no-daemon", cmd)
        self.assertIn("-Plinkpoint.jvmOnly=true", cmd)
        self.assertEqual(cmd[-2:], [":core:liveTest", "--rerun"])
        self.assertEqual(kwargs["cwd"], live.ROOT)
        self.assertEqual(kwargs["env"]["OPENSIM_LOGIN_URL"], "http://127.0.0.1:9002/")

    @staticmethod
    def _build_sample_oar_bytes(asset_names):
        buf = io.BytesIO()
        with tarfile.open(fileobj=buf, mode="w:gz") as t:
            for name in asset_names:
                info = tarfile.TarInfo(name=name)
                data = b"asset-payload"
                info.size = len(data)
                t.addfile(info, io.BytesIO(data))
        return buf.getvalue()

    def test_prepare_big_oar_downloads_verifies_and_indexes_without_booting_opensim(self):
        oar_bytes = self._build_sample_oar_bytes([
            "assets/bbbbbbbb-2222-3333-4444-555555555555_mesh.llmesh",
            "assets/aaaaaaaa-1111-2222-3333-444444444444_texture.jp2",
            "objects/ignore_me.xml",
        ])
        oar_sha = hashlib.sha256(oar_bytes).hexdigest()

        with tempfile.TemporaryDirectory() as tmp:
            def fake_curl(cmd):
                out_path = cmd[cmd.index("-o") + 1]
                with open(out_path, "wb") as f:
                    f.write(oar_bytes)
                return 0

            with mock.patch.object(live, "CACHE", tmp), \
                 mock.patch.object(live, "BIG_OAR", "https://example.invalid/OAR-Furniture_Vault(1X1).tgz"), \
                 mock.patch.object(live, "BIG_OAR_SHA256", oar_sha), \
                 mock.patch.object(live.shutil, "which", return_value="/usr/bin/curl"), \
                 mock.patch.object(live.subprocess, "call", side_effect=fake_curl) as mock_curl, \
                 mock.patch.object(live, "OpenSim") as mock_opensim, \
                 mock.patch.object(live, "gradle") as mock_gradle:
                rc = live.main(["--prepare-big-oar"])

            self.assertEqual(rc, 0)
            mock_curl.assert_called_once()
            mock_opensim.assert_not_called()
            mock_gradle.assert_not_called()

            oar_path = os.path.join(tmp, live.BIG_OAR_FILENAME)
            ids_path = oar_path + ".ids"
            self.assertTrue(os.path.isfile(oar_path))
            self.assertTrue(os.path.isfile(ids_path))
            with open(ids_path, encoding="utf-8") as f:
                self.assertEqual(
                    f.read().splitlines(),
                    [
                        "aaaaaaaa-1111-2222-3333-444444444444",
                        "bbbbbbbb-2222-3333-4444-555555555555",
                    ],
                )

    def test_prepare_big_oar_reuses_warm_cache_and_ids_despite_older_ids_mtime(self):
        oar_bytes = self._build_sample_oar_bytes([
            "assets/11111111-2222-3333-4444-555555555555_texture.jp2",
        ])
        oar_sha = hashlib.sha256(oar_bytes).hexdigest()

        with tempfile.TemporaryDirectory() as tmp:
            oar_path = os.path.join(tmp, live.BIG_OAR_FILENAME)
            ids_path = oar_path + ".ids"
            with open(oar_path, "wb") as f:
                f.write(oar_bytes)
            with open(ids_path, "w", encoding="utf-8") as f:
                f.write("11111111-2222-3333-4444-555555555555")
            oar_mtime = os.path.getmtime(oar_path)
            os.utime(ids_path, (oar_mtime - 120, oar_mtime - 120))

            with mock.patch.object(live, "CACHE", tmp), \
                 mock.patch.object(live, "BIG_OAR", "https://example.invalid/OAR-Furniture_Vault(1X1).tgz"), \
                 mock.patch.object(live, "BIG_OAR_SHA256", oar_sha), \
                 mock.patch.object(live.subprocess, "call") as mock_curl, \
                 mock.patch.object(live.tarfile, "open") as mock_tar_open:
                rc = live.main(["--prepare-big-oar"])

            self.assertEqual(rc, 0)
            mock_curl.assert_not_called()
            mock_tar_open.assert_not_called()
            with open(ids_path, encoding="utf-8") as f:
                self.assertEqual(f.read().strip(), "11111111-2222-3333-4444-555555555555")

    def test_oar_asset_ids_verified_vs_unverified_and_empty_sidecar(self):
        oar_bytes = self._build_sample_oar_bytes([
            "assets/99999999-2222-3333-4444-555555555555_texture.jp2",
        ])

        with tempfile.TemporaryDirectory() as tmp:
            oar_path = os.path.join(tmp, "sample.tgz")
            ids_path = oar_path + ".ids"
            with open(oar_path, "wb") as f:
                f.write(oar_bytes)
            with open(ids_path, "w", encoding="utf-8") as f:
                f.write("cached-id")
            oar_mtime = os.path.getmtime(oar_path)
            os.utime(ids_path, (oar_mtime - 60, oar_mtime - 60))

            # Verified archive trusts existing non-empty sidecar even with older mtime.
            with mock.patch.object(live.tarfile, "open") as mock_tar_open:
                self.assertEqual(live.oar_asset_ids(oar_path, verified=True), ids_path)
            mock_tar_open.assert_not_called()
            with open(ids_path, encoding="utf-8") as f:
                self.assertEqual(f.read().strip(), "cached-id")

            # Empty sidecar is regenerated even when verified=True.
            with open(ids_path, "w", encoding="utf-8") as f:
                f.write("")
            self.assertEqual(live.oar_asset_ids(oar_path, verified=True), ids_path)
            with open(ids_path, encoding="utf-8") as f:
                self.assertEqual(f.read().strip(), "99999999-2222-3333-4444-555555555555")

            # Unverified archive still regenerates when .ids mtime is older than the archive.
            with open(ids_path, "w", encoding="utf-8") as f:
                f.write("stale-id")
            os.utime(ids_path, (oar_mtime - 60, oar_mtime - 60))
            self.assertEqual(live.oar_asset_ids(oar_path, verified=False), ids_path)
            with open(ids_path, encoding="utf-8") as f:
                self.assertEqual(f.read().strip(), "99999999-2222-3333-4444-555555555555")

    def test_prepare_big_oar_regenerates_ids_after_corrupted_cache_redownload(self):
        oar_bytes = self._build_sample_oar_bytes([
            "assets/cccccccc-2222-3333-4444-555555555555_sculpt.jp2",
        ])
        oar_sha = hashlib.sha256(oar_bytes).hexdigest()

        with tempfile.TemporaryDirectory() as tmp:
            oar_path = os.path.join(tmp, live.BIG_OAR_FILENAME)
            ids_path = oar_path + ".ids"
            with open(oar_path, "wb") as f:
                f.write(b"corrupted-oar-bytes")
            with open(ids_path, "w", encoding="utf-8") as f:
                f.write("stale-corrupted-id")

            def fake_curl(cmd):
                out_path = cmd[cmd.index("-o") + 1]
                with open(out_path, "wb") as f:
                    f.write(oar_bytes)
                return 0

            with mock.patch.object(live, "CACHE", tmp), \
                 mock.patch.object(live, "BIG_OAR", "https://example.invalid/OAR-Furniture_Vault(1X1).tgz"), \
                 mock.patch.object(live, "BIG_OAR_SHA256", oar_sha), \
                 mock.patch.object(live.shutil, "which", return_value="/usr/bin/curl"), \
                 mock.patch.object(live.subprocess, "call", side_effect=fake_curl) as mock_curl:
                rc = live.main(["--prepare-big-oar"])

            self.assertEqual(rc, 0)
            mock_curl.assert_called_once()
            with open(ids_path, encoding="utf-8") as f:
                self.assertEqual(f.read().strip(), "cccccccc-2222-3333-4444-555555555555")

    def test_prefetch_big_oar_flag_runs_prefetch_without_starting_opensim_or_gradle(self):
        default_args = live.build_arg_parser().parse_args([])
        self.assertFalse(default_args.prefetch_big_oar)

        prefetch_args = live.build_arg_parser().parse_args(["--prefetch-big-oar"])
        self.assertTrue(prefetch_args.prefetch_big_oar)

        with mock.patch.object(live, "prefetch_big_oar", return_value=("/tmp/oar.tgz", "/tmp/oar.tgz.ids")) as mock_prefetch, \
             mock.patch.object(live, "need") as mock_need, \
             mock.patch.object(live, "gradle") as mock_gradle, \
             mock.patch.object(live, "OpenSim") as mock_opensim:
            live.main(["--prefetch-big-oar"])

        mock_prefetch.assert_called_once_with(cache=live.CACHE)
        mock_need.assert_not_called()
        mock_gradle.assert_not_called()
        mock_opensim.assert_not_called()


class ReportJunitTest(unittest.TestCase):
    def test_defaults_results_dir_to_live_test_reports(self):
        with mock.patch.object(report_junit._shared, "main", return_value=0) as mock_shared_main:
            rc = report_junit.main([])

        self.assertEqual(rc, 0)
        shared_argv = mock_shared_main.call_args[0][0]
        idx = shared_argv.index("--results-dir")
        self.assertEqual(shared_argv[idx + 1], "core/build/test-results/liveTest")
        lat_idx = shared_argv.index("--latency-dir")
        self.assertEqual(shared_argv[lat_idx + 1], "core/build/reports/live-latency")

    def test_renders_latency_metrics_table_alongside_junit_counts(self):
        with tempfile.TemporaryDirectory() as tmp:
            results = os.path.join(tmp, "results")
            latency = os.path.join(tmp, "live-latency")
            os.makedirs(results)
            os.makedirs(latency)
            with open(os.path.join(results, "TEST-live.xml"), "w", encoding="utf-8") as f:
                f.write(
                    '<?xml version="1.0" encoding="UTF-8"?>\n'
                    '<testsuite name="app.linkpoint.core.OpenSimLiveTest" tests="1" skipped="0" failures="0" errors="0">\n'
                    '  <testcase name="logsInAndStreamsTheRegion" classname="app.linkpoint.core.OpenSimLiveTest"/>\n'
                    '</testsuite>\n'
                )
            with open(os.path.join(latency, "OpenSimLiveTest-logsInAndStreamsTheRegion.json"), "w", encoding="utf-8") as f:
                f.write(
                    '{\n'
                    '  "suite": "OpenSimLiveTest",\n'
                    '  "testName": "logsInAndStreamsTheRegion",\n'
                    '  "status": "PASS",\n'
                    '  "totalElapsedMs": 2345,\n'
                    '  "lastPingRttMs": 22,\n'
                    '  "packetLossRatio": 0.0,\n'
                    '  "operations": [{"name": "login", "elapsedMs": 410}]\n'
                    '}\n'
                )
            summary_path = os.path.join(tmp, "summary.md")
            rc = report_junit.main([
                "--results-dir", results,
                "--latency-dir", latency,
                "--step-outcome", "success",
                "--summary-file", summary_path,
            ])
            self.assertEqual(rc, 0)
            with open(summary_path, encoding="utf-8") as f:
                summary = f.read()
            self.assertIn("| 1 | 1 | 0 | 0 | 0 |", summary)
            self.assertIn("### Protocol Latency & Packet-Loss Baselines", summary)
            self.assertIn("`OpenSimLiveTest.logsInAndStreamsTheRegion`", summary)
            self.assertIn("| 22 | 0.00% | — | `PASS` |", summary)

    def test_parses_failures_emits_annotations_and_writes_summary_with_log_tail(self):
        with tempfile.TemporaryDirectory() as tmp:
            results = os.path.join(tmp, "results")
            os.makedirs(results)
            xml_path = os.path.join(results, "TEST-app.linkpoint.core.OpenSimLiveTest.xml")
            with open(xml_path, "w", encoding="utf-8") as f:
                f.write(
                    '<?xml version="1.0" encoding="UTF-8"?>\n'
                    '<testsuite name="app.linkpoint.core.OpenSimLiveTest" tests="3" skipped="1" failures="1" errors="0">\n'
                    '  <testcase name="logsInAndStreamsTheRegion" classname="app.linkpoint.core.OpenSimLiveTest"/>\n'
                    '  <testcase name="streamsAndDecodesRegionContent" classname="app.linkpoint.core.OpenSimLiveTest">\n'
                    '    <failure message="geometry failures: [42: bad mesh]" type="java.lang.AssertionError">'
                    'java.lang.AssertionError: geometry failures: [42: bad mesh]\n\tat OpenSimLiveTest.kt:91</failure>\n'
                    '  </testcase>\n'
                    '  <testcase name="realWorldContentSummary" classname="app.linkpoint.core.OpenSimLiveTest">\n'
                    '    <skipped/>\n'
                    '  </testcase>\n'
                    '</testsuite>\n'
                )

            log_path = os.path.join(tmp, "opensim.log")
            with open(log_path, "w", encoding="utf-8") as f:
                f.write("line 1\nRegion (Test Isle) # ready\nERROR: sample simulator error\n")

            summary_path = os.path.join(tmp, "summary.md")
            stdout_buf = io.StringIO()
            with mock.patch.object(sys, "stdout", stdout_buf):
                rc = report_junit.main([
                    "--results-dir", results,
                    "--opensim-log", log_path,
                    "--step-outcome", "failure",
                    "--summary-file", summary_path,
                ])
            self.assertEqual(rc, 0)

            annotations = stdout_buf.getvalue()
            self.assertIn(
                "::error title=app.linkpoint.core.OpenSimLiveTest.streamsAndDecodesRegionContent::"
                "geometry failures: [42: bad mesh]",
                annotations,
            )

            with open(summary_path, encoding="utf-8") as f:
                summary = f.read()
            self.assertIn("app.linkpoint.core.OpenSimLiveTest.streamsAndDecodesRegionContent", summary)
            self.assertIn("geometry failures: [42: bad mesh]", summary)
            self.assertIn("OpenSim Console Log (tail)", summary)
            self.assertIn("ERROR: sample simulator error", summary)


class WorkloadProfileHarnessTest(unittest.TestCase):
    def test_resolve_profile_spec_for_all_canonical_profiles(self):
        self.assertEqual(
            live.CANONICAL_WORKLOAD_PROFILES,
            ("sparse-baseline", "dense-pbr", "crowded-avatars", "teleport-churn"),
        )
        sparse = live.resolve_profile_spec("sparse-baseline", udp_port=9100, neighbour_udp=9101)
        self.assertEqual(len(sparse["regions"]), 1)
        self.assertEqual(len(sparse["accounts"]), 2)

        dense = live.resolve_profile_spec("dense-pbr", udp_port=9100, neighbour_udp=9101)
        self.assertEqual(len(dense["regions"]), 1)
        self.assertEqual(len(dense["accounts"]), 2)

        crowded = live.resolve_profile_spec("crowded-avatars", udp_port=9100, neighbour_udp=9101)
        self.assertEqual(len(crowded["regions"]), 1)
        self.assertGreater(len(crowded["accounts"]), 4)
        self.assertEqual(len(crowded["accounts"]), 6)

        churn = live.resolve_profile_spec("teleport-churn", udp_port=9100, neighbour_udp=9101)
        self.assertEqual(len(churn["regions"]), 3)
        self.assertEqual([r["location"] for r in churn["regions"]], ["1000,1000", "1001,1000", "1002,1000"])
        self.assertEqual([r["udp_port"] for r in churn["regions"]], [9100, 9101, 9102])
        self.assertEqual([r["region_index"] for r in churn["regions"]], [0, 1, 2])

    def test_configure_writes_all_regions_for_teleport_churn_profile(self):
        with tempfile.TemporaryDirectory() as tmp:
            cache = os.path.join(tmp, "cache")
            work = os.path.join(tmp, "work")
            os.makedirs(cache)
            os.makedirs(work)
            archive = os.path.join(cache, f"opensim-{live.VERSION}.zip")
            with zipfile.ZipFile(archive, "w") as z:
                z.writestr(
                    "bin/OpenSim.ini.example",
                    '    Include-Architecture = "config-include/Standalone.ini"\n'
                    '    PublicPort = "9000"\n'
                    '    ; http_listener_port = 9000\n'
                    '  ;; ProfileServiceURL = ${Const|BaseURL}:${Const|PublicPort}\n',
                )
                z.writestr(
                    "bin/config-include/StandaloneCommon.ini.example",
                    '    Region_Welcome_Area = "DefaultRegion, DefaultHGRegion"\n'
                    '[UserProfilesService]\n'
                    '    Enabled = false\n',
                )
            archive_sha = live.sha256_file(archive)
            spec = live.resolve_profile_spec("teleport-churn", udp_port=9300, neighbour_udp=9301)

            with mock.patch.object(live, "DIST_SHA256", archive_sha):
                sim = live.OpenSim(
                    work=work,
                    cache=cache,
                    login_port=9099,
                    udp_port=9300,
                    neighbour_udp=9301,
                    regions=spec["regions"],
                    accounts=spec["accounts"],
                )
                sim.configure()

            with open(os.path.join(sim.bin, "Regions", "Regions.ini"), encoding="utf-8") as f:
                regions_ini = f.read()
            self.assertIn("[Test Isle]", regions_ini)
            self.assertIn("[Neighbour Isle]", regions_ini)
            self.assertIn("[Churn Isle]", regions_ini)
            self.assertIn("InternalPort = 9300", regions_ini)
            self.assertIn("InternalPort = 9301", regions_ini)
            self.assertIn("InternalPort = 9302", regions_ini)

    def test_cli_parses_profile_all_profiles_seed_and_report_dir(self):
        args = live.build_arg_parser().parse_args([
            "--profile", "crowded-avatars",
            "--seed", "4242",
            "--report-dir", "/tmp/workload-reports",
        ])
        self.assertEqual(args.profile, "crowded-avatars")
        self.assertFalse(args.all_profiles)
        self.assertEqual(args.seed, 4242)
        self.assertEqual(args.report_dir, "/tmp/workload-reports")

        args_all = live.build_arg_parser().parse_args(["--all-profiles"])
        self.assertIsNone(args_all.profile)
        self.assertTrue(args_all.all_profiles)

    def test_run_workload_profile_builds_per_region_oars_and_invokes_benchmark_test(self):
        with tempfile.TemporaryDirectory() as tmp:
            report_dir = os.path.join(tmp, "reports")
            args = live.build_arg_parser().parse_args([
                "--profile", "teleport-churn",
                "--seed", "2026",
                "--report-dir", report_dir,
            ])
            gradle_calls = []

            def fake_gradle(*gargs, env=None):
                gradle_calls.append((gargs, env))
                if env and "OPENSIM_WORKLOAD_REPORT" in env:
                    with open(env["OPENSIM_WORKLOAD_REPORT"], "w", encoding="utf-8") as fh:
                        fh.write('{"profile":"teleport-churn","totalAsset404Count":0}\n')
                return 0

            fake_sim = mock.MagicMock()
            fake_sim.logfile = os.path.join(tmp, "opensim.log")
            with mock.patch.object(live, "WORK", os.path.join(tmp, "work")), \
                 mock.patch.object(live, "gradle", side_effect=fake_gradle), \
                 mock.patch.object(live, "OpenSim", return_value=fake_sim) as mock_sim_cls:
                rc, report_path, report_data = live.run_workload_profile("teleport-churn", args)

            self.assertEqual(rc, 0)
            self.assertEqual(report_data["profile"], "teleport-churn")
            self.assertTrue(os.path.isfile(report_path))
            # 3 OAR builds (one per region) + 1 liveTest benchmark run
            self.assertEqual(len(gradle_calls), 4)
            for idx in range(3):
                self.assertIn(f"--region-index {idx}", gradle_calls[idx][0][-1])
            test_args, test_env = gradle_calls[3]
            self.assertIn(live.WORKLOAD_BENCHMARK_TEST, test_args)
            self.assertEqual(test_env["OPENSIM_WORKLOAD_PROFILE"], "teleport-churn")
            self.assertEqual(test_env["OPENSIM_REGIONS"], "Test Isle,Neighbour Isle,Churn Isle")
            self.assertEqual(fake_sim.load_oar.call_count, 3)
            fake_sim.stop.assert_called_once()
            self.assertEqual(len(mock_sim_cls.call_args.kwargs["regions"]), 3)
            self.assertEqual(test_env["OPENSIM_BUDGET_MODE"], "strict")

    def test_strict_budgets_flag_and_env_passthrough(self):
        # Default exports OPENSIM_BUDGET_MODE=strict so regressions fail closed.
        default_env = live.apply_budget_env({}, strict_budgets=False, source_env={})
        self.assertEqual(default_env, {"OPENSIM_BUDGET_MODE": "strict"})

        # Explicit --strict-budgets sets OPENSIM_BUDGET_MODE=strict and OPENSIM_STRICT_BUDGETS=1.
        strict_env = live.apply_budget_env({}, strict_budgets=True, source_env={})
        self.assertEqual(strict_env["OPENSIM_BUDGET_MODE"], "strict")
        self.assertEqual(strict_env["OPENSIM_STRICT_BUDGETS"], "1")

        # Environment pass-through preserves explicit warn override without --strict-budgets.
        warn_env = live.apply_budget_env(
            {},
            strict_budgets=False,
            source_env={"OPENSIM_BUDGET_MODE": "warn"},
        )
        self.assertEqual(warn_env, {"OPENSIM_BUDGET_MODE": "warn"})

        # Environment pass-through preserves OPENSIM_BUDGET_MODE without --strict-budgets.
        passed_env = live.apply_budget_env(
            {},
            strict_budgets=False,
            source_env={"OPENSIM_BUDGET_MODE": "strict", "OPENSIM_LATENCY_BUDGET_MODE": "strict"},
        )
        self.assertEqual(passed_env["OPENSIM_BUDGET_MODE"], "strict")
        self.assertEqual(passed_env["OPENSIM_LATENCY_BUDGET_MODE"], "strict")

        with tempfile.TemporaryDirectory() as tmp:
            report_dir = os.path.join(tmp, "reports")
            args = live.build_arg_parser().parse_args([
                "--profile", "sparse-baseline",
                "--report-dir", report_dir,
                "--strict-budgets",
            ])
            self.assertTrue(args.strict_budgets)
            gradle_calls = []

            def fake_gradle(*gargs, env=None):
                gradle_calls.append((gargs, env))
                if env and "OPENSIM_WORKLOAD_REPORT" in env:
                    with open(env["OPENSIM_WORKLOAD_REPORT"], "w", encoding="utf-8") as fh:
                        fh.write('{"profile":"sparse-baseline","totalAsset404Count":0}\n')
                return 0

            fake_sim = mock.MagicMock()
            fake_sim.logfile = os.path.join(tmp, "opensim.log")
            with mock.patch.object(live, "WORK", os.path.join(tmp, "work")), \
                 mock.patch.object(live, "gradle", side_effect=fake_gradle), \
                 mock.patch.object(live, "OpenSim", return_value=fake_sim):
                rc, _, _ = live.run_workload_profile("sparse-baseline", args)
            self.assertEqual(rc, 0)
            _, test_env = gradle_calls[-1]
            self.assertEqual(test_env["OPENSIM_BUDGET_MODE"], "strict")
            self.assertEqual(test_env["OPENSIM_STRICT_BUDGETS"], "1")

    def test_report_junit_renders_unsupported_operation_status(self):
        md = report_junit.render_markdown(
            totals={"files": 1, "tests": 1, "passed": 1, "failures": 0, "errors": 0, "skipped": 0},
            failures=[],
            step_outcome="success",
            log_tail=None,
            latency_reports=[
                {
                    "suite": "OpenSimLiveSessionTest",
                    "testName": "ais3OutfitOperationsMeasureLatencyOrMarkUnsupported",
                    "status": "PASS",
                    "enforcementMode": "strict",
                    "totalElapsedMs": 420,
                    "lastPingRttMs": 12,
                    "packetLossRatio": 0.0,
                    "operations": [
                        {"name": "capabilities", "elapsedMs": 15},
                        {"name": "get_texture", "elapsedMs": 120, "p50Ms": 40, "p95Ms": 95},
                        {"name": "ais3_cof", "elapsedMs": 0, "status": "UNSUPPORTED"},
                    ],
                    "assets": None,
                    "budgetViolations": [],
                }
            ],
        )
        self.assertIn("capabilities=15, get_texture=120 (p50=40, p95=95), ais3_cof=UNSUPPORTED", md)


if __name__ == "__main__":
    unittest.main()
