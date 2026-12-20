#!/usr/bin/env python3
"""Parse structured JSON benchmark reports, compare against a versioned baseline,
and publish:
- GitHub Actions `::warning` annotations for soft threshold regressions
- GitHub Actions `::error` annotations for hard threshold regressions, missing
  baseline benchmark cases, or malformed JSON reports
- Markdown summary table to `$GITHUB_STEP_SUMMARY`
- Optional refreshed baseline JSON file via `--write-baseline`

Uses only the Python standard library and works with `permissions: contents: read`.
"""

from __future__ import annotations

import argparse
import glob
import json
import math
import os
import sys
from typing import Any

DEFAULT_SOFT_THRESHOLD_PCT = 25.0
DEFAULT_HARD_THRESHOLD_PCT = 100.0
DEFAULT_P95_SOFT_THRESHOLD_PCT = 50.0
DEFAULT_P95_HARD_THRESHOLD_PCT = 150.0
DEFAULT_MIN_DELTA_ABS = 0.05
DEFAULT_MIN_DELTA_REL_CAP = 0.15
DEFAULT_MIN_SAMPLES = 5
DEFAULT_MIN_DELTA_ABS_BY_UNIT: dict[str, float] = {
    "ms": 0.05,
    "us/pass": 2.0,
    "us/frame": 0.5,
    "us/upload": 0.05,
    "MiB": 0.25,
    "ratio": 0.05,
    "percent": 0.5,
}
SCHEMA_VERSION = 1

STATUS_OK = "OK"
STATUS_IMPROVED = "IMPROVED"
STATUS_NEW = "NEW"
STATUS_WARN = "WARN"
STATUS_FAIL = "FAIL"
STATUS_MISSING = "MISSING"

_STATUS_SEVERITY = {
    STATUS_OK: 0,
    STATUS_IMPROVED: 0,
    STATUS_NEW: 1,
    STATUS_WARN: 2,
    STATUS_FAIL: 3,
    STATUS_MISSING: 4,
}

OPENSIM_WORKLOAD_METRICS: tuple[tuple[str, str, str], ...] = (
    ("loginDurationMs", "ms", "lower_is_better"),
    ("streamSettleDurationMs", "ms", "lower_is_better"),
    ("primGeometryBuildMs", "ms", "lower_is_better"),
    ("textureDecodeTotalMs", "ms", "lower_is_better"),
    ("meshDecodeTotalMs", "ms", "lower_is_better"),
    ("sculptDecodeTotalMs", "ms", "lower_is_better"),
    ("teleportAvgDurationMs", "ms", "lower_is_better"),
    ("heapDeltaMb", "MiB", "lower_is_better"),
)


def _is_ci_environment() -> bool:
    return (
        os.environ.get("CI", "").strip().lower() in ("1", "true", "yes")
        or os.environ.get("GITHUB_ACTIONS", "").strip().lower() == "true"
    )


def _merge_unit_floors(raw: Any) -> dict[str, float]:
    merged = dict(DEFAULT_MIN_DELTA_ABS_BY_UNIT)
    if isinstance(raw, dict):
        for unit, val in raw.items():
            if isinstance(unit, str) and isinstance(val, (int, float)) and not isinstance(val, bool) and math.isfinite(float(val)):
                merged[unit] = max(0.0, float(val))
    return merged


def resolve_noise_floor(
    base_value: float,
    unit: str,
    *,
    metric_override: float | None = None,
    default_min_abs: float = DEFAULT_MIN_DELTA_ABS,
    min_delta_abs_by_unit: dict[str, float] | None = None,
    min_delta_rel_cap: float = DEFAULT_MIN_DELTA_REL_CAP,
) -> float:
    """Resolve the effective absolute noise floor for a metric.

    Per-metric ``minDeltaAbs`` overrides are honoured verbatim. Otherwise, a
    unit-aware floor from ``minDeltaAbsByUnit`` (falling back to
    ``default_min_abs``) is capped by ``abs(base_value) * min_delta_rel_cap``
    when ``base_value != 0`` so small metrics are never blinded past the soft
    warning threshold.
    """
    if metric_override is not None:
        return max(0.0, float(metric_override))
    unit_map = min_delta_abs_by_unit if min_delta_abs_by_unit is not None else DEFAULT_MIN_DELTA_ABS_BY_UNIT
    unit_floor = max(0.0, float(unit_map.get(unit, default_min_abs)))
    if base_value != 0.0 and min_delta_rel_cap > 0.0:
        return min(unit_floor, abs(base_value) * min_delta_rel_cap)
    return unit_floor


def _raw_delta_pct(actual: float, baseline: float) -> float:
    if baseline != 0.0:
        return ((actual - baseline) / abs(baseline)) * 100.0
    if actual == 0.0:
        return 0.0
    return 100.0 if actual > 0.0 else -100.0


def _merge_status(current: str, candidate: str) -> str:
    if _STATUS_SEVERITY.get(candidate, 0) > _STATUS_SEVERITY.get(current, 0):
        return candidate
    return current


def _is_opensim_workload_report(payload: Any) -> bool:
    return (
        isinstance(payload, dict)
        and isinstance(payload.get("profile"), str)
        and bool(payload["profile"].strip())
        and any(metric in payload for metric, _, _ in OPENSIM_WORKLOAD_METRICS)
    )


def _extract_opensim_workload_cases(payload: dict[str, Any]) -> list[dict[str, Any]]:
    profile = str(payload.get("profile") or "").strip()
    if not profile:
        raise ValueError("OpenSim workload report missing non-empty 'profile' field")
    commit = payload.get("commit") if isinstance(payload.get("commit"), dict) else None
    cases: list[dict[str, Any]] = []
    for metric_name, unit, direction in OPENSIM_WORKLOAD_METRICS:
        if metric_name not in payload:
            continue
        raw_val = payload[metric_name]
        if not isinstance(raw_val, (int, float)) or isinstance(raw_val, bool) or not math.isfinite(float(raw_val)):
            raise ValueError(f"OpenSim workload report {profile}::{metric_name} has invalid numeric value {raw_val!r}")
        val = float(raw_val)
        cases.append(
            _normalize_case(
                {
                    "suite": profile,
                    "metric": metric_name,
                    "unit": unit,
                    "direction": direction,
                    "sampleCount": 1,
                    "median": val,
                    "p95": val,
                    "min": val,
                    "max": val,
                },
                fallback_suite=profile,
                fallback_commit=commit,
            )
        )
    return cases


def escape_annotation_value(value: str) -> str:
    return (
        value.replace("%", "%25")
        .replace("\r", "%0D")
        .replace("\n", "%0A")
    )


def escape_annotation_property(value: str) -> str:
    return (
        escape_annotation_value(value)
        .replace(":", "%3A")
        .replace(",", "%2C")
    )


