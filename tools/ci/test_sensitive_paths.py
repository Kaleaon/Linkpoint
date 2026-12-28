#!/usr/bin/env python3
"""Unit tests for tools/ci/sensitive_paths.py."""

from __future__ import annotations

import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import sensitive_paths as sp  # noqa: E402

REPO_ROOT = Path(__file__).resolve().parents[2]


class NormalizeRepoPathTest(unittest.TestCase):
    def test_normalizes_slashes_prefixes_and_whitespace(self) -> None:
        self.assertEqual(
            sp.normalize_repo_path("  ./app\\src\\main\\AndroidManifest.xml  "),
            "app/src/main/AndroidManifest.xml",
        )
        self.assertEqual(
            sp.normalize_repo_path("././core/src/main/kotlin/app/linkpoint/core/ViewerSession.kt"),
            "core/src/main/kotlin/app/linkpoint/core/ViewerSession.kt",
        )
        self.assertEqual(sp.normalize_repo_path("/.github/CODEOWNERS"), ".github/CODEOWNERS")
        self.assertEqual(sp.normalize_repo_path("   "), "")


class PolicyLoaderTest(unittest.TestCase):
    def _write_policy(self, content: str) -> Path:
        tmpdir = Path(self.enterContext(tempfile.TemporaryDirectory()))
        policy_file = tmpdir / "sensitive-paths.json"
        policy_file.write_text(content, encoding="utf-8")
        return policy_file

    def test_loads_repo_policy_and_owners(self) -> None:
        policy = sp.load_sensitive_path_policy(repo_root=REPO_ROOT)
        for category in sp.REQUIRED_SENSITIVE_CATEGORIES:
            self.assertIn(category, policy)
            self.assertTrue(policy[category])

        default_owners, category_owners = sp.load_sensitive_path_owners(repo_root=REPO_ROOT)
        self.assertIn("kaleaon", default_owners)
        for category in sp.REQUIRED_SENSITIVE_CATEGORIES:
            self.assertIn("kaleaon", category_owners[category])

    def test_rejects_malformed_or_incomplete_policy_schemas(self) -> None:
        invalid_payloads = (
            "not valid json",
            json.dumps(["not", "an", "object"]),
            json.dumps({"version": 1, "categories": {}}),
            json.dumps({
                "version": 1,
                "categories": {
                    "core_protocol": {"paths": ["core/"]},
                    "security": {"paths": [".github/workflows/"]},
                },
            }),
            json.dumps({
                "version": 1,
                "categories": {
                    "core_protocol": {"paths": []},
                    "filament_rendering": {"paths": ["materials/"]},
                    "security": {"paths": [".github/workflows/"]},
                },
            }),
            json.dumps({
                "version": 1,
                "categories": {
                    "core_protocol": "not-a-dict",
                    "filament_rendering": {"paths": ["materials/"]},
                    "security": {"paths": [".github/workflows/"]},
                },
            }),
        )
        for payload in invalid_payloads:
            with self.subTest(payload=payload[:60]):
                policy_file = self._write_policy(payload)
                with self.assertRaises((ValueError, json.JSONDecodeError)):
                    sp.load_sensitive_path_policy(policy_path=policy_file)

    def test_owners_loader_normalizes_and_falls_back_to_default_owners(self) -> None:
        policy_file = self._write_policy(json.dumps({
            "version": 1,
            "default_owners": ["@DefaultLead"],
            "categories": {
                "core_protocol": {"owners": ["@Alice", "  @BOB  "], "paths": ["core/"]},
                "filament_rendering": {"paths": ["materials/"]},
                "security": {"owners": [], "paths": ["tools/ci/"]},
            },
        }))
        default_owners, category_owners = sp.load_sensitive_path_owners(policy_path=policy_file)
        self.assertEqual(default_owners, {"defaultlead"})
        self.assertEqual(category_owners["core_protocol"], {"alice", "bob"})
        self.assertEqual(category_owners["filament_rendering"], {"defaultlead"})
        self.assertEqual(category_owners["security"], {"defaultlead"})

    def test_owners_loader_rejects_missing_default_owners(self) -> None:
        policy_file = self._write_policy(json.dumps({
            "version": 1,
            "default_owners": [],
            "categories": {
                "core_protocol": {"paths": ["core/"]},
                "filament_rendering": {"paths": ["materials/"]},
                "security": {"paths": ["tools/ci/"]},
            },
        }))
        with self.assertRaises(ValueError):
            sp.load_sensitive_path_owners(policy_path=policy_file)


