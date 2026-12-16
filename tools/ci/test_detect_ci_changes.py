#!/usr/bin/env python3
"""Unit tests for tools/ci/detect_ci_changes.py."""

from __future__ import annotations

import http.server
import json
import os
import re
import subprocess
import sys
import tempfile
import textwrap
import threading
import unittest
from pathlib import Path
from unittest import mock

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
                "opensim": True,
            },
        )

    def test_test_vectors_triggers_core_only(self) -> None:
        flags = detector.classify_changed_files(["test-vectors/protocol/master_message_template_vectors.json"])
        self.assertEqual(
            flags,
            {
                "code": True,
                "spotless": False,
                "core": True,
                "mockgrid": False,
                "jvm_gradle": True,
                "jvm_tests": True,
                "app": False,
                "filament_matc": False,
                "app_build": False,
                "app_instrumentation": False,
                "opensim": False,
            },
        )

    def test_report_junit_sets_code_and_opensim_only(self) -> None:
        flags = detector.classify_changed_files(["tools/ci/report_junit.py"])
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
                "opensim": True,
            },
        )

    def test_verify_apk_native_alignment_triggers_app_build(self) -> None:
        flags = detector.classify_changed_files(["tools/ci/verify_apk_native_alignment.py"])
        self.assertTrue(flags["code"])
        self.assertTrue(flags["app_build"])
        self.assertFalse(flags["app_instrumentation"])
        self.assertFalse(flags["opensim"])

    def test_opensim_flag_matches_expected_paths_only(self) -> None:
        opensim_paths = [
            "core/src/test/kotlin/app/linkpoint/core/FooTest.kt",
            "mockgrid/src/main/kotlin/MockGridMain.kt",
            "tools/opensim/live.py",
            "tools/opensim/report_junit.py",
            "tools/ci/report_junit.py",
            "tools/ci/detect_ci_changes.py",
            "gradle/libs.versions.toml",
            "gradlew",
            "build.gradle.kts",
            "settings.gradle.kts",
            "gradle.properties",
            ".github/workflows/opensim-live.yml",
        ]
        for path in opensim_paths:
            with self.subTest(opensim_path=path):
                flags = detector.classify_changed_files([path])
                self.assertTrue(flags["opensim"], f"Expected opensim=True for {path}")

        non_opensim_paths = [
            "app/src/main/kotlin/app/linkpoint/viewer/ui/Hud.kt",
            ".github/workflows/ci.yml",
            ".github/workflows/reusable-verify.yml",
            "tools/ci/check_pinned_actions.sh",
            "docs/AUTO-PUBLISH.md",
        ]
        for path in non_opensim_paths:
            with self.subTest(non_opensim_path=path):
                flags = detector.classify_changed_files([path])
                self.assertFalse(flags["opensim"], f"Expected opensim=False for {path}")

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
                "opensim": True,
            },
        )

    def test_j2k_corpus_fixture_triggers_core_and_app_tests_without_mockgrid_or_release_build(self) -> None:
        flags = detector.classify_changed_files(["core/src/test/resources/j2k/rev5.j2k"])
        self.assertEqual(
            flags,
            {
                "code": True,
                "spotless": False,
                "core": True,
                "mockgrid": False,
                "jvm_gradle": True,
                "jvm_tests": True,
                "app": True,
                "filament_matc": False,
                "app_build": False,
                "app_instrumentation": False,
                "opensim": True,
            },
        )

    def test_protocol_test_vectors_trigger_core_without_spotless_mockgrid_or_app(self) -> None:
        flags = detector.classify_changed_files(["test-vectors/protocol/master_message_template_vectors.json"])
        self.assertEqual(
            flags,
            {
                "code": True,
                "spotless": False,
                "core": True,
                "mockgrid": False,
                "jvm_gradle": True,
                "jvm_tests": True,
                "app": False,
                "filament_matc": False,
                "app_build": False,
                "app_instrumentation": False,
                "opensim": False,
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

    def test_core_main_triggers_core_mockgrid_app_app_build_and_instrumentation_without_matc(self) -> None:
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
                "opensim": True,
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
                "opensim": True,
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
                "opensim": False,
            },
        )

    def test_app_cpp_test_only_runs_app_tests_and_skips_release_build_and_instrumentation(self) -> None:
        flags = detector.classify_changed_files(["app/src/test/cpp/linkpoint_texcomp_test.cpp"])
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
                "app_build": False,
                "app_instrumentation": False,
                "opensim": False,
            },
        )

    def test_app_main_cpp_runs_app_tests_release_build_and_instrumentation(self) -> None:
        flags = detector.classify_changed_files(["app/src/main/cpp/linkpoint_texcomp.cpp"])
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
                "opensim": False,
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
                "opensim": False,
            },
        )

    def test_app_main_ui_runs_spotless_app_tests_and_release_build_but_skips_core_mockgrid_matc_and_instrumentation(self) -> None:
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
                "app_instrumentation": False,
                "opensim": False,
            },
        )

    def test_app_xml_resource_only_skips_jvm_gradle_matc_and_instrumentation_but_runs_app_and_release_build(self) -> None:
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
                "app_instrumentation": False,
                "opensim": False,
            },
        )

    def test_materials_triggers_app_matc_and_release_build_without_core_mockgrid_or_instrumentation(self) -> None:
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
                "app_instrumentation": False,
                "opensim": False,
            },
        )

    def test_compiled_filamat_asset_triggers_matc_without_instrumentation(self) -> None:
        flags = detector.classify_changed_files(["app/src/main/assets/materials/prim_lit.filamat"])
        self.assertTrue(flags["app"])
        self.assertTrue(flags["filament_matc"])
        self.assertTrue(flags["app_build"])
        self.assertFalse(flags["app_instrumentation"])

    def test_manifest_jni_and_component_paths_trigger_instrumentation(self) -> None:
        instrumentation_paths = [
            "app/src/main/AndroidManifest.xml",
            "app/src/main/res/xml/file_paths.xml",
            "app/src/main/cpp/texcomp_jni.cpp",
            "app/build.gradle.kts",
            "app/src/main/kotlin/app/linkpoint/viewer/LinkpointApp.kt",
            "app/src/main/kotlin/app/linkpoint/viewer/MainActivity.kt",
            "app/src/main/kotlin/app/linkpoint/viewer/ViewerService.kt",
            "app/src/main/kotlin/app/linkpoint/viewer/LocalGridService.kt",
            "app/src/main/kotlin/app/linkpoint/viewer/McpBridgeService.kt",
            "app/src/main/kotlin/app/linkpoint/viewer/ViewerHost.kt",
            "app/src/main/kotlin/app/linkpoint/viewer/BackgroundNotificationManager.kt",
            "app/src/main/kotlin/app/linkpoint/viewer/notifications/ChatDirectReplyReceiver.kt",
            "app/src/main/kotlin/app/linkpoint/viewer/tiles/LinkpointQuickSettingsTiles.kt",
            "app/src/main/kotlin/app/linkpoint/viewer/widgets/PresenceGlanceWidget.kt",
            "app/src/main/kotlin/app/linkpoint/viewer/voice/VoiceCallActionReceiver.kt",
            "app/src/main/kotlin/app/linkpoint/viewer/chat/MlKitChatTranslationEngine.kt",
            "app/src/main/kotlin/app/linkpoint/viewer/data/Prefs.kt",
            "app/src/main/kotlin/app/linkpoint/viewer/diagnostics/AutoBugReporter.kt",
            "app/src/main/kotlin/app/linkpoint/viewer/ui/LoginScreen.kt",
            "app/src/debug/res/xml/network_security_config.xml",
            "app/src/main/kotlin/app/linkpoint/viewer/world/NativeTextureCompressor.kt",
            "app/src/main/kotlin/app/linkpoint/viewer/world/NativeJ2kDecoder.kt",
            "app/src/main/kotlin/app/linkpoint/viewer/world/BoundedRenderCaches.kt",
            "app/src/main/kotlin/app/linkpoint/viewer/world/Geometry.kt",
            "app/src/main/kotlin/app/linkpoint/viewer/world/gles/GlesContextManager.kt",
            "app/src/main/kotlin/app/linkpoint/viewer/world/gles/GlesGeometryCache.kt",
            "app/src/main/kotlin/app/linkpoint/viewer/world/shared/SharedRenderResourcePool.kt",
            "app/src/main/kotlin/app/linkpoint/viewer/voice/NativeVoiceApmBridge.kt",
            "app/src/main/kotlin/app/linkpoint/viewer/voice/LinkpointAudioProcessingFactory.kt",
        ]
        for path in instrumentation_paths:
            with self.subTest(path=path):
                flags = detector.classify_changed_files([path])
                self.assertTrue(flags["app"], flags)
                self.assertTrue(flags["app_build"], flags)
                self.assertTrue(flags["app_instrumentation"], flags)
                self.assertFalse(flags["core"], flags)
                self.assertFalse(flags["mockgrid"], flags)
                self.assertFalse(flags["filament_matc"], flags)

    def test_core_build_gradle_triggers_app_build_and_instrumentation(self) -> None:
        for path in ("core/build.gradle.kts", "core/build.gradle"):
            with self.subTest(path=path):
                flags = detector.classify_changed_files([path])
                self.assertTrue(flags["core"], flags)
                self.assertTrue(flags["mockgrid"], flags)
                self.assertTrue(flags["app"], flags)
                self.assertTrue(flags["app_build"], flags)
                self.assertTrue(flags["app_instrumentation"], flags)
                self.assertFalse(flags["filament_matc"], flags)

    def test_wall_clock_polling_baseline_triggers_core_mockgrid_and_app_only(self) -> None:
        repo_root = Path(__file__).resolve().parents[2]
        scanner_path = repo_root / "core/src/testFixtures/kotlin/app/linkpoint/core/WallClockPollingScanner.kt"
        scanner_text = scanner_path.read_text(encoding="utf-8")
        match = re.search(
            r'const\s+val\s+DEFAULT_BASELINE_PATH(?:\s*:\s*String)?\s*=\s*"([^"]+)"',
            scanner_text,
        )
        self.assertIsNotNone(match, f"Could not find DEFAULT_BASELINE_PATH in {scanner_path}")
        baseline_path = match.group(1)
        self.assertTrue((repo_root / baseline_path).is_file(), f"Baseline file missing: {baseline_path}")

        flags = detector.classify_changed_files([baseline_path])
        self.assertEqual(
            flags,
            {
                "code": True,
                "spotless": False,
                "core": True,
                "mockgrid": True,
                "jvm_gradle": True,
                "jvm_tests": True,
                "app": True,
                "filament_matc": False,
                "app_build": False,
                "app_instrumentation": False,
                "opensim": False,
            },
        )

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
        self.assertEqual(outputs["opensim"], "false")

    def _create_merge_group_repo(
        self,
        changed_files: dict[str, str],
        extra_commits: int = 0,
    ) -> tuple[Path, Path, str]:
        base = Path(self.enterContext(tempfile.TemporaryDirectory()))
        origin = base / "origin"
        origin.mkdir()
        self._git(origin, "init", "-b", "main")
        self._git(origin, "config", "user.email", "ci@example.com")
        self._git(origin, "config", "user.name", "CI")

        (origin / "README.md").write_text("base\n", encoding="utf-8")
        self._git(origin, "add", ".")
        self._git(origin, "commit", "-m", "base commit")
        base_sha = self._git(origin, "rev-parse", "HEAD")

        for idx in range(extra_commits):
            extra_doc = origin / f"docs/extra-{idx}.md"
            extra_doc.parent.mkdir(parents=True, exist_ok=True)
            extra_doc.write_text(f"extra {idx}\n", encoding="utf-8")
            self._git(origin, "add", ".")
            self._git(origin, "commit", "-m", f"extra commit {idx}")

        for rel_path, content in changed_files.items():
            target = origin / rel_path
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_text(content, encoding="utf-8")
        self._git(origin, "add", ".")
        self._git(origin, "commit", "-m", "merge group head")

        shallow = base / "shallow"
        subprocess.check_call(
            ["git", "clone", "--depth=2", f"file://{origin}", str(shallow)],
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
        )
        return origin, shallow, base_sha

    def test_non_pr_events_always_run_everything(self) -> None:
        shallow = self._create_shallow_pr_merge_repo({"docs/notes.md": "docs only\n"})
        for event in ("push", "workflow_dispatch"):
            with self.subTest(event=event):
                flags, _ = detector.detect_flags(event, repo_root=str(shallow))
                self.assertEqual(flags, detector.ALL_TRUE_FLAGS)

    def test_merge_group_docs_only_skips_all_jobs(self) -> None:
        _, shallow, base_sha = self._create_merge_group_repo({"docs/AUTO-PUBLISH.md": "updated docs\n"})
        out_file = shallow / "github_output.txt"

        rc = detector.main([
            "--event",
            "merge_group",
            "--merge-group-base-sha",
            base_sha,
            "--repo-root",
            str(shallow),
            "--github-output",
            str(out_file),
        ])
        self.assertEqual(rc, 0)
        outputs = dict(line.split("=", 1) for line in out_file.read_text(encoding="utf-8").splitlines())
        self.assertTrue(all(outputs[key] == "false" for key in detector.ALL_TRUE_FLAGS), outputs)
        self.assertEqual(outputs["sensitive"], "true")
        self.assertEqual(outputs["sensitive_categories"], "non_pr_event")
        self.assertEqual(outputs["automerge_eligible"], "false")

    def test_merge_group_protocol_vectors_trigger_core_after_depth_1_fetch(self) -> None:
        _, shallow, base_sha = self._create_merge_group_repo(
            {"test-vectors/protocol/master_message_template_vectors.json": "{}\n"},
            extra_commits=2,
        )
        # Base SHA is outside --depth=2 clone until fetched with --depth=1
        flags_before_fetch, _ = detector.detect_flags(
            "merge_group",
            repo_root=str(shallow),
            merge_group_base_sha=base_sha,
        )
        self.assertEqual(flags_before_fetch, detector.ALL_TRUE_FLAGS)

        subprocess.check_call(
            ["git", "fetch", "--no-tags", "--depth=1", "origin", base_sha],
            cwd=shallow,
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
        )
        flags_after_fetch, _ = detector.detect_flags(
            "merge_group",
            repo_root=str(shallow),
            merge_group_base_sha=base_sha,
        )
        self.assertTrue(flags_after_fetch["code"])
        self.assertTrue(flags_after_fetch["core"])
        self.assertTrue(flags_after_fetch["jvm_gradle"])
        self.assertTrue(flags_after_fetch["jvm_tests"])
        self.assertFalse(flags_after_fetch["spotless"])
        self.assertFalse(flags_after_fetch["mockgrid"])
        self.assertFalse(flags_after_fetch["app"])
        self.assertFalse(flags_after_fetch["app_build"])
        self.assertFalse(flags_after_fetch["app_instrumentation"])

    def test_merge_group_fails_open_when_base_sha_missing_zero_or_invalid(self) -> None:
        _, shallow, _ = self._create_merge_group_repo({"docs/notes.md": "docs only\n"})
        for bad_sha in ("", "   ", "0" * 40, "deadbeef" * 5, "not-a-sha"):
            with self.subTest(base_sha=bad_sha):
                flags, _ = detector.detect_flags(
                    "merge_group",
                    repo_root=str(shallow),
                    merge_group_base_sha=bad_sha,
                )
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

    def _create_linear_repo(self, head_files: dict[str, str]) -> tuple[Path, str, str]:
        repo = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self._git(repo, "init", "-b", "main")
        self._git(repo, "config", "user.email", "ci@example.com")
        self._git(repo, "config", "user.name", "CI")

        (repo / "README.md").write_text("base\n", encoding="utf-8")
        self._git(repo, "add", ".")
        self._git(repo, "commit", "-m", "base")
        base_sha = self._git(repo, "rev-parse", "HEAD")

        for rel_path, content in head_files.items():
            target = repo / rel_path
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_text(content, encoding="utf-8")
        self._git(repo, "add", ".")
        self._git(repo, "commit", "-m", "head change")
        head_sha = self._git(repo, "rev-parse", "HEAD")
        return repo, base_sha, head_sha

    def test_merge_group_with_base_sha_skips_opensim_for_ui_only_changes(self) -> None:
        repo, base_sha, _ = self._create_linear_repo({"app/src/main/kotlin/Hud.kt": "class Hud\n"})
        out_file = repo / "github_output.txt"

        rc = detector.main([
            "--event",
            "merge_group",
            "--base-sha",
            base_sha,
            "--job",
            "opensim-live",
            "--repo-root",
            str(repo),
            "--github-output",
            str(out_file),
        ])
        self.assertEqual(rc, 0)
        outputs = dict(line.split("=", 1) for line in out_file.read_text(encoding="utf-8").splitlines())
        self.assertEqual(outputs["code"], "true")
        self.assertEqual(outputs["app"], "true")
        self.assertEqual(outputs["opensim"], "false")

    def test_merge_group_with_base_sha_enables_opensim_for_report_junit(self) -> None:
        repo, base_sha, _ = self._create_linear_repo({"tools/ci/report_junit.py": "# updated\n"})
        out_file = repo / "github_output.txt"

        rc = detector.main([
            "--event",
            "merge_group",
            "--base-sha",
            base_sha,
            "--job",
            "opensim-live",
            "--repo-root",
            str(repo),
            "--github-output",
            str(out_file),
        ])
        self.assertEqual(rc, 0)
        outputs = dict(line.split("=", 1) for line in out_file.read_text(encoding="utf-8").splitlines())
        self.assertEqual(outputs["code"], "true")
        self.assertEqual(outputs["opensim"], "true")
        self.assertEqual(outputs["core"], "false")
        self.assertEqual(outputs["app"], "false")

    def test_merge_group_fails_open_when_base_sha_unavailable_or_empty_diff(self) -> None:
        repo, _, head_sha = self._create_linear_repo({"app/src/main/kotlin/Hud.kt": "class Hud\n"})
        for label, base_sha in (
            ("missing", None),
            ("empty", ""),
            ("all-zero", "0000000000000000000000000000000000000000"),
            ("unknown-commit", "deadbeefdeadbeefdeadbeefdeadbeefdeadbeef"),
            ("empty-diff", head_sha),
        ):
            with self.subTest(case=label):
                flags, _ = detector.detect_flags("merge_group", repo_root=str(repo), base_sha=base_sha)
                self.assertEqual(flags, detector.ALL_TRUE_FLAGS)

    def test_non_merge_commit_fails_closed_for_sensitive_classification(self) -> None:
        repo = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self._git(repo, "init", "-b", "main")
        self._git(repo, "config", "user.email", "ci@example.com")
        self._git(repo, "config", "user.name", "CI")
        (repo / "README.md").write_text("hello\n", encoding="utf-8")
        self._git(repo, "add", ".")
        self._git(repo, "commit", "-m", "single commit")

        result, _ = detector.detect_sensitive_classification("pull_request", repo_root=str(repo))
        self.assertTrue(result["sensitive"])
        self.assertEqual(result["sensitive_categories"], ["diff_unavailable"])
        self.assertFalse(result["automerge_eligible"])

    def test_depth_2_clone_emits_sensitive_outputs_for_sensitive_and_non_sensitive_prs(self) -> None:
        cases = (
            ("core/src/main/kotlin/app/linkpoint/core/ViewerSession.kt", "true", "core_protocol", "false"),
            ("app/src/main/kotlin/app/linkpoint/viewer/world/WorldRenderer.kt", "true", "filament_rendering", "false"),
            ("app/src/main/kotlin/app/linkpoint/viewer/update/UpdateSigner.kt", "true", "security", "false"),
            ("app/src/main/kotlin/app/linkpoint/viewer/ui/Hud.kt", "false", "", "true"),
        )
        for rel_path, expected_sensitive, expected_categories, expected_automerge in cases:
            with self.subTest(rel_path=rel_path):
                shallow = self._create_shallow_pr_merge_repo({rel_path: "// changed\n"})
                out_file = shallow / "github_output.txt"
                rc = detector.main([
                    "--event",
                    "pull_request",
                    "--repo-root",
                    str(shallow),
                    "--github-output",
                    str(out_file),
                ])
                self.assertEqual(rc, 0)
                outputs = dict(line.split("=", 1) for line in out_file.read_text(encoding="utf-8").splitlines())
                self.assertEqual(outputs["sensitive"], expected_sensitive)
                self.assertEqual(outputs["sensitive_categories"], expected_categories)
                self.assertEqual(outputs["automerge_eligible"], expected_automerge)