def discover_json_files(results_paths: Any) -> list[str]:
    if isinstance(results_paths, (str, os.PathLike)):
        entries = [os.fspath(results_paths)]
    else:
        entries = [os.fspath(p) for p in (results_paths or []) if p]

    seen: dict[str, str] = {}
    for entry in entries:
        candidates: list[str] = []
        if os.path.isdir(entry):
            candidates = glob.glob(os.path.join(entry, "**", "*.json"), recursive=True)
        elif os.path.isfile(entry):
            candidates = [entry]
        else:
            for match in glob.glob(entry, recursive=True):
                if os.path.isdir(match):
                    candidates.extend(glob.glob(os.path.join(match, "**", "*.json"), recursive=True))
                elif os.path.isfile(match):
                    candidates.append(match)

        for path in candidates:
            if not os.path.isfile(path):
                continue
            key = os.path.abspath(path)
            if key not in seen:
                seen[key] = os.path.normpath(path)

    return sorted(seen.values())


def _normalize_case(raw: Any, fallback_suite: str = "", fallback_commit: dict[str, Any] | None = None) -> dict[str, Any]:
    if not isinstance(raw, dict):
        raise ValueError("Benchmark case entry must be a JSON object")

    suite = str(raw.get("suite") or fallback_suite or "").strip()
    metric = str(raw.get("metric") or "").strip()
    unit = str(raw.get("unit") or "").strip()
    direction = str(raw.get("direction") or "lower_is_better").strip()
    if not suite:
        raise ValueError("Benchmark case missing required 'suite' field")
    if not metric:
        raise ValueError(f"Benchmark case in suite {suite!r} missing required 'metric' field")
    if not unit:
        raise ValueError(f"Benchmark case {suite}::{metric} missing required 'unit' field")
    if direction not in ("lower_is_better", "higher_is_better"):
        raise ValueError(f"Benchmark case {suite}::{metric} has invalid direction {direction!r}")

    sample_count = raw.get("sampleCount")
    if not isinstance(sample_count, int) or isinstance(sample_count, bool) or sample_count < 1:
        raise ValueError(f"Benchmark case {suite}::{metric} has invalid sampleCount {sample_count!r}")

    median = raw.get("median")
    p95 = raw.get("p95")
    if not isinstance(median, (int, float)) or isinstance(median, bool) or not math.isfinite(float(median)):
        raise ValueError(f"Benchmark case {suite}::{metric} has invalid median {median!r}")
    if not isinstance(p95, (int, float)) or isinstance(p95, bool) or not math.isfinite(float(p95)):
        raise ValueError(f"Benchmark case {suite}::{metric} has invalid p95 {p95!r}")

    commit = raw.get("commit") if isinstance(raw.get("commit"), dict) else (fallback_commit or {})
    return {
        "key": f"{suite}::{metric}",
        "suite": suite,
        "metric": metric,
        "unit": unit,
        "direction": direction,
        "sampleCount": int(sample_count),
        "median": float(median),
        "p95": float(p95),
        "min": float(raw["min"]) if isinstance(raw.get("min"), (int, float)) and not isinstance(raw.get("min"), bool) else float(median),
        "max": float(raw["max"]) if isinstance(raw.get("max"), (int, float)) and not isinstance(raw.get("max"), bool) else float(p95),
        "commit": {
            "sha": str(commit.get("sha") or "unknown"),
            "ref": str(commit.get("ref") or "unknown"),
            "timestampUtc": str(commit.get("timestampUtc") or ""),
        },
    }


MACROBENCHMARK_TIMING_METRICS = (
    "timeToInitialDisplayMs",
    "timeToFullDisplayMs",
)
MACROBENCHMARK_SAMPLED_METRICS = (
    "frameDurationCpuMs",
    "frameOverrunMs",
)
MACROBENCHMARK_PERCENTILES = ("P50", "P95", "P99")


def _finite_float(value: Any, context: str) -> float:
    if not isinstance(value, (int, float)) or isinstance(value, bool) or not math.isfinite(float(value)):
        raise ValueError(f"{context} has invalid numeric value {value!r}")
    return float(value)


def _percentile(values: list[float], pct: float) -> float:
    ordered = sorted(values)
    if len(ordered) == 1:
        return ordered[0]
    rank = (pct / 100.0) * (len(ordered) - 1)
    low = math.floor(rank)
    high = math.ceil(rank)
    if low == high:
        return ordered[low]
    weight = rank - low
    return ordered[low] + (ordered[high] - ordered[low]) * weight


def _flatten_numeric_runs(raw_runs: Any) -> list[float]:
    values: list[float] = []
    if not isinstance(raw_runs, list):
        return values
    for item in raw_runs:
        if isinstance(item, list):
            for sub in item:
                if isinstance(sub, (int, float)) and not isinstance(sub, bool) and math.isfinite(float(sub)):
                    values.append(float(sub))
        elif isinstance(item, (int, float)) and not isinstance(item, bool) and math.isfinite(float(item)):
            values.append(float(item))
    return values


