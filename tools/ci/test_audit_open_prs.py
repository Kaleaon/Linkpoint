#!/usr/bin/env python3
"""Unit tests for tools/ci/audit_open_prs.py."""

from __future__ import annotations

import contextlib
import io
import json
import subprocess
import sys
import tempfile
import unittest
from contextlib import redirect_stderr
from datetime import datetime, timezone
from pathlib import Path
from typing import Any
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent))
import audit_open_prs as audit  # noqa: E402
import detect_ci_changes as detector  # noqa: E402
import sensitive_paths as sp  # noqa: E402

REPO_ROOT = Path(__file__).resolve().parents[2]
RULESET_PATH = REPO_ROOT / ".github/rulesets/main-protection.json"
SENSITIVE_PATHS_FILE = REPO_ROOT / ".github/sensitive-paths.json"
PR_AUDIT_WORKFLOW_PATH = REPO_ROOT / ".github/workflows/pr-audit.yml"


def make_passing_checks(
    required_checks: tuple[str, ...] = audit.DEFAULT_REQUIRED_CHECKS,
) -> tuple[dict[str, Any], ...]:
    return tuple(
        {
            "__typename": "CheckRun",
            "name": name,
            "status": "COMPLETED",
            "conclusion": "SUCCESS",
            "startedAt": "2026-12-14T10:00:00Z",
            "completedAt": "2026-12-14T10:15:00Z",
        }
        for name in required_checks
    )


def make_pr(**overrides: Any) -> audit.PullRequestSnapshot:
    defaults: dict[str, Any] = {
        "node_id": "PR_kwDO_test_1",
        "number": 101,
        "title": "Improve HUD layout spacing",
        "url": "https://github.com/Kaleaon/Linkpoint-Android/pull/101",
        "is_draft": False,
        "is_cross_repository": False,
        "mergeable": "MERGEABLE",
        "merge_state_status": "BEHIND",
        "base_ref_name": "main",
        "base_ref_oid": "1111111111111111111111111111111111111111",
        "head_ref_name": "feature/hud-spacing",
        "head_ref_oid": "2222222222222222222222222222222222222222",
        "auto_merge_enabled": False,
        "in_merge_queue": False,
        "labels": (),
        "changed_files": ("app/src/main/kotlin/app/linkpoint/viewer/ui/HudScreen.kt",),
        "files_complete": True,
        "unresolved_thread_count": 0,
        "threads_complete": True,
        "check_contexts": make_passing_checks(),
        "comments": (),
        "behind_by": 2,
        "conflicting_files": (),
    }
    defaults.update(overrides)
    return audit.PullRequestSnapshot(**defaults)


class RecordingClient:
    """In-memory fake GitHubClient that records all mutating API calls."""

    def __init__(self) -> None:
        self.calls: list[tuple[str, Any]] = []

    def add_labels(self, pr_number: int, labels: tuple[str, ...]) -> None:
        self.calls.append(("add_labels", pr_number, list(labels)))

    def remove_label(self, pr_number: int, label: str) -> None:
        self.calls.append(("remove_label", pr_number, label))

    def create_comment(self, pr_number: int, body: str) -> None:
        self.calls.append(("create_comment", pr_number, body))

    def update_comment(self, comment_id: int, body: str) -> None:
        self.calls.append(("update_comment", comment_id, body))

    def enable_auto_merge(self, pull_request_id: str, merge_method: str) -> None:
        self.calls.append(("enable_auto_merge", pull_request_id, merge_method))

    def disable_auto_merge(self, pull_request_id: str) -> None:
        self.calls.append(("disable_auto_merge", pull_request_id))

    def merge_pull_request(
        self,
        pull_request_id: str,
        merge_method: str,
        expected_head_oid: str,
    ) -> None:
        self.calls.append(
            ("merge_pull_request", pull_request_id, merge_method, expected_head_oid)
        )


class RulesetConfigTest(unittest.TestCase):
    def test_loads_required_checks_and_merge_method_from_repo_ruleset(self) -> None:
        checks, merge_method = audit.load_ruleset_config(RULESET_PATH)
        self.assertEqual(set(checks), set(audit.DEFAULT_REQUIRED_CHECKS))
        self.assertEqual(len(checks), 3)
        self.assertEqual(merge_method, "MERGE")

    def test_fallback_merge_method_is_merge_when_ruleset_missing_or_incomplete(self) -> None:
        self.assertEqual(audit.DEFAULT_MERGE_METHOD, "MERGE")
        with tempfile.TemporaryDirectory() as tmpdir:
            missing_path = Path(tmpdir) / "nonexistent.json"
            checks, merge_method = audit.load_ruleset_config(missing_path)
            self.assertEqual(checks, audit.DEFAULT_REQUIRED_CHECKS)
            self.assertEqual(merge_method, "MERGE")

            incomplete_path = Path(tmpdir) / "incomplete.json"
            incomplete_path.write_text('{"rules": []}\n', encoding="utf-8")
            checks2, merge_method2 = audit.load_ruleset_config(incomplete_path)
            self.assertEqual(checks2, audit.DEFAULT_REQUIRED_CHECKS)
            self.assertEqual(merge_method2, "MERGE")


class ParseArgsTest(unittest.TestCase):
    def test_sensitive_paths_flag_defaults_and_overrides(self) -> None:
        default_args = audit.parse_args([])
        self.assertEqual(default_args.sensitive_paths, ".github/sensitive-paths.json")

        custom_args = audit.parse_args(["--sensitive-paths", "custom/policy.json"])
        self.assertEqual(custom_args.sensitive_paths, "custom/policy.json")


class ProtectedPathExclusionTest(unittest.TestCase):
    def test_no_hardcoded_protected_path_tuples_exist(self) -> None:
        self.assertFalse(hasattr(audit, "PROTECTED_PATH_PREFIXES"))
        self.assertFalse(hasattr(audit, "PROTECTED_PATH_GLOBS"))

    def test_all_required_protected_paths_are_excluded(self) -> None:
        protected_samples = (
            # core_protocol
            "core/src/main/kotlin/app/linkpoint/core/net/UdpCircuit.kt",
            "core/src/main/kotlin/app/linkpoint/core/login/LoginClient.kt",
            "core/src/main/kotlin/app/linkpoint/core/sim/RegionState.kt",
            "core/src/main/kotlin/app/linkpoint/core/voice/VoiceClient.kt",
            "core/src/main/kotlin/app/linkpoint/core/inventory/InventoryStore.kt",
            "core/src/main/kotlin/app/linkpoint/core/appearance/AppearanceManager.kt",
            "./core/src/main/kotlin/app/linkpoint/core/ViewerSession.kt",
            # filament_rendering (including previously uncovered world/ and cpp/)
            "app/src/main/kotlin/app/linkpoint/viewer/world/FilamentWorldRenderer.kt",
            "materials/pbr_standard.mat",
            "app/src/main/assets/materials/pbr_standard.filamat",
            "app/src/main/cpp/linkpoint_texcomp.cpp",
            # security (including all previously uncovered security patterns + keyring)
            "app/src/main/kotlin/app/linkpoint/viewer/security/CredentialStore.kt",
            ".github/workflows/ci.yml",
            ".github/rulesets/main-protection.json",
            "tools/ci/audit_open_prs.py",
            "tools/ci/check_repo_guardrails.sh",
            "tools/ci/filament_matc.sha256",
            "gradle/verification-metadata.xml",
            "gradle/verification-keyring.keys",
            ".github/CODEOWNERS",
            ".github/sensitive-paths.json",
            "app/src/main/AndroidManifest.xml",
            "app/src/debug/AndroidManifest.xml",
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
            "core/src/main/kotlin/app/linkpoint/core/mcp/McpBridge.kt",
            "app/src/main/kotlin/app/linkpoint/viewer/McpBridgeService.kt",
        )
        for path in protected_samples:
            with self.subTest(path=path):
                self.assertTrue(audit.is_protected_path(path))

    def test_recursive_globs_match_root_and_nested_paths(self) -> None:
        recursive_samples = (
            "AndroidManifest.xml",
            "app/src/main/AndroidManifest.xml",
            "app/src/debug/AndroidManifest.xml",
            "McpServer.kt",
            "app/src/main/kotlin/app/linkpoint/viewer/mcp/McpBridgeService.kt",
            "core/src/test/kotlin/app/linkpoint/core/McpProtocolTest.kt",
        )
        for path in recursive_samples:
            with self.subTest(path=path):
                self.assertTrue(audit.is_protected_path(path))

    def test_safe_paths_are_not_excluded(self) -> None:
        safe_samples = (
            "app/src/main/kotlin/app/linkpoint/viewer/ui/ChatScreen.kt",
            "app/src/test/kotlin/app/linkpoint/viewer/ui/ChatScreenTest.kt",
            "app/src/main/res/values/strings.xml",
            "docs/AUTO-PUBLISH.md",
            "README.md",
            "app/src/main/kotlin/app/linkpoint/viewer/ui/NotMcpScreen.kt",
            "app/src/main/res/xml/other_config.xml",
            "tools/ci/composable_size_allowlist.txt",
        )
        for path in safe_samples:
            with self.subTest(path=path):
                self.assertFalse(audit.is_protected_path(path))

    def test_gradle_config_paths_are_protected(self) -> None:
        protected_samples = (
            "app/build.gradle.kts",
            "build.gradle.kts",
            "settings.gradle.kts",
            "gradlew",
            "gradlew.bat",
            "gradle/wrapper/gradle-wrapper.properties",
            "gradle/wrapper/gradle-wrapper.jar",
            "core/build.gradle.kts",
            "mockgrid/build.gradle.kts",
            "gradle.properties",
            "gradle/libs.versions.toml",
            "gradle/signing.gradle.kts",
            ".github/actions/setup-android-sdk/action.yml",
            ".github/actions/setup-android-gmd/action.yml",
            ".github/actions/setup-filament-matc/action.yml",
            ".revyl/config.yaml",
            "tools/opensim/install_libgdiplus.sh",
            "tools/opensim/live.py",
            "tools/compile_materials.sh",
        )
        for path in protected_samples:
            with self.subTest(path=path):
                self.assertTrue(audit.is_protected_path(path))

    def test_dynamically_loads_custom_sensitive_paths_policy(self) -> None:
        with tempfile.TemporaryDirectory() as tmpdir:
            custom_policy = Path(tmpdir) / "sensitive-paths.json"
            custom_policy.write_text(
                json.dumps({
                    "version": 1,
                    "default_owners": ["@Kaleaon"],
                    "categories": {
                        "core_protocol": {"owners": ["@Kaleaon"], "paths": ["core/src/main/kotlin/app/linkpoint/core/ViewerSession.kt"]},
                        "filament_rendering": {"owners": ["@Kaleaon"], "paths": ["materials/"]},
                        "security": {"owners": ["@Kaleaon"], "paths": ["custom/guarded/**"]},
                    },
                }),
                encoding="utf-8",
            )
            self.assertTrue(
                audit.is_protected_path("custom/guarded/NewSecret.kt", policy_path=custom_policy)
            )
            self.assertFalse(
                audit.is_protected_path("app/src/main/kotlin/app/linkpoint/viewer/ui/Hud.kt", policy_path=custom_policy)
            )

    def test_full_repo_tracked_files_match_detect_ci_changes_parity(self) -> None:
        tracked_output = subprocess.check_output(
            ["git", "ls-files"],
            cwd=REPO_ROOT,
            text=True,
        )
        tracked_files = [line.strip() for line in tracked_output.splitlines() if line.strip()]
        self.assertGreater(len(tracked_files), 0)

        policy = sp.load_sensitive_path_policy(policy_path=SENSITIVE_PATHS_FILE)
        mismatches: list[str] = []
        world_and_cpp_count = 0
        gradle_script_count = 0
        for rel_path in tracked_files:
            auditor_protected = audit.is_protected_path(rel_path, policy=policy)
            detector_sensitive = bool(detector.classify_sensitive_paths([rel_path], policy=policy)["sensitive"])
            if auditor_protected != detector_sensitive:
                mismatches.append(f"{rel_path}: audit={auditor_protected} detect={detector_sensitive}")
            if rel_path.startswith(("app/src/main/kotlin/app/linkpoint/viewer/world/", "app/src/main/cpp/")):
                world_and_cpp_count += 1
                self.assertTrue(auditor_protected, f"Expected Filament file to be protected: {rel_path}")
            if rel_path.endswith((".gradle", ".gradle.kts")):
                gradle_script_count += 1
                self.assertTrue(auditor_protected, f"Expected Gradle script to be protected: {rel_path}")

        self.assertEqual(mismatches, [])
        self.assertGreater(world_and_cpp_count, 0)
        self.assertGreater(gradle_script_count, 0)


