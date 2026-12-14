#!/usr/bin/env python3
"""Unit tests for .githooks/pre-commit Filament matc trigger scoping."""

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

        # Stub repository guardrails and Gradle wrapper so tests focus on the matc gate.
        self._write_executable(
            repo / "tools/ci/check_repo_guardrails.sh",
            "#!/usr/bin/env bash\nexit 0\n",
        )
        self._write_executable(
            repo / "gradlew",
            (
                "#!/usr/bin/env bash\n"
                "set -euo pipefail\n"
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

        # Provide a stub Android SDK directory so step 5 succeeds when matc is bypassed.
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
                "gradlew",
            )
            self._git(repo, "commit", "-m", "Initial fixture commit")

        return repo

    def _run_pre_commit_without_matc(self, repo: Path) -> subprocess.CompletedProcess[str]:
        env = dict(os.environ)
        env.pop("MATC", None)
        env.pop("ANDROID_HOME", None)
        env.pop("ANDROID_SDK_ROOT", None)

        # Ensure matc is not discoverable on PATH even if installed on the host.
        path_entries = [
            entry
            for entry in env.get("PATH", "").split(os.pathsep)
            if entry and not (Path(entry) / "matc").exists()
        ]
        env["PATH"] = os.pathsep.join(path_entries)

        return subprocess.run(
            [str(repo / ".githooks/pre-commit")],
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
        unstaged_content = staged_content.replace('filament = "1.81.1"', 'filament = "1.82.0"', 1)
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
        updated = original.replace('filament = "1.81.1"', 'filament = "1.82.0"', 1)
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

    def test_compiled_filamat_asset_edit_requires_matc(self) -> None:
        repo = self._create_git_fixture()
        filamat_file = repo / "app/src/main/assets/materials/test_shader.filamat"
        filamat_file.parent.mkdir(parents=True, exist_ok=True)
        filamat_file.write_bytes(b"FILAMAT_TEST")
        self._git(repo, "add", "app/src/main/assets/materials/test_shader.filamat")

        result = self._run_pre_commit_without_matc(repo)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("Filament 'matc' binary not found", result.stderr)


if __name__ == "__main__":
    unittest.main()