class GlobAndClassificationTest(unittest.TestCase):
    def test_codeowners_glob_matching(self) -> None:
        self.assertTrue(sp.path_matches_pattern("app/src/main/AndroidManifest.xml", "**/AndroidManifest.xml"))
        self.assertTrue(sp.path_matches_pattern("AndroidManifest.xml", "**/AndroidManifest.xml"))
        self.assertFalse(sp.path_matches_pattern("app/src/main/FakeAndroidManifest.xml", "**/AndroidManifest.xml"))

        self.assertTrue(sp.path_matches_pattern("app/src/main/kotlin/McpBridge.kt", "**/Mcp*.kt"))
        self.assertFalse(sp.path_matches_pattern("app/Mcp/Nested.kt", "**/Mcp*.kt"))

        self.assertTrue(sp.path_matches_pattern("app/src/main/cpp/texcomp.cpp", "app/src/main/cpp/"))
        self.assertFalse(sp.path_matches_pattern("app/src/main/cpp_other/texcomp.cpp", "app/src/main/cpp/"))

        self.assertTrue(sp.path_matches_pattern("app/a1.kt", "app/a[0-9].kt"))
        self.assertFalse(sp.path_matches_pattern("app/ax.kt", "app/a[0-9].kt"))
        self.assertTrue(sp.path_matches_pattern("app/ax.kt", "app/a[!0-9].kt"))

        self.assertFalse(sp.path_matches_pattern("", "materials/"))
        self.assertFalse(sp.path_matches_pattern("materials/a.mat", "/"))

    def test_find_sensitive_paths_returns_sorted_unique_normalized_paths(self) -> None:
        policy = sp.load_sensitive_path_policy(repo_root=REPO_ROOT)
        matches = sp.find_sensitive_paths(
            [
                "./app/src/main/cpp/texcomp.cpp",
                "app/src/main/res/values/strings.xml",
                "app/src/main/cpp/texcomp.cpp",
                ".github/CODEOWNERS",
            ],
            policy,
        )
        self.assertEqual(matches, (".github/CODEOWNERS", "app/src/main/cpp/texcomp.cpp"))

    def test_classify_sensitive_paths_fails_closed_on_missing_or_invalid_policy(self) -> None:
        missing = sp.classify_sensitive_paths(["README.md"], policy_path="/nonexistent/sensitive-paths.json")
        self.assertTrue(missing["sensitive"])
        self.assertEqual(missing["sensitive_categories"], ["policy_unavailable"])
        self.assertFalse(missing["automerge_eligible"])

        missing_diff = sp.classify_sensitive_paths(None)
        self.assertTrue(missing_diff["sensitive"])
        self.assertEqual(missing_diff["sensitive_categories"], ["diff_unavailable"])
        self.assertFalse(missing_diff["automerge_eligible"])

        empty = sp.classify_sensitive_paths([])
        self.assertFalse(empty["sensitive"])
        self.assertEqual(empty["sensitive_categories"], [])
        self.assertTrue(empty["automerge_eligible"])

        empty_missing_policy = sp.classify_sensitive_paths([], policy_path="/nonexistent/sensitive-paths.json")
        self.assertTrue(empty_missing_policy["sensitive"])
        self.assertEqual(empty_missing_policy["sensitive_categories"], ["policy_unavailable"])
        self.assertFalse(empty_missing_policy["automerge_eligible"])

    def test_actions_gradle_helper_scripts_and_revyl_are_classified_as_security(self) -> None:
        newly_protected_paths = (
            ".github/actions/setup-android-sdk/action.yml",
            ".github/actions/setup-android-gmd/action.yml",
            ".github/actions/setup-filament-matc/action.yml",
            ".github/dependabot.yml",
            ".revyl/config.yaml",
            ".githooks/pre-commit",
            ".githooks/pre-push",
            "build.gradle.kts",
            "settings.gradle.kts",
            "gradlew",
            "gradlew.bat",
            "gradle/wrapper/gradle-wrapper.properties",
            "gradle/wrapper/gradle-wrapper.jar",
            "gradle/signing.gradle.kts",
            "core/build.gradle.kts",
            "mockgrid/build.gradle.kts",
            "macrobenchmark/build.gradle.kts",
            "tools/opensim/install_libgdiplus.sh",
            "tools/opensim/live.py",
            "tools/compile_materials.sh",
        )
        policy = sp.load_sensitive_path_policy(repo_root=REPO_ROOT)
        for path in newly_protected_paths:
            with self.subTest(path=path):
                result = sp.classify_sensitive_paths([path], policy=policy)
                self.assertTrue(result["sensitive"])
                self.assertEqual(result["sensitive_categories"], ["security"])
                self.assertFalse(result["automerge_eligible"])

    def test_tools_ci_scripts_and_checksum_are_protected_while_allowlist_is_not(self) -> None:
        policy = sp.load_sensitive_path_policy(repo_root=REPO_ROOT)
        protected_ci_paths = (
            "tools/ci/audit_open_prs.py",
            "tools/ci/detect_ci_changes.py",
            "tools/ci/check_repo_guardrails.sh",
            "tools/ci/setup_filament_matc.sh",
            "tools/ci/filament_matc.sha256",
        )
        for path in protected_ci_paths:
            with self.subTest(protected=path):
                result = sp.classify_sensitive_paths([path], policy=policy)
                self.assertTrue(result["sensitive"])
                self.assertEqual(result["sensitive_categories"], ["security"])
                self.assertFalse(result["automerge_eligible"])

        allowlist_result = sp.classify_sensitive_paths(
            ["tools/ci/composable_size_allowlist.txt"],
            policy=policy,
        )
        self.assertFalse(allowlist_result["sensitive"])
        self.assertEqual(allowlist_result["sensitive_categories"], [])
        self.assertTrue(allowlist_result["automerge_eligible"])

    def test_all_tracked_gradle_scripts_are_classified_as_security(self) -> None:
        tracked_output = subprocess.check_output(
            ["git", "ls-files", "--", "*.gradle", "*.gradle.kts"],
            cwd=REPO_ROOT,
            text=True,
        )
        gradle_scripts = [line.strip() for line in tracked_output.splitlines() if line.strip()]
        self.assertIn("gradle/signing.gradle.kts", gradle_scripts)

        policy = sp.load_sensitive_path_policy(repo_root=REPO_ROOT)
        for path in gradle_scripts:
            with self.subTest(gradle_script=path):
                result = sp.classify_sensitive_paths([path], policy=policy)
                self.assertTrue(result["sensitive"])
                self.assertEqual(result["sensitive_categories"], ["security"])
                self.assertFalse(result["automerge_eligible"])


if __name__ == "__main__":
    unittest.main()
