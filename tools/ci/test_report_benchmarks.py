#!/usr/bin/env python3
"""Unit tests for tools/ci/report_benchmarks.py."""

import io
import json
import os
import sys
import tempfile
import unittest
from unittest import mock

sys.path.insert(0, os.path.dirname(__file__))
import report_benchmarks


def _write_json(path: str, payload: object) -> None:
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w", encoding="utf-8") as fh:
        json.dump(payload, fh, indent=2)


def _suite_envelope(suite: str, cases: list[dict]) -> dict:
    commit = {"sha": "abc123", "ref": "main", "timestampUtc": "2026-12-18T00:00:00Z"}
    return {
        "schemaVersion": 1,
        "suite": suite,
        "commit": commit,
        "cases": [
            {
                "suite": suite,
                "commit": commit,
                **case,
            }
            for case in cases
        ],
    }


class ReportBenchmarksTest(unittest.TestCase):
    def test_parse_benchmark_reports_discovers_envelopes_and_deduplicates(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            core_dir = os.path.join(tmp, "core")
            app_dir = os.path.join(tmp, "app")
            _write_json(
                os.path.join(core_dir, "TextureEvictionBenchmarkTest.json"),
                _suite_envelope(
                    "TextureEvictionBenchmarkTest",
                    [
                        {
                            "metric": "tracker_t2000_at_cap",
                            "unit": "us/upload",
                            "direction": "lower_is_better",
                            "sampleCount": 40,
                            "median": 0.42,
                            "p95": 0.65,
                        }
                    ],
                ),
            )
            _write_json(
                os.path.join(app_dir, "InventorySearchBenchmarkTest.json"),
                _suite_envelope(
                    "InventorySearchBenchmarkTest",
                    [
                        {
                            "metric": "word_query_50k",
                            "unit": "ms",
                            "direction": "lower_is_better",
                            "sampleCount": 9,
                            "median": 12.5,
                            "p95": 14.0,
                        }
                    ],
                ),
            )

            records, errors, file_count = report_benchmarks.parse_benchmark_reports(
                [core_dir, app_dir, os.path.join(app_dir, "*.json")]
            )
            self.assertEqual(file_count, 2)
            self.assertEqual(errors, [])
            self.assertIn("TextureEvictionBenchmarkTest::tracker_t2000_at_cap", records)
            self.assertIn("InventorySearchBenchmarkTest::word_query_50k", records)
            self.assertEqual(records["InventorySearchBenchmarkTest::word_query_50k"]["median"], 12.5)
            self.assertEqual(records["InventorySearchBenchmarkTest::word_query_50k"]["p95"], 14.0)

    def test_delta_math_for_lower_and_higher_is_better(self) -> None:
        # lower_is_better: 10 -> 15 is +50% regression; 10 -> 5 is -50% (improvement)
        self.assertAlmostEqual(
            report_benchmarks.compute_regression_pct(15.0, 10.0, "lower_is_better"),
            50.0,
        )
        self.assertAlmostEqual(
            report_benchmarks.compute_regression_pct(5.0, 10.0, "lower_is_better"),
            -50.0,
        )
        # higher_is_better: 10 -> 5 is +50% regression; 10 -> 15 is -50% (improvement)
        self.assertAlmostEqual(
            report_benchmarks.compute_regression_pct(5.0, 10.0, "higher_is_better"),
            50.0,
        )
        self.assertAlmostEqual(
            report_benchmarks.compute_regression_pct(15.0, 10.0, "higher_is_better"),
            -50.0,
        )

    def test_soft_threshold_warns_and_exits_zero(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            report_dir = os.path.join(tmp, "reports")
            baseline_path = os.path.join(tmp, "baseline.json")
            summary_path = os.path.join(tmp, "summary.md")

            _write_json(
                baseline_path,
                {
                    "schemaVersion": 1,
                    "defaults": {
                        "softThresholdPct": 25.0,
                        "hardThresholdPct": 100.0,
                        "minDeltaAbs": 0.05,
                    },
                    "benchmarks": {
                        "InventorySearchBenchmarkTest::word_query_50k": {
                            "suite": "InventorySearchBenchmarkTest",
                            "metric": "word_query_50k",
                            "unit": "ms",
                            "direction": "lower_is_better",
                            "sampleCount": 9,
                            "median": 10.0,
                            "p95": 11.0,
                        }
                    },
                },
            )
            # +40% regression -> exceeds 25% soft, below 100% hard
            _write_json(
                os.path.join(report_dir, "InventorySearchBenchmarkTest.json"),
                _suite_envelope(
                    "InventorySearchBenchmarkTest",
                    [
                        {
                            "metric": "word_query_50k",
                            "unit": "ms",
                            "direction": "lower_is_better",
                            "sampleCount": 9,
                            "median": 14.0,
                            "p95": 15.0,
                        }
                    ],
                ),
            )

            stdout_buf = io.StringIO()
            with mock.patch.object(sys, "stdout", stdout_buf):
                rc = report_benchmarks.main([
                    "--results-dir", report_dir,
                    "--baseline", baseline_path,
                    "--summary-file", summary_path,
                ])

            self.assertEqual(rc, 0)
            self.assertIn("::warning title=InventorySearchBenchmarkTest%3A%3Aword_query_50k::", stdout_buf.getvalue())
            with open(summary_path, encoding="utf-8") as fh:
                summary = fh.read()
            self.assertIn("**WARN**", summary)
            self.assertIn("Soft Threshold Warnings", summary)

    def test_hard_threshold_fails_with_nonzero_exit_code(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            report_dir = os.path.join(tmp, "reports")
            baseline_path = os.path.join(tmp, "baseline.json")
            summary_path = os.path.join(tmp, "summary.md")

            _write_json(
                baseline_path,
                {
                    "schemaVersion": 1,
                    "defaults": {
                        "softThresholdPct": 25.0,
                        "hardThresholdPct": 100.0,
                        "minDeltaAbs": 0.05,
                    },
                    "benchmarks": {
                        "InventorySearchBenchmarkTest::word_query_50k": {
                            "suite": "InventorySearchBenchmarkTest",
                            "metric": "word_query_50k",
                            "unit": "ms",
                            "direction": "lower_is_better",
                            "sampleCount": 9,
                            "median": 10.0,
                            "p95": 11.0,
                        }
                    },
                },
            )
            # +150% regression -> exceeds 100% hard threshold
            _write_json(
                os.path.join(report_dir, "InventorySearchBenchmarkTest.json"),
                _suite_envelope(
                    "InventorySearchBenchmarkTest",
                    [
                        {
                            "metric": "word_query_50k",
                            "unit": "ms",
                            "direction": "lower_is_better",
                            "sampleCount": 9,
                            "median": 25.0,
                            "p95": 28.0,
                        }
                    ],
                ),
            )

            stdout_buf = io.StringIO()
            with mock.patch.object(sys, "stdout", stdout_buf):
                rc = report_benchmarks.main([
                    "--results-dir", report_dir,
                    "--baseline", baseline_path,
                    "--summary-file", summary_path,
                ])

            self.assertEqual(rc, 1)
            self.assertIn("::error title=InventorySearchBenchmarkTest%3A%3Aword_query_50k::", stdout_buf.getvalue())
            with open(summary_path, encoding="utf-8") as fh:
                summary = fh.read()
            self.assertIn("**FAIL**", summary)
            self.assertIn("Hard Regressions & Missing Benchmarks", summary)

    def test_missing_baseline_case_fails_with_nonzero_exit_code(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            report_dir = os.path.join(tmp, "reports")
            baseline_path = os.path.join(tmp, "baseline.json")
            summary_path = os.path.join(tmp, "summary.md")

            _write_json(
                baseline_path,
                {
                    "schemaVersion": 1,
                    "defaults": {"softThresholdPct": 25.0, "hardThresholdPct": 100.0, "minDeltaAbs": 0.05},
                    "benchmarks": {
                        "SuiteA::metric_present": {
                            "suite": "SuiteA",
                            "metric": "metric_present",
                            "unit": "ms",
                            "direction": "lower_is_better",
                            "sampleCount": 5,
                            "median": 5.0,
                            "p95": 6.0,
                        },
                        "SuiteB::metric_missing": {
                            "suite": "SuiteB",
                            "metric": "metric_missing",
                            "unit": "ms",
                            "direction": "lower_is_better",
                            "sampleCount": 5,
                            "median": 8.0,
                            "p95": 9.0,
                        },
                    },
                },
            )
            _write_json(
                os.path.join(report_dir, "SuiteA.json"),
                _suite_envelope(
                    "SuiteA",
                    [
                        {
                            "metric": "metric_present",
                            "unit": "ms",
                            "direction": "lower_is_better",
                            "sampleCount": 5,
                            "median": 5.1,
                            "p95": 6.0,
                        }
                    ],
                ),
            )

            stdout_buf = io.StringIO()
            with mock.patch.object(sys, "stdout", stdout_buf):
                rc = report_benchmarks.main([
                    "--results-dir", report_dir,
                    "--baseline", baseline_path,
                    "--summary-file", summary_path,
                ])

            self.assertEqual(rc, 1)
            self.assertIn("::error title=SuiteB%3A%3Ametric_missing::", stdout_buf.getvalue())
            with open(summary_path, encoding="utf-8") as fh:
                summary = fh.read()
            self.assertIn("**MISSING**", summary)

    def test_noise_floor_prevents_false_positive_on_sub_threshold_absolute_delta(self) -> None:
        records = {
            "FastSuite::tiny_op": {
                "key": "FastSuite::tiny_op",
                "suite": "FastSuite",
                "metric": "tiny_op",
                "unit": "ms",
                "direction": "lower_is_better",
                "sampleCount": 10,
                "median": 0.03,
                "p95": 0.04,
            }
        }
        baseline = {
            "schemaVersion": 1,
            "defaults": {"softThresholdPct": 25.0, "hardThresholdPct": 100.0, "minDeltaAbs": 0.05},
            "benchmarks": {
                "FastSuite::tiny_op": {
                    "suite": "FastSuite",
                    "metric": "tiny_op",
                    "unit": "ms",
                    "direction": "lower_is_better",
                    "sampleCount": 10,
                    "median": 0.01,
                    "p95": 0.02,
                    "minDeltaAbs": 0.05,
                }
            },
        }
        comp = report_benchmarks.compare_against_baseline(records, baseline)
        self.assertEqual(comp["warnings"], [])
        self.assertEqual(comp["failures"], [])
        self.assertEqual(comp["rows"][0]["status"], report_benchmarks.STATUS_OK)

    def test_unit_aware_noise_floor_catches_sub_millisecond_regression(self) -> None:
        baseline = {
            "schemaVersion": 1,
            "defaults": {
                "softThresholdPct": 35.0,
                "hardThresholdPct": 100.0,
                "minDeltaAbs": 0.1,
                "minDeltaRelCap": 0.15,
                "minDeltaAbsByUnit": {"ms": 0.05, "us/upload": 0.05},
            },
            "benchmarks": {
                "BeaconClassifierBenchmarkTest::cached_steady_3000_objs": {
                    "suite": "BeaconClassifierBenchmarkTest",
                    "metric": "cached_steady_3000_objs",
                    "unit": "ms",
                    "direction": "lower_is_better",
                    "sampleCount": 60,
                    "median": 0.005424,
                    "p95": 0.006587,
                }
            },
        }
        # +50% soft regression (0.005424 -> 0.008136) would previously be blinded by flat 0.1
        soft_records = {
            "BeaconClassifierBenchmarkTest::cached_steady_3000_objs": {
                "key": "BeaconClassifierBenchmarkTest::cached_steady_3000_objs",
                "suite": "BeaconClassifierBenchmarkTest",
                "metric": "cached_steady_3000_objs",
                "unit": "ms",
                "direction": "lower_is_better",
                "sampleCount": 60,
                "median": 0.008136,
                "p95": 0.007000,
            }
        }
        soft_comp = report_benchmarks.compare_against_baseline(soft_records, baseline)
        self.assertEqual(len(soft_comp["warnings"]), 1)
        self.assertEqual(soft_comp["warnings"][0]["kind"], "soft_regression")
        self.assertEqual(soft_comp["failures"], [])
        self.assertEqual(soft_comp["rows"][0]["status"], report_benchmarks.STATUS_WARN)

        # +120% hard regression (0.005424 -> 0.011933) must fail
        hard_records = {
            "BeaconClassifierBenchmarkTest::cached_steady_3000_objs": {
                "key": "BeaconClassifierBenchmarkTest::cached_steady_3000_objs",
                "suite": "BeaconClassifierBenchmarkTest",
                "metric": "cached_steady_3000_objs",
                "unit": "ms",
                "direction": "lower_is_better",
                "sampleCount": 60,
                "median": 0.011933,
                "p95": 0.007000,
            }
        }
        hard_comp = report_benchmarks.compare_against_baseline(hard_records, baseline)
        self.assertEqual(len(hard_comp["failures"]), 1)
        self.assertEqual(hard_comp["failures"][0]["kind"], "regression")
        self.assertEqual(hard_comp["rows"][0]["status"], report_benchmarks.STATUS_FAIL)

    def test_p95_soft_and_hard_regressions_detected_when_median_flat(self) -> None:
        baseline = {
            "schemaVersion": 1,
            "defaults": {
                "softThresholdPct": 35.0,
                "hardThresholdPct": 100.0,
                "p95SoftThresholdPct": 50.0,
                "p95HardThresholdPct": 150.0,
            },
            "benchmarks": {
                "SuiteP95::latency": {
                    "suite": "SuiteP95",
                    "metric": "latency",
                    "unit": "ms",
                    "direction": "lower_is_better",
                    "sampleCount": 20,
                    "median": 10.0,
                    "p95": 12.0,
                }
            },
        }
        # Median flat at 10.0, p95 jumps +75% (12 -> 21) -> WARN
        soft_records = {
            "SuiteP95::latency": {
                "key": "SuiteP95::latency",
                "suite": "SuiteP95",
                "metric": "latency",
                "unit": "ms",
                "direction": "lower_is_better",
                "sampleCount": 20,
                "median": 10.0,
                "p95": 21.0,
            }
        }
        soft_comp = report_benchmarks.compare_against_baseline(soft_records, baseline)
        self.assertEqual(len(soft_comp["warnings"]), 1)
        self.assertEqual(soft_comp["warnings"][0]["kind"], "p95_soft_regression")
        self.assertEqual(soft_comp["failures"], [])
        self.assertEqual(soft_comp["rows"][0]["status"], report_benchmarks.STATUS_WARN)
        self.assertAlmostEqual(soft_comp["rows"][0]["p95DeltaPct"], 75.0)

        md = report_benchmarks.render_markdown(soft_comp, [], 1)
        self.assertIn("| Baseline p95 | p95 | p95 Delta |", md)
        self.assertIn("+75.0%", md)

        # Median flat at 10.0, p95 jumps +200% (12 -> 36) -> FAIL
        hard_records = {
            "SuiteP95::latency": {
                "key": "SuiteP95::latency",
                "suite": "SuiteP95",
                "metric": "latency",
                "unit": "ms",
                "direction": "lower_is_better",
                "sampleCount": 20,
                "median": 10.0,
                "p95": 36.0,
            }
        }
        hard_comp = report_benchmarks.compare_against_baseline(hard_records, baseline)
        self.assertEqual(len(hard_comp["failures"]), 1)
        self.assertEqual(hard_comp["failures"][0]["kind"], "p95_regression")
        self.assertEqual(hard_comp["rows"][0]["status"], report_benchmarks.STATUS_FAIL)

    def test_min_samples_enforced_for_single_sample_metrics(self) -> None:
        baseline = {
            "schemaVersion": 1,
            "defaults": {"softThresholdPct": 35.0, "hardThresholdPct": 100.0, "minSamples": 5},
            "benchmarks": {
                "SuiteSingle::op": {
                    "suite": "SuiteSingle",
                    "metric": "op",
                    "unit": "ms",
                    "direction": "lower_is_better",
                    "sampleCount": 5,
                    "median": 10.0,
                    "p95": 11.0,
                }
            },
        }
        records = {
            "SuiteSingle::op": {
                "key": "SuiteSingle::op",
                "suite": "SuiteSingle",
                "metric": "op",
                "unit": "ms",
                "direction": "lower_is_better",
                "sampleCount": 1,
                "median": 10.0,
                "p95": 10.0,
            },
            "SuiteSingle::brand_new_single": {
                "key": "SuiteSingle::brand_new_single",
                "suite": "SuiteSingle",
                "metric": "brand_new_single",
                "unit": "ms",
                "direction": "lower_is_better",
                "sampleCount": 1,
                "median": 5.0,
                "p95": 5.0,
            },
        }
        comp = report_benchmarks.compare_against_baseline(records, baseline)
        self.assertEqual(comp["failures"], [])
        kinds = [w["kind"] for w in comp["warnings"]]
        self.assertEqual(kinds, ["insufficient_samples", "insufficient_samples"])
        for row in comp["rows"]:
            self.assertEqual(row["status"], report_benchmarks.STATUS_WARN)

    def test_min_samples_per_metric_override_exempts_derived_ratio(self) -> None:
        baseline = {
            "schemaVersion": 1,
            "defaults": {"softThresholdPct": 35.0, "hardThresholdPct": 100.0, "minSamples": 5},
            "benchmarks": {
                "SuiteDerived::aggregate_ratio": {
                    "suite": "SuiteDerived",
                    "metric": "aggregate_ratio",
                    "unit": "ratio",
                    "direction": "higher_is_better",
                    "sampleCount": 1,
                    "median": 2.5,
                    "p95": 2.5,
                    "minSamples": 1,
                }
            },
        }
        records = {
            "SuiteDerived::aggregate_ratio": {
                "key": "SuiteDerived::aggregate_ratio",
                "suite": "SuiteDerived",
                "metric": "aggregate_ratio",
                "unit": "ratio",
                "direction": "higher_is_better",
                "sampleCount": 1,
                "median": 2.5,
                "p95": 2.5,
            }
        }
        comp = report_benchmarks.compare_against_baseline(records, baseline)
        self.assertEqual(comp["warnings"], [])
        self.assertEqual(comp["failures"], [])
        self.assertEqual(comp["rows"][0]["status"], report_benchmarks.STATUS_OK)

    def test_local_baseline_flagged_in_ci_only(self) -> None:
        local_baseline = {
            "schemaVersion": 1,
            "defaults": {"softThresholdPct": 35.0, "hardThresholdPct": 100.0},
            "commit": {"sha": "local", "ref": "local", "timestampUtc": "2026-12-18T00:00:00Z"},
            "benchmarks": {
                "SuiteA::op": {
                    "suite": "SuiteA",
                    "metric": "op",
                    "unit": "ms",
                    "direction": "lower_is_better",
                    "sampleCount": 10,
                    "median": 10.0,
                    "p95": 12.0,
                }
            },
        }
        records = {
            "SuiteA::op": {
                "key": "SuiteA::op",
                "suite": "SuiteA",
                "metric": "op",
                "unit": "ms",
                "direction": "lower_is_better",
                "sampleCount": 10,
                "median": 10.0,
                "p95": 12.0,
            }
        }
        comp_ci = report_benchmarks.compare_against_baseline(records, local_baseline, in_ci=True)
        self.assertEqual(len(comp_ci["warnings"]), 1)
        self.assertEqual(comp_ci["warnings"][0]["kind"], "local_baseline")

        comp_non_ci = report_benchmarks.compare_against_baseline(records, local_baseline, in_ci=False)
        self.assertEqual(comp_non_ci["warnings"], [])

        ci_baseline = dict(local_baseline)
        ci_baseline["commit"] = {"sha": "3615254454fe22b7a3b193f0d48f8287deaa2d94", "ref": "main", "timestampUtc": "2026-12-19T00:00:00Z"}
        comp_real_ci = report_benchmarks.compare_against_baseline(records, ci_baseline, in_ci=True)
        self.assertEqual(comp_real_ci["warnings"], [])

    def test_write_baseline_preserves_metric_threshold_overrides(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            report_dir = os.path.join(tmp, "reports")
            old_baseline = os.path.join(tmp, "old_baseline.json")
            new_baseline = os.path.join(tmp, "new_baseline.json")
            summary_path = os.path.join(tmp, "summary.md")

            _write_json(
                old_baseline,
                {
                    "schemaVersion": 1,
                    "defaults": {"softThresholdPct": 30.0, "hardThresholdPct": 120.0, "minDeltaAbs": 0.1},
                    "benchmarks": {
                        "SuiteA::metric_a": {
                            "suite": "SuiteA",
                            "metric": "metric_a",
                            "unit": "ms",
                            "direction": "lower_is_better",
                            "sampleCount": 9,
                            "median": 10.0,
                            "p95": 11.0,
                            "hardThresholdPct": 200.0,
                        }
                    },
                },
            )
            _write_json(
                os.path.join(report_dir, "SuiteA.json"),
                _suite_envelope(
                    "SuiteA",
                    [
                        {
                            "metric": "metric_a",
                            "unit": "ms",
                            "direction": "lower_is_better",
                            "sampleCount": 9,
                            "median": 12.345,
                            "p95": 14.0,
                        }
                    ],
                ),
            )

            rc = report_benchmarks.main([
                "--results-dir", report_dir,
                "--baseline", old_baseline,
                "--write-baseline", new_baseline,
                "--no-fail-on-regression",
                "--summary-file", summary_path,
            ])
            self.assertEqual(rc, 0)
            with open(new_baseline, encoding="utf-8") as fh:
                refreshed = json.load(fh)
            self.assertEqual(refreshed["defaults"]["softThresholdPct"], 30.0)
            self.assertEqual(refreshed["defaults"]["p95SoftThresholdPct"], report_benchmarks.DEFAULT_P95_SOFT_THRESHOLD_PCT)
            self.assertEqual(refreshed["defaults"]["p95HardThresholdPct"], report_benchmarks.DEFAULT_P95_HARD_THRESHOLD_PCT)
            self.assertEqual(refreshed["defaults"]["minSamples"], report_benchmarks.DEFAULT_MIN_SAMPLES)
            self.assertIn("ms", refreshed["defaults"]["minDeltaAbsByUnit"])
            self.assertEqual(refreshed["benchmarks"]["SuiteA::metric_a"]["median"], 12.345)
            self.assertEqual(refreshed["benchmarks"]["SuiteA::metric_a"]["hardThresholdPct"], 200.0)

    def test_write_baseline_preserves_custom_unit_floors_and_p95_settings(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            report_dir = os.path.join(tmp, "reports")
            old_baseline = os.path.join(tmp, "old_baseline.json")
            new_baseline = os.path.join(tmp, "new_baseline.json")
            summary_path = os.path.join(tmp, "summary.md")

            _write_json(
                old_baseline,
                {
                    "schemaVersion": 1,
                    "defaults": {
                        "softThresholdPct": 25.0,
                        "hardThresholdPct": 80.0,
                        "p95SoftThresholdPct": 40.0,
                        "p95HardThresholdPct": 120.0,
                        "minDeltaAbs": 0.02,
                        "minDeltaRelCap": 0.10,
                        "minDeltaAbsByUnit": {"ms": 0.02, "us/pass": 1.5, "ratio": 0.03},
                        "minSamples": 7,
                    },
                    "benchmarks": {
                        "SuiteA::metric_a": {
                            "suite": "SuiteA",
                            "metric": "metric_a",
                            "unit": "ms",
                            "direction": "lower_is_better",
                            "sampleCount": 9,
                            "median": 10.0,
                            "p95": 11.0,
                            "p95SoftThresholdPct": 60.0,
                            "p95HardThresholdPct": 180.0,
                            "minSamples": 9,
                        }
                    },
                },
            )
            _write_json(
                os.path.join(report_dir, "SuiteA.json"),
                _suite_envelope(
                    "SuiteA",
                    [
                        {
                            "metric": "metric_a",
                            "unit": "ms",
                            "direction": "lower_is_better",
                            "sampleCount": 9,
                            "median": 11.25,
                            "p95": 13.5,
                        }
                    ],
                ),
            )

            rc = report_benchmarks.main([
                "--results-dir", report_dir,
                "--baseline", old_baseline,
                "--write-baseline", new_baseline,
                "--no-fail-on-regression",
                "--summary-file", summary_path,
            ])
            self.assertEqual(rc, 0)
            with open(new_baseline, encoding="utf-8") as fh:
                refreshed = json.load(fh)
            self.assertEqual(refreshed["defaults"]["p95SoftThresholdPct"], 40.0)
            self.assertEqual(refreshed["defaults"]["p95HardThresholdPct"], 120.0)
            self.assertEqual(refreshed["defaults"]["minDeltaRelCap"], 0.10)
            self.assertEqual(refreshed["defaults"]["minSamples"], 7)
            self.assertEqual(refreshed["defaults"]["minDeltaAbsByUnit"]["ms"], 0.02)
            self.assertEqual(refreshed["defaults"]["minDeltaAbsByUnit"]["us/pass"], 1.5)
            self.assertEqual(refreshed["defaults"]["minDeltaAbsByUnit"]["ratio"], 0.03)
            metric_entry = refreshed["benchmarks"]["SuiteA::metric_a"]
            self.assertEqual(metric_entry["p95SoftThresholdPct"], 60.0)
            self.assertEqual(metric_entry["p95HardThresholdPct"], 180.0)
            self.assertEqual(metric_entry["minSamples"], 9)

    def test_malformed_json_fails_with_nonzero_exit_code(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            report_dir = os.path.join(tmp, "reports")
            summary_path = os.path.join(tmp, "summary.md")
            os.makedirs(report_dir)
            with open(os.path.join(report_dir, "broken.json"), "w", encoding="utf-8") as fh:
                fh.write("{not-valid-json")

            stdout_buf = io.StringIO()
            with mock.patch.object(sys, "stdout", stdout_buf):
                rc = report_benchmarks.main([
                    "--results-dir", report_dir,
                    "--summary-file", summary_path,
                ])

            self.assertEqual(rc, 1)
            self.assertIn("::error title=broken.json::Failed to parse benchmark JSON:", stdout_buf.getvalue())

    def test_committed_benchmark_baseline_passes_strict_validation(self) -> None:
        committed_baseline = os.path.join(os.path.dirname(__file__), "benchmark_baseline.json")
        self.assertTrue(os.path.isfile(committed_baseline))
        doc = report_benchmarks.load_baseline(committed_baseline)
        self.assertIsNotNone(doc)
        assert doc is not None
        self.assertEqual(doc["schemaVersion"], report_benchmarks.SCHEMA_VERSION)
        self.assertGreater(len(doc["benchmarks"]), 0)

        stdout_buf = io.StringIO()
        stderr_buf = io.StringIO()
        with mock.patch.object(sys, "stdout", stdout_buf), mock.patch.object(sys, "stderr", stderr_buf):
            rc = report_benchmarks.main(["--validate-baseline", committed_baseline])
        self.assertEqual(rc, 0, stderr_buf.getvalue())
        self.assertIn("OK: validated", stdout_buf.getvalue())

    def test_validate_baseline_document_rejects_malformed_schemas(self) -> None:
        valid_entry = {
            "suite": "SuiteA",
            "metric": "metric_a",
            "unit": "ms",
            "direction": "lower_is_better",
            "sampleCount": 10,
            "median": 5.0,
            "p95": 6.5,
        }

        def make_doc(**overrides: object) -> dict:
            doc = {
                "schemaVersion": 1,
                "defaults": {
                    "softThresholdPct": 35.0,
                    "hardThresholdPct": 150.0,
                    "minDeltaAbs": 0.1,
                },
                "benchmarks": {
                    "SuiteA::metric_a": dict(valid_entry),
                },
            }
            doc.update(overrides)
            return doc

        invalid_cases: list[tuple[str, object, str]] = [
            ("non_dict_root", [], "must be a JSON object"),
            ("bad_schema_version", make_doc(schemaVersion=2), "unsupported schemaVersion"),
            ("bool_schema_version", make_doc(schemaVersion=True), "unsupported schemaVersion"),
            ("missing_defaults", make_doc(defaults=None), "'defaults' JSON object"),
            (
                "negative_soft_threshold",
                make_doc(defaults={"softThresholdPct": -1.0, "hardThresholdPct": 100.0, "minDeltaAbs": 0.1}),
                "must be non-negative",
            ),
            (
                "soft_greater_than_hard",
                make_doc(defaults={"softThresholdPct": 120.0, "hardThresholdPct": 100.0, "minDeltaAbs": 0.1}),
                "must be <=",
            ),
            (
                "non_finite_min_delta",
                make_doc(defaults={"softThresholdPct": 25.0, "hardThresholdPct": 100.0, "minDeltaAbs": float("nan")}),
                "must be a finite number",
            ),
            ("empty_benchmarks", make_doc(benchmarks={}), "non-empty 'benchmarks' mapping"),
            (
                "mismatched_key",
                make_doc(benchmarks={"SuiteA::wrong_key": dict(valid_entry)}),
                "does not match suite::metric",
            ),
            (
                "missing_unit",
                make_doc(benchmarks={"SuiteA::metric_a": {**valid_entry, "unit": ""}}),
                "non-empty string 'unit'",
            ),
            (
                "invalid_direction",
                make_doc(benchmarks={"SuiteA::metric_a": {**valid_entry, "direction": "sideways"}}),
                "invalid direction",
            ),
            (
                "non_positive_sample_count",
                make_doc(benchmarks={"SuiteA::metric_a": {**valid_entry, "sampleCount": 0}}),
                "invalid sampleCount",
            ),
            (
                "bool_sample_count",
                make_doc(benchmarks={"SuiteA::metric_a": {**valid_entry, "sampleCount": True}}),
                "invalid sampleCount",
            ),
            (
                "non_finite_median",
                make_doc(benchmarks={"SuiteA::metric_a": {**valid_entry, "median": float("inf")}}),
                "median must be a finite number",
            ),
            (
                "non_finite_p95",
                make_doc(benchmarks={"SuiteA::metric_a": {**valid_entry, "p95": float("nan")}}),
                "p95 must be a finite number",
            ),
            (
                "negative_override",
                make_doc(benchmarks={"SuiteA::metric_a": {**valid_entry, "minDeltaAbs": -0.5}}),
                "must be non-negative",
            ),
            (
                "override_soft_gt_default_hard",
                make_doc(benchmarks={"SuiteA::metric_a": {**valid_entry, "softThresholdPct": 200.0}}),
                "must be <=",
            ),
            (
                "override_hard_lt_default_soft",
                make_doc(benchmarks={"SuiteA::metric_a": {**valid_entry, "hardThresholdPct": 10.0}}),
                "must be <=",
            ),
            (
                "p95_soft_gt_p95_hard",
                make_doc(
                    defaults={
                        "softThresholdPct": 25.0,
                        "hardThresholdPct": 100.0,
                        "minDeltaAbs": 0.05,
                        "p95SoftThresholdPct": 200.0,
                        "p95HardThresholdPct": 150.0,
                    }
                ),
                "p95SoftThresholdPct",
            ),
            (
                "negative_min_delta_rel_cap",
                make_doc(
                    defaults={
                        "softThresholdPct": 25.0,
                        "hardThresholdPct": 100.0,
                        "minDeltaAbs": 0.05,
                        "minDeltaRelCap": -0.1,
                    }
                ),
                "minDeltaRelCap",
            ),
            (
                "invalid_unit_floors_type",
                make_doc(
                    defaults={
                        "softThresholdPct": 25.0,
                        "hardThresholdPct": 100.0,
                        "minDeltaAbs": 0.05,
                        "minDeltaAbsByUnit": ["ms"],
                    }
                ),
                "minDeltaAbsByUnit must be a JSON object",
            ),
            (
                "negative_unit_floor_value",
                make_doc(
                    defaults={
                        "softThresholdPct": 25.0,
                        "hardThresholdPct": 100.0,
                        "minDeltaAbs": 0.05,
                        "minDeltaAbsByUnit": {"ms": -0.01},
                    }
                ),
                "must be non-negative",
            ),
            (
                "invalid_default_min_samples",
                make_doc(
                    defaults={
                        "softThresholdPct": 25.0,
                        "hardThresholdPct": 100.0,
                        "minDeltaAbs": 0.05,
                        "minSamples": 0,
                    }
                ),
                "defaults.minSamples",
            ),
            (
                "override_p95_soft_gt_hard",
                make_doc(
                    benchmarks={
                        "SuiteA::metric_a": {
                            **valid_entry,
                            "p95SoftThresholdPct": 250.0,
                            "p95HardThresholdPct": 150.0,
                        }
                    }
                ),
                "p95SoftThresholdPct",
            ),
            (
                "override_invalid_min_samples",
                make_doc(benchmarks={"SuiteA::metric_a": {**valid_entry, "minSamples": False}}),
                "invalid minSamples",
            ),
        ]

        for label, payload, expected_err in invalid_cases:
            with self.subTest(case=label):
                with self.assertRaises(ValueError) as ctx:
                    report_benchmarks.validate_baseline_document(payload, source=f"{label}.json")
                self.assertIn(expected_err, str(ctx.exception))

    def test_validate_baseline_cli_fails_nonzero_on_invalid_or_missing_file(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            bad_path = os.path.join(tmp, "bad_baseline.json")
            _write_json(
                bad_path,
                {
                    "schemaVersion": 99,
                    "defaults": {"softThresholdPct": 35.0, "hardThresholdPct": 150.0, "minDeltaAbs": 0.1},
                    "benchmarks": {},
                },
            )

            stderr_buf = io.StringIO()
            with mock.patch.object(sys, "stderr", stderr_buf):
                rc = report_benchmarks.main(["--validate-baseline", bad_path])
            self.assertEqual(rc, 1)
            self.assertIn("unsupported schemaVersion", stderr_buf.getvalue())

            missing_path = os.path.join(tmp, "does_not_exist.json")
            stderr_buf = io.StringIO()
            with mock.patch.object(sys, "stderr", stderr_buf):
                rc = report_benchmarks.main(["--validate-baseline", missing_path])
            self.assertEqual(rc, 1)
            self.assertIn("Baseline file not found", stderr_buf.getvalue())

    def test_parse_androidx_macrobenchmark_benchmark_data_json(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            report_path = os.path.join(tmp, "app.linkpoint.macrobenchmark-benchmarkData.json")
            _write_json(
                report_path,
                {
                    "context": {"cpuCoreCount": 4},
                    "benchmarks": [
                        {
                            "name": "startupCold",
                            "params": {},
                            "className": "app.linkpoint.macrobenchmark.StartupBenchmark",
                            "repeatIterations": 3,
                            "metrics": {
                                "timeToInitialDisplayMs": {
                                    "minimum": 980.0,
                                    "maximum": 1150.0,
                                    "median": 1050.0,
                                    "runs": [980.0, 1050.0, 1150.0],
                                },
                                "timeToFullDisplayMs": {
                                    "minimum": 1320.0,
                                    "maximum": 1500.0,
                                    "median": 1410.0,
                                    "runs": [1320.0, 1410.0, 1500.0],
                                },
                            },
                            "sampledMetrics": {},
                        },
                        {
                            "name": "viewportFilamentLocalFrameTiming",
                            "params": {},
                            "className": "app.linkpoint.macrobenchmark.FrameTimingBenchmark",
                            "repeatIterations": 3,
                            "metrics": {},
                            "sampledMetrics": {
                                "frameDurationCpuMs": {
                                    "P50": 38.5,
                                    "P90": 62.0,
                                    "P95": 82.0,
                                    "P99": 124.0,
                                    "runs": [[32.0, 38.5, 82.0], [35.0, 41.0, 124.0]],
                                },
                                "frameOverrunMs": {
                                    "P50": 22.0,
                                    "P90": 46.0,
                                    "P95": 66.0,
                                    "P99": 108.0,
                                    "runs": [[16.0, 22.0, 66.0], [19.0, 25.0, 108.0]],
                                },
                            },
                        },
                    ],
                },
            )

            records, errors, file_count = report_benchmarks.parse_benchmark_reports([tmp])
            self.assertEqual(file_count, 1)
            self.assertEqual(errors, [])
            self.assertIn("StartupBenchmark::startupCold.timeToInitialDisplayMs", records)
            self.assertIn("StartupBenchmark::startupCold.timeToFullDisplayMs", records)
            self.assertIn("FrameTimingBenchmark::viewportFilamentLocalFrameTiming.frameDurationCpuMs.P50", records)
            self.assertIn("FrameTimingBenchmark::viewportFilamentLocalFrameTiming.frameDurationCpuMs.P95", records)
            self.assertIn("FrameTimingBenchmark::viewportFilamentLocalFrameTiming.frameDurationCpuMs.P99", records)
            self.assertIn("FrameTimingBenchmark::viewportFilamentLocalFrameTiming.frameOverrunMs.P50", records)
            self.assertIn("FrameTimingBenchmark::viewportFilamentLocalFrameTiming.frameOverrunMs.P95", records)
            self.assertIn("FrameTimingBenchmark::viewportFilamentLocalFrameTiming.frameOverrunMs.P99", records)

            ttid = records["StartupBenchmark::startupCold.timeToInitialDisplayMs"]
            self.assertEqual(ttid["median"], 1050.0)
            self.assertEqual(ttid["sampleCount"], 3)
            self.assertEqual(ttid["unit"], "ms")

            frame_p99 = records["FrameTimingBenchmark::viewportFilamentLocalFrameTiming.frameDurationCpuMs.P99"]
            self.assertEqual(frame_p99["median"], 124.0)
            self.assertEqual(frame_p99["sampleCount"], 6)

    def test_macrobenchmark_hard_regression_and_missing_case_fail_nonzero(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            report_dir = os.path.join(tmp, "macro")
            baseline_path = os.path.join(tmp, "macro_baseline.json")
            summary_path = os.path.join(tmp, "summary.md")

            _write_json(
                baseline_path,
                {
                    "schemaVersion": 1,
                    "defaults": {"softThresholdPct": 50.0, "hardThresholdPct": 200.0, "minDeltaAbs": 15.0},
                    "benchmarks": {
                        "StartupBenchmark::startupCold.timeToInitialDisplayMs": {
                            "suite": "StartupBenchmark",
                            "metric": "startupCold.timeToInitialDisplayMs",
                            "unit": "ms",
                            "direction": "lower_is_better",
                            "sampleCount": 3,
                            "median": 1000.0,
                            "p95": 1200.0,
                            "tier": "pr",
                        },
                        "FrameTimingBenchmark::viewportGlesDensePbrFrameTiming.frameDurationCpuMs.P50": {
                            "suite": "FrameTimingBenchmark",
                            "metric": "viewportGlesDensePbrFrameTiming.frameDurationCpuMs.P50",
                            "unit": "ms",
                            "direction": "lower_is_better",
                            "sampleCount": 100,
                            "median": 60.0,
                            "p95": 120.0,
                            "tier": "full",
                        },
                    },
                },
            )

            # 1) Passing PR run with only PR-tier benchmark present:
            #    --tier pr passes; default (no --tier) fails due to missing full-tier case.
            _write_json(
                os.path.join(report_dir, "benchmarkData.json"),
                {
                    "benchmarks": [
                        {
                            "name": "startupCold",
                            "className": "app.linkpoint.macrobenchmark.StartupBenchmark",
                            "repeatIterations": 3,
                            "metrics": {
                                "timeToInitialDisplayMs": {
                                    "minimum": 950.0,
                                    "maximum": 1100.0,
                                    "median": 1020.0,
                                    "runs": [950.0, 1020.0, 1100.0],
                                }
                            },
                            "sampledMetrics": {},
                        }
                    ]
                },
            )
            rc_pr = report_benchmarks.main([
                "--title", "Macrobenchmark PR",
                "--results-dir", report_dir,
                "--baseline", baseline_path,
                "--tier", "pr",
                "--summary-file", summary_path,
            ])
            self.assertEqual(rc_pr, 0)

            rc_missing = report_benchmarks.main([
                "--title", "Macrobenchmark Full",
                "--results-dir", report_dir,
                "--baseline", baseline_path,
                "--summary-file", summary_path,
            ])
            self.assertEqual(rc_missing, 1)

            # 2) Hard regression on PR-tier startup metric (> +200%): fails non-zero even with --tier pr.
            _write_json(
                os.path.join(report_dir, "benchmarkData.json"),
                {
                    "benchmarks": [
                        {
                            "name": "startupCold",
                            "className": "app.linkpoint.macrobenchmark.StartupBenchmark",
                            "repeatIterations": 3,
                            "metrics": {
                                "timeToInitialDisplayMs": {
                                    "minimum": 3400.0,
                                    "maximum": 3600.0,
                                    "median": 3500.0,
                                    "runs": [3400.0, 3500.0, 3600.0],
                                }
                            },
                            "sampledMetrics": {},
                        }
                    ]
                },
            )
            stdout_buf = io.StringIO()
            with mock.patch.object(sys, "stdout", stdout_buf):
                rc_regress = report_benchmarks.main([
                    "--title", "Macrobenchmark PR Regression",
                    "--results-dir", report_dir,
                    "--baseline", baseline_path,
                    "--tier", "pr",
                    "--summary-file", summary_path,
                ])
            self.assertEqual(rc_regress, 1)
            self.assertIn("::error title=StartupBenchmark%3A%3AstartupCold.timeToInitialDisplayMs::", stdout_buf.getvalue())

    def test_checked_in_macrobenchmark_baseline_is_valid(self) -> None:
        baseline_path = os.path.join(os.path.dirname(__file__), "macrobenchmark_baseline.json")
        data = report_benchmarks.load_baseline(baseline_path)
        assert data is not None
        benchmarks = data["benchmarks"]
        self.assertIn("StartupBenchmark::startupCold.timeToInitialDisplayMs", benchmarks)
        self.assertIn("StartupBenchmark::startupColdUncompiled.timeToInitialDisplayMs", benchmarks)
        self.assertIn("FrameTimingBenchmark::viewportFilamentLocalFrameTiming.frameDurationCpuMs.P50", benchmarks)
        self.assertIn("FrameTimingBenchmark::viewportGlesLocalFrameTiming.frameDurationCpuMs.P50", benchmarks)
        self.assertIn("FrameTimingBenchmark::viewportFilamentDensePbrFrameTiming.frameDurationCpuMs.P95", benchmarks)
        self.assertIn("FrameTimingBenchmark::viewportFilamentTeleportChurnFrameTiming.frameOverrunMs.P99", benchmarks)

    def test_parses_opensim_workload_report_and_filters_by_suite(self) -> None:
        baseline_path = os.path.join(os.path.dirname(__file__), "opensim_workload_baseline.json")
        baseline = report_benchmarks.load_baseline(baseline_path)
        self.assertIsNotNone(baseline)
        for profile in ("sparse-baseline", "dense-pbr", "crowded-avatars", "teleport-churn"):
            for metric, _, _ in report_benchmarks.OPENSIM_WORKLOAD_METRICS:
                self.assertIn(f"{profile}::{metric}", baseline["benchmarks"])

        with tempfile.TemporaryDirectory() as tmp:
            report_path = os.path.join(tmp, "teleport-churn.json")
            summary_path = os.path.join(tmp, "summary.md")
            _write_json(
                report_path,
                {
                    "profile": "teleport-churn",
                    "seed": 1337,
                    "loginDurationMs": 2800,
                    "streamSettleDurationMs": 6200,
                    "primGeometryBuildMs": 240,
                    "textureDecodeTotalMs": 4200,
                    "meshDecodeTotalMs": 2400,
                    "sculptDecodeTotalMs": 950,
                    "teleportAvgDurationMs": 3900,
                    "heapDeltaMb": 120.5,
                },
            )
            stdout_buf = io.StringIO()
            with mock.patch.object(sys, "stdout", stdout_buf):
                rc = report_benchmarks.main([
                    "--title", "OpenSim Workload Benchmark (teleport-churn)",
                    "--results-dir", report_path,
                    "--baseline", baseline_path,
                    "--suite", "teleport-churn",
                    "--summary-file", summary_path,
                ])
            self.assertEqual(rc, 0)
            self.assertEqual(stdout_buf.getvalue(), "")
            with open(summary_path, encoding="utf-8") as fh:
                summary = fh.read()
            self.assertIn("`PASSED`", summary)
            self.assertIn("`teleport-churn`", summary)
            self.assertNotIn("`sparse-baseline`", summary)

    def test_opensim_workload_soft_warn_hard_fail_and_missing_metric_fail(self) -> None:
        baseline_path = os.path.join(os.path.dirname(__file__), "opensim_workload_baseline.json")
        with tempfile.TemporaryDirectory() as tmp:
            # Soft warning (+80% on loginDurationMs: 2500 -> 4500; soft=60%, hard=200%)
            warn_path = os.path.join(tmp, "sparse-warn.json")
            warn_summary = os.path.join(tmp, "warn.md")
            _write_json(
                warn_path,
                {
                    "profile": "sparse-baseline",
                    "loginDurationMs": 4500,
                    "streamSettleDurationMs": 5500,
                    "primGeometryBuildMs": 120,
                    "textureDecodeTotalMs": 2000,
                    "meshDecodeTotalMs": 1500,
                    "sculptDecodeTotalMs": 500,
                    "teleportAvgDurationMs": 0,
                    "heapDeltaMb": 64.0,
                },
            )
            warn_out = io.StringIO()
            with mock.patch.object(sys, "stdout", warn_out):
                rc_warn = report_benchmarks.main([
                    "--results-dir", warn_path,
                    "--baseline", baseline_path,
                    "--suite", "sparse-baseline",
                    "--summary-file", warn_summary,
                ])
            self.assertEqual(rc_warn, 0)
            self.assertIn("::warning title=sparse-baseline%3A%3AloginDurationMs::", warn_out.getvalue())

            # Hard failure (+300% on loginDurationMs: 2500 -> 10000) and missing heapDeltaMb
            fail_path = os.path.join(tmp, "sparse-fail.json")
            fail_summary = os.path.join(tmp, "fail.md")
            _write_json(
                fail_path,
                {
                    "profile": "sparse-baseline",
                    "loginDurationMs": 10000,
                    "streamSettleDurationMs": 5500,
                    "primGeometryBuildMs": 120,
                    "textureDecodeTotalMs": 2000,
                    "meshDecodeTotalMs": 1500,
                    "sculptDecodeTotalMs": 500,
                    "teleportAvgDurationMs": 0,
                },
            )
            fail_out = io.StringIO()
            with mock.patch.object(sys, "stdout", fail_out):
                rc_fail = report_benchmarks.main([
                    "--results-dir", fail_path,
                    "--baseline", baseline_path,
                    "--suite", "sparse-baseline",
                    "--summary-file", fail_summary,
                ])
            self.assertEqual(rc_fail, 1)
            self.assertIn("::error title=sparse-baseline%3A%3AloginDurationMs::", fail_out.getvalue())
            self.assertIn("::error title=sparse-baseline%3A%3AheapDeltaMb::", fail_out.getvalue())


if __name__ == "__main__":
    unittest.main()