def _parse_macrobenchmark_payload(payload: dict[str, Any]) -> list[dict[str, Any]]:
    """Parse an AndroidX Macrobenchmark benchmarkData.json payload into normalized records."""
    raw_benchmarks = payload.get("benchmarks")
    if not isinstance(raw_benchmarks, list):
        raise ValueError("Macrobenchmark payload missing 'benchmarks' list")

    commit_meta = {
        "sha": os.environ.get("GITHUB_SHA", "unknown") or "unknown",
        "ref": os.environ.get("GITHUB_REF_NAME", "unknown") or "unknown",
        "timestampUtc": "",
    }
    records: list[dict[str, Any]] = []

    for idx, entry in enumerate(raw_benchmarks):
        if not isinstance(entry, dict):
            raise ValueError(f"Macrobenchmark entry at index {idx} must be a JSON object")

        raw_class = str(entry.get("className") or "").strip()
        suite = raw_class.rsplit(".", 1)[-1] if raw_class else "Macrobenchmark"
        test_name = str(entry.get("name") or "").strip()
        if not test_name:
            raise ValueError(f"Macrobenchmark entry in {suite!r} missing required 'name' field")

        params = entry.get("params")
        if isinstance(params, dict) and params:
            param_suffix = ",".join(f"{k}={params[k]}" for k in sorted(params.keys()))
            if param_suffix not in test_name:
                test_name = f"{test_name}[{param_suffix}]"

        repeat_iterations = entry.get("repeatIterations")
        fallback_samples = (
            int(repeat_iterations)
            if isinstance(repeat_iterations, int) and not isinstance(repeat_iterations, bool) and repeat_iterations >= 1
            else 1
        )

        metrics_map = entry.get("metrics")
        if isinstance(metrics_map, dict):
            for metric_name in MACROBENCHMARK_TIMING_METRICS:
                raw_metric = metrics_map.get(metric_name)
                if raw_metric is None:
                    continue
                if not isinstance(raw_metric, dict):
                    raise ValueError(f"Macrobenchmark {suite}::{test_name}.{metric_name} must be a JSON object")
                runs = _flatten_numeric_runs(raw_metric.get("runs"))
                median = (
                    _finite_float(raw_metric["median"], f"{suite}::{test_name}.{metric_name}.median")
                    if "median" in raw_metric
                    else (_percentile(runs, 50.0) if runs else _finite_float(None, f"{suite}::{test_name}.{metric_name}.median"))
                )
                min_val = (
                    _finite_float(raw_metric["minimum"], f"{suite}::{test_name}.{metric_name}.minimum")
                    if "minimum" in raw_metric
                    else (min(runs) if runs else median)
                )
                max_val = (
                    _finite_float(raw_metric["maximum"], f"{suite}::{test_name}.{metric_name}.maximum")
                    if "maximum" in raw_metric
                    else (max(runs) if runs else median)
                )
                p95_val = _percentile(runs, 95.0) if runs else max_val
                sample_count = len(runs) if runs else fallback_samples
                full_metric = f"{test_name}.{metric_name}"
                records.append({
                    "key": f"{suite}::{full_metric}",
                    "suite": suite,
                    "metric": full_metric,
                    "unit": "ms",
                    "direction": "lower_is_better",
                    "sampleCount": sample_count,
                    "median": median,
                    "p95": p95_val,
                    "min": min_val,
                    "max": max_val,
                    "commit": dict(commit_meta),
                })

        sampled_map = entry.get("sampledMetrics")
        if isinstance(sampled_map, dict):
            for metric_name in MACROBENCHMARK_SAMPLED_METRICS:
                raw_metric = sampled_map.get(metric_name)
                if raw_metric is None:
                    continue
                if not isinstance(raw_metric, dict):
                    raise ValueError(f"Macrobenchmark {suite}::{test_name}.{metric_name} must be a JSON object")
                runs = _flatten_numeric_runs(raw_metric.get("runs"))
                sample_count = len(runs) if runs else fallback_samples
                p50_val = (
                    _finite_float(raw_metric["P50"], f"{suite}::{test_name}.{metric_name}.P50")
                    if "P50" in raw_metric
                    else None
                )
                p95_val = (
                    _finite_float(raw_metric["P95"], f"{suite}::{test_name}.{metric_name}.P95")
                    if "P95" in raw_metric
                    else None
                )
                min_val = min(runs) if runs else (p50_val if p50_val is not None else 0.0)
                max_val = max(runs) if runs else (p95_val if p95_val is not None else min_val)

                for pct_key in MACROBENCHMARK_PERCENTILES:
                    if pct_key not in raw_metric:
                        continue
                    pct_val = _finite_float(
                        raw_metric[pct_key],
                        f"{suite}::{test_name}.{metric_name}.{pct_key}",
                    )
                    full_metric = f"{test_name}.{metric_name}.{pct_key}"
                    records.append({
                        "key": f"{suite}::{full_metric}",
                        "suite": suite,
                        "metric": full_metric,
                        "unit": "ms",
                        "direction": "lower_is_better",
                        "sampleCount": sample_count,
                        "median": pct_val,
                        "p95": p95_val if (pct_key == "P50" and p95_val is not None) else pct_val,
                        "min": min_val,
                        "max": max_val,
                        "commit": dict(commit_meta),
                    })

    if not records:
        raise ValueError("Macrobenchmark JSON contained no supported startup or frame-timing metrics")
    return records


def parse_benchmark_reports(results_paths: Any) -> tuple[dict[str, dict[str, Any]], list[dict[str, str]], int]:
    """Parse JSON benchmark reports and return (records_by_key, parse_errors, file_count)."""
    json_files = discover_json_files(results_paths)
    records: dict[str, dict[str, Any]] = {}
    parse_errors: list[dict[str, str]] = []

    for path in json_files:
        try:
            with open(path, encoding="utf-8") as fh:
                payload = json.load(fh)
        except (OSError, json.JSONDecodeError) as exc:
            parse_errors.append({
                "file": path,
                "message": f"Failed to parse benchmark JSON: {exc}",
            })
            continue

        try:
            extracted: list[dict[str, Any]] = []
            if isinstance(payload, list):
                for item in payload:
                    extracted.append(_normalize_case(item))
            elif isinstance(payload, dict) and isinstance(payload.get("cases"), list):
                fallback_suite = str(payload.get("suite") or "").strip()
                fallback_commit = payload.get("commit") if isinstance(payload.get("commit"), dict) else None
                for item in payload["cases"]:
                    extracted.append(_normalize_case(item, fallback_suite=fallback_suite, fallback_commit=fallback_commit))
            elif isinstance(payload, dict) and isinstance(payload.get("benchmarks"), list):
                extracted.extend(_parse_macrobenchmark_payload(payload))
            elif isinstance(payload, dict) and "metric" in payload:
                extracted.append(_normalize_case(payload))
            elif _is_opensim_workload_report(payload):
                extracted.extend(_extract_opensim_workload_cases(payload))
            else:
                raise ValueError(
                    "Unsupported benchmark JSON structure (expected envelope with 'cases', "
                    "AndroidX Macrobenchmark 'benchmarks' list, list, single record, or OpenSim workload report)"
                )

            for rec in extracted:
                records[rec["key"]] = rec
        except ValueError as exc:
            parse_errors.append({
                "file": path,
                "message": str(exc),
            })

    return records, parse_errors, len(json_files)


def _require_finite_number(value: Any, label: str, *, non_negative: bool = False) -> float:
    if not isinstance(value, (int, float)) or isinstance(value, bool) or not math.isfinite(float(value)):
        raise ValueError(f"{label} must be a finite number (got {value!r})")
    num = float(value)
    if non_negative and num < 0.0:
        raise ValueError(f"{label} must be non-negative (got {value!r})")
    return num


