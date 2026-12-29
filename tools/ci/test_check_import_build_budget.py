#!/usr/bin/env python3
"""Unit tests for tools/ci/check_import_build_budget.py."""

from __future__ import annotations

import contextlib
import io
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

TOOLS_CI_DIR = Path(__file__).resolve().parent
REPO_ROOT = TOOLS_CI_DIR.parents[1]
if str(TOOLS_CI_DIR) not in sys.path:
    sys.path.insert(0, str(TOOLS_CI_DIR))

import check_import_build_budget as budget  # noqa: E402
import export_sync_branches  # noqa: E402
import import_build_manifest as manifest  # noqa: E402


class CheckImportBuildBudgetUnitTest(unittest.TestCase):
    def _git(self, repo: Path, *args: str) -> subprocess.CompletedProcess[str]:
        return subprocess.run(
            ["git", *args],
            cwd=repo,
            capture_output=True,
            text=True,
            check=True,
        )

    def _init_git_repo(self) -> Path:
        repo = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self._git(repo, "init")
        self._git(repo, "config", "user.name", "Test User")
        self._git(repo, "config", "user.email", "test@example.com")
        self._git(repo, "config", "commit.gpgsign", "false")
        return repo

    def _run_main(self, argv: list[str]) -> tuple[int, str, str]:
        stdout = io.StringIO()
        stderr = io.StringIO()
        with contextlib.redirect_stdout(stdout), contextlib.redirect_stderr(stderr):
            code = budget.main(argv)
        return code, stdout.getvalue(), stderr.getvalue()

    def _populate_files(self, root: Path, rel_paths: list[str]) -> None:
        for rel in rel_paths:
            path = root / rel
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text("", encoding="utf-8")

    def test_is_import_build_path_matches_expected_rules(self) -> None:
        included = [
            "app/src/main/kotlin/Foo.kt",
            "app/src/main/res/values/strings.xml",
            "app/src/main/cpp/linkpoint_j2k.cpp",
            "app/src/main/cpp/third_party/openjpeg/opj_config.h",
            "app/src/main/assets/materials/lit.filamat",
            "app/src/main/AndroidManifest.xml",
            "app/src/debug/res/xml/network_security_config.xml",
            "core/src/main/kotlin/Core.kt",
            "core/src/main/resources/msg.txt",
            "gradle/libs.versions.toml",
            "gradle/wrapper/gradle-wrapper.properties",
            "materials/lit.mat",
            "materials/include/atmosphere.glsl",
            "build.gradle.kts",
            "compose_stability.conf",
            "settings.gradle.kts",
            "gradle.properties",
            "gradlew",
            "gradlew.bat",
            "app/build.gradle.kts",
            "core/build.gradle.kts",
            "tools/compile_materials.sh",
            "tools/ci/filament_matc.sha256",
            "tools/ci/setup_filament_matc.sh",
            "LICENSE",
            ".gitignore",
            ".gitattributes",
        ]
        excluded = [
            "app/src/main/design-tokens/canonical-tokens.json",
            "app/src/main/design-tokens/skin-contracts.v1.json",
            "materials/README.md",
            "mockgrid/build.gradle.kts",
            ".editorconfig",
            "app/src/test/kotlin/FooTest.kt",
            "app/src/androidTest/kotlin/FooAndroidTest.kt",
            "core/src/test/kotlin/CoreTest.kt",
            "core/src/liveTest/kotlin/LiveTest.kt",
            "core/src/testFixtures/kotlin/MockGrid.kt",
            "mockgrid/src/main/kotlin/MockGridMain.kt",
            "docs/AUTO-PUBLISH.md",
            "tools/ci/check_import_build_budget.py",
            ".github/workflows/ci.yml",
            "README.md",
            "AGENTS.md",
        ]
        for rel in included:
            with self.subTest(included=rel):
                self.assertTrue(budget.is_import_build_path(rel))
        for rel in excluded:
            with self.subTest(excluded=rel):
                self.assertFalse(budget.is_import_build_path(rel))

    def test_classify_bucket_and_sorted_breakdown(self) -> None:
        files = [
            "app/src/main/kotlin/A.kt",
            "app/src/main/kotlin/B.kt",
            "app/src/main/kotlin/C.kt",
            "core/src/main/kotlin/D.kt",
            "core/src/main/kotlin/E.kt",
            "app/src/main/res/values/strings.xml",
            "app/src/main/cpp/third_party/openjpeg/openjp2_amalgam.c",
            "app/src/main/cpp/linkpoint_j2k.cpp",
            "core/src/main/resources/data.bin",
            "app/src/main/assets/shader.filamat",
            "gradle/libs.versions.toml",
            "materials/prim.mat",
            "materials/include/atmosphere.glsl",
            "app/src/debug/res/xml/network_security_config.xml",
            "settings.gradle.kts",
            "LICENSE",
            ".gitattributes",
            "app/src/main/AndroidManifest.xml",
        ]
        report = budget.compute_budget_report(files)
        self.assertEqual(report.total_files, len(files))
        self.assertEqual(report.headroom, 999 - len(files))
        self.assertEqual(report.status, "ok")
        self.assertEqual(sum(count for _, count in report.breakdown), len(files))
        self.assertEqual(
            report.breakdown[0],
            (budget.BUCKET_ROOT_AND_DEBUG, 4),
        )
        # Verify descending count, then alphabetical tie-breaking.
        keys = [(-count, name) for name, count in report.breakdown]
        self.assertEqual(keys, sorted(keys))
        breakdown_map = dict(report.breakdown)
        self.assertEqual(breakdown_map[budget.BUCKET_APP_KOTLIN], 3)
        self.assertEqual(breakdown_map[budget.BUCKET_CORE_KOTLIN], 2)
        self.assertEqual(breakdown_map[budget.BUCKET_ROOT_AND_DEBUG], 4)
        self.assertEqual(breakdown_map[budget.BUCKET_APP_RES], 1)
        self.assertEqual(breakdown_map[budget.BUCKET_OPENJPEG], 1)
        self.assertEqual(breakdown_map[budget.BUCKET_APP_CPP_FIRST_PARTY], 1)
        self.assertEqual(breakdown_map[budget.BUCKET_CORE_RESOURCES], 1)
        self.assertEqual(breakdown_map[budget.BUCKET_APP_ASSETS], 1)
        self.assertEqual(breakdown_map[budget.BUCKET_GRADLE], 1)
        self.assertEqual(breakdown_map[budget.BUCKET_MATERIALS], 2)
        self.assertEqual(breakdown_map[budget.BUCKET_APP_MAIN_OTHER], 1)

    def test_below_threshold_899_passes_without_warning(self) -> None:
        fixture = Path(self.enterContext(tempfile.TemporaryDirectory()))
        paths = [f"app/src/main/kotlin/File{i:04d}.kt" for i in range(899)]
        self._populate_files(fixture, paths)

        code, stdout, stderr = self._run_main(["--repo-root", str(fixture)])
        self.assertEqual(code, 0)
        self.assertIn("[check_import_build_budget] OK: import-build file count is 899 / 999", stdout)
        self.assertIn("100 files of headroom remaining", stdout)
        self.assertIn("app/src/main/kotlin: 899", stdout)
        self.assertNotIn("::warning", stdout)
        self.assertNotIn("WARNING", stdout)
        self.assertEqual(stderr, "")

    def test_warning_threshold_900_and_999_pass_with_warning_annotation(self) -> None:
        for count, expected_headroom in ((900, 99), (999, 0)):
            with self.subTest(count=count):
                fixture = Path(self.enterContext(tempfile.TemporaryDirectory()))
                paths = [f"app/src/main/kotlin/File{i:04d}.kt" for i in range(count - 10)]
                paths.extend(f"core/src/main/kotlin/Core{i:04d}.kt" for i in range(10))
                self._populate_files(fixture, paths)

                code, stdout, stderr = self._run_main(["--repo-root", str(fixture)])
                self.assertEqual(code, 0)
                self.assertIn("::warning title=Import-build file budget warning::", stdout)
                self.assertIn(
                    f"[check_import_build_budget] WARNING: import-build file count is {count} / 999",
                    stdout,
                )
                self.assertIn(f"{expected_headroom} files of headroom remaining", stdout)
                self.assertIn(f"app/src/main/kotlin: {count - 10}", stdout)
                self.assertIn("core/src/main/kotlin: 10", stdout)
                self.assertEqual(stderr, "")

    def test_failure_threshold_1000_and_above_fails_with_remediation(self) -> None:
        for count, expected_excess_text in ((1000, "exceeded by 1 file"), (1005, "exceeded by 6 files")):
            with self.subTest(count=count):
                fixture = Path(self.enterContext(tempfile.TemporaryDirectory()))
                paths = [f"app/src/main/kotlin/File{i:04d}.kt" for i in range(count)]
                self._populate_files(fixture, paths)

                code, stdout, stderr = self._run_main(["--repo-root", str(fixture)])
                self.assertNotEqual(code, 0)
                self.assertEqual(stdout, "")
                self.assertIn("::error title=Import-build file budget exceeded::", stderr)
                self.assertIn(f"import-build file count is {count} / 999", stderr)
                self.assertIn(expected_excess_text, stderr)
                self.assertIn(f"app/src/main/kotlin: {count}", stderr)
                self.assertIn("remediation:", stderr)

    def test_git_index_counts_tracked_and_staged_and_ignores_untracked_and_staged_deletions(
        self,
    ) -> None:
        repo = self._init_git_repo()
        self._populate_files(
            repo,
            [
                "app/src/main/kotlin/TrackedKeep.kt",
                "app/src/main/kotlin/TrackedDelete.kt",
                "settings.gradle.kts",
                "docs/ignored.md",
            ],
        )
        self._git(repo, "add", ".")
        self._git(repo, "commit", "-m", "initial")

        # Stage a new import-build file, stage a deletion, and leave an untracked file.
        self._populate_files(
            repo,
            [
                "core/src/main/kotlin/StagedNew.kt",
                "app/src/main/kotlin/UntrackedIgnored.kt",
            ],
        )
        self._git(repo, "add", "core/src/main/kotlin/StagedNew.kt")
        self._git(repo, "rm", "app/src/main/kotlin/TrackedDelete.kt")

        files = budget.enumerate_import_build_files(repo)
        self.assertEqual(
            files,
            [
                "app/src/main/kotlin/TrackedKeep.kt",
                "core/src/main/kotlin/StagedNew.kt",
                "settings.gradle.kts",
            ],
        )

    def test_git_ref_audits_historical_commit_tree(self) -> None:
        repo = self._init_git_repo()
        self._populate_files(
            repo,
            [
                "app/src/main/kotlin/First.kt",
                "settings.gradle.kts",
            ],
        )
        self._git(repo, "add", ".")
        self._git(repo, "commit", "-m", "commit 1")
        first_sha = self._git(repo, "rev-parse", "HEAD").stdout.strip()

        self._populate_files(repo, ["app/src/main/kotlin/Second.kt"])
        self._git(repo, "add", ".")
        self._git(repo, "commit", "-m", "commit 2")

        code, stdout, stderr = self._run_main(
            ["--repo-root", str(repo), "--git-ref", first_sha]
        )
        self.assertEqual(code, 0)
        self.assertIn("import-build file count is 2 / 999 (997 files of headroom remaining", stdout)
        self.assertEqual(stderr, "")

    def test_historical_commit_3aa797f11_reports_836_when_present(self) -> None:
        check_commit = subprocess.run(
            ["git", "cat-file", "-e", "3aa797f11^{commit}"],
            cwd=REPO_ROOT,
            capture_output=True,
            check=False,
        )
        if check_commit.returncode != 0:
            self.skipTest("Shallow clone does not contain historical commit 3aa797f11")

        code, stdout, stderr = self._run_main(
            ["--repo-root", str(REPO_ROOT), "--git-ref", "3aa797f11"]
        )
        self.assertEqual(code, 0)
        self.assertIn("836 / 999", stdout)
        self.assertIn("163 files of headroom remaining", stdout)
        self.assertIn("app/src/main/kotlin: 378", stdout)
        self.assertIn("core/src/main/kotlin: 210", stdout)
        self.assertIn("app/src/main/res: 89", stdout)
        self.assertIn("app/src/main/cpp/third_party/openjpeg: 54", stdout)
        self.assertIn("materials/: 29", stdout)
        self.assertEqual(stderr, "")

    def test_parity_with_export_sync_branches_on_repository(self) -> None:
        budget_files = budget.enumerate_import_build_files(REPO_ROOT)
        manifest_files = manifest.enumerate_import_build_files(REPO_ROOT)
        out_dir = Path(self.enterContext(tempfile.TemporaryDirectory())) / "parity-staging"
        export_result = export_sync_branches.export_sync_trees(
            source_dir=REPO_ROOT,
            output_dir=out_dir,
            max_import_files=999,
        )

        self.assertEqual(budget_files, manifest_files)
        self.assertEqual(budget_files, list(export_result.import_build_files))
        self.assertEqual(len(budget_files), export_result.import_build_count)
        self.assertIn(".gitattributes", budget_files)
        self.assertIn("LICENSE", budget_files)
        self.assertIn("app/src/main/cpp/third_party/openjpeg/LICENSE", budget_files)
        self.assertIn("app/src/main/cpp/third_party/openjpeg/openjp2_amalgam.c", budget_files)
        self.assertNotIn("app/src/main/design-tokens/canonical-tokens.json", budget_files)
        self.assertNotIn("materials/README.md", budget_files)
        self.assertNotIn("mockgrid/build.gradle.kts", budget_files)
        self.assertNotIn(".editorconfig", budget_files)

    def test_invalid_threshold_arguments_return_exit_2(self) -> None:
        fixture = Path(self.enterContext(tempfile.TemporaryDirectory()))
        for bad_args in (
            ["--repo-root", str(fixture), "--max-files", "0"],
            ["--repo-root", str(fixture), "--warn-files", "-1"],
            ["--repo-root", str(fixture), "--warn-files", "1000", "--max-files", "999"],
        ):
            with self.subTest(args=bad_args):
                code, _stdout, stderr = self._run_main(bad_args)
                self.assertEqual(code, 2)
                self.assertIn("check_import_build_budget error:", stderr)


if __name__ == "__main__":
    unittest.main()
