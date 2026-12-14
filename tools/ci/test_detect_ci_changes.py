#!/usr/bin/env python3
"""Unit tests for tools/ci/detect_ci_changes.py."""

from __future__ import annotations

import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import detect_ci_changes as detector  # noqa: E402


class ClassifyChangedFilesTest(unittest.TestCase):
    def test_empty_list_fails_open(self) -> None:
        self.assertEqual(detector.classify_changed_files([]), detector.ALL_TRUE_FLAGS)

    def test_docs_only_skips_everything(self) -> None:
        flags = detector.classify_changed_files(["README.md", "docs/AUTO-PUBLISH.md", "AGENTS.md"])
        self.assertTrue(all(not value for value in flags.values()), flags)

    def test_tools_and_unrelated_workflow_skip_all_gradle_and_sdk_jobs(self) -> None:
        flags = detector.classify_changed_files([
            "tools/ci/report_junit.py",
            "tools/opensim/live.py",
            ".github/workflows/opensim-live.yml",
        ])
        self.assertEqual(
            flags,
            {
                "code": True,
                "spotless": False,
                "core": False,
                "mockgrid": False,
                "jvm_gradle": False,
                "jvm_tests": False,
                "app": False,
                "filament_matc": False,
                "app_build": False,
                "app_instrumentation": False,
            },
        )

    def test_core_test_only_runs_spotless_and_core_but_skips_mockgrid_and_app(self) -> None:
        flags = detector.classify_changed_files(["core/src/test/kotlin/app/linkpoint/core/FooTest.kt"])
        self.assertEqual(
            flags,
            {
                "code": True,
                "spotless": True,
                "core": True,
                "mockgrid": False,
                "jvm_gradle": True,
                "jvm_tests": True,
                "app": False,
                "filament_matc": False,
                "app_build": False,
                "app_instrumentation": False,
            },
        )

    def test_core_live_test_only_skips_mockgrid_and_app(self) -> None:
        flags = detector.classify_changed_files(["core/src/liveTest/kotlin/app/linkpoint/core/OpenSimLiveTest.kt"])
        self.assertTrue(flags["core"])
        self.assertTrue(flags["spotless"])
        self.assertFalse(flags["mockgrid"])
        self.assertFalse(flags["app"])
        self.assertFalse(flags["filament_matc"])
        self.assertFalse(flags["app_build"])
        self.assertFalse(flags["app_instrumentation"])

    def test_core_main_triggers_core_mockgrid_app_and_app_build_without_matc(self) -> None:
        flags = detector.classify_changed_files(["core/src/main/kotlin/app/linkpoint/core/Protocol.kt"])
        self.assertEqual(
            flags,
            {
                "code": True,
                "spotless": True,
                "core": True,
                "mockgrid": True,
                "jvm_gradle": True,
                "jvm_tests": True,
                "app": True,
                "filament_matc": False,
                "app_build": True,
                "app_instrumentation": True,
            },
        )

    def test_core_test_fixtures_triggers_core_mockgrid_and_app_tests_but_not_release_build_or_instrumentation(self) -> None:
        flags = detector.classify_changed_files(["core/src/testFixtures/kotlin/app/linkpoint/core/FakeGrid.kt"])
        self.assertTrue(flags["core"])
        self.assertTrue(flags["mockgrid"])
        self.assertTrue(flags["app"])
        self.assertFalse(flags["app_build"])
        self.assertFalse(flags["app_instrumentation"])
        self.assertFalse(flags["filament_matc"])

    def test_mockgrid_only_skips_core_and_app(self) -> None:
        flags = detector.classify_changed_files(["mockgrid/src/main/kotlin/MockGridMain.kt"])
        self.assertEqual(
            flags,
            {
                "code": True,
                "spotless": True,
                "core": False,
                "mockgrid": True,
                "jvm_gradle": True,
                "jvm_tests": True,
                "app": False,
                "filament_matc": False,
                "app_build": False,
                "app_instrumentation": False,
            },
        )

    def test_app_test_only_runs_spotless_and_app_tests_but_skips_core_mockgrid_matc_release_build_and_instrumentation(self) -> None:
        flags = detector.classify_changed_files(["app/src/test/kotlin/app/linkpoint/viewer/UiTest.kt"])
        self.assertEqual(
            flags,
            {
                "code": True,
                "spotless": True,
                "core": False,
                "mockgrid": False,
                "jvm_gradle": True,
                "jvm_tests": False,
                "app": True,
                "filament_matc": False,
                "app_build": False,
                "app_instrumentation": False,
            },
        )

    def test_app_android_test_only_runs_spotless_app_and_instrumentation_but_skips_release_build(self) -> None:
        flags = detector.classify_changed_files(["app/src/androidTest/kotlin/app/linkpoint/viewer/JniInstrumentedTest.kt"])
        self.assertEqual(
            flags,
            {
                "code": True,
                "spotless": True,
                "core": False,
                "mockgrid": False,
                "jvm_gradle": True,
                "jvm_tests": False,
                "app": True,
                "filament_matc": False,
                "app_build": False,
                "app_instrumentation": True,
            },
        )

    def test_app_main_ui_runs_spotless_app_tests_release_build_and_instrumentation_but_skips_core_mockgrid_and_matc(self) -> None:
        flags = detector.classify_changed_files(["app/src/main/kotlin/app/linkpoint/viewer/ui/Hud.kt"])
        self.assertEqual(
            flags,
            {
                "code": True,
                "spotless": True,
                "core": False,
                "mockgrid": False,
                "jvm_gradle": True,
                "jvm_tests": False,
                "app": True,
                "filament_matc": False,
                "app_build": True,
                "app_instrumentation": True,
            },
        )

    def test_app_xml_resource_only_skips_jvm_gradle_and_matc_but_runs_app_release_build_and_instrumentation(self) -> None:
        flags = detector.classify_changed_files(["app/src/main/res/values/strings.xml"])
        self.assertEqual(
            flags,
            {
                "code": True,
                "spotless": False,
                "core": False,
                "mockgrid": False,
                "jvm_gradle": False,
                "jvm_tests": False,
                "app": True,
                "filament_matc": False,
                "app_build": True,
                "app_instrumentation": True,
            },
        )

    def test_app_proguard_triggers_app_and_release_build_without_instrumentation(self) -> None:
        flags = detector.classify_changed_files(["app/proguard-rules.pro"])
        self.assertTrue(flags["app"])
        self.assertTrue(flags["app_build"])
        self.assertFalse(flags["app_instrumentation"])
        self.assertFalse(flags["jvm_gradle"])
        self.assertFalse(flags["filament_matc"])

    def test_materials_triggers_app_matc_release_build_and_instrumentation_without_core_or_mockgrid(self) -> None:
        flags = detector.classify_changed_files(["materials/prim_lit.mat"])
        self.assertEqual(
            flags,
            {
                "code": True,
                "spotless": False,
                "core": False,
                "mockgrid": False,
                "jvm_gradle": False,
                "jvm_tests": False,
                "app": True,
                "filament_matc": True,
                "app_build": True,
                "app_instrumentation": True,
            },
        )

    def test_compiled_filamat_asset_triggers_matc(self) -> None:
        flags = detector.classify_changed_files(["app/src/main/assets/materials/prim_lit.filamat"])
        self.assertTrue(flags["app"])
        self.assertTrue(flags["filament_matc"])
        self.assertTrue(flags["app_build"])
        self.assertTrue(flags["app_instrumentation"])

    def test_shared_gradle_and_ci_files_trigger_all_modules(self) -> None:
        shared_files = [
            "gradle/libs.versions.toml",
            "gradle/verification-metadata.xml",
            "gradlew",
            "build.gradle.kts",
            "settings.gradle.kts",
            "gradle.properties",
            ".github/workflows/ci.yml",
            ".github/workflows/reusable-verify.yml",
            "tools/ci/detect_ci_changes.py",
        ]
        for path in shared_files:
            with self.subTest(path=path):
                flags = detector.classify_changed_files([path])
                self.assertTrue(flags["core"])
                self.assertTrue(flags["mockgrid"])
                self.assertTrue(flags["spotless"])
                self.assertTrue(flags["app"])
                self.assertTrue(flags["app_build"])
                self.assertTrue(flags["app_instrumentation"])
                if path in (
                    "gradle/libs.versions.toml",
                    ".github/workflows/ci.yml",
                    ".github/workflows/reusable-verify.yml",
                    "tools/ci/detect_ci_changes.py",
                ):
                    self.assertTrue(flags["filament_matc"])
                else:
                    self.assertFalse(flags["filament_matc"])

    def test_setup_actions_trigger_expected_jobs(self) -> None:
        sdk_flags = detector.classify_changed_files([".github/actions/setup-android-sdk/action.yml"])
        self.assertTrue(sdk_flags["app"])
        self.assertTrue(sdk_flags["app_build"])
        self.assertTrue(sdk_flags["app_instrumentation"])
        self.assertFalse(sdk_flags["filament_matc"])
        self.assertFalse(sdk_flags["jvm_gradle"])

        matc_flags = detector.classify_changed_files([".github/actions/setup-filament-matc/action.yml"])
        self.assertTrue(matc_flags["app"])
        self.assertTrue(matc_flags["filament_matc"])
        self.assertFalse(matc_flags["app_build"])
        self.assertFalse(matc_flags["app_instrumentation"])
        self.assertFalse(matc_flags["jvm_gradle"])

        gmd_flags = detector.classify_changed_files([".github/actions/setup-android-gmd/action.yml"])
        self.assertTrue(gmd_flags["app_instrumentation"])
        self.assertFalse(gmd_flags["app"])
        self.assertFalse(gmd_flags["app_build"])
        self.assertFalse(gmd_flags["filament_matc"])
        self.assertFalse(gmd_flags["jvm_gradle"])