def validate_baseline_document(data: Any, source: str = "<baseline>") -> dict[str, Any]:
    """Strictly validate a benchmark baseline JSON document and return it."""
    if not isinstance(data, dict):
        raise ValueError(f"Baseline file {source!r} must be a JSON object")

    schema_version = data.get("schemaVersion")
    if not isinstance(schema_version, int) or isinstance(schema_version, bool) or schema_version != SCHEMA_VERSION:
        raise ValueError(
            f"Baseline file {source!r} has unsupported schemaVersion {schema_version!r} "
            f"(expected {SCHEMA_VERSION})"
        )

    defaults = data.get("defaults")
    if not isinstance(defaults, dict):
        raise ValueError(f"Baseline file {source!r} must contain a 'defaults' JSON object")

    default_soft = _require_finite_number(
        defaults.get("softThresholdPct"),
        f"Baseline file {source!r} defaults.softThresholdPct",
        non_negative=True,
    )
    default_hard = _require_finite_number(
        defaults.get("hardThresholdPct"),
        f"Baseline file {source!r} defaults.hardThresholdPct",
        non_negative=True,
    )
    _require_finite_number(
        defaults.get("minDeltaAbs"),
        f"Baseline file {source!r} defaults.minDeltaAbs",
        non_negative=True,
    )
    if default_soft > default_hard:
        raise ValueError(
            f"Baseline file {source!r} defaults.softThresholdPct ({default_soft}) "
            f"must be <= defaults.hardThresholdPct ({default_hard})"
        )

    default_p95_soft = DEFAULT_P95_SOFT_THRESHOLD_PCT
    if "p95SoftThresholdPct" in defaults:
        default_p95_soft = _require_finite_number(
            defaults["p95SoftThresholdPct"],
            f"Baseline file {source!r} defaults.p95SoftThresholdPct",
            non_negative=True,
        )
    default_p95_hard = DEFAULT_P95_HARD_THRESHOLD_PCT
    if "p95HardThresholdPct" in defaults:
        default_p95_hard = _require_finite_number(
            defaults["p95HardThresholdPct"],
            f"Baseline file {source!r} defaults.p95HardThresholdPct",
            non_negative=True,
        )
    if default_p95_soft > default_p95_hard:
        raise ValueError(
            f"Baseline file {source!r} defaults.p95SoftThresholdPct ({default_p95_soft}) "
            f"must be <= defaults.p95HardThresholdPct ({default_p95_hard})"
        )
    if "minDeltaRelCap" in defaults:
        _require_finite_number(
            defaults["minDeltaRelCap"],
            f"Baseline file {source!r} defaults.minDeltaRelCap",
            non_negative=True,
        )
    if "minDeltaAbsByUnit" in defaults:
        unit_floors_raw = defaults["minDeltaAbsByUnit"]
        if not isinstance(unit_floors_raw, dict):
            raise ValueError(
                f"Baseline file {source!r} defaults.minDeltaAbsByUnit must be a JSON object"
            )
        for unit_key, floor_val in unit_floors_raw.items():
            if not isinstance(unit_key, str) or not unit_key.strip():
                raise ValueError(
                    f"Baseline file {source!r} defaults.minDeltaAbsByUnit contains invalid unit key {unit_key!r}"
                )
            _require_finite_number(
                floor_val,
                f"Baseline file {source!r} defaults.minDeltaAbsByUnit[{unit_key!r}]",
                non_negative=True,
            )
    if "minSamples" in defaults:
        default_min_samples = defaults["minSamples"]
        if not isinstance(default_min_samples, int) or isinstance(default_min_samples, bool) or default_min_samples < 1:
            raise ValueError(
                f"Baseline file {source!r} defaults.minSamples has invalid value {default_min_samples!r} "
                "(expected positive integer)"
            )

    benchmarks = data.get("benchmarks")
    if not isinstance(benchmarks, dict) or not benchmarks:
        raise ValueError(
            f"Baseline file {source!r} must contain a non-empty 'benchmarks' mapping"
        )

    for key, entry in benchmarks.items():
        if not isinstance(key, str) or not key.strip():
            raise ValueError(f"Baseline file {source!r} contains an invalid benchmark key {key!r}")
        if not isinstance(entry, dict):
            raise ValueError(f"Baseline entry {key!r} in {source!r} must be a JSON object")

        suite = entry.get("suite")
        metric = entry.get("metric")
        unit = entry.get("unit")
        direction = entry.get("direction")

        if not isinstance(suite, str) or not suite.strip():
            raise ValueError(f"Baseline entry {key!r} missing required non-empty string 'suite'")
        if not isinstance(metric, str) or not metric.strip():
            raise ValueError(f"Baseline entry {key!r} missing required non-empty string 'metric'")
        expected_key = f"{suite.strip()}::{metric.strip()}"
        if key != expected_key:
            raise ValueError(
                f"Baseline entry key {key!r} does not match suite::metric ({expected_key!r})"
            )
        if not isinstance(unit, str) or not unit.strip():
            raise ValueError(f"Baseline entry {key!r} missing required non-empty string 'unit'")
        if not isinstance(direction, str) or direction not in ("lower_is_better", "higher_is_better"):
            raise ValueError(
                f"Baseline entry {key!r} has invalid direction {direction!r} "
                "(expected 'lower_is_better' or 'higher_is_better')"
            )

        sample_count = entry.get("sampleCount")
        if not isinstance(sample_count, int) or isinstance(sample_count, bool) or sample_count < 1:
            raise ValueError(
                f"Baseline entry {key!r} has invalid sampleCount {sample_count!r} "
                "(expected positive integer)"
            )

        _require_finite_number(entry.get("median"), f"Baseline entry {key!r} median")
        _require_finite_number(entry.get("p95"), f"Baseline entry {key!r} p95")

        entry_soft = default_soft
        if "softThresholdPct" in entry:
            entry_soft = _require_finite_number(
                entry["softThresholdPct"],
                f"Baseline entry {key!r} softThresholdPct",
                non_negative=True,
            )
        entry_hard = default_hard
        if "hardThresholdPct" in entry:
            entry_hard = _require_finite_number(
                entry["hardThresholdPct"],
                f"Baseline entry {key!r} hardThresholdPct",
                non_negative=True,
            )
        if "minDeltaAbs" in entry:
            _require_finite_number(
                entry["minDeltaAbs"],
                f"Baseline entry {key!r} minDeltaAbs",
                non_negative=True,
            )
        if entry_soft > entry_hard:
            raise ValueError(
                f"Baseline entry {key!r} softThresholdPct ({entry_soft}) "
                f"must be <= hardThresholdPct ({entry_hard})"
            )

        entry_p95_soft = default_p95_soft
        if "p95SoftThresholdPct" in entry:
            entry_p95_soft = _require_finite_number(
                entry["p95SoftThresholdPct"],
                f"Baseline entry {key!r} p95SoftThresholdPct",
                non_negative=True,
            )
        entry_p95_hard = default_p95_hard
        if "p95HardThresholdPct" in entry:
            entry_p95_hard = _require_finite_number(
                entry["p95HardThresholdPct"],
                f"Baseline entry {key!r} p95HardThresholdPct",
                non_negative=True,
            )
        if entry_p95_soft > entry_p95_hard:
            raise ValueError(
                f"Baseline entry {key!r} p95SoftThresholdPct ({entry_p95_soft}) "
                f"must be <= p95HardThresholdPct ({entry_p95_hard})"
            )
        if "minSamples" in entry:
            entry_min_samples = entry["minSamples"]
            if not isinstance(entry_min_samples, int) or isinstance(entry_min_samples, bool) or entry_min_samples < 1:
                raise ValueError(
                    f"Baseline entry {key!r} has invalid minSamples {entry_min_samples!r} "
                    "(expected positive integer)"
                )

    return data


def load_baseline(baseline_path: str | None) -> dict[str, Any] | None:
    if not baseline_path:
        return None
    if not os.path.isfile(baseline_path):
        raise FileNotFoundError(f"Baseline file not found: {baseline_path}")
    with open(baseline_path, encoding="utf-8") as fh:
        data = json.load(fh)
    return validate_baseline_document(data, source=baseline_path)


