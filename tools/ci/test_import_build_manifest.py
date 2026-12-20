#!/usr/bin/env python3
"""Unit tests for tools/ci/import_build_manifest.py."""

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

import import_build_manifest as manifest  # noqa: E402


class ImportBuildManifestUnitTest(unittest.TestCase):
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

    def _populate_files(self, root: Path, rel_paths: list[str]) -> None:
        for rel in rel_paths:
            path = root / rel
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text("", encoding="utf-8")

    def _run_main(self, argv: list[str]) -> tuple[int, str, str]:
        stdout = io.StringIO()
        stderr = io.StringIO()
        with contextlib.redirect_stdout(stdout), contextlib.redirect_stderr(stderr):
            code = manifest.main(argv)
        return code, stdout.getvalue(), stderr.getvalue()

    def test_canonical_constants_match_expected_import_build_allowlist(self) -> None:
        self.assertEqual(
            manifest.IMPORT_BUILD_PREFIXES,
            (
                "app/src/main/",
                "app/src/debug/",
                "core/src/main/",
                "gradle/",
                "materials/",
            ),
        )
        self.assertEqual(
            manifest.IMPORT_BUILD_EXCLUDED_PREFIXES,
            ("app/src/main/design-tokens/",),
        )
        self.assertEqual(
            manifest.IMPORT_BUILD_EXCLUDED_EXACT_FILES,
            frozenset({"materials/README.md"}),
        )
        self.assertIn(".gitattributes", manifest.IMPORT_BUILD_EXACT_FILES)
        self.assertIn("LICENSE", manifest.IMPORT_BUILD_EXACT_FILES)
        self.assertIn(".gitignore", manifest.IMPORT_BUILD_EXACT_FILES)
        self.assertIn("compose_stability.conf", manifest.IMPORT_BUILD_EXACT_FILES)
        self.assertIn("tools/compile_materials.sh", manifest.IMPORT_BUILD_EXACT_FILES)
        self.assertIn("tools/ci/filament_matc.sha256", manifest.IMPORT_BUILD_EXACT_FILES)
        self.assertIn("tools/ci/setup_filament_matc.sh", manifest.IMPORT_BUILD_EXACT_FILES)
        self.assertNotIn("mockgrid/build.gradle.kts", manifest.IMPORT_BUILD_EXACT_FILES)
        self.assertNotIn(".editorconfig", manifest.IMPORT_BUILD_EXACT_FILES)

    def test_normalize_rel_path(self) -> None:
        cases = [
            ("app/src/main/kotlin/Foo.kt", "app/src/main/kotlin/Foo.kt"),
            ("./app/src/main/kotlin/Foo.kt", "app/src/main/kotlin/Foo.kt"),
            ("././gradle/libs.versions.toml", "gradle/libs.versions.toml"),
            ("/settings.gradle.kts", "settings.gradle.kts"),
            ("/./.gitattributes", ".gitattributes"),
            (r"app\src\main\kotlin\Foo.kt", "app/src/main/kotlin/Foo.kt"),
            (r".\core\build.gradle.kts", "core/build.gradle.kts"),
        ]
        for raw, expected in cases:
            with self.subTest(raw=raw):
                self.assertEqual(manifest.normalize_rel_path(raw), expected)

    def test_is_import_build_path(self) -> None:
        included = [
            "app/src/main/kotlin/App.kt",
            "app/src/debug/AndroidManifest.xml",
            "core/src/main/kotlin/Core.kt",
            "gradle/libs.versions.toml",
            "materials/prim.mat",
            "materials/include/atmosphere.glsl",
            ".gitattributes",
            ".gitignore",
            "LICENSE",
            "app/build.gradle.kts",
            "build.gradle.kts",
            "compose_stability.conf",
            "core/build.gradle.kts",
            "gradle.properties",
            "gradlew",
            "gradlew.bat",
            "settings.gradle.kts",
            "tools/compile_materials.sh",
            "tools/ci/filament_matc.sha256",
            "tools/ci/setup_filament_matc.sh",
            "./LICENSE",
            r"app\src\main\res\values\strings.xml",
        ]
        excluded = [
            "app/src/main/design-tokens/canonical-tokens.json",
            "app/src/main/design-tokens/skin-contracts.v1.json",
            "materials/README.md",
            "./materials/README.md",
            r"app\src\main\design-tokens\canonical-tokens.json",
            "mockgrid/build.gradle.kts",
            ".editorconfig",
            "app/src/test/kotlin/AppTest.kt",
            "core/src/test/kotlin/CoreTest.kt",
            "mockgrid/src/main/kotlin/MockGrid.kt",
            "docs/README.md",
            "tools/ci/import_build_manifest.py",
            "README.md",
            "AGENTS.md",
        ]
        for rel in included:
            with self.subTest(included=rel):
                self.assertTrue(manifest.is_import_build_path(rel))
        for rel in excluded:
            with self.subTest(excluded=rel):
                self.assertFalse(manifest.is_import_build_path(rel))

    def test_enumerate_filesystem_fallback_excludes_non_allowlisted_and_build_dirs(self) -> None:
        fixture = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self._populate_files(
            fixture,
            [
                "LICENSE",
                ".gitattributes",
                ".editorconfig",
                "mockgrid/build.gradle.kts",
                "app/src/main/kotlin/App.kt",
                "app/src/main/design-tokens/canonical-tokens.json",
                "app/src/main/design-tokens/skin-contracts.v1.json",
                "app/src/main/build/generated.kt",
                "gradle/libs.versions.toml",
                "materials/prim.mat",
                "materials/README.md",
                "tools/compile_materials.sh",
                "tools/ci/filament_matc.sha256",
                "tools/ci/setup_filament_matc.sh",
                "tools/ci/import_build_manifest.py",
                "docs/guide.md",
            ],
        )

        files = manifest.enumerate_import_build_files(fixture)
        self.assertEqual(
            files,
            [
                ".gitattributes",
                "LICENSE",
                "app/src/main/kotlin/App.kt",
                "gradle/libs.versions.toml",
                "materials/prim.mat",
                "tools/ci/filament_matc.sha256",
                "tools/ci/setup_filament_matc.sh",
                "tools/compile_materials.sh",
            ],
        )

    def test_enumerate_git_index_and_git_ref(self) -> None:
        repo = self._init_git_repo()
        self._populate_files(
            repo,
            [
                "LICENSE",
                ".gitattributes",
                ".editorconfig",
                "mockgrid/build.gradle.kts",
                "app/src/main/kotlin/First.kt",
                "app/src/main/design-tokens/canonical-tokens.json",
                "materials/README.md",
            ],
        )
        self._git(repo, "add", ".")
        self._git(repo, "commit", "-m", "initial")
        first_sha = self._git(repo, "rev-parse", "HEAD").stdout.strip()

        self._populate_files(
            repo,
            [
                "core/src/main/kotlin/Staged.kt",
                "app/src/main/kotlin/Untracked.kt",
            ],
        )
        self._git(repo, "add", "core/src/main/kotlin/Staged.kt")

        self.assertEqual(
            manifest.enumerate_import_build_files(repo),
            [
                ".gitattributes",
                "LICENSE",
                "app/src/main/kotlin/First.kt",
                "core/src/main/kotlin/Staged.kt",
            ],
        )
        self.assertEqual(
            manifest.enumerate_import_build_files(repo, git_ref=first_sha),
            [
                ".gitattributes",
                "LICENSE",
                "app/src/main/kotlin/First.kt",
            ],
        )

    def test_cli_newline_and_print0_modes(self) -> None:
        fixture = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self._populate_files(
            fixture,
            [
                "LICENSE",
                ".gitattributes",
                ".editorconfig",
                "app/src/main/kotlin/App.kt",
            ],
        )

        code, stdout, stderr = self._run_main(["--repo-root", str(fixture)])
        self.assertEqual(code, 0)
        self.assertEqual(stderr, "")
        self.assertEqual(
            stdout,
            ".gitattributes\nLICENSE\napp/src/main/kotlin/App.kt\n",
        )

        code0, stdout0, stderr0 = self._run_main(["--repo-root", str(fixture), "--print0"])
        self.assertEqual(code0, 0)
        self.assertEqual(stderr0, "")
        self.assertEqual(
            stdout0,
            ".gitattributes\0LICENSE\0app/src/main/kotlin/App.kt\0",
        )

    def test_cli_invalid_git_ref_returns_nonzero(self) -> None:
        repo = self._init_git_repo()
        self._populate_files(repo, ["LICENSE"])
        self._git(repo, "add", ".")
        self._git(repo, "commit", "-m", "initial")

        code, stdout, stderr = self._run_main(
            ["--repo-root", str(repo), "--git-ref", "nonexistent-ref-12345"]
        )
        self.assertEqual(code, 1)
        self.assertEqual(stdout, "")
        self.assertIn("import_build_manifest error:", stderr)


if __name__ == "__main__":
    unittest.main()