class ClassificationTest(unittest.TestCase):
    def test_clean_pr_is_queue_eligible_even_when_behind_main_without_conflicts(self) -> None:
        pr = make_pr(mergeable="MERGEABLE", merge_state_status="BEHIND", behind_by=5)
        decision = audit.classify_pr(pr, audit.DEFAULT_REQUIRED_CHECKS)

        self.assertEqual(decision.classification, "queue-eligible")
        self.assertTrue(decision.should_enable_auto_merge)
        self.assertEqual(decision.desired_labels, frozenset())
        self.assertEqual(decision.failing_checks, ())
        self.assertEqual(decision.pending_checks, ())

    def test_clean_status_pr_is_queue_eligible_and_triggers_guarded_direct_merge(self) -> None:
        pr = make_pr(mergeable="MERGEABLE", merge_state_status="CLEAN", behind_by=0)
        decision = audit.classify_pr(pr, audit.DEFAULT_REQUIRED_CHECKS)

        self.assertEqual(decision.classification, "queue-eligible")
        self.assertFalse(decision.should_enable_auto_merge)
        self.assertFalse(decision.should_disable_auto_merge)
        self.assertTrue(decision.should_direct_merge)
        self.assertEqual(decision.desired_labels, frozenset())
        self.assertEqual(decision.failing_checks, ())
        self.assertEqual(decision.pending_checks, ())

        comment = audit.render_triage_comment(decision, pr)
        self.assertIn("#### Merge Queue Ready", comment)
        self.assertIn("CLEAN", comment)
        self.assertIn("guarded direct merge", comment)

    def test_unstable_status_pr_is_queue_eligible_and_triggers_guarded_direct_merge(self) -> None:
        pr = make_pr(mergeable="MERGEABLE", merge_state_status="UNSTABLE", behind_by=0)
        decision = audit.classify_pr(pr, audit.DEFAULT_REQUIRED_CHECKS)

        self.assertEqual(decision.classification, "queue-eligible")
        self.assertFalse(decision.should_enable_auto_merge)
        self.assertFalse(decision.should_disable_auto_merge)
        self.assertTrue(decision.should_direct_merge)
        self.assertEqual(decision.desired_labels, frozenset())
        self.assertEqual(decision.failing_checks, ())
        self.assertEqual(decision.pending_checks, ())

        comment = audit.render_triage_comment(decision, pr)
        self.assertIn("#### Merge Queue Ready", comment)
        self.assertIn("UNSTABLE", comment)
        self.assertIn("guarded direct merge", comment)

    def test_unstable_status_pr_with_failing_optional_check_still_triggers_guarded_direct_merge(self) -> None:
        checks = list(make_passing_checks()) + [
            {
                "__typename": "CheckRun",
                "name": "advisory / Optional Lint",
                "status": "COMPLETED",
                "conclusion": "FAILURE",
                "startedAt": "2026-12-14T10:00:00Z",
                "completedAt": "2026-12-14T10:05:00Z",
            }
        ]
        pr = make_pr(
            mergeable="MERGEABLE",
            merge_state_status="UNSTABLE",
            behind_by=0,
            check_contexts=tuple(checks),
        )
        decision = audit.classify_pr(pr, audit.DEFAULT_REQUIRED_CHECKS)

        self.assertEqual(decision.classification, "queue-eligible")
        self.assertTrue(decision.should_direct_merge)
        self.assertFalse(decision.should_enable_auto_merge)
        self.assertEqual(decision.failing_checks, ())
        self.assertEqual(decision.pending_checks, ())

    def test_unstable_status_pr_blocks_direct_merge_and_auto_merge_when_unsafe_or_pending(self) -> None:
        failing_required = tuple(
            {
                "__typename": "CheckRun",
                "name": "verify / Verify Gate",
                "status": "COMPLETED",
                "conclusion": "FAILURE",
                "startedAt": "2026-12-14T10:00:00Z",
                "completedAt": "2026-12-14T10:20:00Z",
            }
            if c["name"] == "verify / Verify Gate"
            else c
            for c in make_passing_checks()
        )
        pending_required = tuple(
            c for c in make_passing_checks() if c["name"] != "OpenSim Live Gate"
        )
        pending_gate_checks = tuple(
            {
                "__typename": "CheckRun",
                "name": "Sensitive Path Gate",
                "status": "IN_PROGRESS",
                "conclusion": None,
                "startedAt": "2026-12-14T10:30:00Z",
                "completedAt": None,
            }
            if c["name"] == "Sensitive Path Gate"
            else c
            for c in make_passing_checks()
        )
        cases = (
            ("failing_required_check", {"check_contexts": failing_required}),
            ("pending_required_check", {"check_contexts": pending_required}),
            ("unresolved_thread", {"unresolved_thread_count": 1}),
            (
                "blocking_review",
                {
                    "review_decision": "CHANGES_REQUESTED",
                    "latest_reviews": (audit.PullRequestReview(author_login="reviewer", state="CHANGES_REQUESTED"),),
                },
            ),
            (
                "protected_path_pending_gate",
                {
                    "changed_files": (".github/workflows/ci.yml",),
                    "check_contexts": pending_gate_checks,
                },
            ),
            ("draft", {"is_draft": True}),
            ("cross_repo_fork", {"is_cross_repository": True}),
            ("in_merge_queue", {"in_merge_queue": True}),
            ("missing_head_oid", {"head_ref_oid": ""}),
        )
        for label, overrides in cases:
            with self.subTest(case=label):
                pr = make_pr(
                    mergeable="MERGEABLE",
                    merge_state_status="UNSTABLE",
                    **overrides,
                )
                decision = audit.classify_pr(pr, audit.DEFAULT_REQUIRED_CHECKS)
                self.assertFalse(decision.should_direct_merge)
                self.assertFalse(decision.should_enable_auto_merge)

    def test_unstable_status_pr_touching_protected_path_direct_merges_when_gate_passes(self) -> None:
        pr = make_pr(
            mergeable="MERGEABLE",
            merge_state_status="UNSTABLE",
            changed_files=(".github/workflows/ci.yml",),
            check_contexts=make_passing_checks(),
        )
        decision = audit.classify_pr(pr, audit.DEFAULT_REQUIRED_CHECKS)
        self.assertEqual(decision.classification, "queue-eligible")
        self.assertFalse(decision.is_excluded)
        self.assertTrue(decision.should_direct_merge)
        self.assertFalse(decision.should_enable_auto_merge)

    def test_direct_merge_blocked_when_in_merge_queue_or_draft_or_missing_head_oid(self) -> None:
        for label, overrides in (
            ("in_merge_queue", {"merge_state_status": "CLEAN", "in_merge_queue": True}),
            ("draft", {"merge_state_status": "CLEAN", "is_draft": True}),
            ("missing_head_oid", {"merge_state_status": "CLEAN", "head_ref_oid": ""}),
            ("behind_not_clean", {"merge_state_status": "BEHIND"}),
        ):
            with self.subTest(case=label):
                pr = make_pr(**overrides)
                decision = audit.classify_pr(pr, audit.DEFAULT_REQUIRED_CHECKS)
                self.assertFalse(decision.should_direct_merge)

    def test_conflicting_pr_gets_merge_conflict_label_and_never_auto_merges(self) -> None:
        pr = make_pr(
            mergeable="CONFLICTING",
            merge_state_status="DIRTY",
            behind_by=25,
            conflicting_files=("app/src/main/res/values/strings.xml",),
        )
        decision = audit.classify_pr(pr, audit.DEFAULT_REQUIRED_CHECKS)

        self.assertEqual(decision.classification, "conflicting")
        self.assertTrue(decision.is_conflicting)
        self.assertTrue(decision.is_stale)
        self.assertFalse(decision.should_enable_auto_merge)
        self.assertEqual(
            decision.desired_labels,
            frozenset({audit.LABEL_MERGE_CONFLICT, audit.LABEL_STALE_BRANCH}),
        )

    def test_unresolved_review_threads_block_auto_merge(self) -> None:
        pr = make_pr(unresolved_thread_count=2)
        decision = audit.classify_pr(pr, audit.DEFAULT_REQUIRED_CHECKS)

        self.assertEqual(decision.classification, "waiting")
        self.assertFalse(decision.should_enable_auto_merge)
        self.assertTrue(
            any("2 unresolved review thread" in r for r in decision.waiting_reasons)
        )

    def test_failing_required_check_blocks_auto_merge(self) -> None:
        checks = [
            {
                "__typename": "CheckRun",
                "name": "verify / Verify Gate",
                "status": "COMPLETED",
                "conclusion": "FAILURE",
                "startedAt": "2026-12-14T10:00:00Z",
                "completedAt": "2026-12-14T10:20:00Z",
            }
            if c["name"] == "verify / Verify Gate"
            else c
            for c in make_passing_checks()
        ]
        pr = make_pr(check_contexts=tuple(checks))
        decision = audit.classify_pr(pr, audit.DEFAULT_REQUIRED_CHECKS)

        self.assertEqual(decision.classification, "waiting")
        self.assertFalse(decision.should_enable_auto_merge)
        self.assertEqual(
            decision.failing_checks, ("verify / Verify Gate",)
        )

    def test_pending_or_missing_required_check_enables_eager_auto_merge(self) -> None:
        checks = list(make_passing_checks())
        checks[0] = {
            "__typename": "CheckRun",
            "name": "Sensitive Path Gate",
            "status": "IN_PROGRESS",
            "conclusion": None,
            "startedAt": "2026-12-14T10:30:00Z",
            "completedAt": None,
        }
        # Also omit OpenSim Live Gate to test missing check detection
        checks = [c for c in checks if c["name"] != "OpenSim Live Gate"]
        pr = make_pr(check_contexts=tuple(checks))
        decision = audit.classify_pr(pr, audit.DEFAULT_REQUIRED_CHECKS)

        self.assertEqual(decision.classification, "waiting")
        self.assertTrue(decision.should_enable_auto_merge)
        self.assertFalse(decision.should_disable_auto_merge)
        self.assertFalse(decision.should_direct_merge)
        self.assertEqual(
            set(decision.pending_checks),
            {"Sensitive Path Gate", "OpenSim Live Gate"},
        )

    def test_eager_auto_merge_blocked_when_clean_draft_excluded_conflicting_or_incomplete(self) -> None:
        pending_checks = tuple(
            c for c in make_passing_checks() if c["name"] != "OpenSim Live Gate"
        )
        pending_gate_checks = tuple(
            {
                "__typename": "CheckRun",
                "name": "Sensitive Path Gate",
                "status": "IN_PROGRESS",
                "conclusion": None,
                "startedAt": "2026-12-14T10:30:00Z",
                "completedAt": None,
            }
            if c["name"] == "Sensitive Path Gate"
            else c
            for c in pending_checks
        )
        scenarios = (
            ("merge_state_clean", {"merge_state_status": "CLEAN", "check_contexts": pending_checks}),
            ("is_draft", {"is_draft": True, "check_contexts": pending_checks}),
            ("cross_repo_fork", {"is_cross_repository": True, "check_contexts": pending_checks}),
            (
                "protected_path_pending_gate",
                {
                    "changed_files": ("core/src/main/kotlin/app/linkpoint/core/net/UdpCircuit.kt",),
                    "check_contexts": pending_gate_checks,
                },
            ),
            ("conflicting", {"mergeable": "CONFLICTING", "merge_state_status": "DIRTY", "check_contexts": pending_checks}),
            ("unknown_mergeability", {"mergeable": "UNKNOWN", "merge_state_status": "UNKNOWN", "check_contexts": pending_checks}),
            ("unresolved_thread", {"unresolved_thread_count": 1, "check_contexts": pending_checks}),
            (
                "blocking_review",
                {
                    "review_decision": "CHANGES_REQUESTED",
                    "latest_reviews": (
                        audit.PullRequestReview(author_login="reviewer1", state="CHANGES_REQUESTED"),
                    ),
                    "check_contexts": pending_checks,
                },
            ),
            ("files_incomplete", {"files_complete": False, "check_contexts": pending_checks}),
            ("threads_incomplete", {"threads_complete": False, "check_contexts": pending_checks}),
            ("reviews_incomplete", {"reviews_complete": False, "check_contexts": pending_checks}),
            ("check_contexts_incomplete", {"check_contexts_complete": False, "check_contexts": pending_checks}),
        )
        for label, overrides in scenarios:
            with self.subTest(case=label):
                pr = make_pr(**overrides)
                decision = audit.classify_pr(pr, audit.DEFAULT_REQUIRED_CHECKS)
                self.assertFalse(decision.should_enable_auto_merge)
                self.assertFalse(decision.should_direct_merge)

    def test_auto_merge_preserved_when_clean_pr_waits_only_for_pending_checks(self) -> None:
        pending_checks = tuple(
            c for c in make_passing_checks() if c["name"] != "OpenSim Live Gate"
        )
        pr = make_pr(
            auto_merge_enabled=True,
            merge_state_status="BLOCKED",
            check_contexts=pending_checks,
        )
        decision = audit.classify_pr(pr, audit.DEFAULT_REQUIRED_CHECKS)
        self.assertEqual(decision.classification, "waiting")
        self.assertFalse(decision.should_enable_auto_merge)
        self.assertFalse(decision.should_disable_auto_merge)
        self.assertFalse(decision.should_direct_merge)

    def test_auto_merge_revoked_on_failing_check_unresolved_thread_or_incomplete_metadata(self) -> None:
        failing_checks = tuple(
            {
                "__typename": "CheckRun",
                "name": "verify / Verify Gate",
                "status": "COMPLETED",
                "conclusion": "FAILURE",
                "startedAt": "2026-12-14T10:00:00Z",
                "completedAt": "2026-12-14T10:20:00Z",
            }
            if c["name"] == "verify / Verify Gate"
            else c
            for c in make_passing_checks()
        )
        scenarios = (
            ("failing_check", {"check_contexts": failing_checks}),
            ("unresolved_thread", {"unresolved_thread_count": 1}),
            ("files_incomplete", {"files_complete": False}),
            ("threads_incomplete", {"threads_complete": False}),
            ("reviews_incomplete", {"reviews_complete": False}),
            ("check_contexts_incomplete", {"check_contexts_complete": False}),
            ("external_fork", {"is_cross_repository": True}),
        )
        for label, overrides in scenarios:
            with self.subTest(case=label):
                pr = make_pr(auto_merge_enabled=True, **overrides)
                decision = audit.classify_pr(pr, audit.DEFAULT_REQUIRED_CHECKS)
                self.assertTrue(decision.should_disable_auto_merge)
                self.assertFalse(decision.should_enable_auto_merge)
                self.assertFalse(decision.should_direct_merge)

    def test_latest_rerun_passing_overrides_earlier_failure(self) -> None:
        checks = list(make_passing_checks())
        checks.append(
            {
                "__typename": "CheckRun",
                "name": "verify / Verify Gate",
                "status": "COMPLETED",
                "conclusion": "FAILURE",
                "startedAt": "2026-12-14T09:00:00Z",
                "completedAt": "2026-12-14T09:10:00Z",
            }
        )
        pr = make_pr(check_contexts=tuple(checks))
        decision = audit.classify_pr(pr, audit.DEFAULT_REQUIRED_CHECKS)

        self.assertEqual(decision.classification, "queue-eligible")
        self.assertTrue(decision.should_enable_auto_merge)

    def test_newer_in_progress_rerun_beats_older_completed_success(self) -> None:
        older_success = {
            "__typename": "CheckRun",
            "name": "verify / Verify Gate",
            "status": "COMPLETED",
            "conclusion": "SUCCESS",
            "startedAt": "2026-12-16T19:00:00Z",
            "completedAt": "2026-12-16T19:10:00Z",
        }
        newer_in_progress = {
            "__typename": "CheckRun",
            "name": "verify / Verify Gate",
            "status": "IN_PROGRESS",
            "conclusion": None,
            "startedAt": "2026-12-16T20:00:00Z",
            "completedAt": None,
        }
        for order_name, contexts in (
            ("older_then_newer", (older_success, newer_in_progress)),
            ("newer_then_older", (newer_in_progress, older_success)),
        ):
            with self.subTest(order=order_name):
                passing, failing, pending = audit.evaluate_required_checks(
                    ("verify / Verify Gate",),
                    contexts,
                )
                self.assertEqual(passing, ())
                self.assertEqual(failing, ())
                self.assertEqual(pending, ("verify / Verify Gate",))

    def test_newer_queued_rerun_without_timestamps_beats_older_completed_success(
        self,
    ) -> None:
        older_success = {
            "__typename": "CheckRun",
            "name": "verify / Verify Gate",
            "status": "COMPLETED",
            "conclusion": "SUCCESS",
            "startedAt": "2026-12-16T19:00:00Z",
            "completedAt": "2026-12-16T19:10:00Z",
        }
        newer_queued = {
            "__typename": "CheckRun",
            "name": "verify / Verify Gate",
            "status": "QUEUED",
            "conclusion": None,
            "startedAt": None,
            "completedAt": None,
        }
        for order_name, contexts in (
            ("older_then_newer", (older_success, newer_queued)),
            ("newer_then_older", (newer_queued, older_success)),
        ):
            with self.subTest(order=order_name):
                passing, failing, pending = audit.evaluate_required_checks(
                    ("verify / Verify Gate",),
                    contexts,
                )
                self.assertEqual(passing, ())
                self.assertEqual(failing, ())
                self.assertEqual(pending, ("verify / Verify Gate",))

    def test_same_started_at_prefers_completed_check_run(self) -> None:
        in_progress = {
            "__typename": "CheckRun",
            "name": "verify / Verify Gate",
            "status": "IN_PROGRESS",
            "conclusion": None,
            "startedAt": "2026-12-16T20:00:00Z",
            "completedAt": None,
        }
        completed = {
            "__typename": "CheckRun",
            "name": "verify / Verify Gate",
            "status": "COMPLETED",
            "conclusion": "SUCCESS",
            "startedAt": "2026-12-16T20:00:00Z",
            "completedAt": "2026-12-16T20:05:00Z",
        }
        for order_name, contexts in (
            ("in_progress_then_completed", (in_progress, completed)),
            ("completed_then_in_progress", (completed, in_progress)),
        ):
            with self.subTest(order=order_name):
                passing, failing, pending = audit.evaluate_required_checks(
                    ("verify / Verify Gate",),
                    contexts,
                )
                self.assertEqual(passing, ("verify / Verify Gate",))
                self.assertEqual(failing, ())
                self.assertEqual(pending, ())

    def test_excluded_protocol_filament_security_paths_never_auto_merge_without_passing_gate(self) -> None:
        failing_gate_checks = tuple(
            {
                "__typename": "CheckRun",
                "name": "Sensitive Path Gate",
                "status": "COMPLETED",
                "conclusion": "FAILURE",
                "startedAt": "2026-12-14T10:00:00Z",
                "completedAt": "2026-12-14T10:05:00Z",
            }
            if c["name"] == "Sensitive Path Gate"
            else c
            for c in make_passing_checks()
        )
        for rel_path in (
            "core/src/main/kotlin/app/linkpoint/core/net/Protocol.kt",
            "app/src/main/kotlin/app/linkpoint/viewer/world/WorldRenderer.kt",
            "app/src/main/cpp/linkpoint_texcomp.cpp",
            "materials/water.mat",
            "app/src/main/assets/materials/water.filamat",
            "app/src/main/kotlin/app/linkpoint/viewer/security/TokenVault.kt",
            "app/src/main/kotlin/app/linkpoint/viewer/data/SecretStore.kt",
            "app/src/main/kotlin/app/linkpoint/viewer/update/UpdateSigner.kt",
            "app/src/main/kotlin/app/linkpoint/viewer/update/UpdateChecker.kt",
            "app/src/main/kotlin/app/linkpoint/viewer/update/UpdateInstaller.kt",
            "app/src/main/kotlin/app/linkpoint/viewer/diagnostics/AutoBugReporter.kt",
            "app/src/main/kotlin/app/linkpoint/viewer/net/ParcelMediaHttpGuard.kt",
            "app/src/main/AndroidManifest.xml",
            "app/src/main/res/xml/network_security_config.xml",
            "app/src/debug/res/xml/network_security_config.xml",
            "app/src/main/res/xml/data_extraction_rules.xml",
            "app/src/main/res/xml/file_paths.xml",
            "app/src/main/kotlin/app/linkpoint/viewer/McpBridge.kt",
            "app/src/main/kotlin/app/linkpoint/viewer/McpBridgeService.kt",
            ".github/CODEOWNERS",
            ".github/sensitive-paths.json",
            ".github/workflows/pr-audit.yml",
            ".github/rulesets/main-protection.json",
            "tools/ci/check_repo_guardrails.sh",
            "tools/ci/filament_matc.sha256",
            "gradle/verification-metadata.xml",
            "gradle/verification-keyring.keys",
            "gradle/signing.gradle.kts",
        ):
            with self.subTest(rel_path=rel_path):
                pr = make_pr(changed_files=(rel_path,), check_contexts=failing_gate_checks)
                decision = audit.classify_pr(pr, audit.DEFAULT_REQUIRED_CHECKS)
                self.assertEqual(decision.classification, "excluded")
                self.assertFalse(decision.should_enable_auto_merge)
                self.assertFalse(decision.should_direct_merge)
                self.assertIn(audit.LABEL_AUTO_MERGE_EXCLUDED, decision.desired_labels)
                self.assertEqual(decision.protected_paths, (rel_path,))

    def test_protected_path_stays_excluded_when_gate_pending_missing_failing_or_incomplete(self) -> None:
        base_other_checks = tuple(
            c for c in make_passing_checks() if c["name"] != "Sensitive Path Gate"
        )
        pending_gate = base_other_checks + (
            {
                "__typename": "CheckRun",
                "name": "Sensitive Path Gate",
                "status": "IN_PROGRESS",
                "conclusion": None,
                "startedAt": "2026-12-14T10:30:00Z",
                "completedAt": None,
            },
        )
        failing_gate = base_other_checks + (
            {
                "__typename": "CheckRun",
                "name": "Sensitive Path Gate",
                "status": "COMPLETED",
                "conclusion": "FAILURE",
                "startedAt": "2026-12-14T10:30:00Z",
                "completedAt": "2026-12-14T10:31:00Z",
            },
        )
        scenarios = (
            ("pending_gate", {"check_contexts": pending_gate}),
            ("missing_gate", {"check_contexts": base_other_checks}),
            ("failing_gate", {"check_contexts": failing_gate}),
            ("incomplete_check_contexts", {"check_contexts": make_passing_checks(), "check_contexts_complete": False}),
            ("missing_head_ref_oid", {"check_contexts": make_passing_checks(), "head_ref_oid": ""}),
        )
        for label, overrides in scenarios:
            with self.subTest(case=label):
                pr = make_pr(
                    changed_files=("app/src/main/kotlin/app/linkpoint/viewer/world/WorldRenderer.kt",),
                    **overrides,
                )
                decision = audit.classify_pr(pr, audit.DEFAULT_REQUIRED_CHECKS)
                self.assertEqual(decision.classification, "excluded")
                self.assertTrue(decision.is_excluded)
                self.assertIn(audit.LABEL_AUTO_MERGE_EXCLUDED, decision.desired_labels)
                self.assertFalse(decision.should_enable_auto_merge)
                self.assertFalse(decision.should_direct_merge)

    def test_protected_path_unlocks_auto_merge_and_clears_label_once_gate_succeeds(self) -> None:
        protected_file = "app/src/main/kotlin/app/linkpoint/viewer/world/WorldRenderer.kt"
        # Case 1: All checks pass, BEHIND -> queue-eligible + enable auto-merge + remove excluded label
        pr_behind = make_pr(
            changed_files=(protected_file,),
            labels=(audit.LABEL_AUTO_MERGE_EXCLUDED,),
            merge_state_status="BEHIND",
            check_contexts=make_passing_checks(),
        )
        decision_behind = audit.classify_pr(pr_behind, audit.DEFAULT_REQUIRED_CHECKS)
        self.assertEqual(decision_behind.classification, "queue-eligible")
        self.assertFalse(decision_behind.is_excluded)
        self.assertNotIn(audit.LABEL_AUTO_MERGE_EXCLUDED, decision_behind.desired_labels)
        self.assertTrue(decision_behind.should_enable_auto_merge)
        self.assertFalse(decision_behind.should_direct_merge)
        plan_behind = audit.plan_actions(pr_behind, decision_behind)
        self.assertEqual(plan_behind.labels_to_remove, (audit.LABEL_AUTO_MERGE_EXCLUDED,))
        self.assertTrue(plan_behind.enable_auto_merge)

        # Case 2: All checks pass, CLEAN -> queue-eligible + direct merge + remove excluded label
        pr_clean = make_pr(
            changed_files=(protected_file,),
            labels=(audit.LABEL_AUTO_MERGE_EXCLUDED,),
            merge_state_status="CLEAN",
            check_contexts=make_passing_checks(),
        )
        decision_clean = audit.classify_pr(pr_clean, audit.DEFAULT_REQUIRED_CHECKS)
        self.assertEqual(decision_clean.classification, "queue-eligible")
        self.assertFalse(decision_clean.is_excluded)
        self.assertTrue(decision_clean.should_direct_merge)
        self.assertFalse(decision_clean.should_enable_auto_merge)
        plan_clean = audit.plan_actions(pr_clean, decision_clean)
        self.assertEqual(plan_clean.labels_to_remove, (audit.LABEL_AUTO_MERGE_EXCLUDED,))
        self.assertTrue(plan_clean.direct_merge)

        # Case 3: Sensitive Path Gate passed on headRefOid while verify is still pending -> waiting + eager auto-merge
        gate_passed_verify_pending = tuple(
            c for c in make_passing_checks() if c["name"] != "verify / Verify Gate"
        )
        pr_waiting = make_pr(
            changed_files=(protected_file,),
            labels=(audit.LABEL_AUTO_MERGE_EXCLUDED,),
            merge_state_status="BLOCKED",
            check_contexts=gate_passed_verify_pending,
        )
        decision_waiting = audit.classify_pr(pr_waiting, audit.DEFAULT_REQUIRED_CHECKS)
        self.assertEqual(decision_waiting.classification, "waiting")
        self.assertFalse(decision_waiting.is_excluded)
        self.assertNotIn(audit.LABEL_AUTO_MERGE_EXCLUDED, decision_waiting.desired_labels)
        self.assertTrue(decision_waiting.should_enable_auto_merge)
        self.assertFalse(decision_waiting.should_direct_merge)
        plan_waiting = audit.plan_actions(pr_waiting, decision_waiting)
        self.assertEqual(plan_waiting.labels_to_remove, (audit.LABEL_AUTO_MERGE_EXCLUDED,))
        self.assertTrue(plan_waiting.enable_auto_merge)

    def test_protected_path_with_passing_gate_still_blocked_by_reviews_threads_or_fork(self) -> None:
        protected_file = "core/src/main/kotlin/app/linkpoint/core/net/UdpCircuit.kt"
        blocked_scenarios = (
            ("cross_repo_fork", {"is_cross_repository": True}, "excluded"),
            ("changes_requested_decision", {"review_decision": "CHANGES_REQUESTED"}, "waiting"),
            (
                "reviewer_requested_changes",
                {
                    "latest_reviews": (
                        audit.PullRequestReview(author_login="reviewer1", state="CHANGES_REQUESTED"),
                    )
                },
                "waiting",
            ),
            ("unresolved_threads", {"unresolved_thread_count": 1}, "waiting"),
            ("threads_incomplete", {"threads_complete": False}, "waiting"),
            ("reviews_incomplete", {"reviews_complete": False}, "waiting"),
            ("files_incomplete", {"files_complete": False}, "excluded"),
        )
        for label, overrides, expected_classification in blocked_scenarios:
            with self.subTest(case=label):
                pr = make_pr(
                    changed_files=(protected_file,),
                    check_contexts=make_passing_checks(),
                    **overrides,
                )
                decision = audit.classify_pr(pr, audit.DEFAULT_REQUIRED_CHECKS)
                self.assertEqual(decision.classification, expected_classification)
                self.assertFalse(decision.should_enable_auto_merge)
                self.assertFalse(decision.should_direct_merge)

    def test_new_commit_invalidating_gate_disables_auto_merge_and_readds_excluded_label(self) -> None:
        protected_file = "core/src/main/kotlin/app/linkpoint/core/net/UdpCircuit.kt"
        pending_gate_checks = tuple(
            {
                "__typename": "CheckRun",
                "name": "Sensitive Path Gate",
                "status": "IN_PROGRESS",
                "conclusion": None,
                "startedAt": "2026-12-14T11:00:00Z",
                "completedAt": None,
            }
            if c["name"] == "Sensitive Path Gate"
            else c
            for c in make_passing_checks()
        )
        pr = make_pr(
            changed_files=(protected_file,),
            auto_merge_enabled=True,
            labels=(),
            check_contexts=pending_gate_checks,
        )
        decision = audit.classify_pr(pr, audit.DEFAULT_REQUIRED_CHECKS)
        self.assertEqual(decision.classification, "excluded")
        self.assertTrue(decision.is_excluded)
        self.assertTrue(decision.should_disable_auto_merge)
        self.assertFalse(decision.should_enable_auto_merge)
        self.assertFalse(decision.should_direct_merge)
        self.assertIn(audit.LABEL_AUTO_MERGE_EXCLUDED, decision.desired_labels)

        plan = audit.plan_actions(pr, decision)
        self.assertEqual(plan.labels_to_add, (audit.LABEL_AUTO_MERGE_EXCLUDED,))
        self.assertTrue(plan.disable_auto_merge)

    def test_missing_or_malformed_sensitive_paths_policy_fails_closed(self) -> None:
        pr = make_pr(changed_files=("app/src/main/kotlin/app/linkpoint/viewer/ui/HudScreen.kt",))
        with tempfile.TemporaryDirectory() as tmpdir:
            missing_policy = Path(tmpdir) / "missing-sensitive-paths.json"
            decision_missing = audit.classify_pr(
                pr,
                audit.DEFAULT_REQUIRED_CHECKS,
                sensitive_paths=missing_policy,
            )
            self.assertEqual(decision_missing.classification, "excluded")
            self.assertFalse(decision_missing.should_enable_auto_merge)
            self.assertIn(audit.LABEL_AUTO_MERGE_EXCLUDED, decision_missing.desired_labels)
            self.assertTrue(
                any("Failed to load sensitive-paths policy" in r for r in decision_missing.exclusion_reasons)
            )

            malformed_policy = Path(tmpdir) / "malformed-sensitive-paths.json"
            malformed_policy.write_text("{not valid json", encoding="utf-8")
            decision_malformed = audit.classify_pr(
                pr,
                audit.DEFAULT_REQUIRED_CHECKS,
                sensitive_paths=malformed_policy,
            )
            self.assertEqual(decision_malformed.classification, "excluded")
            self.assertFalse(decision_malformed.should_enable_auto_merge)
            self.assertIn(audit.LABEL_AUTO_MERGE_EXCLUDED, decision_malformed.desired_labels)
            self.assertTrue(
                any("Failed to load sensitive-paths policy" in r for r in decision_malformed.exclusion_reasons)
            )

            # Verify audit_pull_requests also fails closed and applies auto-merge-excluded without enabling auto-merge
            client = RecordingClient()
            results = audit.audit_pull_requests(
                client=client,
                pull_requests=[pr],
                required_checks=audit.DEFAULT_REQUIRED_CHECKS,
                merge_method="MERGE",
                dry_run=False,
                sensitive_paths=malformed_policy,
            )
            self.assertEqual(results[0]["classification"], "excluded")
            self.assertEqual(results[0]["desired_labels"], [audit.LABEL_AUTO_MERGE_EXCLUDED])
            self.assertEqual(results[0]["auto_merge_action"], "none")
            self.assertFalse(results[0]["enable_auto_merge"])
            self.assertFalse(any(call[0] == "enable_auto_merge" for call in client.calls))
            self.assertIn(("add_labels", 101, [audit.LABEL_AUTO_MERGE_EXCLUDED]), client.calls)

    def test_conflicting_pr_touching_protected_path_gets_both_labels(self) -> None:
        unapproved_checks = tuple(
            c for c in make_passing_checks() if c["name"] != "Sensitive Path Gate"
        )
        pr = make_pr(
            mergeable="CONFLICTING",
            merge_state_status="DIRTY",
            behind_by=40,
            changed_files=("core/src/main/kotlin/app/linkpoint/core/login/Login.kt",),
            check_contexts=unapproved_checks,
        )
        decision = audit.classify_pr(pr, audit.DEFAULT_REQUIRED_CHECKS)

        self.assertEqual(decision.classification, "conflicting")
        self.assertFalse(decision.should_enable_auto_merge)
        self.assertEqual(
            decision.desired_labels,
            frozenset(
                {
                    audit.LABEL_MERGE_CONFLICT,
                    audit.LABEL_STALE_BRANCH,
                    audit.LABEL_AUTO_MERGE_EXCLUDED,
                }
            ),
        )

    def test_untrusted_fork_is_excluded_from_auto_merge(self) -> None:
        pr = make_pr(is_cross_repository=True)
        decision = audit.classify_pr(pr, audit.DEFAULT_REQUIRED_CHECKS)

        self.assertEqual(decision.classification, "excluded")
        self.assertFalse(decision.should_enable_auto_merge)
        self.assertIn(audit.LABEL_AUTO_MERGE_EXCLUDED, decision.desired_labels)

    def test_truncated_files_fail_closed(self) -> None:
        pr = make_pr(files_complete=False)
        decision = audit.classify_pr(pr, audit.DEFAULT_REQUIRED_CHECKS)

        self.assertEqual(decision.classification, "excluded")
        self.assertFalse(decision.should_enable_auto_merge)
        self.assertIn(audit.LABEL_AUTO_MERGE_EXCLUDED, decision.desired_labels)

    def test_truncated_empty_files_still_fail_closed_as_excluded(self) -> None:
        pr = make_pr(changed_files=(), files_complete=False)
        decision = audit.classify_pr(pr, audit.DEFAULT_REQUIRED_CHECKS)

        self.assertFalse(decision.is_empty_diff)
        self.assertTrue(decision.is_excluded)
        self.assertEqual(decision.classification, "excluded")
        self.assertFalse(decision.should_enable_auto_merge)
        self.assertIn(audit.LABEL_AUTO_MERGE_EXCLUDED, decision.desired_labels)

    def test_empty_diff_pr_stays_waiting_disables_auto_merge_and_posts_triage_comment(self) -> None:
        pr = make_pr(
            changed_files=(),
            files_complete=True,
            behind_by=2,
            auto_merge_enabled=False,
        )
        decision = audit.classify_pr(pr, audit.DEFAULT_REQUIRED_CHECKS)

        self.assertTrue(decision.is_empty_diff)
        self.assertFalse(decision.is_excluded)
        self.assertEqual(decision.classification, "waiting")
        self.assertFalse(decision.should_enable_auto_merge)
        self.assertFalse(decision.should_disable_auto_merge)
        self.assertTrue(
            any("0 changed files" in reason for reason in decision.waiting_reasons),
            decision.waiting_reasons,
        )

        plan = audit.plan_actions(pr, decision)
        self.assertEqual(plan.comment_action, "create")
        self.assertIsNotNone(plan.comment_body)
        assert plan.comment_body is not None
        self.assertIn("#### Empty Diff Detected", plan.comment_body)
        self.assertIn("0 changed files", plan.comment_body)
        self.assertIn("already landed", plan.comment_body)
        self.assertFalse(plan.enable_auto_merge)
        self.assertFalse(plan.disable_auto_merge)

        pr_with_automerge = make_pr(
            changed_files=(),
            files_complete=True,
            behind_by=2,
            auto_merge_enabled=True,
        )
        decision_am = audit.classify_pr(pr_with_automerge, audit.DEFAULT_REQUIRED_CHECKS)
        self.assertTrue(decision_am.is_empty_diff)
        self.assertEqual(decision_am.classification, "waiting")
        self.assertFalse(decision_am.should_enable_auto_merge)
        self.assertTrue(decision_am.should_disable_auto_merge)

        client = RecordingClient()
        results = audit.audit_pull_requests(
            client=client,
            pull_requests=[pr_with_automerge],
            required_checks=audit.DEFAULT_REQUIRED_CHECKS,
            merge_method="MERGE",
            dry_run=False,
        )
        self.assertEqual(results[0]["classification"], "waiting")
        self.assertEqual(results[0]["auto_merge_action"], "disable")
        self.assertFalse(results[0]["enable_auto_merge"])
        self.assertTrue(results[0]["disable_auto_merge"])
        self.assertFalse(results[0]["direct_merge"])
        self.assertIn(("disable_auto_merge", pr_with_automerge.node_id), client.calls)
        self.assertTrue(
            any(call[0] == "create_comment" and "Empty Diff Detected" in call[2] for call in client.calls),
            client.calls,
        )

    def test_empty_diff_pr_with_pending_checks_does_not_enable_eager_auto_merge(self) -> None:
        pr = make_pr(
            changed_files=(),
            files_complete=True,
            merge_state_status="BLOCKED",
            check_contexts=(),
            auto_merge_enabled=False,
        )
        decision = audit.classify_pr(pr, audit.DEFAULT_REQUIRED_CHECKS)
        self.assertTrue(decision.is_empty_diff)
        self.assertEqual(decision.classification, "waiting")
        self.assertFalse(decision.should_enable_auto_merge)
        self.assertFalse(decision.should_direct_merge)

        pr_am = make_pr(
            changed_files=(),
            files_complete=True,
            merge_state_status="BLOCKED",
            check_contexts=(),
            auto_merge_enabled=True,
        )
        decision_am = audit.classify_pr(pr_am, audit.DEFAULT_REQUIRED_CHECKS)
        self.assertTrue(decision_am.is_empty_diff)
        self.assertEqual(decision_am.classification, "waiting")
        self.assertFalse(decision_am.should_enable_auto_merge)
        self.assertTrue(decision_am.should_disable_auto_merge)
        self.assertFalse(decision_am.should_direct_merge)

    def test_unknown_mergeability_waits_without_auto_merge(self) -> None:
        pr = make_pr(mergeable="UNKNOWN", merge_state_status="UNKNOWN")
        decision = audit.classify_pr(pr, audit.DEFAULT_REQUIRED_CHECKS)

        self.assertEqual(decision.classification, "waiting")
        self.assertFalse(decision.should_enable_auto_merge)

    def test_missing_or_corrupt_policy_fails_closed_in_classify_and_audit(self) -> None:
        with tempfile.TemporaryDirectory() as tmpdir:
            missing_policy = Path(tmpdir) / "missing.json"
            corrupt_policy = Path(tmpdir) / "corrupt.json"
            corrupt_policy.write_text("{not-json", encoding="utf-8")

            for label, bad_path in (("missing", missing_policy), ("corrupt", corrupt_policy)):
                with self.subTest(case=label):
                    pr = make_pr()
                    decision = audit.classify_pr(
                        pr,
                        audit.DEFAULT_REQUIRED_CHECKS,
                        policy_path=bad_path,
                    )
                    self.assertEqual(decision.classification, "excluded")
                    self.assertTrue(decision.is_excluded)
                    self.assertFalse(decision.should_enable_auto_merge)
                    self.assertIn(audit.LABEL_AUTO_MERGE_EXCLUDED, decision.desired_labels)
                    self.assertTrue(
                        any("Failed to load sensitive-paths policy" in r for r in decision.exclusion_reasons)
                    )

                    client = RecordingClient()
                    results = audit.audit_pull_requests(
                        client=client,
                        pull_requests=[pr],
                        required_checks=audit.DEFAULT_REQUIRED_CHECKS,
                        merge_method="SQUASH",
                        dry_run=False,
                        policy_path=bad_path,
                    )
                    self.assertEqual(results[0]["classification"], "excluded")
                    self.assertEqual(results[0]["auto_merge_action"], "none")
                    self.assertFalse(results[0]["enable_auto_merge"])
                    self.assertFalse(any(call[0] == "enable_auto_merge" for call in client.calls))
                    self.assertIn(
                        ("add_labels", pr.number, [audit.LABEL_AUTO_MERGE_EXCLUDED]),
                        client.calls,
                    )

    def test_cli_sensitive_paths_arg_and_fail_closed_main(self) -> None:
        parsed = audit.parse_args(["--sensitive-paths", "/tmp/custom-sensitive-paths.json"])
        self.assertEqual(parsed.sensitive_paths, "/tmp/custom-sensitive-paths.json")

        with tempfile.TemporaryDirectory() as tmpdir:
            corrupt = Path(tmpdir) / "broken.json"
            corrupt.write_text("{}", encoding="utf-8")
            for bad_arg in (str(Path(tmpdir) / "does-not-exist.json"), str(corrupt)):
                with self.subTest(sensitive_paths=bad_arg):
                    err_buf = io.StringIO()
                    with redirect_stderr(err_buf):
                        rc = audit.main(["--sensitive-paths", bad_arg])
                    self.assertEqual(rc, 1)
                    self.assertIn("failed to load sensitive-paths policy", err_buf.getvalue())

    def test_active_changes_requested_review_without_threads_blocks_auto_merge(self) -> None:
        pr = make_pr(
            unresolved_thread_count=0,
            review_decision="CHANGES_REQUESTED",
            latest_reviews=(
                audit.PullRequestReview(author_login="coderabbitai", state="CHANGES_REQUESTED"),
            ),
        )
        decision = audit.classify_pr(pr, audit.DEFAULT_REQUIRED_CHECKS)

        self.assertEqual(decision.classification, "waiting")
        self.assertFalse(decision.should_enable_auto_merge)
        self.assertTrue(decision.has_blocking_review)
        self.assertEqual(decision.changes_requested_by, ("@coderabbitai",))
        self.assertTrue(
            any("@coderabbitai" in reason for reason in decision.waiting_reasons)
        )
        comment = audit.render_triage_comment(decision, pr)
        self.assertIn("Changes requested by: @coderabbitai", comment)

    def test_changes_requested_review_blocks_even_when_review_decision_is_empty(self) -> None:
        pr = make_pr(
            unresolved_thread_count=0,
            review_decision="",
            latest_reviews=(
                audit.PullRequestReview(author_login="reviewer1", state="CHANGES_REQUESTED"),
            ),
        )
        decision = audit.classify_pr(pr, audit.DEFAULT_REQUIRED_CHECKS)

        self.assertEqual(decision.classification, "waiting")
        self.assertFalse(decision.should_enable_auto_merge)
        self.assertEqual(decision.changes_requested_by, ("@reviewer1",))

    def test_review_decision_changes_requested_blocks_even_if_latest_reviews_empty(self) -> None:
        pr = make_pr(
            unresolved_thread_count=0,
            review_decision="CHANGES_REQUESTED",
            latest_reviews=(),
        )
        decision = audit.classify_pr(pr, audit.DEFAULT_REQUIRED_CHECKS)

        self.assertEqual(decision.classification, "waiting")
        self.assertFalse(decision.should_enable_auto_merge)
        self.assertTrue(decision.has_blocking_review)
        self.assertTrue(
            any("CHANGES_REQUESTED" in reason for reason in decision.waiting_reasons)
        )

    def test_approved_or_dismissed_review_recovers_to_queue_eligible(self) -> None:
        for state, review_decision in (("APPROVED", "APPROVED"), ("DISMISSED", "")):
            with self.subTest(state=state, review_decision=review_decision):
                pr = make_pr(
                    unresolved_thread_count=0,
                    review_decision=review_decision,
                    latest_reviews=(
                        audit.PullRequestReview(author_login="coderabbitai", state=state),
                    ),
                )
                decision = audit.classify_pr(pr, audit.DEFAULT_REQUIRED_CHECKS)

                self.assertEqual(decision.classification, "queue-eligible")
                self.assertTrue(decision.should_enable_auto_merge)
                self.assertFalse(decision.has_blocking_review)
                self.assertEqual(decision.changes_requested_by, ())

    def test_truncated_reviews_fail_closed_to_waiting(self) -> None:
        pr = make_pr(reviews_complete=False)
        decision = audit.classify_pr(pr, audit.DEFAULT_REQUIRED_CHECKS)

        self.assertEqual(decision.classification, "waiting")
        self.assertFalse(decision.should_enable_auto_merge)
        self.assertTrue(decision.has_blocking_review)
        self.assertTrue(
            any("Review list was truncated" in reason for reason in decision.waiting_reasons)
        )

    def test_truncated_check_contexts_fail_closed_to_waiting(self) -> None:
        pr = make_pr(check_contexts_complete=False)
        decision = audit.classify_pr(pr, audit.DEFAULT_REQUIRED_CHECKS)

        self.assertEqual(decision.classification, "waiting")
        self.assertFalse(decision.should_enable_auto_merge)
        self.assertTrue(
            any("Status check context list was truncated" in reason for reason in decision.waiting_reasons)
        )


