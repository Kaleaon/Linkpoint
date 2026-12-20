#!/usr/bin/env python3
"""Validate on-device thermal stability summary JSON reports and captured SceneDiagnostics
snapshots emitted by ThermalStabilityInstrumentationTest.

Uses only the Python standard library. Verifies:
- Schema completeness of thermal-stability-report-*.json files (phases, governorRamp,
  oscillation bounds, passed flag)
- Schema completeness of thermalGovernor blocks inside thermal-stability-diagnostics-*.json
  SceneDiagnostics snapshots
- Oscillation limit enforcement (oscillationCount <= maxAllowedOscillations)
- Publishes a Markdown summary table to $GITHUB_STEP_SUMMARY when configured.
"""

from __future__ import annotations

import argparse
import glob
import json
import math
import os
import sys
from typing import Any

REPORT_GLOB = "thermal-stability-report-*.json"
DIAGNOSTICS_GLOB = "thermal-stability-diagnostics-*.json"
EXPECTED_PHASES = ("nominal", "elevated", "throttling", "recovery")
VALID_BUDGET_TIERS = {"FULL", "BALANCED", "CONSERVE"}
VALID_THERMAL_PRESSURES = {"NONE", "ELEVATED", "THROTTLING"}
VALID_HEADROOM_TIERS = {"NORMAL", "PRE_THROTTLE", "THROTTLED"}
VALID_GAME_MODES = {"UNSUPPORTED", "STANDARD", "PERFORMANCE", "BATTERY", "CUSTOM"}

REQUIRED_THERMAL_GOVERNOR_KEYS = (
    "budgetTier",
    "emaFrameTimeMs",
    "targetFrameTimeMs",
    "thermalPressure",
    "thermalHeadroom",
    "thermalHeadroomTier",
    "effectiveBatterySaver",
    "androidGameMode",
    "preferPowerEfficiency",
    "gpuOverloaded",
)


def _discover_files(results_dir: str, pattern: str) -> list[str]:
    if not results_dir or not os.path.exists(results_dir):
        return []
    if os.path.isfile(results_dir):
        return [results_dir]
    matches = glob.glob(os.path.join(results_dir, "**", pattern), recursive=True)
    return sorted({os.path.normpath(p) for p in matches if os.path.isfile(p)})


def _is_finite_number(value: Any) -> bool:
    return (
        isinstance(value, (int, float))
        and not isinstance(value, bool)
        and math.isfinite(float(value))
    )


def validate_thermal_governor_block(block: Any, context: str) -> list[str]:
    errors: list[str] = []
    if not isinstance(block, dict):
        return [f"{context}: missing or non-object 'thermalGovernor' block"]

    for key in REQUIRED_THERMAL_GOVERNOR_KEYS:
        if key not in block:
            errors.append(f"{context}: missing required field '{key}'")

    budget_tier = block.get("budgetTier")
    if budget_tier not in VALID_BUDGET_TIERS:
        errors.append(f"{context}: invalid budgetTier {budget_tier!r}")

    if not _is_finite_number(block.get("emaFrameTimeMs")):
        errors.append(f"{context}: non-finite emaFrameTimeMs {block.get('emaFrameTimeMs')!r}")
    if not _is_finite_number(block.get("targetFrameTimeMs")) or float(block.get("targetFrameTimeMs", 0)) <= 0:
        errors.append(f"{context}: invalid targetFrameTimeMs {block.get('targetFrameTimeMs')!r}")

    pressure = block.get("thermalPressure")
    if pressure not in VALID_THERMAL_PRESSURES:
        errors.append(f"{context}: invalid thermalPressure {pressure!r}")

    headroom = block.get("thermalHeadroom")
    if headroom is not None and (not _is_finite_number(headroom) or float(headroom) < 0.0):
        errors.append(f"{context}: invalid thermalHeadroom {headroom!r}")

    headroom_tier = block.get("thermalHeadroomTier")
    if headroom_tier not in VALID_HEADROOM_TIERS:
        errors.append(f"{context}: invalid thermalHeadroomTier {headroom_tier!r}")

    game_mode = block.get("androidGameMode")
    if game_mode not in VALID_GAME_MODES:
        errors.append(f"{context}: invalid androidGameMode {game_mode!r}")

    for bool_field in ("effectiveBatterySaver", "preferPowerEfficiency", "gpuOverloaded"):
        if not isinstance(block.get(bool_field), bool):
            errors.append(f"{context}: non-boolean {bool_field} {block.get(bool_field)!r}")

    return errors