class DetectFlagsGitIntegrationTest(unittest.TestCase):
    def _git(self, cwd: Path, *args: str) -> str:
        return subprocess.check_output(["git", *args], cwd=cwd, text=True).strip()

    def _create_shallow_pr_merge_repo(self, pr_files: dict[str, str]) -> Path:
        base = Path(self.enterContext(tempfile.TemporaryDirectory()))
        origin = base / "origin"
        origin.mkdir()
        self._git(origin, "init", "-b", "main")
        self._git(origin, "config", "user.email", "ci@example.com")
        self._git(origin, "config", "user.name", "CI")

        (origin / "README.md").write_text("base\n", encoding="utf-8")
        self._git(origin, "add", ".")
        self._git(origin, "commit", "-m", "initial")

        self._git(origin, "checkout", "-b", "feature")
        for rel_path, content in pr_files.items():
            target = origin / rel_path
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_text(content, encoding="utf-8")
        self._git(origin, "add", ".")
        self._git(origin, "commit", "-m", "pr change")

        self._git(origin, "checkout", "main")
        (origin / "main-only.txt").write_text("advance main\n", encoding="utf-8")
        self._git(origin, "add", ".")
        self._git(origin, "commit", "-m", "advance main")
        self._git(origin, "merge", "--no-ff", "feature", "-m", "Merge PR")

        shallow = base / "shallow"
        subprocess.check_call(
            ["git", "clone", "--depth=2", f"file://{origin}", str(shallow)],
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
        )
        return shallow

    def test_depth_2_clone_detects_pr_changes_and_writes_github_output(self) -> None:
        shallow = self._create_shallow_pr_merge_repo({"app/src/test/kotlin/SampleTest.kt": "class SampleTest\n"})
        out_file = shallow / "github_output.txt"

        rc = detector.main([
            "--event",
            "pull_request",
            "--job",
            "app-build",
            "--repo-root",
            str(shallow),
            "--github-output",
            str(out_file),
        ])
        self.assertEqual(rc, 0)
        outputs = dict(line.split("=", 1) for line in out_file.read_text(encoding="utf-8").splitlines())
        self.assertEqual(outputs["code"], "true")
        self.assertEqual(outputs["spotless"], "true")
        self.assertEqual(outputs["app"], "true")
        self.assertEqual(outputs["app_build"], "false")
        self.assertEqual(outputs["app_instrumentation"], "false")
        self.assertEqual(outputs["core"], "false")
        self.assertEqual(outputs["mockgrid"], "false")
        self.assertEqual(outputs["filament_matc"], "false")

    def test_non_pr_events_always_run_everything(self) -> None:
        shallow = self._create_shallow_pr_merge_repo({"docs/notes.md": "docs only\n"})
        for event in ("merge_group", "push", "workflow_dispatch"):
            with self.subTest(event=event):
                flags, _ = detector.detect_flags(event, repo_root=str(shallow))
                self.assertEqual(flags, detector.ALL_TRUE_FLAGS)

    def test_non_merge_commit_fails_open_on_pull_request(self) -> None:
        repo = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self._git(repo, "init", "-b", "main")
        self._git(repo, "config", "user.email", "ci@example.com")
        self._git(repo, "config", "user.name", "CI")
        (repo / "README.md").write_text("hello\n", encoding="utf-8")
        self._git(repo, "add", ".")
        self._git(repo, "commit", "-m", "single commit")

        flags, _ = detector.detect_flags("pull_request", repo_root=str(repo))
        self.assertEqual(flags, detector.ALL_TRUE_FLAGS)


if __name__ == "__main__":
    unittest.main()