class SensitivePathClassificationTest(unittest.TestCase):
    def test_core_protocol_paths(self) -> None:
        paths = [
            "core/src/main/kotlin/app/linkpoint/core/net/UdpCircuit.kt",
            "core/src/main/kotlin/app/linkpoint/core/login/LoginClient.kt",
            "core/src/main/kotlin/app/linkpoint/core/sim/RegionSession.kt",
            "core/src/main/kotlin/app/linkpoint/core/voice/VoiceController.kt",
            "core/src/main/kotlin/app/linkpoint/core/inventory/InventoryStore.kt",
            "core/src/main/kotlin/app/linkpoint/core/appearance/AppearanceBaker.kt",
            "core/src/main/kotlin/app/linkpoint/core/ViewerSession.kt",
        ]
        for path in paths:
            with self.subTest(path=path):
                result = detector.classify_sensitive_paths([path])
                self.assertTrue(result["sensitive"])
                self.assertIn("core_protocol", result["sensitive_categories"])
                self.assertFalse(result["automerge_eligible"])

    def test_filament_rendering_paths(self) -> None:
        paths = [
            "app/src/main/kotlin/app/linkpoint/viewer/world/WorldRenderer.kt",
            "materials/prim_lit.mat",
            "app/src/main/assets/materials/prim_lit.filamat",
            "app/src/main/cpp/j2k_decoder.cpp",
        ]
        for path in paths:
            with self.subTest(path=path):
                result = detector.classify_sensitive_paths([path])
                self.assertTrue(result["sensitive"])
                self.assertEqual(result["sensitive_categories"], ["filament_rendering"])
                self.assertFalse(result["automerge_eligible"])

    def test_security_paths(self) -> None:
        paths = [
            "app/src/main/kotlin/app/linkpoint/viewer/security/KeyGuard.kt",
            ".github/workflows/ci.yml",
            ".github/actions/setup-android-sdk/action.yml",
            ".github/actions/setup-android-gmd/action.yml",
            ".github/actions/setup-filament-matc/action.yml",
            ".github/rulesets/main-protection.json",
            ".revyl/config.yaml",
            "tools/ci/check_repo_guardrails.sh",
            "tools/opensim/install_libgdiplus.sh",
            "tools/opensim/live.py",
            "tools/compile_materials.sh",
            "build.gradle.kts",
            "settings.gradle.kts",
            "gradlew",
            "gradlew.bat",
            "gradle/wrapper/gradle-wrapper.properties",
            "gradle/wrapper/gradle-wrapper.jar",
            "gradle/verification-metadata.xml",
            "gradle/verification-keyring.keys",
            "core/build.gradle.kts",
            "mockgrid/build.gradle.kts",
            ".github/CODEOWNERS",
            ".github/sensitive-paths.json",
            "app/src/main/AndroidManifest.xml",
            "app/src/main/res/xml/network_security_config.xml",
            "app/src/debug/res/xml/network_security_config.xml",
            "app/src/main/res/xml/data_extraction_rules.xml",
            "app/src/main/res/xml/file_paths.xml",
            "app/src/main/kotlin/app/linkpoint/viewer/data/SecretStore.kt",
            "core/src/main/kotlin/app/linkpoint/core/net/EndpointPolicy.kt",
            "app/src/main/kotlin/app/linkpoint/viewer/diagnostics/AutoBugReporter.kt",
            "app/src/main/kotlin/app/linkpoint/viewer/update/UpdateSigner.kt",
            "app/src/main/kotlin/app/linkpoint/viewer/update/UpdateChecker.kt",
            "app/src/main/kotlin/app/linkpoint/viewer/update/UpdateInstaller.kt",
            "app/src/main/kotlin/app/linkpoint/viewer/net/ParcelMediaHttpGuard.kt",
            "core/src/main/kotlin/app/linkpoint/core/login/AccountKey.kt",
            "core/src/main/kotlin/app/linkpoint/core/mcp/McpLocalServer.kt",
            "app/src/main/kotlin/app/linkpoint/viewer/McpBridgeService.kt",
        ]
        for path in paths:
            with self.subTest(path=path):
                result = detector.classify_sensitive_paths([path])
                self.assertTrue(result["sensitive"])
                self.assertIn("security", result["sensitive_categories"])
                self.assertFalse(result["automerge_eligible"])

    def test_multi_category_overlap_and_combined_pr(self) -> None:
        overlap = detector.classify_sensitive_paths(["core/src/main/kotlin/app/linkpoint/core/net/EndpointPolicy.kt"])
        self.assertTrue(overlap["sensitive"])
        self.assertEqual(overlap["sensitive_categories"], ["core_protocol", "security"])
        self.assertFalse(overlap["automerge_eligible"])

        combined = detector.classify_sensitive_paths([
            "core/src/main/kotlin/app/linkpoint/core/ViewerSession.kt",
            "app/src/main/kotlin/app/linkpoint/viewer/world/WorldRenderer.kt",
            "app/src/main/kotlin/app/linkpoint/viewer/update/UpdateSigner.kt",
        ])
        self.assertTrue(combined["sensitive"])
        self.assertEqual(combined["sensitive_categories"], ["core_protocol", "filament_rendering", "security"])
        self.assertFalse(combined["automerge_eligible"])

    def test_non_sensitive_paths_are_automerge_eligible(self) -> None:
        non_sensitive_sets = [
            ["README.md", "docs/AUTO-PUBLISH.md"],
            ["app/src/main/kotlin/app/linkpoint/viewer/ui/Hud.kt"],
            ["app/src/test/kotlin/app/linkpoint/viewer/UiTest.kt"],
            ["mockgrid/src/main/kotlin/MockGridMain.kt"],
            ["app/src/main/res/values/strings.xml"],
        ]
        for paths in non_sensitive_sets:
            with self.subTest(paths=paths):
                result = detector.classify_sensitive_paths(paths)
                self.assertFalse(result["sensitive"])
                self.assertEqual(result["sensitive_categories"], [])
                self.assertTrue(result["automerge_eligible"])

    def test_fail_closed_on_missing_diff_or_invalid_policy(self) -> None:
        missing_diff = detector.classify_sensitive_paths(None)
        self.assertTrue(missing_diff["sensitive"])
        self.assertEqual(missing_diff["sensitive_categories"], ["diff_unavailable"])
        self.assertFalse(missing_diff["automerge_eligible"])

        empty_diff = detector.classify_sensitive_paths([])
        self.assertTrue(empty_diff["sensitive"])
        self.assertEqual(empty_diff["sensitive_categories"], ["diff_unavailable"])
        self.assertFalse(empty_diff["automerge_eligible"])

        bad_policy = detector.classify_sensitive_paths(
            ["README.md"],
            policy_path="/nonexistent/sensitive-paths.json",
        )
        self.assertTrue(bad_policy["sensitive"])
        self.assertEqual(bad_policy["sensitive_categories"], ["policy_unavailable"])
        self.assertFalse(bad_policy["automerge_eligible"])

    def test_path_matches_pattern_recursive_directory_and_segment_glob_semantics(self) -> None:
        # Recursive directory patterns like **/security/ must match at root and nested depths
        self.assertTrue(detector.path_matches_pattern("security/KeyGuard.kt", "**/security/"))
        self.assertTrue(detector.path_matches_pattern("app/src/main/kotlin/security/KeyGuard.kt", "**/security/"))
        self.assertTrue(detector.path_matches_pattern("app/security/nested/Sub.kt", "**/security/"))
        self.assertFalse(detector.path_matches_pattern("app/my_security/KeyGuard.kt", "**/security/"))
        self.assertFalse(detector.path_matches_pattern("app/security_extra/KeyGuard.kt", "**/security/"))
        self.assertFalse(detector.path_matches_pattern("app/security", "**/security/"))

        # Single wildcard * must not cross '/'
        self.assertTrue(detector.path_matches_pattern("McpBridge.kt", "**/Mcp*.kt"))
        self.assertTrue(detector.path_matches_pattern("app/src/main/kotlin/McpBridgeService.kt", "**/Mcp*.kt"))
        self.assertFalse(detector.path_matches_pattern("app/Mcp/Sub.kt", "**/Mcp*.kt"))
        self.assertFalse(detector.path_matches_pattern("app/McpDir/sub/File.kt", "**/Mcp*.kt"))

        self.assertTrue(detector.path_matches_pattern("app/src/a/Foo.kt", "app/src/*/Foo.kt"))
        self.assertFalse(detector.path_matches_pattern("app/src/a/b/Foo.kt", "app/src/*/Foo.kt"))

        self.assertTrue(detector.path_matches_pattern("app/foo/security/Bar.kt", "app/*/security/"))
        self.assertFalse(detector.path_matches_pattern("app/foo/bar/security/Bar.kt", "app/*/security/"))

        # Mid-pattern /**/ matches zero or more directories
        self.assertTrue(detector.path_matches_pattern("a/b.kt", "a/**/b.kt"))
        self.assertTrue(detector.path_matches_pattern("a/x/b.kt", "a/**/b.kt"))
        self.assertTrue(detector.path_matches_pattern("a/x/y/b.kt", "a/**/b.kt"))
        self.assertFalse(detector.path_matches_pattern("a/xb.kt", "a/**/b.kt"))

        # Single-character ? must not cross '/'
        self.assertTrue(detector.path_matches_pattern("app/a.kt", "app/?.kt"))
        self.assertFalse(detector.path_matches_pattern("app/a/b.kt", "app/a?.kt"))


