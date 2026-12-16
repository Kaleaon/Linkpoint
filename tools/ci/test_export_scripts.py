#!/usr/bin/env python3
"""Unit tests for scripts/export-import-build.sh and scripts/export-test-suite.sh."""

from __future__ import annotations

import subprocess
import tempfile
import unittest
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[2]
EXPORT_IMPORT_SCRIPT = REPO_ROOT / "scripts/export-import-build.sh"
EXPORT_TESTS_SCRIPT = REPO_ROOT / "scripts/export-test-suite.sh"


class ExportScriptsTest(unittest.TestCase):
    def test_export_import_build_enforces_under_1000_files_and_keeps_build_files(self) -> None:
        out_dir = Path(self.enterContext(tempfile.TemporaryDirectory())) / "import-build"
        result = subprocess.run(
            [str(EXPORT_IMPORT_SCRIPT), "--output", str(out_dir)],
            cwd=REPO_ROOT,
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(result.returncode, 0, msg=f"stdout:\n{result.stdout}\nstderr:\n{result.stderr}")

        exported_files = [p for p in out_dir.rglob("*") if p.is_file()]
        self.assertGreater(len(exported_files), 500)
        self.assertLess(len(exported_files), 1000)

        for required in (
            "settings.gradle.kts",
            "build.gradle.kts",
            "gradle.properties",
            "gradle/libs.versions.toml",
            "gradlew",
            "core/build.gradle.kts",
            "app/build.gradle.kts",
        ):
            self.assertTrue((out_dir / required).is_file(), msg=f"Missing required build file: {required}")

        for excluded in (
            "app/src/test",
            "app/src/androidTest",
            "app/src/benchmarkTest",
            "core/src/test",
            "core/src/testFixtures",
            "core/src/liveTest",
            "core/src/benchmarkTest",
            "mockgrid",
            "test-vectors",
            ".github",
            "public",
        ):
            self.assertFalse((out_dir / excluded).exists(), msg=f"Excluded path present in import-build: {excluded}")

    def test_export_import_build_rejects_limit_exceeded(self) -> None:
        out_dir = Path(self.enterContext(tempfile.TemporaryDirectory())) / "import-build-small"
        result = subprocess.run(
            [str(EXPORT_IMPORT_SCRIPT), "--output", str(out_dir), "--max-files", "10"],
            cwd=REPO_ROOT,
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("exceeds limit", result.stderr)

    def test_export_test_suite_exports_tests_mockgrid_and_readme(self) -> None:
        out_dir = Path(self.enterContext(tempfile.TemporaryDirectory())) / "tests-only"
        result = subprocess.run(
            [str(EXPORT_TESTS_SCRIPT), "--output", str(out_dir), "--source-ref", "deadbeef1234"],
            cwd=REPO_ROOT,
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(result.returncode, 0, msg=f"stdout:\n{result.stdout}\nstderr:\n{result.stderr}")

        for expected in (
            "app/src/test",
            "app/src/androidTest",
            "app/src/benchmarkTest",
            "core/src/test",
            "core/src/testFixtures",
            "core/src/liveTest",
            "core/src/benchmarkTest",
            "mockgrid/build.gradle.kts",
            "test-vectors",
            "README.md",
        ):
            self.assertTrue((out_dir / expected).exists(), msg=f"Missing expected test-suite path: {expected}")

        readme = (out_dir / "README.md").read_text(encoding="utf-8")
        self.assertIn("deadbeef1234", readme)
        self.assertIn("import-build", readme)

        for excluded in ("app/src/main", "core/src/main", "settings.gradle.kts"):
            self.assertFalse((out_dir / excluded).exists(), msg=f"Production path leaked into tests-only: {excluded}")


if __name__ == "__main__":
    unittest.main()
