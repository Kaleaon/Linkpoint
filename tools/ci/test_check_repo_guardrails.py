#!/usr/bin/env python3
"""Unit tests for tools/ci/check_repo_guardrails.sh."""

from __future__ import annotations

from collections.abc import Iterable
from concurrent.futures import ThreadPoolExecutor
import json
import os
import re
import shutil
import stat
import subprocess
import tempfile
import threading
import unittest
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[2]

FIXTURE_DIRS = (
    ".githooks",
    ".github",
    "gradle/wrapper",
    "tools/ci",
)

SNAPSHOT_DIRS = (
    *FIXTURE_DIRS,
    "app/src/main/kotlin",
    "app/src/main/res",
    "app/src/test/kotlin",
    "wear/src/main/res",
)

FIXTURE_FILES = (
    ".coderabbit.yaml",
    ".gitattributes",
    ".revyl/config.yaml",
    "AGENTS.md",
    "README.md",
    "app/build.gradle.kts",
    "app/src/main/AndroidManifest.xml",
    "docs/AUTO-PUBLISH.md",
    "docs/android-kotlin-README.md",
    "gradle.properties",
    "gradle/libs.versions.toml",
    "gradle/verification-metadata.xml",
    "gradlew",
    "tools/compile_materials.sh",
    "tools/opensim/install_libgdiplus.sh",
    "wear/build.gradle.kts",
    "wear/src/main/AndroidManifest.xml",
)

STUB_STRINGS_XML = (
    '<?xml version="1.0" encoding="utf-8"?>\n'
    "<resources>\n"
    '    <string name="app_name">Linkpoint</string>\n'
    '    <string name="stub_greeting">Hello</string>\n'
    "</resources>\n"
)

STUB_ALLOWLIST_HEADER = (
    "# Allowlist of legacy Android unit tests that read production .kt source files\n"
    "# Format: <repo-relative-path> <max_scraping_checks>\n"
)


def _set_tree_writable(root: Path, *, writable: bool) -> None:
    if writable:
        for dirpath, dirnames, filenames in os.walk(root, topdown=True):
            os.chmod(dirpath, os.stat(dirpath).st_mode | stat.S_IWUSR)
            for name in filenames:
                path = os.path.join(dirpath, name)
                if not os.path.islink(path):
                    os.chmod(path, os.stat(path).st_mode | stat.S_IWUSR)
    else:
        for dirpath, dirnames, filenames in os.walk(root, topdown=False):
            for name in filenames:
                path = os.path.join(dirpath, name)
                if not os.path.islink(path):
                    os.chmod(path, os.stat(path).st_mode & ~0o222)
            os.chmod(dirpath, os.stat(dirpath).st_mode & ~0o222)