class SensitivePathGateTest(unittest.TestCase):
    def _write_policy(self, payload: dict[str, object]) -> Path:
        tmpdir = Path(self.enterContext(tempfile.TemporaryDirectory()))
        policy_file = tmpdir / "sensitive-paths.json"
        policy_file.write_text(json.dumps(payload), encoding="utf-8")
        return policy_file

    def test_non_sensitive_passes_immediately(self) -> None:
        passed, msg = detector.evaluate_sensitive_gate(event_name="pull_request", sensitive=False)
        self.assertTrue(passed)
        self.assertIn("automerge_eligible=true", msg)

    def test_merge_group_passes_after_ruleset_enforcement(self) -> None:
        passed, msg = detector.evaluate_sensitive_gate(
            event_name="merge_group",
            sensitive=True,
            sensitive_categories="core_protocol",
        )
        self.assertTrue(passed)
        self.assertIn("merge_group", msg)

    def test_pull_request_sensitive_requires_current_head_approval(self) -> None:
        head_sha = "abc123"
        passed, msg = detector.evaluate_sensitive_gate(
            event_name="pull_request",
            sensitive=True,
            sensitive_categories="security",
            repo="Kaleaon/Linkpoint-Android",
            pr_number="42",
            head_sha=head_sha,
            reviews_fetcher=lambda _r, _p, _t: [],
        )
        self.assertFalse(passed)
        self.assertIn("blocked merge", msg)

        stale_passed, _ = detector.evaluate_sensitive_gate(
            event_name="pull_request",
            sensitive=True,
            sensitive_categories="security",
            repo="Kaleaon/Linkpoint-Android",
            pr_number="42",
            head_sha=head_sha,
            reviews_fetcher=lambda _r, _p, _t: [
                {"state": "APPROVED", "commit_id": "old999", "user": {"login": "Kaleaon"}},
            ],
        )
        self.assertFalse(stale_passed)

        approved_passed, approved_msg = detector.evaluate_sensitive_gate(
            event_name="pull_request",
            sensitive=True,
            sensitive_categories="security",
            repo="Kaleaon/Linkpoint-Android",
            pr_number="42",
            head_sha=head_sha,
            reviews_fetcher=lambda _r, _p, _t: [
                {"state": "APPROVED", "commit_id": head_sha, "user": {"login": "Kaleaon"}},
                {"state": "COMMENTED", "commit_id": head_sha, "user": {"login": "Kaleaon"}},
            ],
        )
        self.assertTrue(approved_passed)
        self.assertIn("Kaleaon", approved_msg)

        revoked_passed, _ = detector.evaluate_sensitive_gate(
            event_name="pull_request",
            sensitive=True,
            sensitive_categories="security",
            repo="Kaleaon/Linkpoint-Android",
            pr_number="42",
            head_sha=head_sha,
            reviews_fetcher=lambda _r, _p, _t: [
                {"state": "APPROVED", "commit_id": head_sha, "user": {"login": "Kaleaon"}},
                {"state": "CHANGES_REQUESTED", "commit_id": head_sha, "user": {"login": "Kaleaon"}},
            ],
        )
        self.assertFalse(revoked_passed)

    def test_pull_request_sensitive_fails_closed_when_head_sha_missing(self) -> None:
        for missing_sha in ("", "   "):
            with self.subTest(head_sha=missing_sha):
                passed, msg = detector.evaluate_sensitive_gate(
                    event_name="pull_request",
                    sensitive=True,
                    sensitive_categories="security",
                    repo="Kaleaon/Linkpoint-Android",
                    pr_number="42",
                    head_sha=missing_sha,
                    reviews_fetcher=lambda _r, _p, _t: [
                        {"state": "APPROVED", "commit_id": "old999", "user": {"login": "Kaleaon"}},
                    ],
                )
                self.assertFalse(passed)
                self.assertIn("head commit SHA", msg)

    def test_pull_request_sensitive_requires_authorized_owners_for_every_category(self) -> None:
        policy_file = self._write_policy({
            "version": 1,
            "default_owners": ["@DefaultOwner"],
            "categories": {
                "core_protocol": {"owners": ["@Alice"], "paths": ["core/"]},
                "filament_rendering": {"owners": ["@Bob", "@Carol"], "paths": ["materials/"]},
                "security": {"owners": ["@SecLead"], "paths": ["tools/ci/"]},
            },
        })
        head_sha = "deadbeef"

        # Non-owner approval on current head must not pass
        non_owner_passed, _ = detector.evaluate_sensitive_gate(
            event_name="pull_request",
            sensitive=True,
            sensitive_categories="security",
            repo="Kaleaon/Linkpoint-Android",
            pr_number="42",
            head_sha=head_sha,
            policy_path=policy_file,
            reviews_fetcher=lambda _r, _p, _t: [
                {"state": "APPROVED", "commit_id": head_sha, "user": {"login": "random-contributor"}},
            ],
        )
        self.assertFalse(non_owner_passed)

        # Case-insensitive owner match passes
        ci_passed, ci_msg = detector.evaluate_sensitive_gate(
            event_name="pull_request",
            sensitive=True,
            sensitive_categories="security",
            repo="Kaleaon/Linkpoint-Android",
            pr_number="42",
            head_sha=head_sha,
            policy_path=policy_file,
            reviews_fetcher=lambda _r, _p, _t: [
                {"state": "APPROVED", "commit_id": head_sha, "user": {"login": "seclead"}},
            ],
        )
        self.assertTrue(ci_passed, ci_msg)

        # Multi-category requires approval from an authorized owner of EVERY matched category
        partial_passed, partial_msg = detector.evaluate_sensitive_gate(
            event_name="pull_request",
            sensitive=True,
            sensitive_categories="core_protocol,security",
            repo="Kaleaon/Linkpoint-Android",
            pr_number="42",
            head_sha=head_sha,
            policy_path=policy_file,
            reviews_fetcher=lambda _r, _p, _t: [
                {"state": "APPROVED", "commit_id": head_sha, "user": {"login": "Alice"}},
            ],
        )
        self.assertFalse(partial_passed)
        self.assertIn("security", partial_msg)

        all_covered_passed, all_covered_msg = detector.evaluate_sensitive_gate(
            event_name="pull_request",
            sensitive=True,
            sensitive_categories="core_protocol,security",
            repo="Kaleaon/Linkpoint-Android",
            pr_number="42",
            head_sha=head_sha,
            policy_path=policy_file,
            reviews_fetcher=lambda _r, _p, _t: [
                {"state": "APPROVED", "commit_id": head_sha, "user": {"login": "alice"}},
                {"state": "APPROVED", "commit_id": head_sha, "user": {"login": "SECLEAD"}},
            ],
        )
        self.assertTrue(all_covered_passed, all_covered_msg)

        # Any authorized owner with latest state CHANGES_REQUESTED blocks merge even if another owner approved
        changes_req_passed, changes_req_msg = detector.evaluate_sensitive_gate(
            event_name="pull_request",
            sensitive=True,
            sensitive_categories="filament_rendering",
            repo="Kaleaon/Linkpoint-Android",
            pr_number="42",
            head_sha=head_sha,
            policy_path=policy_file,
            reviews_fetcher=lambda _r, _p, _t: [
                {"state": "APPROVED", "commit_id": head_sha, "user": {"login": "Bob"}},
                {"state": "CHANGES_REQUESTED", "commit_id": "older123", "user": {"login": "carol"}},
            ],
        )
        self.assertFalse(changes_req_passed)
        self.assertIn("requested changes", changes_req_msg)

        # Fallback to default_owners for diff_unavailable, policy_unavailable, or unspecified categories
        for fallback_cat in ("diff_unavailable", "policy_unavailable", "", "unknown_cat"):
            with self.subTest(category=fallback_cat):
                wrong_owner, _ = detector.evaluate_sensitive_gate(
                    event_name="pull_request",
                    sensitive=True,
                    sensitive_categories=fallback_cat,
                    repo="Kaleaon/Linkpoint-Android",
                    pr_number="42",
                    head_sha=head_sha,
                    policy_path=policy_file,
                    reviews_fetcher=lambda _r, _p, _t: [
                        {"state": "APPROVED", "commit_id": head_sha, "user": {"login": "Alice"}},
                    ],
                )
                self.assertFalse(wrong_owner)

                right_owner, _ = detector.evaluate_sensitive_gate(
                    event_name="pull_request",
                    sensitive=True,
                    sensitive_categories=fallback_cat,
                    repo="Kaleaon/Linkpoint-Android",
                    pr_number="42",
                    head_sha=head_sha,
                    policy_path=policy_file,
                    reviews_fetcher=lambda _r, _p, _t: [
                        {"state": "APPROVED", "commit_id": head_sha, "user": {"login": "defaultowner"}},
                    ],
                )
                self.assertTrue(right_owner)

    def test_pull_request_sensitive_fails_closed_on_policy_load_error(self) -> None:
        passed, msg = detector.evaluate_sensitive_gate(
            event_name="pull_request",
            sensitive=True,
            sensitive_categories="security",
            repo="Kaleaon/Linkpoint-Android",
            pr_number="42",
            head_sha="abc123",
            policy_path="/nonexistent/sensitive-paths.json",
            reviews_fetcher=lambda _r, _p, _t: [
                {"state": "APPROVED", "commit_id": "abc123", "user": {"login": "Kaleaon"}},
            ],
        )
        self.assertFalse(passed)
        self.assertIn("failed closed", msg)

    def test_pull_request_sensitive_fails_closed_on_api_error(self) -> None:
        def _boom(_r: str, _p: str, _t: str | None) -> list[dict[str, object]]:
            raise RuntimeError("network error")

        passed, msg = detector.evaluate_sensitive_gate(
            event_name="pull_request",
            sensitive=True,
            sensitive_categories="filament_rendering",
            repo="Kaleaon/Linkpoint-Android",
            pr_number="42",
            head_sha="abc123",
            reviews_fetcher=_boom,
        )
        self.assertFalse(passed)
        self.assertIn("failed closed", msg)

    def test_reusable_verify_sensitive_path_gate_fails_closed_on_non_false_output(self) -> None:
        workflow_path = Path(__file__).resolve().parents[2] / ".github/workflows/reusable-verify.yml"
        workflow_text = workflow_path.read_text(encoding="utf-8")
        self.assertIn("if: needs.preflight.outputs.sensitive == 'false'", workflow_text)
        self.assertIn(
            "if: needs.preflight.outputs.sensitive != 'false' && github.event_name == 'pull_request'",
            workflow_text,
        )
        self.assertNotIn("needs.preflight.outputs.sensitive != 'true'", workflow_text)