def validate_report_payload(payload: Any, path: str) -> tuple[dict[str, Any] | None, list[str]]:
    errors: list[str] = []
    if not isinstance(payload, dict):
        return None, [f"{path}: JSON root must be an object"]

    backend = str(payload.get("backend") or "").strip()
    if not backend:
        errors.append(f"{path}: missing required 'backend' field")
        backend = "unknown"

    if payload.get("schemaVersion") != 1:
        errors.append(f"{path} ({backend}): unsupported schemaVersion {payload.get('schemaVersion')!r}")

    if not isinstance(payload.get("passed"), bool) or not payload["passed"]:
        errors.append(f"{path} ({backend}): report passed={payload.get('passed')!r}")

    osc = payload.get("oscillationCount")
    max_osc = payload.get("maxAllowedOscillations")
    if not isinstance(osc, int) or isinstance(osc, bool) or osc < 0:
        errors.append(f"{path} ({backend}): invalid oscillationCount {osc!r}")
    if not isinstance(max_osc, int) or isinstance(max_osc, bool) or max_osc < 0:
        errors.append(f"{path} ({backend}): invalid maxAllowedOscillations {max_osc!r}")
    if isinstance(osc, int) and isinstance(max_osc, int) and osc > max_osc:
        errors.append(f"{path} ({backend}): oscillationCount {osc} exceeds maxAllowedOscillations {max_osc}")

    phases = payload.get("phases")
    if not isinstance(phases, list) or not phases:
        errors.append(f"{path} ({backend}): missing or empty 'phases' list")
        phases = []

    seen_phases: set[str] = set()
    for entry in phases:
        if not isinstance(entry, dict):
            errors.append(f"{path} ({backend}): phase entry must be an object")
            continue
        phase_name = str(entry.get("phase") or "").strip()
        seen_phases.add(phase_name)
        errors.extend(validate_thermal_governor_block(entry, f"{path} ({backend}) phase={phase_name}"))
        if phase_name == "throttling" and entry.get("budgetTier") != "CONSERVE":
            errors.append(
                f"{path} ({backend}): throttling phase expected budgetTier='CONSERVE', got {entry.get('budgetTier')!r}"
            )

    for expected_phase in EXPECTED_PHASES:
        if expected_phase not in seen_phases:
            errors.append(f"{path} ({backend}): missing required phase '{expected_phase}'")

    ramp = payload.get("governorRamp")
    if not isinstance(ramp, dict):
        errors.append(f"{path} ({backend}): missing 'governorRamp' object")
    else:
        for flag in (
            "sawFullToBalanced",
            "sawBalancedToConserve",
            "sawConserveToBalanced",
            "sawBalancedToFull",
            "sawPreferPowerEfficiencyTrue",
            "sawPreferPowerEfficiencyFalseAfterRecovery",
        ):
            if ramp.get(flag) is not True:
                errors.append(f"{path} ({backend}): governorRamp.{flag} is {ramp.get(flag)!r}, expected True")

    summary = {
        "backend": backend,
        "oscillationCount": osc,
        "maxAllowedOscillations": max_osc,
        "phaseCount": len(phases),
        "passed": bool(payload.get("passed")) and not errors,
    }
    return summary, errors


def validate_diagnostics_snapshot(payload: Any, path: str) -> list[str]:
    if not isinstance(payload, dict):
        return [f"{path}: SceneDiagnostics JSON root must be an object"]
    return validate_thermal_governor_block(payload.get("thermalGovernor"), f"{path}.thermalGovernor")


def verify_directory(
    results_dir: str,
    require_reports: bool = True,
) -> tuple[list[dict[str, Any]], int, list[str]]:
    errors: list[str] = []
    summaries: list[dict[str, Any]] = []

    report_files = _discover_files(results_dir, REPORT_GLOB)
    diag_files = _discover_files(results_dir, DIAGNOSTICS_GLOB)

    if require_reports and not report_files:
        errors.append(f"No thermal stability reports matching '{REPORT_GLOB}' found under {results_dir!r}")

    for path in report_files:
        try:
            with open(path, "r", encoding="utf-8") as fh:
                payload = json.load(fh)
        except Exception as exc:  # noqa: BLE001
            errors.append(f"{path}: failed to parse JSON: {exc}")
            continue
        summary, report_errors = validate_report_payload(payload, path)
        if summary is not None:
            summaries.append(summary)
        errors.extend(report_errors)

    for path in diag_files:
        try:
            with open(path, "r", encoding="utf-8") as fh:
                payload = json.load(fh)
        except Exception as exc:  # noqa: BLE001
            errors.append(f"{path}: failed to parse SceneDiagnostics JSON: {exc}")
            continue
        errors.extend(validate_diagnostics_snapshot(payload, path))

    return summaries, len(diag_files), errors


def render_markdown_summary(
    title: str,
    summaries: list[dict[str, Any]],
    diagnostics_count: int,
    errors: list[str],
) -> str:
    lines = [
        f"## {title}",
        "",
        f"- Summary reports validated: **{len(summaries)}**",
        f"- SceneDiagnostics JSON snapshots validated: **{diagnostics_count}**",
        "",
    ]
    if summaries:
        lines.extend([
            "| Backend | Phases | Oscillations | Limit | Status |",
            "| --- | ---: | ---: | ---: | --- |",
        ])
        for item in summaries:
            status = "PASS" if item["passed"] else "FAIL"
            lines.append(
                f"| `{item['backend']}` | {item['phaseCount']} | {item['oscillationCount']} "
                f"| {item['maxAllowedOscillations']} | {status} |"
            )
        lines.append("")
    if errors:
        lines.append("### Validation Errors")
        for err in errors:
            lines.append(f"- {err}")
        lines.append("")
    return "\n".join(lines)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Validate thermal stability instrumentation JSON reports.")
    parser.add_argument("--title", default="Thermal Stability & Telemetry Report")
    parser.add_argument("--results-dir", required=True)
    parser.add_argument("--allow-missing", action="store_true")
    args = parser.parse_args(argv)

    summaries, diag_count, errors = verify_directory(
        results_dir=args.results_dir,
        require_reports=not args.allow_missing,
    )
    markdown = render_markdown_summary(args.title, summaries, diag_count, errors)
    summary_path = os.environ.get("GITHUB_STEP_SUMMARY")
    if summary_path:
        with open(summary_path, "a", encoding="utf-8") as fh:
            fh.write(markdown + "\n")

    if errors:
        for err in errors:
            print(f"::error::{err}", file=sys.stderr)
        return 1

    print(
        f"Verified {len(summaries)} thermal stability report(s) and "
        f"{diag_count} SceneDiagnostics snapshot(s)."
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
