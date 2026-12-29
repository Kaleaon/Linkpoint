#!/usr/bin/env python3
"""Unit tests for tools/ci/apply_main_ruleset.sh."""

from __future__ import annotations

import copy
import json
import os
import shutil
import stat
import subprocess
import tempfile
import unittest
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[2]
APPLY_SCRIPT = REPO_ROOT / "tools/ci/apply_main_ruleset.sh"
RULESET_FILE = REPO_ROOT / ".github/rulesets/main-protection.json"
SHARED_RULESET_FILE = REPO_ROOT / ".github/rulesets/shared-branches-protection.json"
SYNC_RULESET_FILE = REPO_ROOT / ".github/rulesets/sync-branches-protection.json"


def _build_matching_effective_rules() -> list[dict]:
    ruleset = json.loads(RULESET_FILE.read_text(encoding="utf-8"))
    effective = []
    for rule in ruleset["rules"]:
        entry = copy.deepcopy(rule)
        entry["ruleset_source_type"] = "Repository"
        entry["ruleset_source"] = "Kaleaon/Linkpoint-Android"
        entry["ruleset_id"] = 42
        effective.append(entry)
    return effective


def _build_matching_sync_effective_rules() -> list[dict]:
    ruleset = json.loads(SYNC_RULESET_FILE.read_text(encoding="utf-8"))
    effective = []
    for rule in ruleset["rules"]:
        entry = copy.deepcopy(rule)
        entry["ruleset_source_type"] = "Repository"
        entry["ruleset_source"] = "Kaleaon/Linkpoint-Android"
        entry["ruleset_id"] = 44
        effective.append(entry)
    return effective


