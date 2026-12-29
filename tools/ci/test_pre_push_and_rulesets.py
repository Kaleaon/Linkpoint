#!/usr/bin/env python3
"""Unit tests for .githooks/pre-push and tools/ci/apply_main_ruleset.sh."""

from __future__ import annotations

import json
import os
import stat
import subprocess
import tempfile
import unittest
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[2]
PRE_PUSH_HOOK = REPO_ROOT / ".githooks" / "pre-push"
APPLY_RULESET_SCRIPT = REPO_ROOT / "tools" / "ci" / "apply_main_ruleset.sh"
MAIN_RULESET_FILE = REPO_ROOT / ".github" / "rulesets" / "main-protection.json"
SHARED_RULESET_FILE = REPO_ROOT / ".github" / "rulesets" / "shared-branches-protection.json"
SYNC_RULESET_FILE = REPO_ROOT / ".github" / "rulesets" / "sync-branches-protection.json"
ZERO_SHA = "0" * 40


class PrePushHookTest(unittest.TestCase):
    def _git(self, cwd: Path, *args: str) -> str:
        result = subprocess.run(
            ["git", *args],
            cwd=cwd,
            capture_output=True,
            text=True,
            check=True,
        )
        return result.stdout.strip()

    def _create_repo_with_commits(self) -> tuple[Path, str, str, str]:
        """Creates a repo with base -> child and base -> diverged commits."""
        repo = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self._git(repo, "init", "-b", "main")
        self._git(repo, "config", "user.email", "test@example.com")
        self._git(repo, "config", "user.name", "Test User")

        (repo / "file.txt").write_text("base\n", encoding="utf-8")
        self._git(repo, "add", "file.txt")
        self._git(repo, "commit", "-m", "base")
        base_sha = self._git(repo, "rev-parse", "HEAD")

        (repo / "file.txt").write_text("child\n", encoding="utf-8")
        self._git(repo, "add", "file.txt")
        self._git(repo, "commit", "-m", "child")
        child_sha = self._git(repo, "rev-parse", "HEAD")

        self._git(repo, "checkout", "-b", "diverged", base_sha)
        (repo / "file.txt").write_text("diverged\n", encoding="utf-8")
        self._git(repo, "add", "file.txt")
        self._git(repo, "commit", "-m", "diverged")
        diverged_sha = self._git(repo, "rev-parse", "HEAD")

        return repo, base_sha, child_sha, diverged_sha

    def _run_hook(self, repo: Path, stdin_payload: str) -> subprocess.CompletedProcess[str]:
        return subprocess.run(
            [str(PRE_PUSH_HOOK), "origin", "https://example.com/repo.git"],
            cwd=repo,
            input=stdin_payload,
            capture_output=True,
            text=True,
            check=False,
        )

    def test_blocks_direct_push_to_main(self) -> None:
        repo, base_sha, child_sha, _ = self._create_repo_with_commits()
        result = self._run_hook(
            repo,
            f"refs/heads/main {child_sha} refs/heads/main {base_sha}\n",
        )
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("direct pushes to 'refs/heads/main'", result.stderr)

    def test_allows_fast_forward_push_to_shared_branches(self) -> None:
        repo, base_sha, child_sha, _ = self._create_repo_with_commits()
        for ref in (
            "refs/heads/stitch/my-task",
            "refs/heads/fix/bug-123",
            "refs/heads/feature/new-ui",
            "refs/heads/release/1.2",
            "refs/heads/dependabot/gradle/deps",
        ):
            with self.subTest(ref=ref):
                result = self._run_hook(repo, f"{ref} {child_sha} {ref} {base_sha}\n")
                self.assertEqual(result.returncode, 0, msg=result.stderr)

    def test_blocks_non_fast_forward_push_to_shared_branches_with_remediation(self) -> None:
        repo, _, child_sha, diverged_sha = self._create_repo_with_commits()
        for ref in (
            "refs/heads/stitch/my-task",
            "refs/heads/fix/bug-123",
            "refs/heads/feature/new-ui",
            "refs/heads/release/1.2",
            "refs/heads/dependabot/gradle/deps",
        ):
            with self.subTest(ref=ref):
                result = self._run_hook(repo, f"{ref} {diverged_sha} {ref} {child_sha}\n")
                self.assertNotEqual(result.returncode, 0)
                self.assertIn("non-fast-forward push to shared branch", result.stderr)
                self.assertIn("git fetch origin && git merge origin/", result.stderr)

    def test_allows_new_shared_branch_creation(self) -> None:
        repo, _, child_sha, _ = self._create_repo_with_commits()
        result = self._run_hook(
            repo,
            f"refs/heads/stitch/new-branch {child_sha} refs/heads/stitch/new-branch {ZERO_SHA}\n",
        )
        self.assertEqual(result.returncode, 0, msg=result.stderr)

    def test_allows_shared_branch_deletion(self) -> None:
        repo, _, child_sha, _ = self._create_repo_with_commits()
        result = self._run_hook(
            repo,
            f"(delete) {ZERO_SHA} refs/heads/stitch/old-branch {child_sha}\n",
        )
        self.assertEqual(result.returncode, 0, msg=result.stderr)

    def test_allows_non_fast_forward_on_unlisted_personal_branch(self) -> None:
        repo, _, child_sha, diverged_sha = self._create_repo_with_commits()
        result = self._run_hook(
            repo,
            f"refs/heads/wip/scratch {diverged_sha} refs/heads/wip/scratch {child_sha}\n",
        )
        self.assertEqual(result.returncode, 0, msg=result.stderr)


