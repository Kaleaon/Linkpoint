#!/usr/bin/env python3
"""Unit tests for tools/ci/verify_thermal_stability_report.py."""

from __future__ import annotations

import json
import tempfile
import unittest
from pathlib import Path

import verify_thermal_stability_report as verifier


def _valid_phase(
    phase: str,
    budget_tier: str,
    pressure: str,
    headroom: float | None,
    headroom_tier: str,
    prefer_power_efficiency: bool,
) -> dict:
    return {
        "phase": phase,
        "budgetTier": budget_tier,
        "emaFrameTimeMs": 16.2,
        "targetFrameTimeMs": 16.67,
        "thermalPressure": pressure,
        "thermalHeadroom": headroom,
        "thermalHeadroomTier": headroom_tier,
        "effectiveBatterySaver": False,
        "androidGameMode": "STANDARD",
        "preferPowerEfficiency": prefer_power_efficiency,
        "gpuOverloaded": False,
        "diagnosticsArtifact": f"thermal-stability-diagnostics-filament-{phase}.json",
        "sampledBudgetTiers": [budget_tier, budget_tier, budget_tier],
    }


def _valid_report(backend: str = "filament", oscillation_count: int = 3) -> dict:
    return {
        "schemaVersion": 1,
        "suiteName": "ThermalStabilityInstrumentationTest",
        "backend": backend,
        "deviceSdkInt": 34,
        "phases": [
            _valid_phase("nominal", "FULL", "NONE", 0.25, "NORMAL", False),
            _valid_phase("elevated", "BALANCED", "ELEVATED", 0.82, "PRE_THROTTLE", True),
            _valid_phase("throttling", "CONSERVE", "THROTTLING", 0.96, "THROTTLED", True),
            _valid_phase("recovery", "FULL", "NONE", 0.20, "NORMAL", False),
        ],
        "oscillationCount": oscillation_count,
        "maxAllowedOscillations": 8,
        "governorRamp": {
            "tierTransitions": ["FULL", "BALANCED", "CONSERVE", "BALANCED", "FULL"],
            "oscillationCount": 4,
            "sawFullToBalanced": True,
            "sawBalancedToConserve": True,
            "sawConserveToBalanced": True,
            "sawBalancedToFull": True,
            "sawPreferPowerEfficiencyTrue": True,
            "sawPreferPowerEfficiencyFalseAfterRecovery": True,
        },
        "passed": True,
    }


def _valid_diagnostics_snapshot() -> dict:
    return {
        "schemaVersion": 1,
        "regionName": "Mock Isle",
        "thermalGovernor": {
            "budgetTier": "CONSERVE",
            "emaFrameTimeMs": 22.1,
            "targetFrameTimeMs": 33.33,
            "thermalPressure": "THROTTLING",
            "thermalHeadroom": 0.96,
            "thermalHeadroomTier": "THROTTLED",
            "effectiveBatterySaver": False,
            "androidGameMode": "STANDARD",
            "preferPowerEfficiency": True,
            "gpuOverloaded": False,
        },
    }


class VerifyThermalStabilityReportTest(unittest.TestCase):
    def test_valid_reports_and_diagnostics_snapshots_pass(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "thermal-stability-report-filament.json").write_text(
                json.dumps(_valid_report("filament")),
                encoding="utf-8",
            )
            (root / "thermal-stability-report-gles.json").write_text(
                json.dumps(_valid_report("gles")),
                encoding="utf-8",
            )
            (root / "thermal-stability-diagnostics-filament-throttling.json").write_text(
                json.dumps(_valid_diagnostics_snapshot()),
                encoding="utf-8",
            )

            summaries, diag_count, errors = verifier.verify_directory(str(root))
            self.assertEqual(errors, [])
            self.assertEqual(len(summaries), 2)
            self.assertEqual(diag_count, 1)
            self.assertTrue(all(s["passed"] for s in summaries))

            md = verifier.render_markdown_summary("Thermal Report", summaries, diag_count, errors)
            self.assertIn("`filament`", md)
            self.assertIn("`gles`", md)

    def test_oscillation_limit_breach_fails(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            report = _valid_report("filament", oscillation_count=12)
            (root / "thermal-stability-report-filament.json").write_text(
                json.dumps(report),
                encoding="utf-8",
            )

            _, _, errors = verifier.verify_directory(str(root))
            self.assertTrue(any("exceeds maxAllowedOscillations" in e for e in errors), errors)

    def test_missing_thermal_governor_field_in_diagnostics_fails(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "thermal-stability-report-filament.json").write_text(
                json.dumps(_valid_report("filament")),
                encoding="utf-8",
            )
            broken = _valid_diagnostics_snapshot()
            del broken["thermalGovernor"]["preferPowerEfficiency"]
            (root / "thermal-stability-diagnostics-filament-throttling.json").write_text(
                json.dumps(broken),
                encoding="utf-8",
            )

            _, _, errors = verifier.verify_directory(str(root))
            self.assertTrue(any("preferPowerEfficiency" in e for e in errors), errors)

    def test_missing_reports_fails_unless_allow_missing(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            _, _, errors = verifier.verify_directory(tmp, require_reports=True)
            self.assertTrue(errors)
            _, _, allowed_errors = verifier.verify_directory(tmp, require_reports=False)
            self.assertEqual(allowed_errors, [])


if __name__ == "__main__":
    unittest.main()
