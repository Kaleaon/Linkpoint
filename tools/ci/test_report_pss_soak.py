#!/usr/bin/env python3
"""Unit tests for tools/ci/report_pss_soak.py."""

import io
import json
import os
import sys
import tempfile
import unittest
from unittest import mock

sys.path.insert(0, os.path.dirname(__file__))
import report_pss_soak


def _write_json(path: str, payload: object) -> None:
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w", encoding="utf-8") as fh:
        json.dump(payload, fh, indent=2)


def _sample_soak_report(
    backend: str,
    *,
    peak_total_pss_kb: int = 300_000,
    peak_native_graphics_pss_kb: int = 200_000,
    slope_kb_per_cycle: float = 200.0,
    median_growth_kb: int = 2_000,
    bg_trim_delta_bytes: int = 2_000_000,
    low_mem_trim_delta_bytes: int = 2_500_000,
    plateau_passed: bool = True,
    bg_trim_passed: bool = True,
    low_mem_trim_passed: bool = True,
) -> dict:
    return {
        "suiteName": "MultiTeleportPssSoakInstrumentationTest",
        "backend": backend,
        "regionCount": 10,
        "budgetCeiling": {
            "maxTotalPssKb": 550_000,
            "maxNativeAndGraphicsPssKb": 350_000,
            "maxPostWarmupSlopeKbPerCycle": 1024.0,
            "maxPostWarmupMedianGrowthKb": 12288,
            "warmupCycles": 2,
        },
        "plateauEvaluation": {
            "passed": plateau_passed,
            "totalSamples": 11,
            "warmupCycles": 2,
            "earlyWindowMedianTotalPssKb": 290_000,
            "lateWindowMedianTotalPssKb": 290_000 + median_growth_kb,
            "medianGrowthKb": median_growth_kb,
            "slopeKbPerCycle": slope_kb_per_cycle,
            "peakTotalPssKb": peak_total_pss_kb,
            "peakNativeAndGraphicsPssKb": peak_native_graphics_pss_kb,
            "violations": [] if plateau_passed else ["slope exceeded ceiling"],
        },
        "teleportSamples": [],
        "trimEvaluations": [
            {
                "stageName": "TRIM_MEMORY_UI_HIDDEN",
                "passed": True,
                "cacheResidencyDeltaBytes": 100_000,
                "nativeAndGraphicsPssDeltaKb": 0,
                "totalPssDeltaKb": 0,
                "violations": [],
            },
            {
                "stageName": "TRIM_MEMORY_BACKGROUND",
                "passed": bg_trim_passed,
                "cacheResidencyDeltaBytes": bg_trim_delta_bytes,
                "nativeAndGraphicsPssDeltaKb": 1_000,
                "totalPssDeltaKb": 1_000,
                "violations": [] if bg_trim_passed else ["TRIM_MEMORY_BACKGROUND PSS did not drop"],
            },
            {
                "stageName": "onLowMemory",
                "passed": low_mem_trim_passed,
                "cacheResidencyDeltaBytes": low_mem_trim_delta_bytes,
                "nativeAndGraphicsPssDeltaKb": 4_000,
                "totalPssDeltaKb": 5_000,
                "violations": [] if low_mem_trim_passed else ["onLowMemory PSS did not drop"],
            },
        ],
    }


def _sample_teleport_soak_summary(
    backend: str,
    *,
    passed: bool = True,
    plateau_passed: bool = True,
    trim_passed: bool = True,
    peak_total_pss_kb: int = 300_000,
    slope_kb_per_teleport: float = 200.0,
    window_median_growth_kb: int = 2_000,
    cache_bytes_delta: int = -2_500_000,
) -> dict:
    return {
        "backend": backend,
        "passed": passed,
        "totalTeleports": 12,
        "warmupTeleports": 2,
        "ceilings": {
            "maxTotalPssKb": 550_000,
            "maxPostWarmupSlopeKbPerTeleport": 1024.0,
            "maxWindowMedianGrowthKb": 12288,
        },
        "plateau": {
            "passed": plateau_passed,
            "postWarmupSampleCount": 10,
            "postWarmupSlopeKbPerTeleport": slope_kb_per_teleport,
            "firstHalfMedianTotalPssKb": 290_000,
            "secondHalfMedianTotalPssKb": 290_000 + window_median_growth_kb,
            "windowMedianGrowthKb": window_median_growth_kb,
            "peakTotalPssKb": peak_total_pss_kb,
            "failureReasons": [] if plateau_passed else ["peak exceeded ceiling"],
        },
        "samples": [],
        "trim": {
            "passed": trim_passed,
            "levelsDispatched": ["TRIM_MEMORY_UI_HIDDEN", "TRIM_MEMORY_BACKGROUND", "onLowMemory"],
            "cacheBytesDelta": cache_bytes_delta,
            "failureReasons": [] if trim_passed else ["trim bypassed"],
        },
    }