class CheckRepoGuardrailsTest(unittest.TestCase):
    _snapshot_tmpdir: tempfile.TemporaryDirectory[str]
    _snapshot_root: Path

    @classmethod
    def setUpClass(cls) -> None:
        super().setUpClass()
        cls._snapshot_tmpdir = tempfile.TemporaryDirectory()
        try:
            root = Path(cls._snapshot_tmpdir.name)
            for rel_dir in FIXTURE_DIRS:
                shutil.copytree(
                    REPO_ROOT / rel_dir,
                    root / rel_dir,
                    ignore=shutil.ignore_patterns("__pycache__", "*.pyc"),
                )
            for rel_file in FIXTURE_FILES:
                dest = root / rel_file
                dest.parent.mkdir(parents=True, exist_ok=True)
                shutil.copy2(REPO_ROOT / rel_file, dest)

            # Stub large XML resource and Kotlin test trees to keep isolated tests fast.
            stub_strings = root / "app/src/main/res/values/strings.xml"
            stub_strings.parent.mkdir(parents=True, exist_ok=True)
            stub_strings.write_text(STUB_STRINGS_XML, encoding="utf-8")

            wear_stub_strings = root / "wear/src/main/res/values/strings.xml"
            wear_stub_strings.parent.mkdir(parents=True, exist_ok=True)
            wear_stub_strings.write_text(STUB_STRINGS_XML, encoding="utf-8")

            (root / "app/src/test/kotlin/app/linkpoint/viewer/ui").mkdir(
                parents=True, exist_ok=True
            )
            (root / "app/src/main/kotlin/app/linkpoint/viewer/ui").mkdir(
                parents=True, exist_ok=True
            )

            allowlist_path = root / "tools/ci/source_scraping_test_allowlist.txt"
            allowlist_path.write_text(STUB_ALLOWLIST_HEADER, encoding="utf-8")

            composable_allowlist_path = root / "tools/ci/composable_size_allowlist.txt"
            composable_allowlist_path.write_text(
                "# Stub composable size allowlist for fixture tests.\n",
                encoding="utf-8",
            )

            _set_tree_writable(root, writable=False)
            cls._snapshot_root = root
        except Exception:
            if Path(cls._snapshot_tmpdir.name).exists():
                _set_tree_writable(Path(cls._snapshot_tmpdir.name), writable=True)
            cls._snapshot_tmpdir.cleanup()
            raise

    @classmethod
    def tearDownClass(cls) -> None:
        try:
            if hasattr(cls, "_snapshot_root") and cls._snapshot_root.exists():
                _set_tree_writable(cls._snapshot_root, writable=True)
            if hasattr(cls, "_snapshot_tmpdir"):
                cls._snapshot_tmpdir.cleanup()
        finally:
            super().tearDownClass()

    def _create_repo_fixture(self, writable_dirs: Iterable[str] = ()) -> Path:
        writable = set(writable_dirs)
        unknown = writable - set(SNAPSHOT_DIRS)
        if unknown:
            raise ValueError(f"Unknown writable_dirs entries: {sorted(unknown)}")

        tmpdir = Path(self.enterContext(tempfile.TemporaryDirectory()))
        for rel_dir in SNAPSHOT_DIRS:
            src = self._snapshot_root / rel_dir
            dest = tmpdir / rel_dir
            if rel_dir in writable:
                shutil.copytree(src, dest)
                _set_tree_writable(dest, writable=True)
            elif rel_dir == "tools/ci" and (
                "app/src/main/res" in writable or "wear/src/main/res" in writable
            ):
                # sort_string_catalogs.py resolves REPO_ROOT via Path(__file__).resolve();
                # materialize it in the fixture when app or wear res directories are writable.
                dest.mkdir(parents=True, exist_ok=True)
                for entry in src.iterdir():
                    target = dest / entry.name
                    if entry.name == "sort_string_catalogs.py":
                        shutil.copy2(entry, target)
                        os.chmod(target, target.stat().st_mode | stat.S_IWUSR)
                    else:
                        target.symlink_to(entry, target_is_directory=entry.is_dir())
            else:
                dest.parent.mkdir(parents=True, exist_ok=True)
                dest.symlink_to(src, target_is_directory=True)
        for rel_file in FIXTURE_FILES:
            dest = tmpdir / rel_file
            dest.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(self._snapshot_root / rel_file, dest)
            os.chmod(dest, dest.stat().st_mode | stat.S_IWUSR)
        return tmpdir

    def _run_guardrails(self, root: Path, *args: str) -> subprocess.CompletedProcess[str]:
        return subprocess.run(
            [str(root / "tools/ci/check_repo_guardrails.sh"), *args],
            cwd=root,
            capture_output=True,
            text=True,
            check=False,
        )

    def test_passes_with_current_reusable_verify_workflow(self) -> None:
        # Full-repository end-to-end smoke test covering all XML catalogs,
        # Kotlin tests, and real allowlist entries.
        result = self._run_guardrails(REPO_ROOT)
        self.assertEqual(
            result.returncode,
            0,
            msg=f"Expected exit code 0.\nstdout:\n{result.stdout}\nstderr:\n{result.stderr}",
        )

    def test_fails_when_string_catalog_is_out_of_order(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=("app/src/main/res",))
        catalog = fixture / "app/src/main/res/values/strings.xml"
        original = catalog.read_text(encoding="utf-8")
        unsorted = original.replace(
            "</resources>",
            '    <string name="aaa_out_of_order_probe">Out of order</string>\n</resources>',
            1,
        )
        self.assertNotEqual(original, unsorted)
        catalog.write_text(unsorted, encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("not alphabetically sorted", result.stderr)
        self.assertIn("python3 tools/ci/sort_string_catalogs.py --fix", result.stderr)

    def test_fails_when_benchmark_baseline_is_malformed(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=("tools/ci",))
        baseline = fixture / "tools/ci/benchmark_baseline.json"
        data = json.loads(baseline.read_text(encoding="utf-8"))
        data["defaults"]["softThresholdPct"] = 200.0
        data["defaults"]["hardThresholdPct"] = 100.0
        baseline.write_text(json.dumps(data, indent=2) + "\n", encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("Baseline validation failed", result.stderr)
        self.assertIn("softThresholdPct", result.stderr)

    def test_fails_when_wear_string_catalog_is_out_of_order(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=("wear/src/main/res",))
        catalog = fixture / "wear/src/main/res/values/strings.xml"
        original = catalog.read_text(encoding="utf-8")
        unsorted = original.replace(
            "</resources>",
            '    <string name="aaa_out_of_order_probe">Out of order</string>\n</resources>',
            1,
        )
        self.assertNotEqual(original, unsorted)
        catalog.write_text(unsorted, encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("not alphabetically sorted", result.stderr)
        self.assertIn("wear/src/main/res/values/strings.xml", result.stderr)
        self.assertIn("python3 tools/ci/sort_string_catalogs.py --fix", result.stderr)

    def test_fails_when_gitattributes_omits_android_strings_merge_driver(self) -> None:
        fixture = self._create_repo_fixture()
        gitattributes = fixture / ".gitattributes"
        original = gitattributes.read_text(encoding="utf-8")
        updated = "\n".join(
            line for line in original.splitlines() if "merge=android-strings" not in line
        ) + "\n"
        self.assertNotEqual(original, updated)
        gitattributes.write_text(updated, encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("merge=android-strings", result.stderr)

    def test_fails_when_gitattributes_omits_wear_android_strings_merge_driver(self) -> None:
        fixture = self._create_repo_fixture()
        gitattributes = fixture / ".gitattributes"
        original = gitattributes.read_text(encoding="utf-8")
        updated = "\n".join(
            line
            for line in original.splitlines()
            if "wear/src/main/res/values*/strings*.xml" not in line
        ) + "\n"
        self.assertNotEqual(original, updated)
        gitattributes.write_text(updated, encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("wear/src/main/res/values*/strings*.xml", result.stderr)
        self.assertIn("merge=android-strings", result.stderr)

    def test_skips_wear_string_guardrails_when_wear_module_is_absent(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=("app/src/main/res", "wear/src/main/res"))
        (fixture / "wear/build.gradle.kts").unlink()
        (fixture / "wear/src/main/AndroidManifest.xml").unlink()
        shutil.rmtree(fixture / "wear/src/main/res")

        gitattributes = fixture / ".gitattributes"
        original = gitattributes.read_text(encoding="utf-8")
        updated = "\n".join(
            line
            for line in original.splitlines()
            if "wear/src/main/res/values*/strings*.xml" not in line
        ) + "\n"
        self.assertNotEqual(original, updated)
        gitattributes.write_text(updated, encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertEqual(
            result.returncode,
            0,
            msg=f"Expected exit code 0 without wear module.\nstdout:\n{result.stdout}\nstderr:\n{result.stderr}",
        )

    def test_fails_when_gitattributes_omits_verification_metadata_merge_driver(self) -> None:
        fixture = self._create_repo_fixture()
        gitattributes = fixture / ".gitattributes"
        original = gitattributes.read_text(encoding="utf-8")
        updated = "\n".join(
            line for line in original.splitlines() if "merge=gradle-verification-metadata" not in line
        ) + "\n"
        self.assertNotEqual(original, updated)
        gitattributes.write_text(updated, encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("merge=gradle-verification-metadata", result.stderr)

    def test_fails_when_merge_strings_xml_is_not_executable(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=("tools/ci",))
        driver = fixture / "tools/ci/merge_strings_xml.py"
        driver.chmod(driver.stat().st_mode & ~0o111)

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("tools/ci/merge_strings_xml.py", result.stderr)
        self.assertIn("not executable on disk", result.stderr)

    def test_fails_when_merge_verification_metadata_xml_is_not_executable(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=("tools/ci",))
        driver = fixture / "tools/ci/merge_verification_metadata_xml.py"
        driver.chmod(driver.stat().st_mode & ~0o111)

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("tools/ci/merge_verification_metadata_xml.py", result.stderr)
        self.assertIn("not executable on disk", result.stderr)

    def test_fails_when_preflight_guardrail_step_is_gated_by_if(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=(".github",))
        workflow_path = fixture / ".github/workflows/reusable-verify.yml"
        content = workflow_path.read_text(encoding="utf-8")
        target = (
            "      - name: Verify repository guardrails\n"
            "        run: |"
        )
        replacement = (
            "      - name: Verify repository guardrails\n"
            "        if: steps.changes.outputs.code == 'true'\n"
            "        run: |"
        )
        self.assertIn(target, content)
        workflow_path.write_text(content.replace(target, replacement, 1), encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("job preflight", result.stderr)
        self.assertIn('must not set an "if" condition', result.stderr)

    def test_fails_when_preflight_omits_guardrail_step(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=(".github",))
        workflow_path = fixture / ".github/workflows/reusable-verify.yml"
        content = workflow_path.read_text(encoding="utf-8")
        guardrail_step = (
            "      - name: Verify repository guardrails\n"
            "        run: |\n"
            "          test -x tools/ci/check_repo_guardrails.sh\n"
            "          ./tools/ci/check_repo_guardrails.sh\n"
        )
        self.assertIn(guardrail_step, content)
        workflow_path.write_text(content.replace(guardrail_step, "", 1), encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("job preflight", result.stderr)
        self.assertIn("must include an unconditional step running tools/ci/check_repo_guardrails.sh", result.stderr)

    def test_fails_when_downstream_job_omits_preflight_need(self) -> None:
        downstream_jobs = (
            ("ci-helper-tests", "    name: CI & OpenSim Helper Unit Tests\n", "    needs: [preflight]\n"),
            ("core-and-mockgrid", "    name: Core & MockGrid JVM Tests\n", "    needs: [preflight]\n"),
            ("app-test-and-lint", "    name: Android App Unit Tests & Lint\n", "    needs: [preflight]\n"),
            ("app-lint-debug", "    name: Android App Debug Lint\n", "    needs: [preflight]\n"),
            ("app-lint-release", "    name: Android App Release Lint\n", "    needs: [preflight]\n"),
            ("app-build", "    name: Android App Debug & Release APKs\n", "    needs: [preflight]\n"),
            ("app-instrumentation", "    name: Android App Instrumentation & JNI Tests\n", "    needs: [preflight]\n"),
            ("app-macrobenchmark", "    name: Android App Macrobenchmarks\n", "    needs: [preflight]\n"),
            ("wear-test-and-lint", "    name: Wear OS Unit Tests & Lint\n", "    needs: [preflight]\n"),
            ("import-build-compile", "    name: Slim Import-Build Compile Check\n", "    needs: [preflight]\n"),
            ("benchmarks", "    name: JVM Benchmarks\n", "    needs: [preflight]\n"),
            (
                "verify-gate",
                "    name: Verify Gate\n",
                "    needs: [preflight, ci-helper-tests, core-and-mockgrid, app-test-and-lint, app-lint-debug, app-lint-release, app-build, app-instrumentation, app-macrobenchmark, wear-test-and-lint, import-build-compile, benchmarks]\n",
            ),
        )
        for job_id, name_line, needs_line in downstream_jobs:
            with self.subTest(job_id=job_id):
                fixture = self._create_repo_fixture(writable_dirs=(".github",))
                workflow_path = fixture / ".github/workflows/reusable-verify.yml"
                content = workflow_path.read_text(encoding="utf-8")
                target = f"{name_line}{needs_line}"
                self.assertIn(target, content)
                workflow_path.write_text(content.replace(target, name_line, 1), encoding="utf-8")

                result = self._run_guardrails(fixture)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn(f"job {job_id}", result.stderr)
                self.assertIn("must declare needs: [preflight]", result.stderr)

    def test_passes_when_verify_gate_uses_not_cancelled(self) -> None:
        fixture = self._create_repo_fixture()
        workflow_path = fixture / ".github/workflows/reusable-verify.yml"
        content = workflow_path.read_text(encoding="utf-8")
        self.assertIn("    if: ${{ !cancelled() }}\n", content)

        result = self._run_guardrails(fixture)
        self.assertEqual(
            result.returncode,
            0,
            msg=f"Expected exit code 0.\nstdout:\n{result.stdout}\nstderr:\n{result.stderr}",
        )

    def test_fails_when_verify_gate_uses_always(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=(".github",))
        workflow_path = fixture / ".github/workflows/reusable-verify.yml"
        content = workflow_path.read_text(encoding="utf-8")
        target = (
            "  verify-gate:\n"
            "    name: Verify Gate\n"
            "    needs: [preflight, ci-helper-tests, core-and-mockgrid, app-test-and-lint, app-lint-debug, app-lint-release, app-build, app-instrumentation, app-macrobenchmark, wear-test-and-lint, import-build-compile, benchmarks]\n"
            "    if: ${{ !cancelled() }}\n"
        )
        replacement = (
            "  verify-gate:\n"
            "    name: Verify Gate\n"
            "    needs: [preflight, ci-helper-tests, core-and-mockgrid, app-test-and-lint, app-lint-debug, app-lint-release, app-build, app-instrumentation, app-macrobenchmark, wear-test-and-lint, import-build-compile, benchmarks]\n"
            "    if: always()\n"
        )
        self.assertIn(target, content)
        workflow_path.write_text(content.replace(target, replacement, 1), encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("job verify-gate", result.stderr)
        self.assertIn("!cancelled()", result.stderr)

    def test_fails_when_verify_gate_omits_if_condition(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=(".github",))
        workflow_path = fixture / ".github/workflows/reusable-verify.yml"
        content = workflow_path.read_text(encoding="utf-8")
        target = (
            "  verify-gate:\n"
            "    name: Verify Gate\n"
            "    needs: [preflight, ci-helper-tests, core-and-mockgrid, app-test-and-lint, app-lint-debug, app-lint-release, app-build, app-instrumentation, app-macrobenchmark, wear-test-and-lint, import-build-compile, benchmarks]\n"
            "    if: ${{ !cancelled() }}\n"
        )
        replacement = (
            "  verify-gate:\n"
            "    name: Verify Gate\n"
            "    needs: [preflight, ci-helper-tests, core-and-mockgrid, app-test-and-lint, app-lint-debug, app-lint-release, app-build, app-instrumentation, app-macrobenchmark, wear-test-and-lint, import-build-compile, benchmarks]\n"
        )
        self.assertIn(target, content)
        workflow_path.write_text(content.replace(target, replacement, 1), encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("job verify-gate", result.stderr)
        self.assertIn("!cancelled()", result.stderr)

    def test_passes_with_current_refresh_verification_workflow(self) -> None:
        fixture = self._create_repo_fixture()
        workflow_path = fixture / ".github/workflows/refresh-verification-metadata.yml"
        content = workflow_path.read_text(encoding="utf-8")
        self.assertEqual(content.count(":app:assembleDebugAndroidTest"), 2)

        result = self._run_guardrails(fixture)
        self.assertEqual(
            result.returncode,
            0,
            msg=f"Expected exit code 0.\nstdout:\n{result.stdout}\nstderr:\n{result.stderr}",
        )

    def test_fails_when_refresh_workflow_adds_issue_comment_trigger(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=(".github",))
        workflow_path = fixture / ".github/workflows/refresh-verification-metadata.yml"
        content = workflow_path.read_text(encoding="utf-8")
        target = "on:\n  workflow_dispatch:\n"
        replacement = "on:\n  issue_comment:\n    types: [created]\n  workflow_dispatch:\n"
        self.assertIn(target, content)
        workflow_path.write_text(content.replace(target, replacement, 1), encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("refresh-verification-metadata.yml", result.stderr)
        self.assertIn("must not use issue_comment trigger", result.stderr)

    def test_fails_when_refresh_write_step_omits_android_test_task(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=(".github",))
        workflow_path = fixture / ".github/workflows/refresh-verification-metadata.yml"
        content = workflow_path.read_text(encoding="utf-8")
        target = (
            "            :app:assembleDebugAndroidTest \\\n"
            "            :wear:testDebugUnitTest \\\n"
        )
        replacement = "            :wear:testDebugUnitTest \\\n"
        self.assertIn(target, content)
        workflow_path.write_text(content.replace(target, replacement, 1), encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("refresh-verification-metadata.yml", result.stderr)
        self.assertIn(
            "write-verification-metadata step must include :app:assembleDebugAndroidTest",
            result.stderr,
        )

    def test_fails_when_refresh_strict_reverify_step_omits_android_test_task(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=(".github",))
        workflow_path = fixture / ".github/workflows/refresh-verification-metadata.yml"
        content = workflow_path.read_text(encoding="utf-8")
        target = (
            "            :app:assembleDebugAndroidTest \\\n"
            "            :wear:testDebugUnitTest \\\n"
        )
        replacement = "            :wear:testDebugUnitTest \\\n"
        self.assertEqual(content.count(target), 2)
        workflow_path.write_text(replacement.join(content.rsplit(target, 1)), encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("refresh-verification-metadata.yml", result.stderr)
        self.assertIn(
            "strict re-verification step must include :app:assembleDebugAndroidTest",
            result.stderr,
        )

    def test_fails_when_refresh_android_test_task_is_commented_out(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=(".github",))
        workflow_path = fixture / ".github/workflows/refresh-verification-metadata.yml"
        content = workflow_path.read_text(encoding="utf-8")
        target = "            :app:assembleDebugAndroidTest \\\n"
        replacement = "            # :app:assembleDebugAndroidTest \\\n"
        self.assertEqual(content.count(target), 2)
        workflow_path.write_text(content.replace(target, replacement), encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn(
            "write-verification-metadata step must include :app:assembleDebugAndroidTest",
            result.stderr,
        )
        self.assertIn(
            "strict re-verification step must include :app:assembleDebugAndroidTest",
            result.stderr,
        )

    def test_fails_when_refresh_steps_omit_core_benchmark_or_live_compile_tasks(self) -> None:
        for task in (":core:compileBenchmarkTestKotlin", ":core:compileLiveTestKotlin"):
            with self.subTest(step="write", task=task):
                fixture = self._create_repo_fixture(writable_dirs=(".github",))
                workflow_path = fixture / ".github/workflows/refresh-verification-metadata.yml"
                content = workflow_path.read_text(encoding="utf-8")
                target = f"            {task} \\\n"
                self.assertEqual(content.count(target), 2)
                workflow_path.write_text(content.replace(target, "", 1), encoding="utf-8")

                result = self._run_guardrails(fixture)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn(
                    f"write-verification-metadata step must include {task}",
                    result.stderr,
                )

            with self.subTest(step="strict", task=task):
                fixture = self._create_repo_fixture(writable_dirs=(".github",))
                workflow_path = fixture / ".github/workflows/refresh-verification-metadata.yml"
                content = workflow_path.read_text(encoding="utf-8")
                target = f"            {task} \\\n"
                self.assertEqual(content.count(target), 2)
                first_idx = content.index(target)
                second_idx = content.index(target, first_idx + len(target))
                updated = content[:second_idx] + content[second_idx + len(target) :]
                workflow_path.write_text(updated, encoding="utf-8")

                result = self._run_guardrails(fixture)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn(
                    f"strict re-verification step must include {task}",
                    result.stderr,
                )

    def test_fails_when_refresh_compute_job_grants_write_permissions(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=(".github",))
        workflow_path = fixture / ".github/workflows/refresh-verification-metadata.yml"
        content = workflow_path.read_text(encoding="utf-8")
        target = "    permissions:\n      contents: read\n"
        replacement = "    permissions:\n      contents: write\n"
        self.assertIn(target, content)
        workflow_path.write_text(content.replace(target, replacement, 1), encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("job compute-refresh", result.stderr)
        self.assertIn("permissions must be strictly {contents: read}", result.stderr)

    def test_fails_when_refresh_compute_job_references_refresh_token(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=(".github",))
        workflow_path = fixture / ".github/workflows/refresh-verification-metadata.yml"
        content = workflow_path.read_text(encoding="utf-8")
        target = "          GH_TOKEN: ${{ github.token }}\n"
        replacement = "          GH_TOKEN: ${{ secrets.VERIFICATION_REFRESH_TOKEN || github.token }}\n"
        self.assertIn(target, content)
        workflow_path.write_text(content.replace(target, replacement, 1), encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("job compute-refresh", result.stderr)
        self.assertIn("must not reference VERIFICATION_REFRESH_TOKEN", result.stderr)

    def test_fails_when_refresh_compute_checkout_persists_credentials(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=(".github",))
        workflow_path = fixture / ".github/workflows/refresh-verification-metadata.yml"
        content = workflow_path.read_text(encoding="utf-8")
        target = (
            "          ref: ${{ steps.validate.outputs.head_sha }}\n"
            "          fetch-depth: 0\n"
            "          persist-credentials: false\n"
        )
        replacement = (
            "          ref: ${{ steps.validate.outputs.head_sha }}\n"
            "          fetch-depth: 0\n"
        )
        self.assertIn(target, content)
        workflow_path.write_text(content.replace(target, replacement, 1), encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("job compute-refresh", result.stderr)
        self.assertIn("persist-credentials: false", result.stderr)

    def test_fails_when_refresh_commit_job_omits_compute_needs(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=(".github",))
        workflow_path = fixture / ".github/workflows/refresh-verification-metadata.yml"
        content = workflow_path.read_text(encoding="utf-8")
        target = "    needs: [compute-refresh]\n"
        self.assertIn(target, content)
        workflow_path.write_text(content.replace(target, "", 1), encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("job commit-and-comment", result.stderr)
        self.assertIn("needs must include compute-refresh", result.stderr)

    def test_fails_when_refresh_commit_job_invokes_gradlew(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=(".github",))
        workflow_path = fixture / ".github/workflows/refresh-verification-metadata.yml"
        content = workflow_path.read_text(encoding="utf-8")
        target = '          git commit -m "chore(deps): refresh gradle/verification-metadata.xml"\n'
        replacement = (
            "          ./gradlew :core:test --no-daemon\n"
            '          git commit -m "chore(deps): refresh gradle/verification-metadata.xml"\n'
        )
        self.assertIn(target, content)
        workflow_path.write_text(content.replace(target, replacement, 1), encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("job commit-and-comment", result.stderr)
        self.assertIn("must not invoke ./gradlew", result.stderr)

    def test_fails_when_refresh_compute_job_uses_writable_gradle_cache(self) -> None:
        for case_name, replacement in (
            ("explicit_false", "          cache-read-only: false\n"),
            ("omitted", ""),
        ):
            with self.subTest(case=case_name):
                fixture = self._create_repo_fixture(writable_dirs=(".github",))
                workflow_path = fixture / ".github/workflows/refresh-verification-metadata.yml"
                content = workflow_path.read_text(encoding="utf-8")
                target = "          cache-read-only: true\n"
                self.assertIn(target, content)
                workflow_path.write_text(
                    content.replace(target, replacement, 1), encoding="utf-8"
                )

                result = self._run_guardrails(fixture)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn("job compute-refresh", result.stderr)
                self.assertIn("cache-read-only: true", result.stderr)

    def test_fails_when_refresh_compute_job_omits_head_outputs(self) -> None:
        for case_name, target in (
            (
                "missing_outputs_block",
                "    outputs:\n"
                "      head_sha: ${{ steps.validate.outputs.head_sha }}\n"
                "      head_ref: ${{ steps.validate.outputs.head_ref }}\n",
            ),
            (
                "missing_head_sha",
                "      head_sha: ${{ steps.validate.outputs.head_sha }}\n",
            ),
            (
                "missing_head_ref",
                "      head_ref: ${{ steps.validate.outputs.head_ref }}\n",
            ),
        ):
            with self.subTest(case=case_name):
                fixture = self._create_repo_fixture(writable_dirs=(".github",))
                workflow_path = fixture / ".github/workflows/refresh-verification-metadata.yml"
                content = workflow_path.read_text(encoding="utf-8")
                self.assertIn(target, content)
                workflow_path.write_text(content.replace(target, "", 1), encoding="utf-8")

                result = self._run_guardrails(fixture)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn("job compute-refresh", result.stderr)
                self.assertIn(
                    "outputs must export head_sha and head_ref from steps.validate.outputs",
                    result.stderr,
                )

    def test_fails_when_refresh_commit_job_omits_head_sha_verification(self) -> None:
        for case_name, target, expected_err in (
            (
                "missing_head_sha_env",
                "          EXPECTED_HEAD_SHA: ${{ needs.compute-refresh.outputs.head_sha }}\n",
                "needs.compute-refresh.outputs.head_sha",
            ),
            (
                "missing_head_ref_env",
                "          EXPECTED_HEAD_REF: ${{ needs.compute-refresh.outputs.head_ref }}\n",
                "needs.compute-refresh.outputs.head_ref",
            ),
        ):
            with self.subTest(case=case_name):
                fixture = self._create_repo_fixture(writable_dirs=(".github",))
                workflow_path = fixture / ".github/workflows/refresh-verification-metadata.yml"
                content = workflow_path.read_text(encoding="utf-8")
                self.assertIn(target, content)
                workflow_path.write_text(content.replace(target, "", 1), encoding="utf-8")

                result = self._run_guardrails(fixture)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn("job commit-and-comment", result.stderr)
                self.assertIn(expected_err, result.stderr)

    def test_fails_when_publish_build_exports_any_job_output(self) -> None:
        for output_key, output_expr in (
            ("artifact_name", "${{ steps.apk.outputs.artifact_name }}"),
            ("apk_sha256", "${{ steps.apk.outputs.sha256 }}"),
            ("version_name", "${{ steps.version.outputs.name }}"),
        ):
            with self.subTest(output_key=output_key):
                fixture = self._create_repo_fixture(writable_dirs=(".github",))
                workflow_path = fixture / ".github/workflows/publish.yml"
                content = workflow_path.read_text(encoding="utf-8")
                target = (
                    "    timeout-minutes: 60\n"
                    "    permissions:\n"
                    "      contents: read\n"
                    "    steps:\n"
                )
                replacement = (
                    "    timeout-minutes: 60\n"
                    "    permissions:\n"
                    "      contents: read\n"
                    "    outputs:\n"
                    f"      {output_key}: {output_expr}\n"
                    "    steps:\n"
                )
                self.assertIn(target, content)
                workflow_path.write_text(content.replace(target, replacement, 1), encoding="utf-8")

                result = self._run_guardrails(fixture)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn("publish.yml (job build)", result.stderr)
                self.assertIn("must not export job outputs", result.stderr)
                self.assertIn(output_key, result.stderr)

    def test_fails_when_publish_release_download_uses_build_outputs(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=(".github",))
        workflow_path = fixture / ".github/workflows/publish.yml"
        content = workflow_path.read_text(encoding="utf-8")
        target = (
            "        with:\n"
            "          name: release-apk-${{ github.run_number }}\n"
            "          path: release-assets\n"
        )
        replacement = (
            "        with:\n"
            "          name: ${{ needs.build.outputs.artifact_name }}\n"
            "          path: release-assets\n"
        )
        self.assertIn(target, content)
        workflow_path.write_text(content.replace(target, replacement, 1), encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("publish.yml (job release", result.stderr)
        self.assertIn("must not reference needs.build.outputs.", result.stderr)

    def test_fails_when_publish_release_step_references_build_outputs_in_env_run_or_if(self) -> None:
        cases = (
            (
                "env",
                "          VERSION_CODE: ${{ steps.metadata.outputs.version_code }}\n",
                "          VERSION_CODE: ${{ needs.build.outputs.version_code }}\n",
                "env.VERSION_CODE",
            ),
            (
                "run",
                '            echo "Automatic build of \\`main\\` at ${COMMIT_SHA}."\n',
                '            echo "Version: ${{ needs.build.outputs.version_name }}"\n',
                "run must not reference needs.build.outputs.",
            ),
            (
                "if",
                "      - name: Prepare GitHub Release notes\n"
                "        if: steps.release-guard.outputs.should_publish == 'true'\n",
                "      - name: Prepare GitHub Release notes\n"
                "        if: needs.build.outputs.has_native_symbols == 'true'\n",
                "if must not reference needs.build.outputs.",
            ),
        )
        for field_name, target, replacement, expected_msg in cases:
            with self.subTest(field=field_name):
                fixture = self._create_repo_fixture(writable_dirs=(".github",))
                workflow_path = fixture / ".github/workflows/publish.yml"
                content = workflow_path.read_text(encoding="utf-8")
                self.assertIn(target, content)
                workflow_path.write_text(content.replace(target, replacement, 1), encoding="utf-8")

                result = self._run_guardrails(fixture)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn("publish.yml (job release", result.stderr)
                self.assertIn("must not reference needs.build.outputs.", result.stderr)
                self.assertIn(expected_msg, result.stderr)

    def test_fails_when_publish_upload_and_download_artifact_names_mismatch(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=(".github",))
        workflow_path = fixture / ".github/workflows/publish.yml"
        content = workflow_path.read_text(encoding="utf-8")
        target = (
            "        with:\n"
            "          name: release-apk-${{ github.run_number }}\n"
            "          path: release-assets\n"
        )
        replacement = (
            "        with:\n"
            "          name: linkpoint-mismatched-apk-${{ github.run_number }}\n"
            "          path: release-assets\n"
        )
        self.assertIn(target, content)
        workflow_path.write_text(content.replace(target, replacement, 1), encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("publish.yml (job release", result.stderr)
        self.assertIn("must match jobs.build release upload name", result.stderr)

    def test_fails_when_publish_release_download_omits_artifact_name(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=(".github",))
        workflow_path = fixture / ".github/workflows/publish.yml"
        content = workflow_path.read_text(encoding="utf-8")
        target = (
            "        with:\n"
            "          name: release-apk-${{ github.run_number }}\n"
            "          path: release-assets\n"
        )
        replacement = (
            "        with:\n"
            "          path: release-assets\n"
        )
        self.assertIn(target, content)
        workflow_path.write_text(content.replace(target, replacement, 1), encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("publish.yml (job release", result.stderr)
        self.assertIn("actions/download-artifact must specify a non-empty name", result.stderr)

    def test_fails_when_publish_release_upload_embeds_run_attempt(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=(".github",))
        workflow_path = fixture / ".github/workflows/publish.yml"
        content = workflow_path.read_text(encoding="utf-8")
        target = (
            "        with:\n"
            "          name: release-apk-${{ github.run_number }}\n"
            "          path: dist/*\n"
        )
        replacement = (
            "        with:\n"
            "          name: release-apk-${{ github.run_number }}-${{ github.run_attempt }}\n"
            "          path: dist/*\n"
        )
        self.assertIn(target, content)
        workflow_path.write_text(content.replace(target, replacement, 1), encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("publish.yml (job build", result.stderr)
        self.assertIn("release actions/upload-artifact name must not include github.run_attempt", result.stderr)

    def test_fails_when_publish_release_download_embeds_run_attempt(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=(".github",))
        workflow_path = fixture / ".github/workflows/publish.yml"
        content = workflow_path.read_text(encoding="utf-8")
        target = (
            "        with:\n"
            "          name: release-apk-${{ github.run_number }}\n"
            "          path: release-assets\n"
        )
        replacement = (
            "        with:\n"
            "          name: release-apk-${{ github.run_number }}-${{ github.run_attempt }}\n"
            "          path: release-assets\n"
        )
        self.assertIn(target, content)
        workflow_path.write_text(content.replace(target, replacement, 1), encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("publish.yml (job release", result.stderr)
        self.assertIn("actions/download-artifact name must not include github.run_attempt", result.stderr)

    def test_fails_when_publish_release_upload_omits_overwrite_true(self) -> None:
        cases = (
            (
                "omitted",
                "          retention-days: 7\n"
                "          overwrite: true\n",
                "          retention-days: 7\n",
            ),
            (
                "false",
                "          retention-days: 7\n"
                "          overwrite: true\n",
                "          retention-days: 7\n"
                "          overwrite: false\n",
            ),
        )
        for case_name, target, replacement in cases:
            with self.subTest(case=case_name):
                fixture = self._create_repo_fixture(writable_dirs=(".github",))
                workflow_path = fixture / ".github/workflows/publish.yml"
                content = workflow_path.read_text(encoding="utf-8")
                self.assertIn(target, content)
                workflow_path.write_text(content.replace(target, replacement, 1), encoding="utf-8")

                result = self._run_guardrails(fixture)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn("publish.yml (job build", result.stderr)
                self.assertIn("release actions/upload-artifact must set overwrite: true", result.stderr)

    def test_fails_when_publish_release_create_omits_draft_flag(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=(".github",))
        workflow_path = fixture / ".github/workflows/publish.yml"
        content = workflow_path.read_text(encoding="utf-8")
        target = (
            '            gh release create "$RELEASE_TAG" \\\n'
            '              --draft \\\n'
        )
        replacement = '            gh release create "$RELEASE_TAG" \\\n'
        self.assertIn(target, content)
        workflow_path.write_text(content.replace(target, replacement, 1), encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("publish.yml (job release)", result.stderr)
        self.assertIn("every gh release create invocation must pass --draft", result.stderr)

    def test_fails_when_publish_release_omits_draft_promotion(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=(".github",))
        workflow_path = fixture / ".github/workflows/publish.yml"
        content = workflow_path.read_text(encoding="utf-8")
        target = '            gh release edit "$RELEASE_TAG" --draft=false --latest="${IS_LATEST}"\n'
        replacement = '            gh release edit "$RELEASE_TAG" --latest="${IS_LATEST}"\n'
        self.assertIn(target, content)
        workflow_path.write_text(content.replace(target, replacement, 1), encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("publish.yml (job release)", result.stderr)
        self.assertIn("must promote draft release via gh release edit --draft=false", result.stderr)

    def test_fails_when_publish_release_upload_omits_clobber(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=(".github",))
        workflow_path = fixture / ".github/workflows/publish.yml"
        content = workflow_path.read_text(encoding="utf-8")
        target = '            if gh release upload "$RELEASE_TAG" "${ASSETS[@]}" --clobber; then\n'
        replacement = '            if gh release upload "$RELEASE_TAG" "${ASSETS[@]}"; then\n'
        self.assertIn(target, content)
        workflow_path.write_text(content.replace(target, replacement, 1), encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("publish.yml (job release)", result.stderr)
        self.assertIn("must upload release assets via gh release upload with --clobber", result.stderr)

    def test_fails_when_publish_release_omits_or_changes_production_release_environment(self) -> None:
        cases = (
            (
                "omitted",
                "      group: publish-release-main\n"
                "      cancel-in-progress: false\n"
                "    environment: production-release\n",
                "      group: publish-release-main\n"
                "      cancel-in-progress: false\n",
            ),
            (
                "wrong_env",
                "      group: publish-release-main\n"
                "      cancel-in-progress: false\n"
                "    environment: production-release\n",
                "      group: publish-release-main\n"
                "      cancel-in-progress: false\n"
                "    environment: staging\n",
            ),
        )
        for case_name, target, replacement in cases:
            with self.subTest(case=case_name):
                fixture = self._create_repo_fixture(writable_dirs=(".github",))
                workflow_path = fixture / ".github/workflows/publish.yml"
                content = workflow_path.read_text(encoding="utf-8")
                self.assertIn(target, content)
                workflow_path.write_text(content.replace(target, replacement, 1), encoding="utf-8")

                result = self._run_guardrails(fixture)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn("publish.yml (job release)", result.stderr)
                self.assertIn("must target environment: production-release", result.stderr)

    def test_fails_when_publish_build_allows_cancel_in_progress(self) -> None:
        cases = (
            (
                "true",
                "    concurrency:\n"
                "      group: publish-build-${{ github.ref }}\n"
                "      cancel-in-progress: false\n",
                "    concurrency:\n"
                "      group: publish-build-${{ github.ref }}\n"
                "      cancel-in-progress: true\n",
            ),
            (
                "omitted",
                "    concurrency:\n"
                "      group: publish-build-${{ github.ref }}\n"
                "      cancel-in-progress: false\n",
                "    concurrency:\n"
                "      group: publish-build-${{ github.ref }}\n",
            ),
        )
        for case_name, target, replacement in cases:
            with self.subTest(case=case_name):
                fixture = self._create_repo_fixture(writable_dirs=(".github",))
                workflow_path = fixture / ".github/workflows/publish.yml"
                content = workflow_path.read_text(encoding="utf-8")
                self.assertIn(target, content)
                workflow_path.write_text(content.replace(target, replacement, 1), encoding="utf-8")

                result = self._run_guardrails(fixture)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn(
                    "publish.yml (job build): must set concurrency.cancel-in-progress: false",
                    result.stderr,
                )

    def test_fails_when_publish_verify_and_build_share_concurrency_group(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=(".github",))
        workflow_path = fixture / ".github/workflows/publish.yml"
        content = workflow_path.read_text(encoding="utf-8")
        target = "      group: publish-verify-${{ github.ref }}\n"
        replacement = "      group: publish-build-${{ github.ref }}\n"
        self.assertIn(target, content)
        workflow_path.write_text(content.replace(target, replacement, 1), encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn(
            "publish.yml: jobs verify and build must use distinct concurrency.group values",
            result.stderr,
        )

    def test_fails_when_publish_verify_or_build_omits_concurrency_group(self) -> None:
        cases = (
            (
                "verify_omits_group",
                "    concurrency:\n"
                "      group: publish-verify-${{ github.ref }}\n"
                "      cancel-in-progress: true\n",
                "    concurrency:\n"
                "      cancel-in-progress: true\n",
                "publish.yml (job verify): must set a non-empty concurrency.group",
            ),
            (
                "verify_empty_group",
                "      group: publish-verify-${{ github.ref }}\n",
                '      group: "   "\n',
                "publish.yml (job verify): must set a non-empty concurrency.group",
            ),
            (
                "build_omits_group",
                "    concurrency:\n"
                "      group: publish-build-${{ github.ref }}\n"
                "      cancel-in-progress: false\n",
                "    concurrency:\n"
                "      cancel-in-progress: false\n",
                "publish.yml (job build): must set a non-empty concurrency.group",
            ),
            (
                "build_empty_group",
                "      group: publish-build-${{ github.ref }}\n",
                '      group: ""\n',
                "publish.yml (job build): must set a non-empty concurrency.group",
            ),
        )
        for case_name, target, replacement, expected_msg in cases:
            with self.subTest(case=case_name):
                fixture = self._create_repo_fixture(writable_dirs=(".github",))
                workflow_path = fixture / ".github/workflows/publish.yml"
                content = workflow_path.read_text(encoding="utf-8")
                self.assertIn(target, content)
                workflow_path.write_text(content.replace(target, replacement, 1), encoding="utf-8")

                result = self._run_guardrails(fixture)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn(expected_msg, result.stderr)

    def test_fails_when_publish_build_wear_violates_gating_or_artifact_alignment(self) -> None:
        cases = (
            (
                "wrong_environment",
                "  build-wear:\n"
                "    name: Build Wear OS Release APK\n"
                "    needs: [verify]\n"
                "    if: github.ref == 'refs/heads/main'\n"
                "    concurrency:\n"
                "      group: publish-build-wear-${{ github.ref }}\n"
                "      cancel-in-progress: false\n"
                "    environment: production-release\n",
                "  build-wear:\n"
                "    name: Build Wear OS Release APK\n"
                "    needs: [verify]\n"
                "    if: github.ref == 'refs/heads/main'\n"
                "    concurrency:\n"
                "      group: publish-build-wear-${{ github.ref }}\n"
                "      cancel-in-progress: false\n"
                "    environment: staging\n",
                "publish.yml (job build-wear): must target environment: production-release",
            ),
            (
                "shared_concurrency_group",
                "      group: publish-build-wear-${{ github.ref }}\n",
                "      group: publish-build-${{ github.ref }}\n",
                "publish.yml: jobs build and build-wear must use distinct concurrency.group values",
            ),
            (
                "missing_release_need",
                "    needs: [verify, build, build-wear]\n",
                "    needs: [verify, build]\n",
                "publish.yml (job release): must declare needs including build-wear",
            ),
            (
                "mismatched_wear_download_name",
                "        with:\n"
                "          name: release-wear-apk-${{ github.run_number }}\n"
                "          path: release-assets\n",
                "        with:\n"
                "          name: release-wear-wrong-${{ github.run_number }}\n"
                "          path: release-assets\n",
                "must match jobs.build release upload name or jobs.build-wear release upload name",
            ),
            (
                "missing_setup_android_sdk",
                "      - name: Set up Android SDK 37\n"
                "        id: android-sdk\n"
                "        uses: ./.github/actions/setup-android-sdk\n"
                "\n"
                "      - name: Compute version for this publish\n"
                "        id: version\n"
                "        env:\n"
                "          RUN_NUMBER: ${{ github.run_number }}\n"
                "          COMMIT_SHA: ${{ github.sha }}\n"
                "        run: |\n"
                "          CODE=$((1000 + RUN_NUMBER))\n"
                "          N=$((RUN_NUMBER - 102))\n"
                "          NAME=\"2.$((N / 1000)).$((N % 1000))\"\n"
                "          echo \"code=${CODE}\" >> \"$GITHUB_OUTPUT\"\n"
                "          echo \"name=${NAME}\" >> \"$GITHUB_OUTPUT\"\n"
                "          echo \"Publishing Linkpoint Wear OS ${NAME} (versionCode ${CODE}) from ${COMMIT_SHA::7}\"\n",
                "      - name: Compute version for this publish\n"
                "        id: version\n"
                "        env:\n"
                "          RUN_NUMBER: ${{ github.run_number }}\n"
                "          COMMIT_SHA: ${{ github.sha }}\n"
                "        run: |\n"
                "          CODE=$((1000 + RUN_NUMBER))\n"
                "          N=$((RUN_NUMBER - 102))\n"
                "          NAME=\"2.$((N / 1000)).$((N % 1000))\"\n"
                "          echo \"code=${CODE}\" >> \"$GITHUB_OUTPUT\"\n"
                "          echo \"name=${NAME}\" >> \"$GITHUB_OUTPUT\"\n"
                "          echo \"Publishing Linkpoint Wear OS ${NAME} (versionCode ${CODE}) from ${COMMIT_SHA::7}\"\n",
                "publish.yml (job build-wear): must use ./.github/actions/setup-android-sdk",
            ),
        )
        for case_name, target, replacement, expected_msg in cases:
            with self.subTest(case=case_name):
                fixture = self._create_repo_fixture(writable_dirs=(".github",))
                workflow_path = fixture / ".github/workflows/publish.yml"
                content = workflow_path.read_text(encoding="utf-8")
                self.assertIn(target, content)
                workflow_path.write_text(content.replace(target, replacement, 1), encoding="utf-8")

                result = self._run_guardrails(fixture)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn(expected_msg, result.stderr)

    def test_fails_when_actions_cache_pins_diverge(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=(".github",))
        action_path = fixture / ".github/actions/setup-android-sdk/action.yml"
        content = action_path.read_text(encoding="utf-8")
        target = "uses: actions/cache@55cc8345863c7cc4c66a329aec7e433d2d1c52a9 # v6.1.0"
        replacement = "uses: actions/cache@caa296126883cff596d87d8935842f9db880ef25 # v5.1.0"
        self.assertIn(target, content)
        action_path.write_text(content.replace(target, replacement, 1), encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("all actions/cache* references must pin one uniform commit SHA", result.stderr)
        self.assertIn("caa296126883cff596d87d8935842f9db880ef25", result.stderr)

    def test_fails_when_main_protection_disables_pull_request_review_flags(self) -> None:
        for flag in (
            "require_code_owner_review",
            "dismiss_stale_reviews_on_push",
            "required_review_thread_resolution",
        ):
            with self.subTest(flag=flag):
                fixture = self._create_repo_fixture(writable_dirs=(".github",))
                ruleset_path = fixture / ".github/rulesets/main-protection.json"
                content = ruleset_path.read_text(encoding="utf-8")
                target = f'"{flag}": true'
                replacement = f'"{flag}": false'
                self.assertIn(target, content)
                ruleset_path.write_text(content.replace(target, replacement, 1), encoding="utf-8")

                result = self._run_guardrails(fixture)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn(f"main-protection.json: pull_request.{flag} must be true", result.stderr)

    def test_fails_when_main_protection_omits_sensitive_path_gate_check(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=(".github",))
        ruleset_path = fixture / ".github/rulesets/main-protection.json"
        content = ruleset_path.read_text(encoding="utf-8")
        target = (
            '          {\n'
            '            "context": "Sensitive Path Gate",\n'
            '            "integration_id": 15368\n'
            '          },\n'
        )
        self.assertIn(target, content)
        ruleset_path.write_text(content.replace(target, "", 1), encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("Sensitive Path Gate", result.stderr)

    def test_fails_when_codeowners_is_missing(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=(".github",))
        (fixture / ".github/CODEOWNERS").unlink()

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("required file .github/CODEOWNERS is missing", result.stderr)

    def test_fails_when_codeowners_drifts_from_sensitive_paths(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=(".github",))
        codeowners_path = fixture / ".github/CODEOWNERS"
        content = codeowners_path.read_text(encoding="utf-8")
        target = "/materials/ @Kaleaon\n"
        self.assertIn(target, content)
        codeowners_path.write_text(content.replace(target, "", 1), encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("CODEOWNERS: missing pattern \"/materials/\"", result.stderr)

        fixture2 = self._create_repo_fixture(writable_dirs=(".github",))
        codeowners_path2 = fixture2 / ".github/CODEOWNERS"
        codeowners_path2.write_text(
            codeowners_path2.read_text(encoding="utf-8") + "/docs/ @Kaleaon\n",
            encoding="utf-8",
        )
        result2 = self._run_guardrails(fixture2)
        self.assertNotEqual(result2.returncode, 0)
        self.assertIn("CODEOWNERS: unexpected pattern \"/docs/\"", result2.stderr)

    def test_fails_when_sensitive_paths_policy_is_invalid_or_missing_category(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=(".github",))
        policy_path = fixture / ".github/sensitive-paths.json"
        policy_path.write_text('{"version": 1, "default_owners": ["@Kaleaon"], "categories": {}}\n', encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("sensitive-paths.json: categories must be a non-empty object", result.stderr)

    def test_fails_when_required_build_action_helper_or_revyl_path_is_removed(self) -> None:
        required_patterns = (
            ".github/actions/",
            ".github/dependabot.yml",
            ".revyl/",
            ".githooks/",
            "build.gradle.kts",
            "settings.gradle.kts",
            "gradlew",
            "gradlew.bat",
            "gradle/wrapper/",
            "gradle/signing.gradle.kts",
            "core/build.gradle.kts",
            "mockgrid/build.gradle.kts",
            "wear/build.gradle.kts",
            "macrobenchmark/build.gradle.kts",
            "tools/ci/*.py",
            "tools/ci/*.sh",
            "tools/ci/filament_matc.sha256",
            "tools/opensim/",
            "tools/compile_materials.sh",
        )
        for pattern in required_patterns:
            with self.subTest(removed_from="sensitive-paths.json", pattern=pattern):
                fixture = self._create_repo_fixture(writable_dirs=(".github",))
                policy_path = fixture / ".github/sensitive-paths.json"
                policy = json.loads(policy_path.read_text(encoding="utf-8"))
                sec_paths = policy["categories"]["security"]["paths"]
                self.assertIn(pattern, sec_paths)
                sec_paths.remove(pattern)
                policy_path.write_text(json.dumps(policy, indent=2) + "\n", encoding="utf-8")

                codeowners_path = fixture / ".github/CODEOWNERS"
                co_line = f"/{pattern} @Kaleaon\n"
                co_content = codeowners_path.read_text(encoding="utf-8")
                self.assertIn(co_line, co_content)
                codeowners_path.write_text(co_content.replace(co_line, "", 1), encoding="utf-8")

                result = self._run_guardrails(fixture)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn(
                    f'sensitive-paths.json: security category must protect "{pattern}"',
                    result.stderr,
                )

        # Also verify removing a newly added pattern from CODEOWNERS alone fails parity check.
        fixture = self._create_repo_fixture(writable_dirs=(".github",))
        codeowners_path = fixture / ".github/CODEOWNERS"
        co_content = codeowners_path.read_text(encoding="utf-8")
        self.assertIn("/.revyl/ @Kaleaon\n", co_content)
        codeowners_path.write_text(co_content.replace("/.revyl/ @Kaleaon\n", "", 1), encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('CODEOWNERS: missing pattern "/.revyl/"', result.stderr)

    def test_fails_when_unprotected_gradle_script_is_added(self) -> None:
        for rel_script in ("gradle/publishing.gradle.kts", "gradle/legacy.gradle"):
            with self.subTest(fixture_type="working_tree", script=rel_script):
                fixture = self._create_repo_fixture()
                script_path = fixture / rel_script
                script_path.parent.mkdir(parents=True, exist_ok=True)
                script_path.write_text("// test gradle script\n", encoding="utf-8")

                result = self._run_guardrails(fixture)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn(
                    f"security category must protect Gradle script {rel_script!r}",
                    result.stderr,
                )

        # Also verify git-tracked unprotected Gradle scripts fail in a git repository checkout.
        fixture_git = self._create_repo_fixture(writable_dirs=FIXTURE_DIRS)
        unprotected = fixture_git / "subproject/build.gradle.kts"
        unprotected.parent.mkdir(parents=True, exist_ok=True)
        unprotected.write_text("// new module build script\n", encoding="utf-8")
        subprocess.run(["git", "init"], cwd=fixture_git, check=True, capture_output=True, text=True)
        subprocess.run(["git", "add", "-A"], cwd=fixture_git, check=True, capture_output=True, text=True)

        result_git = self._run_guardrails(fixture_git)
        self.assertNotEqual(result_git.returncode, 0)
        self.assertIn(
            "security category must protect Gradle script 'subproject/build.gradle.kts'",
            result_git.stderr,
        )

    def test_fails_when_audit_open_prs_reintroduces_hardcoded_protected_paths(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=("tools/ci",))
        audit_path = fixture / "tools/ci/audit_open_prs.py"
        content = audit_path.read_text(encoding="utf-8")
        audit_path.write_text(
            content + '\nPROTECTED_PATH_PREFIXES = ("core/",)\n',
            encoding="utf-8",
        )

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("must not define hardcoded PROTECTED_PATH_PREFIXES or PROTECTED_PATH_GLOBS tuples", result.stderr)

    def test_fails_when_audit_open_prs_omits_sensitive_paths_import(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=("tools/ci",))
        audit_path = fixture / "tools/ci/audit_open_prs.py"
        content = audit_path.read_text(encoding="utf-8")
        target = "import sensitive_paths  # noqa: E402\n"
        self.assertIn(target, content)
        audit_path.write_text(content.replace(target, "", 1), encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("audit_open_prs.py: must import shared tools/ci/sensitive_paths.py policy loader", result.stderr)

    def test_fails_when_audit_open_prs_misses_sensitive_paths_pattern(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=("tools/ci",))
        audit_path = fixture / "tools/ci/audit_open_prs.py"
        content = audit_path.read_text(encoding="utf-8")
        target = "    return _sensitive_paths.path_matches_policy(normalized, resolved_policy)\n"
        replacement = (
            '    if normalized.startswith("app/src/main/cpp/"):\n'
            "        return False\n"
            "    return _sensitive_paths.path_matches_policy(normalized, resolved_policy)\n"
        )
        self.assertIn(target, content)
        audit_path.write_text(content.replace(target, replacement, 1), encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("audit_open_prs.is_protected_path did not exclude", result.stderr)
        self.assertIn("app/src/main/cpp/", result.stderr)

    def test_fails_when_audit_open_prs_default_merge_method_mismatches_ruleset(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=("tools/ci",))
        audit_path = fixture / "tools/ci/audit_open_prs.py"
        content = audit_path.read_text(encoding="utf-8")
        target = 'DEFAULT_MERGE_METHOD = "MERGE"'
        replacement = 'DEFAULT_MERGE_METHOD = "SQUASH"'
        self.assertIn(target, content)
        audit_path.write_text(content.replace(target, replacement, 1), encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn(
            "audit_open_prs.py: DEFAULT_MERGE_METHOD must match main-protection.json merge_queue.merge_method ('MERGE'), got 'SQUASH'",
            result.stderr,
        )

    def test_fails_when_sensitive_path_gate_workflow_or_preflight_drifts(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=(".github",))
        workflow_path = fixture / ".github/workflows/sensitive-path-gate.yml"
        content = workflow_path.read_text(encoding="utf-8")
        target = "    name: Sensitive Path Gate\n"
        self.assertIn(target, content)
        workflow_path.write_text(content.replace(target, "    name: Renamed Gate\n", 1), encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('sensitive-path-gate.yml (job sensitive-path-gate): display name must be "Sensitive Path Gate"', result.stderr)

        fixture2 = self._create_repo_fixture(writable_dirs=(".github",))
        workflow_path2 = fixture2 / ".github/workflows/sensitive-path-gate.yml"
        content2 = workflow_path2.read_text(encoding="utf-8")
        gate_cmd = 'run: python3 tools/ci/detect_ci_changes.py --check-gate --event "${{ github.event_name }}"'
        self.assertIn(gate_cmd, content2)
        workflow_path2.write_text(content2.replace(gate_cmd, 'run: echo "bypassed"', 1), encoding="utf-8")

        result2 = self._run_guardrails(fixture2)
        self.assertNotEqual(result2.returncode, 0)
        self.assertIn("must include the fail-closed Sensitive Path Gate check step", result2.stderr)

        fixture3 = self._create_repo_fixture(writable_dirs=(".github",))
        workflow_path3 = fixture3 / ".github/workflows/reusable-verify.yml"
        content3 = workflow_path3.read_text(encoding="utf-8")
        preflight_target = "          ./tools/ci/check_repo_guardrails.sh\n"
        self.assertIn(preflight_target, content3)
        workflow_path3.write_text(
            content3.replace(
                preflight_target,
                preflight_target + "          python3 tools/ci/detect_ci_changes.py --check-gate\n",
                1,
            ),
            encoding="utf-8",
        )

        result3 = self._run_guardrails(fixture3)
        self.assertNotEqual(result3.returncode, 0)
        self.assertIn("must not inline tools/ci/detect_ci_changes.py --check-gate", result3.stderr)

    def test_fails_when_main_ruleset_disables_review_thread_resolution(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=(".github",))
        ruleset_path = fixture / ".github/rulesets/main-protection.json"
        content = ruleset_path.read_text(encoding="utf-8")
        target = '"required_review_thread_resolution": true'
        self.assertIn(target, content)
        ruleset_path.write_text(
            content.replace(target, '"required_review_thread_resolution": false', 1),
            encoding="utf-8",
        )

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("pull_request.required_review_thread_resolution must be true", result.stderr)

    def test_fails_when_main_ruleset_disables_dismiss_stale_reviews(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=(".github",))
        ruleset_path = fixture / ".github/rulesets/main-protection.json"
        content = ruleset_path.read_text(encoding="utf-8")
        target = '"dismiss_stale_reviews_on_push": true'
        self.assertIn(target, content)
        ruleset_path.write_text(
            content.replace(target, '"dismiss_stale_reviews_on_push": false', 1),
            encoding="utf-8",
        )

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("pull_request.dismiss_stale_reviews_on_push must be true", result.stderr)

    def test_fails_when_shared_branches_ruleset_includes_deletion_or_pull_request(self) -> None:
        for forbidden_rule in ("deletion", "pull_request"):
            with self.subTest(forbidden_rule=forbidden_rule):
                fixture = self._create_repo_fixture(writable_dirs=(".github",))
                ruleset_path = fixture / ".github/rulesets/shared-branches-protection.json"
                content = ruleset_path.read_text(encoding="utf-8")
                target = '    {\n      "type": "non_fast_forward"\n    }'
                replacement = (
                    '    {\n      "type": "non_fast_forward"\n    },\n'
                    f'    {{\n      "type": "{forbidden_rule}"\n    }}'
                )
                self.assertIn(target, content)
                ruleset_path.write_text(content.replace(target, replacement, 1), encoding="utf-8")

                result = self._run_guardrails(fixture)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn(
                    f'shared-branches-protection.json: must exclude rule "{forbidden_rule}"',
                    result.stderr,
                )

    def test_fails_when_shared_branches_ruleset_omits_non_fast_forward(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=(".github",))
        ruleset_path = fixture / ".github/rulesets/shared-branches-protection.json"
        content = ruleset_path.read_text(encoding="utf-8")
        target = '    {\n      "type": "non_fast_forward"\n    }'
        self.assertIn(target, content)
        ruleset_path.write_text(content.replace(target, "", 1), encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn(
            'shared-branches-protection.json: missing required rule "non_fast_forward"',
            result.stderr,
        )

    def test_fails_when_sync_branches_ruleset_omits_required_ref(self) -> None:
        for required_ref in ("refs/heads/import-build", "refs/heads/tests-only"):
            with self.subTest(required_ref=required_ref):
                fixture = self._create_repo_fixture(writable_dirs=(".github",))
                ruleset_path = fixture / ".github/rulesets/sync-branches-protection.json"
                data = json.loads(ruleset_path.read_text(encoding="utf-8"))
                data["conditions"]["ref_name"]["include"] = [
                    ref for ref in data["conditions"]["ref_name"]["include"] if ref != required_ref
                ]
                ruleset_path.write_text(json.dumps(data, indent=2) + "\n", encoding="utf-8")

                result = self._run_guardrails(fixture)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn(
                    f'sync-branches-protection.json: ref_name.include missing "{required_ref}"',
                    result.stderr,
                )

    def test_fails_when_sync_branches_ruleset_omits_deletion_rule(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=(".github",))
        ruleset_path = fixture / ".github/rulesets/sync-branches-protection.json"
        data = json.loads(ruleset_path.read_text(encoding="utf-8"))
        data["rules"] = []
        ruleset_path.write_text(json.dumps(data, indent=2) + "\n", encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn(
            'sync-branches-protection.json: missing required rule "deletion"',
            result.stderr,
        )

    def test_fails_when_sync_branches_ruleset_has_non_empty_bypass_actors(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=(".github",))
        ruleset_path = fixture / ".github/rulesets/sync-branches-protection.json"
        data = json.loads(ruleset_path.read_text(encoding="utf-8"))
        data["bypass_actors"] = [
            {"actor_id": 5, "actor_type": "RepositoryRole", "bypass_mode": "always"}
        ]
        ruleset_path.write_text(json.dumps(data, indent=2) + "\n", encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn(
            "sync-branches-protection.json: bypass_actors must be empty",
            result.stderr,
        )

    def test_fails_when_sync_branches_ruleset_includes_pull_request_or_non_fast_forward(self) -> None:
        for forbidden_rule in ("pull_request", "non_fast_forward"):
            with self.subTest(forbidden_rule=forbidden_rule):
                fixture = self._create_repo_fixture(writable_dirs=(".github",))
                ruleset_path = fixture / ".github/rulesets/sync-branches-protection.json"
                data = json.loads(ruleset_path.read_text(encoding="utf-8"))
                data["rules"].append({"type": forbidden_rule})
                ruleset_path.write_text(json.dumps(data, indent=2) + "\n", encoding="utf-8")

                result = self._run_guardrails(fixture)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn(
                    f'sync-branches-protection.json: must exclude rule "{forbidden_rule}"',
                    result.stderr,
                )

    def test_fails_when_prune_script_omits_sync_branch_from_base_protected(self) -> None:
        for branch_name in ("import-build", "tests-only"):
            with self.subTest(branch_name=branch_name):
                fixture = self._create_repo_fixture(writable_dirs=("tools/ci",))
                prune_path = fixture / "tools/ci/prune_merged_branches.py"
                content = prune_path.read_text(encoding="utf-8")
                target = f'        "{branch_name}",\n'
                self.assertIn(target, content)
                prune_path.write_text(content.replace(target, "", 1), encoding="utf-8")

                result = self._run_guardrails(fixture)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn(
                    f'tools/ci/prune_merged_branches.py: BASE_PROTECTED_BRANCHES missing "{branch_name}"',
                    result.stderr,
                )

    def test_fails_when_second_workflow_publishes_sync_branches(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=(".github",))
        extra_wf = fixture / ".github/workflows/duplicate-sync.yml"
        extra_wf.write_text(
            "name: Duplicate Sync\n"
            "on:\n"
            "  workflow_dispatch:\n"
            "permissions:\n"
            "  contents: write\n"
            "jobs:\n"
            "  dup:\n"
            "    runs-on: ubuntu-latest\n"
            "    steps:\n"
            "      - name: Push import-build\n"
            "        run: git push origin HEAD:refs/heads/import-build\n",
            encoding="utf-8",
        )

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn(
            "sync-branches workflow guardrail: multiple workflows publish import-build/tests-only",
            result.stderr,
        )

    def test_fails_when_workflow_force_pushes_sync_branches(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=(".github",))
        sync_wf = fixture / ".github/workflows/sync-branches.yml"
        content = sync_wf.read_text(encoding="utf-8")
        sync_wf.write_text(
            content + "\n      - name: Bad force push\n        run: git push --force origin HEAD:refs/heads/tests-only\n",
            encoding="utf-8",
        )

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn(
            "sync-branches workflow guardrail: .github/workflows/sync-branches.yml must not use git push --force on import-build or tests-only",
            result.stderr,
        )

    def test_fails_when_sync_branches_workflow_enables_cancel_in_progress(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=(".github",))
        sync_wf = fixture / ".github/workflows/sync-branches.yml"
        content = sync_wf.read_text(encoding="utf-8")
        target = "  cancel-in-progress: false"
        self.assertIn(target, content)
        sync_wf.write_text(
            content.replace(target, "  cancel-in-progress: true", 1),
            encoding="utf-8",
        )

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn(
            "sync-branches workflow guardrail: .github/workflows/sync-branches.yml must set concurrency.cancel-in-progress: false",
            result.stderr,
        )

    def test_fails_when_sync_branches_workflow_omits_cancel_in_progress(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=(".github",))
        sync_wf = fixture / ".github/workflows/sync-branches.yml"
        content = sync_wf.read_text(encoding="utf-8")
        target = "  cancel-in-progress: false\n"
        self.assertIn(target, content)
        sync_wf.write_text(content.replace(target, "", 1), encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn(
            "sync-branches workflow guardrail: .github/workflows/sync-branches.yml must set concurrency.cancel-in-progress: false",
            result.stderr,
        )

    def test_fails_when_sync_branches_workflow_has_empty_concurrency_group(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=(".github",))
        sync_wf = fixture / ".github/workflows/sync-branches.yml"
        content = sync_wf.read_text(encoding="utf-8")
        target = "  group: sync-branches-${{ github.workflow }}"
        self.assertIn(target, content)
        sync_wf.write_text(content.replace(target, '  group: ""', 1), encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn(
            "sync-branches workflow guardrail: .github/workflows/sync-branches.yml must set a non-empty concurrency.group",
            result.stderr,
        )

    def test_fails_when_coderabbit_disables_request_changes_workflow(self) -> None:
        fixture = self._create_repo_fixture()
        config_path = fixture / ".coderabbit.yaml"
        content = config_path.read_text(encoding="utf-8")
        target = "  request_changes_workflow: true"
        self.assertIn(target, content)
        config_path.write_text(
            content.replace(target, "  request_changes_workflow: false", 1),
            encoding="utf-8",
        )

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn(".coderabbit.yaml: reviews.request_changes_workflow must be true", result.stderr)

    def test_fails_when_pre_push_omits_ancestry_check(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=(".githooks",))
        hook_path = fixture / ".githooks/pre-push"
        content = hook_path.read_text(encoding="utf-8")
        target = "git merge-base --is-ancestor"
        self.assertIn(target, content)
        hook_path.write_text(content.replace(target, "true", 1), encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn(
            ".githooks/pre-push: must enforce non-fast-forward ancestry checks with git merge-base --is-ancestor",
            result.stderr,
        )

    def test_fails_when_main_protection_omits_merge_queue_rule(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=(".github",))
        ruleset_path = fixture / ".github/rulesets/main-protection.json"
        ruleset = json.loads(ruleset_path.read_text(encoding="utf-8"))
        ruleset["rules"] = [rule for rule in ruleset["rules"] if rule.get("type") != "merge_queue"]
        ruleset_path.write_text(json.dumps(ruleset, indent=2) + "\n", encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('main-protection.json: missing required rule "merge_queue"', result.stderr)

    def test_fails_when_merge_queue_parameters_mismatch(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=(".github",))
        ruleset_path = fixture / ".github/rulesets/main-protection.json"
        ruleset = json.loads(ruleset_path.read_text(encoding="utf-8"))
        for rule in ruleset["rules"]:
            if rule.get("type") == "merge_queue":
                rule["parameters"]["grouping_strategy"] = "HEADGREEN"
                rule["parameters"]["merge_method"] = "SQUASH"
                rule["parameters"]["check_response_timeout_minutes"] = 30
        ruleset_path.write_text(json.dumps(ruleset, indent=2) + "\n", encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("merge_queue.grouping_strategy", result.stderr)
        self.assertIn("merge_queue.merge_method", result.stderr)
        self.assertIn("merge_queue.check_response_timeout_minutes", result.stderr)

    def test_fails_when_android_manifest_has_duplicate_attributes(self) -> None:
        fixture = self._create_repo_fixture()
        manifest_path = fixture / "app/src/main/AndroidManifest.xml"
        content = manifest_path.read_text(encoding="utf-8")
        target = '        android:enableOnBackInvokedCallback="true"\n'
        replacement = (
            '        android:enableOnBackInvokedCallback="true"\n'
            '        android:enableOnBackInvokedCallback="true"\n'
        )
        self.assertIn(target, content)
        manifest_path.write_text(content.replace(target, replacement, 1), encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("app/src/main/AndroidManifest.xml is not well-formed XML", result.stderr)
        self.assertIn("duplicate attribute", result.stderr)

    def test_fails_when_android_manifest_is_missing(self) -> None:
        fixture = self._create_repo_fixture()
        (fixture / "app/src/main/AndroidManifest.xml").unlink()

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("required file 'app/src/main/AndroidManifest.xml' is missing", result.stderr)

    def test_fails_when_new_test_reads_kt_source_via_read_text(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=("app/src/test/kotlin",))
        new_test = fixture / "app/src/test/kotlin/app/linkpoint/viewer/ui/NewBrittleSourceTest.kt"
        new_test.write_text(
            'package app.linkpoint.viewer.ui\n'
            'import java.io.File\n'
            'class NewBrittleSourceTest {\n'
            '    fun check() { File("src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt").readText() }\n'
            '}\n',
            encoding="utf-8",
        )

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("unlisted .kt source-scraping test", result.stderr)
        self.assertIn("NewBrittleSourceTest.kt", result.stderr)
        self.assertIn("CoreScreensComposeRobolectricTest.kt", result.stderr)

    def test_fails_when_new_core_test_reads_kt_source_via_read_text(self) -> None:
        # The source-scraping ratchet covers every module test source set,
        # not just app/src/test: an unlisted core scraper must be rejected.
        fixture = self._create_repo_fixture()
        new_test = (
            fixture
            / "core/src/test/kotlin/app/linkpoint/core/NewBrittleCoreSourceTest.kt"
        )
        new_test.parent.mkdir(parents=True, exist_ok=True)
        new_test.write_text(
            "package app.linkpoint.core\n"
            "import java.io.File\n"
            "class NewBrittleCoreSourceTest {\n"
            '    fun check() { File("src/main/kotlin/app/linkpoint/core/ViewerSession.kt").readText() }\n'
            "}\n",
            encoding="utf-8",
        )

        result = subprocess.run(
            [
                str(fixture / "tools/ci/check_source_scraping_tests.py"),
                "--repo-root",
                str(fixture),
            ],
            cwd=fixture,
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("unlisted .kt source-scraping test", result.stderr)
        self.assertIn("NewBrittleCoreSourceTest.kt", result.stderr)

    def test_fails_when_new_test_reads_kt_source_via_read_lines(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=("app/src/test/kotlin",))
        new_test = fixture / "app/src/test/kotlin/app/linkpoint/viewer/ui/NewReadLinesSourceTest.kt"
        new_test.write_text(
            'package app.linkpoint.viewer.ui\n'
            'import java.io.File\n'
            'class NewReadLinesSourceTest {\n'
            '    fun check() { File("src/main/kotlin/app/linkpoint/viewer/ui/Root.kt").readLines() }\n'
            '}\n',
            encoding="utf-8",
        )

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("unlisted .kt source-scraping test", result.stderr)
        self.assertIn("NewReadLinesSourceTest.kt", result.stderr)

    def test_fails_when_allowlisted_test_exceeds_scraping_ceiling(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=("app/src/test/kotlin", "tools/ci"))
        rel_path = "app/src/test/kotlin/app/linkpoint/viewer/ui/SyntheticAllowlistedScraperTest.kt"
        allowlist = fixture / "tools/ci/source_scraping_test_allowlist.txt"
        allowlist.write_text(
            allowlist.read_text(encoding="utf-8") + f"{rel_path} 2\n",
            encoding="utf-8",
        )
        target_test = fixture / rel_path
        target_test.parent.mkdir(parents=True, exist_ok=True)
        target_test.write_text(
            'package app.linkpoint.viewer.ui\n'
            'import java.io.File\n'
            'class SyntheticAllowlistedScraperTest {\n'
            '    fun check() {\n'
            '        val src = File("src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt").readText()\n'
            '        src.contains("WorldScreen")\n'
            '    }\n'
            '    // Extra scraping check\n'
            '    fun extra() { "".contains("x") }\n'
            '}\n',
            encoding="utf-8",
        )

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("increased scraping checks from ceiling", result.stderr)
        self.assertIn(rel_path, result.stderr)

    def test_fails_when_allowlisted_test_no_longer_reads_kt_source(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=("app/src/test/kotlin", "tools/ci"))
        rel_path = "app/src/test/kotlin/app/linkpoint/viewer/ui/SyntheticAllowlistedScraperTest.kt"
        allowlist = fixture / "tools/ci/source_scraping_test_allowlist.txt"
        allowlist.write_text(
            allowlist.read_text(encoding="utf-8") + f"{rel_path} 2\n",
            encoding="utf-8",
        )
        target_test = fixture / rel_path
        target_test.parent.mkdir(parents=True, exist_ok=True)
        target_test.write_text(
            "package app.linkpoint.viewer\nclass MigratedTest { fun ok() {} }\n",
            encoding="utf-8",
        )

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("stale allowlist entry", result.stderr)
        self.assertIn(rel_path, result.stderr)

    def test_passes_when_new_test_reads_non_kotlin_assets_only(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=("app/src/test/kotlin",))
        new_test = fixture / "app/src/test/kotlin/app/linkpoint/viewer/ui/XmlAndShaderAssetTest.kt"
        new_test.write_text(
            'package app.linkpoint.viewer.ui\n'
            'import java.io.File\n'
            'import java.nio.file.Files\n'
            'class XmlAndShaderAssetTest {\n'
            '    fun check() {\n'
            '        File("src/main/res/values/strings.xml").readText()\n'
            '        File("build.gradle.kts").readLines()\n'
            '        Files.readString(File(".github/workflows/publish.yml").toPath())\n'
            '        File("materials/lit.mat").readText()\n'
            '    }\n'
            '}\n',
            encoding="utf-8",
        )

        result = self._run_guardrails(fixture)
        self.assertEqual(
            result.returncode,
            0,
            msg=f"Expected exit code 0.\nstdout:\n{result.stdout}\nstderr:\n{result.stderr}",
        )

    def test_fails_when_new_test_reads_kt_source_via_java_nio_or_streaming_reads(self) -> None:
        cases = [
            ("FilesReadAllLinesTest.kt", 'Files.readAllLines(File("src/main/kotlin/app/linkpoint/viewer/ui/Root.kt").toPath())'),
            ("FilesReadStringTest.kt", 'Files.readString(File("src/main/kotlin/app/linkpoint/viewer/ui/Root.kt").toPath())'),
            ("FilesLinesTest.kt", 'Files.lines(File("src/main/kotlin/app/linkpoint/viewer/ui/Root.kt").toPath())'),
            ("FilesReadAllBytesTest.kt", 'Files.readAllBytes(File("src/main/kotlin/app/linkpoint/viewer/ui/Root.kt").toPath())'),
            ("UseLinesBraceTest.kt", 'File("src/main/kotlin/app/linkpoint/viewer/ui/Root.kt").useLines { it.toList() }'),
            ("UseLinesParenTest.kt", 'File("src/main/kotlin/app/linkpoint/viewer/ui/Root.kt").useLines(Charsets.UTF_8) { it.toList() }'),
            ("ForEachLineBraceTest.kt", 'File("src/main/kotlin/app/linkpoint/viewer/ui/Root.kt").forEachLine { }'),
            ("ForEachLineParenTest.kt", 'File("src/main/kotlin/app/linkpoint/viewer/ui/Root.kt").forEachLine(Charsets.UTF_8) { }'),
        ]
        for filename, read_expr in cases:
            with self.subTest(filename=filename):
                fixture = self._create_repo_fixture(writable_dirs=("app/src/test/kotlin",))
                new_test = fixture / "app/src/test/kotlin/app/linkpoint/viewer/ui" / filename
                new_test.write_text(
                    "package app.linkpoint.viewer.ui\n"
                    "import java.io.File\n"
                    "import java.nio.file.Files\n"
                    f"class SyntheticTest {{ fun check() {{ {read_expr} }} }}\n",
                    encoding="utf-8",
                )

                result = self._run_guardrails(fixture)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn("unlisted .kt source-scraping test", result.stderr)
                self.assertIn(filename, result.stderr)

    def test_fails_when_kotlin_source_invariant_is_violated(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=("app/src/main/kotlin",))
        bad_ui = fixture / "app/src/main/kotlin/app/linkpoint/viewer/ui/SyntheticBadModal.kt"
        bad_ui.write_text(
            "package app.linkpoint.viewer.ui\n"
            "import androidx.compose.ui.window.Dialog\n"
            "fun SyntheticBadModal() { Dialog(onDismissRequest = {}) {} }\n",
            encoding="utf-8",
        )

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("check_kotlin_source_invariants error:", result.stderr)
        self.assertIn("SyntheticBadModal.kt", result.stderr)

    def test_fails_when_ruleset_drift_workflow_is_missing(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=(".github",))
        (fixture / ".github/workflows/ruleset-drift-check.yml").unlink()

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("ruleset-drift-check.yml: file not found", result.stderr)

    def test_fails_when_ruleset_drift_workflow_omits_schedule_or_verify(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=(".github",))
        wf_path = fixture / ".github/workflows/ruleset-drift-check.yml"
        content = wf_path.read_text(encoding="utf-8")
        content = content.replace("  schedule:\n    - cron: '0 */6 * * *'\n", "", 1)
        content = content.replace("--verify", "--dry-run")
        wf_path.write_text(content, encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("ruleset-drift-check.yml: must declare schedule trigger", result.stderr)
        self.assertIn(
            "ruleset-drift-check.yml: must invoke tools/ci/apply_main_ruleset.sh with --verify",
            result.stderr,
        )

    def test_passes_with_synced_docs_and_guardrail_parity(self) -> None:
        fixture = self._create_repo_fixture()
        agents_text = (fixture / "AGENTS.md").read_text(encoding="utf-8")
        auto_publish_text = (fixture / "docs/AUTO-PUBLISH.md").read_text(encoding="utf-8")
        self.assertIn(":app:assembleDebugAndroidTest", agents_text)
        self.assertIn(":app:pixel6Api34AtdDebugAndroidTest", agents_text)
        self.assertIn(":app:assembleDebugAndroidTest", auto_publish_text)
        self.assertIn("verify / Verify Gate", auto_publish_text)
        self.assertIn("verify / Android App Instrumentation & JNI Tests", auto_publish_text)

        result = self._run_guardrails(fixture)
        self.assertEqual(
            result.returncode,
            0,
            msg=f"Expected exit code 0.\nstdout:\n{result.stdout}\nstderr:\n{result.stderr}",
        )

    def test_fails_when_agents_md_refresh_command_omits_android_test_task(self) -> None:
        fixture = self._create_repo_fixture()
        agents_path = fixture / "AGENTS.md"
        content = agents_path.read_text(encoding="utf-8")
        target = ":app:assembleRelease :app:assembleDebugAndroidTest --write-verification-metadata"
        replacement = ":app:assembleRelease --write-verification-metadata"
        self.assertIn(target, content)
        agents_path.write_text(content.replace(target, replacement, 1), encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn(
            "AGENTS.md: local --write-verification-metadata command must include :app:assembleDebugAndroidTest",
            result.stderr,
        )

    def test_fails_when_auto_publish_refresh_command_omits_android_test_task(self) -> None:
        fixture = self._create_repo_fixture()
        doc_path = fixture / "docs/AUTO-PUBLISH.md"
        content = doc_path.read_text(encoding="utf-8")
        target = ":app:assembleRelease :app:assembleDebugAndroidTest --write-verification-metadata"
        replacement = ":app:assembleRelease --write-verification-metadata"
        self.assertIn(target, content)
        doc_path.write_text(content.replace(target, replacement, 1), encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn(
            "docs/AUTO-PUBLISH.md: local --write-verification-metadata command must include :app:assembleDebugAndroidTest",
            result.stderr,
        )

    def test_fails_when_docs_refresh_command_omits_core_benchmark_or_live_compile_tasks(self) -> None:
        for rel_path in ("AGENTS.md", "docs/AUTO-PUBLISH.md"):
            for task in (":core:compileBenchmarkTestKotlin", ":core:compileLiveTestKotlin"):
                with self.subTest(file=rel_path, task=task):
                    fixture = self._create_repo_fixture()
                    doc_path = fixture / rel_path
                    content = doc_path.read_text(encoding="utf-8")
                    target = f" {task} "
                    idx = content.index("--write-verification-metadata")
                    line_start = content.rfind("\n", 0, idx) + 1
                    line_end = content.find("\n", idx)
                    if line_end == -1:
                        line_end = len(content)
                    refresh_line = content[line_start:line_end]
                    self.assertIn(target, refresh_line)
                    updated_line = refresh_line.replace(target, " ", 1)
                    doc_path.write_text(
                        content[:line_start] + updated_line + content[line_end:],
                        encoding="utf-8",
                    )

                    result = self._run_guardrails(fixture)
                    self.assertNotEqual(result.returncode, 0)
                    self.assertIn(
                        f"{rel_path}: local --write-verification-metadata command must include {task}",
                        result.stderr,
                    )

    def test_fails_when_agents_md_omits_managed_device_command(self) -> None:
        fixture = self._create_repo_fixture()
        agents_path = fixture / "AGENTS.md"
        content = agents_path.read_text(encoding="utf-8")
        target = ":app:pixel6Api34AtdDebugAndroidTest"
        self.assertIn(target, content)
        agents_path.write_text(content.replace(target, ":app:testDebugUnitTest"), encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn(
            "AGENTS.md: must document local :app:pixel6Api34AtdDebugAndroidTest instrumentation command",
            result.stderr,
        )

    def test_fails_when_auto_publish_omits_required_status_check(self) -> None:
        fixture = self._create_repo_fixture()
        doc_path = fixture / "docs/AUTO-PUBLISH.md"
        content = doc_path.read_text(encoding="utf-8")
        target = "verify / Verify Gate"
        self.assertIn(target, content)
        doc_path.write_text(content.replace(target, "verify / Omitted Check"), encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn(
            'docs/AUTO-PUBLISH.md: missing required status check "verify / Verify Gate"',
            result.stderr,
        )

    def test_fails_when_agents_md_check_release_builds_mismatches_gradle(self) -> None:
        fixture = self._create_repo_fixture()
        agents_path = fixture / "AGENTS.md"
        content = agents_path.read_text(encoding="utf-8")
        target = "checkReleaseBuilds = true"
        self.assertIn(target, content)
        agents_path.write_text(
            content.replace(target, "checkReleaseBuilds = false", 1),
            encoding="utf-8",
        )

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn(
            "AGENTS.md: must document checkReleaseBuilds = true matching app/build.gradle.kts",
            result.stderr,
        )

    def test_fails_when_auto_publish_app_build_command_includes_stale_assemble_debug(self) -> None:
        fixture = self._create_repo_fixture()
        doc_path = fixture / "docs/AUTO-PUBLISH.md"
        content = doc_path.read_text(encoding="utf-8")
        target = "./gradlew :app:checkReleaseAarMetadata :app:assembleRelease"
        replacement = "./gradlew :app:checkReleaseAarMetadata :app:assembleDebug :app:assembleRelease"
        self.assertIn(target, content)
        doc_path.write_text(content.replace(target, replacement, 1), encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn(
            'docs/AUTO-PUBLISH.md: Gradle tasks for "verify / Android App Debug & Release APKs"',
            result.stderr,
        )
        self.assertIn("must match reusable-verify.yml job app-build", result.stderr)

    def test_fails_when_non_lint_build_jobs_upload_lint_results(self) -> None:
        fixture = self._create_repo_fixture()
        for rel_path in ("app/build.gradle.kts", "AGENTS.md"):
            path = fixture / rel_path
            content = path.read_text(encoding="utf-8")
            self.assertIn("checkReleaseBuilds = true", content)
            path.write_text(
                content.replace("checkReleaseBuilds = true", "checkReleaseBuilds = false", 1),
                encoding="utf-8",
            )

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        for expected_prefix in (
            "reusable-verify.yml (job app-build",
            "publish.yml (job build",
        ):
            with self.subTest(expected_prefix=expected_prefix):
                self.assertIn(expected_prefix, result.stderr)
        self.assertIn(
            "non-lint build job must not upload app/build/reports/lint-results-*.* when app/build.gradle.kts sets checkReleaseBuilds = false",
            result.stderr,
        )

    def test_fails_when_docs_claim_push_triggered_publishing(self) -> None:
        cases = (
            (
                "AGENTS.md",
                "code pushes to `main` are verified and published once by `.github/workflows/publish.yml`.",
            ),
            (
                "docs/AUTO-PUBLISH.md",
                "**Trigger** — every push to `main` that changes code or build files.",
            ),
            (
                "README.md",
                "This repo publishes itself: every code push to `main` is tested, built, and released automatically.",
            ),
        )
        for rel_path, stale_claim in cases:
            with self.subTest(doc=rel_path):
                fixture = self._create_repo_fixture()
                doc_path = fixture / rel_path
                content = doc_path.read_text(encoding="utf-8")
                doc_path.write_text(content + f"\n{stale_claim}\n", encoding="utf-8")

                result = self._run_guardrails(fixture)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn(
                    f"{rel_path}: claims push-triggered publishing to main, but .github/workflows/publish.yml has no push trigger",
                    result.stderr,
                )

    def test_fails_when_res_xml_is_malformed(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=("app/src/main/res",))
        res_xml = sorted((fixture / "app/src/main/res").rglob("*.xml"))[0]
        rel = res_xml.relative_to(fixture).as_posix()
        res_xml.write_text("<resources><string name=\"broken\">unclosed</resources>\n", encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn(f"{rel} is not well-formed XML", result.stderr)
        self.assertIn("line 1, column", result.stderr)

    def test_fails_when_verification_metadata_xml_is_malformed(self) -> None:
        fixture = self._create_repo_fixture()
        metadata_path = fixture / "gradle/verification-metadata.xml"
        metadata_path.write_text("<verification-metadata><unclosed></verification-metadata>\n", encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("gradle/verification-metadata.xml is not well-formed XML", result.stderr)
        self.assertIn("line 1, column", result.stderr)

    def test_fails_when_required_xml_paths_are_missing(self) -> None:
        with self.subTest(missing="gradle/verification-metadata.xml"):
            fixture = self._create_repo_fixture()
            (fixture / "gradle/verification-metadata.xml").unlink()

            result = self._run_guardrails(fixture)
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("required file 'gradle/verification-metadata.xml' is missing", result.stderr)

        with self.subTest(missing="app/src/main/res"):
            fixture = self._create_repo_fixture(writable_dirs=("app/src/main/res",))
            shutil.rmtree(fixture / "app/src/main/res")

            result = self._run_guardrails(fixture)
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("required directory 'app/src/main/res' is missing", result.stderr)

    def test_validates_wear_xml_when_wear_module_exists_and_skips_when_absent(self) -> None:
        with self.subTest(case="malformed_wear_manifest"):
            fixture = self._create_repo_fixture()
            wear_manifest = fixture / "wear/src/main/AndroidManifest.xml"
            wear_manifest.write_text("<manifest><unclosed></manifest>\n", encoding="utf-8")

            result = self._run_guardrails(fixture)
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("wear/src/main/AndroidManifest.xml is not well-formed XML", result.stderr)
            self.assertIn("line 1, column", result.stderr)

        with self.subTest(case="malformed_wear_res_xml"):
            fixture = self._create_repo_fixture(writable_dirs=("wear/src/main/res",))
            wear_res_xml = fixture / "wear/src/main/res/values/strings.xml"
            wear_res_xml.write_text('<resources><string name="broken">unclosed</resources>\n', encoding="utf-8")

            result = self._run_guardrails(fixture)
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("wear/src/main/res/values/strings.xml is not well-formed XML", result.stderr)
            self.assertIn("line 1, column", result.stderr)

        with self.subTest(case="missing_wear_manifest"):
            fixture = self._create_repo_fixture()
            (fixture / "wear/src/main/AndroidManifest.xml").unlink()

            result = self._run_guardrails(fixture)
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("required file 'wear/src/main/AndroidManifest.xml' is missing", result.stderr)

        with self.subTest(case="missing_wear_res"):
            fixture = self._create_repo_fixture(writable_dirs=("wear/src/main/res",))
            shutil.rmtree(fixture / "wear/src/main/res")

            result = self._run_guardrails(fixture)
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("required directory 'wear/src/main/res' is missing", result.stderr)

        with self.subTest(case="skips_wear_xml_when_wear_build_file_absent"):
            fixture = self._create_repo_fixture(writable_dirs=("wear/src/main/res",))
            (fixture / "wear/build.gradle.kts").unlink()
            (fixture / "wear/src/main/AndroidManifest.xml").unlink()
            shutil.rmtree(fixture / "wear/src/main/res")

            result = self._run_guardrails(fixture)
            self.assertEqual(
                result.returncode,
                0,
                msg=f"Expected exit code 0 when wear/build.gradle.kts is absent.\nstdout:\n{result.stdout}\nstderr:\n{result.stderr}",
            )

    def test_reports_all_malformed_xml_files_in_sorted_order(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=("app/src/main/res",))
        manifest_path = fixture / "app/src/main/AndroidManifest.xml"
        res_xml = sorted((fixture / "app/src/main/res").rglob("*.xml"))[0]
        res_rel = res_xml.relative_to(fixture).as_posix()
        metadata_path = fixture / "gradle/verification-metadata.xml"

        manifest_path.write_text("<manifest><unclosed></manifest>\n", encoding="utf-8")
        res_xml.write_text("<resources><unclosed></resources>\n", encoding="utf-8")
        metadata_path.write_text("<verification-metadata><unclosed></verification-metadata>\n", encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        manifest_idx = result.stderr.find("app/src/main/AndroidManifest.xml is not well-formed XML")
        res_idx = result.stderr.find(f"{res_rel} is not well-formed XML")
        metadata_idx = result.stderr.find("gradle/verification-metadata.xml is not well-formed XML")
        self.assertNotEqual(manifest_idx, -1, msg=result.stderr)
        self.assertNotEqual(res_idx, -1, msg=result.stderr)
        self.assertNotEqual(metadata_idx, -1, msg=result.stderr)
        self.assertLess(manifest_idx, res_idx)
        self.assertLess(res_idx, metadata_idx)

    def test_fails_with_clear_error_when_python3_is_missing(self) -> None:
        fixture = self._create_repo_fixture()
        fake_bin = Path(self.enterContext(tempfile.TemporaryDirectory()))
        for tool in ("awk", "bash", "dirname", "env", "git", "sed", "sha256sum", "shasum", "tail", "tr"):
            resolved = shutil.which(tool)
            if resolved:
                (fake_bin / tool).symlink_to(resolved)

        env = dict(os.environ)
        env["PATH"] = str(fake_bin)
        result = subprocess.run(
            ["/bin/bash", str(fixture / "tools/ci/check_repo_guardrails.sh")],
            cwd=fixture,
            env=env,
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("python3 is required to validate XML files", result.stderr)

    def test_fails_when_pre_commit_or_agents_md_omits_required_local_checks(self) -> None:
        required_checks = (
            "python3 -m unittest discover -s tools/ci",
            "python3 -m unittest discover -s tools/opensim",
        )
        for rel_path in (".githooks/pre-commit", "AGENTS.md"):
            for check in required_checks:
                with self.subTest(file=rel_path, check=check):
                    writable_dirs = (".githooks",) if rel_path.startswith(".githooks/") else ()
                    fixture = self._create_repo_fixture(writable_dirs=writable_dirs)
                    target_path = fixture / rel_path
                    content = target_path.read_text(encoding="utf-8")
                    self.assertIn(check, content)
                    target_path.write_text(content.replace(check, "REMOVED_CHECK"), encoding="utf-8")

                    result = self._run_guardrails(fixture)
                    self.assertNotEqual(result.returncode, 0)
                    self.assertIn(
                        f'{rel_path}: missing required local check "{check}"',
                        result.stderr,
                    )

    def test_fails_when_pre_commit_or_agents_md_or_ci_omits_native_texcomp_task(self) -> None:
        cases = (
            (
                ".githooks/pre-commit",
                (".githooks",),
                '.githooks/pre-commit: missing required CI task ":app:testNativeTexcomp"',
            ),
            (
                "AGENTS.md",
                (),
                'AGENTS.md: missing required CI task ":app:testNativeTexcomp"',
            ),
            (
                ".github/workflows/reusable-verify.yml",
                (".github",),
                'reusable-verify.yml: expected active CI task ":app:testNativeTexcomp" not found in workflow steps',
            ),
        )
        for rel_path, writable_dirs, expected_error in cases:
            with self.subTest(file=rel_path):
                fixture = self._create_repo_fixture(writable_dirs=writable_dirs)
                target_path = fixture / rel_path
                content = target_path.read_text(encoding="utf-8")
                self.assertIn(":app:testNativeTexcomp", content)
                target_path.write_text(
                    content.replace(":app:testNativeTexcomp", "REMOVED_TASK"),
                    encoding="utf-8",
                )

                result = self._run_guardrails(fixture)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn(expected_error, result.stderr)

    def test_fails_when_pre_commit_or_agents_md_or_ci_omits_native_j2k_task(self) -> None:
        cases = (
            (
                ".githooks/pre-commit",
                (".githooks",),
                '.githooks/pre-commit: missing required CI task ":app:testNativeJ2k"',
            ),
            (
                "AGENTS.md",
                (),
                'AGENTS.md: missing required CI task ":app:testNativeJ2k"',
            ),
            (
                ".github/workflows/reusable-verify.yml",
                (".github",),
                'reusable-verify.yml: expected active CI task ":app:testNativeJ2k" not found in workflow steps',
            ),
        )
        for rel_path, writable_dirs, expected_error in cases:
            with self.subTest(file=rel_path):
                fixture = self._create_repo_fixture(writable_dirs=writable_dirs)
                target_path = fixture / rel_path
                content = target_path.read_text(encoding="utf-8")
                self.assertIn(":app:testNativeJ2k", content)
                target_path.write_text(
                    content.replace(":app:testNativeJ2k", "REMOVED_TASK"),
                    encoding="utf-8",
                )

                result = self._run_guardrails(fixture)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn(expected_error, result.stderr)

    def test_fails_when_pre_commit_or_agents_md_or_ci_omits_native_vorbis_task(self) -> None:
        cases = (
            (
                ".githooks/pre-commit",
                (".githooks",),
                '.githooks/pre-commit: missing required CI task ":app:testNativeVorbis"',
            ),
            (
                "AGENTS.md",
                (),
                'AGENTS.md: missing required CI task ":app:testNativeVorbis"',
            ),
            (
                ".github/workflows/reusable-verify.yml",
                (".github",),
                'reusable-verify.yml: expected active CI task ":app:testNativeVorbis" not found in workflow steps',
            ),
        )
        for rel_path, writable_dirs, expected_error in cases:
            with self.subTest(file=rel_path):
                fixture = self._create_repo_fixture(writable_dirs=writable_dirs)
                target_path = fixture / rel_path
                content = target_path.read_text(encoding="utf-8")
                self.assertIn(":app:testNativeVorbis", content)
                target_path.write_text(
                    content.replace(":app:testNativeVorbis", "REMOVED_TASK"),
                    encoding="utf-8",
                )

                result = self._run_guardrails(fixture)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn(expected_error, result.stderr)

    def test_fails_when_pre_commit_or_agents_md_or_ci_omits_android_test_compile_task(self) -> None:
        cases = (
            (
                ".githooks/pre-commit",
                (".githooks",),
                '.githooks/pre-commit: missing required CI task ":app:compileDebugAndroidTestKotlin"',
            ),
            (
                "AGENTS.md",
                (),
                'AGENTS.md: missing required CI task ":app:compileDebugAndroidTestKotlin"',
            ),
            (
                ".github/workflows/reusable-verify.yml",
                (".github",),
                'reusable-verify.yml: expected active CI task ":app:compileDebugAndroidTestKotlin" not found in workflow steps',
            ),
        )
        for rel_path, writable_dirs, expected_error in cases:
            with self.subTest(file=rel_path):
                fixture = self._create_repo_fixture(writable_dirs=writable_dirs)
                target_path = fixture / rel_path
                content = target_path.read_text(encoding="utf-8")
                self.assertIn(":app:compileDebugAndroidTestKotlin", content)
                target_path.write_text(
                    content.replace(":app:compileDebugAndroidTestKotlin", "REMOVED_TASK"),
                    encoding="utf-8",
                )

                result = self._run_guardrails(fixture)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn(expected_error, result.stderr)

    def test_fails_when_pre_commit_or_agents_md_or_ci_omits_core_benchmark_or_live_compile_task(self) -> None:
        for task in (":core:compileBenchmarkTestKotlin", ":core:compileLiveTestKotlin"):
            cases = (
                (
                    ".githooks/pre-commit",
                    (".githooks",),
                    f'.githooks/pre-commit: missing required CI task "{task}"',
                ),
                (
                    "AGENTS.md",
                    (),
                    f'AGENTS.md: missing required CI task "{task}"',
                ),
                (
                    ".github/workflows/reusable-verify.yml",
                    (".github",),
                    f'reusable-verify.yml: expected active CI task "{task}" not found in workflow steps',
                ),
            )
            for rel_path, writable_dirs, expected_error in cases:
                with self.subTest(file=rel_path, task=task):
                    fixture = self._create_repo_fixture(writable_dirs=writable_dirs)
                    target_path = fixture / rel_path
                    content = target_path.read_text(encoding="utf-8")
                    self.assertIn(task, content)
                    target_path.write_text(
                        content.replace(task, "REMOVED_TASK"),
                        encoding="utf-8",
                    )

                    result = self._run_guardrails(fixture)
                    self.assertNotEqual(result.returncode, 0)
                    self.assertIn(expected_error, result.stderr)

    def test_fails_when_pre_commit_or_agents_md_or_ci_omits_core_settings_test_task(self) -> None:
        task = ":core:settingsTest"
        cases = (
            (
                ".githooks/pre-commit",
                (".githooks",),
                f'.githooks/pre-commit: missing required CI task "{task}"',
            ),
            (
                "AGENTS.md",
                (),
                f'AGENTS.md: missing required CI task "{task}"',
            ),
            (
                ".github/workflows/reusable-verify.yml",
                (".github",),
                f'reusable-verify.yml: expected active CI task "{task}" not found in workflow steps',
            ),
        )
        for rel_path, writable_dirs, expected_error in cases:
            with self.subTest(file=rel_path, task=task):
                fixture = self._create_repo_fixture(writable_dirs=writable_dirs)
                target_path = fixture / rel_path
                content = target_path.read_text(encoding="utf-8")
                self.assertIn(task, content)
                target_path.write_text(
                    content.replace(task, "REMOVED_TASK"),
                    encoding="utf-8",
                )

                result = self._run_guardrails(fixture)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn(expected_error, result.stderr)

    def test_fails_when_pre_commit_or_agents_md_omits_wear_local_tasks(self) -> None:
        wear_tasks = (
            ":wear:testDebugUnitTest",
            ":wear:checkDebugAarMetadata",
            ":wear:checkReleaseAarMetadata",
            ":wear:lintDebug",
            ":wear:lintRelease",
        )
        for task in wear_tasks:
            for rel_path, writable_dirs in (
                (".githooks/pre-commit", (".githooks",)),
                ("AGENTS.md", ()),
            ):
                with self.subTest(file=rel_path, task=task):
                    fixture = self._create_repo_fixture(writable_dirs=writable_dirs)
                    target_path = fixture / rel_path
                    content = target_path.read_text(encoding="utf-8")
                    self.assertIn(task, content)
                    target_path.write_text(
                        content.replace(task, "REMOVED_WEAR_TASK"),
                        encoding="utf-8",
                    )

                    result = self._run_guardrails(fixture)
                    self.assertNotEqual(result.returncode, 0)
                    self.assertIn(
                        f'{rel_path}: missing required Wear local task "{task}"',
                        result.stderr,
                    )

    def test_fails_when_pre_commit_uses_gnu_grep_p(self) -> None:
        for forbidden_line in (
            "if grep -qUaP '\\xef\\xbf\\xbd\\xef\\xbf\\xbd' foo; then exit 1; fi",
            "if grep -Pqa 'foo' bar; then exit 1; fi",
            "if grep --perl-regexp 'foo' bar; then exit 1; fi",
        ):
            with self.subTest(line=forbidden_line):
                fixture = self._create_repo_fixture(writable_dirs=(".githooks",))
                hook_path = fixture / ".githooks/pre-commit"
                content = hook_path.read_text(encoding="utf-8")
                hook_path.write_text(content + f"\n{forbidden_line}\n", encoding="utf-8")

                result = self._run_guardrails(fixture)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn(
                    ".githooks/pre-commit: must not use non-portable GNU grep -P / --perl-regexp flags",
                    result.stderr,
                )

    def test_no_r8_guardrail_ignores_comments_in_gradle_scripts(self) -> None:
        fixture = self._create_repo_fixture()
        gradle_path = fixture / "app/build.gradle.kts"
        content = gradle_path.read_text(encoding="utf-8")
        comment_probe = (
            "\n// Policy reminder: never set isMinifyEnabled = true or isShrinkResources = true\n"
            "/* Do not add proguardFiles(\"proguard-rules.pro\") or testProguardFile(\"test.pro\") "
            "or minifiedDebug */\n"
        )
        gradle_path.write_text(content + comment_probe, encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertEqual(
            result.returncode,
            0,
            msg=f"Expected comments mentioning R8/ProGuard to be ignored.\nstdout:\n{result.stdout}\nstderr:\n{result.stderr}",
        )
        self.assertIn("no-R8 policy verified", result.stdout)

    def test_no_r8_guardrail_rejects_r8_and_proguard_in_gradle_scripts(self) -> None:
        cases = (
            ("isMinifyEnabled = true", "isMinifyEnabled = true"),
            ("isShrinkResources = true", "isShrinkResources = true"),
            ('proguardFiles("proguard-rules.pro")', "proguardFiles"),
            ('testProguardFile("proguard-test-rules.pro")', "testProguardFile"),
            ('create("minifiedDebug") {}', "minifiedDebug"),
        )
        for snippet, expected_fragment in cases:
            with self.subTest(snippet=snippet):
                fixture = self._create_repo_fixture()
                gradle_path = fixture / "app/build.gradle.kts"
                content = gradle_path.read_text(encoding="utf-8")
                target = "            isMinifyEnabled = false\n"
                self.assertIn(target, content)
                gradle_path.write_text(
                    content.replace(target, f"{target}            {snippet}\n", 1),
                    encoding="utf-8",
                )

                result = self._run_guardrails(fixture)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn("app/build.gradle.kts:", result.stderr)
                self.assertIn(expected_fragment, result.stderr)
                self.assertIn("R8 minification and ProGuard rules are prohibited", result.stderr)

    def test_no_r8_guardrail_rejects_pro_files(self) -> None:
        fixture = self._create_repo_fixture()
        pro_path = fixture / "app/proguard-rules.pro"
        pro_path.write_text("-keep class app.linkpoint.** { *; }\n", encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("app/proguard-rules.pro:", result.stderr)
        self.assertIn("R8 minification and ProGuard rules are prohibited", result.stderr)

    def test_no_r8_guardrail_rejects_multiline_settings_and_consumer_proguard_rules(self) -> None:
        cases = (
            ("isMinifyEnabled =\n                true", "isMinifyEnabled = true"),
            ("isMinifyEnabled\n                = true", "isMinifyEnabled = true"),
            ("isShrinkResources =\n                /* comment */\n                true", "isShrinkResources = true"),
            ("setMinifyEnabled(\n                true\n            )", "isMinifyEnabled = true"),
            ('consumerProguardFiles("consumer-rules.txt")', "proguardFiles"),
            ('consumerProguardFile("consumer-single.txt")', "proguardFiles"),
        )
        for snippet, expected_fragment in cases:
            with self.subTest(snippet=snippet):
                fixture = self._create_repo_fixture()
                gradle_path = fixture / "app/build.gradle.kts"
                content = gradle_path.read_text(encoding="utf-8")
                target = "            isMinifyEnabled = false\n"
                self.assertIn(target, content)
                expected_line_no = content[: content.index(target)].count("\n") + 2
                gradle_path.write_text(
                    content.replace(target, f"{target}            {snippet}\n", 1),
                    encoding="utf-8",
                )

                result = self._run_guardrails(fixture)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn(f"app/build.gradle.kts:{expected_line_no}:", result.stderr)
                self.assertIn(expected_fragment, result.stderr)
                self.assertIn("R8 minification and ProGuard rules are prohibited", result.stderr)

    def test_no_r8_guardrail_handles_nested_kotlin_block_comments_and_strings(self) -> None:
        fixture = self._create_repo_fixture()
        gradle_path = fixture / "app/build.gradle.kts"
        content = gradle_path.read_text(encoding="utf-8")
        probe = (
            "\n/* Outer comment\n"
            "   /* Nested Kotlin block comment */\n"
            "   Still commented: isMinifyEnabled = true\n"
            '   consumerProguardFiles("rules.txt")\n'
            "*/\n"
            'val escapedProbe = "escaped \\" /* not a comment"\n'
            'val rawProbe = """/* not a comment // also not */"""\n'
            "/* Unclosed block comment at EOF with isShrinkResources = true\n"
        )
        gradle_path.write_text(content + probe, encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertEqual(
            result.returncode,
            0,
            msg=f"Expected nested block comments and string literals to pass.\nstdout:\n{result.stdout}\nstderr:\n{result.stderr}",
        )
        self.assertIn("no-R8 policy verified", result.stdout)

        # Verify /* inside string literals does not swallow a real violation after the string.
        violation_probe = (
            '\nval escapedProbe = "escaped \\" /* not a comment"\n'
            'val rawProbe = """/* not a comment """\n'
            "isMinifyEnabled = true\n"
        )
        gradle_path.write_text(content + violation_probe, encoding="utf-8")
        result_violation = self._run_guardrails(fixture)
        self.assertNotEqual(result_violation.returncode, 0)
        self.assertIn("isMinifyEnabled = true", result_violation.stderr)

    def test_no_r8_guardrail_rejects_gitignored_pro_files_in_git_checkout(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=FIXTURE_DIRS)
        subprocess.run(["git", "init"], cwd=fixture, check=True, capture_output=True, text=True)
        subprocess.run(["git", "add", "-A"], cwd=fixture, check=True, capture_output=True, text=True)

        (fixture / ".gitignore").write_text("*.pro\n", encoding="utf-8")
        pro_path = fixture / "app/local-ignored.pro"
        pro_path.write_text("-keep class app.linkpoint.** { *; }\n", encoding="utf-8")

        ignore_check = subprocess.run(
            ["git", "check-ignore", "app/local-ignored.pro"],
            cwd=fixture,
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(ignore_check.returncode, 0, msg="Expected app/local-ignored.pro to be gitignored")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("app/local-ignored.pro:", result.stderr)
        self.assertIn("R8 minification and ProGuard rules are prohibited", result.stderr)

    def test_no_r8_guardrail_rejects_r8_audit_and_minified_debug_in_workflows(self) -> None:
        cases = (
            (
                ".github/workflows/publish.yml",
                "      - name: Bad R8 audit\n        run: ./tools/ci/audit_r8_outputs.py\n",
                "audit_r8_outputs.py",
            ),
            (
                ".github/workflows/reusable-verify.yml",
                "      - name: Bad minifiedDebug\n        run: ./gradlew -Plinkpoint.testBuildType=minifiedDebug\n",
                "minifiedDebug",
            ),
        )
        for rel_wf, snippet, expected_fragment in cases:
            with self.subTest(workflow=rel_wf, fragment=expected_fragment):
                fixture = self._create_repo_fixture(writable_dirs=(".github",))
                wf_path = fixture / rel_wf
                content = wf_path.read_text(encoding="utf-8")
                wf_path.write_text(content + "\n" + snippet, encoding="utf-8")

                result = self._run_guardrails(fixture)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn(f"{rel_wf}:", result.stderr)
                self.assertIn(expected_fragment, result.stderr)
                self.assertIn("R8 minification and ProGuard rules are prohibited", result.stderr)

    def test_no_r8_guardrail_rejects_postprocessing_flags_and_allows_false_or_comments(self) -> None:
        positive_cases = (
            "isRemoveUnusedCode = true",
            "isObfuscate = true",
            "isRemoveUnusedResources = true",
            "isOptimizeCode = true",
            "removeUnusedCode true",
            "obfuscate true",
            "removeUnusedResources true",
            "optimizeCode true",
            "isObfuscate =\n                true",
            "isRemoveUnusedCode\n                = true",
            "isOptimizeCode =\n                /* comment */\n                true",
            "setObfuscate(\n                true\n            )",
        )
        for snippet in positive_cases:
            with self.subTest(positive=snippet):
                fixture = self._create_repo_fixture()
                gradle_path = fixture / "app/build.gradle.kts"
                content = gradle_path.read_text(encoding="utf-8")
                target = "            isMinifyEnabled = false\n"
                self.assertIn(target, content)
                gradle_path.write_text(
                    content.replace(target, f"{target}            {snippet}\n", 1),
                    encoding="utf-8",
                )

                result = self._run_guardrails(fixture)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn("app/build.gradle.kts:", result.stderr)
                self.assertIn("postprocessing", result.stderr)
                self.assertIn("R8 minification and ProGuard rules are prohibited", result.stderr)

        fixture = self._create_repo_fixture()
        gradle_path = fixture / "app/build.gradle.kts"
        content = gradle_path.read_text(encoding="utf-8")
        safe_probe = (
            "\n// Never set isObfuscate = true or isRemoveUnusedCode = true\n"
            "/* removeUnusedResources = true; optimizeCode = true */\n"
            "val postprocessingFalse = \"\"\"\n"
            "    isRemoveUnusedCode = false\n"
            "    isObfuscate = false\n"
            "    isRemoveUnusedResources = false\n"
            "    isOptimizeCode = false\n"
            "    removeUnusedCode false\n"
            "    obfuscate false\n"
            "    removeUnusedResources false\n"
            "    optimizeCode false\n"
            "\"\"\"\n"
        )
        gradle_path.write_text(content + safe_probe, encoding="utf-8")
        result = self._run_guardrails(fixture)
        self.assertEqual(
            result.returncode,
            0,
            msg=f"Expected false/commented postprocessing flags to pass.\nstdout:\n{result.stdout}\nstderr:\n{result.stderr}",
        )
        self.assertIn("no-R8 policy verified", result.stdout)

    def test_no_r8_guardrail_rejects_standalone_get_default_proguard_file(self) -> None:
        positive_cases = (
            'val rules = getDefaultProguardFile("proguard-android-optimize.txt")',
            'val rules = getDefaultProguardFile(\n                "proguard-android.txt"\n            )',
        )
        for snippet in positive_cases:
            with self.subTest(positive=snippet):
                fixture = self._create_repo_fixture()
                gradle_path = fixture / "app/build.gradle.kts"
                content = gradle_path.read_text(encoding="utf-8")
                target = "            isMinifyEnabled = false\n"
                self.assertIn(target, content)
                gradle_path.write_text(
                    content.replace(target, f"{target}            {snippet}\n", 1),
                    encoding="utf-8",
                )

                result = self._run_guardrails(fixture)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn("app/build.gradle.kts:", result.stderr)
                self.assertIn("getDefaultProguardFile", result.stderr)
                self.assertIn("R8 minification and ProGuard rules are prohibited", result.stderr)

        fixture = self._create_repo_fixture()
        gradle_path = fixture / "app/build.gradle.kts"
        content = gradle_path.read_text(encoding="utf-8")
        comment_probe = (
            '\n// Do not call getDefaultProguardFile("proguard-android-optimize.txt")\n'
            '/* getDefaultProguardFile("proguard-android.txt") */\n'
        )
        gradle_path.write_text(content + comment_probe, encoding="utf-8")
        result = self._run_guardrails(fixture)
        self.assertEqual(
            result.returncode,
            0,
            msg=f"Expected commented getDefaultProguardFile to pass.\nstdout:\n{result.stdout}\nstderr:\n{result.stderr}",
        )
        self.assertIn("no-R8 policy verified", result.stdout)

    def test_no_r8_guardrail_rejects_mapping_and_retrace_in_workflows(self) -> None:
        positive_cases = (
            (
                ".github/workflows/publish.yml",
                "      - name: Upload mapping\n        run: cp app/build/outputs/mapping/release/mapping.txt dist/\n",
                "mapping.txt",
            ),
            (
                ".github/workflows/publish.yml",
                "      - name: Upload mapping archive\n        run: zip -j mapping.zip dist/out\n",
                "mapping.zip",
            ),
            (
                ".github/workflows/reusable-verify.yml",
                "      - name: Deobfuscate\n        run: retrace stacktrace.txt\n",
                "retrace",
            ),
            (
                ".github/workflows/reusable-verify.yml",
                "      - name: Deobfuscate uppercase\n        run: ReTrace.sh stacktrace.txt\n",
                "retrace",
            ),
        )
        for rel_wf, snippet, expected_fragment in positive_cases:
            with self.subTest(workflow=rel_wf, fragment=expected_fragment):
                fixture = self._create_repo_fixture(writable_dirs=(".github",))
                wf_path = fixture / rel_wf
                content = wf_path.read_text(encoding="utf-8")
                wf_path.write_text(content + "\n" + snippet, encoding="utf-8")

                result = self._run_guardrails(fixture)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn(f"{rel_wf}:", result.stderr)
                self.assertIn(expected_fragment, result.stderr)
                self.assertIn("R8 minification and ProGuard rules are prohibited", result.stderr)

        fixture = self._create_repo_fixture(writable_dirs=(".github",))
        wf_path = fixture / ".github/workflows/publish.yml"
        content = wf_path.read_text(encoding="utf-8")
        safe_snippet = (
            "\n      # Do not upload mapping.txt, mapping.zip, or invoke retrace\n"
            "      - name: Check retraceable diagnostics\n"
            "        run: echo \"retracing disabled for unminified builds\"\n"
        )
        wf_path.write_text(content + safe_snippet, encoding="utf-8")
        result = self._run_guardrails(fixture)
        self.assertEqual(
            result.returncode,
            0,
            msg=f"Expected workflow comments and non-word-bounded retrace words to pass.\nstdout:\n{result.stdout}\nstderr:\n{result.stderr}",
        )
        self.assertIn("no-R8 policy verified", result.stdout)

    def test_no_r8_guardrail_rejects_enable_r8_in_gradle_properties_and_ignores_comments(self) -> None:
        positive_cases = (
            ("gradle.properties", "android.enableR8=true\n", "android.enableR8"),
            ("gradle.properties", "android.enableR8.fullMode=true\n", "android.enableR8.fullMode"),
            (
                "gradle.properties",
                "  android.enableR8.optimizedResourceShrinking = true\n",
                "android.enableR8.optimizedResourceShrinking",
            ),
            ("app/gradle.properties", "android.enableR8.fullMode: false\n", "android.enableR8.fullMode"),
        )
        for rel_prop, line, expected_prop in positive_cases:
            with self.subTest(prop_file=rel_prop, prop=expected_prop):
                fixture = self._create_repo_fixture()
                prop_path = fixture / rel_prop
                existing = prop_path.read_text(encoding="utf-8") if prop_path.exists() else ""
                prop_path.write_text(existing + "\n" + line, encoding="utf-8")

                result = self._run_guardrails(fixture)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn(f"{rel_prop}:", result.stderr)
                self.assertIn(expected_prop, result.stderr)
                self.assertIn("R8 minification and ProGuard rules are prohibited", result.stderr)

        fixture = self._create_repo_fixture()
        prop_path = fixture / "gradle.properties"
        existing = prop_path.read_text(encoding="utf-8")
        comment_probe = (
            "\n# android.enableR8.fullMode=true\n"
            "  # android.enableR8=true\n"
            "! android.enableR8.optimizedResourceShrinking=true\n"
            "  !android.enableR8.fullMode=false\n"
        )
        prop_path.write_text(existing + comment_probe, encoding="utf-8")
        result = self._run_guardrails(fixture)
        self.assertEqual(
            result.returncode,
            0,
            msg=f"Expected # and ! comments in gradle.properties to be ignored.\nstdout:\n{result.stdout}\nstderr:\n{result.stderr}",
        )
        self.assertIn("no-R8 policy verified", result.stdout)

    def test_fails_when_install_libgdiplus_script_is_not_executable(self) -> None:
        fixture = self._create_repo_fixture()
        script_path = fixture / "tools/opensim/install_libgdiplus.sh"
        script_path.chmod(script_path.stat().st_mode & ~(stat.S_IXUSR | stat.S_IXGRP | stat.S_IXOTH))

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("'tools/opensim/install_libgdiplus.sh' is not executable on disk", result.stderr)

    def test_fails_when_workflow_invokes_bare_apt_get(self) -> None:
        cases = (
            (
                ".github/workflows/opensim-live.yml",
                "        run: ./tools/opensim/install_libgdiplus.sh\n",
                "        run: |\n          sudo apt-get update\n          sudo apt-get install -y libgdiplus\n",
                "opensim-live.yml",
            ),
            (
                ".github/workflows/reusable-verify.yml",
                "      - name: Verify repository guardrails\n",
                "      - name: Bad apt step\n        run: apt-get install -y curl\n      - name: Verify repository guardrails\n",
                "reusable-verify.yml",
            ),
        )
        for rel_wf, target, replacement, wf_label in cases:
            with self.subTest(workflow=rel_wf):
                fixture = self._create_repo_fixture(writable_dirs=(".github",))
                wf_path = fixture / rel_wf
                content = wf_path.read_text(encoding="utf-8")
                self.assertIn(target, content)
                wf_path.write_text(content.replace(target, replacement, 1), encoding="utf-8")

                result = self._run_guardrails(fixture)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn(wf_label, result.stderr)
                self.assertIn("bare apt-get invocation is forbidden in workflows", result.stderr)

    def test_passes_when_workflow_comment_mentions_apt_get(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=(".github",))
        wf_path = fixture / ".github/workflows/opensim-live.yml"
        content = wf_path.read_text(encoding="utf-8")
        target = "        run: ./tools/opensim/install_libgdiplus.sh\n"
        replacement = (
            "        run: |\n"
            "          # Use helper instead of bare apt-get install\n"
            "          ./tools/opensim/install_libgdiplus.sh\n"
        )
        self.assertIn(target, content)
        wf_path.write_text(content.replace(target, replacement, 1), encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertEqual(
            result.returncode,
            0,
            msg=f"Expected exit code 0 when apt-get appears only in a shell comment.\nstdout:\n{result.stdout}\nstderr:\n{result.stderr}",
        )

    def test_fails_when_import_build_budget_script_is_not_executable(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=("tools/ci",))
        script_path = fixture / "tools/ci/check_import_build_budget.py"
        script_path.chmod(script_path.stat().st_mode & ~(stat.S_IXUSR | stat.S_IXGRP | stat.S_IXOTH))

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("'tools/ci/check_import_build_budget.py' is not executable on disk", result.stderr)

    def test_import_build_budget_below_threshold_passes_without_warning(self) -> None:
        fixture = self._create_repo_fixture()
        result = self._run_guardrails(fixture)
        self.assertEqual(
            result.returncode,
            0,
            msg=f"Expected exit code 0.\nstdout:\n{result.stdout}\nstderr:\n{result.stderr}",
        )
        self.assertIn("[check_import_build_budget] OK: import-build file count is", result.stdout)
        self.assertIn("/ 999", result.stdout)
        self.assertNotIn("::warning title=Import-build file budget warning::", result.stdout)

    def test_import_build_budget_warns_at_900_files_and_exits_zero(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=("app/src/main/kotlin",))
        # Fixture already contains a handful of import-build files; add enough Kotlin files to land at 900.
        baseline = self._run_guardrails(fixture)
        self.assertEqual(baseline.returncode, 0)
        kt_dir = fixture / "app/src/main/kotlin"
        kt_dir.mkdir(parents=True, exist_ok=True)
        # Count existing import-build files in the fixture via the script helper.
        import sys
        tools_ci = str(REPO_ROOT / "tools/ci")
        if tools_ci not in sys.path:
            sys.path.insert(0, tools_ci)
        import check_import_build_budget as budget

        existing = len(budget.enumerate_import_build_files(fixture))
        needed = 900 - existing
        self.assertGreater(needed, 0)
        for i in range(needed):
            (kt_dir / f"BudgetWarn{i:04d}.kt").write_text("", encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertEqual(
            result.returncode,
            0,
            msg=f"Expected exit code 0 at 900 files.\nstdout:\n{result.stdout}\nstderr:\n{result.stderr}",
        )
        self.assertIn("::warning title=Import-build file budget warning::", result.stdout)
        self.assertIn("[check_import_build_budget] WARNING: import-build file count is 900 / 999", result.stdout)
        self.assertIn("99 files of headroom remaining", result.stdout)

    def test_import_build_budget_fails_above_999_files(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=("app/src/main/kotlin",))
        kt_dir = fixture / "app/src/main/kotlin"
        kt_dir.mkdir(parents=True, exist_ok=True)
        import sys
        tools_ci = str(REPO_ROOT / "tools/ci")
        if tools_ci not in sys.path:
            sys.path.insert(0, tools_ci)
        import check_import_build_budget as budget

        existing = len(budget.enumerate_import_build_files(fixture))
        needed = 1000 - existing
        self.assertGreater(needed, 0)
        for i in range(needed):
            (kt_dir / f"BudgetFail{i:04d}.kt").write_text("", encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("::error title=Import-build file budget exceeded::", result.stderr)
        self.assertIn("import-build file count is 1000 / 999", result.stderr)
        self.assertIn("exceeded by 1 file", result.stderr)

    def test_fails_when_ruleset_sync_workflow_is_missing(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=(".github",))
        (fixture / ".github/workflows/ruleset-sync.yml").unlink()

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("ruleset-sync.yml: file not found", result.stderr)

    def test_fails_when_ruleset_sync_adds_automatic_trigger(self) -> None:
        for extra_trigger in ("push:\n    branches:\n      - main\n", "pull_request:\n"):
            with self.subTest(extra_trigger=extra_trigger.splitlines()[0]):
                fixture = self._create_repo_fixture(writable_dirs=(".github",))
                wf_path = fixture / ".github/workflows/ruleset-sync.yml"
                content = wf_path.read_text(encoding="utf-8")
                target = "on:\n  workflow_dispatch:\n"
                replacement = f"on:\n  {extra_trigger}  workflow_dispatch:\n"
                self.assertIn(target, content)
                wf_path.write_text(content.replace(target, replacement, 1), encoding="utf-8")

                result = self._run_guardrails(fixture)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn("ruleset-sync.yml: must declare only workflow_dispatch trigger", result.stderr)

    def test_fails_when_ruleset_sync_defaults_dry_run_to_false(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=(".github",))
        wf_path = fixture / ".github/workflows/ruleset-sync.yml"
        content = wf_path.read_text(encoding="utf-8")
        target = "        default: true\n"
        replacement = "        default: false\n"
        self.assertIn(target, content)
        wf_path.write_text(content.replace(target, replacement, 1), encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("ruleset-sync.yml: workflow_dispatch.inputs.dry_run.default must be true", result.stderr)

    def test_fails_when_ruleset_sync_drops_main_ref_guard(self) -> None:
        cases = (
            ("dry-run", "    if: github.ref == 'refs/heads/main'\n", ""),
            (
                "apply-rulesets",
                "    if: github.ref == 'refs/heads/main' && inputs.dry_run == false\n",
                "    if: inputs.dry_run == false\n",
            ),
        )
        for job_id, target, replacement in cases:
            with self.subTest(job_id=job_id):
                fixture = self._create_repo_fixture(writable_dirs=(".github",))
                wf_path = fixture / ".github/workflows/ruleset-sync.yml"
                content = wf_path.read_text(encoding="utf-8")
                self.assertIn(target, content)
                wf_path.write_text(content.replace(target, replacement, 1), encoding="utf-8")

                result = self._run_guardrails(fixture)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn(
                    f"ruleset-sync.yml (job {job_id}): must restrict execution to refs/heads/main",
                    result.stderr,
                )

    def test_fails_when_ruleset_sync_drops_ruleset_admin_environment(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=(".github",))
        wf_path = fixture / ".github/workflows/ruleset-sync.yml"
        content = wf_path.read_text(encoding="utf-8")
        target = "    environment: ruleset-admin\n"
        self.assertIn(target, content)
        wf_path.write_text(content.replace(target, "", 1), encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn(
            "ruleset-sync.yml (job apply-rulesets): must target environment: ruleset-admin",
            result.stderr,
        )

    def test_fails_when_ruleset_sync_uses_unpinned_action(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=(".github",))
        wf_path = fixture / ".github/workflows/ruleset-sync.yml"
        content = wf_path.read_text(encoding="utf-8")
        updated, count = re.subn(
            r"uses:\s*actions/checkout@[0-9a-fA-F]{40}[^\n]*",
            "uses: actions/checkout@v5",
            content,
            count=1,
        )
        self.assertEqual(
            count,
            1,
            "Expected at least one SHA-pinned actions/checkout step in ruleset-sync.yml",
        )
        wf_path.write_text(updated, encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("unpinned action reference", result.stderr)

    def test_fails_when_ruleset_sync_broadens_top_level_permissions(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=(".github",))
        wf_path = fixture / ".github/workflows/ruleset-sync.yml"
        content = wf_path.read_text(encoding="utf-8")
        target = "permissions:\n  contents: read\n"
        replacement = "permissions:\n  contents: write\n"
        self.assertIn(target, content)
        wf_path.write_text(content.replace(target, replacement, 1), encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("ruleset-sync.yml: top-level permissions must be {contents: read}", result.stderr)

    def test_fails_when_ruleset_sync_drops_phase_input_or_phase1_option(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=(".github",))
        wf_path = fixture / ".github/workflows/ruleset-sync.yml"
        content = wf_path.read_text(encoding="utf-8")
        target = "          - phase1\n"
        self.assertIn(target, content)
        wf_path.write_text(content.replace(target, "", 1), encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("ruleset-sync.yml: workflow_dispatch.inputs.phase.options must be", result.stderr)

    def test_fails_when_revyl_pr_review_contains_secret_placeholder(self) -> None:
        fixture = self._create_repo_fixture()
        revyl_cfg = fixture / ".revyl/config.yaml"
        content = revyl_cfg.read_text(encoding="utf-8")
        mutated = content + "            Use {{global.TEST_PASSWORD}} to sign in.\n"
        revyl_cfg.write_text(mutated, encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("check_revyl_config error:", result.stderr)
        self.assertIn("{{global.TEST_PASSWORD}}", result.stderr)

    def test_fails_when_wear_gradle_reintroduces_hardcoded_2g_heap(self) -> None:
        fixture = self._create_repo_fixture()
        wear_gradle = fixture / "wear/build.gradle.kts"
        content = wear_gradle.read_text(encoding="utf-8")
        target = "test.maxHeapSize = wearTestMaxHeapSize"
        self.assertIn(target, content)
        wear_gradle.write_text(
            content.replace(target, 'test.maxHeapSize = "2g"', 1),
            encoding="utf-8",
        )

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('must not hardcode maxHeapSize = "2g"', result.stderr)

    def test_fails_when_wear_gradle_reads_available_processors_outside_do_first(self) -> None:
        fixture = self._create_repo_fixture()
        wear_gradle = fixture / "wear/build.gradle.kts"
        content = wear_gradle.read_text(encoding="utf-8")
        target = "test.enabled = hasWearUnitTestSources"
        self.assertIn(target, content)
        wear_gradle.write_text(
            content.replace(
                target,
                target + "\n            test.maxParallelForks = (Runtime.getRuntime().availableProcessors() / 2).coerceAtLeast(1)",
                1,
            ),
            encoding="utf-8",
        )

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("availableProcessors() must be evaluated inside doFirst", result.stderr)

    def test_fails_when_wear_gradle_omits_g1gc_or_max_test_forks(self) -> None:
        cases = (
            ('"-XX:+UseG1GC",', "", "G1GC flag (-XX:+UseG1GC)"),
            ('"linkpoint.maxTestForks"', '"linkpoint.otherProp"', "-Plinkpoint.maxTestForks support"),
        )
        for target, replacement, expected_err in cases:
            with self.subTest(expected_err=expected_err):
                fixture = self._create_repo_fixture()
                wear_gradle = fixture / "wear/build.gradle.kts"
                content = wear_gradle.read_text(encoding="utf-8")
                self.assertIn(target, content)
                wear_gradle.write_text(
                    content.replace(target, replacement),
                    encoding="utf-8",
                )

                result = self._run_guardrails(fixture)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn(expected_err, result.stderr)

    def test_validates_android_string_apostrophe_escapes(self) -> None:
        with self.subTest(case="rejects_double_backslash_in_app_strings"):
            fixture = self._create_repo_fixture(writable_dirs=("app/src/main/res",))
            fr_strings = fixture / "app/src/main/res/values-fr/strings_shell.xml"
            fr_strings.parent.mkdir(parents=True, exist_ok=True)
            fr_strings.write_text(
                '<?xml version="1.0" encoding="utf-8"?>\n'
                "<resources>\n"
                '    <string name="shell_bug_report_endpoint_cleared">Point de terminaison d\\\\\'envoi effacé.</string>\n'
                "</resources>\n",
                encoding="utf-8",
            )

            result = self._run_guardrails(fixture)
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("check_android_string_escapes error:", result.stderr)
            self.assertIn("app/src/main/res/values-fr/strings_shell.xml:3", result.stderr)

        with self.subTest(case="rejects_unescaped_apostrophe_in_wear_strings"):
            fixture = self._create_repo_fixture(writable_dirs=("wear/src/main/res",))
            wear_strings = fixture / "wear/src/main/res/values/strings.xml"
            wear_strings.write_text(
                '<?xml version="1.0" encoding="utf-8"?>\n'
                "<resources>\n"
                '    <string name="app_name">Linkpoint</string>\n'
                "    <string name=\"broken\">It's broken</string>\n"
                "</resources>\n",
                encoding="utf-8",
            )

            result = self._run_guardrails(fixture)
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("check_android_string_escapes error:", result.stderr)
            self.assertIn("wear/src/main/res/values/strings.xml:4", result.stderr)

        with self.subTest(case="allows_single_escaped_quoted_and_typographic_apostrophes"):
            fixture = self._create_repo_fixture(writable_dirs=("app/src/main/res",))
            fr_strings = fixture / "app/src/main/res/values-fr/strings_shell.xml"
            fr_strings.parent.mkdir(parents=True, exist_ok=True)
            fr_strings.write_text(
                '<?xml version="1.0" encoding="utf-8"?>\n'
                "<resources>\n"
                '    <string name="a_single_escaped">Point de terminaison d\\\'envoi effacé.</string>\n'
                '    <string name="b_double_quoted">"It\'s valid inside quotes."</string>\n'
                '    <string name="c_typographic">Fermer l’invite</string>\n'
                "</resources>\n",
                encoding="utf-8",
            )

            result = self._run_guardrails(fixture)
            self.assertEqual(
                result.returncode,
                0,
                msg=f"Expected exit code 0.\nstdout:\n{result.stdout}\nstderr:\n{result.stderr}",
            )

    def test_validates_android_string_escaping_and_duplicate_keys(self) -> None:
        with self.subTest(case="rejects_triple_backslash_apostrophe_in_app_strings"):
            fixture = self._create_repo_fixture(writable_dirs=("app/src/main/res",))
            fr_strings = fixture / "app/src/main/res/values-fr/strings_settings.xml"
            fr_strings.parent.mkdir(parents=True, exist_ok=True)
            fr_strings.write_text(
                '<?xml version="1.0" encoding="utf-8"?>\n'
                "<resources>\n"
                '    <string name="enum_mcp_audit_decision_killed">Tuer l\\\\\\\'interrupteur</string>\n'
                "</resources>\n",
                encoding="utf-8",
            )

            result = self._run_guardrails(fixture)
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("check_android_string_escaping error:", result.stderr)
            self.assertIn("app/src/main/res/values-fr/strings_settings.xml:3", result.stderr)
            self.assertIn("redundant_backslash_apostrophe", result.stderr)

        with self.subTest(case="rejects_unescaped_double_quote_in_unquoted_app_string"):
            fixture = self._create_repo_fixture(writable_dirs=("app/src/main/res",))
            en_strings = fixture / "app/src/main/res/values/strings_commerce.xml"
            en_strings.write_text(
                '<?xml version="1.0" encoding="utf-8"?>\n'
                "<resources>\n"
                '    <string name="commerce_upload_error_open_image_file">Could not open &quot;%1$s&quot;.</string>\n'
                "</resources>\n",
                encoding="utf-8",
            )

            result = self._run_guardrails(fixture)
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("check_android_string_escaping error:", result.stderr)
            self.assertIn("app/src/main/res/values/strings_commerce.xml:3", result.stderr)
            self.assertIn("unescaped_double_quote", result.stderr)

        with self.subTest(case="rejects_dangling_trailing_backslash_in_wear_strings"):
            fixture = self._create_repo_fixture(writable_dirs=("wear/src/main/res",))
            wear_strings = fixture / "wear/src/main/res/values/strings.xml"
            wear_strings.write_text(
                '<?xml version="1.0" encoding="utf-8"?>\n'
                "<resources>\n"
                '    <string name="app_name">Linkpoint</string>\n'
                '    <string name="dangling">Broken trailing \\</string>\n'
                "</resources>\n",
                encoding="utf-8",
            )

            result = self._run_guardrails(fixture)
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("check_android_string_escaping error:", result.stderr)
            self.assertIn("wear/src/main/res/values/strings.xml:4", result.stderr)
            self.assertIn("dangling_trailing_backslash", result.stderr)

        with self.subTest(case="rejects_duplicate_key_across_split_files_in_same_locale"):
            fixture = self._create_repo_fixture(writable_dirs=("app/src/main/res",))
            dup_a = fixture / "app/src/main/res/values-fr/strings_dup_a.xml"
            dup_b = fixture / "app/src/main/res/values-fr/strings_dup_b.xml"
            dup_a.parent.mkdir(parents=True, exist_ok=True)
            dup_a.write_text(
                '<?xml version="1.0" encoding="utf-8"?>\n'
                "<resources>\n"
                '    <string name="duplicate_probe_key">Première valeur</string>\n'
                "</resources>\n",
                encoding="utf-8",
            )
            dup_b.write_text(
                '<?xml version="1.0" encoding="utf-8"?>\n'
                "<resources>\n"
                '    <string name="duplicate_probe_key">Deuxième valeur</string>\n'
                "</resources>\n",
                encoding="utf-8",
            )

            result = self._run_guardrails(fixture)
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("check_android_string_escaping error:", result.stderr)
            self.assertIn("duplicate_resource_key", result.stderr)
            self.assertIn("duplicate_probe_key", result.stderr)

    def test_fails_when_catalog_version_drifts_from_verification_metadata(self) -> None:
        fixture = self._create_repo_fixture()
        catalog_path = fixture / "gradle/libs.versions.toml"
        content = catalog_path.read_text(encoding="utf-8")
        target = 'webrtc = "1.3.10"'
        self.assertIn(target, content)
        catalog_path.write_text(
            content.replace(target, 'webrtc = "1.3.99"', 1),
            encoding="utf-8",
        )

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("verification-metadata drift", result.stderr)
        self.assertIn("io.getstream:stream-webrtc-android:1.3.99", result.stderr)
        self.assertIn(
            "gh workflow run refresh-verification-metadata.yml -f pr_number=<PR>",
            result.stderr,
        )
        self.assertNotIn("/refresh-verification", result.stderr)

    def test_fails_when_new_versioned_catalog_library_lacks_verification_coverage(self) -> None:
        fixture = self._create_repo_fixture()
        catalog_path = fixture / "gradle/libs.versions.toml"
        content = catalog_path.read_text(encoding="utf-8")
        target = "\n[plugins]\n"
        addition = (
            '\nunverified-probe = { module = "com.example.unverified:probe", version = "1.2.3" }\n'
            "\n[plugins]\n"
        )
        self.assertIn(target, content)
        catalog_path.write_text(content.replace(target, addition, 1), encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("verification-metadata drift", result.stderr)
        self.assertIn("com.example.unverified:probe:1.2.3", result.stderr)

    def test_fails_when_component_entry_is_removed_without_unpinned_trusted_key(self) -> None:
        fixture = self._create_repo_fixture()
        metadata_path = fixture / "gradle/verification-metadata.xml"
        content = metadata_path.read_text(encoding="utf-8")
        updated, count = re.subn(
            r'\s*<component group="io\.getstream" name="stream-webrtc-android" version="1\.3\.10">.*?</component>',
            "",
            content,
            count=1,
            flags=re.DOTALL,
        )
        self.assertEqual(count, 1)
        metadata_path.write_text(updated, encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("verification-metadata drift", result.stderr)
        self.assertIn("io.getstream:stream-webrtc-android:1.3.10", result.stderr)

    def test_passes_when_catalog_bump_is_covered_by_unpinned_trusted_key_and_skips_bom_entries(self) -> None:
        fixture = self._create_repo_fixture()
        catalog_path = fixture / "gradle/libs.versions.toml"
        content = catalog_path.read_text(encoding="utf-8")
        # org.robolectric is covered by an unpinned <trusted-key group="org.robolectric"/>.
        target = 'robolectric = "4.18.1"'
        self.assertIn(target, content)
        updated = content.replace(target, 'robolectric = "4.99.0"', 1)
        # Add a BOM-managed entry without an explicit version; it must be skipped.
        plugins_marker = "\n[plugins]\n"
        self.assertIn(plugins_marker, updated)
        updated = updated.replace(
            plugins_marker,
            '\nbom-managed-probe = { module = "com.example.bom:managed-only" }\n\n[plugins]\n',
            1,
        )
        catalog_path.write_text(updated, encoding="utf-8")

        result = self._run_guardrails(fixture)
        self.assertEqual(
            result.returncode,
            0,
            msg=f"Expected exit code 0.\nstdout:\n{result.stdout}\nstderr:\n{result.stderr}",
        )
        self.assertIn("6 BOM-managed skipped", result.stdout)

    def test_fails_when_refresh_steps_omit_settings_test_or_macrobenchmark_tasks(self) -> None:
        for task in (":core:settingsTest", ":macrobenchmark:assembleBenchmark"):
            with self.subTest(step="write", task=task):
                fixture = self._create_repo_fixture(writable_dirs=(".github",))
                workflow_path = fixture / ".github/workflows/refresh-verification-metadata.yml"
                content = workflow_path.read_text(encoding="utf-8")
                target = f"            {task} \\\n"
                self.assertEqual(content.count(target), 2)
                workflow_path.write_text(content.replace(target, "", 1), encoding="utf-8")

                result = self._run_guardrails(fixture)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn(
                    f"write-verification-metadata step must include {task}",
                    result.stderr,
                )

            with self.subTest(step="strict", task=task):
                fixture = self._create_repo_fixture(writable_dirs=(".github",))
                workflow_path = fixture / ".github/workflows/refresh-verification-metadata.yml"
                content = workflow_path.read_text(encoding="utf-8")
                target = f"            {task} \\\n"
                self.assertEqual(content.count(target), 2)
                first_idx = content.index(target)
                second_idx = content.index(target, first_idx + len(target))
                updated = content[:second_idx] + content[second_idx + len(target) :]
                workflow_path.write_text(updated, encoding="utf-8")

                result = self._run_guardrails(fixture)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn(
                    f"strict re-verification step must include {task}",
                    result.stderr,
                )

    def test_fails_when_docs_refresh_command_omits_settings_test_or_macrobenchmark_tasks(self) -> None:
        for rel_path in ("AGENTS.md", "docs/AUTO-PUBLISH.md"):
            for task in (":core:settingsTest", ":macrobenchmark:assembleBenchmark"):
                with self.subTest(file=rel_path, task=task):
                    fixture = self._create_repo_fixture()
                    doc_path = fixture / rel_path
                    content = doc_path.read_text(encoding="utf-8")
                    target = f" {task} "
                    idx = content.index("--write-verification-metadata")
                    line_start = content.rfind("\n", 0, idx) + 1
                    line_end = content.find("\n", idx)
                    if line_end == -1:
                        line_end = len(content)
                    refresh_line = content[line_start:line_end]
                    self.assertIn(target, refresh_line)
                    updated_line = refresh_line.replace(target, " ", 1)
                    doc_path.write_text(
                        content[:line_start] + updated_line + content[line_end:],
                        encoding="utf-8",
                    )

                    result = self._run_guardrails(fixture)
                    self.assertNotEqual(result.returncode, 0)
                    self.assertIn(
                        f"{rel_path}: local --write-verification-metadata command must include {task}",
                        result.stderr,
                    )

    def test_fails_when_refresh_steps_omit_app_lint_release_or_wear_tasks(self) -> None:
        tasks = (
            ":app:lintRelease",
            ":wear:testDebugUnitTest",
            ":wear:checkDebugAarMetadata",
            ":wear:checkReleaseAarMetadata",
            ":wear:lintDebug",
            ":wear:lintRelease",
            ":wear:assembleDebug",
            ":wear:assembleRelease",
        )
        for task in tasks:
            with self.subTest(step="write", task=task):
                fixture = self._create_repo_fixture(writable_dirs=(".github",))
                workflow_path = fixture / ".github/workflows/refresh-verification-metadata.yml"
                content = workflow_path.read_text(encoding="utf-8")
                target = f"            {task} \\\n"
                self.assertEqual(content.count(target), 2)
                workflow_path.write_text(content.replace(target, "", 1), encoding="utf-8")

                result = self._run_guardrails(fixture)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn(
                    f"write-verification-metadata step must include {task}",
                    result.stderr,
                )

            with self.subTest(step="strict", task=task):
                fixture = self._create_repo_fixture(writable_dirs=(".github",))
                workflow_path = fixture / ".github/workflows/refresh-verification-metadata.yml"
                content = workflow_path.read_text(encoding="utf-8")
                target = f"            {task} \\\n"
                self.assertEqual(content.count(target), 2)
                first_idx = content.index(target)
                second_idx = content.index(target, first_idx + len(target))
                updated = content[:second_idx] + content[second_idx + len(target) :]
                workflow_path.write_text(updated, encoding="utf-8")

                result = self._run_guardrails(fixture)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn(
                    f"strict re-verification step must include {task}",
                    result.stderr,
                )

    def test_fails_when_docs_refresh_command_omits_app_lint_release_or_wear_tasks(self) -> None:
        tasks = (
            ":app:lintRelease",
            ":wear:testDebugUnitTest",
            ":wear:checkDebugAarMetadata",
            ":wear:checkReleaseAarMetadata",
            ":wear:lintDebug",
            ":wear:lintRelease",
            ":wear:assembleDebug",
            ":wear:assembleRelease",
        )
        for rel_path in ("AGENTS.md", "docs/AUTO-PUBLISH.md"):
            for task in tasks:
                with self.subTest(file=rel_path, task=task):
                    fixture = self._create_repo_fixture()
                    doc_path = fixture / rel_path
                    content = doc_path.read_text(encoding="utf-8")
                    target = f" {task} "
                    idx = content.index("--write-verification-metadata")
                    line_start = content.rfind("\n", 0, idx) + 1
                    line_end = content.find("\n", idx)
                    if line_end == -1:
                        line_end = len(content)
                    refresh_line = content[line_start:line_end]
                    self.assertIn(target, refresh_line)
                    updated_line = refresh_line.replace(target, " ", 1)
                    doc_path.write_text(
                        content[:line_start] + updated_line + content[line_end:],
                        encoding="utf-8",
                    )

                    result = self._run_guardrails(fixture)
                    self.assertNotEqual(result.returncode, 0)
                    self.assertIn(
                        f"{rel_path}: local --write-verification-metadata command must include {task}",
                        result.stderr,
                    )

    def test_ruleset_only_passes_on_repo_and_rejects_unknown_flags(self) -> None:
        ok = self._run_guardrails(REPO_ROOT, "--ruleset-only")
        self.assertEqual(
            ok.returncode,
            0,
            msg=f"Expected exit 0.\nstdout:\n{ok.stdout}\nstderr:\n{ok.stderr}",
        )
        self.assertIn(
            "ruleset definitions, prune allowlist parity, and ruleset workflow contracts verified.",
            ok.stdout,
        )
        self.assertNotIn("check_composable_size", ok.stdout)
        self.assertNotIn("check_import_build_budget", ok.stdout)

        for bad_args, expected_token in (
            (("--unknown-flag",), "unknown option '--unknown-flag'"),
            (("--ruleset-only", "unexpected-arg"), "unknown option 'unexpected-arg'"),
        ):
            with self.subTest(bad_args=bad_args):
                res = self._run_guardrails(REPO_ROOT, *bad_args)
                self.assertEqual(res.returncode, 2, msg=f"stdout:\n{res.stdout}\nstderr:\n{res.stderr}")
                self.assertIn(expected_token, res.stderr)

    def test_ruleset_only_passes_when_unrelated_guardrails_fail(self) -> None:
        fixture = self._create_repo_fixture(
            writable_dirs=("app/src/main/kotlin", ".github", "tools/ci")
        )

        # 1. Trigger check_composable_size.py failure with an oversized @Composable.
        oversized_kt = fixture / "app/src/main/kotlin/app/linkpoint/viewer/ui/OversizedTestScreen.kt"
        oversized_body = "\n".join("    val line = 0" for _ in range(620))
        oversized_kt.write_text(
            "package app.linkpoint.viewer.ui\n\n"
            "@Composable\n"
            "fun OversizedTestScreen() {\n"
            f"{oversized_body}\n"
            "}\n",
            encoding="utf-8",
        )

        # 2. Trigger check_import_build_budget.py failure.
        budget_script = fixture / "tools/ci/check_import_build_budget.py"
        budget_script.write_text(
            "#!/usr/bin/env python3\n"
            "import sys\n"
            "print('simulated import-build budget exceeded', file=sys.stderr)\n"
            "sys.exit(1)\n",
            encoding="utf-8",
        )
        budget_script.chmod(budget_script.stat().st_mode | stat.S_IXUSR)

        # 3. Trigger Ruby Dependabot failure.
        dependabot_yml = fixture / ".github/dependabot.yml"
        dependabot_yml.write_text("version: 99\nupdates: []\n", encoding="utf-8")

        # 4. Trigger post-Ruby wear/build.gradle.kts failure.
        wear_gradle = fixture / "wear/build.gradle.kts"
        wear_gradle.write_text('maxHeapSize = "2g"\n', encoding="utf-8")

        full_result = self._run_guardrails(fixture)
        self.assertNotEqual(full_result.returncode, 0)

        ruleset_result = self._run_guardrails(fixture, "--ruleset-only")
        self.assertEqual(
            ruleset_result.returncode,
            0,
            msg=f"Expected --ruleset-only to pass.\nstdout:\n{ruleset_result.stdout}\nstderr:\n{ruleset_result.stderr}",
        )
        self.assertIn(
            "ruleset definitions, prune allowlist parity, and ruleset workflow contracts verified.",
            ruleset_result.stdout,
        )

    def test_ruleset_only_still_rejects_invalid_rulesets_parity_and_workflows(self) -> None:
        def break_main_enforcement(root: Path) -> None:
            path = root / ".github/rulesets/main-protection.json"
            data = json.loads(path.read_text(encoding="utf-8"))
            data["enforcement"] = "evaluate"
            path.write_text(json.dumps(data, indent=2) + "\n", encoding="utf-8")

        def break_status_check_job_name(root: Path) -> None:
            path = root / ".github/workflows/sensitive-path-gate.yml"
            text = path.read_text(encoding="utf-8")
            self.assertIn("Sensitive Path Gate", text)
            path.write_text(text.replace("Sensitive Path Gate", "Renamed Path Gate"), encoding="utf-8")

        def break_shared_ruleset(root: Path) -> None:
            path = root / ".github/rulesets/shared-branches-protection.json"
            data = json.loads(path.read_text(encoding="utf-8"))
            data["rules"].append({"type": "deletion"})
            path.write_text(json.dumps(data, indent=2) + "\n", encoding="utf-8")

        def break_sync_ruleset(root: Path) -> None:
            path = root / ".github/rulesets/sync-branches-protection.json"
            data = json.loads(path.read_text(encoding="utf-8"))
            data["rules"] = []
            path.write_text(json.dumps(data, indent=2) + "\n", encoding="utf-8")

        def break_prune_parity(root: Path) -> None:
            path = root / "tools/ci/prune_merged_branches.py"
            text = path.read_text(encoding="utf-8")
            self.assertIn('"import-build"', text)
            path.write_text(text.replace('"import-build"', '"other-branch"', 1), encoding="utf-8")

        def break_drift_workflow(root: Path) -> None:
            path = root / ".github/workflows/ruleset-drift-check.yml"
            text = path.read_text(encoding="utf-8")
            target = "  schedule:\n    - cron: '0 */6 * * *'\n"
            self.assertIn(target, text)
            path.write_text(text.replace(target, "", 1), encoding="utf-8")

        def break_sync_workflow(root: Path) -> None:
            path = root / ".github/workflows/ruleset-sync.yml"
            text = path.read_text(encoding="utf-8")
            self.assertIn("default: true", text)
            path.write_text(text.replace("default: true", "default: false", 1), encoding="utf-8")

        cases = (
            ("main-protection.json enforcement", (".github",), break_main_enforcement, "main-protection.json: enforcement must be active"),
            ("required status check job match", (".github",), break_status_check_job_name, 'required status check "Sensitive Path Gate" does not match'),
            ("shared-branches-protection.json forbidden rule", (".github",), break_shared_ruleset, 'shared-branches-protection.json: must exclude rule "deletion"'),
            ("sync-branches-protection.json missing deletion", (".github",), break_sync_ruleset, 'sync-branches-protection.json: missing required rule "deletion"'),
            ("prune_merged_branches.py parity", ("tools/ci",), break_prune_parity, 'BASE_PROTECTED_BRANCHES missing "import-build"'),
            ("ruleset-drift-check.yml schedule trigger", (".github",), break_drift_workflow, "ruleset-drift-check.yml: must declare schedule trigger"),
            ("ruleset-sync.yml dry_run default", (".github",), break_sync_workflow, "ruleset-sync.yml: workflow_dispatch.inputs.dry_run.default must be true"),
        )
        for label, writable_dirs, mutator, expected_err in cases:
            with self.subTest(case=label):
                fixture = self._create_repo_fixture(writable_dirs=writable_dirs)
                mutator(fixture)
                res = self._run_guardrails(fixture, "--ruleset-only")
                self.assertEqual(res.returncode, 1, msg=f"stdout:\n{res.stdout}\nstderr:\n{res.stderr}")
                self.assertIn(expected_err, res.stderr)

    def test_fails_when_app_tests_omits_continue_flag(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=(".github",))
        workflow = fixture / ".github/workflows/reusable-verify.yml"
        content = workflow.read_text(encoding="utf-8")
        target = (
            "          :app:checkDebugAarMetadata\n"
            "          --dependency-verification=strict\n"
            "          --continue\n"
        )
        self.assertIn(target, content)
        workflow.write_text(
            content.replace(
                target,
                "          :app:checkDebugAarMetadata\n"
                "          --dependency-verification=strict\n",
                1,
            ),
            encoding="utf-8",
        )

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("step app-tests): must pass --continue", result.stderr)

    def test_fails_when_app_lint_debug_depends_on_app_test_and_lint(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=(".github",))
        workflow = fixture / ".github/workflows/reusable-verify.yml"
        content = workflow.read_text(encoding="utf-8")
        target = (
            "  app-lint-debug:\n"
            "    name: Android App Debug Lint\n"
            "    needs: [preflight]\n"
        )
        self.assertIn(target, content)
        workflow.write_text(
            content.replace(
                target,
                "  app-lint-debug:\n"
                "    name: Android App Debug Lint\n"
                "    needs: [preflight, app-test-and-lint]\n",
                1,
            ),
            encoding="utf-8",
        )

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("job app-lint-debug): needs must be", result.stderr)

    def test_fails_when_app_lint_debug_omits_lint_report_upload(self) -> None:
        fixture = self._create_repo_fixture(writable_dirs=(".github",))
        workflow = fixture / ".github/workflows/reusable-verify.yml"
        content = workflow.read_text(encoding="utf-8")
        target = (
            "          name: app-lint-debug-reports-${{ github.run_attempt }}\n"
            "          path: |\n"
            "            app/build/reports/lint-results-*.*\n"
        )
        self.assertIn(target, content)
        workflow.write_text(
            content.replace(
                target,
                "          name: app-lint-debug-reports-${{ github.run_attempt }}\n"
                "          path: |\n"
                "            app/build/reports/other-*.*\n",
                1,
            ),
            encoding="utf-8",
        )

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("must upload app/build/reports/lint-results-*.* on failure()", result.stderr)

    def test_fails_when_agents_md_omits_unskippable_debug_lint_doc(self) -> None:
        fixture = self._create_repo_fixture()
        agents_md = fixture / "AGENTS.md"
        content = agents_md.read_text(encoding="utf-8")
        self.assertIn("app-lint-debug", content)
        agents_md.write_text(
            content.replace("app-lint-debug", "app-lint-step"),
            encoding="utf-8",
        )

        result = self._run_guardrails(fixture)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("AGENTS.md: must document that app-tests passes --continue and app-lint-debug runs :app:lintDebug", result.stderr)


class _SynchronizedTestResult:
    """Thread-safe proxy around a unittest.TestResult."""

    _LOCKED_METHODS = frozenset(
        {
            "startTest",
            "stopTest",
            "addSuccess",
            "addError",
            "addFailure",
            "addSkip",
            "addExpectedFailure",
            "addUnexpectedSuccess",
            "addSubTest",
        }
    )

    def __init__(self, result: unittest.TestResult, lock: threading.RLock) -> None:
        self._result = result
        self._lock = lock

    def __getattr__(self, name: str):
        attr = getattr(self._result, name)
        if name in self._LOCKED_METHODS and callable(attr):
            def _wrapped(*args, **kwargs):
                with self._lock:
                    return attr(*args, **kwargs)
            return _wrapped
        return attr


class _ParallelTestSuite(unittest.TestSuite):
    """Run independent CheckRepoGuardrailsTest cases concurrently."""

    def run(self, result: unittest.TestResult, debug: bool = False) -> unittest.TestResult:
        cases = list(self)
        if debug or len(cases) <= 1:
            return super().run(result, debug=debug)

        test_cls = type(cases[0])
        if not all(type(case) is test_cls for case in cases):
            return super().run(result, debug=debug)

        try:
            test_cls.setUpClass()
        except Exception as exc:
            self._addClassOrModuleLevelException(result, exc, f"setUpClass ({test_cls.__qualname__})")
            return result

        lock = threading.RLock()
        sync_result = _SynchronizedTestResult(result, lock)
        max_workers = min(os.cpu_count() or 4, 8, len(cases))
        try:
            with ThreadPoolExecutor(max_workers=max_workers) as executor:
                futures = [executor.submit(case.run, sync_result) for case in cases]
                for future in futures:
                    future.result()
        finally:
            test_cls.tearDownClass()
        return result


def load_tests(
    loader: unittest.TestLoader,
    tests: unittest.TestSuite,
    pattern: str | None,
) -> unittest.TestSuite:
    del tests, pattern
    suite = loader.loadTestsFromTestCase(CheckRepoGuardrailsTest)
    return _ParallelTestSuite(suite)


if __name__ == "__main__":
    unittest.main()