def compute_regression_pct(actual: float, baseline: float, direction: str) -> float:
    """Return regression percentage (positive = worse, negative = better)."""
    if baseline == 0.0:
        if actual == 0.0:
            return 0.0
        if direction == "higher_is_better":
            return 100.0 if actual < 0.0 else -100.0
        return 100.0 if actual > 0.0 else -100.0

    if direction == "higher_is_better":
        return ((baseline - actual) / abs(baseline)) * 100.0
    return ((actual - baseline) / abs(baseline)) * 100.0


def compare_against_baseline(
    records: dict[str, dict[str, Any]],
    baseline: dict[str, Any] | None,
    *,
    soft_threshold_pct: float | None = None,
    hard_threshold_pct: float | None = None,
    p95_soft_threshold_pct: float | None = None,
    p95_hard_threshold_pct: float | None = None,
    min_delta_abs: float | None = None,
    min_delta_rel_cap: float | None = None,
    min_samples: int | None = None,
    in_ci: bool | None = None,
    tier: str | None = None,
    suites: list[str] | set[str] | None = None,
) -> dict[str, Any]:
    """Compare measured benchmark records against a baseline with two-tier median and p95 thresholds."""
    defaults = baseline.get("defaults", {}) if isinstance(baseline, dict) else {}
    default_soft = (
        float(soft_threshold_pct)
        if soft_threshold_pct is not None
        else float(defaults.get("softThresholdPct", DEFAULT_SOFT_THRESHOLD_PCT))
    )
    default_hard = (
        float(hard_threshold_pct)
        if hard_threshold_pct is not None
        else float(defaults.get("hardThresholdPct", DEFAULT_HARD_THRESHOLD_PCT))
    )
    default_p95_soft = (
        float(p95_soft_threshold_pct)
        if p95_soft_threshold_pct is not None
        else float(defaults.get("p95SoftThresholdPct", DEFAULT_P95_SOFT_THRESHOLD_PCT))
    )
    default_p95_hard = (
        float(p95_hard_threshold_pct)
        if p95_hard_threshold_pct is not None
        else float(defaults.get("p95HardThresholdPct", DEFAULT_P95_HARD_THRESHOLD_PCT))
    )
    default_min_abs = (
        float(min_delta_abs)
        if min_delta_abs is not None
        else float(defaults.get("minDeltaAbs", DEFAULT_MIN_DELTA_ABS))
    )
    default_min_rel_cap = (
        float(min_delta_rel_cap)
        if min_delta_rel_cap is not None
        else float(defaults.get("minDeltaRelCap", DEFAULT_MIN_DELTA_REL_CAP))
    )
    default_min_samples = (
        int(min_samples)
        if min_samples is not None
        else int(defaults.get("minSamples", DEFAULT_MIN_SAMPLES))
    )
    unit_floors = _merge_unit_floors(defaults.get("minDeltaAbsByUnit"))
    if min_delta_abs is not None:
        # Explicit CLI override replaces fallback floor; keep unit map capped by it if lower.
        unit_floors = {u: float(min_delta_abs) for u in unit_floors}

    ci_active = _is_ci_environment() if in_ci is None else bool(in_ci)

    suite_filter = {s.strip() for s in (suites or []) if str(s).strip()}

    baseline_map: dict[str, dict[str, Any]] = {}
    if isinstance(baseline, dict) and isinstance(baseline.get("benchmarks"), dict):
        for key, entry in baseline["benchmarks"].items():
            if suite_filter:
                entry_suite = str(entry.get("suite") or key.split("::", 1)[0]) if isinstance(entry, dict) else key.split("::", 1)[0]
                if entry_suite not in suite_filter:
                    continue
            baseline_map[key] = entry

    filtered_records = (
        {key: rec for key, rec in records.items() if rec["suite"] in suite_filter}
        if suite_filter
        else records
    )

    all_keys = sorted(set(filtered_records.keys()) | set(baseline_map.keys()))
    rows: list[dict[str, Any]] = []
    warnings: list[dict[str, str]] = []
    failures: list[dict[str, str]] = []

    if ci_active and isinstance(baseline, dict) and isinstance(baseline.get("commit"), dict):
        commit_info = baseline["commit"]
        sha_val = str(commit_info.get("sha") or "").strip().lower()
        ref_val = str(commit_info.get("ref") or "").strip().lower()
        if sha_val == "local" or ref_val == "local":
            warnings.append({
                "key": "benchmark_baseline",
                "kind": "local_baseline",
                "message": (
                    f"Committed benchmark baseline has local commit metadata "
                    f"(sha={commit_info.get('sha')!r}, ref={commit_info.get('ref')!r}); "
                    f"refresh from an ubuntu-latest CI run via benchmark-baseline-refresh.yml."
                ),
            })

    for key in all_keys:
        rec = filtered_records.get(key)
        base = baseline_map.get(key)

        if rec is None and base is not None:
            if tier == "pr" and str(base.get("tier") or "").strip().lower() == "full":
                continue
            suite = str(base.get("suite") or key.split("::", 1)[0])
            metric = str(base.get("metric") or (key.split("::", 1)[1] if "::" in key else key))
            unit = str(base.get("unit") or "")
            direction = str(base.get("direction") or "lower_is_better")
            base_median = float(base.get("median", 0.0))
            base_p95 = float(base["p95"]) if isinstance(base.get("p95"), (int, float)) and not isinstance(base.get("p95"), bool) else None
            msg = f"Expected benchmark case {key} (baseline={base_median:.4f} {unit}) was missing from this run."
            rows.append({
                "key": key,
                "suite": suite,
                "metric": metric,
                "unit": unit,
                "direction": direction,
                "sampleCount": 0,
                "baselineMedian": base_median,
                "actualMedian": None,
                "baselineP95": base_p95,
                "actualP95": None,
                "deltaPct": None,
                "p95DeltaPct": None,
                "status": STATUS_MISSING,
                "softThresholdPct": float(base.get("softThresholdPct", default_soft)),
                "hardThresholdPct": float(base.get("hardThresholdPct", default_hard)),
                "p95SoftThresholdPct": float(base.get("p95SoftThresholdPct", default_p95_soft)),
                "p95HardThresholdPct": float(base.get("p95HardThresholdPct", default_p95_hard)),
            })
            failures.append({"key": key, "kind": "missing", "message": msg})
            continue

        assert rec is not None
        if base is None:
            new_status = STATUS_NEW
            if rec["sampleCount"] < default_min_samples:
                new_status = STATUS_WARN
                warnings.append({
                    "key": key,
                    "kind": "insufficient_samples",
                    "message": (
                        f"Insufficient sample count in {key}: sampleCount={rec['sampleCount']} "
                        f"< minSamples={default_min_samples} (median and p95 are unreliable)."
                    ),
                })
            rows.append({
                "key": key,
                "suite": rec["suite"],
                "metric": rec["metric"],
                "unit": rec["unit"],
                "direction": rec["direction"],
                "sampleCount": rec["sampleCount"],
                "baselineMedian": None,
                "actualMedian": rec["median"],
                "baselineP95": None,
                "actualP95": rec["p95"],
                "deltaPct": None,
                "p95DeltaPct": None,
                "status": new_status,
                "softThresholdPct": default_soft,
                "hardThresholdPct": default_hard,
                "p95SoftThresholdPct": default_p95_soft,
                "p95HardThresholdPct": default_p95_hard,
            })
            continue

        base_median = float(base.get("median", 0.0))
        base_p95_raw = base.get("p95")
        base_p95 = (
            float(base_p95_raw)
            if isinstance(base_p95_raw, (int, float))
            and not isinstance(base_p95_raw, bool)
            and math.isfinite(float(base_p95_raw))
            else None
        )
        direction = str(base.get("direction") or rec["direction"] or "lower_is_better")
        soft_pct = float(base.get("softThresholdPct", default_soft))
        hard_pct = float(base.get("hardThresholdPct", default_hard))
        p95_soft_pct = float(base.get("p95SoftThresholdPct", default_p95_soft))
        p95_hard_pct = float(base.get("p95HardThresholdPct", default_p95_hard))
        metric_min_samples = int(base.get("minSamples", default_min_samples))
        metric_min_abs_override = float(base["minDeltaAbs"]) if "minDeltaAbs" in base else None

        median_noise_floor = resolve_noise_floor(
            base_median,
            rec["unit"],
            metric_override=metric_min_abs_override,
            default_min_abs=default_min_abs,
            min_delta_abs_by_unit=unit_floors,
            min_delta_rel_cap=default_min_rel_cap,
        )

        actual_median = rec["median"]
        abs_diff = abs(actual_median - base_median)
        regression_pct = compute_regression_pct(actual_median, base_median, direction)
        raw_delta_pct = _raw_delta_pct(actual_median, base_median)

        if abs_diff < median_noise_floor:
            status = STATUS_OK
        elif regression_pct >= hard_pct:
            status = STATUS_FAIL
            failures.append({
                "key": key,
                "kind": "regression",
                "message": (
                    f"Hard regression in {key}: median={actual_median:.4f} {rec['unit']} "
                    f"vs baseline={base_median:.4f} {rec['unit']} "
                    f"({regression_pct:+.1f}% regression, hard threshold={hard_pct:.1f}%)."
                ),
            })
        elif regression_pct >= soft_pct:
            status = STATUS_WARN
            warnings.append({
                "key": key,
                "kind": "soft_regression",
                "message": (
                    f"Soft regression in {key}: median={actual_median:.4f} {rec['unit']} "
                    f"vs baseline={base_median:.4f} {rec['unit']} "
                    f"({regression_pct:+.1f}% regression, soft threshold={soft_pct:.1f}%)."
                ),
            })
        elif regression_pct <= -soft_pct:
            status = STATUS_IMPROVED
        else:
            status = STATUS_OK

        actual_p95 = rec["p95"]
        p95_delta_pct: float | None = None
        p95_regression_pct: float | None = None
        if base_p95 is not None:
            p95_noise_floor = resolve_noise_floor(
                base_p95,
                rec["unit"],
                metric_override=metric_min_abs_override,
                default_min_abs=default_min_abs,
                min_delta_abs_by_unit=unit_floors,
                min_delta_rel_cap=default_min_rel_cap,
            )
            p95_abs_diff = abs(actual_p95 - base_p95)
            p95_regression_pct = compute_regression_pct(actual_p95, base_p95, direction)
            p95_delta_pct = _raw_delta_pct(actual_p95, base_p95)
            if p95_abs_diff >= p95_noise_floor:
                if p95_regression_pct >= p95_hard_pct:
                    status = _merge_status(status, STATUS_FAIL)
                    failures.append({
                        "key": key,
                        "kind": "p95_regression",
                        "message": (
                            f"Hard p95 regression in {key}: p95={actual_p95:.4f} {rec['unit']} "
                            f"vs baseline p95={base_p95:.4f} {rec['unit']} "
                            f"({p95_regression_pct:+.1f}% regression, hard threshold={p95_hard_pct:.1f}%)."
                        ),
                    })
                elif p95_regression_pct >= p95_soft_pct:
                    status = _merge_status(status, STATUS_WARN)
                    warnings.append({
                        "key": key,
                        "kind": "p95_soft_regression",
                        "message": (
                            f"Soft p95 regression in {key}: p95={actual_p95:.4f} {rec['unit']} "
                            f"vs baseline p95={base_p95:.4f} {rec['unit']} "
                            f"({p95_regression_pct:+.1f}% regression, soft threshold={p95_soft_pct:.1f}%)."
                        ),
                    })

        if rec["sampleCount"] < metric_min_samples:
            status = _merge_status(status, STATUS_WARN)
            warnings.append({
                "key": key,
                "kind": "insufficient_samples",
                "message": (
                    f"Insufficient sample count in {key}: sampleCount={rec['sampleCount']} "
                    f"< minSamples={metric_min_samples} (median and p95 are unreliable)."
                ),
            })

        rows.append({
            "key": key,
            "suite": rec["suite"],
            "metric": rec["metric"],
            "unit": rec["unit"],
            "direction": direction,
            "sampleCount": rec["sampleCount"],
            "baselineMedian": base_median,
            "actualMedian": actual_median,
            "baselineP95": base_p95,
            "actualP95": actual_p95,
            "deltaPct": raw_delta_pct,
            "regressionPct": regression_pct,
            "p95DeltaPct": p95_delta_pct,
            "p95RegressionPct": p95_regression_pct,
            "effectiveNoiseFloor": median_noise_floor,
            "status": status,
            "softThresholdPct": soft_pct,
            "hardThresholdPct": hard_pct,
            "p95SoftThresholdPct": p95_soft_pct,
            "p95HardThresholdPct": p95_hard_pct,
        })

    return {
        "rows": rows,
        "warnings": warnings,
        "failures": failures,
        "defaults": {
            "softThresholdPct": default_soft,
            "hardThresholdPct": default_hard,
            "p95SoftThresholdPct": default_p95_soft,
            "p95HardThresholdPct": default_p95_hard,
            "minDeltaAbs": default_min_abs,
            "minDeltaRelCap": default_min_rel_cap,
            "minDeltaAbsByUnit": unit_floors,
            "minSamples": default_min_samples,
        },
    }