class _StubPrFilesServerMixin:
    def _start_pr_files_server(
        self,
        pages: dict[str, tuple[int, object, dict[str, str] | None]],
    ) -> tuple[str, list[dict[str, str | None]]]:
        recorded: list[dict[str, str | None]] = []
        lock = threading.Lock()

        class Handler(http.server.BaseHTTPRequestHandler):
            def do_GET(self) -> None:  # noqa: N802
                with lock:
                    recorded.append({
                        "path": self.path,
                        "authorization": self.headers.get("Authorization"),
                        "accept": self.headers.get("Accept"),
                    })
                status, payload, extra_headers = pages.get(self.path, (404, {"message": "not found"}, None))
                body = json.dumps(payload).encode("utf-8")
                self.send_response(status)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(body)))
                if extra_headers:
                    for key, value in extra_headers.items():
                        self.send_header(key, value)
                self.end_headers()
                self.wfile.write(body)

            def log_message(self, format: str, *args: object) -> None:  # noqa: A002
                return

        server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()

        def cleanup() -> None:
            server.shutdown()
            server.server_close()
            thread.join(timeout=2)

        self.addCleanup(cleanup)  # type: ignore[attr-defined]
        host, port = server.server_address
        return f"http://{host}:{port}", recorded


class PrFilesApiDetectionTest(_StubPrFilesServerMixin, unittest.TestCase):
    def test_fetch_pr_changed_files_from_api_paginates_and_includes_previous_filename(self) -> None:
        page1_path = "/repos/Kaleaon/Linkpoint-Android/pulls/77/files?per_page=100"
        page2_path = "/repos/Kaleaon/Linkpoint-Android/pulls/77/files?per_page=100&page=2"
        live_pages: dict[str, tuple[int, object, dict[str, str] | None]] = {}
        api_url, recorded = self._start_pr_files_server(live_pages)
        live_pages[page1_path] = (
            200,
            [{"filename": "app/src/main/kotlin/Hud.kt", "previous_filename": "core/src/main/kotlin/Old.kt"}],
            {"Link": f'<{api_url}{page2_path}>; rel="next"'},
        )
        live_pages[page2_path] = (200, [{"filename": "docs/README.md"}], None)

        files = detector.fetch_pr_changed_files_from_api(
            "Kaleaon/Linkpoint-Android",
            "77",
            token="test-token",
            api_url=api_url,
        )
        self.assertEqual(
            files,
            [
                "app/src/main/kotlin/Hud.kt",
                "core/src/main/kotlin/Old.kt",
                "docs/README.md",
            ],
        )
        self.assertEqual(len(recorded), 2)
        self.assertEqual(recorded[0]["authorization"], "Bearer test-token")

    def test_fetch_pr_changed_files_from_api_returns_none_on_error_or_missing_args(self) -> None:
        self.assertIsNone(detector.fetch_pr_changed_files_from_api("", "42"))
        self.assertIsNone(detector.fetch_pr_changed_files_from_api("Kaleaon/Linkpoint-Android", ""))

        api_url, _ = self._start_pr_files_server({
            "/repos/Kaleaon/Linkpoint-Android/pulls/99/files?per_page=100": (
                500,
                {"message": "Internal Server Error"},
                None,
            )
        })
        self.assertIsNone(
            detector.fetch_pr_changed_files_from_api("Kaleaon/Linkpoint-Android", "99", api_url=api_url)
        )

    def test_fetch_pr_changed_files_from_api_returns_none_on_pagination_cap(self) -> None:
        live_pages: dict[str, tuple[int, object, dict[str, str] | None]] = {}
        api_url, _ = self._start_pr_files_server(live_pages)
        p1 = "/repos/Kaleaon/Linkpoint-Android/pulls/88/files?per_page=100"
        p2 = "/repos/Kaleaon/Linkpoint-Android/pulls/88/files?per_page=100&page=2"
        live_pages[p1] = (200, [{"filename": "app/A.kt"}], {"Link": f'<{api_url}{p2}>; rel="next"'})
        live_pages[p2] = (200, [{"filename": "app/B.kt"}], None)

        # Cap at max_pages=1 while rel="next" still exists
        self.assertIsNone(
            detector.fetch_pr_changed_files_from_api(
                "Kaleaon/Linkpoint-Android",
                "88",
                api_url=api_url,
                max_pages=1,
            )
        )
        # Cap at max_files=2 when 2 files returned
        self.assertIsNone(
            detector.fetch_pr_changed_files_from_api(
                "Kaleaon/Linkpoint-Android",
                "88",
                api_url=api_url,
                max_files=2,
            )
        )

    def test_detect_flags_uses_api_when_enabled_and_falls_back_to_git_diff(self) -> None:
        empty_dir = Path(self.enterContext(tempfile.TemporaryDirectory()))
        flags, reason = detector.detect_flags(
            "pull_request",
            repo_root=str(empty_dir),
            use_github_api=True,
            repo="Kaleaon/Linkpoint-Android",
            pr_number="12",
            files_fetcher=lambda _r, _p, _t: ["app/src/main/kotlin/app/linkpoint/viewer/ui/Hud.kt"],
        )
        self.assertTrue(flags["app"])
        self.assertFalse(flags["opensim"])
        self.assertIn("GitHub API", reason)

        # When API returns None and repo_root is not a merge commit, falls back and fails open.
        fallback_flags, fallback_reason = detector.detect_flags(
            "pull_request",
            repo_root=str(empty_dir),
            use_github_api=True,
            repo="Kaleaon/Linkpoint-Android",
            pr_number="12",
            files_fetcher=lambda _r, _p, _t: None,
        )
        self.assertEqual(fallback_flags, detector.ALL_TRUE_FLAGS)
        self.assertIn("Could not determine PR merge-commit diff", fallback_reason)

    def _create_single_commit_repo(self) -> Path:
        repo = Path(self.enterContext(tempfile.TemporaryDirectory()))
        subprocess.check_call(
            ["git", "init", "-b", "main"],
            cwd=repo,
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
        )
        subprocess.check_call(["git", "config", "user.email", "ci@example.com"], cwd=repo)
        subprocess.check_call(["git", "config", "user.name", "CI"], cwd=repo)
        (repo / "README.md").write_text("shallow\n", encoding="utf-8")
        subprocess.check_call(["git", "add", "."], cwd=repo)
        subprocess.check_call(
            ["git", "commit", "-m", "single commit"],
            cwd=repo,
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
        )
        return repo

    def test_main_use_pr_files_api_shares_files_with_sensitive_classification_on_shallow_checkout(self) -> None:
        cases = (
            (
                "201",
                "app/src/main/kotlin/app/linkpoint/viewer/ui/LoginScreen.kt",
                {"app_build": "true", "app_instrumentation": "true"},
                "false",
                "",
                "true",
            ),
            (
                "202",
                "app/src/debug/res/xml/network_security_config.xml",
                {"app_build": "true", "app_instrumentation": "true"},
                "true",
                "security",
                "false",
            ),
        )
        for pr_number, filename, expected_flags, expected_sensitive, expected_categories, expected_automerge in cases:
            with self.subTest(pr_number=pr_number, filename=filename):
                repo = self._create_single_commit_repo()
                out_file = repo / "github_output.txt"
                api_url, recorded = self._start_pr_files_server({
                    f"/repos/Kaleaon/Linkpoint-Android/pulls/{pr_number}/files?per_page=100": (
                        200,
                        [{"filename": filename}],
                        None,
                    )
                })

                rc = detector.main([
                    "--event",
                    "pull_request",
                    "--repo-root",
                    str(repo),
                    "--use-pr-files-api",
                    "--repo",
                    "Kaleaon/Linkpoint-Android",
                    "--pr-number",
                    pr_number,
                    "--api-url",
                    api_url,
                    "--github-output",
                    str(out_file),
                ])
                self.assertEqual(rc, 0)
                self.assertEqual(len(recorded), 1, f"Expected a single PR files API request, got {recorded}")
                outputs = dict(line.split("=", 1) for line in out_file.read_text(encoding="utf-8").splitlines())
                for key, value in expected_flags.items():
                    self.assertEqual(outputs[key], value, outputs)
                self.assertEqual(outputs["sensitive"], expected_sensitive, outputs)
                self.assertEqual(outputs["sensitive_categories"], expected_categories, outputs)
                self.assertEqual(outputs["automerge_eligible"], expected_automerge, outputs)

    def test_main_use_pr_files_api_fails_open_for_flags_and_closed_for_sensitive_when_api_and_git_unavailable(
        self,
    ) -> None:
        repo = self._create_single_commit_repo()
        out_file = repo / "github_output.txt"
        api_url, recorded = self._start_pr_files_server({
            "/repos/Kaleaon/Linkpoint-Android/pulls/203/files?per_page=100": (
                500,
                {"message": "Internal Server Error"},
                None,
            )
        })

        rc = detector.main([
            "--event",
            "pull_request",
            "--repo-root",
            str(repo),
            "--use-pr-files-api",
            "--repo",
            "Kaleaon/Linkpoint-Android",
            "--pr-number",
            "203",
            "--api-url",
            api_url,
            "--github-output",
            str(out_file),
        ])
        self.assertEqual(rc, 0)
        self.assertEqual(len(recorded), 1, f"Expected a single PR files API request, got {recorded}")
        outputs = dict(line.split("=", 1) for line in out_file.read_text(encoding="utf-8").splitlines())
        for key in detector.ALL_TRUE_FLAGS:
            self.assertEqual(outputs[key], "true", outputs)
        self.assertEqual(outputs["sensitive"], "true", outputs)
        self.assertEqual(outputs["sensitive_categories"], "diff_unavailable", outputs)
        self.assertEqual(outputs["automerge_eligible"], "false", outputs)


