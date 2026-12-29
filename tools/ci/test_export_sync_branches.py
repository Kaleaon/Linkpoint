#!/usr/bin/env python3
"""Unit tests for tools/ci/export_sync_branches.py and .github/workflows/sync-branches.yml."""

from __future__ import annotations

import io
import json
import os
import stat
import subprocess
import sys
import tempfile
import textwrap
import unittest
import zipfile
from pathlib import Path
from unittest import mock

REPO_ROOT = Path(__file__).resolve().parents[2]
EXPORT_SCRIPT = REPO_ROOT / "tools/ci/export_sync_branches.py"
SYNC_WORKFLOW = REPO_ROOT / ".github/workflows/sync-branches.yml"
LEGACY_SYNC_WORKFLOW = REPO_ROOT / ".github/workflows/sync-import-build.yml"

sys.path.insert(0, str(REPO_ROOT / "tools/ci"))
import check_import_build_budget  # noqa: E402
import export_sync_branches  # noqa: E402
import import_build_manifest  # noqa: E402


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
            "compose_stability.conf": ("app.linkpoint.core.model.ParcelInfo\n", False),
            "gradle.properties": ("org.gradle.jvmargs=-Xmx2g\n", False),
            "gradlew": ("#!/usr/bin/env sh\necho gradlew\n", True),
            "gradlew.bat": ("@echo off\n", False),
            "app/build.gradle.kts": ("// app build\n", False),
            "core/build.gradle.kts": ("// core build\n", False),
            "LICENSE": ("Apache-2.0\n", False),
            ".gitignore": ("build/\n", False),
            ".gitattributes": ("* text=auto\n", False),
            "tools/compile_materials.sh": ("#!/usr/bin/env bash\necho compile\n", True),
            "tools/ci/filament_matc.sha256": ("0" * 64 + "  filament-v1.81.1-linux.tgz\n", False),
            "tools/ci/setup_filament_matc.sh": ("#!/usr/bin/env bash\necho setup\n", True),
            # import-build allowlisted directories
            "app/src/main/kotlin/App.kt": ("class App\n", False),
            "app/src/debug/AndroidManifest.xml": ("<manifest/>\n", False),
            "core/src/main/kotlin/Core.kt": ("class Core\n", False),
            "gradle/libs.versions.toml": ("[versions]\n", False),
            "materials/prim.mat": ("material { name : Prim }\n", False),
            # tests-only allowlisted directories
            "app/src/test/kotlin/AppTest.kt": ("class AppTest\n", False),
            "app/src/androidTest/kotlin/AppAndroidTest.kt": ("class AppAndroidTest\n", False),
            "app/src/benchmarkTest/kotlin/AppBench.kt": ("class AppBench\n", False),
            "core/src/test/kotlin/CoreTest.kt": ("class CoreTest\n", False),
            "core/src/testFixtures/kotlin/FakeGrid.kt": ("class FakeGrid\n", False),
            "core/src/liveTest/kotlin/LiveTest.kt": ("class LiveTest\n", False),
            "core/src/benchmarkTest/kotlin/CoreBench.kt": ("class CoreBench\n", False),
            "core/src/settingsTest/kotlin/SettingsTest.kt": ("class SettingsTest\n", False),
            "wear/src/test/kotlin/WearTest.kt": ("class WearTest\n", False),
            "wear/src/androidTest/kotlin/WearAndroidTest.kt": ("class WearAndroidTest\n", False),
            "mockgrid/src/main/kotlin/MockGrid.kt": ("class MockGrid\n", False),
            "test-vectors/sample.bin": ("vector-data\n", False),
            "tools/opensim/live.py": ("print('opensim')\n", False),
            "tools/j2k/make-fixtures.sh": ("#!/usr/bin/env sh\n", True),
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
        self.assertEqual(len(import_files), 19)
        self.assertIn("compose_stability.conf", import_files)
        self.assertIn("app/src/main/kotlin/App.kt", import_files)
        self.assertIn("app/src/debug/AndroidManifest.xml", import_files)
        self.assertIn("core/src/main/kotlin/Core.kt", import_files)
        self.assertIn("gradle/libs.versions.toml", import_files)
        self.assertIn("materials/prim.mat", import_files)
        self.assertIn("tools/compile_materials.sh", import_files)
        self.assertIn("tools/ci/filament_matc.sha256", import_files)
        self.assertIn("tools/ci/setup_filament_matc.sh", import_files)
        self.assertIn("gradlew", import_files)
        self.assertTrue(os.access(import_dir / "gradlew", os.X_OK))
        self.assertTrue(os.access(import_dir / "tools/compile_materials.sh", os.X_OK))
        self.assertTrue(os.access(import_dir / "tools/ci/setup_filament_matc.sh", os.X_OK))

        # Ensure excluded paths and untracked files never appear in import-build.
        for forbidden in (
            "mockgrid/src/main/kotlin/MockGrid.kt",
            "test-vectors/sample.bin",
            "app/src/test/kotlin/AppTest.kt",
            "app/src/androidTest/kotlin/AppAndroidTest.kt",
            "core/src/test/kotlin/CoreTest.kt",
            "core/src/testFixtures/kotlin/FakeGrid.kt",
            "core/src/settingsTest/kotlin/SettingsTest.kt",
            "wear/src/test/kotlin/WearTest.kt",
            "wear/src/androidTest/kotlin/WearAndroidTest.kt",
            "README.md",
            "tools/ci/helper.py",
            "tools/opensim/live.py",
            "tools/j2k/make-fixtures.sh",
            "app/src/main/untracked.tmp",
        ):
            self.assertNotIn(forbidden, import_files)

        tests_files = sorted(
            p.relative_to(tests_dir).as_posix() for p in tests_dir.rglob("*") if p.is_file()
        )
        self.assertEqual(len(tests_files), 15)  # 14 test/fixture/harness files + SYNC_MANIFEST.json
        self.assertIn("SYNC_MANIFEST.json", tests_files)
        self.assertIn("mockgrid/src/main/kotlin/MockGrid.kt", tests_files)
        self.assertIn("test-vectors/sample.bin", tests_files)
        self.assertIn("core/src/testFixtures/kotlin/FakeGrid.kt", tests_files)
        self.assertIn("core/src/settingsTest/kotlin/SettingsTest.kt", tests_files)
        self.assertIn("wear/src/test/kotlin/WearTest.kt", tests_files)
        self.assertIn("wear/src/androidTest/kotlin/WearAndroidTest.kt", tests_files)
        self.assertIn("tools/opensim/live.py", tests_files)
        self.assertIn("tools/j2k/make-fixtures.sh", tests_files)
        self.assertTrue(os.access(tests_dir / "tools/j2k/make-fixtures.sh", os.X_OK))
        self.assertNotIn("tools/ci/helper.py", tests_files)
        self.assertNotIn("app/src/main/kotlin/App.kt", tests_files)
        self.assertNotIn("README.md", tests_files)

        manifest = json.loads((tests_dir / "SYNC_MANIFEST.json").read_text(encoding="utf-8"))
        self.assertEqual(manifest["source_sha"], sha)
        self.assertEqual(manifest["branch"], "tests-only")
        self.assertEqual(manifest["import_build_file_count"], 19)
        self.assertEqual(manifest["tests_only_file_count"], 14)
        self.assertEqual(manifest["tests_only_total_files"], 15)
        self.assertIn("wear/src/test/", manifest["included_prefixes"])
        self.assertIn("wear/src/androidTest/", manifest["included_prefixes"])
        self.assertIn("tools/opensim/", manifest["included_prefixes"])
        self.assertIn("tools/j2k/", manifest["included_prefixes"])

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
        self.assertEqual(len(remote_import_files), 19)
        self.assertIn("compose_stability.conf", remote_import_files)
        self.assertIn("gradlew", remote_import_files)
        self.assertIn("materials/prim.mat", remote_import_files)
        self.assertIn("tools/compile_materials.sh", remote_import_files)
        self.assertIn("tools/ci/filament_matc.sha256", remote_import_files)
        self.assertIn("tools/ci/setup_filament_matc.sh", remote_import_files)
        remote_import_modes = {
            line.split("\t", 1)[1]: line.split(" ", 1)[0]
            for line in self._git(remote, "ls-tree", "-r", "import-build").splitlines()
        }
        self.assertEqual(remote_import_modes["tools/compile_materials.sh"], "100755")
        self.assertEqual(remote_import_modes["tools/ci/setup_filament_matc.sh"], "100755")
        remote_tests_files = self._git(remote, "ls-tree", "-r", "--name-only", "tests-only").splitlines()
        self.assertEqual(len(remote_tests_files), 15)
        self.assertIn("SYNC_MANIFEST.json", remote_tests_files)
        self.assertIn("tools/opensim/live.py", remote_tests_files)
        self.assertIn("tools/j2k/make-fixtures.sh", remote_tests_files)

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
            self.assertFalse(rel.startswith("tools/opensim/"), msg=f"unexpected tools/opensim file: {rel}")
            self.assertFalse(rel.startswith("tools/j2k/"), msg=f"unexpected tools/j2k file: {rel}")
            self.assertFalse(rel.startswith("wear/"), msg=f"unexpected wear file: {rel}")
            self.assertNotIn("/src/test/", rel)
            self.assertNotIn("/src/androidTest/", rel)
            self.assertNotIn("/src/benchmarkTest/", rel)
            self.assertNotIn("/src/liveTest/", rel)
            self.assertNotIn("/src/settingsTest/", rel)
            self.assertNotIn("/src/testFixtures/", rel)

        self.assertTrue(
            any(rel.startswith("materials/") and rel.endswith(".mat") for rel in result.import_build_files),
            msg="import-build export must include materials/*.mat shader sources",
        )
        self.assertIn("tools/compile_materials.sh", result.import_build_files)
        self.assertIn("tools/ci/filament_matc.sha256", result.import_build_files)
        self.assertIn("tools/ci/setup_filament_matc.sh", result.import_build_files)
        self.assertTrue(os.access(result.import_build_dir / "tools/compile_materials.sh", os.X_OK))
        self.assertTrue(os.access(result.import_build_dir / "tools/ci/setup_filament_matc.sh", os.X_OK))

        self.assertTrue(
            any(rel.startswith("wear/src/test/") for rel in result.tests_only_files),
            msg="tests-only export must retain wear/src/test/ unit test files",
        )
        self.assertFalse(
            any(rel.startswith("wear/src/main/") for rel in result.tests_only_files),
            msg="tests-only export must exclude wear/src/main/ production files",
        )
        self.assertTrue(
            any(rel.startswith("tools/opensim/") for rel in result.tests_only_files),
            msg="tests-only export must retain tools/opensim/ harness files",
        )
        self.assertTrue(
            any(rel.startswith("tools/j2k/") for rel in result.tests_only_files),
            msg="tests-only export must retain tools/j2k/ harness files",
        )

        manifest = json.loads(result.manifest_path.read_text(encoding="utf-8"))
        head_sha = self._git(REPO_ROOT, "rev-parse", "HEAD")
        self.assertEqual(manifest["source_sha"], head_sha)
        self.assertEqual(manifest["import_build_file_count"], result.import_build_count)
        self.assertEqual(manifest["tests_only_file_count"], result.tests_only_count)
        self.assertIn("wear/src/test/", manifest["included_prefixes"])
        self.assertIn("wear/src/androidTest/", manifest["included_prefixes"])
        self.assertIn("tools/opensim/", manifest["included_prefixes"])
        self.assertIn("tools/j2k/", manifest["included_prefixes"])

    def test_directory_bucket_reports_wear_source_sets(self) -> None:
        self.assertEqual(
            export_sync_branches.directory_bucket("wear/src/test/kotlin/app/linkpoint/wear/WearTest.kt"),
            "wear/src/test/",
        )
        self.assertEqual(
            export_sync_branches.directory_bucket("wear/src/androidTest/kotlin/WearAndroidTest.kt"),
            "wear/src/androidTest/",
        )
        self.assertEqual(export_sync_branches.directory_bucket("wear/build.gradle.kts"), "wear/")
        self.assertEqual(
            export_sync_branches.directory_bucket("app/src/main/kotlin/App.kt"),
            "app/src/main/",
        )
        self.assertEqual(
            export_sync_branches.directory_bucket("core/src/test/kotlin/CoreTest.kt"),
            "core/src/test/",
        )

    def _external_repo_git_redirect_env(self, slug: str, local_bare_repo: Path) -> dict[str, str]:
        """Map the pinned GitHub HTTPS URL for `slug` to a local bare repo via Git config."""
        return {
            "GIT_CONFIG_COUNT": "1",
            "GIT_CONFIG_KEY_0": f"url.{local_bare_repo.as_posix()}.insteadOf",
            "GIT_CONFIG_VALUE_0": f"https://github.com/{slug}.git",
        }

    def test_external_repo_url_rejects_non_slug_inputs(self) -> None:
        self.assertEqual(
            export_sync_branches._resolve_external_repo_url("Kaleaon/Linkpoint-Android-Tests"),
            "https://github.com/Kaleaon/Linkpoint-Android-Tests.git",
        )
        self.assertEqual(
            export_sync_branches._resolve_external_repo_url("  org-1/repo_name.2  "),
            "https://github.com/org-1/repo_name.2.git",
        )

        invalid_specs = (
            "",
            "   ",
            "http://github.com/Kaleaon/Linkpoint-Android-Tests.git",
            "http://evil.example/Kaleaon/repo.git",
            "https://github.com/Kaleaon/Linkpoint-Android-Tests.git",
            "https://evil.example/Kaleaon/repo.git",
            "ssh://git@github.com/Kaleaon/Linkpoint-Android-Tests.git",
            "git@github.com:Kaleaon/Linkpoint-Android-Tests.git",
            "file:///tmp/external-tests.git",
            "/tmp/external-tests.git",
            "../Kaleaon/Linkpoint-Android-Tests",
            "Kaleaon/..",
            "Kaleaon/.",
            "Kaleaon/Linkpoint-Android-Tests.git",
            "Kaleaon/Linkpoint-Android-Tests/extra",
            "Kaleaon/Linkpoint-Android-Tests/",
            "owner/.git",
            "./repo",
            "owner/repo?foo=bar",
            "owner/repo#frag",
            "owner/repo evil",
            "just-a-repo",
            "-badowner/repo",
        )
        for bad_spec in invalid_specs:
            with self.subTest(spec=bad_spec):
                with self.assertRaises(export_sync_branches.ExportError):
                    export_sync_branches._resolve_external_repo_url(bad_spec)

    def test_external_tests_repo_mirroring_and_dry_run_skip(self) -> None:
        remote, work, sha1 = self._create_synthetic_repo()
        ext_base = Path(self.enterContext(tempfile.TemporaryDirectory()))
        ext_remote = ext_base / "external-tests.git"
        ext_remote.mkdir()
        self._git(ext_remote, "init", "--bare", "-b", "main")
        ext_slug = "Kaleaon/Linkpoint-Android-Tests"
        redirect_env = self._external_repo_git_redirect_env(ext_slug, ext_remote)

        out_dir = Path(self.enterContext(tempfile.TemporaryDirectory())) / "staging"
        export_sync_branches.export_sync_trees(source_dir=work, output_dir=out_dir)

        with mock.patch.dict(os.environ, redirect_env):
            # Dry-run skips both origin push and external mirroring.
            export_sync_branches.publish_staged_branches(
                repo_dir=work,
                staging_dir=out_dir,
                remote="origin",
                source_sha=sha1,
                dry_run=True,
                external_tests_repo=ext_slug,
                external_tests_token="dummy-secret-token",
            )
            self.assertEqual(self._git(ext_remote, "for-each-ref"), "")

            # Missing token skips external mirroring while still publishing to origin.
            first = export_sync_branches.publish_staged_branches(
                repo_dir=work,
                staging_dir=out_dir,
                remote="origin",
                source_sha=sha1,
                external_tests_repo=ext_slug,
                external_tests_token="",
            )
            self.assertIsNotNone(first["tests-only"])
            self.assertEqual(self._git(ext_remote, "for-each-ref"), "")

            # When both repo and token are provided, external repo main mirrors tests-only
            # even when origin/tests-only is already up to date.
            export_sync_branches.publish_staged_branches(
                repo_dir=work,
                staging_dir=out_dir,
                remote="origin",
                source_sha=sha1,
                external_tests_repo=ext_slug,
                external_tests_token="dummy-secret-token",
            )
            self.assertEqual(
                self._git(ext_remote, "rev-parse", "refs/heads/main^{tree}"),
                self._git(remote, "rev-parse", "refs/heads/tests-only^{tree}"),
            )
            ext_files = self._git(ext_remote, "ls-tree", "-r", "--name-only", "main").splitlines()
            self.assertIn("SYNC_MANIFEST.json", ext_files)
            self.assertEqual(len(ext_files), 15)

            # CLI invocation reads LINKPOINT_TESTS_REPO / TESTS_REPO_TOKEN from env without leaking token.
            (work / "core/src/test/kotlin/CoreTest.kt").write_text("class CoreTestV2\n", encoding="utf-8")
            self._git(work, "add", "core/src/test/kotlin/CoreTest.kt")
            self._git(work, "commit", "-m", "update test")
            self._git(work, "push", "origin", "main")
            sha2 = self._git(work, "rev-parse", "HEAD")

            export_sync_branches.export_sync_trees(source_dir=work, output_dir=out_dir)
            secret_token = "ghp_super_secret_token_never_log_me"
            cli_env = os.environ.copy()
            cli_env["LINKPOINT_TESTS_REPO"] = ext_slug
            cli_env["TESTS_REPO_TOKEN"] = secret_token
            proc = subprocess.run(
                [
                    sys.executable,
                    str(EXPORT_SCRIPT),
                    "--source-dir",
                    str(work),
                    "--publish-from-staging",
                    str(out_dir),
                    "--remote",
                    "origin",
                    "--source-sha",
                    sha2,
                ],
                env=cli_env,
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertEqual(proc.returncode, 0, msg=proc.stderr)
            self.assertNotIn(secret_token, proc.stdout)
            self.assertNotIn(secret_token, proc.stderr)
            self.assertIn("Mirrored tests-only to external repo", proc.stdout)
            self.assertEqual(
                self._git(ext_remote, "rev-parse", "refs/heads/main^{tree}"),
                self._git(remote, "rev-parse", "refs/heads/tests-only^{tree}"),
            )

    def test_external_mirror_skipped_when_origin_push_fails_and_redacts_token(self) -> None:
        _, work, sha1 = self._create_synthetic_repo()
        out_dir = Path(self.enterContext(tempfile.TemporaryDirectory())) / "staging"
        export_sync_branches.export_sync_trees(source_dir=work, output_dir=out_dir)

        secret_token = "ghs_secret_token_987654321"

        # 1. If atomic origin push fails, external mirror must not be called.
        real_run_git = export_sync_branches._run_git

        def fail_origin_push(args, cwd, env=None):
            if args and args[0] == "push" and "--atomic" in args:
                return subprocess.CompletedProcess(
                    ["git", *args], 1, "", "simulated origin push failure"
                )
            return real_run_git(args, cwd=cwd, env=env)

        with (
            mock.patch.object(export_sync_branches, "_run_git", side_effect=fail_origin_push),
            mock.patch.object(
                export_sync_branches, "_mirror_tests_only_to_external_repo"
            ) as mirror_mock,
        ):
            with self.assertRaises(export_sync_branches.ExportError):
                export_sync_branches.publish_staged_branches(
                    repo_dir=work,
                    staging_dir=out_dir,
                    remote="origin",
                    source_sha=sha1,
                    external_tests_repo="Kaleaon/Linkpoint-Android-Tests",
                    external_tests_token=secret_token,
                )
            mirror_mock.assert_not_called()

        # 2. Direct mirror call must probe with ls-remote, use clean HTTPS URL + GIT_ASKPASS,
        # push without --force, and redact token on error.
        captured_push_calls: list[tuple[list[str], dict[str, str] | None]] = []
        captured_ls_remote_calls: list[list[str]] = []
        captured_fetch_calls: list[list[str]] = []

        def fake_mirror_push(args, cwd, env=None):
            if args and args[0] == "ls-remote":
                captured_ls_remote_calls.append(list(args))
                return subprocess.CompletedProcess(["git", *args], 0, "", "")
            if args and args[0] == "fetch":
                captured_fetch_calls.append(list(args))
                return subprocess.CompletedProcess(["git", *args], 1, "", "unexpected fetch")
            if args and args[0] == "push":
                captured_push_calls.append((list(args), env))
                return subprocess.CompletedProcess(
                    ["git", *args], 1, "", f"fatal: auth failed for {secret_token}"
                )
            return real_run_git(args, cwd=cwd, env=env)

        with mock.patch.object(export_sync_branches, "_run_git", side_effect=fake_mirror_push):
            with self.assertRaises(export_sync_branches.ExportError) as ctx:
                export_sync_branches._mirror_tests_only_to_external_repo(
                    tests_dir=out_dir / "tests-only",
                    external_repo="Kaleaon/Linkpoint-Android-Tests",
                    token=secret_token,
                    source_sha=sha1,
                    author_name="CI",
                    author_email="ci@example.com",
                )

        self.assertNotIn(secret_token, str(ctx.exception))
        self.assertIn("***", str(ctx.exception))
        self.assertEqual(
            captured_ls_remote_calls,
            [["ls-remote", "--heads", "external", "refs/heads/main"]],
        )
        self.assertEqual(captured_fetch_calls, [])
        self.assertEqual(len(captured_push_calls), 1)
        git_args, git_env = captured_push_calls[0]
        self.assertEqual(git_args[:2], ["push", "https://github.com/Kaleaon/Linkpoint-Android-Tests.git"])
        self.assertNotIn("--force", git_args)
        self.assertTrue(git_args[2].endswith(":refs/heads/main"))
        self.assertTrue(all(secret_token not in arg for arg in git_args))
        self.assertIsNotNone(git_env)
        assert git_env is not None
        self.assertEqual(git_env.get("GIT_TERMINAL_PROMPT"), "0")
        self.assertTrue(git_env.get("GIT_ASKPASS"))

    def test_import_build_parity_with_check_import_build_budget(self) -> None:
        _, work, _ = self._create_synthetic_repo()
        # Add previously drifting files to confirm both scripts agree on excluding them.
        (work / ".editorconfig").write_text("root = true\n", encoding="utf-8")
        (work / "mockgrid/build.gradle.kts").write_text("// mockgrid build\n", encoding="utf-8")
        self._git(work, "add", ".editorconfig", "mockgrid/build.gradle.kts")
        self._git(work, "commit", "-m", "add non-import-build config files")

        out_dir = Path(self.enterContext(tempfile.TemporaryDirectory())) / "synthetic-parity"
        synthetic_export = export_sync_branches.export_sync_trees(
            source_dir=work,
            output_dir=out_dir,
            max_import_files=999,
        )
        synthetic_budget = check_import_build_budget.enumerate_import_build_files(work)
        self.assertEqual(list(synthetic_export.import_build_files), synthetic_budget)
        self.assertEqual(synthetic_export.import_build_count, len(synthetic_budget))
        self.assertIn(".gitattributes", synthetic_budget)
        self.assertIn("LICENSE", synthetic_budget)
        self.assertNotIn(".editorconfig", synthetic_budget)
        self.assertNotIn("mockgrid/build.gradle.kts", synthetic_budget)

        repo_out_dir = Path(self.enterContext(tempfile.TemporaryDirectory())) / "repo-parity"
        repo_export = export_sync_branches.export_sync_trees(
            source_dir=REPO_ROOT,
            output_dir=repo_out_dir,
            max_import_files=999,
        )
        repo_budget = check_import_build_budget.enumerate_import_build_files(REPO_ROOT)
        repo_manifest = import_build_manifest.enumerate_import_build_files(REPO_ROOT)
        self.assertEqual(list(repo_export.import_build_files), repo_budget)
        self.assertEqual(repo_export.import_build_count, len(repo_budget))
        self.assertEqual(repo_budget, repo_manifest)

    def test_missing_required_build_file_fails_export(self) -> None:
        for req_file in (
            "app/build.gradle.kts",
            "compose_stability.conf",
            "tools/compile_materials.sh",
            "tools/ci/filament_matc.sha256",
        ):
            with self.subTest(required_file=req_file):
                _, work, _ = self._create_synthetic_repo()
                self._git(work, "rm", req_file)
                self._git(work, "commit", "-m", f"drop {req_file}")

                out_dir = Path(self.enterContext(tempfile.TemporaryDirectory())) / "missing-req"
                with self.assertRaises(export_sync_branches.ExportError) as ctx:
                    export_sync_branches.export_sync_trees(source_dir=work, output_dir=out_dir)
                self.assertIn(req_file, str(ctx.exception))

    def test_external_tests_repo_mirroring_and_secret_redaction(self) -> None:
        remote, work, sha1 = self._create_synthetic_repo()
        ext_remote = Path(self.enterContext(tempfile.TemporaryDirectory())) / "ext-tests.git"
        ext_remote.mkdir()
        self._git(ext_remote, "init", "--bare", "-b", "main")
        ext_slug = "Kaleaon/Linkpoint-Android-Tests"
        redirect_env = self._external_repo_git_redirect_env(ext_slug, ext_remote)

        out_dir = Path(self.enterContext(tempfile.TemporaryDirectory())) / "ext-staging"
        export_sync_branches.export_sync_trees(source_dir=work, output_dir=out_dir)

        with mock.patch.dict(os.environ, redirect_env):
            # Dry run must not push to origin or external tests repo.
            export_sync_branches.publish_staged_branches(
                repo_dir=work,
                staging_dir=out_dir,
                remote="origin",
                source_sha=sha1,
                dry_run=True,
                external_tests_repo=ext_slug,
                external_tests_token="super-secret-token-value",
            )
            self.assertEqual(self._git(ext_remote, "branch", "--list"), "")

            # Missing token skips external mirror gracefully after publishing origin.
            export_sync_branches.publish_staged_branches(
                repo_dir=work,
                staging_dir=out_dir,
                remote="origin",
                source_sha=sha1,
                external_tests_repo=ext_slug,
                external_tests_token="",
            )
            self.assertEqual(self._git(ext_remote, "branch", "--list"), "")

            # With both repo slug and token, external mirror publishes tests-only to main.
            export_sync_branches.publish_staged_branches(
                repo_dir=work,
                staging_dir=out_dir,
                remote="origin",
                source_sha=sha1,
                external_tests_repo=ext_slug,
                external_tests_token="super-secret-token-value",
            )
            ext_sha1 = self._git(ext_remote, "rev-parse", "refs/heads/main")
            ext_files = self._git(ext_remote, "ls-tree", "-r", "--name-only", "main").splitlines()
            self.assertIn("SYNC_MANIFEST.json", ext_files)
            self.assertIn("mockgrid/src/main/kotlin/MockGrid.kt", ext_files)

            # Repeat mirroring with changed test content appends a commit retaining the previous parent.
            (work / "core/src/test/kotlin/CoreTest.kt").write_text(
                "class CoreTestV2\n", encoding="utf-8"
            )
            self._git(work, "add", "core/src/test/kotlin/CoreTest.kt")
            self._git(work, "commit", "-m", "update test for repeat mirror")
            self._git(work, "push", "origin", "main")
            sha2 = self._git(work, "rev-parse", "HEAD")

            export_sync_branches.export_sync_trees(source_dir=work, output_dir=out_dir)
            export_sync_branches.publish_staged_branches(
                repo_dir=work,
                staging_dir=out_dir,
                remote="origin",
                source_sha=sha2,
                external_tests_repo=ext_slug,
                external_tests_token="super-secret-token-value",
            )
            ext_sha2 = self._git(ext_remote, "rev-parse", "refs/heads/main")
            self.assertNotEqual(ext_sha2, ext_sha1)
            self.assertEqual(self._git(ext_remote, "rev-parse", "refs/heads/main^"), ext_sha1)
            self.assertEqual(
                self._git(ext_remote, "rev-parse", "refs/heads/main^{tree}"),
                self._git(remote, "rev-parse", "refs/heads/tests-only^{tree}"),
            )

            # Re-running unchanged leaves the external remote commit SHA unchanged.
            export_sync_branches.publish_staged_branches(
                repo_dir=work,
                staging_dir=out_dir,
                remote="origin",
                source_sha=sha2,
                external_tests_repo=ext_slug,
                external_tests_token="super-secret-token-value",
            )
            self.assertEqual(self._git(ext_remote, "rev-parse", "refs/heads/main"), ext_sha2)

        # Failed push redacts token from ExportError message.
        secret = "ghp_very_secret_token_12345"
        real_run_git = export_sync_branches._run_git

        def fail_external_push(args, cwd, env=None):
            if args and args[0] == "ls-remote":
                return subprocess.CompletedProcess(["git", *args], 0, "", "")
            if args and args[0] == "push":
                return subprocess.CompletedProcess(
                    ["git", *args], 1, "", f"fatal: auth failed for {secret}"
                )
            return real_run_git(args, cwd=cwd, env=env)

        with mock.patch.object(export_sync_branches, "_run_git", side_effect=fail_external_push):
            with self.assertRaises(export_sync_branches.ExportError) as ctx:
                export_sync_branches._mirror_tests_only_to_external_repo(
                    tests_dir=out_dir / "tests-only",
                    external_repo=ext_slug,
                    token=secret,
                    source_sha=sha1,
                    author_name="CI",
                    author_email="ci@example.com",
                )
        self.assertNotIn(secret, str(ctx.exception))
        self.assertIn("***", str(ctx.exception))

    def test_external_mirror_fails_closed_on_ls_remote_and_fetch_errors(self) -> None:
        _, work, sha1 = self._create_synthetic_repo()
        out_dir = Path(self.enterContext(tempfile.TemporaryDirectory())) / "mirror-fail-closed"
        export_sync_branches.export_sync_trees(source_dir=work, output_dir=out_dir)

        secret = "ghp_transient_error_secret_123"
        ext_slug = "Kaleaon/Linkpoint-Android-Tests"
        real_run_git = export_sync_branches._run_git

        # 1. Transient ls-remote failure aborts without fetching or pushing.
        ls_fail_calls: list[list[str]] = []

        def fail_ls_remote(args, cwd, env=None):
            ls_fail_calls.append(list(args))
            if args and args[0] == "ls-remote":
                return subprocess.CompletedProcess(
                    ["git", *args], 128, "", f"fatal: network error with {secret}"
                )
            return real_run_git(args, cwd=cwd, env=env)

        with mock.patch.object(export_sync_branches, "_run_git", side_effect=fail_ls_remote):
            with self.assertRaises(export_sync_branches.ExportError) as ctx:
                export_sync_branches._mirror_tests_only_to_external_repo(
                    tests_dir=out_dir / "tests-only",
                    external_repo=ext_slug,
                    token=secret,
                    source_sha=sha1,
                    author_name="CI",
                    author_email="ci@example.com",
                )
        self.assertIn("ls-remote", str(ctx.exception))
        self.assertNotIn(secret, str(ctx.exception))
        self.assertIn("***", str(ctx.exception))
        self.assertFalse(any(call and call[0] in {"fetch", "push"} for call in ls_fail_calls))

        # 2. Transient fetch failure after ls-remote reports an existing head aborts without pushing.
        fetch_fail_calls: list[list[str]] = []

        def fail_fetch(args, cwd, env=None):
            fetch_fail_calls.append(list(args))
            if args and args[0] == "ls-remote":
                return subprocess.CompletedProcess(
                    ["git", *args], 0, f"{sha1}\trefs/heads/main\n", ""
                )
            if args and args[0] == "fetch":
                return subprocess.CompletedProcess(
                    ["git", *args], 128, "", f"fatal: fetch timed out using {secret}"
                )
            return real_run_git(args, cwd=cwd, env=env)

        stderr_buf = io.StringIO()
        with (
            mock.patch.object(export_sync_branches, "_run_git", side_effect=fail_fetch),
            mock.patch.object(export_sync_branches.time, "sleep") as sleep_mock,
            mock.patch.object(export_sync_branches.sys, "stderr", stderr_buf),
        ):
            with self.assertRaises(export_sync_branches.ExportError) as ctx:
                export_sync_branches._mirror_tests_only_to_external_repo(
                    tests_dir=out_dir / "tests-only",
                    external_repo=ext_slug,
                    token=secret,
                    source_sha=sha1,
                    author_name="CI",
                    author_email="ci@example.com",
                )
        self.assertIn("fetch", str(ctx.exception))
        self.assertNotIn(secret, str(ctx.exception))
        self.assertIn("***", str(ctx.exception))
        self.assertNotIn(secret, stderr_buf.getvalue())
        self.assertIn("***", stderr_buf.getvalue())
        fetch_cmds = [call for call in fetch_fail_calls if call and call[0] == "fetch"]
        self.assertEqual(len(fetch_cmds), export_sync_branches.DEFAULT_REMOTE_GIT_MAX_ATTEMPTS)
        self.assertEqual(
            [call.args[0] for call in sleep_mock.call_args_list],
            [2.0, 4.0],
        )
        self.assertIn("--depth=1", fetch_cmds[0])
        self.assertFalse(any(call and call[0] == "push" for call in fetch_fail_calls))

        # 3. rev-parse failure after fetch aborts without pushing.
        rev_fail_calls: list[list[str]] = []

        def fail_rev_parse(args, cwd, env=None):
            rev_fail_calls.append(list(args))
            if args and args[0] == "ls-remote":
                return subprocess.CompletedProcess(
                    ["git", *args], 0, f"{sha1}\trefs/heads/main\n", ""
                )
            if args and args[0] == "fetch":
                return subprocess.CompletedProcess(["git", *args], 0, "", "")
            if args and args[:2] == ["rev-parse", "--verify"]:
                return subprocess.CompletedProcess(
                    ["git", *args], 128, "", "fatal: Needed a single revision"
                )
            return real_run_git(args, cwd=cwd, env=env)

        with mock.patch.object(export_sync_branches, "_run_git", side_effect=fail_rev_parse):
            with self.assertRaises(export_sync_branches.ExportError) as ctx:
                export_sync_branches._mirror_tests_only_to_external_repo(
                    tests_dir=out_dir / "tests-only",
                    external_repo=ext_slug,
                    token=secret,
                    source_sha=sha1,
                    author_name="CI",
                    author_email="ci@example.com",
                )
        self.assertIn("rev-parse", str(ctx.exception))
        self.assertFalse(any(call and call[0] == "push" for call in rev_fail_calls))

    def test_publish_rejects_older_source_commit_including_shallow_checkout(self) -> None:
        remote, work, sha1 = self._create_synthetic_repo()

        # Advance main to sha2 and publish sha2 to origin/import-build and origin/tests-only.
        (work / "app/src/main/kotlin/App.kt").write_text("class AppV2\n", encoding="utf-8")
        (work / "core/src/test/kotlin/CoreTest.kt").write_text("class CoreTestV2\n", encoding="utf-8")
        self._git(work, "add", "app/src/main/kotlin/App.kt", "core/src/test/kotlin/CoreTest.kt")
        self._git(work, "commit", "-m", "advance main to v2")
        self._git(work, "push", "origin", "main")
        sha2 = self._git(work, "rev-parse", "HEAD")

        staging_v2 = Path(self.enterContext(tempfile.TemporaryDirectory())) / "staging-v2"
        export_sync_branches.export_sync_trees(source_dir=work, output_dir=staging_v2)
        published_v2 = export_sync_branches.publish_staged_branches(
            repo_dir=work,
            staging_dir=staging_v2,
            remote="origin",
            source_sha=sha2,
        )
        self.assertIsNotNone(published_v2["import-build"])
        self.assertIsNotNone(published_v2["tests-only"])

        import_tip_v2 = self._git(remote, "rev-parse", "refs/heads/import-build")
        tests_tip_v2 = self._git(remote, "rev-parse", "refs/heads/tests-only")

        # 1. Full clone attempting to publish older sha1 must fail without updating either branch.
        self._git(work, "checkout", sha1)
        staging_v1 = Path(self.enterContext(tempfile.TemporaryDirectory())) / "staging-v1"
        export_sync_branches.export_sync_trees(
            source_dir=work,
            output_dir=staging_v1,
            source_sha=sha1,
        )
        with self.assertRaises(export_sync_branches.ExportError) as ctx:
            export_sync_branches.publish_staged_branches(
                repo_dir=work,
                staging_dir=staging_v1,
                remote="origin",
                source_sha=sha1,
            )
        self.assertIn("strictly older", str(ctx.exception))
        self.assertEqual(self._git(remote, "rev-parse", "refs/heads/import-build"), import_tip_v2)
        self.assertEqual(self._git(remote, "rev-parse", "refs/heads/tests-only"), tests_tip_v2)

        # 2. Shallow (fetch-depth: 1) checkout of sha1 where sha2 is absent locally must also
        # fetch missing history and reject the regression without updating either branch.
        shallow_work = Path(self.enterContext(tempfile.TemporaryDirectory())) / "shallow-work"
        shallow_work.mkdir()
        self._git(shallow_work, "init", "-b", "main")
        self._git(shallow_work, "remote", "add", "origin", f"file://{remote.as_posix()}")
        # Allow fetching reachable SHA-1 or fall back cleanly; simulate actions/checkout fetch-depth: 1
        # on an older commit by temporarily pointing a ref or cloning depth=1 at sha1.
        self._git(remote, "branch", "older-pin", sha1)
        self._git(
            shallow_work,
            "fetch",
            "--depth=1",
            "origin",
            "refs/heads/older-pin:refs/remotes/origin/main",
        )
        self._git(shallow_work, "checkout", "-B", "main", "refs/remotes/origin/main")
        self._git(remote, "branch", "-D", "older-pin")

        self.assertEqual(self._git(shallow_work, "rev-parse", "--is-shallow-repository"), "true")
        self.assertEqual(self._git(shallow_work, "rev-parse", "HEAD"), sha1)
        cat_proc = subprocess.run(
            ["git", "cat-file", "-e", f"{sha2}^{{commit}}"],
            cwd=shallow_work,
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertNotEqual(cat_proc.returncode, 0, msg="sha2 must be absent before publish")

        with self.assertRaises(export_sync_branches.ExportError) as shallow_ctx:
            export_sync_branches.publish_staged_branches(
                repo_dir=shallow_work,
                staging_dir=staging_v1,
                remote="origin",
                source_sha=sha1,
            )
        self.assertIn("strictly older", str(shallow_ctx.exception))
        self.assertEqual(self._git(remote, "rev-parse", "refs/heads/import-build"), import_tip_v2)
        self.assertEqual(self._git(remote, "rev-parse", "refs/heads/tests-only"), tests_tip_v2)

    def test_publish_allows_existing_parent_without_source_commit_trailer(self) -> None:
        remote, work, sha1 = self._create_synthetic_repo()

        # Seed import-build and tests-only with legacy commits that lack a Source-Commit trailer.
        empty_tree = self._git(work, "hash-object", "-t", "tree", "/dev/null")
        legacy_commit = self._git(work, "commit-tree", empty_tree, "-m", "legacy bootstrap commit")
        self._git(
            work,
            "push",
            "origin",
            f"{legacy_commit}:refs/heads/import-build",
            f"{legacy_commit}:refs/heads/tests-only",
        )

        staging = Path(self.enterContext(tempfile.TemporaryDirectory())) / "legacy-staging"
        export_sync_branches.export_sync_trees(source_dir=work, output_dir=staging)
        updates = export_sync_branches.publish_staged_branches(
            repo_dir=work,
            staging_dir=staging,
            remote="origin",
            source_sha=sha1,
        )
        self.assertIsNotNone(updates["import-build"])
        self.assertIsNotNone(updates["tests-only"])
        self.assertEqual(self._git(remote, "rev-parse", "import-build^"), legacy_commit)
        self.assertEqual(self._git(remote, "rev-parse", "tests-only^"), legacy_commit)

    def test_external_mirror_skipped_when_origin_push_fails(self) -> None:
        _, work, sha1 = self._create_synthetic_repo()
        ext_remote = Path(self.enterContext(tempfile.TemporaryDirectory())) / "ext-tests.git"
        ext_remote.mkdir()
        self._git(ext_remote, "init", "--bare", "-b", "main")
        ext_slug = "Kaleaon/Linkpoint-Android-Tests"
        redirect_env = self._external_repo_git_redirect_env(ext_slug, ext_remote)

        out_dir = Path(self.enterContext(tempfile.TemporaryDirectory())) / "fail-origin"
        export_sync_branches.export_sync_trees(source_dir=work, output_dir=out_dir)

        with mock.patch.dict(os.environ, redirect_env):
            with self.assertRaises(export_sync_branches.ExportError):
                export_sync_branches.publish_staged_branches(
                    repo_dir=work,
                    staging_dir=out_dir,
                    remote="nonexistent-remote",
                    source_sha=sha1,
                    external_tests_repo=ext_slug,
                    external_tests_token="token-value",
                )
        self.assertEqual(self._git(ext_remote, "branch", "--list"), "")

    def test_mirror_rejects_invalid_url_before_running_git_or_askpass(self) -> None:
        _, work, sha1 = self._create_synthetic_repo()
        out_dir = Path(self.enterContext(tempfile.TemporaryDirectory())) / "invalid-url"
        export_sync_branches.export_sync_trees(source_dir=work, output_dir=out_dir)

        secret = "ghp_never_exfiltrate_token_12345"
        unsafe_specs = [
            "http://evil.example.com/owner/repo.git",
            "https://evil.example.com/owner/repo.git",
            "ssh://git@evil.example.com/owner/repo.git",
            "git@evil.example.com:owner/repo.git",
            "file:///tmp/ext.git",
            f"/tmp/{secret}/ext.git",
            "../traversal",
            "   ",
        ]
        for spec in unsafe_specs:
            with self.subTest(spec=spec):
                with (
                    mock.patch.object(export_sync_branches, "_run_git") as run_git_mock,
                    mock.patch.object(export_sync_branches.tempfile, "TemporaryDirectory") as tmpdir_mock,
                ):
                    with self.assertRaises(export_sync_branches.ExportError) as ctx:
                        export_sync_branches._mirror_tests_only_to_external_repo(
                            tests_dir=out_dir / "tests-only",
                            external_repo=spec,
                            token=secret,
                            source_sha=sha1,
                            author_name="CI",
                            author_email="ci@example.com",
                        )
                    self.assertNotIn(secret, str(ctx.exception))
                    run_git_mock.assert_not_called()
                    tmpdir_mock.assert_not_called()

    def test_cli_rejects_local_path_cleartext_url_and_whitespace_repo(self) -> None:
        _, work, sha1 = self._create_synthetic_repo()
        ext_remote = Path(self.enterContext(tempfile.TemporaryDirectory())) / "local-guard.git"
        ext_remote.mkdir()
        self._git(ext_remote, "init", "--bare", "-b", "main")

        out_dir = Path(self.enterContext(tempfile.TemporaryDirectory())) / "local-guard-staging"
        export_sync_branches.export_sync_trees(source_dir=work, output_dir=out_dir)

        # CLI rejects local paths, cleartext URLs, and whitespace-only LINKPOINT_TESTS_REPO values.
        for bad_repo in (str(ext_remote), "http://evil.example.com/a/b", "   "):
            with self.subTest(bad_repo=bad_repo):
                cli_env = os.environ.copy()
                cli_env["LINKPOINT_TESTS_REPO"] = bad_repo
                cli_env["TESTS_REPO_TOKEN"] = "ghp_cli_secret_token"
                proc = subprocess.run(
                    [
                        sys.executable,
                        str(EXPORT_SCRIPT),
                        "--source-dir",
                        str(work),
                        "--publish-from-staging",
                        str(out_dir),
                        "--remote",
                        "origin",
                        "--source-sha",
                        sha1,
                    ],
                    env=cli_env,
                    capture_output=True,
                    text=True,
                    check=False,
                )
                self.assertNotEqual(proc.returncode, 0)
                self.assertNotIn("ghp_cli_secret_token", proc.stdout)
                self.assertNotIn("ghp_cli_secret_token", proc.stderr)

    def test_sync_workflow_configuration_guardrails(self) -> None:
        self.assertTrue(SYNC_WORKFLOW.is_file(), msg="sync-branches.yml must exist")
        self.assertFalse(
            (REPO_ROOT / ".github/workflows/sync-import-build.yml").exists(),
            msg="legacy competing sync-import-build.yml must be removed",
        )
        text = SYNC_WORKFLOW.read_text(encoding="utf-8")
        self.assertIn("branches: [main]", text)
        self.assertIn("schedule:", text)
        self.assertIn("cron:", text)
        self.assertIn("workflow_dispatch:", text)
        self.assertIn("group: sync-branches-${{ github.workflow }}", text)
        self.assertIn("cancel-in-progress: false", text)
        self.assertNotIn("cancel-in-progress: true", text)
        self.assertIn("contents: read", text)
        self.assertIn("contents: write", text)
        self.assertIn("LINKPOINT_TESTS_REPO", text)
        self.assertIn("TESTS_REPO_TOKEN", text)
        self.assertIn("--max-import-files 999", text)
        self.assertIn("--publish-from-staging", text)
        self.assertIn("LINKPOINT_TESTS_REPO: ${{ vars.LINKPOINT_TESTS_REPO }}", text)
        self.assertIn("TESTS_REPO_TOKEN: ${{ secrets.TESTS_REPO_TOKEN }}", text)

        # Mirror job must stay decoupled from heavy Android SDK / Gradle verification.
        mirror_section, sep, verify_section = text.partition("\n  verify-import-build:")
        self.assertTrue(sep, msg="separate opt-in verify-import-build job must be defined")
        self.assertNotIn("./.github/actions/setup-android-sdk", mirror_section)
        self.assertNotIn("./.github/actions/setup-filament-matc", mirror_section)
        self.assertNotIn("./gradlew", mirror_section)
        self.assertIn("inputs.verify_build == true", verify_section)
        self.assertIn("./.github/actions/setup-android-sdk", verify_section)
        self.assertIn("./.github/actions/setup-filament-matc", verify_section)
        self.assertIn(":app:assembleDebug", verify_section)
        self.assertIn(":app:assembleRelease", verify_section)
        self.assertIn("--dependency-verification=strict", verify_section)
        self.assertIn("app/build/outputs/apk/release/app-release-unsigned.apk", verify_section)
        self.assertIn("app/build/outputs/apk/release/app-release.apk", verify_section)
        self.assertIn("assets/materials/", verify_section)
        self.assertIn(".filamat", verify_section)

    def _extract_verify_import_build_shader_script(self) -> str:
        text = SYNC_WORKFLOW.read_text(encoding="utf-8")
        _, sep, verify_section = text.partition("\n  verify-import-build:")
        self.assertTrue(sep, msg="verify-import-build job must be defined")
        marker = "python3 - <<'PY'\n"
        self.assertIn(marker, verify_section)
        _, after_start = verify_section.split(marker, 1)
        script_body, end_sep, _ = after_start.partition("\n          PY")
        self.assertTrue(end_sep, msg="Expected heredoc terminator for shader verification snippet")
        return textwrap.dedent(script_body)

    def _write_apk_with_entries(self, apk_path: Path, entries: tuple[str, ...]) -> None:
        apk_path.parent.mkdir(parents=True, exist_ok=True)
        with zipfile.ZipFile(apk_path, "w") as zf:
            for entry in entries:
                zf.writestr(entry, b"stub")

    def test_verify_import_build_shader_step_handles_unsigned_and_signed_release_apks(self) -> None:
        script = self._extract_verify_import_build_shader_script()

        def setup_workspace() -> Path:
            ws = Path(self.enterContext(tempfile.TemporaryDirectory()))
            (ws / "materials").mkdir(parents=True, exist_ok=True)
            (ws / "materials/prim.mat").write_text("material { name : Prim }\n", encoding="utf-8")
            self._write_apk_with_entries(
                ws / "app/build/outputs/apk/debug/app-debug.apk",
                ("assets/materials/prim.filamat",),
            )
            return ws

        # 1. Unsigned release APK (produced by :app:assembleRelease without RELEASE_KEYSTORE_*).
        ws_unsigned = setup_workspace()
        self._write_apk_with_entries(
            ws_unsigned / "app/build/outputs/apk/release/app-release-unsigned.apk",
            ("assets/materials/prim.filamat",),
        )
        proc = subprocess.run(
            [sys.executable, "-c", script],
            cwd=ws_unsigned,
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(proc.returncode, 0, msg=proc.stderr)
        self.assertIn("app/build/outputs/apk/release/app-release-unsigned.apk", proc.stdout)

        # 2. Signed release APK fallback when unsigned APK is absent.
        ws_signed = setup_workspace()
        self._write_apk_with_entries(
            ws_signed / "app/build/outputs/apk/release/app-release.apk",
            ("assets/materials/prim.filamat",),
        )
        proc = subprocess.run(
            [sys.executable, "-c", script],
            cwd=ws_signed,
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(proc.returncode, 0, msg=proc.stderr)
        self.assertIn("app/build/outputs/apk/release/app-release.apk", proc.stdout)

        # 3. Neither release APK exists -> fails clearly listing both candidates.
        ws_missing = setup_workspace()
        proc = subprocess.run(
            [sys.executable, "-c", script],
            cwd=ws_missing,
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertNotEqual(proc.returncode, 0)
        self.assertIn("app-release-unsigned.apk", proc.stderr)
        self.assertIn("app-release.apk", proc.stderr)

        # 4. Unsigned release APK missing expected compiled shader -> fails clearly.
        ws_missing_shader = setup_workspace()
        self._write_apk_with_entries(
            ws_missing_shader / "app/build/outputs/apk/release/app-release-unsigned.apk",
            ("assets/other.txt",),
        )
        proc = subprocess.run(
            [sys.executable, "-c", script],
            cwd=ws_missing_shader,
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertNotEqual(proc.returncode, 0)
        self.assertIn("assets/materials/prim.filamat", proc.stderr)

    def test_import_build_tunes_gradle_xmx_while_main_keeps_5120m(self) -> None:
        _, work, _ = self._create_synthetic_repo()
        main_props_path = work / "gradle.properties"
        main_props_content = (
            "org.gradle.jvmargs=-Xmx5120m -XX:MaxMetaspaceSize=768m -Dfile.encoding=UTF-8\n"
            "kotlin.daemon.jvmargs=-Xmx4g -XX:MaxMetaspaceSize=768m\n"
            "org.gradle.parallel=true\n"
        )
        main_props_path.write_text(main_props_content, encoding="utf-8")
        self._git(work, "add", "gradle.properties")
        self._git(work, "commit", "-m", "set main gradle heap to 5120m")

        out_dir = Path(self.enterContext(tempfile.TemporaryDirectory())) / "tuned-export"
        result = export_sync_branches.export_sync_trees(source_dir=work, output_dir=out_dir)

        # Source (main) gradle.properties must remain untouched at -Xmx5120m.
        self.assertEqual(main_props_path.read_text(encoding="utf-8"), main_props_content)

        # Exported import-build gradle.properties must lower Gradle heap to -Xmx2560m
        # while preserving kotlin.daemon.jvmargs=-Xmx4g and all other flags.
        exported_props = (result.import_build_dir / "gradle.properties").read_text(encoding="utf-8")
        self.assertIn(
            "org.gradle.jvmargs=-Xmx2560m -XX:MaxMetaspaceSize=768m -Dfile.encoding=UTF-8\n",
            exported_props,
        )
        self.assertNotIn("-Xmx5120m", exported_props)
        self.assertIn("kotlin.daemon.jvmargs=-Xmx4g -XX:MaxMetaspaceSize=768m\n", exported_props)
        self.assertIn("org.gradle.parallel=true\n", exported_props)

        # Verify the real repository's gradle.properties contract as well.
        repo_main_props = (REPO_ROOT / "gradle.properties").read_text(encoding="utf-8")
        self.assertRegex(repo_main_props, r"(?m)^org\.gradle\.jvmargs=.*?-Xmx5120m\b")
        self.assertRegex(repo_main_props, r"(?m)^kotlin\.daemon\.jvmargs=.*?-Xmx4g\b")
        repo_tuned_props = export_sync_branches.tune_import_build_gradle_properties(repo_main_props)
        self.assertRegex(repo_tuned_props, r"(?m)^org\.gradle\.jvmargs=.*?-Xmx2560m\b")
        self.assertRegex(repo_tuned_props, r"(?m)^kotlin\.daemon\.jvmargs=.*?-Xmx4g\b")

    def test_is_transient_git_error_classifies_transient_and_permanent_errors(self) -> None:
        transient_samples = (
            "fatal: unable to access 'https://github.com/Kaleaon/Linkpoint-Android/': "
            "Connection timed out after 300011 milliseconds",
            "fatal: unable to access 'https://github.com/Kaleaon/Linkpoint-Android/': "
            "Failed to connect to github.com port 443 after 53 ms: Could not connect to server",
            "fatal: unable to access 'https://github.com/Kaleaon/Linkpoint-Android/': "
            "Recv failure: Connection reset by peer",
            "fatal: unable to access 'https://github.com/Kaleaon/Linkpoint-Android/': "
            "Could not resolve host: github.com",
            "ssh: Could not resolve hostname github.com: Temporary failure in name resolution",
            "fatal: unable to access 'https://github.com/Kaleaon/Linkpoint-Android/': "
            "The requested URL returned error: 502",
            "error: RPC failed; HTTP 503 curl 22 The requested URL returned error: 503",
            "remote: Internal Server Error\nerror: failed to push some refs to 'origin'",
            "fatal: unable to access 'https://github.com/Kaleaon/Linkpoint-Android/': "
            "The requested URL returned error: 504",
            "error: RPC failed; curl 56 OpenSSL SSL_read: Connection reset by peer",
            "fatal: the remote end hung up unexpectedly",
            "fatal: early EOF",
        )
        for sample in transient_samples:
            with self.subTest(transient=sample):
                self.assertTrue(export_sync_branches._is_transient_git_error(sample))

        permanent_samples = (
            "",
            "   ",
            "fatal: Authentication failed for 'https://github.com/Kaleaon/Linkpoint-Android/'",
            "fatal: could not read Username for 'https://github.com': terminal prompts disabled",
            "remote: Permission to Kaleaon/Linkpoint-Android-Tests.git denied to github-actions[bot].",
            "fatal: unable to access 'https://github.com/Kaleaon/Linkpoint-Android/': "
            "The requested URL returned error: 401",
            "fatal: unable to access 'https://github.com/Kaleaon/Linkpoint-Android/': "
            "The requested URL returned error: 403",
            "fatal: unable to access 'https://github.com/Kaleaon/Linkpoint-Android/': "
            "The requested URL returned error: 404",
            "remote: Repository not found.",
            "fatal: couldn't find remote ref refs/heads/import-build",
            "error: remote ref does not exist",
            "! [rejected] main -> main (non-fast-forward)\n"
            "error: failed to push some refs to 'https://github.com/Kaleaon/Linkpoint-Android/'",
            "! [rejected] main -> main (fetch first)",
        )
        for sample in permanent_samples:
            with self.subTest(permanent=sample):
                self.assertFalse(export_sync_branches._is_transient_git_error(sample))

    def test_run_git_with_retry_recovers_and_exhausts_with_exponential_backoff(self) -> None:
        cwd = Path(self.enterContext(tempfile.TemporaryDirectory()))

        # 1. Recovers on 3rd attempt with 2.0s and 4.0s backoff delays.
        results = iter(
            [
                subprocess.CompletedProcess(
                    ["git", "push"], 128, "", "fatal: Connection timed out after 300011 milliseconds"
                ),
                subprocess.CompletedProcess(
                    ["git", "push"], 128, "", "fatal: The requested URL returned error: 502"
                ),
                subprocess.CompletedProcess(["git", "push"], 0, "ok\n", ""),
            ]
        )
        stderr_buf = io.StringIO()
        with (
            mock.patch.object(export_sync_branches, "_run_git", side_effect=lambda *a, **kw: next(results)) as run_mock,
            mock.patch.object(export_sync_branches.time, "sleep") as sleep_mock,
            mock.patch.object(export_sync_branches.sys, "stderr", stderr_buf),
        ):
            proc = export_sync_branches._run_git_with_retry(["push", "origin"], cwd=cwd)
        self.assertEqual(proc.returncode, 0)
        self.assertEqual(run_mock.call_count, 3)
        self.assertEqual([call.args[0] for call in sleep_mock.call_args_list], [2.0, 4.0])
        self.assertIn("attempt 1/3", stderr_buf.getvalue())
        self.assertIn("attempt 2/3", stderr_buf.getvalue())

        # 2. Exhausts after 3 attempts and returns final failure without sleeping after attempt 3.
        stderr_buf = io.StringIO()
        with (
            mock.patch.object(
                export_sync_branches,
                "_run_git",
                return_value=subprocess.CompletedProcess(
                    ["git", "push"], 128, "", "fatal: Failed to connect to github.com port 443"
                ),
            ) as run_mock,
            mock.patch.object(export_sync_branches.time, "sleep") as sleep_mock,
            mock.patch.object(export_sync_branches.sys, "stderr", stderr_buf),
        ):
            proc = export_sync_branches._run_git_with_retry(["push", "origin"], cwd=cwd)
        self.assertEqual(proc.returncode, 128)
        self.assertEqual(run_mock.call_count, 3)
        self.assertEqual([call.args[0] for call in sleep_mock.call_args_list], [2.0, 4.0])

        # 3. Non-transient error returns immediately without sleeping.
        with (
            mock.patch.object(
                export_sync_branches,
                "_run_git",
                return_value=subprocess.CompletedProcess(
                    ["git", "fetch"], 128, "", "fatal: couldn't find remote ref refs/heads/import-build"
                ),
            ) as run_mock,
            mock.patch.object(export_sync_branches.time, "sleep") as sleep_mock,
        ):
            proc = export_sync_branches._run_git_with_retry(["fetch", "origin"], cwd=cwd)
        self.assertEqual(proc.returncode, 128)
        self.assertEqual(run_mock.call_count, 1)
        sleep_mock.assert_not_called()

    def test_publish_retries_transient_fetch_and_atomic_push_and_fails_fast_on_permanent(self) -> None:
        remote, work, sha1 = self._create_synthetic_repo()
        out_dir = Path(self.enterContext(tempfile.TemporaryDirectory())) / "retry-publish"
        export_sync_branches.export_sync_trees(source_dir=work, output_dir=out_dir)

        real_run_git = export_sync_branches._run_git

        # 1. First-time publish: missing remote ref during fetch does not retry (orphan fallback),
        # while transient push --atomic errors recover on attempt 3.
        push_attempts = 0
        fetch_calls: list[list[str]] = []

        def flaky_first_publish(args, cwd, env=None):
            nonlocal push_attempts
            if args and args[0] == "fetch":
                fetch_calls.append(list(args))
                return real_run_git(args, cwd=cwd, env=env)
            if args and args[0] == "push" and "--atomic" in args:
                push_attempts += 1
                if push_attempts == 1:
                    return subprocess.CompletedProcess(
                        ["git", *args],
                        128,
                        "",
                        "fatal: unable to access 'https://github.com/Kaleaon/Linkpoint-Android/': "
                        "Connection timed out after 300011 milliseconds",
                    )
                if push_attempts == 2:
                    return subprocess.CompletedProcess(
                        ["git", *args],
                        128,
                        "",
                        "error: RPC failed; HTTP 503 curl 22 The requested URL returned error: 503",
                    )
            return real_run_git(args, cwd=cwd, env=env)

        stderr_buf = io.StringIO()
        with (
            mock.patch.object(export_sync_branches, "_run_git", side_effect=flaky_first_publish),
            mock.patch.object(export_sync_branches.time, "sleep") as sleep_mock,
            mock.patch.object(export_sync_branches.sys, "stderr", stderr_buf),
        ):
            first = export_sync_branches.publish_staged_branches(
                repo_dir=work,
                staging_dir=out_dir,
                remote="origin",
                source_sha=sha1,
            )

        self.assertIsNotNone(first["import-build"])
        self.assertIsNotNone(first["tests-only"])
        # Exactly 1 fetch per branch (no retries on missing remote ref).
        self.assertEqual(len(fetch_calls), 2)
        self.assertEqual(push_attempts, 3)
        self.assertEqual([call.args[0] for call in sleep_mock.call_args_list], [2.0, 4.0])
        self.assertEqual(self._git(remote, "rev-parse", "refs/heads/import-build"), first["import-build"])
        self.assertEqual(self._git(remote, "rev-parse", "refs/heads/tests-only"), first["tests-only"])

        # 2. Subsequent publish: transient fetch error recovers and preserves parent commit.
        (work / "app/src/main/kotlin/App.kt").write_text("class AppRetryV2\n", encoding="utf-8")
        self._git(work, "add", "app/src/main/kotlin/App.kt")
        self._git(work, "commit", "-m", "update app for fetch retry")
        self._git(work, "push", "origin", "main")
        sha2 = self._git(work, "rev-parse", "HEAD")
        export_sync_branches.export_sync_trees(source_dir=work, output_dir=out_dir)

        import_fetch_attempts = 0

        def flaky_fetch_publish(args, cwd, env=None):
            nonlocal import_fetch_attempts
            if args and args[0] == "fetch" and any("import-build" in a for a in args):
                import_fetch_attempts += 1
                if import_fetch_attempts == 1:
                    return subprocess.CompletedProcess(
                        ["git", *args],
                        128,
                        "",
                        "fatal: unable to access 'https://github.com/Kaleaon/Linkpoint-Android/': "
                        "Recv failure: Connection reset by peer",
                    )
            return real_run_git(args, cwd=cwd, env=env)

        with (
            mock.patch.object(export_sync_branches, "_run_git", side_effect=flaky_fetch_publish),
            mock.patch.object(export_sync_branches.time, "sleep") as sleep_mock,
            mock.patch.object(export_sync_branches.sys, "stderr", io.StringIO()),
        ):
            second = export_sync_branches.publish_staged_branches(
                repo_dir=work,
                staging_dir=out_dir,
                remote="origin",
                source_sha=sha2,
            )

        self.assertEqual(import_fetch_attempts, 2)
        self.assertEqual([call.args[0] for call in sleep_mock.call_args_list], [2.0])
        self.assertIsNotNone(second["import-build"])
        self.assertEqual(self._git(remote, "rev-parse", "import-build^"), first["import-build"])

        # 3. Retry exhaustion on push --atomic raises ExportError after 3 attempts.
        (work / "app/src/main/kotlin/App.kt").write_text("class AppRetryV3\n", encoding="utf-8")
        self._git(work, "add", "app/src/main/kotlin/App.kt")
        self._git(work, "commit", "-m", "update app for exhaustion")
        self._git(work, "push", "origin", "main")
        sha3 = self._git(work, "rev-parse", "HEAD")
        export_sync_branches.export_sync_trees(source_dir=work, output_dir=out_dir)

        exhaust_push_attempts = 0

        def always_transient_push(args, cwd, env=None):
            nonlocal exhaust_push_attempts
            if args and args[0] == "push" and "--atomic" in args:
                exhaust_push_attempts += 1
                return subprocess.CompletedProcess(
                    ["git", *args],
                    128,
                    "",
                    "fatal: unable to access 'https://github.com/Kaleaon/Linkpoint-Android/': "
                    "Failed to connect to github.com port 443 after 53 ms: Could not connect to server",
                )
            return real_run_git(args, cwd=cwd, env=env)

        with (
            mock.patch.object(export_sync_branches, "_run_git", side_effect=always_transient_push),
            mock.patch.object(export_sync_branches.time, "sleep") as sleep_mock,
            mock.patch.object(export_sync_branches.sys, "stderr", io.StringIO()),
        ):
            with self.assertRaises(export_sync_branches.ExportError) as ctx:
                export_sync_branches.publish_staged_branches(
                    repo_dir=work,
                    staging_dir=out_dir,
                    remote="origin",
                    source_sha=sha3,
                )
        self.assertEqual(exhaust_push_attempts, 3)
        self.assertEqual([call.args[0] for call in sleep_mock.call_args_list], [2.0, 4.0])
        self.assertIn("Failed to connect to github.com port 443", str(ctx.exception))

        # 4. Permanent auth and non-fast-forward errors fail immediately without sleeping.
        for label, perm_stderr in (
            ("auth", "fatal: Authentication failed for 'https://github.com/Kaleaon/Linkpoint-Android/'"),
            ("non-ff", "! [rejected] main -> import-build (non-fast-forward)\nerror: failed to push some refs"),
        ):
            with self.subTest(permanent_push=label):
                perm_attempts = 0

                def fail_permanent_push(args, cwd, env=None, _msg=perm_stderr):
                    nonlocal perm_attempts
                    if args and args[0] == "push" and "--atomic" in args:
                        perm_attempts += 1
                        return subprocess.CompletedProcess(["git", *args], 1, "", _msg)
                    return real_run_git(args, cwd=cwd, env=env)

                with (
                    mock.patch.object(export_sync_branches, "_run_git", side_effect=fail_permanent_push),
                    mock.patch.object(export_sync_branches.time, "sleep") as sleep_mock,
                ):
                    with self.assertRaises(export_sync_branches.ExportError):
                        export_sync_branches.publish_staged_branches(
                            repo_dir=work,
                            staging_dir=out_dir,
                            remote="origin",
                            source_sha=sha3,
                        )
                self.assertEqual(perm_attempts, 1)
                sleep_mock.assert_not_called()

    def test_external_mirror_retries_transient_errors_and_redacts_secret_in_retry_logs(self) -> None:
        _, work, sha1 = self._create_synthetic_repo()
        ext_remote = Path(self.enterContext(tempfile.TemporaryDirectory())) / "ext-retry.git"
        ext_remote.mkdir()
        self._git(ext_remote, "init", "--bare", "-b", "main")
        ext_slug = "Kaleaon/Linkpoint-Android-Tests"
        redirect_env = self._external_repo_git_redirect_env(ext_slug, ext_remote)

        out_dir = Path(self.enterContext(tempfile.TemporaryDirectory())) / "ext-retry-staging"
        export_sync_branches.export_sync_trees(source_dir=work, output_dir=out_dir)

        secret = "ghp_retry_log_secret_token_999"
        real_run_git = export_sync_branches._run_git

        # 1. Transient ls-remote and push errors recover and redact secret from retry logs.
        ls_attempts = 0
        push_attempts = 0

        def flaky_external_mirror(args, cwd, env=None):
            nonlocal ls_attempts, push_attempts
            if args and args[0] == "ls-remote":
                ls_attempts += 1
                if ls_attempts == 1:
                    return subprocess.CompletedProcess(
                        ["git", *args],
                        128,
                        "",
                        f"fatal: Could not resolve host: github.com (token={secret})",
                    )
            if args and args[0] == "push":
                push_attempts += 1
                if push_attempts == 1:
                    return subprocess.CompletedProcess(
                        ["git", *args],
                        128,
                        "",
                        f"fatal: The requested URL returned error: 502 using {secret}",
                    )
            return real_run_git(args, cwd=cwd, env=env)

        stderr_buf = io.StringIO()
        with (
            mock.patch.dict(os.environ, redirect_env),
            mock.patch.object(export_sync_branches, "_run_git", side_effect=flaky_external_mirror),
            mock.patch.object(export_sync_branches.time, "sleep") as sleep_mock,
            mock.patch.object(export_sync_branches.sys, "stderr", stderr_buf),
        ):
            new_sha = export_sync_branches._mirror_tests_only_to_external_repo(
                tests_dir=out_dir / "tests-only",
                external_repo=ext_slug,
                token=secret,
                source_sha=sha1,
                author_name="CI",
                author_email="ci@example.com",
            )

        self.assertIsNotNone(new_sha)
        self.assertEqual(ls_attempts, 2)
        self.assertEqual(push_attempts, 2)
        self.assertEqual([call.args[0] for call in sleep_mock.call_args_list], [2.0, 2.0])
        self.assertNotIn(secret, stderr_buf.getvalue())
        self.assertIn("***", stderr_buf.getvalue())
        self.assertEqual(self._git(ext_remote, "rev-parse", "refs/heads/main"), new_sha)

        # 2. Permanent auth error on external push fails immediately with 0 sleeps and redacts secret.
        auth_push_attempts = 0

        def fail_external_auth(args, cwd, env=None):
            nonlocal auth_push_attempts
            if args and args[0] == "ls-remote":
                return subprocess.CompletedProcess(["git", *args], 0, "", "")
            if args and args[0] == "push":
                auth_push_attempts += 1
                return subprocess.CompletedProcess(
                    ["git", *args],
                    128,
                    "",
                    f"fatal: Authentication failed for 'https://{secret}@github.com/{ext_slug}.git'",
                )
            return real_run_git(args, cwd=cwd, env=env)

        stderr_buf = io.StringIO()
        with (
            mock.patch.object(export_sync_branches, "_run_git", side_effect=fail_external_auth),
            mock.patch.object(export_sync_branches.time, "sleep") as sleep_mock,
            mock.patch.object(export_sync_branches.sys, "stderr", stderr_buf),
        ):
            with self.assertRaises(export_sync_branches.ExportError) as ctx:
                export_sync_branches._mirror_tests_only_to_external_repo(
                    tests_dir=out_dir / "tests-only",
                    external_repo=ext_slug,
                    token=secret,
                    source_sha=sha1,
                    author_name="CI",
                    author_email="ci@example.com",
                )
        self.assertEqual(auth_push_attempts, 1)
        sleep_mock.assert_not_called()
        self.assertNotIn(secret, str(ctx.exception))
        self.assertIn("***", str(ctx.exception))
        self.assertEqual(stderr_buf.getvalue(), "")


if __name__ == "__main__":
    unittest.main()