def build_baseline_document(
    records: dict[str, dict[str, Any]],
    existing_baseline: dict[str, Any] | None = None,
    *,
    soft_threshold_pct: float | None = None,
    hard_threshold_pct: float | None = None,
    p95_soft_threshold_pct: float | None = None,
    p95_hard_threshold_pct: float | None = None,
    min_delta_abs: float | None = None,
    min_delta_rel_cap: float | None = None,
    min_samples: int | None = None,
) -> dict[str, Any]:
    existing_defaults = existing_baseline.get("defaults", {}) if isinstance(existing_baseline, dict) else {}
    existing_benchmarks = existing_baseline.get("benchmarks", {}) if isinstance(existing_baseline, dict) else {}

    defaults = {
        "softThresholdPct": float(
            soft_threshold_pct
            if soft_threshold_pct is not None
            else existing_defaults.get("softThresholdPct", DEFAULT_SOFT_THRESHOLD_PCT)
        ),
        "hardThresholdPct": float(
            hard_threshold_pct
            if hard_threshold_pct is not None
            else existing_defaults.get("hardThresholdPct", DEFAULT_HARD_THRESHOLD_PCT)
        ),
        "p95SoftThresholdPct": float(
            p95_soft_threshold_pct
            if p95_soft_threshold_pct is not None
            else existing_defaults.get("p95SoftThresholdPct", DEFAULT_P95_SOFT_THRESHOLD_PCT)
        ),
        "p95HardThresholdPct": float(
            p95_hard_threshold_pct
            if p95_hard_threshold_pct is not None
            else existing_defaults.get("p95HardThresholdPct", DEFAULT_P95_HARD_THRESHOLD_PCT)
        ),
        "minDeltaAbs": float(
            min_delta_abs
            if min_delta_abs is not None
            else existing_defaults.get("minDeltaAbs", DEFAULT_MIN_DELTA_ABS)
        ),
        "minDeltaRelCap": float(
            min_delta_rel_cap
            if min_delta_rel_cap is not None
            else existing_defaults.get("minDeltaRelCap", DEFAULT_MIN_DELTA_REL_CAP)
        ),
        "minDeltaAbsByUnit": _merge_unit_floors(existing_defaults.get("minDeltaAbsByUnit")),
        "minSamples": int(
            min_samples
            if min_samples is not None
            else existing_defaults.get("minSamples", DEFAULT_MIN_SAMPLES)
        ),
    }

    commit_meta = {"sha": "local", "ref": "local", "timestampUtc": ""}
    for key in sorted(records.keys()):
        commit_meta = records[key].get("commit", commit_meta)
        break

    benchmarks: dict[str, dict[str, Any]] = {}
    for key in sorted(records.keys()):
        rec = records[key]
        entry: dict[str, Any] = {
            "suite": rec["suite"],
            "metric": rec["metric"],
            "unit": rec["unit"],
            "direction": rec["direction"],
            "sampleCount": rec["sampleCount"],
            "median": round(rec["median"], 6),
            "p95": round(rec["p95"], 6),
        }
        prev = existing_benchmarks.get(key)
        if isinstance(prev, dict):
            for override_key in (
                "softThresholdPct",
                "hardThresholdPct",
                "p95SoftThresholdPct",
                "p95HardThresholdPct",
                "minDeltaAbs",
                "minSamples",
                "tier",
            ):
                if override_key in prev:
                    entry[override_key] = prev[override_key]
        benchmarks[key] = entry

    return {
        "schemaVersion": SCHEMA_VERSION,
        "defaults": defaults,
        "commit": commit_meta,
        "benchmarks": benchmarks,
    }