class ApplyMainRulesetTest(unittest.TestCase):
    def _create_fake_gh(self, state_file: Path) -> Path:
        bin_dir = Path(self.enterContext(tempfile.TemporaryDirectory()))
        gh_path = bin_dir / "gh"
        gh_path.write_text(
            f"""#!/usr/bin/env python3
import json
import sys
from pathlib import Path

state_path = Path({str(state_file)!r})
state = json.loads(state_path.read_text(encoding="utf-8"))

args = sys.argv[1:]
assert args[0] == "api"
method = "GET"
input_file = None
endpoint = None
fields = {{}}
i = 1
while i < len(args):
    arg = args[i]
    if arg == "--method":
        method = args[i + 1]
        i += 2
    elif arg == "--input":
        input_file = args[i + 1]
        i += 2
    elif arg in ("-F", "-f"):
        k, v = args[i + 1].split("=", 1)
        fields[k] = True if v == "true" else (False if v == "false" else v)
        i += 2
    elif arg == "-H":
        i += 2
    else:
        endpoint = arg
        i += 1

rulesets = state["rulesets"]
if method == "GET" and endpoint.endswith("/rulesets"):
    print(json.dumps(rulesets))
elif method == "GET" and "/rulesets/" in endpoint:
    rid = int(endpoint.rsplit("/", 1)[1])
    match = next(r for r in rulesets if r["id"] == rid)
    print(json.dumps(match))
elif method == "POST" and endpoint.endswith("/rulesets"):
    payload = json.loads(Path(input_file).read_text(encoding="utf-8"))
    next_id = max((r["id"] for r in rulesets), default=100) + 1
    payload["id"] = next_id
    rulesets.append(payload)
    state["calls"].append(["POST", endpoint, payload["name"]])
    state_path.write_text(json.dumps(state), encoding="utf-8")
    print(json.dumps(payload))
elif method == "PUT" and "/rulesets/" in endpoint:
    rid = int(endpoint.rsplit("/", 1)[1])
    payload = json.loads(Path(input_file).read_text(encoding="utf-8"))
    payload["id"] = rid
    for idx, existing in enumerate(rulesets):
        if existing["id"] == rid:
            rulesets[idx] = payload
            break
    state["calls"].append(["PUT", endpoint, payload["name"]])
    state_path.write_text(json.dumps(state), encoding="utf-8")
    print(json.dumps(payload))
elif method == "GET" and endpoint.endswith("/environments/production-release"):
    env_data = state.get(
        "environment",
        {{
            "id": 1,
            "name": "production-release",
            "protection_rules": [],
            "deployment_branch_policy": {{
                "protected_branches": False,
                "custom_branch_policies": True,
            }},
        }},
    )
    print(json.dumps(env_data))
elif method == "PUT" and endpoint.endswith("/environments/production-release"):
    put_payload = json.loads(Path(input_file).read_text(encoding="utf-8"))
    env_data = {{
        "id": 1,
        "name": "production-release",
        "protection_rules": [],
        "deployment_branch_policy": put_payload.get("deployment_branch_policy"),
    }}
    state["environment"] = env_data
    state_path.write_text(json.dumps(state), encoding="utf-8")
    print(json.dumps(env_data))
elif method == "GET" and endpoint.endswith("/environments/production-release/deployment-branch-policies"):
    policies = state.get(
        "branch_policies",
        {{"total_count": 1, "branch_policies": [{{"id": 1, "name": "main", "type": "branch"}}]}},
    )
    print(json.dumps(policies))
elif method == "POST" and endpoint.endswith("/environments/production-release/deployment-branch-policies"):
    policies = state.get("branch_policies", {{"total_count": 0, "branch_policies": []}})
    entries = list(policies.get("branch_policies", []))
    next_id = max((int(p["id"]) for p in entries), default=10) + 1
    new_entry = {{"id": next_id, "name": fields.get("name"), "type": fields.get("type", "branch")}}
    entries.append(new_entry)
    state["branch_policies"] = {{"total_count": len(entries), "branch_policies": entries}}
    state_path.write_text(json.dumps(state), encoding="utf-8")
    print(json.dumps(new_entry))
elif method == "DELETE" and "/environments/production-release/deployment-branch-policies/" in endpoint:
    pid = int(endpoint.rsplit("/", 1)[1])
    policies = state.get("branch_policies", {{"total_count": 0, "branch_policies": []}})
    entries = [p for p in policies.get("branch_policies", []) if int(p["id"]) != pid]
    state["branch_policies"] = {{"total_count": len(entries), "branch_policies": entries}}
    state_path.write_text(json.dumps(state), encoding="utf-8")
elif method == "GET" and endpoint.startswith("/repos/") and endpoint.count("/") == 3:
    repo_settings = state.setdefault("repo", {{"delete_branch_on_merge": True}})
    print(json.dumps(repo_settings))
elif method == "PATCH" and endpoint.startswith("/repos/") and endpoint.count("/") == 3:
    repo_settings = state.setdefault("repo", {{"delete_branch_on_merge": False}})
    repo_settings.update(fields)
    state_path.write_text(json.dumps(state), encoding="utf-8")
    print(json.dumps(repo_settings))
elif method == "GET" and endpoint.endswith("/environments/production-release"):
    env_state = state.setdefault(
        "environment",
        {{
            "id": 30560334549,
            "name": "production-release",
            "protection_rules": [],
            "deployment_branch_policy": {{
                "protected_branches": False,
                "custom_branch_policies": True,
            }},
        }},
    )
    print(json.dumps(env_state))
elif method == "PUT" and endpoint.endswith("/environments/production-release"):
    payload = json.loads(Path(input_file).read_text(encoding="utf-8"))
    env_state = {{
        "id": 30560334549,
        "name": "production-release",
        "protection_rules": [],
        "deployment_branch_policy": payload.get("deployment_branch_policy"),
    }}
    state["environment"] = env_state
    state_path.write_text(json.dumps(state), encoding="utf-8")
    print(json.dumps(env_state))
elif method == "GET" and endpoint.endswith("/environments/production-release/deployment-branch-policies"):
    policies = state.setdefault(
        "branch_policies",
        {{"total_count": 1, "branch_policies": [{{"id": 1, "name": "main", "type": "branch"}}]}},
    )
    print(json.dumps(policies))
elif method == "POST" and endpoint.endswith("/environments/production-release/deployment-branch-policies"):
    policies = state.setdefault("branch_policies", {{"total_count": 0, "branch_policies": []}})
    entries = list(policies.get("branch_policies", []))
    next_id = max((int(p["id"]) for p in entries), default=10) + 1
    new_entry = {{"id": next_id, "name": fields.get("name"), "type": fields.get("type", "branch")}}
    entries.append(new_entry)
    state["branch_policies"] = {{"total_count": len(entries), "branch_policies": entries}}
    state_path.write_text(json.dumps(state), encoding="utf-8")
    print(json.dumps(new_entry))
elif method == "DELETE" and "/environments/production-release/deployment-branch-policies/" in endpoint:
    pid = int(endpoint.rsplit("/", 1)[1])
    policies = state.setdefault("branch_policies", {{"total_count": 0, "branch_policies": []}})
    entries = [p for p in policies.get("branch_policies", []) if int(p["id"]) != pid]
    state["branch_policies"] = {{"total_count": len(entries), "branch_policies": entries}}
    state_path.write_text(json.dumps(state), encoding="utf-8")
else:
    sys.stderr.write(f"unexpected gh call: {{method}} {{endpoint}}\\n")
    sys.exit(1)
""",
            encoding="utf-8",
        )
        gh_path.chmod(gh_path.stat().st_mode | stat.S_IXUSR | stat.S_IXGRP | stat.S_IXOTH)
        return bin_dir

    def _run_apply_script(
        self,
        *extra_args: str,
        fake_gh_dir: Path | None = None,
    ) -> subprocess.CompletedProcess[str]:
        env = os.environ.copy()
        if fake_gh_dir is not None:
            env["PATH"] = f"{fake_gh_dir}:{env.get('PATH', '')}"
        return subprocess.run(
            [str(APPLY_RULESET_SCRIPT), *extra_args],
            cwd=REPO_ROOT,
            env=env,
            capture_output=True,
            text=True,
            check=False,
        )

    def test_dry_run_passes_and_prints_both_rulesets(self) -> None:
        result = self._run_apply_script("--dry-run")
        self.assertEqual(result.returncode, 0, msg=f"{result.stdout}\n{result.stderr}")
        self.assertIn("ruleset 'Protect main'", result.stdout)
        self.assertIn("ruleset 'Protect shared branches'", result.stdout)
        self.assertIn("ruleset 'Protect sync branches'", result.stdout)

    def test_apply_creates_and_verifies_both_rulesets(self) -> None:
        tmpdir = Path(self.enterContext(tempfile.TemporaryDirectory()))
        state_file = tmpdir / "state.json"
        state_file.write_text(json.dumps({"rulesets": [], "calls": []}), encoding="utf-8")
        fake_gh_dir = self._create_fake_gh(state_file)

        result = self._run_apply_script(fake_gh_dir=fake_gh_dir)
        self.assertEqual(result.returncode, 0, msg=f"{result.stdout}\n{result.stderr}")
        self.assertIn("Verified active ruleset #101 (Protect main)", result.stdout)
        self.assertIn("Verified active ruleset #102 (Protect shared branches)", result.stdout)
        self.assertIn("Verified active ruleset #103 (Protect sync branches)", result.stdout)

        state = json.loads(state_file.read_text(encoding="utf-8"))
        self.assertEqual(len(state["calls"]), 3)
        self.assertEqual(state["calls"][0][0], "POST")
        self.assertEqual(state["calls"][1][0], "POST")
        self.assertEqual(state["calls"][2][0], "POST")

        # Re-running apply updates existing rulesets via PUT.
        result_update = self._run_apply_script(fake_gh_dir=fake_gh_dir)
        self.assertEqual(result_update.returncode, 0, msg=f"{result_update.stdout}\n{result_update.stderr}")
        state = json.loads(state_file.read_text(encoding="utf-8"))
        self.assertEqual(state["calls"][3][0], "PUT")
        self.assertEqual(state["calls"][4][0], "PUT")
        self.assertEqual(state["calls"][5][0], "PUT")

    def test_verify_detects_drifted_pull_request_parameters(self) -> None:
        tmpdir = Path(self.enterContext(tempfile.TemporaryDirectory()))
        main_ruleset = json.loads(MAIN_RULESET_FILE.read_text(encoding="utf-8"))
        main_ruleset["id"] = 1
        for rule in main_ruleset["rules"]:
            if rule["type"] == "pull_request":
                rule["parameters"]["required_review_thread_resolution"] = False

        shared_ruleset = json.loads(SHARED_RULESET_FILE.read_text(encoding="utf-8"))
        shared_ruleset["id"] = 2

        sync_ruleset = json.loads(SYNC_RULESET_FILE.read_text(encoding="utf-8"))
        sync_ruleset["id"] = 3

        state_file = tmpdir / "state.json"
        state_file.write_text(
            json.dumps({"rulesets": [main_ruleset, shared_ruleset, sync_ruleset], "calls": []}),
            encoding="utf-8",
        )
        fake_gh_dir = self._create_fake_gh(state_file)

        result = self._run_apply_script("--verify", fake_gh_dir=fake_gh_dir)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("pull_request.required_review_thread_resolution=false (expected true)", result.stderr)

    def test_verify_detects_forbidden_deletion_rule_on_shared_branches(self) -> None:
        tmpdir = Path(self.enterContext(tempfile.TemporaryDirectory()))
        main_ruleset = json.loads(MAIN_RULESET_FILE.read_text(encoding="utf-8"))
        main_ruleset["id"] = 1

        shared_ruleset = json.loads(SHARED_RULESET_FILE.read_text(encoding="utf-8"))
        shared_ruleset["id"] = 2
        shared_ruleset["rules"].append({"type": "deletion"})

        sync_ruleset = json.loads(SYNC_RULESET_FILE.read_text(encoding="utf-8"))
        sync_ruleset["id"] = 3

        state_file = tmpdir / "state.json"
        state_file.write_text(
            json.dumps({"rulesets": [main_ruleset, shared_ruleset, sync_ruleset], "calls": []}),
            encoding="utf-8",
        )
        fake_gh_dir = self._create_fake_gh(state_file)

        result = self._run_apply_script("--verify", fake_gh_dir=fake_gh_dir)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("unexpected rule type deletion (must be excluded)", result.stderr)

    def test_verify_detects_forbidden_rules_on_sync_branches(self) -> None:
        for forbidden_rule in ("pull_request", "non_fast_forward"):
            with self.subTest(forbidden_rule=forbidden_rule):
                tmpdir = Path(self.enterContext(tempfile.TemporaryDirectory()))
                main_ruleset = json.loads(MAIN_RULESET_FILE.read_text(encoding="utf-8"))
                main_ruleset["id"] = 1

                shared_ruleset = json.loads(SHARED_RULESET_FILE.read_text(encoding="utf-8"))
                shared_ruleset["id"] = 2

                sync_ruleset = json.loads(SYNC_RULESET_FILE.read_text(encoding="utf-8"))
                sync_ruleset["id"] = 3
                sync_ruleset["rules"].append({"type": forbidden_rule})

                state_file = tmpdir / "state.json"
                state_file.write_text(
                    json.dumps({"rulesets": [main_ruleset, shared_ruleset, sync_ruleset], "calls": []}),
                    encoding="utf-8",
                )
                fake_gh_dir = self._create_fake_gh(state_file)

                result = self._run_apply_script("--verify", fake_gh_dir=fake_gh_dir)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn(f"unexpected rule type {forbidden_rule} (must be excluded)", result.stderr)

    def test_verify_alerts_when_zero_active_rulesets_exist(self) -> None:
        tmpdir = Path(self.enterContext(tempfile.TemporaryDirectory()))
        state_file = tmpdir / "state.json"
        state_file.write_text(json.dumps({"rulesets": [], "calls": []}), encoding="utf-8")
        fake_gh_dir = self._create_fake_gh(state_file)

        result = self._run_apply_script("--verify", fake_gh_dir=fake_gh_dir)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("refs/heads/main has zero active branch rulesets", result.stderr)
        self.assertIn("ruleset 'Protect main' not found", result.stderr)
        self.assertIn("ruleset 'Protect shared branches' not found", result.stderr)
        self.assertIn("ruleset 'Protect sync branches' not found", result.stderr)

    def test_verify_detects_missing_merge_queue_rule(self) -> None:
        tmpdir = Path(self.enterContext(tempfile.TemporaryDirectory()))
        main_ruleset = json.loads(MAIN_RULESET_FILE.read_text(encoding="utf-8"))
        main_ruleset["id"] = 1
        main_ruleset["rules"] = [r for r in main_ruleset["rules"] if r.get("type") != "merge_queue"]

        shared_ruleset = json.loads(SHARED_RULESET_FILE.read_text(encoding="utf-8"))
        shared_ruleset["id"] = 2

        sync_ruleset = json.loads(SYNC_RULESET_FILE.read_text(encoding="utf-8"))
        sync_ruleset["id"] = 3

        state_file = tmpdir / "state.json"
        state_file.write_text(
            json.dumps({"rulesets": [main_ruleset, shared_ruleset, sync_ruleset], "calls": []}),
            encoding="utf-8",
        )
        fake_gh_dir = self._create_fake_gh(state_file)

        result = self._run_apply_script("--verify", fake_gh_dir=fake_gh_dir)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("missing rule type merge_queue", result.stderr)

    def test_verify_detects_drifted_merge_queue_parameters(self) -> None:
        tmpdir = Path(self.enterContext(tempfile.TemporaryDirectory()))
        main_ruleset = json.loads(MAIN_RULESET_FILE.read_text(encoding="utf-8"))
        main_ruleset["id"] = 1
        for rule in main_ruleset["rules"]:
            if rule["type"] == "merge_queue":
                rule["parameters"]["grouping_strategy"] = "HEADGREEN"
                rule["parameters"]["max_entries_to_merge"] = 10

        shared_ruleset = json.loads(SHARED_RULESET_FILE.read_text(encoding="utf-8"))
        shared_ruleset["id"] = 2

        sync_ruleset = json.loads(SYNC_RULESET_FILE.read_text(encoding="utf-8"))
        sync_ruleset["id"] = 3

        state_file = tmpdir / "state.json"
        state_file.write_text(
            json.dumps({"rulesets": [main_ruleset, shared_ruleset, sync_ruleset], "calls": []}),
            encoding="utf-8",
        )
        fake_gh_dir = self._create_fake_gh(state_file)

        result = self._run_apply_script("--verify", fake_gh_dir=fake_gh_dir)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('merge_queue.grouping_strategy mismatch: live="HEADGREEN", expected="ALLGREEN"', result.stderr)
        self.assertIn("merge_queue.max_entries_to_merge mismatch: live=10, expected=5", result.stderr)


if __name__ == "__main__":
    unittest.main()
