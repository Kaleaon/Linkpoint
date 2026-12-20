#!/usr/bin/env python3
"""Unit tests for tools/ci/report_junit.py."""
import io
import os
import sys
import tempfile
import unittest
from unittest import mock

sys.path.insert(0, os.path.dirname(__file__))
import report_junit


class SharedReportJunitTest(unittest.TestCase):
    def test_multi_suite_parsing_across_directories_and_globs(self):
        with tempfile.TemporaryDirectory() as tmp:
            core_dir = os.path.join(tmp, "core")
            mockgrid_dir = os.path.join(tmp, "mockgrid")
            os.makedirs(core_dir)
            os.makedirs(mockgrid_dir)

            with open(os.path.join(core_dir, "TEST-core.xml"), "w", encoding="utf-8") as f:
                f.write(
                    '<?xml version="1.0" encoding="UTF-8"?>\n'
                    '<testsuites>\n'
                    '  <testsuite name="app.linkpoint.core.SuiteA" tests="2" skipped="0" failures="1" errors="0">\n'
                    '    <testcase name="passes" classname="app.linkpoint.core.SuiteA"/>\n'
                    '    <testcase name="fails" classname="app.linkpoint.core.SuiteA">\n'
                    '      <failure message="expected 1 but was 2">AssertionError: expected 1 but was 2\n'
                    '        at SuiteA.kt:12</failure>\n'
                    '    </testcase>\n'
                    '  </testsuite>\n'
                    '  <testsuite name="app.linkpoint.core.SuiteB" tests="1" skipped="1" failures="0" errors="0">\n'
                    '    <testcase name="ignored" classname="app.linkpoint.core.SuiteB">\n'
                    '      <skipped/>\n'
                    '    </testcase>\n'
                    '  </testsuite>\n'
                    '</testsuites>\n'
                )

            with open(os.path.join(mockgrid_dir, "TEST-mockgrid.xml"), "w", encoding="utf-8") as f:
                f.write(
                    '<?xml version="1.0" encoding="UTF-8"?>\n'
                    '<testsuite name="app.linkpoint.mockgrid.GridTest" tests="2" skipped="0" failures="0" errors="1">\n'
                    '  <testcase name="boots" classname="app.linkpoint.mockgrid.GridTest"/>\n'
                    '  <testcase name="crashes" classname="app.linkpoint.mockgrid.GridTest">\n'
                    '    <error type="java.lang.IllegalStateException">java.lang.IllegalStateException: boom\n'
                    '      at GridTest.kt:44</error>\n'
                    '  </testcase>\n'
                    '</testsuite>\n'
                )

            # Pass both a directory and a glob pattern, plus a duplicate entry to verify deduplication.
            glob_pattern = os.path.join(mockgrid_dir, "TEST-*.xml")
            totals, failures = report_junit.parse_junit_reports([core_dir, glob_pattern, mockgrid_dir])

            self.assertEqual(totals["files"], 2)
            self.assertEqual(totals["tests"], 5)
            self.assertEqual(totals["passed"], 2)
            self.assertEqual(totals["failures"], 1)
            self.assertEqual(totals["errors"], 1)
            self.assertEqual(totals["skipped"], 1)
            self.assertEqual(len(failures), 2)
            self.assertEqual(failures[0]["classname"], "app.linkpoint.core.SuiteA")
            self.assertEqual(failures[0]["kind"], "failure")
            self.assertEqual(failures[0]["message"], "expected 1 but was 2")
            self.assertEqual(failures[1]["classname"], "app.linkpoint.mockgrid.GridTest")
            self.assertEqual(failures[1]["kind"], "error")
            self.assertEqual(failures[1]["message"], "java.lang.IllegalStateException: boom")

    def test_slowest_tests_ranked_deterministically_and_invalid_times_ignored(self):
        with tempfile.TemporaryDirectory() as tmp:
            with open(os.path.join(tmp, "TEST-timed.xml"), "w", encoding="utf-8") as f:
                f.write(
                    '<?xml version="1.0" encoding="UTF-8"?>\n'
                    '<testsuite name="TimedSuite" tests="8" failures="1" errors="1" skipped="1">\n'
                    '  <testcase name="idleTimeout" classname="pkg.GestureSuite" time="60.125">\n'
                    '    <failure message="AppNotIdle">AppNotIdleException</failure>\n'
                    '  </testcase>\n'
                    '  <testcase name="tieB" classname="pkg.BSuite" time="2.5"/>\n'
                    '  <testcase name="tieA" classname="pkg.ASuite" time="2.5"/>\n'
                    '  <testcase name="skippedSlow" classname="pkg.ASuite" time="1.25">'
                    '<skipped/></testcase>\n'
                    '  <testcase name="errored" classname="pkg.ASuite" time="0.5">'
                    '<error message="boom">boom</error></testcase>\n'
                    '  <testcase name="noTime" classname="pkg.ASuite"/>\n'
                    '  <testcase name="badTimes" classname="pkg.ASuite" time="NaN"/>\n'
                    '  <testcase name="negative" classname="pkg.ASuite" time="-3"/>\n'
                    '</testsuite>\n'
                )

            totals, failures = report_junit.parse_junit_reports([tmp])
            # Counts are exactly as before durations were reported.
            self.assertEqual(totals["tests"], 8)
            self.assertEqual(totals["passed"], 5)
            self.assertEqual(totals["failures"], 1)
            self.assertEqual(totals["errors"], 1)
            self.assertEqual(totals["skipped"], 1)
            self.assertEqual(len(failures), 2)
            # Only finite, non-negative times count; NaN/negative/missing do not.
            self.assertEqual(totals["timed_tests"], 5)
            self.assertAlmostEqual(totals["total_time_seconds"], 66.875)
            self.assertEqual(
                [(item["classname"], item["name"], item["outcome"]) for item in totals["slowest"]],
                [
                    ("pkg.GestureSuite", "idleTimeout", "failure"),
                    ("pkg.ASuite", "tieA", "passed"),
                    ("pkg.BSuite", "tieB", "passed"),
                    ("pkg.ASuite", "skippedSlow", "skipped"),
                    ("pkg.ASuite", "errored", "error"),
                ],
            )

            limited, _ = report_junit.parse_junit_reports([tmp], slowest_limit=2)
            self.assertEqual([item["name"] for item in limited["slowest"]], ["idleTimeout", "tieA"])
            disabled, _ = report_junit.parse_junit_reports([tmp], slowest_limit=0)
            self.assertEqual(disabled["slowest"], [])

    def test_slowest_section_rendered_and_omitted_without_timings(self):
        with tempfile.TemporaryDirectory() as tmp:
            with open(os.path.join(tmp, "TEST-timed.xml"), "w", encoding="utf-8") as f:
                f.write(
                    '<?xml version="1.0" encoding="UTF-8"?>\n'
                    '<testsuite name="TimedSuite" tests="2" failures="0" errors="0" skipped="0">\n'
                    '  <testcase name="idleTimeout" classname="pkg.GestureSuite" time="60.0"/>\n'
                    '  <testcase name="fast" classname="pkg.GestureSuite" time="20.0"/>\n'
                    '</testsuite>\n'
                )
            summary_path = os.path.join(tmp, "summary.md")
            rc = report_junit.main([
                "--title", "Timed Suite",
                "--results-dir", tmp,
                "--step-outcome", "success",
                "--summary-file", summary_path,
            ])
            self.assertEqual(rc, 0)
            with open(summary_path, encoding="utf-8") as f:
                summary = f.read()
            self.assertIn("### Slowest Tests", summary)
            self.assertIn("Summed testcase time: 80.0 s across 2 timed tests", summary)
            self.assertIn("| 60.000 | 75.0% | `pkg.GestureSuite.idleTimeout` | passed |", summary)
            self.assertLess(summary.index("idleTimeout"), summary.index("pkg.GestureSuite.fast"))

            # --slowest-tests 0 disables the section without touching counts.
            summary_off = os.path.join(tmp, "summary-off.md")
            rc_off = report_junit.main([
                "--title", "Timed Suite",
                "--results-dir", tmp,
                "--slowest-tests", "0",
                "--step-outcome", "success",
                "--summary-file", summary_off,
            ])
            self.assertEqual(rc_off, 0)
            with open(summary_off, encoding="utf-8") as f:
                content_off = f.read()
            self.assertIn("| 2 | 2 | 0 | 0 | 0 |", content_off)
            self.assertNotIn("Slowest Tests", content_off)

    def test_missing_xml_files_returns_zero_and_writes_notice(self):
        with tempfile.TemporaryDirectory() as tmp:
            missing_dir = os.path.join(tmp, "does-not-exist")
            summary_path = os.path.join(tmp, "out", "summary.md")
            stdout_buf = io.StringIO()
            with mock.patch.object(sys, "stdout", stdout_buf):
                rc = report_junit.main([
                    "--title", "Core & MockGrid JVM Tests",
                    "--results-dir", missing_dir,
                    "--step-outcome", "skipped",
                    "--summary-file", summary_path,
                ])

            self.assertEqual(rc, 0)
            self.assertEqual(stdout_buf.getvalue(), "")
            with open(summary_path, encoding="utf-8") as f:
                summary = f.read()
            self.assertIn("## Core & MockGrid JVM Tests", summary)
            self.assertIn("**Step outcome:** `SKIPPED`", summary)
            self.assertIn("No JUnit XML reports were found in the test results directory.", summary)

    def test_xml_parse_error_returns_zero_and_continues_parsing(self):
        with tempfile.TemporaryDirectory() as tmp:
            with open(os.path.join(tmp, "TEST-01-broken.xml"), "w", encoding="utf-8") as f:
                f.write("<testsuite><testcase></testsuite>")
            with open(os.path.join(tmp, "TEST-02-valid.xml"), "w", encoding="utf-8") as f:
                f.write(
                    '<?xml version="1.0" encoding="UTF-8"?>\n'
                    '<testsuite name="ValidSuite" tests="1" failures="0" errors="0" skipped="0">\n'
                    '  <testcase name="ok" classname="ValidSuite"/>\n'
                    '</testsuite>\n'
                )

            summary_path = os.path.join(tmp, "summary.md")
            stdout_buf = io.StringIO()
            with mock.patch.object(sys, "stdout", stdout_buf):
                rc = report_junit.main([
                    "--title", "Android App Unit Tests",
                    "--results-dir", tmp,
                    "--step-outcome", "failure",
                    "--summary-file", summary_path,
                ])

            self.assertEqual(rc, 0)
            annotations = stdout_buf.getvalue()
            self.assertIn("::error title=TEST-01-broken.xml.<xml-parse-error>::Failed to parse JUnit XML:", annotations)

            with open(summary_path, encoding="utf-8") as f:
                summary = f.read()
            self.assertIn("| 1 | 0 | 0 | 1 | 0 |", summary)
            self.assertIn("`TEST-01-broken.xml.<xml-parse-error>`", summary)

    def test_annotation_escaping(self):
        self.assertEqual(
            report_junit.escape_annotation_property("Suite:A,B%1\r\nName"),
            "Suite%3AA%2CB%251%0D%0AName",
        )
        self.assertEqual(
            report_junit.escape_annotation_value("100% failed\r\nline 2: ok, done"),
            "100%25 failed%0D%0Aline 2: ok, done",
        )

        stdout_buf = io.StringIO()
        report_junit.emit_annotations(
            [{
                "classname": "pkg.Suite:1,2",
                "name": "test%case",
                "kind": "failure",
                "message": "50% mismatch\nline2",
                "detail": "",
            }],
            stream=stdout_buf,
        )
        self.assertEqual(
            stdout_buf.getvalue(),
            "::error title=pkg.Suite%3A1%2C2.test%25case::50%25 mismatch%0Aline2\n",
        )

    def test_summary_output_with_stack_trace_and_optional_log_section(self):
        with tempfile.TemporaryDirectory() as tmp:
            long_trace = "java.lang.AssertionError: boom\n" + ("x" * (report_junit.MAX_TRACE_CHARS + 50))
            with open(os.path.join(tmp, "TEST-app.xml"), "w", encoding="utf-8") as f:
                f.write(
                    '<?xml version="1.0" encoding="UTF-8"?>\n'
                    '<testsuite name="AppSuite" tests="2" failures="1" errors="0" skipped="0">\n'
                    '  <testcase name="passes" classname="AppSuite"/>\n'
                    '  <testcase name="failsLong" classname="AppSuite">\n'
                    f'    <failure message="boom">{long_trace}</failure>\n'
                    '  </testcase>\n'
                    '</testsuite>\n'
                )

            log_path = os.path.join(tmp, "runner.log")
            with open(log_path, "w", encoding="utf-8") as f:
                f.write("boot ok\nFATAL: tail line\n")

            summary_path = os.path.join(tmp, "summary.md")
            stdout_buf = io.StringIO()
            with mock.patch.object(sys, "stdout", stdout_buf):
                rc = report_junit.main([
                    "--title", "Custom Report Title",
                    "--results-dir", tmp,
                    "--step-outcome", "failure",
                    "--log-file", log_path,
                    "--log-title", "Runner Log (tail)",
                    "--summary-file", summary_path,
                ])

            self.assertEqual(rc, 0)
            with open(summary_path, encoding="utf-8") as f:
                summary = f.read()

            self.assertIn("## Custom Report Title", summary)
            self.assertIn("**Step outcome:** `FAILED (failure)`", summary)
            self.assertIn("| 2 | 1 | 1 | 0 | 0 |", summary)
            self.assertIn("<details><summary>Stack trace</summary>", summary)
            self.assertIn("...(truncated)...", summary)
            self.assertIn("### Runner Log (tail)", summary)
            self.assertIn("FATAL: tail line", summary)

    def test_log_on_failure_only_omits_log_on_success_and_notes_missing_log_on_failure(self):
        with tempfile.TemporaryDirectory() as tmp:
            with open(os.path.join(tmp, "TEST-ok.xml"), "w", encoding="utf-8") as f:
                f.write(
                    '<?xml version="1.0" encoding="UTF-8"?>\n'
                    '<testsuite name="OkSuite" tests="1" failures="0" errors="0" skipped="0">\n'
                    '  <testcase name="passes" classname="OkSuite"/>\n'
                    '</testsuite>\n'
                )

            missing_log = os.path.join(tmp, "missing.log")
            summary_ok = os.path.join(tmp, "summary-ok.md")
            rc_ok = report_junit.main([
                "--title", "Passing Suite",
                "--results-dir", tmp,
                "--step-outcome", "success",
                "--log-file", missing_log,
                "--log-title", "Service Log (tail)",
                "--log-on-failure-only",
                "--summary-file", summary_ok,
            ])
            self.assertEqual(rc_ok, 0)
            with open(summary_ok, encoding="utf-8") as f:
                content_ok = f.read()
            self.assertIn("**Step outcome:** `PASSED`", content_ok)
            self.assertNotIn("Service Log (tail)", content_ok)

            summary_fail = os.path.join(tmp, "summary-fail.md")
            rc_fail = report_junit.main([
                "--title", "Failing Suite",
                "--results-dir", tmp,
                "--step-outcome", "failure",
                "--log-file", missing_log,
                "--log-title", "Service Log (tail)",
                "--log-on-failure-only",
                "--summary-file", summary_fail,
            ])
            self.assertEqual(rc_fail, 0)
            with open(summary_fail, encoding="utf-8") as f:
                content_fail = f.read()
            self.assertIn("### Service Log (tail)", content_fail)
            self.assertIn("_`missing.log` was not found._", content_fail)

    def test_latency_json_reports_render_table_and_preserve_junit_counts(self):
        with tempfile.TemporaryDirectory() as tmp:
            results_dir = os.path.join(tmp, "results")
            latency_dir = os.path.join(tmp, "live-latency")
            os.makedirs(results_dir)
            os.makedirs(latency_dir)

            with open(os.path.join(results_dir, "TEST-live.xml"), "w", encoding="utf-8") as f:
                f.write(
                    '<?xml version="1.0" encoding="UTF-8"?>\n'
                    '<testsuite name="OpenSimLiveTest" tests="2" failures="0" errors="0" skipped="0">\n'
                    '  <testcase name="logsInAndStreamsTheRegion" classname="OpenSimLiveTest"/>\n'
                    '  <testcase name="streamsAndDecodesRegionContent" classname="OpenSimLiveTest"/>\n'
                    '</testsuite>\n'
                )

            with open(os.path.join(latency_dir, "OpenSimLiveTest-logsInAndStreamsTheRegion.json"), "w", encoding="utf-8") as f:
                f.write(
                    '{\n'
                    '  "suite": "OpenSimLiveTest",\n'
                    '  "testName": "logsInAndStreamsTheRegion",\n'
                    '  "status": "PASS",\n'
                    '  "enforcementMode": "warn",\n'
                    '  "totalElapsedMs": 4200,\n'
                    '  "lastPingRttMs": 38,\n'
                    '  "packetLossRatio": 0.0125,\n'
                    '  "operations": [\n'
                    '    {"name": "login", "elapsedMs": 620, "budgetMs": 15000, "withinBudget": true},\n'
                    '    {"name": "terrain_completion", "elapsedMs": 1100, "p95Ms": 1150, "budgetMs": 20000, "withinBudget": true}\n'
                    '  ],\n'
                    '  "assets": {"requested": 10, "decoded": 10, "failed": 0, "pending": 0, "completionRatio": 1.0},\n'
                    '  "budgetViolations": []\n'
                    '}\n'
                )

            with open(os.path.join(latency_dir, "OpenSimLiveSessionTest-warnCase.json"), "w", encoding="utf-8") as f:
                f.write(
                    '{\n'
                    '  "suite": "OpenSimLiveSessionTest",\n'
                    '  "testName": "warnCase",\n'
                    '  "status": "WARN",\n'
                    '  "enforcementMode": "warn",\n'
                    '  "totalElapsedMs": 1900,\n'
                    '  "lastPingRttMs": null,\n'
                    '  "packetLossRatio": 0.08,\n'
                    '  "operations": [{"name": "chat_echo", "elapsedMs": 310}],\n'
                    '  "budgetViolations": [\n'
                    '    {"metric": "circuit.packetLossRatio", "measured": "8.00%", "threshold": "<=5.00%", "message": "Circuit.packetLossRatio was 8.00% (budget <=5.00%)"}\n'
                    '  ]\n'
                    '}\n'
                )

            # Malformed JSON must be ignored gracefully without failing summary generation.
            with open(os.path.join(latency_dir, "corrupt.json"), "w", encoding="utf-8") as f:
                f.write("{not valid json")

            summary_path = os.path.join(tmp, "summary.md")
            rc = report_junit.main([
                "--title", "OpenSim Live Protocol Tests",
                "--results-dir", results_dir,
                "--latency-dir", latency_dir,
                "--step-outcome", "success",
                "--summary-file", summary_path,
            ])
            self.assertEqual(rc, 0)
            with open(summary_path, encoding="utf-8") as f:
                summary = f.read()

            self.assertIn("| 2 | 2 | 0 | 0 | 0 |", summary)
            self.assertIn("### Protocol Latency & Packet-Loss Baselines", summary)
            self.assertIn("`OpenSimLiveTest.logsInAndStreamsTheRegion`", summary)
            self.assertIn("login=620, terrain_completion=1100 (p95=1150)", summary)
            self.assertIn("| 38 | 1.25% | 10/10 (100%) | `PASS` |", summary)
            self.assertIn("| — | 8.00% | — | `WARN` |", summary)
            self.assertIn("#### Budget Threshold Notices", summary)
            self.assertIn("Circuit.packetLossRatio was 8.00% (budget <=5.00%)", summary)


if __name__ == "__main__":
    unittest.main()