class IdempotentActionsTest(unittest.TestCase):
    def test_clean_pr_enables_auto_merge_and_clears_stale_managed_labels_only(self) -> None:
        client = RecordingClient()
        pr = make_pr(
            merge_state_status="BEHIND",
            labels=("enhancement", audit.LABEL_MERGE_CONFLICT, audit.LABEL_STALE_BRANCH),
            behind_by=3,
        )
        results = audit.audit_pull_requests(
            client=client,
            pull_requests=[pr],
            required_checks=audit.DEFAULT_REQUIRED_CHECKS,
            merge_method="MERGE",
            dry_run=False,
        )

        self.assertEqual(len(results), 1)
        self.assertEqual(results[0]["classification"], "queue-eligible")
        self.assertEqual(results[0]["auto_merge_action"], "enable")
        self.assertTrue(results[0]["enable_auto_merge"])
        self.assertEqual(
            client.calls,
            [
                ("remove_label", 101, audit.LABEL_MERGE_CONFLICT),
                ("remove_label", 101, audit.LABEL_STALE_BRANCH),
                ("enable_auto_merge", "PR_kwDO_test_1", "MERGE"),
            ],
        )

    def test_clean_status_pr_clears_stale_managed_labels_and_performs_guarded_direct_merge(self) -> None:
        client = RecordingClient()
        pr = make_pr(
            merge_state_status="CLEAN",
            labels=("enhancement", audit.LABEL_MERGE_CONFLICT, audit.LABEL_STALE_BRANCH),
            behind_by=0,
        )
        results = audit.audit_pull_requests(
            client=client,
            pull_requests=[pr],
            required_checks=audit.DEFAULT_REQUIRED_CHECKS,
            merge_method="MERGE",
            dry_run=False,
        )

        self.assertEqual(len(results), 1)
        self.assertEqual(results[0]["classification"], "queue-eligible")
        self.assertEqual(results[0]["auto_merge_action"], "direct-merge")
        self.assertFalse(results[0]["enable_auto_merge"])
        self.assertTrue(results[0]["direct_merge"])
        self.assertEqual(
            client.calls,
            [
                ("remove_label", 101, audit.LABEL_MERGE_CONFLICT),
                ("remove_label", 101, audit.LABEL_STALE_BRANCH),
                ("merge_pull_request", "PR_kwDO_test_1", "MERGE", pr.head_ref_oid),
            ],
        )

    def test_already_auto_merge_enabled_pr_is_noop(self) -> None:
        client = RecordingClient()
        pr = make_pr(auto_merge_enabled=True)
        audit.audit_pull_requests(
            client=client,
            pull_requests=[pr],
            required_checks=audit.DEFAULT_REQUIRED_CHECKS,
            merge_method="MERGE",
            dry_run=False,
        )
        self.assertEqual(client.calls, [])

    def test_single_triage_comment_is_idempotent_and_updated_in_place(self) -> None:
        # First pass: conflicting PR with no comment -> creates 1 comment + adds label
        pr_initial = make_pr(
            mergeable="CONFLICTING",
            merge_state_status="DIRTY",
            conflicting_files=("app/src/main/res/values/strings.xml",),
        )
        client1 = RecordingClient()
        audit.audit_pull_requests(
            client=client1,
            pull_requests=[pr_initial],
            required_checks=audit.DEFAULT_REQUIRED_CHECKS,
            merge_method="MERGE",
            dry_run=False,
        )
        create_calls = [c for c in client1.calls if c[0] == "create_comment"]
        self.assertEqual(len(create_calls), 1)
        created_body = create_calls[0][2]
        self.assertIn(audit.COMMENT_MARKER, created_body)
        self.assertIn("app/src/main/res/values/strings.xml", created_body)

        # Second pass with same state and existing comment/label -> zero API writes
        pr_same = make_pr(
            mergeable="CONFLICTING",
            merge_state_status="DIRTY",
            labels=(audit.LABEL_MERGE_CONFLICT,),
            conflicting_files=("app/src/main/res/values/strings.xml",),
            comments=(
                audit.ExistingComment(
                    database_id=555,
                    body=created_body,
                    author_login="github-actions",
                ),
            ),
        )
        client2 = RecordingClient()
        audit.audit_pull_requests(
            client=client2,
            pull_requests=[pr_same],
            required_checks=audit.DEFAULT_REQUIRED_CHECKS,
            merge_method="MERGE",
            dry_run=False,
        )
        self.assertEqual(client2.calls, [])

        # Third pass after conflict resolved (BEHIND) -> updates existing comment #555 in place, removes label, enables auto-merge
        pr_resolved_behind = make_pr(
            mergeable="MERGEABLE",
            merge_state_status="BEHIND",
            labels=(audit.LABEL_MERGE_CONFLICT,),
            comments=(
                audit.ExistingComment(
                    database_id=555,
                    body=created_body,
                    author_login="github-actions",
                ),
            ),
        )
        client3 = RecordingClient()
        audit.audit_pull_requests(
            client=client3,
            pull_requests=[pr_resolved_behind],
            required_checks=audit.DEFAULT_REQUIRED_CHECKS,
            merge_method="MERGE",
            dry_run=False,
        )
        self.assertEqual(
            [c[0] for c in client3.calls],
            ["remove_label", "update_comment", "enable_auto_merge"],
        )
        self.assertEqual(client3.calls[1][1], 555)
        self.assertIn("queue-eligible", client3.calls[1][2])
        self.assertIn("auto-merge is enabled for Merge Queue", client3.calls[1][2])

        # Fourth pass when PR is already CLEAN -> updates existing comment #555 in place, removes label, performs direct merge
        pr_resolved_clean = make_pr(
            mergeable="MERGEABLE",
            merge_state_status="CLEAN",
            behind_by=0,
            labels=(audit.LABEL_MERGE_CONFLICT,),
            comments=(
                audit.ExistingComment(
                    database_id=555,
                    body=created_body,
                    author_login="github-actions",
                ),
            ),
        )
        client4 = RecordingClient()
        audit.audit_pull_requests(
            client=client4,
            pull_requests=[pr_resolved_clean],
            required_checks=audit.DEFAULT_REQUIRED_CHECKS,
            merge_method="MERGE",
            dry_run=False,
        )
        self.assertEqual(
            [c[0] for c in client4.calls],
            ["remove_label", "update_comment", "merge_pull_request"],
        )
        self.assertEqual(client4.calls[1][1], 555)
        self.assertIn("queue-eligible", client4.calls[1][2])
        self.assertIn("guarded direct merge", client4.calls[1][2])
        self.assertEqual(
            client4.calls[2],
            ("merge_pull_request", pr_resolved_clean.node_id, "MERGE", pr_resolved_clean.head_ref_oid),
        )

    def test_dry_run_makes_zero_mutating_api_calls(self) -> None:
        client = RecordingClient()
        pr = make_pr(
            mergeable="CONFLICTING",
            merge_state_status="DIRTY",
            behind_by=30,
            conflicting_files=("app/build.gradle.kts",),
        )
        results = audit.audit_pull_requests(
            client=client,
            pull_requests=[pr],
            required_checks=audit.DEFAULT_REQUIRED_CHECKS,
            merge_method="MERGE",
            dry_run=True,
        )
        self.assertEqual(client.calls, [])
        self.assertEqual(results[0]["classification"], "conflicting")
        self.assertTrue(all(a.startswith("[dry-run] ") for a in results[0]["actions"]))

    def test_regressed_auto_merge_pr_disables_auto_merge_for_excluded_conflicting_and_waiting(self) -> None:
        unapproved_checks = tuple(
            c for c in make_passing_checks() if c["name"] != "Sensitive Path Gate"
        )
        scenarios = (
            (
                "excluded",
                {
                    "changed_files": ("core/src/main/kotlin/app/linkpoint/core/net/Circuit.kt",),
                    "check_contexts": unapproved_checks,
                },
                (audit.LABEL_AUTO_MERGE_EXCLUDED,),
            ),
            (
                "conflicting",
                {"mergeable": "CONFLICTING", "merge_state_status": "DIRTY"},
                (audit.LABEL_MERGE_CONFLICT,),
            ),
            (
                "waiting",
                {
                    "review_decision": "CHANGES_REQUESTED",
                    "latest_reviews": (
                        audit.PullRequestReview(author_login="coderabbitai", state="CHANGES_REQUESTED"),
                    ),
                },
                (),
            ),
        )
        for expected_classification, overrides, expected_labels in scenarios:
            with self.subTest(classification=expected_classification):
                client = RecordingClient()
                pr = make_pr(auto_merge_enabled=True, **overrides)
                results = audit.audit_pull_requests(
                    client=client,
                    pull_requests=[pr],
                    required_checks=audit.DEFAULT_REQUIRED_CHECKS,
                    merge_method="MERGE",
                    dry_run=False,
                )
                self.assertEqual(results[0]["classification"], expected_classification)
                self.assertEqual(results[0]["auto_merge_action"], "disable")
                self.assertTrue(results[0]["disable_auto_merge"])
                self.assertFalse(results[0]["enable_auto_merge"])
                self.assertIn(("disable_auto_merge", "PR_kwDO_test_1"), client.calls)
                self.assertIn("disable auto-merge", results[0]["actions"])

                create_calls = [c for c in client.calls if c[0] == "create_comment"]
                self.assertEqual(len(create_calls), 1)
                created_body = create_calls[0][2]

                # Subsequent run with auto_merge_enabled=False and unchanged state performs zero writes
                client_repeat = RecordingClient()
                pr_after = make_pr(
                    auto_merge_enabled=False,
                    labels=expected_labels,
                    comments=(
                        audit.ExistingComment(
                            database_id=777,
                            body=created_body,
                            author_login="github-actions",
                        ),
                    ),
                    **overrides,
                )
                repeat_results = audit.audit_pull_requests(
                    client=client_repeat,
                    pull_requests=[pr_after],
                    required_checks=audit.DEFAULT_REQUIRED_CHECKS,
                    merge_method="MERGE",
                    dry_run=False,
                )
                self.assertEqual(client_repeat.calls, [])
                self.assertEqual(repeat_results[0]["auto_merge_action"], "none")
                self.assertEqual(repeat_results[0]["actions"], [])

    def test_dry_run_logs_disable_auto_merge_without_mutating_calls(self) -> None:
        client = RecordingClient()
        unapproved_checks = tuple(
            c for c in make_passing_checks() if c["name"] != "Sensitive Path Gate"
        )
        pr = make_pr(
            auto_merge_enabled=True,
            changed_files=("tools/ci/audit_open_prs.py",),
            check_contexts=unapproved_checks,
        )
        results = audit.audit_pull_requests(
            client=client,
            pull_requests=[pr],
            required_checks=audit.DEFAULT_REQUIRED_CHECKS,
            merge_method="MERGE",
            dry_run=True,
        )
        self.assertEqual(client.calls, [])
        self.assertEqual(results[0]["classification"], "excluded")
        self.assertEqual(results[0]["auto_merge_action"], "disable")
        self.assertIn("[dry-run] disable auto-merge", results[0]["actions"])

    def test_step_summary_reports_enable_and_disable_auto_merge_actions(self) -> None:
        client = RecordingClient()
        pr_enable = make_pr(number=101, node_id="PR_101", auto_merge_enabled=False)
        pr_disable = make_pr(
            number=102,
            node_id="PR_102",
            auto_merge_enabled=True,
            latest_reviews=(
                audit.PullRequestReview(author_login="coderabbitai", state="CHANGES_REQUESTED"),
            ),
        )
        results = audit.audit_pull_requests(
            client=client,
            pull_requests=[pr_enable, pr_disable],
            required_checks=audit.DEFAULT_REQUIRED_CHECKS,
            merge_method="MERGE",
            dry_run=False,
        )
        summary = audit.format_step_summary(results, dry_run=False)
        self.assertIn("| PR | Classification | Behind `main` | Auto-Merge | Labels | Actions |", summary)
        self.assertIn("| #101 | `queue-eligible` | 2 | `enable` | — | enable auto-merge (MERGE) |", summary)
        self.assertIn("| #102 | `waiting` | 2 | `disable` | — | create triage comment; disable auto-merge |", summary)

    def test_unprocessable_auto_merge_error_records_skip_and_continues_remaining_prs(self) -> None:
        class UnprocessableOnFirstPrClient(RecordingClient):
            def enable_auto_merge(self, pull_request_id: str, merge_method: str) -> None:
                self.calls.append(("enable_auto_merge", pull_request_id, merge_method))
                if pull_request_id == "PR_101":
                    raise audit.GitHubGraphQLError(
                        [
                            {
                                "type": "UNPROCESSABLE",
                                "path": ["enablePullRequestAutoMerge"],
                                "message": "Pull request Pull request is in clean status",
                            }
                        ]
                    )

        client = UnprocessableOnFirstPrClient()
        pending_checks = tuple(
            c for c in make_passing_checks() if c["name"] != "OpenSim Live Gate"
        )
        pr1 = make_pr(
            number=101,
            node_id="PR_101",
            merge_state_status="BLOCKED",
            check_contexts=pending_checks,
        )
        pr2 = make_pr(number=102, node_id="PR_102", merge_state_status="BEHIND")
        stderr_buf = io.StringIO()
        with redirect_stderr(stderr_buf):
            results = audit.audit_pull_requests(
                client=client,
                pull_requests=[pr1, pr2],
                required_checks=audit.DEFAULT_REQUIRED_CHECKS,
                merge_method="MERGE",
                dry_run=False,
            )

        self.assertEqual([r["number"] for r in results], [101, 102])
        self.assertEqual(results[0]["classification"], "waiting")
        self.assertEqual(results[0]["auto_merge_action"], "skip")
        self.assertFalse(results[0]["enable_auto_merge"])
        self.assertFalse(results[0]["direct_merge"])
        self.assertIsNone(results[0]["error"])
        self.assertEqual(
            results[0]["actions"],
            ["skip auto-merge (MERGE): GraphQL UNPROCESSABLE"],
        )
        self.assertEqual(results[1]["classification"], "queue-eligible")
        self.assertEqual(results[1]["auto_merge_action"], "enable")
        self.assertTrue(results[1]["enable_auto_merge"])
        self.assertIsNone(results[1]["error"])
        self.assertEqual(results[1]["actions"], ["enable auto-merge (MERGE)"])
        self.assertEqual(
            client.calls,
            [
                ("enable_auto_merge", "PR_101", "MERGE"),
                ("enable_auto_merge", "PR_102", "MERGE"),
            ],
        )
        self.assertIn("PR #101", stderr_buf.getvalue())
        self.assertIn("UNPROCESSABLE", stderr_buf.getvalue())

        summary = audit.format_step_summary(results, dry_run=False)
        self.assertIn(
            "| #101 | `waiting` | 2 | `skip` | — | skip auto-merge (MERGE): GraphQL UNPROCESSABLE |",
            summary,
        )
        self.assertIn(
            "| #102 | `queue-eligible` | 2 | `enable` | — | enable auto-merge (MERGE) |",
            summary,
        )

    def test_unprocessable_auto_merge_on_queue_eligible_pr_falls_back_to_guarded_direct_merge(self) -> None:
        class UnprocessableFallbackClient(RecordingClient):
            def enable_auto_merge(self, pull_request_id: str, merge_method: str) -> None:
                self.calls.append(("enable_auto_merge", pull_request_id, merge_method))
                if pull_request_id == "PR_101":
                    raise audit.GitHubGraphQLError(
                        [
                            {
                                "type": "UNPROCESSABLE",
                                "path": ["enablePullRequestAutoMerge"],
                                "message": "Pull request is in unstable status",
                            }
                        ]
                    )

        client = UnprocessableFallbackClient()
        pr1 = make_pr(
            number=101,
            node_id="PR_101",
            merge_state_status="BEHIND",
            head_ref_oid="abcdef1234567890abcdef1234567890abcdef12",
        )
        pr2 = make_pr(number=102, node_id="PR_102", merge_state_status="BEHIND")
        stderr_buf = io.StringIO()
        with redirect_stderr(stderr_buf):
            results = audit.audit_pull_requests(
                client=client,
                pull_requests=[pr1, pr2],
                required_checks=audit.DEFAULT_REQUIRED_CHECKS,
                merge_method="MERGE",
                dry_run=False,
            )

        self.assertEqual([r["number"] for r in results], [101, 102])
        self.assertEqual(results[0]["classification"], "queue-eligible")
        self.assertEqual(results[0]["auto_merge_action"], "direct-merge")
        self.assertFalse(results[0]["enable_auto_merge"])
        self.assertTrue(results[0]["direct_merge"])
        self.assertIsNone(results[0]["error"])
        self.assertEqual(
            results[0]["actions"],
            ["direct merge (MERGE, head=abcdef123456)"],
        )
        self.assertEqual(results[1]["auto_merge_action"], "enable")
        self.assertTrue(results[1]["enable_auto_merge"])
        self.assertEqual(
            client.calls,
            [
                ("enable_auto_merge", "PR_101", "MERGE"),
                ("merge_pull_request", "PR_101", "MERGE", "abcdef1234567890abcdef1234567890abcdef12"),
                ("enable_auto_merge", "PR_102", "MERGE"),
            ],
        )
        self.assertIn("falling back to guarded direct merge", stderr_buf.getvalue())

    def test_unprocessable_auto_merge_fallback_handles_expected_direct_merge_rejections(self) -> None:
        class FallbackRejectedClient(RecordingClient):
            def enable_auto_merge(self, pull_request_id: str, merge_method: str) -> None:
                self.calls.append(("enable_auto_merge", pull_request_id, merge_method))
                if pull_request_id == "PR_101":
                    raise audit.GitHubGraphQLError(
                        [
                            {
                                "type": "UNPROCESSABLE",
                                "path": ["enablePullRequestAutoMerge"],
                                "message": "Pull request is in unstable status",
                            }
                        ]
                    )

            def merge_pull_request(
                self,
                pull_request_id: str,
                merge_method: str,
                expected_head_oid: str,
            ) -> None:
                self.calls.append(
                    ("merge_pull_request", pull_request_id, merge_method, expected_head_oid)
                )
                raise audit.GitHubGraphQLError(
                    [{"type": "UNPROCESSABLE", "message": "Head branch was modified. Review and try the merge again."}]
                )

        client = FallbackRejectedClient()
        pr1 = make_pr(number=101, node_id="PR_101", merge_state_status="BEHIND")
        pr2 = make_pr(number=102, node_id="PR_102", merge_state_status="BEHIND")
        stderr_buf = io.StringIO()
        with redirect_stderr(stderr_buf):
            results = audit.audit_pull_requests(
                client=client,
                pull_requests=[pr1, pr2],
                required_checks=audit.DEFAULT_REQUIRED_CHECKS,
                merge_method="MERGE",
                dry_run=False,
            )

        self.assertEqual(results[0]["auto_merge_action"], "skip-merge")
        self.assertFalse(results[0]["enable_auto_merge"])
        self.assertFalse(results[0]["direct_merge"])
        self.assertIsNone(results[0]["error"])
        self.assertEqual(
            results[0]["actions"],
            ["skip direct merge (MERGE): head SHA mismatch"],
        )
        self.assertEqual(results[1]["auto_merge_action"], "enable")
        self.assertTrue(results[1]["enable_auto_merge"])

    def test_unprocessable_auto_merge_on_queue_eligible_pr_without_head_oid_skips_cleanly(self) -> None:
        class UnprocessableClient(RecordingClient):
            def enable_auto_merge(self, pull_request_id: str, merge_method: str) -> None:
                self.calls.append(("enable_auto_merge", pull_request_id, merge_method))
                raise audit.GitHubGraphQLError(
                    [{"type": "UNPROCESSABLE", "message": "Pull request is in unstable status"}]
                )

        client = UnprocessableClient()
        pr = make_pr(number=101, node_id="PR_101", merge_state_status="BEHIND", head_ref_oid="")
        stderr_buf = io.StringIO()
        with redirect_stderr(stderr_buf):
            results = audit.audit_pull_requests(
                client=client,
                pull_requests=[pr],
                required_checks=audit.DEFAULT_REQUIRED_CHECKS,
                merge_method="MERGE",
                dry_run=False,
            )

        self.assertEqual(results[0]["auto_merge_action"], "skip")
        self.assertFalse(results[0]["direct_merge"])
        self.assertEqual(client.calls, [("enable_auto_merge", "PR_101", "MERGE")])

    def test_non_unprocessable_graphql_error_during_auto_merge_raises(self) -> None:
        class ForbiddenClient(RecordingClient):
            def enable_auto_merge(self, pull_request_id: str, merge_method: str) -> None:
                raise audit.GitHubGraphQLError(
                    [{"type": "FORBIDDEN", "message": "Resource not accessible by integration"}]
                )

        pr = make_pr(number=101, node_id="PR_101", merge_state_status="BEHIND")
        decision = audit.classify_pr(pr, audit.DEFAULT_REQUIRED_CHECKS)
        plan = audit.plan_actions(pr, decision)
        with self.assertRaises(audit.GitHubGraphQLError) as ctx:
            audit.apply_actions(
                client=ForbiddenClient(),
                pr=pr,
                plan=plan,
                merge_method="MERGE",
                dry_run=False,
            )
        self.assertTrue(ctx.exception.has_error_type("FORBIDDEN"))
        self.assertFalse(ctx.exception.has_error_type("UNPROCESSABLE"))

        stderr_buf = io.StringIO()
        with redirect_stderr(stderr_buf):
            results = audit.audit_pull_requests(
                client=ForbiddenClient(),
                pull_requests=[pr],
                required_checks=audit.DEFAULT_REQUIRED_CHECKS,
                merge_method="MERGE",
                dry_run=False,
            )
        self.assertEqual(len(results), 1)
        self.assertIn("FORBIDDEN", results[0]["error"])
        self.assertNotEqual(results[0]["auto_merge_action"], "skip")

    def test_bot_author_normalization_accepts_graphql_rest_and_custom_logins(self) -> None:
        for login in ("github-actions", "github-actions[bot]", "GitHub-Actions", "GITHUB-ACTIONS[BOT]"):
            with self.subTest(allowed_default=login):
                self.assertTrue(audit.is_allowed_bot_author(login))

        for login in ("", "   ", "external-user", "github-actions-fake", "bot[bot]"):
            with self.subTest(rejected_default=login):
                self.assertFalse(audit.is_allowed_bot_author(login))

        self.assertTrue(audit.is_allowed_bot_author("custom-audit", ("custom-audit[bot]",)))
        self.assertTrue(audit.is_allowed_bot_author("custom-audit[bot]", ("custom-audit",)))
        self.assertFalse(audit.is_allowed_bot_author("github-actions", ("custom-audit",)))
        self.assertFalse(audit.is_allowed_bot_author("github-actions", ()))

    def test_external_comment_with_marker_is_ignored_in_favor_of_bot_comment(self) -> None:
        pr_with_spoofed_comment = make_pr(
            number=101,
            node_id="PR_101",
            comments=(
                audit.ExistingComment(
                    database_id=9001,
                    body=f"{audit.COMMENT_MARKER}\nOld bot triage comment",
                    author_login="github-actions",
                ),
                audit.ExistingComment(
                    database_id=9002,
                    body=f"{audit.COMMENT_MARKER}\nbenign marker",
                    author_login="external-user",
                ),
            ),
        )
        pr_second = make_pr(number=102, node_id="PR_102")

        class GuardedCommentClient(RecordingClient):
            def update_comment(self, comment_id: int, body: str) -> None:
                if comment_id == 9002:
                    raise RuntimeError(
                        "GitHub API PATCH /repos/Kaleaon/Linkpoint-Android/issues/comments/9002 "
                        "failed (403): Resource not accessible by integration"
                    )
                super().update_comment(comment_id, body)

        client = GuardedCommentClient()
        results = audit.audit_pull_requests(
            client=client,
            pull_requests=[pr_with_spoofed_comment, pr_second],
            required_checks=audit.DEFAULT_REQUIRED_CHECKS,
            merge_method="MERGE",
            dry_run=False,
        )

        self.assertEqual(len(results), 2)
        self.assertIsNone(results[0]["error"])
        self.assertIsNone(results[1]["error"])
        update_calls = [c for c in client.calls if c[0] == "update_comment"]
        self.assertEqual(len(update_calls), 1)
        self.assertEqual(update_calls[0][1], 9001)
        self.assertIn(("enable_auto_merge", "PR_102", "MERGE"), client.calls)

    def test_external_only_or_empty_author_marker_comment_is_never_updated(self) -> None:
        external_comments = (
            audit.ExistingComment(
                database_id=9002,
                body=f"{audit.COMMENT_MARKER}\nspoofed by external user",
                author_login="external-user",
            ),
            audit.ExistingComment(
                database_id=9003,
                body=f"{audit.COMMENT_MARKER}\nmissing author",
                author_login="",
            ),
        )

        # When triage comment is needed (conflicting PR), create a new bot comment instead of updating #9002/#9003.
        pr_conflicting = make_pr(
            mergeable="CONFLICTING",
            merge_state_status="DIRTY",
            comments=external_comments,
        )
        decision_conflicting = audit.classify_pr(pr_conflicting, audit.DEFAULT_REQUIRED_CHECKS)
        plan_conflicting = audit.plan_actions(pr_conflicting, decision_conflicting)
        self.assertEqual(plan_conflicting.comment_action, "create")
        self.assertIsNone(plan_conflicting.comment_id)
        self.assertIsNotNone(plan_conflicting.comment_body)

        # When no triage comment is needed (clean PR), do not update external comment.
        pr_clean = make_pr(comments=external_comments)
        decision_clean = audit.classify_pr(pr_clean, audit.DEFAULT_REQUIRED_CHECKS)
        plan_clean = audit.plan_actions(pr_clean, decision_clean)
        self.assertEqual(plan_clean.comment_action, "none")
        self.assertIsNone(plan_clean.comment_id)

    def test_apply_actions_handles_http_403_and_404_on_comment_update_cleanly(self) -> None:
        for code in (403, 404):
            with self.subTest(status_code=code):
                pr = make_pr(
                    comments=(
                        audit.ExistingComment(
                            database_id=9001,
                            body=f"{audit.COMMENT_MARKER}\nOld bot triage comment",
                            author_login="github-actions[bot]",
                        ),
                    ),
                )
                decision = audit.classify_pr(pr, audit.DEFAULT_REQUIRED_CHECKS)
                plan = audit.plan_actions(pr, decision)
                self.assertEqual(plan.comment_action, "update")
                self.assertEqual(plan.comment_id, 9001)

                class FailingCommentClient(RecordingClient):
                    def update_comment(self, comment_id: int, body: str) -> None:
                        raise RuntimeError(
                            f"GitHub API PATCH https://api.github.com/repos/Kaleaon/Linkpoint-Android/"
                            f"issues/comments/{comment_id} failed ({code}): Forbidden or missing"
                        )

                client = FailingCommentClient()
                err_buf = io.StringIO()
                with redirect_stderr(err_buf):
                    executed = audit.apply_actions(
                        client=client,
                        pr=pr,
                        plan=plan,
                        merge_method="MERGE",
                        dry_run=False,
                    )

                self.assertIn(f"HTTP {code}", err_buf.getvalue())
                self.assertTrue(
                    any(f"failed to update triage comment #9001 (HTTP {code})" in item for item in executed)
                )
                # Subsequent actions on the same PR still run.
                self.assertIn(("enable_auto_merge", pr.node_id, "MERGE"), client.calls)
                self.assertIn("enable auto-merge (MERGE)", executed)

    def test_audit_pull_requests_isolates_per_pr_mutation_errors(self) -> None:
        pr_failing = make_pr(
            number=101,
            node_id="PR_101",
            mergeable="CONFLICTING",
            merge_state_status="DIRTY",
        )
        pr_ok_1 = make_pr(number=102, node_id="PR_102")
        pr_ok_2 = make_pr(number=103, node_id="PR_103")

        class PartialFailureClient(RecordingClient):
            def add_labels(self, pr_number: int, labels: tuple[str, ...]) -> None:
                if pr_number == 101:
                    raise RuntimeError(
                        "GitHub API POST /issues/101/labels failed (403): Resource not accessible\n"
                        "detail | pipe"
                    )
                super().add_labels(pr_number, labels)

        client = PartialFailureClient()
        err_buf = io.StringIO()
        with redirect_stderr(err_buf):
            results = audit.audit_pull_requests(
                client=client,
                pull_requests=[pr_failing, pr_ok_1, pr_ok_2],
                required_checks=audit.DEFAULT_REQUIRED_CHECKS,
                merge_method="MERGE",
                dry_run=False,
            )

        self.assertEqual(len(results), 3)
        self.assertIn("failed (403)", results[0]["error"])
        self.assertTrue(results[0]["actions"][0].startswith("error: "))
        self.assertIsNone(results[1]["error"])
        self.assertIsNone(results[2]["error"])
        self.assertIn("PR #101", err_buf.getvalue())
        self.assertIn(("enable_auto_merge", "PR_102", "MERGE"), client.calls)
        self.assertIn(("enable_auto_merge", "PR_103", "MERGE"), client.calls)

        summary = audit.format_step_summary(results, dry_run=False)
        self.assertIn("Encountered errors on **1** pull request(s)", summary)
        self.assertIn("detail \\| pipe", summary)
        self.assertIn("| #102 | `queue-eligible` | 2 | `enable` | — | enable auto-merge (MERGE) |", summary)
        self.assertIn("| #103 | `queue-eligible` | 2 | `enable` | — | enable auto-merge (MERGE) |", summary)

    def test_direct_merge_handles_expected_rejections_gracefully_and_continues_remaining_prs(self) -> None:
        rejection_cases = (
            (
                "head_sha_mismatch",
                audit.GitHubGraphQLError(
                    [{"type": "UNPROCESSABLE", "message": "Head branch was modified. Review and try the merge again."}]
                ),
                "head SHA mismatch",
            ),
            (
                "branch_protection",
                audit.GitHubGraphQLError(
                    [{"type": "FORBIDDEN", "message": "Branch protection rule prevents merging without required status check"}]
                ),
                "branch protection rejection",
            ),
            (
                "already_merged",
                audit.GitHubGraphQLError(
                    [{"type": "UNPROCESSABLE", "message": "Pull request was already merged"}]
                ),
                "already merged",
            ),
        )
        for label, exc_to_raise, expected_reason in rejection_cases:
            with self.subTest(case=label):
                class RejectFirstMergeClient(RecordingClient):
                    def merge_pull_request(
                        self,
                        pull_request_id: str,
                        merge_method: str,
                        expected_head_oid: str,
                    ) -> None:
                        self.calls.append(
                            ("merge_pull_request", pull_request_id, merge_method, expected_head_oid)
                        )
                        if pull_request_id == "PR_101":
                            raise exc_to_raise

                client = RejectFirstMergeClient()
                pr1 = make_pr(number=101, node_id="PR_101", merge_state_status="CLEAN", behind_by=0)
                pr2 = make_pr(number=102, node_id="PR_102", merge_state_status="CLEAN", behind_by=0)
                stderr_buf = io.StringIO()
                with redirect_stderr(stderr_buf):
                    results = audit.audit_pull_requests(
                        client=client,
                        pull_requests=[pr1, pr2],
                        required_checks=audit.DEFAULT_REQUIRED_CHECKS,
                        merge_method="MERGE",
                        dry_run=False,
                    )

                self.assertEqual([r["number"] for r in results], [101, 102])
                self.assertEqual(results[0]["auto_merge_action"], "skip-merge")
                self.assertFalse(results[0]["direct_merge"])
                self.assertIsNone(results[0]["error"])
                self.assertEqual(
                    results[0]["actions"],
                    [f"skip direct merge (MERGE): {expected_reason}"],
                )
                self.assertEqual(results[1]["auto_merge_action"], "direct-merge")
                self.assertTrue(results[1]["direct_merge"])
                self.assertIsNone(results[1]["error"])
                self.assertEqual(
                    client.calls,
                    [
                        ("merge_pull_request", "PR_101", "MERGE", pr1.head_ref_oid),
                        ("merge_pull_request", "PR_102", "MERGE", pr2.head_ref_oid),
                    ],
                )
                self.assertIn("PR #101", stderr_buf.getvalue())
                self.assertIn(expected_reason, stderr_buf.getvalue())

                summary = audit.format_step_summary(results, dry_run=False)
                self.assertIn(f"| #101 | `queue-eligible` | 0 | `skip-merge` | — | skip direct merge (MERGE): {expected_reason} |", summary)
                self.assertIn(f"| #102 | `queue-eligible` | 0 | `direct-merge` | — | direct merge (MERGE, head={pr2.head_ref_oid[:12]}) |", summary)

    def test_unexpected_graphql_error_during_direct_merge_raises(self) -> None:
        class ForbiddenMergeClient(RecordingClient):
            def merge_pull_request(
                self,
                pull_request_id: str,
                merge_method: str,
                expected_head_oid: str,
            ) -> None:
                raise audit.GitHubGraphQLError(
                    [{"type": "FORBIDDEN", "message": "Resource not accessible by integration"}]
                )

        pr = make_pr(number=101, node_id="PR_101", merge_state_status="CLEAN", behind_by=0)
        decision = audit.classify_pr(pr, audit.DEFAULT_REQUIRED_CHECKS)
        plan = audit.plan_actions(pr, decision)
        with self.assertRaises(audit.GitHubGraphQLError):
            audit.apply_actions(
                client=ForbiddenMergeClient(),
                pr=pr,
                plan=plan,
                merge_method="MERGE",
                dry_run=False,
            )

        stderr_buf = io.StringIO()
        with redirect_stderr(stderr_buf):
            results = audit.audit_pull_requests(
                client=ForbiddenMergeClient(),
                pull_requests=[pr],
                required_checks=audit.DEFAULT_REQUIRED_CHECKS,
                merge_method="MERGE",
                dry_run=False,
            )
        self.assertEqual(len(results), 1)
        self.assertIn("FORBIDDEN", results[0]["error"])
        self.assertFalse(results[0]["direct_merge"])
        self.assertNotEqual(results[0]["auto_merge_action"], "skip-merge")

    def test_dry_run_makes_zero_mutating_calls_for_direct_merge_and_eager_auto_merge(self) -> None:
        client = RecordingClient()
        pr_clean = make_pr(
            number=101,
            node_id="PR_101",
            merge_state_status="CLEAN",
            behind_by=0,
        )
        pending_checks = tuple(
            c for c in make_passing_checks() if c["name"] != "OpenSim Live Gate"
        )
        pr_pending = make_pr(
            number=102,
            node_id="PR_102",
            merge_state_status="BLOCKED",
            check_contexts=pending_checks,
            behind_by=1,
        )
        results = audit.audit_pull_requests(
            client=client,
            pull_requests=[pr_clean, pr_pending],
            required_checks=audit.DEFAULT_REQUIRED_CHECKS,
            merge_method="MERGE",
            dry_run=True,
        )
        self.assertEqual(client.calls, [])
        self.assertEqual(results[0]["auto_merge_action"], "direct-merge")
        self.assertTrue(results[0]["direct_merge"])
        self.assertEqual(
            results[0]["actions"],
            [f"[dry-run] direct merge (MERGE, head={pr_clean.head_ref_oid[:12]})"],
        )
        self.assertEqual(results[1]["classification"], "waiting")
        self.assertEqual(results[1]["auto_merge_action"], "enable")
        self.assertTrue(results[1]["enable_auto_merge"])
        self.assertEqual(
            results[1]["actions"],
            ["[dry-run] enable auto-merge (MERGE)"],
        )

        summary = audit.format_step_summary(results, dry_run=True)
        self.assertIn("## PR Conflict & Merge Queue Audit (Dry-Run)", summary)
        self.assertIn(f"| #101 | `queue-eligible` | 0 | `direct-merge` | — | [dry-run] direct merge (MERGE, head={pr_clean.head_ref_oid[:12]}) |", summary)
        self.assertIn("| #102 | `waiting` | 1 | `enable` | — | [dry-run] enable auto-merge (MERGE) |", summary)

    def test_comment_churn_suppressed_when_only_behind_by_changes(self) -> None:
        pr_initial = make_pr(
            mergeable="CONFLICTING",
            merge_state_status="DIRTY",
            behind_by=5,
            labels=(audit.LABEL_MERGE_CONFLICT,),
            conflicting_files=("app/src/main/res/values/strings.xml",),
        )
        initial_decision = audit.classify_pr(pr_initial, audit.DEFAULT_REQUIRED_CHECKS)
        initial_body = audit.render_triage_comment(initial_decision, pr_initial)

        # Only behind_by changes (5 -> 12, still non-stale, same classification & reasons) -> zero update_comment calls
        pr_drifted = make_pr(
            mergeable="CONFLICTING",
            merge_state_status="DIRTY",
            behind_by=12,
            labels=(audit.LABEL_MERGE_CONFLICT,),
            conflicting_files=("app/src/main/res/values/strings.xml",),
            comments=(
                audit.ExistingComment(
                    database_id=555,
                    body=initial_body,
                    author_login="github-actions",
                ),
            ),
        )
        client_no_churn = RecordingClient()
        audit.audit_pull_requests(
            client=client_no_churn,
            pull_requests=[pr_drifted],
            required_checks=audit.DEFAULT_REQUIRED_CHECKS,
            merge_method="MERGE",
            dry_run=False,
        )
        self.assertEqual(client_no_churn.calls, [])

        # Crossing stale threshold (12 -> 25, is_stale flips False -> True) -> MUST update comment and add stale label
        pr_now_stale = make_pr(
            mergeable="CONFLICTING",
            merge_state_status="DIRTY",
            behind_by=25,
            labels=(audit.LABEL_MERGE_CONFLICT,),
            conflicting_files=("app/src/main/res/values/strings.xml",),
            comments=(
                audit.ExistingComment(
                    database_id=555,
                    body=initial_body,
                    author_login="github-actions",
                ),
            ),
        )
        client_stale_transition = RecordingClient()
        audit.audit_pull_requests(
            client=client_stale_transition,
            pull_requests=[pr_now_stale],
            required_checks=audit.DEFAULT_REQUIRED_CHECKS,
            merge_method="MERGE",
            dry_run=False,
        )
        update_calls = [c for c in client_stale_transition.calls if c[0] == "update_comment"]
        self.assertEqual(len(update_calls), 1)
        stale_body = update_calls[0][2]
        self.assertIn("(stale)", stale_body)

        # Further drift while already stale (25 -> 40, is_stale stays True) -> zero update_comment calls
        pr_still_stale = make_pr(
            mergeable="CONFLICTING",
            merge_state_status="DIRTY",
            behind_by=40,
            labels=(audit.LABEL_MERGE_CONFLICT, audit.LABEL_STALE_BRANCH),
            conflicting_files=("app/src/main/res/values/strings.xml",),
            comments=(
                audit.ExistingComment(
                    database_id=555,
                    body=stale_body,
                    author_login="github-actions",
                ),
            ),
        )
        client_still_stale = RecordingClient()
        audit.audit_pull_requests(
            client=client_still_stale,
            pull_requests=[pr_still_stale],
            required_checks=audit.DEFAULT_REQUIRED_CHECKS,
            merge_method="MERGE",
            dry_run=False,
        )
        self.assertEqual(client_still_stale.calls, [])

        # Changing conflicting_files reason list -> MUST update comment
        pr_new_conflict = make_pr(
            mergeable="CONFLICTING",
            merge_state_status="DIRTY",
            behind_by=41,
            labels=(audit.LABEL_MERGE_CONFLICT, audit.LABEL_STALE_BRANCH),
            conflicting_files=("app/src/main/res/values/strings.xml", "README.md"),
            comments=(
                audit.ExistingComment(
                    database_id=555,
                    body=stale_body,
                    author_login="github-actions",
                ),
            ),
        )
        client_reason_change = RecordingClient()
        audit.audit_pull_requests(
            client=client_reason_change,
            pull_requests=[pr_new_conflict],
            required_checks=audit.DEFAULT_REQUIRED_CHECKS,
            merge_method="MERGE",
            dry_run=False,
        )
        self.assertEqual([c[0] for c in client_reason_change.calls], ["update_comment"])
        self.assertIn("`README.md`", client_reason_change.calls[0][2])


