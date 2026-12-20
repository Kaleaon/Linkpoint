#!/usr/bin/env python3
"""Unit tests for .githooks/pre-commit checks and Filament matc trigger scoping."""

from __future__ import annotations

import os
import shutil
import stat
import subprocess
import tempfile
import unittest
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[2]


class PreCommitMatcTriggerTest(unittest.TestCase):
    def _write_executable(self, path: Path, content: str) -> None:
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(content, encoding="utf-8")
        path.chmod(path.stat().st_mode | stat.S_IXUSR | stat.S_IXGRP | stat.S_IXOTH)

    def _git(self, repo: Path, *args: str) -> subprocess.CompletedProcess[str]:
        return subprocess.run(
            ["git", *args],
            cwd=repo,
            capture_output=True,
            text=True,
            check=True,
        )

    def _create_git_fixture(self, *, initial_commit: bool = True) -> Path:
        repo = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self._git(repo, "init")
        self._git(repo, "config", "user.name", "Test User")
        self._git(repo, "config", "user.email", "test@example.com")
        self._git(repo, "config", "commit.gpgsign", "false")

        # Copy the real pre-commit hook and version catalog from the repository.
        hook_dest = repo / ".githooks/pre-commit"
        hook_dest.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(REPO_ROOT / ".githooks/pre-commit", hook_dest)

        catalog_dest = repo / "gradle/libs.versions.toml"
        catalog_dest.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(REPO_ROOT / "gradle/libs.versions.toml", catalog_dest)

        # Stub repository guardrails, Python test suites, and Gradle wrapper so
        # tests stay fast and never recurse into the real repository test suite.
        self._write_executable(
            repo / "tools/ci/check_repo_guardrails.sh",
            "#!/usr/bin/env bash\nexit 0\n",
        )
        self._write_stub_python_test(repo / "tools/ci/test_stub.py", suite="tools/ci", passing=True)
        self._write_stub_python_test(repo / "tools/opensim/test_stub.py", suite="tools/opensim", passing=True)
        self._write_executable(
            repo / "gradlew",
            (
                "#!/usr/bin/env bash\n"
                "set -euo pipefail\n"
                'printf "%s\\n" "$*" >> .gradlew-calls.log\n'
                'for arg in "$@"; do\n'
                '    case "$arg" in\n'
                "        --args=*)\n"
                '            printf "ok\\n" > "${arg#--args=}"\n'
                "            ;;\n"
                "    esac\n"
                "done\n"
                "exit 0\n"
            ),
        )

        # Provide a stub Android SDK directory so step 6 succeeds when matc is bypassed.
        fake_sdk = repo / ".fake-android-sdk"
        fake_sdk.mkdir(parents=True, exist_ok=True)
        (repo / "local.properties").write_text(
            f"sdk.dir={fake_sdk}\n",
            encoding="utf-8",
        )

        if initial_commit:
            self._git(
                repo,
                "add",
                ".githooks/pre-commit",
                "gradle/libs.versions.toml",
                "tools/ci/check_repo_guardrails.sh",
                "tools/ci/test_stub.py",
                "tools/opensim/test_stub.py",
                "gradlew",
            )
            self._git(repo, "commit", "-m", "Initial fixture commit")

        return repo

    def _write_stub_python_test(self, path: Path, *, suite: str, passing: bool) -> None:
        path.parent.mkdir(parents=True, exist_ok=True)
        assertion = "self.assertTrue(True)" if passing else f'self.fail("stub {suite} failure")'
        path.write_text(
            (
                "import unittest\n"
                "from pathlib import Path\n\n"
                "class StubTest(unittest.TestCase):\n"
                "    def test_stub(self) -> None:\n"
                '        log = Path(__file__).resolve().parents[2] / ".python-test-runs.log"\n'
                '        with log.open("a", encoding="utf-8") as fh:\n'
                f'            fh.write("{suite}\\n")\n'
                f"        {assertion}\n"
            ),
            encoding="utf-8",
        )

    def _make_path_without_python3(self) -> str:
        fake_bin = Path(self.enterContext(tempfile.TemporaryDirectory()))
        for tool in ("bash", "cat", "chmod", "env", "git", "grep", "mkdir", "mktemp", "rm", "sed", "tail", "tr"):
            resolved = shutil.which(tool)
            if resolved:
                (fake_bin / tool).symlink_to(resolved)
        return str(fake_bin)

    def _make_git_show_failing_bin(self) -> Path:
        real_git = shutil.which("git")
        self.assertIsNotNone(real_git)
        fake_bin = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self._write_executable(
            fake_bin / "git",
            (
                "#!/usr/bin/env bash\n"
                'if [ "${1:-}" = "show" ]; then\n'
                '    echo "fatal: simulated git show failure" >&2\n'
                "    exit 128\n"
                "fi\n"
                f'exec "{real_git}" "$@"\n'
            ),
        )
        return fake_bin

    def _run_pre_commit_without_matc(
        self,
        repo: Path,
        *,
        path_override: str | None = None,
        path_prepend: Path | None = None,
        extra_env: dict[str, str] | None = None,
    ) -> subprocess.CompletedProcess[str]:
        env = dict(os.environ)
        env.pop("MATC", None)
        env.pop("ANDROID_HOME", None)
        env.pop("ANDROID_SDK_ROOT", None)
        if extra_env is not None:
            env.update(extra_env)

        if path_override is not None:
            env["PATH"] = path_override
        else:
            # Ensure matc is not discoverable on PATH even if installed on the host.
            path_entries = [
                entry
                for entry in env.get("PATH", "").split(os.pathsep)
                if entry and not (Path(entry) / "matc").exists()
            ]
            if path_prepend is not None:
                path_entries.insert(0, str(path_prepend))
            env["PATH"] = os.pathsep.join(path_entries)

        return subprocess.run(
            ["/bin/bash", str(repo / ".githooks/pre-commit")],
            cwd=repo,
            env=env,
            capture_output=True,
            text=True,
            check=False,
        )

    def test_non_filament_version_edit_bypasses_matc(self) -> None:
        repo = self._create_git_fixture()
        catalog = repo / "gradle/libs.versions.toml"
        original = catalog.read_text(encoding="utf-8")
        updated = original.replace('okhttp = "5.5.1"', 'okhttp = "5.5.2"', 1)
        self.assertNotEqual(original, updated)
        catalog.write_text(updated, encoding="utf-8")
        self._git(repo, "add", "gradle/libs.versions.toml")

        result = self._run_pre_commit_without_matc(repo)
        self.assertEqual(
            result.returncode,
            0,
            msg=f"Expected exit code 0.\nstdout:\n{result.stdout}\nstderr:\n{result.stderr}",
        )
        self.assertNotIn("Filament 'matc' binary not found", result.stderr)

    def test_filament_library_reference_edit_bypasses_matc(self) -> None:
        repo = self._create_git_fixture()
        catalog = repo / "gradle/libs.versions.toml"
        original = catalog.read_text(encoding="utf-8")
        target = 'filament-android = { module = "com.google.android.filament:filament-android", version.ref = "filament" }'
        self.assertIn(target, original)
        updated = original.replace(target, f"{target}  # comment", 1)
        catalog.write_text(updated, encoding="utf-8")
        self._git(repo, "add", "gradle/libs.versions.toml")

        result = self._run_pre_commit_without_matc(repo)
        self.assertEqual(
            result.returncode,
            0,
            msg=f"Expected exit code 0.\nstdout:\n{result.stdout}\nstderr:\n{result.stderr}",
        )
        self.assertNotIn("Filament 'matc' binary not found", result.stderr)

    def test_unstaged_filament_edit_does_not_trigger_matc(self) -> None:
        repo = self._create_git_fixture()
        catalog = repo / "gradle/libs.versions.toml"
        original = catalog.read_text(encoding="utf-8")
        staged_content = original.replace('okhttp = "5.5.1"', 'okhttp = "5.5.2"', 1)
        self.assertNotEqual(original, staged_content)
        catalog.write_text(staged_content, encoding="utf-8")
        self._git(repo, "add", "gradle/libs.versions.toml")

        # Modify filament only in the working tree (unstaged).
        unstaged_content = staged_content.replace('filament = "1.82.0"', 'filament = "1.83.0"', 1)
        self.assertNotEqual(staged_content, unstaged_content)
        catalog.write_text(unstaged_content, encoding="utf-8")

        result = self._run_pre_commit_without_matc(repo)
        self.assertEqual(
            result.returncode,
            0,
            msg=f"Expected exit code 0.\nstdout:\n{result.stdout}\nstderr:\n{result.stderr}",
        )
        self.assertNotIn("Filament 'matc' binary not found", result.stderr)

    def test_filament_version_edit_requires_matc(self) -> None:
        repo = self._create_git_fixture()
        catalog = repo / "gradle/libs.versions.toml"
        original = catalog.read_text(encoding="utf-8")
        updated = original.replace('filament = "1.82.0"', 'filament = "1.83.0"', 1)
        self.assertNotEqual(original, updated)
        catalog.write_text(updated, encoding="utf-8")
        self._git(repo, "add", "gradle/libs.versions.toml")

        result = self._run_pre_commit_without_matc(repo)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("Filament 'matc' binary not found", result.stderr)

    def test_deleted_filament_key_requires_matc(self) -> None:
        repo = self._create_git_fixture()
        catalog = repo / "gradle/libs.versions.toml"
        lines = catalog.read_text(encoding="utf-8").splitlines(keepends=True)
        filtered = [line for line in lines if not line.lstrip().startswith("filament =")]
        self.assertLess(len(filtered), len(lines))
        catalog.write_text("".join(filtered), encoding="utf-8")
        self._git(repo, "add", "gradle/libs.versions.toml")

        result = self._run_pre_commit_without_matc(repo)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("Filament 'matc' binary not found", result.stderr)

    def test_unborn_head_with_staged_filament_key_requires_matc(self) -> None:
        repo = self._create_git_fixture(initial_commit=False)
        self._git(repo, "add", "gradle/libs.versions.toml")

        result = self._run_pre_commit_without_matc(repo)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("Filament 'matc' binary not found", result.stderr)

    def test_materials_source_edit_requires_matc(self) -> None:
        repo = self._create_git_fixture()
        mat_file = repo / "materials/test_shader.mat"
        mat_file.parent.mkdir(parents=True, exist_ok=True)
        mat_file.write_text("material { name : Test }\n", encoding="utf-8")
        self._git(repo, "add", "materials/test_shader.mat")

        result = self._run_pre_commit_without_matc(repo)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("Filament 'matc' binary not found", result.stderr)

    def test_staged_compiled_filamat_asset_is_rejected(self) -> None:
        repo = self._create_git_fixture()
        filamat_file = repo / "app/src/main/assets/materials/test_shader.filamat"
        filamat_file.parent.mkdir(parents=True, exist_ok=True)
        filamat_file.write_bytes(b"FILAMAT_TEST")
        self._git(repo, "add", "-f", "app/src/main/assets/materials/test_shader.filamat")

        result = self._run_pre_commit_without_matc(repo)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("Compiled .filamat binaries must not be committed", result.stderr)

    def test_pnm_corrupted_staged_blob_fails_even_with_clean_working_tree(self) -> None:
        for ext, clean_bytes in (
            ("pgm", b"P5\n1 1\n255\n\x00"),
            ("ppm", b"P6\n1 1\n255\n\x01\x02\x03"),
        ):
            with self.subTest(ext=ext):
                repo = self._create_git_fixture()
                pnm_rel = f"core/src/test/resources/j2k/sample.{ext}"
                pnm_path = repo / pnm_rel
                pnm_path.parent.mkdir(parents=True, exist_ok=True)
                pnm_path.write_bytes(clean_bytes + b"\xef\xbf\xbd\xef\xbf\xbd")
                self._git(repo, "add", pnm_rel)

                # Overwrite working-tree file with clean bytes (unstaged).
                pnm_path.write_bytes(clean_bytes)

                result = self._run_pre_commit_without_matc(repo)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn("appears corrupted by UTF-8 U+FFFD replacement bytes", result.stderr)
                self.assertIn(pnm_rel, result.stderr)

    def test_pnm_clean_staged_blob_passes_even_with_corrupted_working_tree(self) -> None:
        for ext, clean_bytes in (
            ("pgm", b"P5\n1 1\n255\n\x00"),
            ("ppm", b"P6\n1 1\n255\n\x01\x02\x03"),
        ):
            with self.subTest(ext=ext):
                repo = self._create_git_fixture()
                pnm_rel = f"core/src/test/resources/j2k/sample.{ext}"
                pnm_path = repo / pnm_rel
                pnm_path.parent.mkdir(parents=True, exist_ok=True)
                pnm_path.write_bytes(clean_bytes)
                self._git(repo, "add", pnm_rel)

                # Corrupt only the working-tree file (unstaged).
                pnm_path.write_bytes(clean_bytes + b"\xef\xbf\xbd\xef\xbf\xbd")

                result = self._run_pre_commit_without_matc(repo)
                self.assertEqual(
                    result.returncode,
                    0,
                    msg=f"Expected exit code 0.\nstdout:\n{result.stdout}\nstderr:\n{result.stderr}",
                )

    def test_pnm_guard_fails_closed_when_python3_is_missing(self) -> None:
        repo = self._create_git_fixture()
        pnm_rel = "core/src/test/resources/j2k/sample.pgm"
        pnm_path = repo / pnm_rel
        pnm_path.parent.mkdir(parents=True, exist_ok=True)
        pnm_path.write_bytes(b"P5\n1 1\n255\n\x00")
        self._git(repo, "add", pnm_rel)

        result = self._run_pre_commit_without_matc(
            repo,
            path_override=self._make_path_without_python3(),
        )
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("python3", result.stderr)
        self.assertIn("inspect staged J2K PNM fixtures", result.stderr)

    def test_pnm_guard_fails_closed_when_git_show_fails(self) -> None:
        repo = self._create_git_fixture()
        pnm_rel = "core/src/test/resources/j2k/sample.pgm"
        pnm_path = repo / pnm_rel
        pnm_path.parent.mkdir(parents=True, exist_ok=True)
        pnm_path.write_bytes(b"P5\n1 1\n255\n\x00")
        self._git(repo, "add", pnm_rel)

        result = self._run_pre_commit_without_matc(
            repo,
            path_prepend=self._make_git_show_failing_bin(),
        )
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("failed to inspect staged J2K PNM fixture", result.stderr)

    def test_non_doc_commit_runs_python_unit_tests_for_ci_and_opensim(self) -> None:
        repo = self._create_git_fixture()
        helper = repo / "tools/ci/helper.py"
        helper.write_text("# change\n", encoding="utf-8")
        self._git(repo, "add", "tools/ci/helper.py")

        result = self._run_pre_commit_without_matc(repo)
        self.assertEqual(
            result.returncode,
            0,
            msg=f"Expected exit code 0.\nstdout:\n{result.stdout}\nstderr:\n{result.stderr}",
        )
        runs = (repo / ".python-test-runs.log").read_text(encoding="utf-8").splitlines()
        self.assertEqual(runs, ["tools/ci", "tools/opensim"])

    def test_failing_ci_python_tests_abort_pre_commit_before_gradle(self) -> None:
        repo = self._create_git_fixture()
        self._write_stub_python_test(repo / "tools/ci/test_stub.py", suite="tools/ci", passing=False)
        self._git(repo, "add", "tools/ci/test_stub.py")

        result = self._run_pre_commit_without_matc(repo)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("tools/ci Python unit tests failed", result.stderr)
        self.assertFalse((repo / ".gradlew-calls.log").exists())

    def test_failing_opensim_python_tests_abort_pre_commit_before_gradle(self) -> None:
        repo = self._create_git_fixture()
        self._write_stub_python_test(repo / "tools/opensim/test_stub.py", suite="tools/opensim", passing=False)
        self._git(repo, "add", "tools/opensim/test_stub.py")

        result = self._run_pre_commit_without_matc(repo)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("tools/opensim Python unit tests failed", result.stderr)
        self.assertFalse((repo / ".gradlew-calls.log").exists())

    def test_non_doc_commit_fails_closed_when_python3_is_missing(self) -> None:
        repo = self._create_git_fixture()
        helper = repo / "tools/ci/helper.py"
        helper.write_text("# change\n", encoding="utf-8")
        self._git(repo, "add", "tools/ci/helper.py")

        result = self._run_pre_commit_without_matc(
            repo,
            path_override=self._make_path_without_python3(),
        )
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("python3", result.stderr)
        self.assertFalse((repo / ".gradlew-calls.log").exists())

    def test_docs_only_commit_skips_python_tests_and_gradle(self) -> None:
        for doc_rel in ("README.md", "docs/notes.md"):
            with self.subTest(doc=doc_rel):
                repo = self._create_git_fixture()
                # Make both Python test suites fail to prove docs-only commits skip them.
                self._write_stub_python_test(repo / "tools/ci/test_stub.py", suite="tools/ci", passing=False)
                self._write_stub_python_test(
                    repo / "tools/opensim/test_stub.py", suite="tools/opensim", passing=False
                )
                doc_path = repo / doc_rel
                doc_path.parent.mkdir(parents=True, exist_ok=True)
                doc_path.write_text("# Docs update\n", encoding="utf-8")
                self._git(repo, "add", doc_rel)

                result = self._run_pre_commit_without_matc(repo)
                self.assertEqual(
                    result.returncode,
                    0,
                    msg=f"Expected exit code 0.\nstdout:\n{result.stdout}\nstderr:\n{result.stderr}",
                )
                self.assertIn("Docs-only changes staged", result.stdout)
                self.assertFalse((repo / ".python-test-runs.log").exists())
                self.assertFalse((repo / ".gradlew-calls.log").exists())

    def test_gradle_invocation_includes_android_test_compile_and_strict_verification(self) -> None:
        wear_tasks = (
            ":wear:testDebugUnitTest",
            ":wear:checkDebugAarMetadata",
            ":wear:checkReleaseAarMetadata",
            ":wear:lintDebug",
            ":wear:lintRelease",
        )
        for include_wear in (False, True):
            with self.subTest(include_wear=include_wear):
                repo = self._create_git_fixture()
                if include_wear:
                    wear_build = repo / "wear/build.gradle.kts"
                    wear_build.parent.mkdir(parents=True, exist_ok=True)
                    wear_build.write_text("// stub wear build\n", encoding="utf-8")
                kt_file = repo / "app/src/androidTest/kotlin/Dummy.kt"
                kt_file.parent.mkdir(parents=True, exist_ok=True)
                kt_file.write_text("class Dummy\n", encoding="utf-8")
                self._git(repo, "add", "app/src/androidTest/kotlin/Dummy.kt")

                result = self._run_pre_commit_without_matc(repo)
                self.assertEqual(
                    result.returncode,
                    0,
                    msg=f"Expected exit code 0.\nstdout:\n{result.stdout}\nstderr:\n{result.stderr}",
                )
                gradle_calls = (repo / ".gradlew-calls.log").read_text(encoding="utf-8").splitlines()
                self.assertEqual(len(gradle_calls), 2)
                main_args = gradle_calls[0].split()
                for expected in (
                    "spotlessCheck",
                    ":core:test",
                    ":core:settingsTest",
                    ":core:compileBenchmarkTestKotlin",
                    ":core:compileLiveTestKotlin",
                    ":mockgrid:test",
                    ":app:verifyDesignTokensParity",
                    ":app:testNativeTexcomp",
                    ":app:testNativeJ2k",
                    ":app:testNativeVorbis",
                    ":app:testDebugUnitTest",
                    ":app:compileDebugAndroidTestKotlin",
                    ":app:checkDebugAarMetadata",
                    ":app:checkReleaseAarMetadata",
                    ":app:lintDebug",
                    ":app:lintRelease",
                    "--dependency-verification=strict",
                    "--build-cache",
                ):
                    self.assertIn(expected, main_args)
                for wear_task in wear_tasks:
                    if include_wear:
                        self.assertIn(wear_task, main_args)
                    else:
                        self.assertNotIn(wear_task, main_args)
                self.assertNotIn("-PspotlessRatchetFrom=none", main_args)
                self.assertIn(":mockgrid:runOar", gradle_calls[1].split())

    def test_python_tests_unset_git_local_env_vars_without_affecting_later_hook_steps(self) -> None:
        repo = self._create_git_fixture()
        for suite, rel_path in (
            ("tools/ci", "tools/ci/test_stub.py"),
            ("tools/opensim", "tools/opensim/test_stub.py"),
        ):
            (repo / rel_path).write_text(
                (
                    "import os\n"
                    "import unittest\n"
                    "from pathlib import Path\n\n"
                    "class EnvIsolationTest(unittest.TestCase):\n"
                    "    def test_git_local_env_vars_unset(self) -> None:\n"
                    '        for var in ("GIT_INDEX_FILE", "GIT_DIR", "GIT_WORK_TREE"):\n'
                    "            self.assertNotIn(var, os.environ)\n"
                    '        log = Path(__file__).resolve().parents[2] / ".python-test-runs.log"\n'
                    '        with log.open("a", encoding="utf-8") as fh:\n'
                    f'            fh.write("{suite}\\n")\n'
                ),
                encoding="utf-8",
            )

        # Stage a filament version bump in a temporary alternate Git index (matching `git commit -o`)
        # so Step 5's `git show :gradle/libs.versions.toml` must still see the parent's GIT_INDEX_FILE.
        alt_index = Path(self.enterContext(tempfile.TemporaryDirectory())) / "alt.index"
        shutil.copy2(repo / ".git/index", alt_index)
        catalog_path = repo / "gradle/libs.versions.toml"
        original_catalog = catalog_path.read_text(encoding="utf-8")
        updated_catalog = original_catalog.replace('filament = "', 'filament = "99.', 1)
        self.assertNotEqual(original_catalog, updated_catalog)
        catalog_path.write_text(updated_catalog, encoding="utf-8")
        alt_env = dict(os.environ)
        alt_env["GIT_INDEX_FILE"] = str(alt_index)
        subprocess.run(
            ["git", "add", "gradle/libs.versions.toml"],
            cwd=repo,
            env=alt_env,
            check=True,
            capture_output=True,
            text=True,
        )

        result = self._run_pre_commit_without_matc(
            repo,
            extra_env={
                "GIT_INDEX_FILE": str(alt_index),
                "GIT_DIR": str(repo / ".git"),
                "GIT_WORK_TREE": str(repo),
            },
        )
        # Both Python suites must have run with Git local env vars unset...
        runs = (repo / ".python-test-runs.log").read_text(encoding="utf-8").splitlines()
        self.assertEqual(runs, ["tools/ci", "tools/opensim"])
        # ...and Step 5 must still have used the parent's GIT_INDEX_FILE to detect the staged filament bump.
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("Filament 'matc' binary not found", result.stderr)

    def test_formatter_config_staged_runs_unratcheted_spotless(self) -> None:
        for rel_path in (
            ".editorconfig",
            "build.gradle.kts",
            "build.gradle",
            "gradle/libs.versions.toml",
        ):
            with self.subTest(formatter_config=rel_path):
                repo = self._create_git_fixture()
                target = repo / rel_path
                target.parent.mkdir(parents=True, exist_ok=True)
                existing = target.read_text(encoding="utf-8") if target.exists() else ""
                target.write_text(existing + "\n# formatter config edit\n", encoding="utf-8")
                self._git(repo, "add", rel_path)

                result = self._run_pre_commit_without_matc(repo)
                self.assertEqual(
                    result.returncode,
                    0,
                    msg=f"Expected exit code 0 for {rel_path}.\nstdout:\n{result.stdout}\nstderr:\n{result.stderr}",
                )
                self.assertIn("-PspotlessRatchetFrom=none", result.stdout)
                gradle_calls = (repo / ".gradlew-calls.log").read_text(encoding="utf-8").splitlines()
                self.assertEqual(len(gradle_calls), 2)
                self.assertIn("-PspotlessRatchetFrom=none", gradle_calls[0].split())
                self.assertNotIn("-PspotlessRatchetFrom=none", gradle_calls[1].split())

    def test_non_formatter_config_or_no_staged_files_omits_unratcheted_spotless(self) -> None:
        for rel_path in (
            None,
            "app/build.gradle.kts",
            "core/src/main/kotlin/Example.kt",
        ):
            with self.subTest(staged_path=rel_path):
                repo = self._create_git_fixture()
                if rel_path is not None:
                    target = repo / rel_path
                    target.parent.mkdir(parents=True, exist_ok=True)
                    target.write_text("// edit\n", encoding="utf-8")
                    self._git(repo, "add", rel_path)

                result = self._run_pre_commit_without_matc(repo)
                self.assertEqual(
                    result.returncode,
                    0,
                    msg=f"Expected exit code 0 for {rel_path}.\nstdout:\n{result.stdout}\nstderr:\n{result.stderr}",
                )
                gradle_calls = (repo / ".gradlew-calls.log").read_text(encoding="utf-8").splitlines()
                self.assertEqual(len(gradle_calls), 2)
                self.assertNotIn("-PspotlessRatchetFrom=none", gradle_calls[0].split())

    def test_unsorted_wear_string_catalog_fails_pre_commit_even_without_app_res(self) -> None:
        repo = self._create_git_fixture()
        sort_dest = repo / "tools/ci/sort_string_catalogs.py"
        shutil.copy2(REPO_ROOT / "tools/ci/sort_string_catalogs.py", sort_dest)

        wear_strings = repo / "wear/src/main/res/values/strings.xml"
        wear_strings.parent.mkdir(parents=True, exist_ok=True)
        wear_strings.write_text(
            '<?xml version="1.0" encoding="utf-8"?>\n'
            "<resources>\n"
            '    <string name="wear_z">Z</string>\n'
            '    <string name="wear_a">A</string>\n'
            "</resources>\n",
            encoding="utf-8",
        )
        self._git(repo, "add", "wear/src/main/res/values/strings.xml")

        result = self._run_pre_commit_without_matc(repo)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("not alphabetically sorted", result.stderr)
        self.assertIn("wear/src/main/res/values/strings.xml", result.stderr)
        self.assertFalse((repo / ".gradlew-calls.log").exists())

    def test_sorted_wear_string_catalog_passes_pre_commit_without_app_res(self) -> None:
        repo = self._create_git_fixture()
        sort_dest = repo / "tools/ci/sort_string_catalogs.py"
        shutil.copy2(REPO_ROOT / "tools/ci/sort_string_catalogs.py", sort_dest)

        wear_strings = repo / "wear/src/main/res/values/strings.xml"
        wear_strings.parent.mkdir(parents=True, exist_ok=True)
        wear_strings.write_text(
            '<?xml version="1.0" encoding="utf-8"?>\n'
            "<resources>\n"
            '    <string name="wear_a">A</string>\n'
            '    <string name="wear_z">Z</string>\n'
            "</resources>\n",
            encoding="utf-8",
        )
        self._git(repo, "add", "wear/src/main/res/values/strings.xml")

        result = self._run_pre_commit_without_matc(repo)
        self.assertEqual(
            result.returncode,
            0,
            msg=f"Expected exit code 0.\nstdout:\n{result.stdout}\nstderr:\n{result.stderr}",
        )
        self.assertIn("all 1 string catalog(s) are alphabetically sorted", result.stdout)


if __name__ == "__main__":
    unittest.main()
