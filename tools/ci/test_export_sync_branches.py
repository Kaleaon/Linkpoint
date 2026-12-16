#!/usr/bin/env python3
"""Unit tests for tools/ci/export_sync_branches.py and .github/workflows/sync-branches.yml."""

from __future__ import annotations

import json
import os
import stat
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[2]
EXPORT_SCRIPT = REPO_ROOT / "tools/ci/export_sync_branches.py"
SYNC_WORKFLOW = REPO_ROOT / ".github/workflows/sync-branches.yml"

sys.path.insert(0, str(REPO_ROOT / "tools/ci"))
import export_sync_branches  # noqa: E402


class ExportSyncBranchesTest(unittest.TestCase):
    def _git(self, cwd: Path, *args: str) -> str:
        return subprocess.check_output(["git", *args], cwd=cwd, text=True).strip()

    def _create_synthetic_repo(self) -> tuple[Path, Path, str]:
        base = Path(self.enterContext(tempfile.TemporaryDirectory()))
        remote = base / "remote.git"
        remote.mkdir()
        self._git(remote, "init", "--bare", "-b", "main")

        work = base / "work"
        work.mkdir()
        self._git(work, "init", "-b", "main")
        self._git(work, "config", "user.email", "ci@example.com")
        self._git(work, "config", "user.name", "CI")
        self._git(work, "remote", "add", "origin", str(remote))

        files: dict[str, tuple[str, bool]] = {
            # import-build allowlisted exact files
            "settings.gradle.kts": ('rootProject.name = "demo"\n', False),
            "build.gradle.kts": ("// root build\n", False),
            "gradle.properties": ("org.gradle.jvmargs=-Xmx2g\n", False),
            "gradlew": ("#!/usr/bin/env sh\necho gradlew\n", True),
            "gradlew.bat": ("@echo off\n", False),
            "app/build.gradle.kts": ("// app build\n", False),
            "core/build.gradle.kts": ("// core build\n", False),
            "LICENSE": ("Apache-2.0\n", False),
            ".gitignore": ("build/\n", False),
            ".gitattributes": ("* text=auto\n", False),
            # import-build allowlisted directories
            "app/src/main/kotlin/App.kt": ("class App\n", False),
            "app/src/debug/AndroidManifest.xml": ("<manifest/>\n", False),
            "core/src/main/kotlin/Core.kt": ("class Core\n", False),
            "gradle/libs.versions.toml": ("[versions]\n", False),
            # tests-only allowlisted directories
            "app/src/test/kotlin/AppTest.kt": ("class AppTest\n", False),
            "app/src/androidTest/kotlin/AppAndroidTest.kt": ("class AppAndroidTest\n", False),
            "app/src/benchmarkTest/kotlin/AppBench.kt": ("class AppBench\n", False),
            "core/src/test/kotlin/CoreTest.kt": ("class CoreTest\n", False),
            "core/src/testFixtures/kotlin/FakeGrid.kt": ("class FakeGrid\n", False),
            "core/src/liveTest/kotlin/LiveTest.kt": ("class LiveTest\n", False),
            "core/src/benchmarkTest/kotlin/CoreBench.kt": ("class CoreBench\n", False),
            "mockgrid/src/main/kotlin/MockGrid.kt": ("class MockGrid\n", False),
            "test-vectors/sample.bin": ("vector-data\n", False),
            # non-build tooling/docs excluded from both
            "README.md": ("# Demo\n", False),
            "docs/guide.md": ("# Guide\n", False),
            "tools/ci/helper.py": ("print('hi')\n", False),
            ".github/workflows/ci.yml": ("name: CI\n", False),
        }

        for rel, (content, executable) in files.items():
            path = work / rel
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(content, encoding="utf-8")
            if executable:
                path.chmod(path.stat().st_mode | stat.S_IXUSR | stat.S_IXGRP | stat.S_IXOTH)

        self._git(work, "add", ".")
        self._git(work, "commit", "-m", "initial")
        self._git(work, "push", "-u", "origin", "main")
        sha = self._git(work, "rev-parse", "HEAD")

        # Also drop an untracked build file to ensure git ls-files ignores it.
        untracked = work / "app/src/main/untracked.tmp"
        untracked.write_text("do not export\n", encoding="utf-8")

        return remote, work, sha

    def test_exports_allowlisted_trees_and_manifest(self) -> None:
        _, work, sha = self._create_synthetic_repo()
        out_dir = Path(self.enterContext(tempfile.TemporaryDirectory())) / "staging"

        proc = subprocess.run(
            [
                sys.executable,
                str(EXPORT_SCRIPT),
                "--source-dir",
                str(work),
                "--output-dir",
                str(out_dir),
                "--max-import-files",
                "999",
            ],
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(proc.returncode, 0, msg=proc.stderr)

        import_dir = out_dir / "import-build"
        tests_dir = out_dir / "tests-only"

        import_files = sorted(
            p.relative_to(import_dir).as_posix() for p in import_dir.rglob("*") if p.is_file()
        )
        self.assertEqual(len(import_files), 14)
        self.assertIn("app/src/main/kotlin/App.kt", import_files)
        self.assertIn("app/src/debug/AndroidManifest.xml", import_files)
        self.assertIn("core/src/main/kotlin/Core.kt", import_files)
        self.assertIn("gradle/libs.versions.toml", import_files)
        self.assertIn("gradlew", import_files)
        self.assertTrue(os.access(import_dir / "gradlew", os.X_OK))

        # Ensure excluded paths and untracked files never appear in import-build.
        for forbidden in (
            "mockgrid/src/main/kotlin/MockGrid.kt",
            "test-vectors/sample.bin",
            "app/src/test/kotlin/AppTest.kt",
            "app/src/androidTest/kotlin/AppAndroidTest.kt",
            "core/src/test/kotlin/CoreTest.kt",
            "core/src/testFixtures/kotlin/FakeGrid.kt",
            "README.md",
            "tools/ci/helper.py",
            "app/src/main/untracked.tmp",
        ):
            self.assertNotIn(forbidden, import_files)

        tests_files = sorted(
            p.relative_to(tests_dir).as_posix() for p in tests_dir.rglob("*") if p.is_file()
        )
        self.assertEqual(len(tests_files), 10)  # 9 test/fixture files + SYNC_MANIFEST.json
        self.assertIn("SYNC_MANIFEST.json", tests_files)
        self.assertIn("mockgrid/src/main/kotlin/MockGrid.kt", tests_files)
        self.assertIn("test-vectors/sample.bin", tests_files)
        self.assertIn("core/src/testFixtures/kotlin/FakeGrid.kt", tests_files)
        self.assertNotIn("app/src/main/kotlin/App.kt", tests_files)
        self.assertNotIn("README.md", tests_files)

        manifest = json.loads((tests_dir / "SYNC_MANIFEST.json").read_text(encoding="utf-8"))
        self.assertEqual(manifest["source_sha"], sha)
        self.assertEqual(manifest["branch"], "tests-only")
        self.assertEqual(manifest["import_build_file_count"], 14)
        self.assertEqual(manifest["tests_only_file_count"], 9)
        self.assertEqual(manifest["tests_only_total_files"], 10)

    def test_budget_gate_fails_and_prints_per_directory_counts(self) -> None:
        _, work, _ = self._create_synthetic_repo()
        out_dir = Path(self.enterContext(tempfile.TemporaryDirectory())) / "staging"

        proc = subprocess.run(
            [
                sys.executable,
                str(EXPORT_SCRIPT),
                "--source-dir",
                str(work),
                "--output-dir",
                str(out_dir),
                "--max-import-files",
                "10",
            ],
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertNotEqual(proc.returncode, 0)
        self.assertIn("file budget exceeded", proc.stderr)
        self.assertIn("Per-directory file counts:", proc.stderr)
        self.assertIn("app/src/main/:", proc.stderr)
        self.assertFalse((out_dir / "import-build").exists())
        self.assertFalse((out_dir / "tests-only").exists())

    def test_publish_creates_fast_forwards_and_skips_unchanged_branches_atomically(self) -> None:
        remote, work, sha1 = self._create_synthetic_repo()
        out_dir = Path(self.enterContext(tempfile.TemporaryDirectory())) / "staging"

        export_sync_branches.export_sync_trees(source_dir=work, output_dir=out_dir)
        first = export_sync_branches.publish_staged_branches(
            repo_dir=work,
            staging_dir=out_dir,
            remote="origin",
            source_sha=sha1,
        )
        self.assertIsNotNone(first["import-build"])
        self.assertIsNotNone(first["tests-only"])

        # Verify remote branches exist and contain expected trees.
        remote_import_files = self._git(remote, "ls-tree", "-r", "--name-only", "import-build").splitlines()
        self.assertEqual(len(remote_import_files), 14)
        self.assertIn("gradlew", remote_import_files)
        remote_tests_files = self._git(remote, "ls-tree", "-r", "--name-only", "tests-only").splitlines()
        self.assertEqual(len(remote_tests_files), 10)
        self.assertIn("SYNC_MANIFEST.json", remote_tests_files)

        # Re-publishing the exact same tree is a no-op.
        noop = export_sync_branches.publish_staged_branches(
            repo_dir=work,
            staging_dir=out_dir,
            remote="origin",
            source_sha=sha1,
        )
        self.assertIsNone(noop["import-build"])
        self.assertIsNone(noop["tests-only"])

        # Updating main and re-exporting fast-forwards both branches cleanly.
        (work / "app/src/main/kotlin/App.kt").write_text("class AppV2\n", encoding="utf-8")
        self._git(work, "add", "app/src/main/kotlin/App.kt")
        self._git(work, "commit", "-m", "update app")
        self._git(work, "push", "origin", "main")
        sha2 = self._git(work, "rev-parse", "HEAD")

        export_sync_branches.export_sync_trees(source_dir=work, output_dir=out_dir)
        second = export_sync_branches.publish_staged_branches(
            repo_dir=work,
            staging_dir=out_dir,
            remote="origin",
            source_sha=sha2,
        )
        self.assertIsNotNone(second["import-build"])
        self.assertIsNotNone(second["tests-only"])
        self.assertEqual(
            self._git(remote, "rev-parse", "import-build^"),
            first["import-build"],
        )
        self.assertEqual(
            self._git(remote, "rev-parse", "tests-only^"),
            first["tests-only"],
        )

    def test_actual_repository_export_meets_file_budget_and_exclusions(self) -> None:
        out_dir = Path(self.enterContext(tempfile.TemporaryDirectory())) / "repo-staging"
        result = export_sync_branches.export_sync_trees(
            source_dir=REPO_ROOT,
            output_dir=out_dir,
            max_import_files=999,
        )
        self.assertLessEqual(result.import_build_count, 999)
        self.assertGreater(result.import_build_count, 0)
        self.assertGreater(result.tests_only_count, 0)

        for rel in result.import_build_files:
            self.assertFalse(rel.startswith("mockgrid/"), msg=f"unexpected mockgrid file: {rel}")
            self.assertFalse(rel.startswith("test-vectors/"), msg=f"unexpected test-vectors file: {rel}")
            self.assertNotIn("/src/test/", rel)
            self.assertNotIn("/src/androidTest/", rel)
            self.assertNotIn("/src/benchmarkTest/", rel)
            self.assertNotIn("/src/liveTest/", rel)
            self.assertNotIn("/src/testFixtures/", rel)

        manifest = json.loads(result.manifest_path.read_text(encoding="utf-8"))
        head_sha = self._git(REPO_ROOT, "rev-parse", "HEAD")
        self.assertEqual(manifest["source_sha"], head_sha)
        self.assertEqual(manifest["import_build_file_count"], result.import_build_count)
        self.assertEqual(manifest["tests_only_file_count"], result.tests_only_count)

    def test_sync_workflow_configuration_guardrails(self) -> None:
        self.assertTrue(SYNC_WORKFLOW.is_file(), msg="sync-branches.yml must exist")
        text = SYNC_WORKFLOW.read_text(encoding="utf-8")
        self.assertIn("branches: [main]", text)
        self.assertIn("workflow_dispatch:", text)
        self.assertIn("cancel-in-progress: false", text)
        self.assertIn("contents: read", text)
        self.assertIn("contents: write", text)
        self.assertIn("./.github/actions/setup-android-sdk", text)
        self.assertIn(":app:assembleDebug", text)
        self.assertIn(":app:assembleRelease", text)
        self.assertIn("--dependency-verification=strict", text)
        self.assertIn("--max-import-files 999", text)
        self.assertIn("--publish-from-staging", text)


if __name__ == "__main__":
    unittest.main()