class GraphQLPaginationAndRevocationClientTest(unittest.TestCase):
    def _make_open_pr_node(
        self,
        *,
        contexts_page1: list[dict[str, Any]],
        contexts_has_next: bool = False,
        contexts_cursor: str | None = None,
        reviews_page1: list[dict[str, Any]] | None = None,
        reviews_has_next: bool = False,
        reviews_cursor: str | None = None,
        review_decision: str | None = None,
    ) -> dict[str, Any]:
        return {
            "id": "PR_node_200",
            "number": 200,
            "title": "Large PR with many checks",
            "url": "https://github.com/Kaleaon/Linkpoint-Android/pull/200",
            "isDraft": False,
            "isCrossRepository": False,
            "mergeable": "MERGEABLE",
            "mergeStateStatus": "BEHIND",
            "reviewDecision": review_decision,
            "baseRefName": "main",
            "baseRefOid": "1111111111111111111111111111111111111111",
            "headRefName": "feature/large",
            "headRefOid": "2222222222222222222222222222222222222222",
            "autoMergeRequest": None,
            "mergeQueueEntry": None,
            "labels": {"nodes": []},
            "files": {
                "pageInfo": {"hasNextPage": False, "endCursor": None},
                "nodes": [{"path": "app/src/main/kotlin/app/linkpoint/viewer/ui/HudScreen.kt"}],
            },
            "reviewThreads": {
                "pageInfo": {"hasNextPage": False, "endCursor": None},
                "nodes": [],
            },
            "latestReviews": {
                "pageInfo": {"hasNextPage": reviews_has_next, "endCursor": reviews_cursor},
                "nodes": reviews_page1 or [],
            },
            "comments": {
                "pageInfo": {"hasNextPage": False, "endCursor": None},
                "nodes": [],
            },
            "commits": {
                "nodes": [
                    {
                        "commit": {
                            "oid": "2222222222222222222222222222222222222222",
                            "statusCheckRollup": {
                                "contexts": {
                                    "pageInfo": {
                                        "hasNextPage": contexts_has_next,
                                        "endCursor": contexts_cursor,
                                    },
                                    "nodes": contexts_page1,
                                }
                            },
                        }
                    }
                ]
            },
        }

    def test_fetch_open_pull_requests_paginates_check_contexts_across_pages(self) -> None:
        page1_contexts = [
            {
                "__typename": "CheckRun",
                "name": f"extra-check-{idx}",
                "status": "COMPLETED",
                "conclusion": "SUCCESS",
                "startedAt": "2026-12-14T10:00:00Z",
                "completedAt": "2026-12-14T10:05:00Z",
            }
            for idx in range(100)
        ]
        page2_contexts = list(make_passing_checks())
        pr_node = self._make_open_pr_node(
            contexts_page1=page1_contexts,
            contexts_has_next=True,
            contexts_cursor="ctx_cursor_1",
        )

        class FakePaginatingClient(audit.GitHubClient):
            def graphql(self, query: str, variables: dict[str, Any]) -> dict[str, Any]:
                if query == audit.OPEN_PRS_GRAPHQL_QUERY:
                    return {
                        "repository": {
                            "pullRequests": {
                                "pageInfo": {"hasNextPage": False, "endCursor": None},
                                "nodes": [pr_node],
                            }
                        }
                    }
                if query == audit.PR_CHECK_CONTEXTS_PAGE_QUERY:
                    assert variables == {"id": "PR_node_200", "cursor": "ctx_cursor_1"}
                    return {
                        "node": {
                            "commits": {
                                "nodes": [
                                    {
                                        "commit": {
                                            "oid": "2222222222222222222222222222222222222222",
                                            "statusCheckRollup": {
                                                "contexts": {
                                                    "pageInfo": {
                                                        "hasNextPage": False,
                                                        "endCursor": None,
                                                    },
                                                    "nodes": page2_contexts,
                                                }
                                            },
                                        }
                                    }
                                ]
                            }
                        }
                    }
                raise AssertionError(f"Unexpected query: {query}")

            def fetch_compare_behind_by(self, base_ref: str, head_sha: str) -> int | None:
                return 0

        client = FakePaginatingClient(repo="Kaleaon/Linkpoint-Android", token="test-token")
        snapshots = client.fetch_open_pull_requests(base_branch="main")
        self.assertEqual(len(snapshots), 1)
        snap = snapshots[0]
        self.assertTrue(snap.check_contexts_complete)
        self.assertEqual(len(snap.check_contexts), 103)

        decision = audit.classify_pr(snap, audit.DEFAULT_REQUIRED_CHECKS)
        self.assertEqual(decision.classification, "queue-eligible")
        self.assertTrue(decision.should_enable_auto_merge)

    def test_fetch_open_pull_requests_fails_closed_when_check_contexts_hit_page_cap(self) -> None:
        pr_node = self._make_open_pr_node(
            contexts_page1=list(make_passing_checks()),
            contexts_has_next=True,
            contexts_cursor="ctx_cursor_0",
        )

        class TruncatedContextsClient(audit.GitHubClient):
            def __init__(self) -> None:
                super().__init__(repo="Kaleaon/Linkpoint-Android", token="test-token")
                self.page_calls = 0

            def graphql(self, query: str, variables: dict[str, Any]) -> dict[str, Any]:
                if query == audit.OPEN_PRS_GRAPHQL_QUERY:
                    return {
                        "repository": {
                            "pullRequests": {
                                "pageInfo": {"hasNextPage": False, "endCursor": None},
                                "nodes": [pr_node],
                            }
                        }
                    }
                if query == audit.PR_CHECK_CONTEXTS_PAGE_QUERY:
                    self.page_calls += 1
                    return {
                        "node": {
                            "commits": {
                                "nodes": [
                                    {
                                        "commit": {
                                            "oid": "2222222222222222222222222222222222222222",
                                            "statusCheckRollup": {
                                                "contexts": {
                                                    "pageInfo": {
                                                        "hasNextPage": True,
                                                        "endCursor": f"ctx_cursor_{self.page_calls}",
                                                    },
                                                    "nodes": [],
                                                }
                                            },
                                        }
                                    }
                                ]
                            }
                        }
                    }
                raise AssertionError(f"Unexpected query: {query}")

            def fetch_compare_behind_by(self, base_ref: str, head_sha: str) -> int | None:
                return 0

        client = TruncatedContextsClient()
        snapshots = client.fetch_open_pull_requests(base_branch="main")
        self.assertEqual(client.page_calls, audit.MAX_PAGINATION_PAGES)
        snap = snapshots[0]
        self.assertFalse(snap.check_contexts_complete)

        decision = audit.classify_pr(snap, audit.DEFAULT_REQUIRED_CHECKS)
        self.assertEqual(decision.classification, "waiting")
        self.assertFalse(decision.should_enable_auto_merge)

    def test_fetch_open_pull_requests_fails_closed_on_stale_or_missing_commit_oid(self) -> None:
        scenarios = (
            ("mismatched_commit_oid", "2222222222222222222222222222222222222222", "9999999999999999999999999999999999999999"),
            ("missing_commit_oid", "2222222222222222222222222222222222222222", ""),
            ("missing_head_ref_oid", "", "2222222222222222222222222222222222222222"),
        )
        for label, head_oid, commit_oid in scenarios:
            with self.subTest(case=label):
                pr_node = self._make_open_pr_node(contexts_page1=list(make_passing_checks()))
                pr_node["headRefOid"] = head_oid
                pr_node["files"]["nodes"] = [
                    {"path": "core/src/main/kotlin/app/linkpoint/core/net/UdpCircuit.kt"}
                ]
                pr_node["commits"]["nodes"][0]["commit"]["oid"] = commit_oid

                class StaleOidClient(audit.GitHubClient):
                    def graphql(self, query: str, variables: dict[str, Any]) -> dict[str, Any]:
                        if query == audit.OPEN_PRS_GRAPHQL_QUERY:
                            return {
                                "repository": {
                                    "pullRequests": {
                                        "pageInfo": {"hasNextPage": False, "endCursor": None},
                                        "nodes": [pr_node],
                                    }
                                }
                            }
                        raise AssertionError(f"Unexpected query: {query}")

                    def fetch_compare_behind_by(self, base_ref: str, head_sha: str) -> int | None:
                        return 0

                client = StaleOidClient(repo="Kaleaon/Linkpoint-Android", token="test-token")
                snapshots = client.fetch_open_pull_requests(base_branch="main")
                self.assertEqual(len(snapshots), 1)
                snap = snapshots[0]
                self.assertFalse(snap.check_contexts_complete)
                self.assertEqual(snap.check_contexts, ())

                decision = audit.classify_pr(snap, audit.DEFAULT_REQUIRED_CHECKS)
                self.assertEqual(decision.classification, "excluded")
                self.assertTrue(decision.is_excluded)
                self.assertIn(audit.LABEL_AUTO_MERGE_EXCLUDED, decision.desired_labels)
                self.assertFalse(decision.should_enable_auto_merge)
                self.assertFalse(decision.should_direct_merge)

    def test_fetch_open_pull_requests_paginates_latest_reviews_and_detects_blocker(self) -> None:
        pr_node = self._make_open_pr_node(
            contexts_page1=list(make_passing_checks()),
            reviews_page1=[{"state": "COMMENTED", "author": {"login": "alice"}}],
            reviews_has_next=True,
            reviews_cursor="rev_cursor_1",
        )

        class PaginatedReviewsClient(audit.GitHubClient):
            def graphql(self, query: str, variables: dict[str, Any]) -> dict[str, Any]:
                if query == audit.OPEN_PRS_GRAPHQL_QUERY:
                    return {
                        "repository": {
                            "pullRequests": {
                                "pageInfo": {"hasNextPage": False, "endCursor": None},
                                "nodes": [pr_node],
                            }
                        }
                    }
                if query == audit.PR_LATEST_REVIEWS_PAGE_QUERY:
                    assert variables == {"id": "PR_node_200", "cursor": "rev_cursor_1"}
                    return {
                        "node": {
                            "latestReviews": {
                                "pageInfo": {"hasNextPage": False, "endCursor": None},
                                "nodes": [
                                    {"state": "CHANGES_REQUESTED", "author": {"login": "coderabbitai"}}
                                ],
                            }
                        }
                    }
                raise AssertionError(f"Unexpected query: {query}")

            def fetch_compare_behind_by(self, base_ref: str, head_sha: str) -> int | None:
                return 0

        client = PaginatedReviewsClient(repo="Kaleaon/Linkpoint-Android", token="test-token")
        snapshots = client.fetch_open_pull_requests(base_branch="main")
        snap = snapshots[0]
        self.assertTrue(snap.reviews_complete)
        self.assertEqual(
            snap.latest_reviews,
            (
                audit.PullRequestReview(author_login="alice", state="COMMENTED"),
                audit.PullRequestReview(author_login="coderabbitai", state="CHANGES_REQUESTED"),
            ),
        )
        decision = audit.classify_pr(snap, audit.DEFAULT_REQUIRED_CHECKS)
        self.assertEqual(decision.classification, "waiting")
        self.assertEqual(decision.changes_requested_by, ("@coderabbitai",))
        self.assertFalse(decision.should_enable_auto_merge)

    def test_disable_auto_merge_handles_ignorable_errors_and_raises_unexpected_errors(self) -> None:
        class ErrorClient(audit.GitHubClient):
            def __init__(self, error_msg: str) -> None:
                super().__init__(repo="Kaleaon/Linkpoint-Android", token="test-token")
                self.error_msg = error_msg

            def graphql(self, query: str, variables: dict[str, Any]) -> dict[str, Any]:
                assert query == audit.DISABLE_AUTO_MERGE_MUTATION
                assert variables == {"pullRequestId": "PR_123"}
                raise RuntimeError(self.error_msg)

        for ignorable in (
            "GitHub GraphQL error: [{'message': 'Pull request auto merge is not enabled for this pull request'}]",
            "GitHub GraphQL error: [{'message': 'Pull request is already merged'}]",
            "GitHub GraphQL error: [{'message': 'Pull request is closed'}]",
        ):
            with self.subTest(ignorable=ignorable):
                ErrorClient(ignorable).disable_auto_merge("PR_123")

        with self.assertRaises(RuntimeError):
            ErrorClient("GitHub API POST failed (403): Resource not accessible").disable_auto_merge("PR_123")

    def test_graphql_raises_github_graphql_error_preserving_error_types(self) -> None:
        class StubRequestClient(audit.GitHubClient):
            def _request_json(
                self,
                method: str,
                url: str,
                payload: dict[str, Any] | None = None,
            ) -> Any:
                return {
                    "data": {"enablePullRequestAutoMerge": None},
                    "errors": [
                        {
                            "type": "UNPROCESSABLE",
                            "path": ["enablePullRequestAutoMerge"],
                            "message": "Pull request Pull request is in clean status",
                        }
                    ],
                }

        client = StubRequestClient(repo="Kaleaon/Linkpoint-Android", token="test-token")
        with self.assertRaises(audit.GitHubGraphQLError) as ctx:
            client.enable_auto_merge("PR_123", "MERGE")
        self.assertIsInstance(ctx.exception, RuntimeError)
        self.assertEqual(ctx.exception.error_types, frozenset({"UNPROCESSABLE"}))
        self.assertTrue(ctx.exception.has_error_type("UNPROCESSABLE"))
        self.assertIn("Pull request is in clean status", str(ctx.exception))

    def test_fetch_open_pull_requests_and_audit_patch_bot_comment_not_external_comment(self) -> None:
        pr_node_1 = self._make_open_pr_node(contexts_page1=list(make_passing_checks()))
        pr_node_1["number"] = 201
        pr_node_1["id"] = "PR_node_201"
        pr_node_1["comments"] = {
            "pageInfo": {"hasNextPage": False, "endCursor": None},
            "nodes": [
                {
                    "id": "IC_bot_9001",
                    "databaseId": 9001,
                    "body": f"{audit.COMMENT_MARKER}\nOld bot triage comment",
                    "author": {"login": "github-actions"},
                },
                {
                    "id": "IC_ext_9002",
                    "databaseId": 9002,
                    "body": f"{audit.COMMENT_MARKER}\nbenign marker",
                    "author": {"login": "external-user"},
                },
            ],
        }
        pr_node_2 = self._make_open_pr_node(contexts_page1=list(make_passing_checks()))
        pr_node_2["number"] = 202
        pr_node_2["id"] = "PR_node_202"

        class FakeGraphQLAuditClient(audit.GitHubClient):
            def __init__(self) -> None:
                super().__init__(repo="Kaleaon/Linkpoint-Android", token="test-token")
                self.patched_comment_ids: list[int] = []
                self.enabled_auto_merge_ids: list[str] = []

            def graphql(self, query: str, variables: dict[str, Any]) -> dict[str, Any]:
                if query == audit.OPEN_PRS_GRAPHQL_QUERY:
                    return {
                        "repository": {
                            "pullRequests": {
                                "pageInfo": {"hasNextPage": False, "endCursor": None},
                                "nodes": [pr_node_1, pr_node_2],
                            }
                        }
                    }
                raise AssertionError(f"Unexpected query: {query}")

            def fetch_compare_behind_by(self, base_ref: str, head_sha: str) -> int | None:
                return 0

            def update_comment(self, comment_id: int, body: str) -> None:
                if comment_id == 9002:
                    raise RuntimeError("GitHub API PATCH failed (403): cannot edit external user comment")
                self.patched_comment_ids.append(comment_id)

            def enable_auto_merge(self, pull_request_id: str, merge_method: str) -> None:
                self.enabled_auto_merge_ids.append(pull_request_id)

        client = FakeGraphQLAuditClient()
        snapshots = client.fetch_open_pull_requests(base_branch="main")
        results = audit.audit_pull_requests(
            client=client,
            pull_requests=snapshots,
            required_checks=audit.DEFAULT_REQUIRED_CHECKS,
            merge_method="MERGE",
            dry_run=False,
        )

        self.assertEqual(len(results), 2)
        self.assertEqual(client.patched_comment_ids, [9001])
        self.assertEqual(client.enabled_auto_merge_ids, ["PR_node_201", "PR_node_202"])
        self.assertTrue(all(item["error"] is None for item in results))

    def test_merge_pull_request_sends_graphql_mutation_with_expected_head_oid(self) -> None:
        recorded: list[tuple[str, dict[str, Any]]] = []

        class StubMergeClient(audit.GitHubClient):
            def graphql(self, query: str, variables: dict[str, Any]) -> dict[str, Any]:
                recorded.append((query, variables))
                return {
                    "mergePullRequest": {
                        "pullRequest": {
                            "number": 101,
                            "merged": True,
                            "mergeCommit": {"oid": "3333333333333333333333333333333333333333"},
                        }
                    }
                }

        client = StubMergeClient(repo="Kaleaon/Linkpoint-Android", token="test-token")
        client.merge_pull_request(
            "PR_kwDO_test_1",
            "MERGE",
            "2222222222222222222222222222222222222222",
        )
        self.assertEqual(len(recorded), 1)
        self.assertEqual(recorded[0][0], audit.MERGE_PULL_REQUEST_MUTATION)
        self.assertEqual(
            recorded[0][1],
            {
                "pullRequestId": "PR_kwDO_test_1",
                "mergeMethod": "MERGE",
                "expectedHeadOid": "2222222222222222222222222222222222222222",
            },
        )


