#!/usr/bin/env python3
"""Parse multi-teleport PSS soak JSON reports, validate pass status, compare against
a versioned baseline, and publish:
- GitHub Actions `::warning` annotations for soft threshold regressions
- GitHub Actions `::error` annotations for hard threshold regressions, failed soak or
  trim evaluations (`passed != true`), malformed JSON reports, or missing soak reports
- Markdown summary tables to `$GITHUB_STEP_SUMMARY`
- Optional refreshed baseline JSON file via `--write-baseline`
- Optional baseline schema validation via `--validate-baseline`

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

DEFAULT_SOFT_THRESHOLD_PCT = 20.0
DEFAULT_HARD_THRESHOLD_PCT = 50.0
SCHEMA_VERSION = 1
REPORT_GLOB_PATTERNS: tuple[str, ...] = (
    "multi-teleport-pss-soak-report-*.json",
    "teleport_pss_soak_*.json",
)
# Preserved alias for callers referencing the original single glob constant.
REPORT_GLOB_PATTERN = REPORT_GLOB_PATTERNS[0]

STATUS_OK = "OK"
STATUS_IMPROVED = "IMPROVED"
STATUS_NEW = "NEW"
STATUS_WARN = "WARN"
STATUS_FAIL = "FAIL"

# Ordered metric definitions: (metric_key, unit, direction, default_min_delta_abs)
METRIC_SPECS: tuple[tuple[str, str, str, float], ...] = (
    ("peakTotalPssKb", "KB", "lower_is_better", 16_384.0),
    ("peakNativeAndGraphicsPssKb", "KB", "lower_is_better", 16_384.0),
    ("slopeKbPerCycle", "KB/cycle", "lower_is_better", 256.0),
    ("medianGrowthKb", "KB", "lower_is_better", 2_048.0),
    ("backgroundTrimCacheResidencyDeltaBytes", "B", "higher_is_better", 32_768.0),
    ("lowMemoryTrimCacheResidencyDeltaBytes", "B", "higher_is_better", 32_768.0),
)

TRIM_STAGE_TO_METRIC = {
    "TRIM_MEMORY_BACKGROUND": "backgroundTrimCacheResidencyDeltaBytes",
    "onLowMemory": "lowMemoryTrimCacheResidencyDeltaBytes",
}

REQUIRED_TRIM_STAGES = frozenset({"TRIM_MEMORY_BACKGROUND", "onLowMemory"})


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


def _glob_directory(directory: str) -> list[str]:
    matches: list[str] = []
    for pattern in REPORT_GLOB_PATTERNS:
        matches.extend(glob.glob(os.path.join(directory, "**", pattern), recursive=True))
    return matches


def discover_soak_report_files(results_paths: Any) -> list[str]:
    if isinstance(results_paths, (str, os.PathLike)):
        entries = [os.fspath(results_paths)]
    else:
        entries = [os.fspath(p) for p in (results_paths or []) if p]

    seen: dict[str, str] = {}
    for entry in entries:
        candidates: list[str] = []
        if os.path.isdir(entry):
            candidates = _glob_directory(entry)
        elif os.path.isfile(entry):
            candidates = [entry]
        else:
            for match in glob.glob(entry, recursive=True):
                if os.path.isdir(match):
                    candidates.extend(_glob_directory(match))
                elif os.path.isfile(match):
                    candidates.append(match)

        for path in candidates:
            if not os.path.isfile(path):
                continue
            key = os.path.abspath(path)
            if key not in seen:
                seen[key] = os.path.normpath(path)

    return sorted(seen.values())


def _require_finite_number(container: dict[str, Any], field: str, context: str) -> float:
    raw = container.get(field)
    if not isinstance(raw, (int, float)) or isinstance(raw, bool) or not math.isfinite(float(raw)):
        raise ValueError(f"{context} has invalid numeric field '{field}': {raw!r}")
    return float(raw)


def _require_bool(container: dict[str, Any], field: str, context: str) -> bool:
    raw = container.get(field)
    if not isinstance(raw, bool):
        raise ValueError(f"{context} has invalid boolean field '{field}': {raw!r}")
    return raw


def _normalize_memory_soak_report(payload: dict[str, Any], path: str, backend: str) -> dict[str, Any]:
    plateau = payload.get("plateauEvaluation")
    if not isinstance(plateau, dict):
        raise ValueError(f"Soak report for backend {backend!r} missing 'plateauEvaluation' object")

    plateau_passed = _require_bool(plateau, "passed", f"{backend}.plateauEvaluation")
    plateau_violations = [str(v) for v in (plateau.get("violations") or [])]

    metrics: dict[str, float] = {
        "peakTotalPssKb": _require_finite_number(plateau, "peakTotalPssKb", f"{backend}.plateauEvaluation"),
        "peakNativeAndGraphicsPssKb": _require_finite_number(
            plateau, "peakNativeAndGraphicsPssKb", f"{backend}.plateauEvaluation"
        ),
        "slopeKbPerCycle": _require_finite_number(plateau, "slopeKbPerCycle", f"{backend}.plateauEvaluation"),
        "medianGrowthKb": _require_finite_number(plateau, "medianGrowthKb", f"{backend}.plateauEvaluation"),
    }

    trim_evals_raw = payload.get("trimEvaluations")
    if trim_evals_raw is None:
        trim_evals_raw = []
    if not isinstance(trim_evals_raw, list):
        raise ValueError(f"Soak report for backend {backend!r} has non-list 'trimEvaluations'")

    trim_stages: dict[str, dict[str, Any]] = {}
    failure_reasons: list[str] = []
    if not plateau_passed:
        if plateau_violations:
            failure_reasons.extend(plateau_violations)
        else:
            failure_reasons.append(f"{backend}: plateauEvaluation.passed is false")

    for entry in trim_evals_raw:
        if not isinstance(entry, dict):
            raise ValueError(f"Trim evaluation entry in {backend!r} must be an object")
        stage_name = str(entry.get("stageName") or "").strip()
        if not stage_name:
            continue
        stage_passed = _require_bool(entry, "passed", f"{backend}.trim[{stage_name}]")
        cache_delta = _require_finite_number(entry, "cacheResidencyDeltaBytes", f"{backend}.trim[{stage_name}]")
        stage_violations = [str(v) for v in (entry.get("violations") or [])]
        trim_stages[stage_name] = {
            "passed": stage_passed,
            "cacheResidencyDeltaBytes": cache_delta,
            "violations": stage_violations,
        }
        if stage_name in REQUIRED_TRIM_STAGES and not stage_passed:
            if stage_violations:
                failure_reasons.extend(stage_violations)
            else:
                failure_reasons.append(f"{backend}: trim stage {stage_name} failed (passed=false)")
        metric_key = TRIM_STAGE_TO_METRIC.get(stage_name)
        if metric_key is not None:
            metrics[metric_key] = cache_delta

    suite_name = str(payload.get("suiteName") or "MultiTeleportPssSoakInstrumentationTest")
    overall_passed = plateau_passed and all(
        trim_stages[stage]["passed"]
        for stage in REQUIRED_TRIM_STAGES
        if stage in trim_stages
    )

    return {
        "reportKey": f"{suite_name}::{backend}",
        "file": path,
        "suiteName": suite_name,
        "backend": backend,
        "regionCount": int(payload.get("regionCount") or 0),
        "passed": overall_passed,
        "plateauPassed": plateau_passed,
        "plateauViolations": plateau_violations,
        "trimStages": trim_stages,
        "failureReasons": failure_reasons,
        "metrics": metrics,
    }


def _normalize_teleport_soak_summary(payload: dict[str, Any], path: str, backend: str) -> dict[str, Any]:
    plateau = payload.get("plateau")
    if not isinstance(plateau, dict):
        raise ValueError(f"Soak summary for backend {backend!r} missing 'plateau' object")

    top_passed = _require_bool(payload, "passed", f"{backend}")
    plateau_passed = _require_bool(plateau, "passed", f"{backend}.plateau")
    plateau_violations = [str(v) for v in (plateau.get("failureReasons") or [])]

    metrics: dict[str, float] = {
        "peakTotalPssKb": _require_finite_number(plateau, "peakTotalPssKb", f"{backend}.plateau"),
        "slopeKbPerCycle": _require_finite_number(plateau, "postWarmupSlopeKbPerTeleport", f"{backend}.plateau"),
        "medianGrowthKb": _require_finite_number(plateau, "windowMedianGrowthKb", f"{backend}.plateau"),
    }

    failure_reasons: list[str] = []
    if not plateau_passed:
        if plateau_violations:
            failure_reasons.extend(plateau_violations)
        else:
            failure_reasons.append(f"{backend}: plateau.passed is false")

    trim_stages: dict[str, dict[str, Any]] = {}
    trim_raw = payload.get("trim")
    trim_passed = True
    if trim_raw is not None:
        if not isinstance(trim_raw, dict):
            raise ValueError(f"Soak summary for backend {backend!r} has non-object 'trim' field")
        trim_passed = _require_bool(trim_raw, "passed", f"{backend}.trim")
        cache_delta_raw = _require_finite_number(trim_raw, "cacheBytesDelta", f"{backend}.trim")
        # TeleportPssSoakSummary records cacheBytesDelta = after - before (negative on drop);
        # invert sign to match higher_is_better reclamation bytes.
        reclaimed_bytes = -cache_delta_raw
        trim_violations = [str(v) for v in (trim_raw.get("failureReasons") or [])]
        trim_stages["onLowMemory"] = {
            "passed": trim_passed,
            "cacheResidencyDeltaBytes": reclaimed_bytes,
            "violations": trim_violations,
        }
        metrics["lowMemoryTrimCacheResidencyDeltaBytes"] = reclaimed_bytes
        if not trim_passed:
            if trim_violations:
                failure_reasons.extend(trim_violations)
            else:
                failure_reasons.append(f"{backend}: trim.passed is false")

    overall_passed = top_passed and plateau_passed and trim_passed
    if not overall_passed and not failure_reasons:
        failure_reasons.append(f"{backend}: soak summary passed=false")

    suite_name = "TeleportPssSoakInstrumentationTest"
    return {
        "reportKey": f"{suite_name}::{backend}",
        "file": path,
        "suiteName": suite_name,
        "backend": backend,
        "regionCount": int(payload.get("totalTeleports") or 0),
        "passed": overall_passed,
        "plateauPassed": plateau_passed,
        "plateauViolations": plateau_violations,
        "trimStages": trim_stages,
        "failureReasons": failure_reasons,
        "metrics": metrics,
    }


def _normalize_report(payload: Any, path: str) -> dict[str, Any]:
    if not isinstance(payload, dict):
        raise ValueError("Soak report JSON root must be an object")

    backend = str(payload.get("backend") or "").strip()
    if not backend:
        raise ValueError("Soak report missing required 'backend' field")

    if "plateauEvaluation" in payload:
        return _normalize_memory_soak_report(payload, path, backend)
    if "plateau" in payload:
        return _normalize_teleport_soak_summary(payload, path, backend)
    raise ValueError(
        f"Soak report for backend {backend!r} missing 'plateauEvaluation' or 'plateau' object"
    )


def parse_soak_reports(results_paths: Any) -> tuple[dict[str, dict[str, Any]], list[dict[str, str]], int]:
    """Parse soak JSON reports and return (reports_by_key, parse_errors, file_count)."""
    json_files = discover_soak_report_files(results_paths)
    reports: dict[str, dict[str, Any]] = {}
    parse_errors: list[dict[str, str]] = []

    for path in json_files:
        try:
            with open(path, encoding="utf-8") as fh:
                payload = json.load(fh)
        except (OSError, json.JSONDecodeError) as exc:
            parse_errors.append({
                "file": path,
                "message": f"Failed to parse PSS soak JSON: {exc}",
            })
            continue

        try:
            rec = _normalize_report(payload, path)
            key = rec["backend"]
            if key in reports and reports[key]["suiteName"] != rec["suiteName"]:
                key = rec["reportKey"]
            reports[key] = rec
        except ValueError as exc:
            parse_errors.append({
                "file": path,
                "message": str(exc),
            })

    return reports, parse_errors, len(json_files)


def validate_baseline_document(data: Any, source: str = "<baseline>") -> dict[str, Any]:
    """Strictly validate a PSS soak baseline JSON document and return it."""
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

    soft = _require_finite_number(defaults, "softThresholdPct", f"Baseline {source!r} defaults")
    hard = _require_finite_number(defaults, "hardThresholdPct", f"Baseline {source!r} defaults")
    if soft < 0.0:
        raise ValueError(f"Baseline {source!r} defaults.softThresholdPct must be non-negative (got {soft!r})")
    if hard < 0.0:
        raise ValueError(f"Baseline {source!r} defaults.hardThresholdPct must be non-negative (got {hard!r})")
    if soft > hard:
        raise ValueError(
            f"Baseline {source!r} defaults.softThresholdPct ({soft}) must be <= hardThresholdPct ({hard})"
        )

    min_delta_abs = defaults.get("minDeltaAbs")
    if not isinstance(min_delta_abs, dict):
        raise ValueError(f"Baseline {source!r} defaults.minDeltaAbs must be a JSON object")
    for metric_key, raw_val in min_delta_abs.items():
        if not isinstance(raw_val, (int, float)) or isinstance(raw_val, bool) or not math.isfinite(float(raw_val)) or float(raw_val) < 0.0:
            raise ValueError(
                f"Baseline {source!r} defaults.minDeltaAbs[{metric_key!r}] must be a non-negative finite number"
            )

    backends = data.get("backends")
    if not isinstance(backends, dict) or not backends:
        raise ValueError(f"Baseline file {source!r} must contain a non-empty 'backends' mapping")

    for backend_name, metrics in backends.items():
        if not isinstance(backend_name, str) or not backend_name.strip():
            raise ValueError(f"Baseline file {source!r} has invalid backend key {backend_name!r}")
        if not isinstance(metrics, dict) or not metrics:
            raise ValueError(f"Baseline file {source!r} backend {backend_name!r} must be a non-empty JSON object")
        for metric_key, raw_val in metrics.items():
            if not isinstance(raw_val, (int, float)) or isinstance(raw_val, bool) or not math.isfinite(float(raw_val)):
                raise ValueError(
                    f"Baseline file {source!r} backend {backend_name!r} metric {metric_key!r} must be a finite number"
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
    reports: dict[str, dict[str, Any]],
    baseline: dict[str, Any] | None,
    *,
    soft_threshold_pct: float | None = None,
    hard_threshold_pct: float | None = None,
) -> dict[str, Any]:
    """Compare measured soak metrics per backend against a baseline with soft and hard thresholds."""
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
    default_min_abs_map = defaults.get("minDeltaAbs", {}) if isinstance(defaults.get("minDeltaAbs"), dict) else {}
    baseline_backends = baseline.get("backends", {}) if isinstance(baseline, dict) else {}

    rows: list[dict[str, Any]] = []
    warnings: list[dict[str, str]] = []
    failures: list[dict[str, str]] = []

    for report_id in sorted(reports.keys()):
        report = reports[report_id]
        backend = report["backend"]
        if not report.get("passed", False):
            reasons = "; ".join(report.get("failureReasons") or ["soak evaluation passed=false"])
            failures.append({
                "key": report["reportKey"],
                "kind": "evaluation_failed",
                "message": f"PSS soak evaluation failed for {report['reportKey']}: {reasons}",
            })

        base_backend = baseline_backends.get(backend) if isinstance(baseline_backends, dict) else None
        if not isinstance(base_backend, dict):
            base_backend = {}

        for metric_key, unit, direction, spec_min_abs in METRIC_SPECS:
            if metric_key not in report["metrics"]:
                continue
            actual = float(report["metrics"][metric_key])
            base_val_raw = base_backend.get(metric_key)
            key = f"{report_id}::{metric_key}"

            if base_val_raw is None or isinstance(base_val_raw, bool) or not isinstance(base_val_raw, (int, float)):
                rows.append({
                    "key": key,
                    "backend": report_id,
                    "metric": metric_key,
                    "unit": unit,
                    "direction": direction,
                    "baseline": None,
                    "actual": actual,
                    "deltaPct": None,
                    "regressionPct": None,
                    "status": STATUS_NEW,
                    "softThresholdPct": default_soft,
                    "hardThresholdPct": default_hard,
                })
                continue

            base_val = float(base_val_raw)
            min_abs = float(default_min_abs_map.get(metric_key, spec_min_abs))
            abs_diff = abs(actual - base_val)
            regression_pct = compute_regression_pct(actual, base_val, direction)

            raw_delta_pct = (
                ((actual - base_val) / abs(base_val)) * 100.0
                if base_val != 0.0
                else (0.0 if actual == 0.0 else (100.0 if actual > 0 else -100.0))
            )

            if abs_diff < min_abs:
                status = STATUS_OK
            elif regression_pct >= default_hard:
                status = STATUS_FAIL
                failures.append({
                    "key": key,
                    "kind": "hard_regression",
                    "message": (
                        f"Hard PSS soak regression in {key}: actual={_fmt_num(actual, unit)} "
                        f"vs baseline={_fmt_num(base_val, unit)} "
                        f"({regression_pct:+.1f}% regression, hard threshold={default_hard:.1f}%)."
                    ),
                })
            elif regression_pct >= default_soft:
                status = STATUS_WARN
                warnings.append({
                    "key": key,
                    "kind": "soft_regression",
                    "message": (
                        f"Soft PSS soak regression in {key}: actual={_fmt_num(actual, unit)} "
                        f"vs baseline={_fmt_num(base_val, unit)} "
                        f"({regression_pct:+.1f}% regression, soft threshold={default_soft:.1f}%)."
                    ),
                })
            elif regression_pct <= -default_soft:
                status = STATUS_IMPROVED
            else:
                status = STATUS_OK

            rows.append({
                "key": key,
                "backend": report_id,
                "metric": metric_key,
                "unit": unit,
                "direction": direction,
                "baseline": base_val,
                "actual": actual,
                "deltaPct": raw_delta_pct,
                "regressionPct": regression_pct,
                "status": status,
                "softThresholdPct": default_soft,
                "hardThresholdPct": default_hard,
            })

    return {
        "rows": rows,
        "warnings": warnings,
        "failures": failures,
        "defaults": {
            "softThresholdPct": default_soft,
            "hardThresholdPct": default_hard,
        },
    }


def build_baseline_document(
    reports: dict[str, dict[str, Any]],
    existing_baseline: dict[str, Any] | None = None,
    *,
    soft_threshold_pct: float | None = None,
    hard_threshold_pct: float | None = None,
) -> dict[str, Any]:
    existing_defaults = existing_baseline.get("defaults", {}) if isinstance(existing_baseline, dict) else {}
    existing_min_abs = (
        existing_defaults.get("minDeltaAbs", {})
        if isinstance(existing_defaults.get("minDeltaAbs"), dict)
        else {}
    )
    existing_backends = existing_baseline.get("backends", {}) if isinstance(existing_baseline, dict) else {}

    min_delta_abs = {
        metric_key: float(existing_min_abs.get(metric_key, spec_min_abs))
        for metric_key, _, _, spec_min_abs in METRIC_SPECS
    }

    backends: dict[str, dict[str, float]] = {}
    if isinstance(existing_backends, dict):
        for backend, metrics in existing_backends.items():
            if isinstance(metrics, dict):
                backends[str(backend)] = {
                    k: float(v)
                    for k, v in metrics.items()
                    if isinstance(v, (int, float)) and not isinstance(v, bool)
                }

    for report_id in sorted(reports.keys()):
        report = reports[report_id]
        backend = report["backend"]
        entry = dict(backends.get(backend, {}))
        for metric_key, _, _, _ in METRIC_SPECS:
            if metric_key in report["metrics"]:
                entry[metric_key] = round(float(report["metrics"][metric_key]), 2)
        backends[backend] = entry

    return {
        "schemaVersion": SCHEMA_VERSION,
        "defaults": {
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
            "minDeltaAbs": min_delta_abs,
        },
        "backends": {k: backends[k] for k in sorted(backends.keys())},
    }


def emit_annotations(
    warnings: list[dict[str, str]],
    failures: list[dict[str, str]],
    parse_errors: list[dict[str, str]],
    file_count: int,
    stream=None,
) -> None:
    out = stream or sys.stdout
    if file_count == 0:
        msg = escape_annotation_value(
            "No multi-teleport PSS soak JSON reports were found; baseline gate failed."
        )
        print(f"::error title=PSS Soak Reports::{msg}", file=out)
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
    if unit in ("KB", "B"):
        return f"{val:,.0f} {unit}".strip()
    return f"{val:,.2f} {unit}".strip()


def _stage_badge(trim_stages: dict[str, dict[str, Any]], stage_name: str) -> str:
    stage = trim_stages.get(stage_name)
    if stage is None:
        return "—"
    return "PASS" if stage["passed"] else "FAIL"


def render_markdown(
    reports: dict[str, dict[str, Any]],
    comparison: dict[str, Any],
    parse_errors: list[dict[str, str]],
    file_count: int,
    *,
    title: str = "Multi-Teleport PSS Soak & Trim Report",
    baseline_path: str = "",
    write_baseline_path: str = "",
) -> str:
    rows = comparison["rows"]
    warnings = comparison["warnings"]
    failures = comparison["failures"]
    defaults = comparison["defaults"]

    lines = [f"## {title}", ""]

    if file_count == 0:
        overall = "FAILED (no soak JSON reports found)"
    elif parse_errors or failures:
        overall = (
            f"FAILED ({len(parse_errors)} parse error(s), "
            f"{len(failures)} failure(s), {len(warnings)} soft regression(s))"
        )
    elif warnings:
        overall = f"WARN ({len(warnings)} soft regression(s))"
    else:
        overall = "PASSED"

    lines.append(f"**Status:** `{overall}`")
    lines.append(
        f"**Thresholds:** soft `+{defaults['softThresholdPct']:.0f}%`, "
        f"hard `+{defaults['hardThresholdPct']:.0f}%`"
    )
    if baseline_path:
        lines.append(f"**Baseline:** `{baseline_path}`")
    if write_baseline_path:
        lines.append(f"**Refreshed baseline candidate written to:** `{write_baseline_path}`")
    lines.append("")

    if file_count == 0:
        lines.append("No multi-teleport PSS soak JSON reports were found in the configured report directories.")
        lines.append("")
    else:
        if reports:
            lines.extend([
                "### Backend Soak & Trim Evaluation",
                "",
                "| Report | Regions | Overall | Plateau | TRIM_MEMORY_UI_HIDDEN | TRIM_MEMORY_BACKGROUND | onLowMemory |",
                "| :--- | ---: | :--- | :--- | :--- | :--- | :--- |",
            ])
            for report_id in sorted(reports.keys()):
                rep = reports[report_id]
                overall_badge = "PASS" if rep["passed"] else "FAIL"
                plateau_status = "PASS" if rep["plateauPassed"] else "FAIL"
                ui_hidden = _stage_badge(rep["trimStages"], "TRIM_MEMORY_UI_HIDDEN")
                background = _stage_badge(rep["trimStages"], "TRIM_MEMORY_BACKGROUND")
                low_mem = _stage_badge(rep["trimStages"], "onLowMemory")
                lines.append(
                    f"| `{report_id}` | {rep['regionCount']} | **{overall_badge}** | **{plateau_status}** "
                    f"| **{ui_hidden}** | **{background}** | **{low_mem}** |"
                )
            lines.append("")

        if rows:
            lines.extend([
                "### Baseline Comparison",
                "",
                "| Backend | Metric | Baseline | Actual | Delta | Status |",
                "| :--- | :--- | ---: | ---: | ---: | :--- |",
            ])
            for row in rows:
                unit = row["unit"]
                base_str = _fmt_num(row["baseline"], unit)
                actual_str = _fmt_num(row["actual"], unit)
                delta_str = f"{row['deltaPct']:+.1f}%" if row["deltaPct"] is not None else "—"
                lines.append(
                    f"| `{row['backend']}` | `{row['metric']}` | {base_str} "
                    f"| {actual_str} | {delta_str} | **{row['status']}** |"
                )
            lines.append("")

    if parse_errors:
        lines.append("### JSON Parse Errors")
        lines.append("")
        for err in parse_errors:
            lines.append(f"- `{err['file']}`: {err['message']}")
        lines.append("")

    if failures:
        lines.append("### Blocking Failures")
        lines.append("")
        for item in failures:
            lines.append(f"- **`{item['key']}`**: {item['message']}")
        lines.append("")

    if warnings:
        lines.append("### Soft Regression Warnings")
        lines.append("")
        for item in warnings:
            lines.append(f"- **`{item['key']}`**: {item['message']}")
        lines.append("")

    return "\n".join(lines).rstrip() + "\n"


def build_arg_parser() -> argparse.ArgumentParser:
    ap = argparse.ArgumentParser(
        description="Compare multi-teleport PSS soak JSON reports against a versioned baseline."
    )
    ap.add_argument(
        "--title",
        default="Multi-Teleport PSS Soak & Trim Report",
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
        help="Optional path to versioned PSS soak baseline JSON file.",
    )
    ap.add_argument(
        "--validate-baseline",
        default="",
        help="Validate a PSS soak baseline JSON file schema and exit.",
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
        help="Override default hard failing regression threshold percentage.",
    )
    ap.add_argument(
        "--write-baseline",
        default="",
        help="Write a refreshed baseline JSON document from the discovered reports to this path.",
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
            doc = load_baseline(args.validate_baseline)
            assert doc is not None
            print(
                f"OK: validated PSS soak baseline {args.validate_baseline} "
                f"({len(doc['backends'])} backend(s))."
            )
            return 0
        except (OSError, ValueError, json.JSONDecodeError) as exc:
            print(f"ERROR: {exc}", file=sys.stderr)
            return 1

    result_inputs = list(args.results) + list(args.paths)
    reports, parse_errors, file_count = parse_soak_reports(result_inputs)

    baseline_data: dict[str, Any] | None = None
    if args.baseline:
        try:
            baseline_data = load_baseline(args.baseline)
        except (OSError, ValueError, json.JSONDecodeError) as exc:
            parse_errors.append({"file": args.baseline, "message": str(exc)})

    comparison = compare_against_baseline(
        reports,
        baseline_data,
        soft_threshold_pct=args.soft_threshold_pct,
        hard_threshold_pct=args.hard_threshold_pct,
    )

    if args.write_baseline and reports:
        out_doc = build_baseline_document(
            reports,
            existing_baseline=baseline_data,
            soft_threshold_pct=args.soft_threshold_pct,
            hard_threshold_pct=args.hard_threshold_pct,
        )
        out_parent = os.path.dirname(os.path.abspath(args.write_baseline))
        if out_parent:
            os.makedirs(out_parent, exist_ok=True)
        with open(args.write_baseline, "w", encoding="utf-8") as fh:
            json.dump(out_doc, fh, indent=2, sort_keys=False)
            fh.write("\n")

    emit_annotations(
        comparison["warnings"],
        comparison["failures"],
        parse_errors,
        file_count,
    )

    markdown = render_markdown(
        reports,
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

    if file_count == 0 or parse_errors or comparison["failures"]:
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