def _sample_baseline() -> dict:
    return {
        "schemaVersion": 1,
        "defaults": {
            "softThresholdPct": 20.0,
            "hardThresholdPct": 50.0,
            "minDeltaAbs": {
                "peakTotalPssKb": 16_384.0,
                "peakNativeAndGraphicsPssKb": 16_384.0,
                "slopeKbPerCycle": 256.0,
                "medianGrowthKb": 2_048.0,
                "backgroundTrimCacheResidencyDeltaBytes": 32_768.0,
                "lowMemoryTrimCacheResidencyDeltaBytes": 32_768.0,
            },
        },
        "backends": {
            "filament": {
                "peakTotalPssKb": 300_000.0,
                "peakNativeAndGraphicsPssKb": 200_000.0,
                "slopeKbPerCycle": 500.0,
                "medianGrowthKb": 4_000.0,
                "backgroundTrimCacheResidencyDeltaBytes": 2_000_000.0,
                "lowMemoryTrimCacheResidencyDeltaBytes": 2_500_000.0,
            },
            "gles": {
                "peakTotalPssKb": 280_000.0,
                "peakNativeAndGraphicsPssKb": 180_000.0,
                "slopeKbPerCycle": 500.0,
                "medianGrowthKb": 4_000.0,
                "backgroundTrimCacheResidencyDeltaBytes": 2_000_000.0,
                "lowMemoryTrimCacheResidencyDeltaBytes": 2_500_000.0,
            },
        },
    }