def emit_annotations(
    warnings: list[dict[str, str]],
    failures: list[dict[str, str]],
    parse_errors: list[dict[str, str]],
    stream=None,
) -> None:
    out = stream or sys.stdout
    for err in parse_errors:
        title = escape_annotation_property(os.path.basename(err["file"]))
        body = escape_annotation_value(err["message"])
        print(f"::error title={title}::{body}", file=out)
    for item in failures:
        title = escape_annotation_property(item["key"])
        body = escape_annotation_value(item["message"])
        print(f"::error title={title}::{body}", file=out)
    for item in warnings:
        title = escape_annotation_property(item["key"])
        body = escape_annotation_value(item["message"])
        print(f"::warning title={title}::{body}", file=out)


def _fmt_num(val: float | None, unit: str) -> str:
    if val is None:
        return "—"
    if abs(val) >= 100.0:
        return f"{val:.2f} {unit}".strip()
    if abs(val) >= 1.0:
        return f"{val:.3f} {unit}".strip()
    return f"{val:.4f} {unit}".strip()


def render_markdown(
    comparison: dict[str, Any],
    parse_errors: list[dict[str, str]],
    file_count: int,
    *,
    title: str = "JVM Benchmark Report",
    baseline_path: str = "",
    write_baseline_path: str = "",
) -> str:
    rows = comparison["rows"]
    warnings = comparison["warnings"]
    failures = comparison["failures"]
    defaults = comparison["defaults"]

    lines = [f"## {title}", ""]

    if parse_errors or failures:
        overall = f"FAILED ({len(failures)} regression/missing, {len(parse_errors)} parse error(s))"
    elif warnings:
        overall = f"WARN ({len(warnings)} soft regression(s))"
    elif file_count == 0:
        overall = "FAILED (no benchmark JSON reports found)"
    else:
        overall = "PASSED"

    lines.append(f"**Status:** `{overall}`")
    lines.append(
        f"**Thresholds:** median soft `+{defaults['softThresholdPct']:.0f}%` / hard `+{defaults['hardThresholdPct']:.0f}%`, "
        f"p95 soft `+{defaults['p95SoftThresholdPct']:.0f}%` / hard `+{defaults['p95HardThresholdPct']:.0f}%`, "
        f"min samples `{defaults['minSamples']}`, "
        f"noise floor `unit-aware (cap {defaults['minDeltaRelCap'] * 100:.0f}% of baseline)`"
    )
    if baseline_path:
        lines.append(f"**Baseline:** `{baseline_path}`")
    if write_baseline_path:
        lines.append(f"**Refreshed baseline candidate written to:** `{write_baseline_path}`")
    lines.append("")

    if file_count == 0:
        lines.append("No JSON benchmark reports were found in the configured report directories.")
        lines.append("")
    else:
        lines.extend([
            "| Suite | Metric | Samples | Baseline | Median | Delta | Baseline p95 | p95 | p95 Delta | Status |",
            "| :--- | :--- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | :--- |",
        ])
        for row in rows:
            unit = row["unit"]
            base_str = _fmt_num(row["baselineMedian"], unit)
            med_str = _fmt_num(row["actualMedian"], unit)
            delta_str = f"{row['deltaPct']:+.1f}%" if row["deltaPct"] is not None else "—"
            base_p95_str = _fmt_num(row.get("baselineP95"), unit)
            p95_str = _fmt_num(row["actualP95"], unit)
            p95_delta_str = f"{row['p95DeltaPct']:+.1f}%" if row.get("p95DeltaPct") is not None else "—"
            lines.append(
                f"| `{row['suite']}` | `{row['metric']}` | {row['sampleCount']} "
                f"| {base_str} | {med_str} | {delta_str} "
                f"| {base_p95_str} | {p95_str} | {p95_delta_str} | **{row['status']}** |"
            )
        lines.append("")

    if parse_errors:
        lines.append("### JSON Parse Errors")
        lines.append("")
        for err in parse_errors:
            lines.append(f"- `{err['file']}`: {err['message']}")
        lines.append("")

    if failures:
        lines.append("### Hard Regressions & Missing Benchmarks")
        lines.append("")
        for item in failures:
            lines.append(f"- **`{item['key']}`**: {item['message']}")
        lines.append("")

    if warnings:
        lines.append("### Soft Threshold Warnings")
        lines.append("")
        for item in warnings:
            lines.append(f"- **`{item['key']}`**: {item['message']}")
        lines.append("")

    return "\n".join(lines).rstrip() + "\n"


