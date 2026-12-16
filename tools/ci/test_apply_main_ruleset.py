#!/usr/bin/env python3
"""Unit tests for tools/ci/apply_main_ruleset.sh."""

from __future__ import annotations

import copy
import json
import os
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
rulesets = json.loads(rulesets_path.read_text(encoding="utf-8")) if rulesets_path.exists() else []

if endpoint.endswith("/rulesets") and method == "GET":
    print(json.dumps([{{"id": rs["id"], "name": rs["name"], "target": rs["target"]}} for rs in rulesets]))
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
    ) -> tuple[subprocess.CompletedProcess[str], str]:
        tmpdir = Path(self.enterContext(tempfile.TemporaryDirectory()))
        payload_file = tmpdir / "payload.json"
        payload_file.write_text(json.dumps(api_payload), encoding="utf-8")
        args_log = tmpdir / "gh_args.txt"

        fake_gh = tmpdir / "gh"
        fake_gh.write_text(
            "#!/usr/bin/env bash\n"
            "set -euo pipefail\n"
            f'printf \'%s\\n\' "$@" > "{args_log}"\n'
            f'cat "{payload_file}"\n',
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
        self.assertIn("/repos/Kaleaon/Linkpoint-Android/rules/branches/main", logged_args)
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


if __name__ == "__main__":
    unittest.main()