class ReportPssSoakTest(unittest.TestCase):
    def test_committed_baseline_passes_schema_validation(self) -> None:
        baseline_path = os.path.join(os.path.dirname(__file__), "pss_soak_baseline.json")
        stdout_buf = io.StringIO()
        with mock.patch.object(sys, "stdout", stdout_buf):
            rc = report_pss_soak.main(["--validate-baseline", baseline_path])
        self.assertEqual(rc, 0)
        self.assertIn("OK: validated PSS soak baseline", stdout_buf.getvalue())

    def test_validate_baseline_rejects_soft_above_hard_threshold(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            bad_path = os.path.join(tmp, "bad_baseline.json")
            bad_doc = _sample_baseline()
            bad_doc["defaults"]["softThresholdPct"] = 60.0
            bad_doc["defaults"]["hardThresholdPct"] = 50.0
            _write_json(bad_path, bad_doc)

            stderr_buf = io.StringIO()
            with mock.patch.object(sys, "stderr", stderr_buf):
                rc = report_pss_soak.main(["--validate-baseline", bad_path])
            self.assertEqual(rc, 1)
            self.assertIn("must be <= hardThresholdPct", stderr_buf.getvalue())

    def test_missing_reports_emits_error_and_exits_nonzero(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            empty_dir = os.path.join(tmp, "empty")
            os.makedirs(empty_dir, exist_ok=True)
            baseline_path = os.path.join(tmp, "baseline.json")
            summary_path = os.path.join(tmp, "summary.md")
            _write_json(baseline_path, _sample_baseline())

            stdout_buf = io.StringIO()
            with mock.patch.object(sys, "stdout", stdout_buf):
                rc = report_pss_soak.main([
                    "--results-dir", empty_dir,
                    "--baseline", baseline_path,
                    "--summary-file", summary_path,
                ])

            self.assertEqual(rc, 1)
            self.assertIn("::error title=PSS Soak Reports::", stdout_buf.getvalue())
            with open(summary_path, encoding="utf-8") as fh:
                summary = fh.read()
            self.assertIn("FAILED (no soak JSON reports found)", summary)

    def test_passing_baseline_writes_summary_without_warnings_or_errors(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            report_dir = os.path.join(tmp, "reports")
            baseline_path = os.path.join(tmp, "baseline.json")
            summary_path = os.path.join(tmp, "summary.md")
            _write_json(baseline_path, _sample_baseline())
            _write_json(
                os.path.join(report_dir, "multi-teleport-pss-soak-report-filament.json"),
                _sample_soak_report("filament"),
            )
            _write_json(
                os.path.join(report_dir, "multi-teleport-pss-soak-report-gles.json"),
                _sample_soak_report(
                    "gles",
                    peak_total_pss_kb=285_000,
                    peak_native_graphics_pss_kb=182_000,
                ),
            )
            _write_json(
                os.path.join(report_dir, "teleport_pss_soak_filament.json"),
                _sample_teleport_soak_summary("filament"),
            )
            # Unrelated JSON in the same directory must be ignored during directory scan.
            _write_json(os.path.join(report_dir, "other-test-output.json"), {"unrelated": True})

            stdout_buf = io.StringIO()
            with mock.patch.object(sys, "stdout", stdout_buf):
                rc = report_pss_soak.main([
                    "--results-dir", report_dir,
                    "--baseline", baseline_path,
                    "--summary-file", summary_path,
                ])

            self.assertEqual(rc, 0)
            self.assertNotIn("::warning", stdout_buf.getvalue())
            self.assertNotIn("::error", stdout_buf.getvalue())
            with open(summary_path, encoding="utf-8") as fh:
                summary = fh.read()
            self.assertIn("**Status:** `PASSED`", summary)
            self.assertIn("`filament`", summary)
            self.assertIn("`gles`", summary)
            self.assertIn("`TeleportPssSoakInstrumentationTest::filament`", summary)
            self.assertIn("`peakTotalPssKb`", summary)
            self.assertIn("`backgroundTrimCacheResidencyDeltaBytes`", summary)

    def test_soft_regression_emits_warning_annotations_and_exits_zero(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            report_dir = os.path.join(tmp, "reports")
            baseline_path = os.path.join(tmp, "baseline.json")
            summary_path = os.path.join(tmp, "summary.md")
            _write_json(baseline_path, _sample_baseline())
            # Regress peakTotalPssKb (+33% vs 300k) and backgroundTrimCacheResidencyDeltaBytes (-30% vs 2M)
            # — above softThresholdPct (20%) but below hardThresholdPct (50%).
            _write_json(
                os.path.join(report_dir, "multi-teleport-pss-soak-report-filament.json"),
                _sample_soak_report(
                    "filament",
                    peak_total_pss_kb=400_000,
                    bg_trim_delta_bytes=1_400_000,
                ),
            )

            stdout_buf = io.StringIO()
            with mock.patch.object(sys, "stdout", stdout_buf):
                rc = report_pss_soak.main([
                    "--results-dir", report_dir,
                    "--baseline", baseline_path,
                    "--summary-file", summary_path,
                ])

            self.assertEqual(rc, 0)
            out = stdout_buf.getvalue()
            self.assertIn("::warning title=filament%3A%3ApeakTotalPssKb::", out)
            self.assertIn("::warning title=filament%3A%3AbackgroundTrimCacheResidencyDeltaBytes::", out)
            self.assertNotIn("::error", out)
            with open(summary_path, encoding="utf-8") as fh:
                summary = fh.read()
            self.assertIn("**WARN**", summary)
            self.assertIn("Soft Regression Warnings", summary)

    def test_hard_regression_emits_error_and_exits_nonzero(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            report_dir = os.path.join(tmp, "reports")
            baseline_path = os.path.join(tmp, "baseline.json")
            summary_path = os.path.join(tmp, "summary.md")
            _write_json(baseline_path, _sample_baseline())
            # Regress peakTotalPssKb (+60% vs 300k) — exceeds hardThresholdPct (50%).
            _write_json(
                os.path.join(report_dir, "multi-teleport-pss-soak-report-filament.json"),
                _sample_soak_report(
                    "filament",
                    peak_total_pss_kb=480_000,
                ),
            )

            stdout_buf = io.StringIO()
            with mock.patch.object(sys, "stdout", stdout_buf):
                rc = report_pss_soak.main([
                    "--results-dir", report_dir,
                    "--baseline", baseline_path,
                    "--summary-file", summary_path,
                ])

            self.assertEqual(rc, 1)
            out = stdout_buf.getvalue()
            self.assertIn("::error title=filament%3A%3ApeakTotalPssKb::", out)
            with open(summary_path, encoding="utf-8") as fh:
                summary = fh.read()
            self.assertIn("**FAIL**", summary)
            self.assertIn("Blocking Failures", summary)

    def test_failed_soak_or_trim_evaluation_exits_nonzero(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            report_dir = os.path.join(tmp, "reports")
            baseline_path = os.path.join(tmp, "baseline.json")
            summary_path = os.path.join(tmp, "summary.md")
            _write_json(baseline_path, _sample_baseline())
            _write_json(
                os.path.join(report_dir, "multi-teleport-pss-soak-report-filament.json"),
                _sample_soak_report("filament", bg_trim_passed=False),
            )
            _write_json(
                os.path.join(report_dir, "teleport_pss_soak_gles.json"),
                _sample_teleport_soak_summary("gles", passed=False, trim_passed=False),
            )

            stdout_buf = io.StringIO()
            with mock.patch.object(sys, "stdout", stdout_buf):
                rc = report_pss_soak.main([
                    "--results-dir", report_dir,
                    "--baseline", baseline_path,
                    "--summary-file", summary_path,
                ])

            self.assertEqual(rc, 1)
            out = stdout_buf.getvalue()
            self.assertIn("::error title=MultiTeleportPssSoakInstrumentationTest%3A%3Afilament::", out)
            self.assertIn("::error title=TeleportPssSoakInstrumentationTest%3A%3Agles::", out)

    def test_malformed_report_emits_error_and_exits_nonzero(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            report_dir = os.path.join(tmp, "reports")
            summary_path = os.path.join(tmp, "summary.md")
            os.makedirs(report_dir, exist_ok=True)
            with open(
                os.path.join(report_dir, "multi-teleport-pss-soak-report-filament.json"),
                "w",
                encoding="utf-8",
            ) as fh:
                fh.write("{not valid json")

            stdout_buf = io.StringIO()
            with mock.patch.object(sys, "stdout", stdout_buf):
                rc = report_pss_soak.main([
                    "--results-dir", report_dir,
                    "--summary-file", summary_path,
                ])

            self.assertEqual(rc, 1)
            self.assertIn("::error title=multi-teleport-pss-soak-report-filament.json::", stdout_buf.getvalue())
            with open(summary_path, encoding="utf-8") as fh:
                summary = fh.read()
            self.assertIn("JSON Parse Errors", summary)

    def test_write_baseline_refreshes_values(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            report_dir = os.path.join(tmp, "reports")
            out_baseline = os.path.join(tmp, "new_baseline.json")
            summary_path = os.path.join(tmp, "summary.md")
            _write_json(
                os.path.join(report_dir, "multi-teleport-pss-soak-report-filament.json"),
                _sample_soak_report("filament", peak_total_pss_kb=312_000, slope_kb_per_cycle=125.5),
            )

            rc = report_pss_soak.main([
                "--results-dir", report_dir,
                "--write-baseline", out_baseline,
                "--summary-file", summary_path,
            ])
            self.assertEqual(rc, 0)
            with open(out_baseline, encoding="utf-8") as fh:
                doc = json.load(fh)
            self.assertEqual(doc["schemaVersion"], 1)
            self.assertEqual(doc["defaults"]["hardThresholdPct"], 50.0)
            self.assertEqual(doc["backends"]["filament"]["peakTotalPssKb"], 312000.0)
            self.assertEqual(doc["backends"]["filament"]["slopeKbPerCycle"], 125.5)


if __name__ == "__main__":
    unittest.main()