def build_arg_parser() -> argparse.ArgumentParser:
    ap = argparse.ArgumentParser(
        description="Compare structured JSON JVM benchmark reports against a versioned baseline."
    )
    ap.add_argument(
        "--title",
        default="JVM Benchmark Report",
        help="Markdown heading for the step summary section.",
    )
    ap.add_argument(
        "--results-dir",
        "--results",
        dest="results",
        action="append",
        default=[],
        help="Directory, JSON file, or glob pattern to scan (may be repeated).",
    )
    ap.add_argument(
        "paths",
        nargs="*",
        help="Optional positional JSON report directories, files, or glob patterns.",
    )
    ap.add_argument(
        "--baseline",
        default="",
        help="Optional path to versioned benchmark baseline JSON file.",
    )
    ap.add_argument(
        "--validate-baseline",
        default="",
        help="Validate a versioned benchmark baseline JSON file without benchmark report inputs and exit.",
    )
    ap.add_argument(
        "--suite",
        dest="suites",
        action="append",
        default=[],
        help="Optional suite/profile name filter (may be repeated) to scope baseline comparison.",
    )
    ap.add_argument(
        "--soft-threshold-pct",
        type=float,
        default=None,
        help="Override default soft warning regression threshold percentage.",
    )
    ap.add_argument(
        "--hard-threshold-pct",
        type=float,
        default=None,
        help="Override default hard failure regression threshold percentage.",
    )
    ap.add_argument(
        "--p95-soft-threshold-pct",
        type=float,
        default=None,
        help="Override default p95 soft warning regression threshold percentage.",
    )
    ap.add_argument(
        "--p95-hard-threshold-pct",
        type=float,
        default=None,
        help="Override default p95 hard failure regression threshold percentage.",
    )
    ap.add_argument(
        "--min-delta-abs",
        type=float,
        default=None,
        help="Override default minimum absolute delta required before flagging regressions.",
    )
    ap.add_argument(
        "--min-delta-rel-cap",
        type=float,
        default=None,
        help="Override maximum relative fraction of baseline for the default noise floor.",
    )
    ap.add_argument(
        "--min-samples",
        type=int,
        default=None,
        help="Override minimum required sampleCount per benchmark metric.",
    )
    ap.add_argument(
        "--write-baseline",
        default="",
        help="Write a refreshed baseline JSON document from the discovered reports to this path.",
    )
    ap.add_argument(
        "--tier",
        choices=("pr", "full"),
        default=None,
        help="Optional baseline tier filter ('pr' skips missing 'full'-only baseline entries; default requires all).",
    )
    ap.add_argument(
        "--no-fail-on-regression",
        action="store_true",
        help="Do not exit non-zero on hard regressions (useful during baseline refresh runs).",
    )
    ap.add_argument(
        "--summary-file",
        default=os.environ.get("GITHUB_STEP_SUMMARY", ""),
        help="Path to append Markdown summary (defaults to $GITHUB_STEP_SUMMARY).",
    )
    return ap


def main(argv: list[str] | None = None) -> int:
    ap = build_arg_parser()
    args = ap.parse_args(argv)

    if args.validate_baseline:
        try:
            baseline_doc = load_baseline(args.validate_baseline)
        except (OSError, ValueError, json.JSONDecodeError) as exc:
            print(f"Baseline validation failed for {args.validate_baseline}: {exc}", file=sys.stderr)
            return 1
        assert baseline_doc is not None
        print(
            f"[report_benchmarks] OK: validated {args.validate_baseline} "
            f"({len(baseline_doc['benchmarks'])} benchmark case(s), "
            f"schemaVersion={baseline_doc['schemaVersion']})."
        )
        return 0

    result_inputs = list(args.results) + list(args.paths)
    records, parse_errors, file_count = parse_benchmark_reports(result_inputs)

    baseline_data: dict[str, Any] | None = None
    if args.baseline:
        try:
            baseline_data = load_baseline(args.baseline)
        except (OSError, ValueError, json.JSONDecodeError) as exc:
            parse_errors.append({"file": args.baseline, "message": str(exc)})

    comparison = compare_against_baseline(
        records,
        baseline_data,
        soft_threshold_pct=args.soft_threshold_pct,
        hard_threshold_pct=args.hard_threshold_pct,
        p95_soft_threshold_pct=args.p95_soft_threshold_pct,
        p95_hard_threshold_pct=args.p95_hard_threshold_pct,
        min_delta_abs=args.min_delta_abs,
        min_delta_rel_cap=args.min_delta_rel_cap,
        min_samples=args.min_samples,
        tier=args.tier,
        suites=args.suites,
    )

    if args.write_baseline and records:
        out_doc = build_baseline_document(
            records,
            existing_baseline=baseline_data,
            soft_threshold_pct=args.soft_threshold_pct,
            hard_threshold_pct=args.hard_threshold_pct,
            p95_soft_threshold_pct=args.p95_soft_threshold_pct,
            p95_hard_threshold_pct=args.p95_hard_threshold_pct,
            min_delta_abs=args.min_delta_abs,
            min_delta_rel_cap=args.min_delta_rel_cap,
            min_samples=args.min_samples,
        )
        out_parent = os.path.dirname(os.path.abspath(args.write_baseline))
        if out_parent:
            os.makedirs(out_parent, exist_ok=True)
        with open(args.write_baseline, "w", encoding="utf-8") as fh:
            json.dump(out_doc, fh, indent=2, sort_keys=False)
            fh.write("\n")

    emit_annotations(comparison["warnings"], comparison["failures"], parse_errors)

    markdown = render_markdown(
        comparison,
        parse_errors,
        file_count,
        title=args.title,
        baseline_path=args.baseline,
        write_baseline_path=args.write_baseline,
    )

    if args.summary_file:
        summary_parent = os.path.dirname(os.path.abspath(args.summary_file))
        if summary_parent:
            os.makedirs(summary_parent, exist_ok=True)
        with open(args.summary_file, "a", encoding="utf-8") as fh:
            fh.write(markdown)
    else:
        print(markdown)

    if file_count == 0 or parse_errors:
        return 1
    if comparison["failures"] and not args.no_fail_on_regression:
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