class WorkflowOptimizationContractsTest(_StubPrFilesServerMixin, unittest.TestCase):
    REPO_ROOT = Path(__file__).resolve().parents[2]

    def _extract_opensim_preflight_script(self) -> str:
        wf_text = (self.REPO_ROOT / ".github/workflows/opensim-live.yml").read_text(encoding="utf-8")
        match = re.search(r"python3 - <<'PY'\n(.*?)\n\s+PY", wf_text, re.DOTALL)
        self.assertIsNotNone(match, "Expected inline python3 preflight script in opensim-live.yml")
        return textwrap.dedent(match.group(1))

    def _run_preflight_script(self, env_overrides: dict[str, str]) -> dict[str, str]:
        script = self._extract_opensim_preflight_script()
        tmpdir = Path(self.enterContext(tempfile.TemporaryDirectory()))
        out_file = tmpdir / "github_output.txt"
        env = {
            "PATH": os.environ.get("PATH", ""),
            "GITHUB_OUTPUT": str(out_file),
            **env_overrides,
        }
        proc = subprocess.run(
            [sys.executable, "-c", script],
            env=env,
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(proc.returncode, 0, msg=f"stdout:\n{proc.stdout}\nstderr:\n{proc.stderr}")
        return dict(line.split("=", 1) for line in out_file.read_text(encoding="utf-8").splitlines())

    def test_opensim_live_workflow_consolidated_single_job_and_draft_guard(self) -> None:
        wf_text = (self.REPO_ROOT / ".github/workflows/opensim-live.yml").read_text(encoding="utf-8")
        self.assertIn("types: [opened, synchronize, reopened, ready_for_review, closed]", wf_text)
        self.assertIn(
            "if: github.event_name != 'pull_request' || (!github.event.pull_request.draft && github.event.action != 'closed')",
            wf_text,
        )
        self.assertIn("name: OpenSim Live Gate", wf_text)
        self.assertNotIn("\n  changes:\n", wf_text)
        self.assertNotIn("\n  opensim-live:\n", wf_text)
        self.assertNotIn("\n    paths:\n", wf_text)
        self.assertIn("pull-requests: read", wf_text)

        # Keep inline DOC_ONLY_RE and OPENSIM_RE in sync with detect_ci_changes.py
        script = self._extract_opensim_preflight_script()
        ns: dict[str, object] = {}
        # Compile just the regex declarations by executing up to MAX_PAGES
        header_code = script.split("MAX_PAGES", 1)[0]
        exec(header_code, ns)  # noqa: S102
        self.assertEqual(ns["DOC_ONLY_RE"].pattern, detector.DOC_ONLY_RE.pattern)  # type: ignore[union-attr]
        self.assertEqual(ns["OPENSIM_RE"].pattern, detector.OPENSIM_RE.pattern)  # type: ignore[union-attr]

    def test_opensim_preflight_inline_script_handles_api_skip_run_fallback_and_events(self) -> None:
        live_pages: dict[str, tuple[int, object, dict[str, str] | None]] = {}
        api_url, _ = self._start_pr_files_server(live_pages)

        # App-only PR -> skip checkout and simulator
        live_pages["/repos/Kaleaon/Linkpoint-Android/pulls/101/files?per_page=100"] = (
            200,
            [{"filename": "app/src/main/kotlin/app/linkpoint/viewer/ui/Hud.kt"}],
            None,
        )
        out = self._run_preflight_script({
            "EVENT_NAME": "pull_request",
            "GITHUB_API_URL": api_url,
            "GITHUB_REPOSITORY": "Kaleaon/Linkpoint-Android",
            "PR_NUMBER": "101",
            "GITHUB_TOKEN": "tok",
        })
        self.assertEqual(out, {"run_opensim": "false", "needs_fallback_detect": "false", "big_oar": "false"})

        # Core PR -> run checkout and simulator
        live_pages["/repos/Kaleaon/Linkpoint-Android/pulls/102/files?per_page=100"] = (
            200,
            [{"filename": "core/src/main/kotlin/app/linkpoint/core/ViewerSession.kt"}],
            None,
        )
        out = self._run_preflight_script({
            "EVENT_NAME": "pull_request",
            "GITHUB_API_URL": api_url,
            "GITHUB_REPOSITORY": "Kaleaon/Linkpoint-Android",
            "PR_NUMBER": "102",
            "GITHUB_TOKEN": "tok",
        })
        self.assertEqual(out, {"run_opensim": "true", "needs_fallback_detect": "false", "big_oar": "false"})

        # API error -> fallback to shallow checkout + detect_ci_changes.py
        live_pages["/repos/Kaleaon/Linkpoint-Android/pulls/103/files?per_page=100"] = (
            503,
            {"message": "unavailable"},
            None,
        )
        out = self._run_preflight_script({
            "EVENT_NAME": "pull_request",
            "GITHUB_API_URL": api_url,
            "GITHUB_REPOSITORY": "Kaleaon/Linkpoint-Android",
            "PR_NUMBER": "103",
            "GITHUB_TOKEN": "tok",
        })
        self.assertEqual(out, {"run_opensim": "unknown", "needs_fallback_detect": "true", "big_oar": "false"})

        # merge_group -> shallow checkout + detect_ci_changes.py
        out = self._run_preflight_script({"EVENT_NAME": "merge_group"})
        self.assertEqual(out, {"run_opensim": "unknown", "needs_fallback_detect": "true", "big_oar": "false"})

        # schedule -> run with big_oar=true
        out = self._run_preflight_script({"EVENT_NAME": "schedule"})
        self.assertEqual(out, {"run_opensim": "true", "needs_fallback_detect": "false", "big_oar": "true"})

        # workflow_dispatch with big_oar=true and false
        out_big = self._run_preflight_script({"EVENT_NAME": "workflow_dispatch", "INPUT_BIG_OAR": "true"})
        self.assertEqual(out_big, {"run_opensim": "true", "needs_fallback_detect": "false", "big_oar": "true"})
        out_small = self._run_preflight_script({"EVENT_NAME": "workflow_dispatch", "INPUT_BIG_OAR": "false"})
        self.assertEqual(out_small, {"run_opensim": "true", "needs_fallback_detect": "false", "big_oar": "false"})

    def test_ci_and_pr_audit_workflow_contracts(self) -> None:
        ci_text = (self.REPO_ROOT / ".github/workflows/ci.yml").read_text(encoding="utf-8")
        self.assertIn("types: [opened, synchronize, reopened, ready_for_review, closed]", ci_text)
        self.assertIn(
            "if: github.event_name != 'pull_request' || (!github.event.pull_request.draft && github.event.action != 'closed')",
            ci_text,
        )
        self.assertNotIn("\n    paths:\n", ci_text)

        audit_text = (self.REPO_ROOT / ".github/workflows/pr-audit.yml").read_text(encoding="utf-8")
        self.assertIn("cron: '*/15 * * * *'", audit_text)
        self.assertNotIn("cron: '0 * * * *'", audit_text)
        self.assertIn("cancel-in-progress: false", audit_text)
        self.assertIn("workflow_dispatch:", audit_text)

    def test_reusable_verify_guards_gradle_and_junit_steps_against_cancelled_runs(self) -> None:
        wf_path = self.REPO_ROOT / ".github/workflows/reusable-verify.yml"
        ruby_extract = subprocess.run(
            [
                "ruby",
                "-ryaml",
                "-rjson",
                "-e",
                (
                    'wf = YAML.safe_load(File.read(ARGV[0], encoding: "UTF-8"), '
                    "permitted_classes: [Symbol], aliases: true); "
                    "puts JSON.generate(wf)"
                ),
                str(wf_path),
            ],
            capture_output=True,
            text=True,
            check=True,
        )
        workflow = json.loads(ruby_extract.stdout)
        jobs = workflow.get("jobs", {})
        self.assertIsInstance(jobs, dict)

        gradle_steps: list[tuple[str, str, str]] = []
        junit_steps: list[tuple[str, str, str]] = []
        release_lint_step: dict[str, object] | None = None

        for job_id, job in jobs.items():
            for step in job.get("steps", []):
                step_name = str(step.get("name") or "")
                step_run = str(step.get("run") or "")
                step_if = str(step.get("if") or "")
                if "./gradlew" in step_run:
                    gradle_steps.append((job_id, step_name, step_if))
                    self.assertNotIn(
                        "always()",
                        step_if,
                        f"Gradle step {job_id!r} / {step_name!r} must not use always() in its if condition",
                    )
                if "report_junit.py" in step_run:
                    junit_steps.append((job_id, step_name, step_if))
                if job_id == "app-test-and-lint" and step_name == "Run Android Release Lint":
                    release_lint_step = step

        self.assertGreater(len(gradle_steps), 0, "Expected at least one ./gradlew step in reusable-verify.yml")
        self.assertIsNotNone(release_lint_step, "Expected 'Run Android Release Lint' step in app-test-and-lint")
        assert release_lint_step is not None
        self.assertIn(":app:lintRelease", str(release_lint_step.get("run") or ""))
        release_lint_if = str(release_lint_step.get("if") or "")
        self.assertIn("!cancelled()", release_lint_if)
        self.assertNotIn("always()", release_lint_if)
        self.assertIn("steps.app-tests.outcome != 'skipped'", release_lint_if)

        self.assertEqual(len(junit_steps), 3, f"Expected 3 JUnit report steps in reusable-verify.yml, got {junit_steps}")
        for job_id, step_name, step_if in junit_steps:
            self.assertIn(
                "!cancelled()",
                step_if,
                f"JUnit report step {job_id!r} / {step_name!r} must guard on !cancelled()",
            )
            self.assertNotIn(
                "always()",
                step_if,
                f"JUnit report step {job_id!r} / {step_name!r} must not use always()",
            )

        verify_gate_if = str(jobs.get("verify-gate", {}).get("if") or "")
        self.assertIn(
            "!cancelled()",
            verify_gate_if,
            "verify-gate job must guard on !cancelled() for required status reporting",
        )
        self.assertNotIn(
            "always()",
            verify_gate_if,
            "verify-gate job must not use always()",
        )


class AndroidTestInstrumentationParityTest(unittest.TestCase):
    REPO_ROOT = Path(__file__).resolve().parents[2]
    MAIN_KOTLIN_ROOT = REPO_ROOT / "app/src/main/kotlin"
    ANDROID_TEST_ROOT = REPO_ROOT / "app/src/androidTest"

    _KOTLIN_NON_CODE_RE = re.compile(
        r'"""[\s\S]*?"""'
        r'|"(?:\\.|[^"\\])*"'
        r"|'(?:\\.|[^'\\])*'"
        r"|/\*[\s\S]*?\*/"
        r"|//[^\n]*"
    )
    _PACKAGE_RE = re.compile(r"^\s*package\s+([\w.]+)", re.M)
    _IMPORT_ALL_RE = re.compile(
        r"^\s*import\s+([\w.]+)\.(\*|[A-Za-z_]\w*)(?:\s+as\s+([A-Za-z_]\w*))?\s*$",
        re.M,
    )
    _TOP_LEVEL_TYPE_RE = re.compile(
        r"^(?:@\w+(?:\([^)]*\))?\s+)*"
        r"(?:(?:public|internal|private|sealed|data|value|inline|abstract|open|final|enum|annotation|expect|actual|fun)\s+)*"
        r"(?:class|interface|object|typealias)\s+([A-Z][A-Za-z0-9_]*)",
        re.M,
    )
    _TOP_LEVEL_MEMBER_RE = re.compile(
        r"^(?:@\w+(?:\([^)]*\))?\s+)*"
        r"(?:(?:public|internal|private|inline|suspend|const|override|expect|actual)\s+)*"
        r"(?:fun|val|var)\s+(?:<[^>]+>\s+)?(?:[A-Za-z0-9_<>.,? ]+\.)?([A-Za-z_][A-Za-z0-9_]*)",
        re.M,
    )

    @classmethod
    def _index_main_kotlin_symbols(
        cls,
    ) -> tuple[dict[tuple[str, str], set[str]], dict[tuple[str, str], set[str]], dict[str, set[str]]]:
        type_symbols: dict[tuple[str, str], set[str]] = {}
        all_symbols: dict[tuple[str, str], set[str]] = {}
        pkg_files: dict[str, set[str]] = {}

        for kt_file in sorted(cls.MAIN_KOTLIN_ROOT.rglob("*.kt")):
            text = kt_file.read_text(encoding="utf-8")
            pkg_match = cls._PACKAGE_RE.search(text)
            if not pkg_match:
                continue
            pkg = pkg_match.group(1)
            rel_path = kt_file.relative_to(cls.REPO_ROOT).as_posix()
            pkg_files.setdefault(pkg, set()).add(rel_path)

            for match in cls._TOP_LEVEL_TYPE_RE.finditer(text):
                name = match.group(1)
                type_symbols.setdefault((pkg, name), set()).add(rel_path)
                all_symbols.setdefault((pkg, name), set()).add(rel_path)
            for match in cls._TOP_LEVEL_MEMBER_RE.finditer(text):
                name = match.group(1)
                all_symbols.setdefault((pkg, name), set()).add(rel_path)

        return type_symbols, all_symbols, pkg_files

    @classmethod
    def _collect_android_test_production_files(cls) -> tuple[dict[str, set[str]], list[str]]:
        type_symbols, all_symbols, pkg_files = cls._index_main_kotlin_symbols()
        referenced_by: dict[str, set[str]] = {}
        unresolved_imports: list[str] = []

        for test_file in sorted(cls.ANDROID_TEST_ROOT.rglob("*.kt")):
            test_rel = test_file.relative_to(cls.REPO_ROOT).as_posix()
            code = cls._KOTLIN_NON_CODE_RE.sub(" ", test_file.read_text(encoding="utf-8"))
            pkg_match = cls._PACKAGE_RE.search(code)
            test_pkg = pkg_match.group(1) if pkg_match else ""

            explicitly_imported_names: set[str] = set()
            for imp_match in cls._IMPORT_ALL_RE.finditer(code):
                prefix, tail, alias = imp_match.group(1), imp_match.group(2), imp_match.group(3)
                if tail != "*":
                    explicitly_imported_names.add(alias or tail)
                if prefix != "app.linkpoint.viewer" and not prefix.startswith("app.linkpoint.viewer."):
                    continue
                if tail == "*":
                    matched_files = pkg_files.get(prefix, set())
                else:
                    matched_files = all_symbols.get((prefix, tail), set())
                    if not matched_files:
                        cur = prefix
                        while "." in cur and not matched_files:
                            cur_pkg, outer = cur.rsplit(".", 1)
                            matched_files = all_symbols.get((cur_pkg, outer), set())
                            cur = cur_pkg
                if not matched_files:
                    unresolved_imports.append(f"{test_rel}: import {prefix}.{tail}")
                for prod_rel in matched_files:
                    referenced_by.setdefault(prod_rel, set()).add(test_rel)

            if test_pkg == "app.linkpoint.viewer" or test_pkg.startswith("app.linkpoint.viewer."):
                same_pkg_types = sorted(
                    name
                    for (pkg, name) in type_symbols
                    if pkg == test_pkg and name not in explicitly_imported_names
                )
                for type_name in same_pkg_types:
                    if re.search(rf"\b{re.escape(type_name)}\b", code):
                        for prod_rel in type_symbols[(test_pkg, type_name)]:
                            referenced_by.setdefault(prod_rel, set()).add(test_rel)

        return referenced_by, unresolved_imports

    def _find_uncovered_android_test_files(self) -> list[str]:
        referenced_by, unresolved_imports = self._collect_android_test_production_files()
        self.assertEqual(
            unresolved_imports,
            [],
            f"Unresolved app.linkpoint.viewer.* imports in app/src/androidTest/: {unresolved_imports}",
        )
        self.assertTrue(
            referenced_by,
            "Expected app/src/androidTest/ to reference at least one production Kotlin file",
        )
        uncovered: list[str] = []
        for prod_rel in sorted(referenced_by):
            flags = detector.classify_changed_files([prod_rel])
            if not flags["app_instrumentation"]:
                tests = ", ".join(sorted(referenced_by[prod_rel]))
                uncovered.append(f"{prod_rel} (referenced by {tests})")
        return uncovered

    def test_all_android_test_referenced_production_files_trigger_app_instrumentation(self) -> None:
        uncovered = self._find_uncovered_android_test_files()
        self.assertEqual(
            uncovered,
            [],
            "Production files referenced by app/src/androidTest/ must trigger app_instrumentation=True "
            f"(update APP_INSTRUMENTATION_RE in tools/ci/detect_ci_changes.py): {uncovered}",
        )

    def test_parity_check_fails_when_allowlist_rule_omits_referenced_production_file(self) -> None:
        narrowed_pattern = detector.APP_INSTRUMENTATION_RE.pattern.replace("|NativeJ2kDecoder", "")
        self.assertNotEqual(
            narrowed_pattern,
            detector.APP_INSTRUMENTATION_RE.pattern,
            "Expected APP_INSTRUMENTATION_RE to include NativeJ2kDecoder",
        )
        with mock.patch.object(detector, "APP_INSTRUMENTATION_RE", re.compile(narrowed_pattern)):
            uncovered = self._find_uncovered_android_test_files()
        self.assertTrue(
            any("app/src/main/kotlin/app/linkpoint/viewer/world/NativeJ2kDecoder.kt" in item for item in uncovered),
            f"Expected NativeJ2kDecoder.kt to be reported as uncovered, got: {uncovered}",
        )


if __name__ == "__main__":
    unittest.main()