class ApplyMainRulesetTest(unittest.TestCase):
    def _make_fake_gh(self, state_dir: Path) -> Path:
        bin_dir = state_dir / "bin"
        bin_dir.mkdir(parents=True, exist_ok=True)
        gh_path = bin_dir / "gh"
        gh_path.write_text(
            f"""#!/usr/bin/env python3
import json, sys
from pathlib import Path

state = Path({str(state_dir)!r})
args = sys.argv[1:]
method = "GET"
endpoint = ""
input_file = None
fields = {{}}

i = 0
while i < len(args):
    arg = args[i]
    if arg == "api":
        i += 1
    elif arg in ("--method", "-X"):
        method = args[i + 1].upper()
        i += 2
    elif arg == "-H":
        i += 2
    elif arg == "--input":
        input_file = args[i + 1]
        i += 2
    elif arg in ("-F", "-f"):
        k, v = args[i + 1].split("=", 1)
        fields[k] = True if v == "true" else (False if v == "false" else v)
        i += 2
    elif not arg.startswith("-"):
        endpoint = arg
        i += 1
    else:
        i += 1

log_file = state / "calls.jsonl"
with log_file.open("a", encoding="utf-8") as fh:
    fh.write(json.dumps({{"method": method, "endpoint": endpoint, "fields": fields}}) + "\\n")

rulesets_path = state / "live_rulesets.json"
repo_path = state / "live_repo.json"
env_path = state / "live_environment.json"
branch_policies_path = state / "live_branch_policies.json"
rulesets = json.loads(rulesets_path.read_text(encoding="utf-8")) if rulesets_path.exists() else []
default_env = {{
    "id": 30560334549,
    "name": "production-release",
    "protection_rules": [],
    "deployment_branch_policy": {{
        "protected_branches": False,
        "custom_branch_policies": True,
    }},
}}
default_policies = {{
    "total_count": 1,
    "branch_policies": [{{"id": 1, "name": "main", "type": "branch"}}],
}}

if endpoint.endswith("/rulesets") and method == "GET":
    print(json.dumps([{{"id": rs["id"], "name": rs["name"], "target": rs["target"], "enforcement": rs.get("enforcement", "active")}} for rs in rulesets]))
elif "/rulesets/" in endpoint and method == "GET":
    rid = int(endpoint.rsplit("/", 1)[1])
    match = next(r for r in rulesets if r["id"] == rid)
    print(json.dumps(match))
elif endpoint.endswith("/rulesets") and method == "POST":
    rs = json.loads(Path(input_file).read_text(encoding="utf-8"))
    rs["id"] = max((r["id"] for r in rulesets), default=41) + 1
    rulesets.append(rs)
    rulesets_path.write_text(json.dumps(rulesets), encoding="utf-8")
    print(json.dumps(rs))
elif "/rulesets/" in endpoint and method == "PUT":
    rid = int(endpoint.rsplit("/", 1)[1])
    rs = json.loads(Path(input_file).read_text(encoding="utf-8"))
    rs["id"] = rid
    for idx, existing in enumerate(rulesets):
        if existing["id"] == rid:
            rulesets[idx] = rs
            break
    rulesets_path.write_text(json.dumps(rulesets), encoding="utf-8")
    print(json.dumps(rs))
elif endpoint.endswith("/environments/production-release") and method == "GET":
    if (state / "env_get_error.flag").exists():
        sys.stderr.write("HTTP 404: Not Found\\n")
        sys.exit(1)
    live_env = json.loads(env_path.read_text(encoding="utf-8")) if env_path.exists() else default_env
    print(json.dumps(live_env))
elif endpoint.endswith("/environments/production-release") and method == "PUT":
    put_payload = json.loads(Path(input_file).read_text(encoding="utf-8"))
    (state / "last_env_put.json").write_text(json.dumps(put_payload, indent=2), encoding="utf-8")
    protection_rules = []
    if "wait_timer" in put_payload:
        protection_rules.append({{"id": 100, "type": "wait_timer", "wait_timer": put_payload["wait_timer"]}})
    if "reviewers" in put_payload:
        rev_rule = {{
            "id": 101,
            "type": "required_reviewers",
            "reviewers": [
                {{"type": r["type"], "reviewer": {{"id": r["id"]}}}}
                for r in put_payload["reviewers"]
            ],
        }}
        if "prevent_self_review" in put_payload:
            rev_rule["prevent_self_review"] = put_payload["prevent_self_review"]
        protection_rules.append(rev_rule)
    live_env = {{
        "id": 30560334549,
        "name": "production-release",
        "protection_rules": protection_rules,
        "deployment_branch_policy": put_payload.get("deployment_branch_policy"),
    }}
    env_path.write_text(json.dumps(live_env), encoding="utf-8")
    print(json.dumps(live_env))
elif endpoint.endswith("/environments/production-release/deployment-branch-policies") and method == "GET":
    live_policies = json.loads(branch_policies_path.read_text(encoding="utf-8")) if branch_policies_path.exists() else default_policies
    print(json.dumps(live_policies))
elif endpoint.endswith("/environments/production-release/deployment-branch-policies") and method == "POST":
    live_policies = json.loads(branch_policies_path.read_text(encoding="utf-8")) if branch_policies_path.exists() else {{"total_count": 0, "branch_policies": []}}
    entries = list(live_policies.get("branch_policies", []))
    next_id = max((int(p["id"]) for p in entries), default=10) + 1
    new_entry = {{"id": next_id, "name": fields.get("name"), "type": fields.get("type", "branch")}}
    entries.append(new_entry)
    updated = {{"total_count": len(entries), "branch_policies": entries}}
    branch_policies_path.write_text(json.dumps(updated), encoding="utf-8")
    print(json.dumps(new_entry))
elif "/environments/production-release/deployment-branch-policies/" in endpoint and method == "DELETE":
    pid = int(endpoint.rsplit("/", 1)[1])
    live_policies = json.loads(branch_policies_path.read_text(encoding="utf-8")) if branch_policies_path.exists() else {{"total_count": 0, "branch_policies": []}}
    entries = [p for p in live_policies.get("branch_policies", []) if int(p["id"]) != pid]
    updated = {{"total_count": len(entries), "branch_policies": entries}}
    branch_policies_path.write_text(json.dumps(updated), encoding="utf-8")
elif endpoint.startswith("/repos/") and endpoint.count("/") == 3 and method == "GET":
    print(repo_path.read_text(encoding="utf-8"))
elif endpoint.startswith("/repos/") and endpoint.count("/") == 3 and method == "PATCH":
    repo = json.loads(repo_path.read_text(encoding="utf-8"))
    repo.update(fields)
    repo_path.write_text(json.dumps(repo), encoding="utf-8")
    print(json.dumps(repo))
else:
    sys.stderr.write(f"unexpected gh call: {{method}} {{endpoint}}\\n")
    sys.exit(1)
""",
            encoding="utf-8",
        )
        gh_path.chmod(gh_path.stat().st_mode | stat.S_IXUSR)
        return bin_dir

    def _run_apply(self, *args: str, bin_dir: Path | None = None) -> subprocess.CompletedProcess[str]:
        env = dict(os.environ)
        if bin_dir is not None:
            env["PATH"] = f"{bin_dir}:{env.get('PATH', '')}"
        return subprocess.run(
            [str(APPLY_SCRIPT), *args],
            cwd=REPO_ROOT,
            env=env,
            capture_output=True,
            text=True,
            check=False,
        )

    def _run_verify_effective(
        self,
        api_payload: object,
        repo: str = "Kaleaon/Linkpoint-Android",
        branch_payloads: dict[str, object] | None = None,
        env_payload: object = None,
        branch_policies_payload: object = None,
        env_error: bool = False,
    ) -> tuple[subprocess.CompletedProcess[str], str]:
        tmpdir = Path(self.enterContext(tempfile.TemporaryDirectory()))
        if branch_payloads is None and isinstance(api_payload, dict) and set(api_payload.keys()).intersection(
            {"main", "import-build", "tests-only"}
        ):
            payloads_by_branch: dict[str, object] = {
                "main": _build_matching_effective_rules(),
                "import-build": _build_matching_sync_effective_rules(),
                "tests-only": _build_matching_sync_effective_rules(),
                **api_payload,
            }
        else:
            payloads_by_branch = {
                "main": api_payload,
                "import-build": _build_matching_sync_effective_rules(),
                "tests-only": _build_matching_sync_effective_rules(),
            }
            if branch_payloads is not None:
                payloads_by_branch.update(branch_payloads)

        if env_payload is None:
            env_payload = {
                "id": 30560334549,
                "name": "production-release",
                "protection_rules": [],
                "deployment_branch_policy": {
                    "protected_branches": False,
                    "custom_branch_policies": True,
                },
            }
        if branch_policies_payload is None:
            branch_policies_payload = {
                "total_count": 1,
                "branch_policies": [{"id": 1, "name": "main", "type": "branch"}],
            }

        payloads_file = tmpdir / "payloads.json"
        payloads_file.write_text(
            json.dumps(
                {
                    "branches": payloads_by_branch,
                    "env": env_payload,
                    "branch_policies": branch_policies_payload,
                    "env_error": env_error,
                }
            ),
            encoding="utf-8",
        )
        args_log = tmpdir / "gh_args.txt"

        fake_gh = tmpdir / "gh"
        fake_gh.write_text(
            f"""#!/usr/bin/env python3
import json
import sys
from pathlib import Path

args = sys.argv[1:]
with Path({str(args_log)!r}).open("a", encoding="utf-8") as fh:
    fh.write("\\n".join(args) + "\\n---\\n")

endpoint = ""
i = 0
while i < len(args):
    arg = args[i]
    if arg == "api":
        i += 1
    elif arg in ("-H", "--method", "-X", "--input", "-F", "-f"):
        i += 2
    elif not arg.startswith("-"):
        endpoint = arg
        i += 1
    else:
        i += 1

data = json.loads(Path({str(payloads_file)!r}).read_text(encoding="utf-8"))
branch_prefix = f"/repos/{repo}/rules/branches/"
env_endpoint = f"/repos/{repo}/environments/production-release"
policies_endpoint = f"/repos/{repo}/environments/production-release/deployment-branch-policies"

if endpoint.startswith(branch_prefix):
    branch = endpoint[len(branch_prefix):]
    if branch not in data["branches"]:
        sys.stderr.write(f"no stub payload configured for branch {{branch}}\\n")
        sys.exit(2)
    print(json.dumps(data["branches"][branch]))
elif endpoint == env_endpoint:
    if data.get("env_error"):
        sys.stderr.write("HTTP 404: Not Found\\n")
        sys.exit(1)
    print(json.dumps(data["env"]))
elif endpoint == policies_endpoint:
    print(json.dumps(data["branch_policies"]))
else:
    sys.stderr.write(f"unexpected gh endpoint: {{endpoint}}\\n")
    sys.exit(2)
""",
            encoding="utf-8",
        )
        fake_gh.chmod(fake_gh.stat().st_mode | stat.S_IXUSR)

        env = os.environ.copy()
        env["PATH"] = f"{tmpdir}:{env.get('PATH', '')}"
        env["GITHUB_TOKEN"] = "fake-read-only-token"

        result = subprocess.run(
            [str(APPLY_SCRIPT), "--repo", repo, "--verify-effective"],
            cwd=REPO_ROOT,
            env=env,
            capture_output=True,
            text=True,
            check=False,
        )
        logged_args = args_log.read_text(encoding="utf-8") if args_log.exists() else ""
        return result, logged_args

    def test_dry_run_passes_offline(self) -> None:
        result = self._run_apply("--dry-run")
        self.assertEqual(
            result.returncode,
            0,
            msg=f"Expected exit 0.\nstdout:\n{result.stdout}\nstderr:\n{result.stderr}",
        )
        self.assertIn("Dry-run OK", result.stdout)

    def test_dry_run_succeeds_and_prints_merge_queue_payload(self) -> None:
        result = self._run_apply("--dry-run")
        self.assertEqual(result.returncode, 0, msg=result.stderr)
        self.assertIn('"type": "merge_queue"', result.stdout)
        self.assertIn('"grouping_strategy": "ALLGREEN"', result.stdout)
        self.assertIn("delete_branch_on_merge=true", result.stdout)

    def test_apply_creates_ruleset_and_enables_delete_branch_on_merge(self) -> None:
        state_dir = Path(self.enterContext(tempfile.TemporaryDirectory()))
        (state_dir / "live_repo.json").write_text(json.dumps({"delete_branch_on_merge": False}), encoding="utf-8")
        bin_dir = self._make_fake_gh(state_dir)

        result = self._run_apply("--repo", "Kaleaon/Linkpoint-Android", bin_dir=bin_dir)
        self.assertEqual(result.returncode, 0, msg=f"stdout:\n{result.stdout}\nstderr:\n{result.stderr}")
        self.assertIn("Verified active ruleset #42", result.stdout)
        self.assertIn("Verified active ruleset #43", result.stdout)
        self.assertIn("Verified active ruleset #44", result.stdout)
        self.assertIn("Verified delete_branch_on_merge=true", result.stdout)

        live_repo = json.loads((state_dir / "live_repo.json").read_text(encoding="utf-8"))
        self.assertTrue(live_repo["delete_branch_on_merge"])

    def test_verify_fails_when_merge_queue_missing_or_delete_branch_disabled(self) -> None:
        state_dir = Path(self.enterContext(tempfile.TemporaryDirectory()))
        bin_dir = self._make_fake_gh(state_dir)

        ruleset = json.loads(RULESET_FILE.read_text(encoding="utf-8"))
        ruleset["id"] = 42
        shared_ruleset = json.loads(SHARED_RULESET_FILE.read_text(encoding="utf-8"))
        shared_ruleset["id"] = 43
        sync_ruleset = json.loads(SYNC_RULESET_FILE.read_text(encoding="utf-8"))
        sync_ruleset["id"] = 44

        ruleset_no_mq = dict(ruleset)
        ruleset_no_mq["rules"] = [r for r in ruleset["rules"] if r.get("type") != "merge_queue"]
        (state_dir / "live_rulesets.json").write_text(
            json.dumps([ruleset_no_mq, shared_ruleset, sync_ruleset]), encoding="utf-8"
        )
        (state_dir / "live_repo.json").write_text(json.dumps({"delete_branch_on_merge": True}), encoding="utf-8")

        res_no_mq = self._run_apply("--verify", bin_dir=bin_dir)
        self.assertNotEqual(res_no_mq.returncode, 0)
        self.assertIn("missing rule type merge_queue", res_no_mq.stderr)

        (state_dir / "live_rulesets.json").write_text(
            json.dumps([ruleset, shared_ruleset, sync_ruleset]), encoding="utf-8"
        )
        (state_dir / "live_repo.json").write_text(json.dumps({"delete_branch_on_merge": False}), encoding="utf-8")

        res_no_del = self._run_apply("--verify", bin_dir=bin_dir)
        self.assertNotEqual(res_no_del.returncode, 0)
        self.assertIn("delete_branch_on_merge=false", res_no_del.stderr)

    def test_verify_effective_passes_when_all_rules_match(self) -> None:
        payload = _build_matching_effective_rules()
        result, logged_args = self._run_verify_effective(payload)
        self.assertEqual(
            result.returncode,
            0,
            msg=f"Expected exit 0.\nstdout:\n{result.stdout}\nstderr:\n{result.stderr}",
        )
        self.assertIn("Verified effective branch rules on Kaleaon/Linkpoint-Android (main).", result.stdout)
        self.assertIn("Verified effective branch rules on Kaleaon/Linkpoint-Android (import-build).", result.stdout)
        self.assertIn("Verified effective branch rules on Kaleaon/Linkpoint-Android (tests-only).", result.stdout)
        self.assertIn("/repos/Kaleaon/Linkpoint-Android/rules/branches/main", logged_args)
        self.assertIn("/repos/Kaleaon/Linkpoint-Android/rules/branches/import-build", logged_args)
        self.assertIn("/repos/Kaleaon/Linkpoint-Android/rules/branches/tests-only", logged_args)
        self.assertIn("Accept: application/vnd.github+json", logged_args)
        self.assertIn("X-GitHub-Api-Version: 2022-11-28", logged_args)

    def test_verify_effective_passes_with_additional_org_checks(self) -> None:
        payload = _build_matching_effective_rules()
        payload.append(
            {
                "type": "required_status_checks",
                "parameters": {
                    "strict_required_status_checks_policy": False,
                    "required_status_checks": [
                        {"context": "org-compliance-check", "integration_id": 99999}
                    ],
                },
            }
        )
        result, _ = self._run_verify_effective(payload)
        self.assertEqual(
            result.returncode,
            0,
            msg=f"Expected exit 0.\nstdout:\n{result.stdout}\nstderr:\n{result.stderr}",
        )

    def test_verify_effective_fails_when_rules_empty(self) -> None:
        result, _ = self._run_verify_effective([])
        self.assertEqual(result.returncode, 1)
        for rule_type in ("deletion", "non_fast_forward", "pull_request", "required_status_checks", "merge_queue"):
            self.assertIn(f"missing effective rule type {rule_type}", result.stderr)
        self.assertIn("tools/ci/apply_main_ruleset.sh", result.stderr)

    def test_verify_effective_fails_when_required_rule_type_missing(self) -> None:
        for missing_type in ("deletion", "non_fast_forward", "pull_request", "required_status_checks", "merge_queue"):
            with self.subTest(missing_type=missing_type):
                payload = [r for r in _build_matching_effective_rules() if r["type"] != missing_type]
                result, _ = self._run_verify_effective(payload)
                self.assertEqual(result.returncode, 1)
                self.assertIn(f"missing effective rule type {missing_type}", result.stderr)
                self.assertIn("tools/ci/apply_main_ruleset.sh", result.stderr)

    def test_verify_effective_fails_when_pull_request_review_flag_disabled(self) -> None:
        for flag in (
            "dismiss_stale_reviews_on_push",
            "require_code_owner_review",
            "required_review_thread_resolution",
        ):
            with self.subTest(flag=flag):
                payload = _build_matching_effective_rules()
                for rule in payload:
                    if rule["type"] == "pull_request":
                        rule["parameters"][flag] = False
                result, _ = self._run_verify_effective(payload)
                self.assertEqual(result.returncode, 1)
                self.assertIn(f"pull_request.{flag} must be true", result.stderr)
                self.assertIn("tools/ci/apply_main_ruleset.sh", result.stderr)

    def test_verify_effective_fails_when_pull_request_parameter_drifts(self) -> None:
        base_pr = next(r for r in _build_matching_effective_rules() if r["type"] == "pull_request")
        mutations = {
            "required_approving_review_count": base_pr["parameters"]["required_approving_review_count"] + 1,
            "dismiss_stale_reviews_on_push": False,
            "require_code_owner_review": False,
            "require_last_push_approval": not base_pr["parameters"]["require_last_push_approval"],
            "required_review_thread_resolution": False,
        }
        for key, bad_value in mutations.items():
            with self.subTest(parameter=key):
                payload = _build_matching_effective_rules()
                for rule in payload:
                    if rule["type"] == "pull_request":
                        rule["parameters"][key] = bad_value
                result, _ = self._run_verify_effective(payload)
                self.assertEqual(result.returncode, 1)
                self.assertIn(f"pull_request.{key}", result.stderr)
                self.assertIn("tools/ci/apply_main_ruleset.sh", result.stderr)

    def test_verify_effective_fails_when_pull_request_parameters_missing(self) -> None:
        payload = _build_matching_effective_rules()
        for rule in payload:
            if rule["type"] == "pull_request":
                del rule["parameters"]
        result, _ = self._run_verify_effective(payload)
        self.assertEqual(result.returncode, 1)
        for flag in (
            "dismiss_stale_reviews_on_push",
            "require_code_owner_review",
            "required_review_thread_resolution",
        ):
            self.assertIn(f"pull_request.{flag} must be true", result.stderr)
        for key in (
            "required_approving_review_count",
            "require_last_push_approval",
        ):
            self.assertIn(f"pull_request.{key} mismatch", result.stderr)

    def test_verify_effective_fails_when_pull_request_parameters_split_across_rules(self) -> None:
        payload = _build_matching_effective_rules()
        pr_rule = next(r for r in payload if r["type"] == "pull_request")
        second_pr = copy.deepcopy(pr_rule)
        pr_rule["parameters"]["required_approving_review_count"] = (
            pr_rule["parameters"]["required_approving_review_count"] + 1
        )
        second_pr["parameters"]["require_last_push_approval"] = not second_pr["parameters"][
            "require_last_push_approval"
        ]
        payload.append(second_pr)
        result, _ = self._run_verify_effective(payload)
        self.assertEqual(result.returncode, 1)
        self.assertIn("no effective pull_request rule matches all expected parameters", result.stderr)

    def test_verify_effective_fails_when_merge_queue_parameter_drifts(self) -> None:
        base_mq = next(r for r in _build_matching_effective_rules() if r["type"] == "merge_queue")
        drifted_merge_method = "SQUASH" if base_mq["parameters"]["merge_method"] != "SQUASH" else "MERGE"
        mutations = {
            "grouping_strategy": "HEADGREEN",
            "merge_method": drifted_merge_method,
            "check_response_timeout_minutes": 30,
            "max_entries_to_build": 3,
            "max_entries_to_merge": 10,
            "min_entries_to_merge": 2,
            "min_entries_to_merge_wait_minutes": 5,
        }
        for key, bad_value in mutations.items():
            with self.subTest(parameter=key):
                payload = _build_matching_effective_rules()
                for rule in payload:
                    if rule["type"] == "merge_queue":
                        rule["parameters"][key] = bad_value
                result, _ = self._run_verify_effective(payload)
                self.assertEqual(result.returncode, 1)
                self.assertIn(f"merge_queue.{key} mismatch", result.stderr)
                self.assertIn("tools/ci/apply_main_ruleset.sh", result.stderr)

    def test_verify_effective_fails_when_merge_queue_parameters_missing(self) -> None:
        payload = _build_matching_effective_rules()
        for rule in payload:
            if rule["type"] == "merge_queue":
                rule["parameters"] = None
        result, _ = self._run_verify_effective(payload)
        self.assertEqual(result.returncode, 1)
        self.assertIn("merge_queue.grouping_strategy mismatch", result.stderr)
        self.assertIn("tools/ci/apply_main_ruleset.sh", result.stderr)

    def test_verify_effective_fails_when_merge_queue_parameters_split_across_rules(self) -> None:
        payload = _build_matching_effective_rules()
        mq_rule = next(r for r in payload if r["type"] == "merge_queue")
        second_mq = copy.deepcopy(mq_rule)
        mq_rule["parameters"]["grouping_strategy"] = "HEADGREEN"
        second_mq["parameters"]["merge_method"] = (
            "SQUASH" if second_mq["parameters"]["merge_method"] != "SQUASH" else "MERGE"
        )
        payload.append(second_mq)
        result, _ = self._run_verify_effective(payload)
        self.assertEqual(result.returncode, 1)
        self.assertIn("no effective merge_queue rule matches all expected parameters", result.stderr)

    def test_verify_effective_passes_with_additional_org_pr_and_merge_queue_rules(self) -> None:
        payload = _build_matching_effective_rules()
        payload.extend(
            [
                {
                    "type": "pull_request",
                    "ruleset_source_type": "Organization",
                    "parameters": {
                        "required_approving_review_count": 2,
                        "dismiss_stale_reviews_on_push": False,
                        "require_code_owner_review": False,
                        "require_last_push_approval": True,
                        "required_review_thread_resolution": False,
                    },
                },
                {
                    "type": "pull_request",
                    "ruleset_source_type": "Organization",
                },
                {
                    "type": "merge_queue",
                    "ruleset_source_type": "Organization",
                    "parameters": {
                        "grouping_strategy": "HEADGREEN",
                        "merge_method": "SQUASH",
                    },
                },
                {
                    "type": "merge_queue",
                    "ruleset_source_type": "Organization",
                },
            ]
        )
        result, _ = self._run_verify_effective(payload)
        self.assertEqual(
            result.returncode,
            0,
            msg=f"Expected exit 0.\nstdout:\n{result.stdout}\nstderr:\n{result.stderr}",
        )

    def test_verify_effective_fails_when_strict_policy_disabled(self) -> None:
        payload = _build_matching_effective_rules()
        for rule in payload:
            if rule["type"] == "required_status_checks":
                rule["parameters"]["strict_required_status_checks_policy"] = False
        result, _ = self._run_verify_effective(payload)
        self.assertEqual(result.returncode, 1)
        self.assertIn("strict_required_status_checks_policy must be true", result.stderr)
        self.assertIn("tools/ci/apply_main_ruleset.sh", result.stderr)

    def test_verify_effective_fails_when_status_check_context_missing(self) -> None:
        payload = _build_matching_effective_rules()
        removed_context = None
        for rule in payload:
            if rule["type"] == "required_status_checks":
                removed = rule["parameters"]["required_status_checks"].pop()
                removed_context = removed["context"]
        self.assertIsNotNone(removed_context)
        result, _ = self._run_verify_effective(payload)
        self.assertEqual(result.returncode, 1)
        self.assertIn(removed_context, result.stderr)
        self.assertIn("tools/ci/apply_main_ruleset.sh", result.stderr)

    def test_verify_effective_fails_when_integration_id_mismatches(self) -> None:
        payload = _build_matching_effective_rules()
        mutated_context = None
        for rule in payload:
            if rule["type"] == "required_status_checks":
                first_check = rule["parameters"]["required_status_checks"][0]
                mutated_context = first_check["context"]
                first_check["integration_id"] = None
        self.assertIsNotNone(mutated_context)
        result, _ = self._run_verify_effective(payload)
        self.assertEqual(result.returncode, 1)
        self.assertIn(mutated_context, result.stderr)
        self.assertIn("integration_id", result.stderr)
        self.assertIn("15368", result.stderr)
        self.assertIn("tools/ci/apply_main_ruleset.sh", result.stderr)

    def test_verify_effective_fails_when_sync_branch_missing_deletion_rule(self) -> None:
        for branch in ("import-build", "tests-only"):
            with self.subTest(branch=branch, case="empty_array"):
                result, logged_args = self._run_verify_effective({branch: []})
                self.assertEqual(result.returncode, 1)
                self.assertIn(f"({branch}): missing effective rule type deletion", result.stderr)
                self.assertIn(".github/rulesets/sync-branches-protection.json", result.stderr)
                self.assertIn(".github/workflows/ruleset-sync.yml", result.stderr)
                self.assertIn("tools/ci/apply_main_ruleset.sh", result.stderr)
                self.assertIn(f"/repos/Kaleaon/Linkpoint-Android/rules/branches/{branch}", logged_args)

            with self.subTest(branch=branch, case="non_array"):
                result, _ = self._run_verify_effective({branch: {"message": "unexpected object"}})
                self.assertEqual(result.returncode, 1)
                self.assertIn(f"({branch}): unexpected API response type Hash", result.stderr)
                self.assertIn(f"({branch}): missing effective rule type deletion", result.stderr)
                self.assertIn(".github/rulesets/sync-branches-protection.json", result.stderr)
                self.assertIn(".github/workflows/ruleset-sync.yml", result.stderr)

    def test_verify_effective_fails_when_sync_branch_has_forbidden_rule(self) -> None:
        for branch in ("import-build", "tests-only"):
            for forbidden_rule in ("pull_request", "non_fast_forward"):
                with self.subTest(branch=branch, forbidden_rule=forbidden_rule):
                    sync_payload = _build_matching_sync_effective_rules()
                    sync_payload.append({"type": forbidden_rule})
                    result, _ = self._run_verify_effective({branch: sync_payload})
                    self.assertEqual(result.returncode, 1)
                    self.assertIn(
                        f"({branch}): unexpected effective rule type {forbidden_rule} (must be excluded)",
                        result.stderr,
                    )
                    self.assertIn(".github/rulesets/sync-branches-protection.json", result.stderr)
                    self.assertIn("tools/ci/apply_main_ruleset.sh", result.stderr)

    def test_verify_effective_aggregates_errors_across_multiple_failing_branches(self) -> None:
        main_no_mq = [r for r in _build_matching_effective_rules() if r["type"] != "merge_queue"]
        tests_only_forbidden = _build_matching_sync_effective_rules()
        tests_only_forbidden.append({"type": "non_fast_forward"})

        result, logged_args = self._run_verify_effective(
            {
                "main": main_no_mq,
                "import-build": [],
                "tests-only": tests_only_forbidden,
            }
        )
        self.assertEqual(result.returncode, 1)
        self.assertIn("/repos/Kaleaon/Linkpoint-Android/rules/branches/main", logged_args)
        self.assertIn("/repos/Kaleaon/Linkpoint-Android/rules/branches/import-build", logged_args)
        self.assertIn("/repos/Kaleaon/Linkpoint-Android/rules/branches/tests-only", logged_args)
        self.assertIn("(main): missing effective rule type merge_queue", result.stderr)
        self.assertIn("(import-build): missing effective rule type deletion", result.stderr)
        self.assertIn("(tests-only): unexpected effective rule type non_fast_forward (must be excluded)", result.stderr)

    def test_phase1_dry_run_omits_status_checks_and_merge_queue(self) -> None:
        result = self._run_apply("--phase", "phase1", "--dry-run")
        self.assertEqual(
            result.returncode,
            0,
            msg=f"Expected exit 0.\nstdout:\n{result.stdout}\nstderr:\n{result.stderr}",
        )
        self.assertIn("Dry-run OK (phase=phase1)", result.stdout)
        self.assertIn('"type": "deletion"', result.stdout)
        self.assertIn('"type": "non_fast_forward"', result.stdout)
        self.assertIn('"type": "pull_request"', result.stdout)
        self.assertNotIn('"type": "required_status_checks"', result.stdout)
        self.assertNotIn('"type": "merge_queue"', result.stdout)
        self.assertIn("ruleset 'Protect shared branches'", result.stdout)
        self.assertIn("ruleset 'Protect sync branches'", result.stdout)
        self.assertIn("delete_branch_on_merge=true", result.stdout)

    def test_phase1_apply_and_verify_then_promote_to_phase2(self) -> None:
        state_dir = Path(self.enterContext(tempfile.TemporaryDirectory()))
        (state_dir / "live_repo.json").write_text(json.dumps({"delete_branch_on_merge": False}), encoding="utf-8")
        bin_dir = self._make_fake_gh(state_dir)

        # Phase 1 apply creates rulesets without required_status_checks or merge_queue
        res_p1 = self._run_apply("--repo", "Kaleaon/Linkpoint-Android", "--phase", "phase1", bin_dir=bin_dir)
        self.assertEqual(res_p1.returncode, 0, msg=f"stdout:\n{res_p1.stdout}\nstderr:\n{res_p1.stderr}")
        self.assertIn("Verified active ruleset #42 (Protect main)", res_p1.stdout)
        self.assertIn("Verified active ruleset #43 (Protect shared branches)", res_p1.stdout)
        self.assertIn("Verified active ruleset #44 (Protect sync branches)", res_p1.stdout)
        self.assertIn("Verified delete_branch_on_merge=true", res_p1.stdout)

        live_rulesets = json.loads((state_dir / "live_rulesets.json").read_text(encoding="utf-8"))
        main_rs = next(rs for rs in live_rulesets if rs["name"] == "Protect main")
        main_types = [r["type"] for r in main_rs["rules"]]
        self.assertEqual(sorted(main_types), ["deletion", "non_fast_forward", "pull_request"])
        self.assertEqual(main_rs["bypass_actors"], [])

        # Phase 1 verify succeeds, while default (phase2) verify fails on missing phase2 rules
        res_p1_verify = self._run_apply("--phase", "phase1", "--verify", bin_dir=bin_dir)
        self.assertEqual(res_p1_verify.returncode, 0, msg=f"stdout:\n{res_p1_verify.stdout}\nstderr:\n{res_p1_verify.stderr}")

        res_p2_verify_before = self._run_apply("--verify", bin_dir=bin_dir)
        self.assertNotEqual(res_p2_verify_before.returncode, 0)
        self.assertIn("missing rule type required_status_checks", res_p2_verify_before.stderr)
        self.assertIn("missing rule type merge_queue", res_p2_verify_before.stderr)

        # Promote to Phase 2 (default) -> updates existing ruleset and passes full --verify
        res_p2 = self._run_apply("--repo", "Kaleaon/Linkpoint-Android", "--phase", "phase2", bin_dir=bin_dir)
        self.assertEqual(res_p2.returncode, 0, msg=f"stdout:\n{res_p2.stdout}\nstderr:\n{res_p2.stderr}")

        res_p2_verify = self._run_apply("--verify", bin_dir=bin_dir)
        self.assertEqual(res_p2_verify.returncode, 0, msg=f"stdout:\n{res_p2_verify.stdout}\nstderr:\n{res_p2_verify.stderr}")

        # Phase 1 verify now rejects unexpected Phase 2 rules on live ruleset
        res_p1_verify_after = self._run_apply("--phase", "phase1", "--verify", bin_dir=bin_dir)
        self.assertNotEqual(res_p1_verify_after.returncode, 0)
        self.assertIn("unexpected rule type required_status_checks (must be excluded)", res_p1_verify_after.stderr)
        self.assertIn("unexpected rule type merge_queue (must be excluded)", res_p1_verify_after.stderr)

    def test_phase1_verify_effective_passes_without_status_checks_or_merge_queue(self) -> None:
        tmpdir = Path(self.enterContext(tempfile.TemporaryDirectory()))
        phase1_main = [
            r for r in _build_matching_effective_rules()
            if r["type"] not in ("required_status_checks", "merge_queue")
        ]
        payloads_file = tmpdir / "payloads.json"
        payloads_file.write_text(
            json.dumps(
                {
                    "main": phase1_main,
                    "import-build": _build_matching_sync_effective_rules(),
                    "tests-only": _build_matching_sync_effective_rules(),
                }
            ),
            encoding="utf-8",
        )
        fake_gh = tmpdir / "gh"
        fake_gh.write_text(
            f"""#!/usr/bin/env python3
import json, sys
from pathlib import Path
endpoint = [a for a in sys.argv[1:] if a.startswith("/repos/")][-1]
if endpoint.endswith("/environments/production-release"):
    print(json.dumps({{"name": "production-release", "deployment_branch_policy": {{"protected_branches": False, "custom_branch_policies": True}}}}))
elif endpoint.endswith("/environments/production-release/deployment-branch-policies"):
    print(json.dumps({{"total_count": 1, "branch_policies": [{{"id": 1, "name": "main", "type": "branch"}}]}}))
else:
    branch = endpoint.rsplit("/", 1)[1]
    payloads = json.loads(Path({str(payloads_file)!r}).read_text(encoding="utf-8"))
    print(json.dumps(payloads[branch]))
""",
            encoding="utf-8",
        )
        fake_gh.chmod(fake_gh.stat().st_mode | stat.S_IXUSR)

        result = self._run_apply("--repo", "Kaleaon/Linkpoint-Android", "--phase", "phase1", "--verify-effective", bin_dir=tmpdir)
        self.assertEqual(result.returncode, 0, msg=f"stdout:\n{result.stdout}\nstderr:\n{result.stderr}")
        self.assertIn("Verified effective branch rules on Kaleaon/Linkpoint-Android (main).", result.stdout)

    def test_invalid_phase_argument_exits_with_code_2(self) -> None:
        res_bad = self._run_apply("--phase", "phase3", "--dry-run")
        self.assertEqual(res_bad.returncode, 2)
        self.assertIn("invalid --phase 'phase3'", res_bad.stderr)

        res_missing = self._run_apply("--phase")
        self.assertEqual(res_missing.returncode, 2)
        self.assertIn("--phase requires an argument", res_missing.stderr)

    def test_dry_run_ignores_unrelated_guardrail_failures_but_rejects_invalid_ruleset(self) -> None:
        fixture = Path(self.enterContext(tempfile.TemporaryDirectory()))
        shutil.copytree(REPO_ROOT / ".github/rulesets", fixture / ".github/rulesets")
        (fixture / ".github/workflows").mkdir(parents=True, exist_ok=True)
        for wf_name in (
            "ci.yml",
            "reusable-verify.yml",
            "sensitive-path-gate.yml",
            "opensim-live.yml",
            "ruleset-drift-check.yml",
            "ruleset-sync.yml",
        ):
            shutil.copy2(REPO_ROOT / ".github/workflows" / wf_name, fixture / ".github/workflows" / wf_name)

        (fixture / "tools/ci").mkdir(parents=True, exist_ok=True)
        for script_name in (
            "apply_main_ruleset.sh",
            "check_repo_guardrails.sh",
            "prune_merged_branches.py",
        ):
            shutil.copy2(REPO_ROOT / "tools/ci" / script_name, fixture / "tools/ci" / script_name)

        # Place failing unrelated guardrail scripts to prove --dry-run does not invoke them.
        for unrelated in ("check_composable_size.py", "check_import_build_budget.py"):
            stub = fixture / "tools/ci" / unrelated
            stub.write_text(
                "#!/usr/bin/env python3\n"
                "import sys\n"
                f"print('{unrelated} should not run during --dry-run', file=sys.stderr)\n"
                "sys.exit(1)\n",
                encoding="utf-8",
            )
            stub.chmod(stub.stat().st_mode | stat.S_IXUSR)

        ok_result = subprocess.run(
            [str(fixture / "tools/ci/apply_main_ruleset.sh"), "--dry-run"],
            cwd=fixture,
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(
            ok_result.returncode,
            0,
            msg=f"Expected dry-run to succeed.\nstdout:\n{ok_result.stdout}\nstderr:\n{ok_result.stderr}",
        )
        self.assertIn("Dry-run OK", ok_result.stdout)
        self.assertNotIn("should not run during --dry-run", ok_result.stderr)

        # Corrupting a ruleset file must still fail --dry-run.
        main_ruleset = fixture / ".github/rulesets/main-protection.json"
        data = json.loads(main_ruleset.read_text(encoding="utf-8"))
        data["bypass_actors"] = [{"actor_id": 1, "actor_type": "RepositoryRole", "bypass_mode": "always"}]
        main_ruleset.write_text(json.dumps(data, indent=2) + "\n", encoding="utf-8")

        fail_result = subprocess.run(
            [str(fixture / "tools/ci/apply_main_ruleset.sh"), "--dry-run"],
            cwd=fixture,
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(fail_result.returncode, 1)
        self.assertIn("main-protection.json: bypass_actors must be empty", fail_result.stderr)

    def test_verify_effective_fails_when_production_release_env_policy_drifts(self) -> None:
        matching_rules = _build_matching_effective_rules()
        cases = (
            (
                "null_policy",
                {"name": "production-release", "protection_rules": [], "deployment_branch_policy": None},
                None,
                False,
                "deployment_branch_policy=nil",
            ),
            (
                "protected_branches_true",
                {
                    "name": "production-release",
                    "deployment_branch_policy": {"protected_branches": True, "custom_branch_policies": True},
                },
                None,
                False,
                "deployment_branch_policy.protected_branches=true (expected false)",
            ),
            (
                "custom_branch_policies_false",
                {
                    "name": "production-release",
                    "deployment_branch_policy": {"protected_branches": False, "custom_branch_policies": False},
                },
                None,
                False,
                "deployment_branch_policy.custom_branch_policies=false (expected true)",
            ),
            (
                "empty_branch_policies",
                None,
                {"total_count": 0, "branch_policies": []},
                False,
                "deployment-branch-policies mismatch",
            ),
            (
                "extra_branch_policy",
                None,
                {
                    "total_count": 2,
                    "branch_policies": [
                        {"id": 1, "name": "main", "type": "branch"},
                        {"id": 2, "name": "develop", "type": "branch"},
                    ],
                },
                False,
                "deployment-branch-policies mismatch",
            ),
            (
                "wrong_policy_type_tag",
                None,
                {
                    "total_count": 1,
                    "branch_policies": [{"id": 1, "name": "main", "type": "tag"}],
                },
                False,
                "deployment-branch-policies mismatch",
            ),
            (
                "env_api_error",
                None,
                None,
                True,
                "failed to query GET /repos/Kaleaon/Linkpoint-Android/environments/production-release",
            ),
        )
        for case_name, env_payload, policies_payload, env_error, expected_err in cases:
            with self.subTest(case=case_name):
                result, logged_args = self._run_verify_effective(
                    matching_rules,
                    env_payload=env_payload,
                    branch_policies_payload=policies_payload,
                    env_error=env_error,
                )
                self.assertEqual(result.returncode, 1)
                self.assertIn(expected_err, result.stderr)
                self.assertIn("/repos/Kaleaon/Linkpoint-Android/environments/production-release", logged_args)

    def test_verify_fails_when_production_release_env_policy_drifts(self) -> None:
        state_dir = Path(self.enterContext(tempfile.TemporaryDirectory()))
        bin_dir = self._make_fake_gh(state_dir)

        ruleset = json.loads(RULESET_FILE.read_text(encoding="utf-8"))
        ruleset["id"] = 42
        shared_ruleset = json.loads(SHARED_RULESET_FILE.read_text(encoding="utf-8"))
        shared_ruleset["id"] = 43
        sync_ruleset = json.loads(SYNC_RULESET_FILE.read_text(encoding="utf-8"))
        sync_ruleset["id"] = 44
        (state_dir / "live_rulesets.json").write_text(
            json.dumps([ruleset, shared_ruleset, sync_ruleset]), encoding="utf-8"
        )
        (state_dir / "live_repo.json").write_text(json.dumps({"delete_branch_on_merge": True}), encoding="utf-8")

        (state_dir / "live_environment.json").write_text(
            json.dumps({"id": 30560334549, "name": "production-release", "protection_rules": [], "deployment_branch_policy": None}),
            encoding="utf-8",
        )
        res_null = self._run_apply("--verify", bin_dir=bin_dir)
        self.assertNotEqual(res_null.returncode, 0)
        self.assertIn("deployment_branch_policy=nil", res_null.stderr)

        (state_dir / "live_environment.json").write_text(
            json.dumps(
                {
                    "id": 30560334549,
                    "name": "production-release",
                    "protection_rules": [],
                    "deployment_branch_policy": {"protected_branches": False, "custom_branch_policies": True},
                }
            ),
            encoding="utf-8",
        )
        (state_dir / "live_branch_policies.json").write_text(
            json.dumps(
                {
                    "total_count": 2,
                    "branch_policies": [
                        {"id": 1, "name": "main", "type": "branch"},
                        {"id": 2, "name": "release/*", "type": "branch"},
                    ],
                }
            ),
            encoding="utf-8",
        )
        res_extra = self._run_apply("--verify", bin_dir=bin_dir)
        self.assertNotEqual(res_extra.returncode, 0)
        self.assertIn("deployment-branch-policies mismatch", res_extra.stderr)

    def test_apply_syncs_production_release_environment_and_preserves_protection_rules(self) -> None:
        state_dir = Path(self.enterContext(tempfile.TemporaryDirectory()))
        (state_dir / "live_repo.json").write_text(json.dumps({"delete_branch_on_merge": False}), encoding="utf-8")
        (state_dir / "live_environment.json").write_text(
            json.dumps(
                {
                    "id": 30560334549,
                    "name": "production-release",
                    "protection_rules": [
                        {"id": 100, "type": "wait_timer", "wait_timer": 15},
                        {
                            "id": 101,
                            "type": "required_reviewers",
                            "prevent_self_review": True,
                            "reviewers": [
                                {"type": "User", "reviewer": {"id": 12345, "login": "Kaleaon"}},
                            ],
                        },
                    ],
                    "deployment_branch_policy": None,
                }
            ),
            encoding="utf-8",
        )
        (state_dir / "live_branch_policies.json").write_text(
            json.dumps(
                {
                    "total_count": 2,
                    "branch_policies": [
                        {"id": 7, "name": "develop", "type": "branch"},
                        {"id": 8, "name": "v*", "type": "tag"},
                    ],
                }
            ),
            encoding="utf-8",
        )
        bin_dir = self._make_fake_gh(state_dir)

        result = self._run_apply("--repo", "Kaleaon/Linkpoint-Android", bin_dir=bin_dir)
        self.assertEqual(result.returncode, 0, msg=f"stdout:\n{result.stdout}\nstderr:\n{result.stderr}")
        self.assertIn(
            "Verified environment 'production-release' deployment branch policy (main-only) on Kaleaon/Linkpoint-Android.",
            result.stdout,
        )

        put_payload = json.loads((state_dir / "last_env_put.json").read_text(encoding="utf-8"))
        self.assertEqual(
            put_payload,
            {
                "deployment_branch_policy": {
                    "protected_branches": False,
                    "custom_branch_policies": True,
                },
                "wait_timer": 15,
                "prevent_self_review": True,
                "reviewers": [{"type": "User", "id": 12345}],
            },
        )

        final_policies = json.loads((state_dir / "live_branch_policies.json").read_text(encoding="utf-8"))
        self.assertEqual(
            [{"name": p["name"], "type": p["type"]} for p in final_policies["branch_policies"]],
            [{"name": "main", "type": "branch"}],
        )

        verify_res = self._run_apply("--repo", "Kaleaon/Linkpoint-Android", "--verify", bin_dir=bin_dir)
        self.assertEqual(verify_res.returncode, 0, msg=f"stdout:\n{verify_res.stdout}\nstderr:\n{verify_res.stderr}")


if __name__ == "__main__":
    unittest.main()