class GitMergeTreeConflictParserTest(unittest.TestCase):
    def test_parse_merge_tree_conflicts_extracts_sorted_paths(self) -> None:
        stdout = (
            "0123456789abcdef0123456789abcdef01234567\n"
            "app/src/main/res/values/strings.xml\n"
            "README.md\n"
            "\n"
            "CONFLICT (content): Merge conflict in README.md\n"
        )
        self.assertEqual(
            audit.parse_merge_tree_conflicts(1, stdout),
            ("README.md", "app/src/main/res/values/strings.xml"),
        )
        self.assertEqual(audit.parse_merge_tree_conflicts(0, stdout), ())

    def test_real_git_merge_tree_detects_conflicting_file(self) -> None:
        with tempfile.TemporaryDirectory() as tmpdir:
            repo = Path(tmpdir)

            def git(*args: str) -> str:
                proc = subprocess.run(
                    ["git", *args],
                    cwd=repo,
                    capture_output=True,
                    text=True,
                    check=True,
                )
                return proc.stdout.strip()

            git("init", "-b", "main")
            git("config", "user.email", "ci@example.com")
            git("config", "user.name", "CI Test")
            (repo / "shared.txt").write_text("base\n", encoding="utf-8")
            git("add", "shared.txt")
            git("commit", "-m", "base")

            git("checkout", "-b", "feature")
            (repo / "shared.txt").write_text("feature change\n", encoding="utf-8")
            git("commit", "-am", "feature change")
            feature_sha = git("rev-parse", "HEAD")

            git("checkout", "main")
            (repo / "shared.txt").write_text("main change\n", encoding="utf-8")
            git("commit", "-am", "main change")
            main_sha = git("rev-parse", "HEAD")

            proc = subprocess.run(
                ["git", "merge-tree", "--write-tree", "--name-only", "--no-messages", main_sha, feature_sha],
                cwd=repo,
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertEqual(proc.returncode, 1)
            self.assertEqual(
                audit.parse_merge_tree_conflicts(proc.returncode, proc.stdout),
                ("shared.txt",),
            )

    def test_detect_conflicting_files_git_unshallows_depth_1_clone(self) -> None:
        with tempfile.TemporaryDirectory() as tmpdir:
            tmp = Path(tmpdir)
            bare_origin = tmp / "origin.git"
            work = tmp / "work"
            shallow = tmp / "shallow"

            def git(cwd: Path, *args: str) -> str:
                proc = subprocess.run(
                    ["git", *args],
                    cwd=cwd,
                    capture_output=True,
                    text=True,
                    check=True,
                )
                return proc.stdout.strip()

            git(tmp, "init", "--bare", "-b", "main", str(bare_origin))
            git(tmp, "init", "-b", "main", str(work))
            git(work, "config", "user.email", "ci@example.com")
            git(work, "config", "user.name", "CI Test")
            git(work, "remote", "add", "origin", str(bare_origin))

            (work / "shared.txt").write_text("base\n", encoding="utf-8")
            git(work, "add", "shared.txt")
            git(work, "commit", "-m", "base")

            # Branch PR #42 off the base commit and introduce a conflicting edit.
            git(work, "checkout", "-b", "pr-42")
            (work / "shared.txt").write_text("pr 42 change\n", encoding="utf-8")
            git(work, "commit", "-am", "pr 42 change")
            pr_head_sha = git(work, "rev-parse", "HEAD")
            git(work, "push", "origin", "HEAD:refs/pull/42/head")

            # Advance main by two commits so refs/pull/42/head is branched two commits behind main.
            git(work, "checkout", "main")
            (work / "unrelated.txt").write_text("intermediate commit\n", encoding="utf-8")
            git(work, "add", "unrelated.txt")
            git(work, "commit", "-m", "intermediate main commit")
            (work / "shared.txt").write_text("main conflicting change\n", encoding="utf-8")
            git(work, "commit", "-am", "main conflicting change")
            main_sha = git(work, "rev-parse", "HEAD")
            git(work, "push", "origin", "main")

            # Clone with --depth=1 using file:// URI so git creates a true shallow clone.
            git(tmp, "clone", "--depth=1", bare_origin.as_uri(), str(shallow))
            self.assertEqual(git(shallow, "rev-parse", "--is-shallow-repository"), "true")

            conflicts = audit.detect_conflicting_files_git(
                repo_root=str(shallow),
                base_sha=main_sha,
                pr_number=42,
                head_sha=pr_head_sha,
            )
            self.assertEqual(conflicts, ("shared.txt",))
            self.assertEqual(git(shallow, "rev-parse", "--is-shallow-repository"), "false")

    def test_detect_conflicting_files_git_logs_unexpected_merge_tree_exit(self) -> None:
        calls: list[list[str]] = []

        def fake_run(cmd: list[str], **kwargs: Any) -> subprocess.CompletedProcess[str]:
            calls.append(cmd)
            if cmd[:3] == ["git", "rev-parse", "--is-shallow-repository"]:
                return subprocess.CompletedProcess(cmd, 0, stdout="false\n", stderr="")
            if cmd[:3] == ["git", "cat-file", "-e"]:
                return subprocess.CompletedProcess(cmd, 0, stdout="", stderr="")
            if cmd[:2] == ["git", "fetch"]:
                return subprocess.CompletedProcess(cmd, 0, stdout="", stderr="")
            if cmd[:2] == ["git", "merge-tree"]:
                return subprocess.CompletedProcess(
                    cmd,
                    128,
                    stdout="",
                    stderr="fatal: refusing to merge unrelated histories\n",
                )
            raise AssertionError(f"Unexpected command: {cmd}")

        stderr_buf = io.StringIO()
        with (
            mock.patch.object(audit.subprocess, "run", side_effect=fake_run),
            contextlib.redirect_stderr(stderr_buf),
        ):
            conflicts = audit.detect_conflicting_files_git(
                repo_root="/tmp/fake-repo",
                base_sha="a" * 40,
                pr_number=42,
                head_sha="b" * 40,
            )

        self.assertEqual(conflicts, ())
        stderr_output = stderr_buf.getvalue()
        self.assertIn("42", stderr_output)
        self.assertIn("128", stderr_output)
        self.assertIn("fatal: refusing to merge unrelated histories", stderr_output)
        # Ensure already-unshallowed repo did not invoke --unshallow.
        self.assertFalse(any("--unshallow" in cmd for cmd in calls))

    def test_detect_conflicting_files_git_handles_unshallow_failure_gracefully(self) -> None:
        with self.subTest("timeout"):
            def fake_run_timeout(cmd: list[str], **kwargs: Any) -> subprocess.CompletedProcess[str]:
                if cmd[:3] == ["git", "rev-parse", "--is-shallow-repository"]:
                    return subprocess.CompletedProcess(cmd, 0, stdout="true\n", stderr="")
                if cmd[:3] == ["git", "fetch", "--unshallow"]:
                    raise subprocess.TimeoutExpired(cmd=cmd, timeout=60)
                raise AssertionError(f"Unexpected command: {cmd}")

            stderr_buf = io.StringIO()
            with (
                mock.patch.object(audit.subprocess, "run", side_effect=fake_run_timeout),
                contextlib.redirect_stderr(stderr_buf),
            ):
                conflicts = audit.detect_conflicting_files_git(
                    repo_root="/tmp/fake-repo",
                    base_sha="a" * 40,
                    pr_number=99,
                    head_sha="b" * 40,
                )

            self.assertEqual(conflicts, ())
            stderr_output = stderr_buf.getvalue()
            self.assertIn("99", stderr_output)
            self.assertIn("timed out", stderr_output)

        with self.subTest("non_zero_exit"):
            def fake_run_error(cmd: list[str], **kwargs: Any) -> subprocess.CompletedProcess[str]:
                if cmd[:3] == ["git", "rev-parse", "--is-shallow-repository"]:
                    return subprocess.CompletedProcess(cmd, 0, stdout="true\n", stderr="")
                if cmd[:3] == ["git", "fetch", "--unshallow"]:
                    return subprocess.CompletedProcess(
                        cmd,
                        128,
                        stdout="",
                        stderr="fatal: unable to access origin: offline\n",
                    )
                raise AssertionError(f"Unexpected command: {cmd}")

            stderr_buf = io.StringIO()
            with (
                mock.patch.object(audit.subprocess, "run", side_effect=fake_run_error),
                contextlib.redirect_stderr(stderr_buf),
            ):
                conflicts = audit.detect_conflicting_files_git(
                    repo_root="/tmp/fake-repo",
                    base_sha="a" * 40,
                    pr_number=100,
                    head_sha="b" * 40,
                )

            self.assertEqual(conflicts, ())
            stderr_output = stderr_buf.getvalue()
            self.assertIn("100", stderr_output)
            self.assertIn("128", stderr_output)
            self.assertIn("fatal: unable to access origin: offline", stderr_output)

    def test_detect_conflicting_files_git_uses_current_base_ref_tip_over_stale_base_sha(
        self,
    ) -> None:
        with tempfile.TemporaryDirectory() as tmpdir:
            tmp = Path(tmpdir)
            bare_origin = tmp / "origin.git"
            work = tmp / "work"
            audit_clone = tmp / "audit_clone"

            def git(cwd: Path, *args: str) -> str:
                proc = subprocess.run(
                    ["git", *args],
                    cwd=cwd,
                    capture_output=True,
                    text=True,
                    check=True,
                )
                return proc.stdout.strip()

            git(tmp, "init", "--bare", "-b", "main", str(bare_origin))
            git(tmp, "init", "-b", "main", str(work))
            git(work, "config", "user.email", "ci@example.com")
            git(work, "config", "user.name", "CI Test")
            git(work, "remote", "add", "origin", str(bare_origin))

            (work / "shared.txt").write_text("base\n", encoding="utf-8")
            git(work, "add", "shared.txt")
            git(work, "commit", "-m", "base")
            stale_base_sha = git(work, "rev-parse", "HEAD")
            git(work, "push", "origin", "main")

            # Clone before main advances so local origin/main is also behind the remote tip.
            git(tmp, "clone", bare_origin.as_uri(), str(audit_clone))

            # Branch PR #1192 off the stale base commit.
            git(work, "checkout", "-b", "pr-1192")
            (work / "shared.txt").write_text("pr 1192 change\n", encoding="utf-8")
            git(work, "commit", "-am", "pr 1192 change")
            pr_head_sha = git(work, "rev-parse", "HEAD")
            git(work, "push", "origin", "HEAD:refs/pull/1192/head")

            # Advance origin/main with a conflicting change to shared.txt.
            git(work, "checkout", "main")
            (work / "shared.txt").write_text("main tip conflicting change\n", encoding="utf-8")
            git(work, "commit", "-am", "main tip conflicting change")
            git(work, "push", "origin", "main")

            # Without base_ref, the stale base_sha yields zero conflicts.
            stale_conflicts = audit.detect_conflicting_files_git(
                repo_root=str(audit_clone),
                base_sha=stale_base_sha,
                pr_number=1192,
                head_sha=pr_head_sha,
            )
            self.assertEqual(stale_conflicts, ())

            # With base_ref="main", current origin/main tip is fetched and resolved.
            tip_conflicts = audit.detect_conflicting_files_git(
                repo_root=str(audit_clone),
                base_sha=stale_base_sha,
                pr_number=1192,
                head_sha=pr_head_sha,
                base_ref="main",
            )
            self.assertEqual(tip_conflicts, ("shared.txt",))

            # End-to-end audit_pull_requests() passes pr.base_ref_name and renders the file.
            client = RecordingClient()
            pr = make_pr(
                number=1192,
                mergeable="CONFLICTING",
                merge_state_status="DIRTY",
                base_ref_name="main",
                base_ref_oid=stale_base_sha,
                head_ref_oid=pr_head_sha,
            )
            audit.audit_pull_requests(
                client=client,
                pull_requests=(pr,),
                required_checks=audit.DEFAULT_REQUIRED_CHECKS,
                merge_method="MERGE",
                repo_root=str(audit_clone),
                sensitive_policy={},
            )
            comment_calls = [c for c in client.calls if c[0] == "create_comment"]
            self.assertEqual(len(comment_calls), 1)
            self.assertIn("`shared.txt`", comment_calls[0][2])

    def test_detect_conflicting_files_git_falls_back_to_base_sha_when_base_ref_unfetchable(
        self,
    ) -> None:
        fallback_base = "a" * 40
        calls: list[list[str]] = []

        def fake_run(cmd: list[str], **kwargs: Any) -> subprocess.CompletedProcess[str]:
            calls.append(cmd)
            if cmd[:3] == ["git", "rev-parse", "--is-shallow-repository"]:
                return subprocess.CompletedProcess(cmd, 0, stdout="false\n", stderr="")
            if cmd[:4] == ["git", "fetch", "--no-tags", "origin"] and len(cmd) == 5:
                if cmd[4].startswith("+refs/heads/"):
                    return subprocess.CompletedProcess(
                        cmd,
                        128,
                        stdout="",
                        stderr="fatal: couldn't find remote ref refs/heads/missing-branch\n",
                    )
                return subprocess.CompletedProcess(cmd, 0, stdout="", stderr="")
            if cmd[:3] == ["git", "cat-file", "-e"]:
                return subprocess.CompletedProcess(cmd, 0, stdout="", stderr="")
            if cmd[:2] == ["git", "merge-tree"]:
                self.assertEqual(cmd[-2], fallback_base)
                self.assertEqual(cmd[-1], "FETCH_HEAD")
                return subprocess.CompletedProcess(
                    cmd,
                    1,
                    stdout="deadbeef\nfallback_conflict.txt\n",
                    stderr="",
                )
            raise AssertionError(f"Unexpected command: {cmd}")

        with mock.patch.object(audit.subprocess, "run", side_effect=fake_run):
            conflicts = audit.detect_conflicting_files_git(
                repo_root="/tmp/fake-repo",
                base_sha=fallback_base,
                pr_number=77,
                head_sha="b" * 40,
                base_ref="missing-branch",
            )

        self.assertEqual(conflicts, ("fallback_conflict.txt",))
        self.assertTrue(
            any(
                cmd == [
                    "git",
                    "fetch",
                    "--no-tags",
                    "origin",
                    "+refs/heads/missing-branch:refs/remotes/origin/missing-branch",
                ]
                for cmd in calls
            )
        )


class WorkflowConfigTest(unittest.TestCase):
    @staticmethod
    def _extract_top_level_block(workflow_text: str, key: str) -> list[str]:
        """Return indented lines belonging to a top-level YAML mapping key."""
        lines = workflow_text.splitlines()
        block_lines: list[str] = []
        in_block = False
        header = f"{key}:"
        for line in lines:
            if not in_block:
                if line.strip() == header and not line.startswith(" "):
                    in_block = True
                continue
            if line and not line.startswith(" ") and not line.lstrip().startswith("#"):
                break
            block_lines.append(line)
        return block_lines

    def test_pr_audit_workflow_uses_15_minute_schedule_and_non_canceling_concurrency(self) -> None:
        workflow_text = PR_AUDIT_WORKFLOW_PATH.read_text(encoding="utf-8")

        # Header comment reflects 15-minute cadence.
        self.assertIn("every 15 minutes", workflow_text)
        self.assertNotIn("requests hourly", workflow_text)

        # Schedule block under `on:` runs every 15 minutes.
        on_block = self._extract_top_level_block(workflow_text, "on")
        self.assertTrue(on_block, "Expected top-level `on:` block in pr-audit.yml")
        schedule_lines: list[str] = []
        in_schedule = False
        for line in on_block:
            stripped = line.strip()
            if not in_schedule:
                if stripped == "schedule:":
                    in_schedule = True
                continue
            if stripped and not line.startswith("    ") and not stripped.startswith("#"):
                break
            schedule_lines.append(stripped)

        self.assertIn("- cron: '*/15 * * * *'", schedule_lines)
        self.assertNotIn("- cron: '0 * * * *'", schedule_lines)

        # Concurrency block defines a group and does not cancel in-progress runs.
        concurrency_lines = [
            line.strip()
            for line in self._extract_top_level_block(workflow_text, "concurrency")
            if line.strip() and not line.lstrip().startswith("#")
        ]
        self.assertTrue(
            any(line.startswith("group:") and len(line.split(":", 1)[1].strip()) > 0 for line in concurrency_lines),
            f"Expected non-empty concurrency group in {concurrency_lines!r}",
        )
        self.assertIn("cancel-in-progress: false", concurrency_lines)
        self.assertNotIn("cancel-in-progress: true", concurrency_lines)

    def test_pr_audit_workflow_event_triggers_guards_and_pr_scoping(self) -> None:
        workflow_text = PR_AUDIT_WORKFLOW_PATH.read_text(encoding="utf-8")
        on_block = self._extract_top_level_block(workflow_text, "on")
        on_text = "\n".join(on_block)

        # Never use pull_request_target.
        self.assertNotIn("pull_request_target", on_text)

        # Required triggers: schedule, workflow_run, pull_request_review, workflow_dispatch.
        self.assertIn("schedule:", on_text)
        self.assertIn("workflow_run:", on_text)
        self.assertIn("pull_request_review:", on_text)
        self.assertIn("workflow_dispatch:", on_text)

        # workflow_run watches all three required check workflows on completion.
        for wf_name in ("- CI", "- Sensitive Path Gate", "- OpenSim Live Tests"):
            self.assertIn(wf_name, on_text)
        self.assertIn("types: [completed]", on_text)
        self.assertIn("types: [submitted]", on_text)

        # Job-level guards for workflow_run and pull_request_review.
        jobs_text = "\n".join(self._extract_top_level_block(workflow_text, "jobs"))
        self.assertIn("github.event.workflow_run.conclusion == 'success'", jobs_text)
        self.assertIn("github.event.workflow_run.event == 'pull_request'", jobs_text)
        self.assertIn("!github.event.pull_request.draft", jobs_text)
        self.assertIn(
            "github.event.pull_request.head.repo.full_name == github.repository",
            jobs_text,
        )

        # Event-triggered runs scope to single PR number when available.
        self.assertIn("github.event.pull_request.number", jobs_text)
        self.assertIn("github.event.workflow_run.pull_requests[0].number", jobs_text)
        self.assertIn('--pr-number "${INPUT_PR_NUMBER}"', jobs_text)

        # Top-level permissions remain read-only while job has write permissions.
        top_perms = "\n".join(self._extract_top_level_block(workflow_text, "permissions"))
        self.assertIn("contents: read", top_perms)
        self.assertNotIn("write", top_perms)
        self.assertIn("contents: write", jobs_text)
        self.assertIn("pull-requests: write", jobs_text)


class DependabotAutoRebaseTest(unittest.TestCase):
    @staticmethod
    def _failing_checks() -> tuple[dict[str, Any], ...]:
        return (
            {
                "__typename": "CheckRun",
                "name": "Sensitive Path Gate",
                "status": "COMPLETED",
                "conclusion": "SUCCESS",
                "startedAt": "2026-12-18T10:00:00Z",
                "completedAt": "2026-12-18T10:01:00Z",
            },
            {
                "__typename": "CheckRun",
                "name": "verify / Verify Gate",
                "status": "COMPLETED",
                "conclusion": "FAILURE",
                "startedAt": "2026-12-18T10:00:00Z",
                "completedAt": "2026-12-18T10:15:00Z",
            },
            {
                "__typename": "CheckRun",
                "name": "OpenSim Live Gate",
                "status": "COMPLETED",
                "conclusion": "SUCCESS",
                "startedAt": "2026-12-18T10:00:00Z",
                "completedAt": "2026-12-18T10:10:00Z",
            },
        )

    @staticmethod
    def _pending_and_failing_checks() -> tuple[dict[str, Any], ...]:
        return (
            {
                "__typename": "CheckRun",
                "name": "Sensitive Path Gate",
                "status": "COMPLETED",
                "conclusion": "SUCCESS",
                "startedAt": "2026-12-18T10:00:00Z",
                "completedAt": "2026-12-18T10:01:00Z",
            },
            {
                "__typename": "CheckRun",
                "name": "verify / Verify Gate",
                "status": "COMPLETED",
                "conclusion": "FAILURE",
                "startedAt": "2026-12-18T10:00:00Z",
                "completedAt": "2026-12-18T10:15:00Z",
            },
            {
                "__typename": "CheckRun",
                "name": "OpenSim Live Gate",
                "status": "IN_PROGRESS",
                "conclusion": None,
                "startedAt": "2026-12-18T10:16:00Z",
                "completedAt": None,
            },
        )

    def test_graphql_queries_and_fetch_populate_author_login_and_comment_created_at(self) -> None:
        self.assertIn("author {\n          login\n        }", audit.OPEN_PRS_GRAPHQL_QUERY)
        self.assertIn("createdAt", audit.OPEN_PRS_GRAPHQL_QUERY)
        self.assertIn("createdAt", audit.PR_COMMENTS_PAGE_QUERY)

        class FakeGraphQLClient(audit.GitHubClient):
            def __init__(self) -> None:
                super().__init__(repo="Kaleaon/Linkpoint-Android", token="test-token")

            def graphql(self, query: str, variables: dict[str, Any]) -> dict[str, Any]:
                if query == audit.OPEN_PRS_GRAPHQL_QUERY:
                    return {
                        "repository": {
                            "pullRequests": {
                                "pageInfo": {"hasNextPage": False, "endCursor": None},
                                "nodes": [
                                    {
                                        "id": "PR_1982",
                                        "number": 1982,
                                        "title": "Bump deps",
                                        "url": "https://github.com/Kaleaon/Linkpoint-Android/pull/1982",
                                        "author": {"login": "dependabot"},
                                        "isDraft": False,
                                        "isCrossRepository": False,
                                        "mergeable": "MERGEABLE",
                                        "mergeStateStatus": "BEHIND",
                                        "reviewDecision": "",
                                        "baseRefName": "main",
                                        "baseRefOid": "1" * 40,
                                        "headRefName": "dependabot/gradle/deps",
                                        "headRefOid": "a" * 40,
                                        "autoMergeRequest": None,
                                        "mergeQueueEntry": None,
                                        "labels": {"nodes": []},
                                        "files": {
                                            "pageInfo": {"hasNextPage": False, "endCursor": None},
                                            "nodes": [{"path": "gradle/libs.versions.toml"}],
                                        },
                                        "reviewThreads": {
                                            "pageInfo": {"hasNextPage": False, "endCursor": None},
                                            "nodes": [],
                                        },
                                        "latestReviews": {
                                            "pageInfo": {"hasNextPage": False, "endCursor": None},
                                            "nodes": [],
                                        },
                                        "comments": {
                                            "pageInfo": {"hasNextPage": False, "endCursor": None},
                                            "nodes": [
                                                {
                                                    "id": "IC_1",
                                                    "databaseId": 555,
                                                    "body": audit.render_dependabot_rebase_comment("b" * 40),
                                                    "createdAt": "2026-12-18T12:00:00Z",
                                                    "author": {"login": "github-actions"},
                                                }
                                            ],
                                        },
                                        "commits": {"nodes": []},
                                    }
                                ],
                            }
                        }
                    }
                raise AssertionError(f"Unexpected query: {query}")

            def fetch_compare_behind_by(self, base_ref: str, head_sha: str) -> int | None:
                return 25

        snapshots = FakeGraphQLClient().fetch_open_pull_requests(base_branch="main")
        self.assertEqual(len(snapshots), 1)
        self.assertEqual(snapshots[0].author_login, "dependabot")
        self.assertEqual(len(snapshots[0].comments), 1)
        self.assertEqual(snapshots[0].comments[0].created_at, "2026-12-18T12:00:00Z")

    def test_stale_failing_dependabot_pr_triggers_rebase_comment_for_both_login_forms(self) -> None:
        for login in ("dependabot", "dependabot[bot]"):
            with self.subTest(login=login):
                pr = make_pr(
                    number=1982,
                    author_login=login,
                    behind_by=25,
                    head_ref_oid="deadbeef" * 5,
                    check_contexts=self._failing_checks(),
                    labels=(audit.LABEL_STALE_BRANCH,),
                    comments=(
                        audit.ExistingComment(
                            database_id=10,
                            author_login="github-actions",
                            body=audit.render_triage_comment(
                                audit.classify_pr(
                                    make_pr(
                                        number=1982,
                                        author_login=login,
                                        behind_by=25,
                                        head_ref_oid="deadbeef" * 5,
                                        check_contexts=self._failing_checks(),
                                    ),
                                    required_checks=audit.DEFAULT_REQUIRED_CHECKS,
                                    sensitive_policy={},
                                ),
                                make_pr(number=1982, behind_by=25),
                            ),
                        ),
                    ),
                )
                client = RecordingClient()
                results = audit.audit_pull_requests(
                    client=client,
                    pull_requests=(pr,),
                    required_checks=audit.DEFAULT_REQUIRED_CHECKS,
                    merge_method="MERGE",
                    sensitive_policy={},
                    now=datetime(2026, 12, 19, 12, 0, tzinfo=timezone.utc),
                )
                self.assertTrue(results[0]["dependabot_rebase"])
                rebase_calls = [
                    call
                    for call in client.calls
                    if call[0] == "create_comment" and "@dependabot rebase" in call[2]
                ]
                self.assertEqual(len(rebase_calls), 1)
                self.assertEqual(rebase_calls[0][1], 1982)
                self.assertIn(audit.format_dependabot_rebase_marker("deadbeef" * 5), rebase_calls[0][2])
                self.assertNotIn(audit.COMMENT_MARKER, rebase_calls[0][2])

    def test_non_dependabot_and_ineligible_dependabot_prs_do_not_trigger_rebase(self) -> None:
        cases = (
            ("human author", {"author_login": "octocat", "behind_by": 30, "check_contexts": self._failing_checks()}),
            ("empty author", {"author_login": "", "behind_by": 30, "check_contexts": self._failing_checks()}),
            ("not stale", {"author_login": "dependabot", "behind_by": 5, "check_contexts": self._failing_checks()}),
            ("no failing checks", {"author_login": "dependabot", "behind_by": 30, "check_contexts": make_passing_checks()}),
            (
                "merge conflict without failing checks",
                {
                    "author_login": "dependabot",
                    "behind_by": 30,
                    "mergeable": "CONFLICTING",
                    "merge_state_status": "DIRTY",
                    "check_contexts": make_passing_checks(),
                },
            ),
            (
                "pending checks present",
                {"author_login": "dependabot", "behind_by": 30, "check_contexts": self._pending_and_failing_checks()},
            ),
            (
                "already in merge queue",
                {"author_login": "dependabot", "behind_by": 30, "in_merge_queue": True, "check_contexts": self._failing_checks()},
            ),
            (
                "truncated check contexts",
                {"author_login": "dependabot", "behind_by": 30, "check_contexts_complete": False, "check_contexts": self._failing_checks()},
            ),
        )
        for label, overrides in cases:
            with self.subTest(case=label):
                pr = make_pr(number=2001, **overrides)
                decision = audit.classify_pr(
                    pr,
                    required_checks=audit.DEFAULT_REQUIRED_CHECKS,
                    sensitive_policy={},
                )
                plan = audit.plan_actions(
                    pr,
                    decision,
                    now=datetime(2026, 12, 19, 12, 0, tzinfo=timezone.utc),
                )
                self.assertFalse(plan.request_dependabot_rebase)
                self.assertIsNone(plan.dependabot_rebase_comment_body)

    def test_duplicate_sha_suppression_ignores_non_bot_markers(self) -> None:
        head_sha = "c" * 40
        now = datetime(2026, 12, 19, 12, 0, tzinfo=timezone.utc)

        # Bot comment with matching head SHA suppresses duplicate rebase comment.
        pr_with_bot_marker = make_pr(
            number=1904,
            author_login="dependabot",
            behind_by=25,
            head_ref_oid=head_sha,
            check_contexts=self._failing_checks(),
            comments=(
                audit.ExistingComment(
                    database_id=101,
                    author_login="github-actions[bot]",
                    created_at="2026-12-18T00:00:00Z",
                    body=audit.render_dependabot_rebase_comment(head_sha),
                ),
            ),
        )
        decision = audit.classify_pr(
            pr_with_bot_marker,
            required_checks=audit.DEFAULT_REQUIRED_CHECKS,
            sensitive_policy={},
        )
        plan = audit.plan_actions(pr_with_bot_marker, decision, now=now)
        self.assertFalse(plan.request_dependabot_rebase)

        # External user comment containing the marker does NOT suppress rebase.
        pr_with_user_marker = make_pr(
            number=1904,
            author_login="dependabot",
            behind_by=25,
            head_ref_oid=head_sha,
            check_contexts=self._failing_checks(),
            comments=(
                audit.ExistingComment(
                    database_id=102,
                    author_login="external-user",
                    created_at="2026-12-19T11:55:00Z",
                    body=audit.render_dependabot_rebase_comment(head_sha),
                ),
            ),
        )
        plan2 = audit.plan_actions(pr_with_user_marker, decision, now=now)
        self.assertTrue(plan2.request_dependabot_rebase)

    def test_cooldown_throttling_and_expiration(self) -> None:
        now = datetime(2026, 12, 19, 12, 0, tzinfo=timezone.utc)
        old_sha = "1" * 40
        new_sha = "2" * 40

        # 3 hours ago (< 6h default cooldown) -> suppressed even for a new head SHA.
        pr_recent = make_pr(
            number=1905,
            author_login="dependabot",
            behind_by=25,
            head_ref_oid=new_sha,
            check_contexts=self._failing_checks(),
            comments=(
                audit.ExistingComment(
                    database_id=201,
                    author_login="github-actions",
                    created_at="2026-12-19T09:00:00Z",
                    body=audit.render_dependabot_rebase_comment(old_sha),
                ),
            ),
        )
        decision = audit.classify_pr(
            pr_recent,
            required_checks=audit.DEFAULT_REQUIRED_CHECKS,
            sensitive_policy={},
        )
        plan_throttled = audit.plan_actions(pr_recent, decision, now=now, rebase_cooldown_hours=6.0)
        self.assertFalse(plan_throttled.request_dependabot_rebase)

        # 6 hours and 1 minute ago (>= 6h cooldown) -> allowed for a new head SHA.
        pr_expired = make_pr(
            number=1905,
            author_login="dependabot",
            behind_by=25,
            head_ref_oid=new_sha,
            check_contexts=self._failing_checks(),
            comments=(
                audit.ExistingComment(
                    database_id=202,
                    author_login="github-actions",
                    created_at="2026-12-19T05:59:00Z",
                    body=audit.render_dependabot_rebase_comment(old_sha),
                ),
            ),
        )
        plan_allowed = audit.plan_actions(pr_expired, decision, now=now, rebase_cooldown_hours=6.0)
        self.assertTrue(plan_allowed.request_dependabot_rebase)

    def test_per_run_cap_and_cli_flags(self) -> None:
        args = audit.parse_args(["--max-dependabot-rebases", "3", "--dependabot-rebase-cooldown-hours", "12"])
        self.assertEqual(args.max_dependabot_rebases, 3)
        self.assertEqual(args.dependabot_rebase_cooldown_hours, 12.0)

        default_args = audit.parse_args([])
        self.assertEqual(default_args.max_dependabot_rebases, audit.DEFAULT_MAX_DEPENDABOT_REBASES_PER_RUN)
        self.assertEqual(default_args.dependabot_rebase_cooldown_hours, audit.DEFAULT_DEPENDABOT_REBASE_COOLDOWN_HOURS)

        prs = tuple(
            make_pr(
                number=1900 + i,
                author_login="dependabot",
                behind_by=25,
                head_ref_oid=f"{i}" * 40,
                check_contexts=self._failing_checks(),
            )
            for i in range(1, 4)
        )
        client = RecordingClient()
        results = audit.audit_pull_requests(
            client=client,
            pull_requests=prs,
            required_checks=audit.DEFAULT_REQUIRED_CHECKS,
            merge_method="MERGE",
            sensitive_policy={},
            max_dependabot_rebases=2,
            now=datetime(2026, 12, 19, 12, 0, tzinfo=timezone.utc),
        )
        self.assertEqual([r["dependabot_rebase"] for r in results], [True, True, False])
        rebase_calls = [
            call for call in client.calls if call[0] == "create_comment" and "@dependabot rebase" in call[2]
        ]
        self.assertEqual([call[1] for call in rebase_calls], [1901, 1902])

    def test_dry_run_logs_rebase_without_posting_and_respects_cap(self) -> None:
        prs = tuple(
            make_pr(
                number=1910 + i,
                author_login="dependabot",
                behind_by=30,
                head_ref_oid=f"{i}" * 40,
                check_contexts=self._failing_checks(),
            )
            for i in range(1, 4)
        )
        client = RecordingClient()
        results = audit.audit_pull_requests(
            client=client,
            pull_requests=prs,
            required_checks=audit.DEFAULT_REQUIRED_CHECKS,
            merge_method="MERGE",
            dry_run=True,
            sensitive_policy={},
            max_dependabot_rebases=2,
            now=datetime(2026, 12, 19, 12, 0, tzinfo=timezone.utc),
        )
        self.assertEqual(client.calls, [])
        self.assertEqual([r["dependabot_rebase"] for r in results], [True, True, False])
        self.assertTrue(any("[dry-run] post @dependabot rebase comment" in a for a in results[0]["actions"]))
        self.assertTrue(any("[dry-run] post @dependabot rebase comment" in a for a in results[1]["actions"]))
        self.assertFalse(any("@dependabot rebase" in a for a in results[2]["actions"]))

    def test_create_comment_http_403_and_422_warns_and_continues_remaining_prs(self) -> None:
        for code in (403, 422):
            with self.subTest(http_code=code):
                class FlakyRebaseClient(RecordingClient):
                    def create_comment(self, pr_number: int, body: str) -> None:
                        if pr_number == 1920 and "@dependabot rebase" in body:
                            raise RuntimeError(
                                f"GitHub API POST /issues/1920/comments failed ({code}): cannot comment"
                            )
                        super().create_comment(pr_number, body)

                pr1 = make_pr(
                    number=1920,
                    author_login="dependabot",
                    behind_by=25,
                    head_ref_oid="a" * 40,
                    check_contexts=self._failing_checks(),
                )
                pr2 = make_pr(
                    number=1921,
                    author_login="dependabot",
                    behind_by=25,
                    head_ref_oid="b" * 40,
                    check_contexts=self._failing_checks(),
                )
                client = FlakyRebaseClient()
                stderr_buf = io.StringIO()
                with redirect_stderr(stderr_buf):
                    results = audit.audit_pull_requests(
                        client=client,
                        pull_requests=(pr1, pr2),
                        required_checks=audit.DEFAULT_REQUIRED_CHECKS,
                        merge_method="MERGE",
                        sensitive_policy={},
                        max_dependabot_rebases=1,
                        now=datetime(2026, 12, 19, 12, 0, tzinfo=timezone.utc),
                    )
                self.assertIsNone(results[0]["error"])
                self.assertFalse(results[0]["dependabot_rebase"])
                self.assertIn(f"HTTP {code}", stderr_buf.getvalue())
                self.assertTrue(
                    any(f"warning: failed to post Dependabot rebase comment (HTTP {code})" in a for a in results[0]["actions"])
                )
                # Failed PR does not abort or consume cap, so PR #1921 still gets rebased.
                self.assertTrue(results[1]["dependabot_rebase"])
                rebase_calls = [
                    c for c in client.calls if c[0] == "create_comment" and "@dependabot rebase" in c[2]
                ]
                self.assertEqual([c[1] for c in rebase_calls], [1921])


if __name__ == "__main__":
    unittest.main()
