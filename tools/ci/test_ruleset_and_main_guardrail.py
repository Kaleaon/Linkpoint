#!/usr/bin/env python3
"""Unit tests for ruleset drift verification, main push guardrail, and workflows."""

from __future__ import annotations

import copy
import http.server
import json
import os
import re
import stat
import subprocess
import tempfile
import threading
import unittest
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[2]
RULESET_FILE = REPO_ROOT / ".github/rulesets/main-protection.json"
SHARED_RULESET_FILE = REPO_ROOT / ".github/rulesets/shared-branches-protection.json"
SYNC_RULESET_FILE = REPO_ROOT / ".github/rulesets/sync-branches-protection.json"
APPLY_SCRIPT = REPO_ROOT / "tools/ci/apply_main_ruleset.sh"
MERGE_CHECK_SCRIPT = REPO_ROOT / "tools/ci/check_main_merge_commit.sh"
BASELINE_FILE = REPO_ROOT / ".github/main-push-guardrail-baseline.json"


class RulesetAndMainGuardrailTest(unittest.TestCase):
    def _run_verify_with_stub_gh(self, live_ruleset: dict) -> subprocess.CompletedProcess[str]:
        tmpdir = Path(self.enterContext(tempfile.TemporaryDirectory()))
        shared_ruleset = json.loads(SHARED_RULESET_FILE.read_text(encoding="utf-8"))
        sync_ruleset = json.loads(SYNC_RULESET_FILE.read_text(encoding="utf-8"))
        list_payload = json.dumps(
            [
                {
                    "id": 4242,
                    "name": live_ruleset["name"],
                    "target": live_ruleset["target"],
                    "enforcement": live_ruleset["enforcement"],
                },
                {
                    "id": 4243,
                    "name": shared_ruleset["name"],
                    "target": shared_ruleset["target"],
                    "enforcement": shared_ruleset["enforcement"],
                },
                {
                    "id": 4244,
                    "name": sync_ruleset["name"],
                    "target": sync_ruleset["target"],
                    "enforcement": sync_ruleset["enforcement"],
                },
            ]
        )
        detail_payload = json.dumps({**live_ruleset, "id": 4242})
        shared_detail_payload = json.dumps({**shared_ruleset, "id": 4243})
        sync_detail_payload = json.dumps({**sync_ruleset, "id": 4244})
        repo_payload = json.dumps({"delete_branch_on_merge": True})
        env_payload = json.dumps(
            {
                "id": 30560334549,
                "name": "production-release",
                "protection_rules": [],
                "deployment_branch_policy": {
                    "protected_branches": False,
                    "custom_branch_policies": True,
                },
            }
        )
        env_policies_payload = json.dumps(
            {
                "total_count": 1,
                "branch_policies": [{"id": 1, "name": "main", "type": "branch"}],
            }
        )
        (tmpdir / "list.json").write_text(list_payload, encoding="utf-8")
        (tmpdir / "detail.json").write_text(detail_payload, encoding="utf-8")
        (tmpdir / "shared_detail.json").write_text(shared_detail_payload, encoding="utf-8")
        (tmpdir / "sync_detail.json").write_text(sync_detail_payload, encoding="utf-8")
        (tmpdir / "repo.json").write_text(repo_payload, encoding="utf-8")
        (tmpdir / "env.json").write_text(env_payload, encoding="utf-8")
        (tmpdir / "env_policies.json").write_text(env_policies_payload, encoding="utf-8")

        stub_gh = tmpdir / "gh"
        stub_gh.write_text(
            f"""#!/usr/bin/env bash
set -euo pipefail
for arg in "$@"; do
  case "$arg" in
    /repos/*/rulesets)
      cat "{tmpdir}/list.json"
      exit 0
      ;;
    /repos/*/rulesets/4242)
      cat "{tmpdir}/detail.json"
      exit 0
      ;;
    /repos/*/rulesets/4243)
      cat "{tmpdir}/shared_detail.json"
      exit 0
      ;;
    /repos/*/rulesets/4244)
      cat "{tmpdir}/sync_detail.json"
      exit 0
      ;;
    /repos/*/environments/production-release)
      cat "{tmpdir}/env.json"
      exit 0
      ;;
    /repos/*/environments/production-release/deployment-branch-policies)
      cat "{tmpdir}/env_policies.json"
      exit 0
      ;;
    /repos/Kaleaon/Linkpoint-Android)
      cat "{tmpdir}/repo.json"
      exit 0
      ;;
  esac
done
echo "unexpected gh args: $*" >&2
exit 2
""",
            encoding="utf-8",
        )
        stub_gh.chmod(stub_gh.stat().st_mode | stat.S_IXUSR)

        env = os.environ.copy()
        env["PATH"] = f"{tmpdir}:{env.get('PATH', '')}"
        return subprocess.run(
            [str(APPLY_SCRIPT), "--repo", "Kaleaon/Linkpoint-Android", "--verify"],
            cwd=REPO_ROOT,
            env=env,
            capture_output=True,
            text=True,
            check=False,
        )

    def test_apply_main_ruleset_verify_succeeds_for_matching_active_ruleset(self) -> None:
        expected = json.loads(RULESET_FILE.read_text(encoding="utf-8"))
        result = self._run_verify_with_stub_gh(expected)
        self.assertEqual(
            result.returncode,
            0,
            msg=f"Expected exit 0.\nstdout:\n{result.stdout}\nstderr:\n{result.stderr}",
        )
        self.assertIn("Verified active ruleset #4242 (Protect main)", result.stdout)
        self.assertIn("Verified active ruleset #4243 (Protect shared branches)", result.stdout)
        self.assertIn("Verified active ruleset #4244 (Protect sync branches)", result.stdout)

    def test_apply_main_ruleset_verify_fails_when_pull_request_rule_missing(self) -> None:
        drifted = copy.deepcopy(json.loads(RULESET_FILE.read_text(encoding="utf-8")))
        drifted["rules"] = [r for r in drifted["rules"] if r.get("type") != "pull_request"]

        result = self._run_verify_with_stub_gh(drifted)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("missing rule type pull_request", result.stderr)

    def test_apply_main_ruleset_verify_fails_when_bypass_actors_non_empty(self) -> None:
        drifted = copy.deepcopy(json.loads(RULESET_FILE.read_text(encoding="utf-8")))
        drifted["bypass_actors"] = [
            {"actor_id": 5, "actor_type": "RepositoryRole", "bypass_mode": "always"}
        ]

        result = self._run_verify_with_stub_gh(drifted)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("bypass_actors must be empty", result.stderr)

    def _init_git_repo(self) -> tuple[Path, dict[str, str]]:
        tmpdir = Path(self.enterContext(tempfile.TemporaryDirectory()))
        git_env = {
            **os.environ,
            "GIT_AUTHOR_NAME": "Test",
            "GIT_AUTHOR_EMAIL": "test@example.com",
            "GIT_COMMITTER_NAME": "Test",
            "GIT_COMMITTER_EMAIL": "test@example.com",
        }
        subprocess.run(["git", "init", "-b", "main"], cwd=tmpdir, env=git_env, check=True, capture_output=True)
        (tmpdir / "a.txt").write_text("base\n", encoding="utf-8")
        subprocess.run(["git", "add", "a.txt"], cwd=tmpdir, env=git_env, check=True, capture_output=True)
        subprocess.run(["git", "commit", "-m", "initial"], cwd=tmpdir, env=git_env, check=True, capture_output=True)
        return tmpdir, git_env

    def _start_stub_github_api(
        self,
        responses: list[tuple[int, object]],
    ) -> tuple[str, list[dict[str, str | None]]]:
        recorded_requests: list[dict[str, str | None]] = []
        response_index = {"idx": 0}
        lock = threading.Lock()

        class Handler(http.server.BaseHTTPRequestHandler):
            def do_GET(self) -> None:  # noqa: N802
                with lock:
                    recorded_requests.append(
                        {
                            "path": self.path,
                            "authorization": self.headers.get("Authorization"),
                            "accept": self.headers.get("Accept"),
                        }
                    )
                    idx = min(response_index["idx"], len(responses) - 1)
                    response_index["idx"] += 1
                    status_code, body = responses[idx]

                encoded = (
                    body.encode("utf-8")
                    if isinstance(body, str)
                    else json.dumps(body).encode("utf-8")
                )
                self.send_response(status_code)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(encoded)))
                self.end_headers()
                self.wfile.write(encoded)

            def log_message(self, format: str, *args: object) -> None:  # noqa: A002
                return

        server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()

        def cleanup() -> None:
            server.shutdown()
            server.server_close()
            thread.join(timeout=2)

        self.addCleanup(cleanup)
        host, port = server.server_address
        return f"http://{host}:{port}", recorded_requests

    def _start_stub_github_api_by_sha(
        self,
        responses_by_sha: dict[str, tuple[int, object]],
        default_response: tuple[int, object] = (200, []),
        workflow_runs_response: tuple[int, object] | None = None,
    ) -> tuple[str, list[dict[str, str | None]]]:
        recorded_requests: list[dict[str, str | None]] = []
        lock = threading.Lock()

        class Handler(http.server.BaseHTTPRequestHandler):
            def do_GET(self) -> None:  # noqa: N802
                with lock:
                    recorded_requests.append(
                        {
                            "path": self.path,
                            "authorization": self.headers.get("Authorization"),
                            "accept": self.headers.get("Accept"),
                        }
                    )
                    status_code, body = default_response
                    if workflow_runs_response is not None and "/actions/workflows/" in self.path:
                        status_code, body = workflow_runs_response
                    else:
                        for sha, response in responses_by_sha.items():
                            if f"/commits/{sha}/pulls" in self.path:
                                status_code, body = response
                                break

                encoded = (
                    body.encode("utf-8")
                    if isinstance(body, str)
                    else json.dumps(body).encode("utf-8")
                )
                self.send_response(status_code)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(encoded)))
                self.end_headers()
                self.wfile.write(encoded)

            def log_message(self, format: str, *args: object) -> None:  # noqa: A002
                return

        server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()

        def cleanup() -> None:
            server.shutdown()
            server.server_close()
            thread.join(timeout=2)

        self.addCleanup(cleanup)
        host, port = server.server_address
        return f"http://{host}:{port}", recorded_requests

    def _run_merge_check(
        self,
        repo_dir: Path,
        *,
        commit_ref: str = "HEAD",
        before_sha: str | None = None,
        env_before_sha: str | None = None,
        baseline_sha: str | None = None,
        env_baseline_sha: str | None = None,
        baseline_file: str | None = None,
        checkpoint_workflow: str | None = None,
        event_name: str | None = None,
        run_id: str | None = None,
        deepen_step: int | None = None,
        deepen_max_steps: int | None = None,
        fallback_lookback: int | None = None,
        api_url: str | None = None,
        repository: str | None = "Kaleaon/Linkpoint-Android",
        token: str | None = "test-readonly-token",
        max_attempts: int = 3,
    ) -> subprocess.CompletedProcess[str]:
        env = os.environ.copy()
        for key in (
            "GITHUB_API_URL",
            "GITHUB_REPOSITORY",
            "GITHUB_TOKEN",
            "GITHUB_EVENT_BEFORE",
            "GITHUB_EVENT_NAME",
            "GITHUB_RUN_ID",
            "CHECK_MAIN_MERGE_CHECKPOINT_WORKFLOW",
            "CHECK_MAIN_MERGE_BASELINE_SHA",
            "CHECK_MAIN_MERGE_BASELINE_FILE",
            "CHECK_MAIN_MERGE_DEEPEN_STEP",
            "CHECK_MAIN_MERGE_DEEPEN_MAX_STEPS",
            "CHECK_MAIN_MERGE_FALLBACK_LOOKBACK",
            "CHECK_MAIN_MERGE_MAX_ATTEMPTS",
            "CHECK_MAIN_MERGE_RETRY_DELAY_SECS",
        ):
            env.pop(key, None)
        if api_url is not None:
            env["GITHUB_API_URL"] = api_url
        if repository is not None:
            env["GITHUB_REPOSITORY"] = repository
        if token is not None:
            env["GITHUB_TOKEN"] = token
        if env_before_sha is not None:
            env["GITHUB_EVENT_BEFORE"] = env_before_sha
        if env_baseline_sha is not None:
            env["CHECK_MAIN_MERGE_BASELINE_SHA"] = env_baseline_sha
        if baseline_file is not None:
            env["CHECK_MAIN_MERGE_BASELINE_FILE"] = baseline_file
        if event_name is not None:
            env["GITHUB_EVENT_NAME"] = event_name
        if run_id is not None:
            env["GITHUB_RUN_ID"] = run_id
        if deepen_step is not None:
            env["CHECK_MAIN_MERGE_DEEPEN_STEP"] = str(deepen_step)
        if deepen_max_steps is not None:
            env["CHECK_MAIN_MERGE_DEEPEN_MAX_STEPS"] = str(deepen_max_steps)
        if fallback_lookback is not None:
            env["CHECK_MAIN_MERGE_FALLBACK_LOOKBACK"] = str(fallback_lookback)
        env["CHECK_MAIN_MERGE_MAX_ATTEMPTS"] = str(max_attempts)
        env["CHECK_MAIN_MERGE_RETRY_DELAY_SECS"] = "0"
        cmd = [str(MERGE_CHECK_SCRIPT)]
        if checkpoint_workflow is not None:
            cmd.extend(["--checkpoint-workflow", checkpoint_workflow])
        if before_sha is not None:
            cmd.extend(["--before", before_sha])
        if baseline_sha is not None:
            cmd.extend(["--baseline-sha", baseline_sha])
        cmd.append(commit_ref)
        return subprocess.run(
            cmd,
            cwd=repo_dir,
            env=env,
            capture_output=True,
            text=True,
            check=False,
        )

    def test_check_main_merge_commit_allows_squash_commit_with_merged_pr(self) -> None:
        tmpdir, git_env = self._init_git_repo()
        (tmpdir / "b.txt").write_text("squash\n", encoding="utf-8")
        subprocess.run(["git", "add", "b.txt"], cwd=tmpdir, env=git_env, check=True, capture_output=True)
        subprocess.run(
            ["git", "commit", "-m", "feat: squash merged change (#42)"],
            cwd=tmpdir,
            env=git_env,
            check=True,
            capture_output=True,
        )
        head_sha = subprocess.run(
            ["git", "rev-parse", "HEAD"],
            cwd=tmpdir,
            env=git_env,
            check=True,
            capture_output=True,
            text=True,
        ).stdout.strip()

        api_url, requests = self._start_stub_github_api(
            [
                (
                    200,
                    [
                        {
                            "number": 42,
                            "state": "closed",
                            "merged_at": "2026-04-01T12:00:00Z",
                            "base": {"ref": "main"},
                            "html_url": "https://github.com/Kaleaon/Linkpoint-Android/pull/42",
                        }
                    ],
                )
            ]
        )

        result = self._run_merge_check(tmpdir, api_url=api_url)
        self.assertEqual(
            result.returncode,
            0,
            msg=f"Expected exit 0.\nstdout:\n{result.stdout}\nstderr:\n{result.stderr}",
        )
        self.assertIn("is associated with merged PR #42", result.stdout)
        self.assertEqual(len(requests), 1)
        self.assertEqual(
            requests[0]["path"],
            f"/repos/Kaleaon/Linkpoint-Android/commits/{head_sha}/pulls?per_page=100",
        )
        self.assertEqual(requests[0]["authorization"], "Bearer test-readonly-token")
        self.assertEqual(requests[0]["accept"], "application/vnd.github+json")

    def test_check_main_merge_commit_flags_single_parent_direct_push_without_merged_pr(self) -> None:
        tmpdir, git_env = self._init_git_repo()
        (tmpdir / "b.txt").write_text("direct\n", encoding="utf-8")
        subprocess.run(["git", "add", "b.txt"], cwd=tmpdir, env=git_env, check=True, capture_output=True)
        subprocess.run(["git", "commit", "-m", "direct push"], cwd=tmpdir, env=git_env, check=True, capture_output=True)
        head_sha = subprocess.run(
            ["git", "rev-parse", "HEAD"],
            cwd=tmpdir,
            env=git_env,
            check=True,
            capture_output=True,
            text=True,
        ).stdout.strip()

        for label, payload in (
            ("empty_list", []),
            (
                "unmerged_pr",
                [{"number": 7, "state": "closed", "merged_at": None, "base": {"ref": "main"}}],
            ),
            (
                "other_base_branch",
                [
                    {
                        "number": 8,
                        "state": "closed",
                        "merged_at": "2026-04-01T12:00:00Z",
                        "base": {"ref": "develop"},
                    }
                ],
            ),
        ):
            with self.subTest(case=label):
                api_url, requests = self._start_stub_github_api([(200, payload)])
                result = self._run_merge_check(tmpdir, api_url=api_url, max_attempts=2)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn("::error title=Direct push detected on main::", result.stdout)
                self.assertIn(head_sha, result.stdout)
                self.assertIn("direct push", result.stdout)
                self.assertIn("single-parent direct push detected on main", result.stderr)
                self.assertEqual(len(requests), 2)

    def test_check_main_merge_commit_allows_two_parent_merge_commit_without_api_call(self) -> None:
        tmpdir, git_env = self._init_git_repo()

        def git(*args: str) -> None:
            subprocess.run(["git", *args], cwd=tmpdir, env=git_env, check=True, capture_output=True)

        git("checkout", "-b", "feature")
        (tmpdir / "c.txt").write_text("feature\n", encoding="utf-8")
        git("add", "c.txt")
        git("commit", "-m", "feature commit")
        git("checkout", "main")
        git("merge", "--no-ff", "feature", "-m", "Merge pull request #1")

        api_url, requests = self._start_stub_github_api([(500, {"message": "should not be called"})])
        merge_result = self._run_merge_check(tmpdir, api_url=api_url)
        self.assertEqual(
            merge_result.returncode,
            0,
            msg=f"Expected exit 0.\nstdout:\n{merge_result.stdout}\nstderr:\n{merge_result.stderr}",
        )
        self.assertIn("is a merge commit with 2 parents", merge_result.stdout)
        self.assertEqual(requests, [])

    def test_check_main_merge_commit_retries_eventual_consistency_and_transient_api_errors(self) -> None:
        tmpdir, git_env = self._init_git_repo()
        (tmpdir / "b.txt").write_text("squash\n", encoding="utf-8")
        subprocess.run(["git", "add", "b.txt"], cwd=tmpdir, env=git_env, check=True, capture_output=True)
        subprocess.run(["git", "commit", "-m", "squash commit"], cwd=tmpdir, env=git_env, check=True, capture_output=True)

        merged_pr = [
            {
                "number": 99,
                "state": "closed",
                "merged_at": "2026-04-01T12:00:00Z",
                "base": {"ref": "main"},
            }
        ]

        # Eventual consistency: initial empty response followed by merged PR
        api_url, requests = self._start_stub_github_api([(200, []), (200, merged_pr)])
        result = self._run_merge_check(tmpdir, api_url=api_url, max_attempts=3)
        self.assertEqual(result.returncode, 0, msg=result.stderr)
        self.assertIn("merged PR #99", result.stdout)
        self.assertEqual(len(requests), 2)

        # Transient 503 followed by merged PR
        api_url, requests = self._start_stub_github_api(
            [(503, {"message": "Service Unavailable"}), (200, merged_pr)]
        )
        result = self._run_merge_check(tmpdir, api_url=api_url, max_attempts=3)
        self.assertEqual(result.returncode, 0, msg=result.stderr)
        self.assertIn("merged PR #99", result.stdout)
        self.assertEqual(len(requests), 2)

        # Persistent 503 emits distinct API error annotation after bounded retries
        api_url, requests = self._start_stub_github_api([(503, {"message": "Service Unavailable"})])
        result = self._run_merge_check(tmpdir, api_url=api_url, max_attempts=3)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("::error title=GitHub API error verifying PR provenance::", result.stdout)
        self.assertNotIn("::error title=Direct push detected on main::", result.stdout)
        self.assertIn("HTTP 503", result.stderr)
        self.assertEqual(len(requests), 3)

    def test_check_main_merge_commit_verifies_valid_multi_commit_first_parent_range(self) -> None:
        tmpdir, git_env = self._init_git_repo()

        def git(*args: str) -> str:
            return subprocess.run(
                ["git", *args],
                cwd=tmpdir,
                env=git_env,
                check=True,
                capture_output=True,
                text=True,
            ).stdout.strip()

        before_sha = git("rev-parse", "HEAD")

        # 1st pushed commit: squash commit with merged PR #101
        (tmpdir / "b.txt").write_text("squash 1\n", encoding="utf-8")
        git("add", "b.txt")
        git("commit", "-m", "feat: first squash (#101)")
        squash1_sha = git("rev-parse", "HEAD")

        # 2nd pushed commit: 2-parent merge commit with a side-branch commit that has NO PR
        git("checkout", "-b", "feature-side")
        (tmpdir / "side.txt").write_text("side branch\n", encoding="utf-8")
        git("add", "side.txt")
        git("commit", "-m", "side branch commit without PR")
        side_sha = git("rev-parse", "HEAD")
        git("checkout", "main")
        git("merge", "--no-ff", "feature-side", "-m", "Merge pull request #102")
        merge_sha = git("rev-parse", "HEAD")

        # 3rd pushed commit (HEAD): squash commit with merged PR #103
        (tmpdir / "c.txt").write_text("squash 2\n", encoding="utf-8")
        git("add", "c.txt")
        git("commit", "-m", "feat: second squash (#103)")
        squash2_sha = git("rev-parse", "HEAD")

        api_responses = {
            squash1_sha: (
                200,
                [{"number": 101, "state": "closed", "merged_at": "2026-04-01T12:00:00Z", "base": {"ref": "main"}}],
            ),
            squash2_sha: (
                200,
                [{"number": 103, "state": "closed", "merged_at": "2026-04-01T12:05:00Z", "base": {"ref": "main"}}],
            ),
            side_sha: (500, {"message": "side branch commit must not be queried"}),
            merge_sha: (500, {"message": "merge commit must not be queried"}),
        }

        for mode, kwargs in (
            ("cli_before", {"before_sha": before_sha, "commit_ref": squash2_sha}),
            ("env_before", {"env_before_sha": before_sha, "commit_ref": "HEAD"}),
        ):
            with self.subTest(mode=mode):
                api_url, requests = self._start_stub_github_api_by_sha(api_responses)
                result = self._run_merge_check(tmpdir, api_url=api_url, max_attempts=2, **kwargs)
                self.assertEqual(
                    result.returncode,
                    0,
                    msg=f"Expected exit 0.\nstdout:\n{result.stdout}\nstderr:\n{result.stderr}",
                )
                self.assertIn(f"{merge_sha} is a merge commit with 2 parents", result.stdout)
                self.assertIn(f"{squash1_sha} is associated with merged PR #101", result.stdout)
                self.assertIn(f"{squash2_sha} is associated with merged PR #103", result.stdout)
                queried_paths = {req["path"] for req in requests}
                self.assertEqual(
                    queried_paths,
                    {
                        f"/repos/Kaleaon/Linkpoint-Android/commits/{squash1_sha}/pulls?per_page=100",
                        f"/repos/Kaleaon/Linkpoint-Android/commits/{squash2_sha}/pulls?per_page=100",
                    },
                )

    def test_check_main_merge_commit_flags_unauthorized_intermediate_commit_before_valid_head(self) -> None:
        tmpdir, git_env = self._init_git_repo()

        def git(*args: str) -> str:
            return subprocess.run(
                ["git", *args],
                cwd=tmpdir,
                env=git_env,
                check=True,
                capture_output=True,
                text=True,
            ).stdout.strip()

        before_sha = git("rev-parse", "HEAD")

        # Unauthorized intermediate single-parent commit
        (tmpdir / "unauth.txt").write_text("rogue direct push\n", encoding="utf-8")
        git("add", "unauth.txt")
        git("commit", "-m", "unauthorized intermediate commit")
        unauth_sha = git("rev-parse", "HEAD")

        # Valid 2-parent merge commit as HEAD
        git("checkout", "-b", "valid-pr")
        (tmpdir / "valid.txt").write_text("valid pr\n", encoding="utf-8")
        git("add", "valid.txt")
        git("commit", "-m", "valid pr commit")
        git("checkout", "main")
        git("merge", "--no-ff", "valid-pr", "-m", "Merge pull request #200")
        head_sha = git("rev-parse", "HEAD")

        api_url, requests = self._start_stub_github_api_by_sha(
            {
                unauth_sha: (200, []),
                head_sha: (500, {"message": "merge HEAD should not be queried"}),
            }
        )
        result = self._run_merge_check(
            tmpdir,
            before_sha=before_sha,
            commit_ref=head_sha,
            api_url=api_url,
            max_attempts=2,
        )
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("::error title=Direct push detected on main::", result.stdout)
        self.assertIn(unauth_sha, result.stdout)
        self.assertIn("unauthorized intermediate commit", result.stdout)
        self.assertIn("single-parent direct push detected on main", result.stderr)
        self.assertEqual(len(requests), 2)
        self.assertTrue(all(unauth_sha in (req["path"] or "") for req in requests))

    def test_check_main_merge_commit_falls_back_to_head_on_zero_or_empty_before_sha(self) -> None:
        tmpdir, git_env = self._init_git_repo()

        def git(*args: str) -> str:
            return subprocess.run(
                ["git", *args],
                cwd=tmpdir,
                env=git_env,
                check=True,
                capture_output=True,
                text=True,
            ).stdout.strip()

        (tmpdir / "b.txt").write_text("squash\n", encoding="utf-8")
        git("add", "b.txt")
        git("commit", "-m", "feat: initial squash (#55)")
        head_sha = git("rev-parse", "HEAD")

        zero_sha = "0000000000000000000000000000000000000000"
        merged_pr = [
            {
                "number": 55,
                "state": "closed",
                "merged_at": "2026-04-01T12:00:00Z",
                "base": {"ref": "main"},
            }
        ]

        for label, kwargs in (
            ("cli_zero_sha", {"before_sha": zero_sha}),
            ("cli_empty_sha", {"before_sha": ""}),
            ("env_zero_sha", {"env_before_sha": zero_sha}),
            ("env_empty_sha", {"env_before_sha": ""}),
        ):
            with self.subTest(case=label):
                api_url, requests = self._start_stub_github_api_by_sha({head_sha: (200, merged_pr)})
                result = self._run_merge_check(tmpdir, api_url=api_url, max_attempts=2, **kwargs)
                self.assertEqual(
                    result.returncode,
                    0,
                    msg=f"Expected exit 0 for {label}.\nstdout:\n{result.stdout}\nstderr:\n{result.stderr}",
                )
                self.assertIn("merged PR #55", result.stdout)
                self.assertEqual(len(requests), 1)

    def test_check_main_merge_commit_fails_explicitly_when_before_sha_missing_from_history(self) -> None:
        tmpdir, git_env = self._init_git_repo()

        def git(*args: str) -> str:
            return subprocess.run(
                ["git", *args],
                cwd=tmpdir,
                env=git_env,
                check=True,
                capture_output=True,
                text=True,
            ).stdout.strip()

        # Make HEAD a valid 2-parent merge commit to ensure missing before_sha does NOT silently pass on HEAD
        git("checkout", "-b", "feature")
        (tmpdir / "c.txt").write_text("feature\n", encoding="utf-8")
        git("add", "c.txt")
        git("commit", "-m", "feature commit")
        git("checkout", "main")
        git("merge", "--no-ff", "feature", "-m", "Merge pull request #77")

        missing_sha = "deadbeefdeadbeefdeadbeefdeadbeefdeadbeef"
        api_url, requests = self._start_stub_github_api([(500, {"message": "should not be called"})])
        result = self._run_merge_check(
            tmpdir,
            before_sha=missing_sha,
            commit_ref="HEAD",
            api_url=api_url,
            max_attempts=2,
        )
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("::error title=Missing base commit for main push verification::", result.stdout)
        self.assertIn(missing_sha, result.stdout)
        self.assertIn(missing_sha, result.stderr)
        self.assertEqual(requests, [])

    def test_check_main_merge_commit_checkpoint_audits_superseded_runs_and_catches_direct_push(self) -> None:
        tmpdir, git_env = self._init_git_repo()

        def git(*args: str) -> str:
            return subprocess.run(
                ["git", *args],
                cwd=tmpdir,
                env=git_env,
                check=True,
                capture_output=True,
                text=True,
            ).stdout.strip()

        checkpoint_sha = git("rev-parse", "HEAD")

        # Commit from a superseded (cancelled) guardrail run
        (tmpdir / "superseded.txt").write_text("superseded\n", encoding="utf-8")
        git("add", "superseded.txt")
        git("commit", "-m", "feat: superseded commit (#201)")
        superseded_sha = git("rev-parse", "HEAD")

        # Subsequent merge commit (the surviving run's GITHUB_EVENT_BEFORE is merge_sha)
        git("checkout", "-b", "merge-pr-202")
        (tmpdir / "merge.txt").write_text("merge\n", encoding="utf-8")
        git("add", "merge.txt")
        git("commit", "-m", "pr 202 commit")
        git("checkout", "main")
        git("merge", "--no-ff", "merge-pr-202", "-m", "Merge pull request #202")
        merge_sha = git("rev-parse", "HEAD")

        # Latest HEAD commit
        (tmpdir / "head.txt").write_text("head\n", encoding="utf-8")
        git("add", "head.txt")
        git("commit", "-m", "feat: surviving head (#203)")
        head_sha = git("rev-parse", "HEAD")

        workflow_runs_payload = {
            "workflow_runs": [
                {
                    "id": 999,
                    "head_sha": head_sha,
                    "head_branch": "main",
                    "event": "push",
                    "conclusion": "success",
                },
                {
                    "id": 998,
                    "head_sha": checkpoint_sha,
                    "head_branch": "main",
                    "event": "push",
                    "conclusion": "success",
                },
            ]
        }

        # Case 1: All commits from checkpoint_sha..head_sha are valid (including superseded_sha)
        api_url, requests = self._start_stub_github_api_by_sha(
            {
                superseded_sha: (
                    200,
                    [{"number": 201, "state": "closed", "merged_at": "2026-04-01T12:00:00Z", "base": {"ref": "main"}}],
                ),
                head_sha: (
                    200,
                    [{"number": 203, "state": "closed", "merged_at": "2026-04-01T12:05:00Z", "base": {"ref": "main"}}],
                ),
                merge_sha: (500, {"message": "merge commit must not be queried"}),
            },
            workflow_runs_response=(200, workflow_runs_payload),
        )
        result = self._run_merge_check(
            tmpdir,
            checkpoint_workflow="main-push-guardrail.yml",
            before_sha=merge_sha,
            event_name="push",
            run_id="999",
            commit_ref=head_sha,
            api_url=api_url,
            max_attempts=2,
        )
        self.assertEqual(
            result.returncode,
            0,
            msg=f"Expected exit 0.\nstdout:\n{result.stdout}\nstderr:\n{result.stderr}",
        )
        self.assertIn(f"Resolved last successful 'main-push-guardrail.yml' checkpoint SHA: {checkpoint_sha}", result.stdout)
        self.assertIn(f"{superseded_sha} is associated with merged PR #201", result.stdout)
        self.assertIn(f"{head_sha} is associated with merged PR #203", result.stdout)
        self.assertTrue(
            any(
                "/actions/workflows/main-push-guardrail.yml/runs?branch=main&event=push&status=success&per_page=20"
                in (req["path"] or "")
                for req in requests
            )
        )

        # Case 2: Superseded commit was an unauthorized direct push (no merged PR) -> caught even though before_sha is newer
        api_url, _ = self._start_stub_github_api_by_sha(
            {
                superseded_sha: (200, []),
                head_sha: (
                    200,
                    [{"number": 203, "state": "closed", "merged_at": "2026-04-01T12:05:00Z", "base": {"ref": "main"}}],
                ),
            },
            workflow_runs_response=(200, workflow_runs_payload),
        )
        result = self._run_merge_check(
            tmpdir,
            checkpoint_workflow="main-push-guardrail.yml",
            before_sha=merge_sha,
            event_name="push",
            run_id="999",
            commit_ref=head_sha,
            api_url=api_url,
            max_attempts=2,
        )
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("::error title=Direct push detected on main::", result.stdout)
        self.assertIn(superseded_sha, result.stdout)

    def test_check_main_merge_commit_checkpoint_fallbacks_for_first_run_dispatch_and_api_error(self) -> None:
        tmpdir, git_env = self._init_git_repo()

        def git(*args: str) -> str:
            return subprocess.run(
                ["git", *args],
                cwd=tmpdir,
                env=git_env,
                check=True,
                capture_output=True,
                text=True,
            ).stdout.strip()

        base_sha = git("rev-parse", "HEAD")
        (tmpdir / "first.txt").write_text("first\n", encoding="utf-8")
        git("add", "first.txt")
        git("commit", "-m", "feat: first (#301)")
        first_sha = git("rev-parse", "HEAD")

        (tmpdir / "second.txt").write_text("second\n", encoding="utf-8")
        git("add", "second.txt")
        git("commit", "-m", "feat: second (#302)")
        head_sha = git("rev-parse", "HEAD")

        pr_responses = {
            first_sha: (
                200,
                [{"number": 301, "state": "closed", "merged_at": "2026-04-01T12:00:00Z", "base": {"ref": "main"}}],
            ),
            head_sha: (
                200,
                [{"number": 302, "state": "closed", "merged_at": "2026-04-01T12:05:00Z", "base": {"ref": "main"}}],
            ),
        }

        # Case 1: First run (no prior successful workflow runs) -> falls back to GITHUB_EVENT_BEFORE
        api_url, requests = self._start_stub_github_api_by_sha(
            pr_responses,
            workflow_runs_response=(200, {"workflow_runs": []}),
        )
        result = self._run_merge_check(
            tmpdir,
            checkpoint_workflow="main-push-guardrail.yml",
            before_sha=base_sha,
            event_name="push",
            api_url=api_url,
            max_attempts=2,
        )
        self.assertEqual(result.returncode, 0, msg=f"stdout:\n{result.stdout}\nstderr:\n{result.stderr}")
        self.assertIn("No prior successful push run found", result.stdout)
        self.assertIn("merged PR #301", result.stdout)
        self.assertIn("merged PR #302", result.stdout)

        # Case 2: workflow_dispatch skips checkpoint API and audits HEAD when before is empty
        api_url, requests = self._start_stub_github_api_by_sha(
            {head_sha: pr_responses[head_sha]},
            workflow_runs_response=(500, {"message": "workflow_dispatch must not query checkpoint API"}),
        )
        result = self._run_merge_check(
            tmpdir,
            checkpoint_workflow="main-push-guardrail.yml",
            before_sha="",
            event_name="workflow_dispatch",
            api_url=api_url,
            max_attempts=2,
        )
        self.assertEqual(result.returncode, 0, msg=f"stdout:\n{result.stdout}\nstderr:\n{result.stderr}")
        self.assertIn("workflow_dispatch event detected; skipping checkpoint lookup", result.stdout)
        self.assertFalse(any("/actions/workflows/" in (req["path"] or "") for req in requests))

        # Case 3: Persistent 503 on checkpoint API with before_sha set -> warns and falls back to before_sha
        api_url, _ = self._start_stub_github_api_by_sha(
            pr_responses,
            workflow_runs_response=(503, {"message": "Service Unavailable"}),
        )
        result = self._run_merge_check(
            tmpdir,
            checkpoint_workflow="main-push-guardrail.yml",
            before_sha=base_sha,
            event_name="push",
            api_url=api_url,
            max_attempts=2,
        )
        self.assertEqual(result.returncode, 0, msg=f"stdout:\n{result.stdout}\nstderr:\n{result.stderr}")
        self.assertIn("::warning title=Guardrail checkpoint lookup failed::", result.stdout)
        self.assertIn("merged PR #301", result.stdout)
        self.assertIn("merged PR #302", result.stdout)

        # Case 4: Persistent 503 on checkpoint API with empty before_sha -> bounded first-parent lookback catches rogue commit
        api_url, _ = self._start_stub_github_api_by_sha(
            {
                head_sha: pr_responses[head_sha],
                first_sha: (200, []),
            },
            workflow_runs_response=(503, {"message": "Service Unavailable"}),
        )
        result = self._run_merge_check(
            tmpdir,
            checkpoint_workflow="main-push-guardrail.yml",
            before_sha="",
            event_name="push",
            fallback_lookback=2,
            api_url=api_url,
            max_attempts=2,
        )
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("Auditing bounded first-parent fallback window of up to 2 commit(s)", result.stdout)
        self.assertIn("::error title=Direct push detected on main::", result.stdout)
        self.assertIn(first_sha, result.stdout)

    def test_check_main_merge_commit_deepens_shallow_clone_to_reach_older_checkpoint(self) -> None:
        origin_dir, git_env = self._init_git_repo()

        def git_origin(*args: str) -> str:
            return subprocess.run(
                ["git", *args],
                cwd=origin_dir,
                env=git_env,
                check=True,
                capture_output=True,
                text=True,
            ).stdout.strip()

        checkpoint_sha = git_origin("rev-parse", "HEAD")
        commit_shas: list[str] = []
        for idx in range(1, 6):
            (origin_dir / f"f{idx}.txt").write_text(f"commit {idx}\n", encoding="utf-8")
            git_origin("add", f"f{idx}.txt")
            git_origin("commit", "-m", f"feat: commit {idx} (#{400 + idx})")
            commit_shas.append(git_origin("rev-parse", "HEAD"))

        shallow_parent = Path(self.enterContext(tempfile.TemporaryDirectory()))
        shallow_dir = shallow_parent / "shallow-clone"
        subprocess.run(
            ["git", "clone", "--depth=2", f"file://{origin_dir}", str(shallow_dir)],
            env=git_env,
            check=True,
            capture_output=True,
            text=True,
        )

        # Confirm checkpoint_sha is initially absent from the depth=2 shallow clone
        cat_check = subprocess.run(
            ["git", "cat-file", "-e", f"{checkpoint_sha}^{{commit}}"],
            cwd=shallow_dir,
            env=git_env,
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertNotEqual(cat_check.returncode, 0, "Checkpoint should not exist before deepening")

        pr_responses = {
            sha: (
                200,
                [{"number": 401 + idx, "state": "closed", "merged_at": "2026-04-01T12:00:00Z", "base": {"ref": "main"}}],
            )
            for idx, sha in enumerate(commit_shas)
        }
        workflow_runs_payload = {
            "workflow_runs": [
                {
                    "id": 500,
                    "head_sha": checkpoint_sha,
                    "head_branch": "main",
                    "event": "push",
                    "conclusion": "success",
                }
            ]
        }

        api_url, _ = self._start_stub_github_api_by_sha(
            pr_responses,
            workflow_runs_response=(200, workflow_runs_payload),
        )
        result = self._run_merge_check(
            shallow_dir,
            checkpoint_workflow="main-push-guardrail.yml",
            before_sha=commit_shas[-2],
            event_name="push",
            deepen_step=2,
            deepen_max_steps=5,
            api_url=api_url,
            max_attempts=2,
        )
        self.assertEqual(
            result.returncode,
            0,
            msg=f"Expected exit 0 after deepening.\nstdout:\n{result.stdout}\nstderr:\n{result.stderr}",
        )
        self.assertIn("Deepened shallow history", result.stdout)
        for idx, sha in enumerate(commit_shas):
            self.assertIn(f"{sha} is associated with merged PR #{401 + idx}", result.stdout)

    def test_check_main_merge_commit_fails_loudly_when_checkpoint_is_not_ancestor_of_head(self) -> None:
        tmpdir, git_env = self._init_git_repo()

        def git(*args: str) -> str:
            return subprocess.run(
                ["git", *args],
                cwd=tmpdir,
                env=git_env,
                check=True,
                capture_output=True,
                text=True,
            ).stdout.strip()

        # Create a diverged commit on an alternate branch (simulating history rewrite)
        git("checkout", "-b", "rewritten-history")
        (tmpdir / "old.txt").write_text("rewritten\n", encoding="utf-8")
        git("add", "old.txt")
        git("commit", "-m", "old rewritten commit")
        diverged_checkpoint_sha = git("rev-parse", "HEAD")

        # Advance main on a separate commit (valid 2-parent merge so HEAD alone would pass)
        git("checkout", "main")
        git("checkout", "-b", "feature-valid")
        (tmpdir / "new.txt").write_text("new\n", encoding="utf-8")
        git("add", "new.txt")
        git("commit", "-m", "valid pr commit")
        git("checkout", "main")
        git("merge", "--no-ff", "feature-valid", "-m", "Merge pull request #501")

        api_url, requests = self._start_stub_github_api_by_sha(
            {},
            workflow_runs_response=(
                200,
                {
                    "workflow_runs": [
                        {
                            "id": 700,
                            "head_sha": diverged_checkpoint_sha,
                            "head_branch": "main",
                            "event": "push",
                            "conclusion": "success",
                        }
                    ]
                },
            ),
        )
        result = self._run_merge_check(
            tmpdir,
            checkpoint_workflow="main-push-guardrail.yml",
            event_name="push",
            api_url=api_url,
            max_attempts=2,
        )
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("::error title=Base commit is not an ancestor of target commit::", result.stdout)
        self.assertIn(diverged_checkpoint_sha, result.stdout)
        self.assertFalse(any("/pulls" in (req["path"] or "") for req in requests))

    def test_workflow_triggers_and_permissions_contracts(self) -> None:
        ci_text = (REPO_ROOT / ".github/workflows/ci.yml").read_text(encoding="utf-8")
        self.assertIn("pull_request:", ci_text)
        self.assertIn("merge_group:", ci_text)
        self.assertIn("workflow_dispatch:", ci_text)

        self.assertFalse(
            (REPO_ROOT / ".github/workflows/ruleset-audit.yml").exists(),
            "Duplicate ruleset-audit.yml workflow should be removed",
        )

        drift_text = (REPO_ROOT / ".github/workflows/ruleset-drift-check.yml").read_text(
            encoding="utf-8"
        )
        self.assertIn("schedule:", drift_text)
        self.assertIn("cron: '0 */6 * * *'", drift_text)
        self.assertIn("push:", drift_text)
        self.assertIn("- main", drift_text)
        self.assertIn("workflow_dispatch:", drift_text)
        self.assertEqual(
            drift_text.count("./tools/ci/apply_main_ruleset.sh --dry-run"),
            1,
            "ruleset-drift-check.yml must run --dry-run exactly once",
        )
        self.assertIn(
            'apply_main_ruleset.sh --repo "${GITHUB_REPOSITORY}" --verify-effective',
            drift_text,
        )
        self.assertIn(
            'apply_main_ruleset.sh --repo "${GITHUB_REPOSITORY}" --verify',
            drift_text,
        )
        self.assertIn("RULESET_AUDIT_TOKEN: ${{ secrets.RULESET_AUDIT_TOKEN }}", drift_text)
        self.assertNotIn("secrets.RULESET_AUDIT_TOKEN || github.token", drift_text)
        self.assertNotIn("secrets.RULESET_AUDIT_TOKEN || secrets.GITHUB_TOKEN", drift_text)
        self.assertIn("bypass_actors", drift_text)
        self.assertIn("delete_branch_on_merge", drift_text)
        self.assertIn("contents: read", drift_text)
        self.assertNotIn("contents: write", drift_text)

        for wf_path in sorted((REPO_ROOT / ".github/workflows").glob("*.yml")):
            if wf_path.name == "ruleset-drift-check.yml":
                continue
            wf_text = wf_path.read_text(encoding="utf-8")
            self.assertNotIn(
                "RULESET_AUDIT_TOKEN",
                wf_text,
                f"{wf_path.name} must not reference RULESET_AUDIT_TOKEN",
            )

        push_guard_text = (REPO_ROOT / ".github/workflows/main-push-guardrail.yml").read_text(
            encoding="utf-8"
        )
        self.assertIn("push:", push_guard_text)
        self.assertIn("- main", push_guard_text)
        self.assertIn("actions: read", push_guard_text)
        self.assertIn("contents: read", push_guard_text)
        self.assertIn("pull-requests: read", push_guard_text)
        self.assertNotIn("actions: write", push_guard_text)
        self.assertNotIn("contents: write", push_guard_text)
        self.assertNotIn("pull-requests: write", push_guard_text)
        self.assertIn("concurrency:", push_guard_text)
        self.assertIn("main-push-guardrail-${{ github.ref }}-${{ github.sha }}", push_guard_text)
        self.assertIn("cancel-in-progress: true", push_guard_text)
        self.assertIn("fetch-depth: 50", push_guard_text)
        self.assertNotIn("fetch-depth: 0", push_guard_text)
        self.assertNotIn("fetch-depth: 2", push_guard_text)
        self.assertIn("GITHUB_TOKEN: ${{ secrets.GITHUB_TOKEN }}", push_guard_text)
        self.assertIn("GITHUB_REPOSITORY: ${{ github.repository }}", push_guard_text)
        self.assertIn("GITHUB_EVENT_NAME: ${{ github.event_name }}", push_guard_text)
        self.assertIn("GITHUB_RUN_ID: ${{ github.run_id }}", push_guard_text)
        self.assertIn("github.event.before", push_guard_text)
        self.assertIn("github.sha", push_guard_text)
        self.assertIn("check_main_merge_commit.sh", push_guard_text)
        self.assertIn('--before "${GITHUB_EVENT_BEFORE:-}"', push_guard_text)
        self.assertNotIn("check_repo_guardrails.sh", push_guard_text)
        self.assertNotIn("python3 -m unittest discover -s tools/ci", push_guard_text)

        # Verify concurrency cancellation and push path filtering via parsed YAML
        parsed_workflows = json.loads(
            subprocess.run(
                [
                    "ruby",
                    "-ryaml",
                    "-rjson",
                    "-e",
                    (
                        'drift = YAML.safe_load(File.read(ARGV[0], encoding: "UTF-8"), permitted_classes: [Symbol], aliases: true); '
                        'drift_on = drift.key?("on") ? drift["on"] : drift[true]; '
                        'guard = YAML.safe_load(File.read(ARGV[1], encoding: "UTF-8"), permitted_classes: [Symbol], aliases: true); '
                        'puts JSON.generate({'
                        '  "drift_cancel" => drift.dig("concurrency", "cancel-in-progress"),'
                        '  "drift_push_paths" => drift_on.dig("push", "paths"),'
                        '  "guard_group" => guard.dig("concurrency", "group"),'
                        '  "guard_cancel" => guard.dig("concurrency", "cancel-in-progress"),'
                        '  "guard_permissions" => guard["permissions"],'
                        '  "guard_job_permissions" => guard.dig("jobs", "main-push-guardrail", "permissions"),'
                        '  "guard_step_count" => (guard.dig("jobs", "main-push-guardrail", "steps") || []).length,'
                        '  "guard_verify_run" => ((guard.dig("jobs", "main-push-guardrail", "steps") || []).find { |s| s["name"].to_s.include?("Verify pull request provenance") } || {})["run"]'
                        '})'
                    ),
                    str(REPO_ROOT / ".github/workflows/ruleset-drift-check.yml"),
                    str(REPO_ROOT / ".github/workflows/main-push-guardrail.yml"),
                ],
                capture_output=True,
                text=True,
                check=True,
            ).stdout
        )
        self.assertIs(
            parsed_workflows["drift_cancel"],
            True,
            "ruleset-drift-check.yml must set concurrency.cancel-in-progress: true",
        )
        self.assertEqual(
            parsed_workflows["drift_push_paths"],
            [
                ".github/rulesets/**",
                "tools/ci/apply_main_ruleset.sh",
                ".github/workflows/ruleset-drift-check.yml",
            ],
            "ruleset-drift-check.yml must path-filter push triggers to ruleset files",
        )
        self.assertEqual(
            parsed_workflows["guard_group"],
            "main-push-guardrail-${{ github.ref }}-${{ github.sha }}",
            "main-push-guardrail.yml must scope concurrency group to github.ref and github.sha",
        )
        self.assertIs(
            parsed_workflows["guard_cancel"],
            True,
            "main-push-guardrail.yml must set concurrency.cancel-in-progress: true",
        )
        verify_run = parsed_workflows["guard_verify_run"] or ""
        self.assertIn("\nelse\n", verify_run)
        push_branch_script = verify_run.split("\nelse\n", 1)[1]
        self.assertNotIn(
            "--checkpoint-workflow",
            push_branch_script,
            "main-push-guardrail.yml push branch must not pass --checkpoint-workflow",
        )
        self.assertIn('--before "${GITHUB_EVENT_BEFORE:-}"', push_branch_script)
        self.assertIn('"${TARGET_COMMIT:-HEAD}"', push_branch_script)
        expected_guard_perms = {
            "actions": "read",
            "contents": "read",
            "pull-requests": "read",
        }
        self.assertEqual(parsed_workflows["guard_permissions"], expected_guard_perms)
        self.assertEqual(parsed_workflows["guard_job_permissions"], expected_guard_perms)
        self.assertEqual(
            parsed_workflows["guard_step_count"],
            2,
            "main-push-guardrail.yml must only run checkout + provenance verification",
        )

    def test_drift_workflow_optional_admin_step_behavior(self) -> None:
        wf_path = REPO_ROOT / ".github/workflows/ruleset-drift-check.yml"
        ruby_extract = subprocess.run(
            [
                "ruby",
                "-ryaml",
                "-rjson",
                "-e",
                (
                    'wf = YAML.safe_load(File.read(ARGV[0], encoding: "UTF-8"), permitted_classes: [Symbol], aliases: true); '
                    'step = wf.dig("jobs", "verify-main-ruleset", "steps").find { |s| s["name"].to_s.include?("optional admin check") }; '
                    'puts JSON.generate(step || {})'
                ),
                str(wf_path),
            ],
            capture_output=True,
            text=True,
            check=True,
        )
        step = json.loads(ruby_extract.stdout)
        self.assertIn("run", step, "Optional admin verification step must exist in ruleset-drift-check.yml")
        self.assertEqual(
            step.get("env", {}).get("RULESET_AUDIT_TOKEN"),
            "${{ secrets.RULESET_AUDIT_TOKEN }}",
        )
        script = step["run"]

        # Case 1: RULESET_AUDIT_TOKEN unset -> skips cleanly and writes notice to GITHUB_STEP_SUMMARY
        tmpdir = Path(self.enterContext(tempfile.TemporaryDirectory()))
        summary_file = tmpdir / "summary_unset.md"
        runner_temp = tmpdir / "runner_temp"
        runner_temp.mkdir()
        fake_repo = tmpdir / "repo"
        fake_ci = fake_repo / "tools/ci"
        fake_ci.mkdir(parents=True)
        invocations_log = tmpdir / "invocations.log"
        fake_apply = fake_ci / "apply_main_ruleset.sh"
        fake_apply.write_text(
            "#!/usr/bin/env bash\n"
            "set -euo pipefail\n"
            f'printf "ARGS=%s|GH_TOKEN=%s|GITHUB_TOKEN=%s\\n" "$*" "${{GH_TOKEN:-}}" "${{GITHUB_TOKEN:-}}" >> "{invocations_log}"\n',
            encoding="utf-8",
        )
        fake_apply.chmod(fake_apply.stat().st_mode | stat.S_IXUSR)

        env_unset = os.environ.copy()
        env_unset.pop("RULESET_AUDIT_TOKEN", None)
        env_unset["GITHUB_TOKEN"] = "read-only-default-token"
        env_unset["GITHUB_REPOSITORY"] = "Kaleaon/Linkpoint-Android"
        env_unset["GITHUB_STEP_SUMMARY"] = str(summary_file)
        env_unset["RUNNER_TEMP"] = str(runner_temp)

        res_unset = subprocess.run(
            ["bash", "-c", script],
            cwd=fake_repo,
            env=env_unset,
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(res_unset.returncode, 0, msg=f"stdout:\n{res_unset.stdout}\nstderr:\n{res_unset.stderr}")
        self.assertFalse(invocations_log.exists(), "--verify must not run when RULESET_AUDIT_TOKEN is unset")
        summary_text = summary_file.read_text(encoding="utf-8")
        self.assertIn("RULESET_AUDIT_TOKEN", summary_text)
        self.assertIn("bypass_actors", summary_text)
        self.assertIn("delete_branch_on_merge", summary_text)

        # Case 2: RULESET_AUDIT_TOKEN set -> runs --verify with GH_TOKEN=admin-token and GITHUB_TOKEN unset
        summary_set = tmpdir / "summary_set.md"
        env_set = env_unset.copy()
        env_set["RULESET_AUDIT_TOKEN"] = "admin-audit-secret"
        env_set["GITHUB_STEP_SUMMARY"] = str(summary_set)

        res_set = subprocess.run(
            ["bash", "-c", script],
            cwd=fake_repo,
            env=env_set,
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(res_set.returncode, 0, msg=f"stdout:\n{res_set.stdout}\nstderr:\n{res_set.stderr}")
        self.assertTrue(invocations_log.exists(), "--verify must run when RULESET_AUDIT_TOKEN is set")
        logged = invocations_log.read_text(encoding="utf-8")
        self.assertIn("ARGS=--repo Kaleaon/Linkpoint-Android --verify", logged)
        self.assertIn("GH_TOKEN=admin-audit-secret", logged)
        self.assertIn("GITHUB_TOKEN=\n", logged)
        self.assertIn("Full Admin Ruleset Verification Passed", summary_set.read_text(encoding="utf-8"))

    def test_ruleset_sync_workflow_contracts(self) -> None:
        sync_text = (REPO_ROOT / ".github/workflows/ruleset-sync.yml").read_text(encoding="utf-8")
        self.assertIn("workflow_dispatch:", sync_text)
        self.assertIn("default: true", sync_text)
        self.assertIn("type: choice", sync_text)
        self.assertIn("default: phase2", sync_text)
        self.assertIn("- phase1", sync_text)
        self.assertIn("- phase2", sync_text)
        self.assertIn("RULESET_PHASE: ${{ inputs.phase || 'phase2' }}", sync_text)
        self.assertIn("contents: read", sync_text)
        self.assertNotIn("contents: write", sync_text)
        self.assertIn("github.ref == 'refs/heads/main'", sync_text)
        self.assertIn("inputs.dry_run == false", sync_text)
        self.assertIn("environment: ruleset-admin", sync_text)
        self.assertIn("RULESET_ADMIN_TOKEN: ${{ secrets.RULESET_ADMIN_TOKEN }}", sync_text)
        self.assertNotIn("RULESET_AUDIT_TOKEN", sync_text)
        self.assertNotIn("secrets.RULESET_ADMIN_TOKEN || github.token", sync_text)
        self.assertNotIn("secrets.RULESET_ADMIN_TOKEN || secrets.GITHUB_TOKEN", sync_text)

    def test_ruleset_sync_apply_step_behavior(self) -> None:
        wf_path = REPO_ROOT / ".github/workflows/ruleset-sync.yml"
        ruby_extract = subprocess.run(
            [
                "ruby",
                "-ryaml",
                "-rjson",
                "-e",
                (
                    'wf = YAML.safe_load(File.read(ARGV[0], encoding: "UTF-8"), permitted_classes: [Symbol], aliases: true); '
                    'step = wf.dig("jobs", "apply-rulesets", "steps").find { |s| s["name"].to_s.include?("Apply and verify live rulesets") }; '
                    'puts JSON.generate(step || {})'
                ),
                str(wf_path),
            ],
            capture_output=True,
            text=True,
            check=True,
        )
        step = json.loads(ruby_extract.stdout)
        self.assertIn("run", step, "Apply and verify step must exist in ruleset-sync.yml")
        self.assertEqual(
            step.get("env", {}).get("RULESET_ADMIN_TOKEN"),
            "${{ secrets.RULESET_ADMIN_TOKEN }}",
        )
        self.assertEqual(
            step.get("env", {}).get("RULESET_PHASE"),
            "${{ inputs.phase || 'phase2' }}",
        )
        script = step["run"]

        tmpdir = Path(self.enterContext(tempfile.TemporaryDirectory()))
        runner_temp = tmpdir / "runner_temp"
        runner_temp.mkdir()
        fake_repo = tmpdir / "repo"
        fake_ci = fake_repo / "tools/ci"
        fake_ci.mkdir(parents=True)
        invocations_log = tmpdir / "invocations.log"
        fake_apply = fake_ci / "apply_main_ruleset.sh"
        fake_apply.write_text(
            "#!/usr/bin/env bash\n"
            "set -euo pipefail\n"
            f'printf "ARGS=%s|GH_TOKEN=%s|GITHUB_TOKEN=%s\\n" "$*" "${{GH_TOKEN:-}}" "${{GITHUB_TOKEN:-}}" >> "{invocations_log}"\n',
            encoding="utf-8",
        )
        fake_apply.chmod(fake_apply.stat().st_mode | stat.S_IXUSR)

        # Case 1: RULESET_ADMIN_TOKEN unset -> fails closed without invoking apply_main_ruleset.sh
        summary_unset = tmpdir / "summary_unset.md"
        env_unset = os.environ.copy()
        env_unset.pop("RULESET_ADMIN_TOKEN", None)
        env_unset.pop("RULESET_PHASE", None)
        env_unset["GITHUB_TOKEN"] = "read-only-default-token"
        env_unset["GITHUB_REPOSITORY"] = "Kaleaon/Linkpoint-Android"
        env_unset["GITHUB_STEP_SUMMARY"] = str(summary_unset)
        env_unset["RUNNER_TEMP"] = str(runner_temp)

        res_unset = subprocess.run(
            ["bash", "-c", script],
            cwd=fake_repo,
            env=env_unset,
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertNotEqual(res_unset.returncode, 0)
        self.assertFalse(invocations_log.exists(), "apply_main_ruleset.sh must not run when RULESET_ADMIN_TOKEN is unset")
        self.assertIn("Missing RULESET_ADMIN_TOKEN", res_unset.stdout)
        self.assertIn("RULESET_ADMIN_TOKEN", summary_unset.read_text(encoding="utf-8"))

        # Case 2: RULESET_ADMIN_TOKEN set (default phase2) -> runs apply then --verify with --phase phase2
        summary_set = tmpdir / "summary_set.md"
        env_set = env_unset.copy()
        env_set["RULESET_ADMIN_TOKEN"] = "admin-sync-secret"
        env_set["GITHUB_STEP_SUMMARY"] = str(summary_set)

        res_set = subprocess.run(
            ["bash", "-c", script],
            cwd=fake_repo,
            env=env_set,
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(res_set.returncode, 0, msg=f"stdout:\n{res_set.stdout}\nstderr:\n{res_set.stderr}")
        self.assertTrue(invocations_log.exists())
        lines = invocations_log.read_text(encoding="utf-8").splitlines()
        self.assertEqual(
            lines,
            [
                "ARGS=--repo Kaleaon/Linkpoint-Android --phase phase2|GH_TOKEN=admin-sync-secret|GITHUB_TOKEN=",
                "ARGS=--repo Kaleaon/Linkpoint-Android --phase phase2 --verify|GH_TOKEN=admin-sync-secret|GITHUB_TOKEN=",
            ],
        )
        self.assertIn("Ruleset Sync Applied & Verified (phase2)", summary_set.read_text(encoding="utf-8"))

        # Case 3: RULESET_PHASE=phase1 -> runs apply then --verify with --phase phase1 and notes phase2 follow-up
        invocations_log.unlink()
        summary_p1 = tmpdir / "summary_p1.md"
        env_p1 = env_set.copy()
        env_p1["RULESET_PHASE"] = "phase1"
        env_p1["GITHUB_STEP_SUMMARY"] = str(summary_p1)

        res_p1 = subprocess.run(
            ["bash", "-c", script],
            cwd=fake_repo,
            env=env_p1,
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(res_p1.returncode, 0, msg=f"stdout:\n{res_p1.stdout}\nstderr:\n{res_p1.stderr}")
        lines_p1 = invocations_log.read_text(encoding="utf-8").splitlines()
        self.assertEqual(
            lines_p1,
            [
                "ARGS=--repo Kaleaon/Linkpoint-Android --phase phase1|GH_TOKEN=admin-sync-secret|GITHUB_TOKEN=",
                "ARGS=--repo Kaleaon/Linkpoint-Android --phase phase1 --verify|GH_TOKEN=admin-sync-secret|GITHUB_TOKEN=",
            ],
        )
        summary_p1_text = summary_p1.read_text(encoding="utf-8")
        self.assertIn("Ruleset Sync Applied & Verified (phase1)", summary_p1_text)
        self.assertIn("phase=phase2", summary_p1_text)

        # Case 4: Invalid RULESET_PHASE -> fails closed without invoking apply_main_ruleset.sh
        invocations_log.unlink()
        env_bad = env_set.copy()
        env_bad["RULESET_PHASE"] = "invalid-phase"
        res_bad = subprocess.run(
            ["bash", "-c", script],
            cwd=fake_repo,
            env=env_bad,
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertNotEqual(res_bad.returncode, 0)
        self.assertFalse(invocations_log.exists(), "apply_main_ruleset.sh must not run for invalid phase")
        self.assertIn("Invalid rollout phase", res_bad.stdout)

    def test_check_main_merge_commit_baseline_override_selects_newer_descendant_and_catches_new_direct_push(
        self,
    ) -> None:
        tmpdir, git_env = self._init_git_repo()

        def git(*args: str) -> str:
            return subprocess.run(
                ["git", *args],
                cwd=tmpdir,
                env=git_env,
                check=True,
                capture_output=True,
                text=True,
            ).stdout.strip()

        old_checkpoint_sha = git("rev-parse", "HEAD")

        # Historical unauthorized direct push (pinned behind old_checkpoint_sha)
        (tmpdir / "hist.txt").write_text("historical direct push\n", encoding="utf-8")
        git("add", "hist.txt")
        git("commit", "-m", "historical direct push without PR")
        historical_violation_sha = git("rev-parse", "HEAD")

        # Clean 2-parent PR merge commit after the acknowledged historical violation
        git("checkout", "-b", "clean-pr-1")
        (tmpdir / "clean1.txt").write_text("clean 1\n", encoding="utf-8")
        git("add", "clean1.txt")
        git("commit", "-m", "clean pr 1 commit")
        git("checkout", "main")
        git("merge", "--no-ff", "clean-pr-1", "-m", "Merge pull request #601")
        clean_merge_sha = git("rev-parse", "HEAD")

        old_checkpoint_payload = {
            "workflow_runs": [
                {
                    "id": 801,
                    "head_sha": old_checkpoint_sha,
                    "head_branch": "main",
                    "event": "push",
                    "conclusion": "success",
                    "created_at": "2026-12-16T00:00:00Z",
                }
            ]
        }

        # Case 1: Baseline override via CLI, env var, and checked-in JSON advances past historical_violation_sha
        for mode in ("cli", "env", "file"):
            with self.subTest(mode=mode):
                baseline_json_path = tmpdir / ".github" / "main-push-guardrail-baseline.json"
                if baseline_json_path.exists():
                    baseline_json_path.unlink()

                api_url, requests = self._start_stub_github_api_by_sha(
                    {
                        historical_violation_sha: (200, []),
                        clean_merge_sha: (500, {"message": "merge commit must not be queried"}),
                    },
                    workflow_runs_response=(200, old_checkpoint_payload),
                )
                kwargs: dict[str, object] = {}
                if mode == "cli":
                    kwargs["baseline_sha"] = historical_violation_sha
                elif mode == "env":
                    kwargs["env_baseline_sha"] = historical_violation_sha
                else:
                    baseline_json_path.parent.mkdir(parents=True, exist_ok=True)
                    baseline_json_path.write_text(
                        json.dumps(
                            {
                                "baseline_sha": historical_violation_sha,
                                "reason": "Acknowledge historical incident #600",
                            }
                        ),
                        encoding="utf-8",
                    )

                result = self._run_merge_check(
                    tmpdir,
                    checkpoint_workflow="main-push-guardrail.yml",
                    event_name="push",
                    commit_ref=clean_merge_sha,
                    api_url=api_url,
                    max_attempts=2,
                    **kwargs,
                )
                self.assertEqual(
                    result.returncode,
                    0,
                    msg=f"Expected exit 0 for {mode}.\nstdout:\n{result.stdout}\nstderr:\n{result.stderr}",
                )
                self.assertIn(
                    f"Audited baseline SHA {historical_violation_sha} is newer than checkpoint/base {old_checkpoint_sha}",
                    result.stdout,
                )
                self.assertIn(f"{clean_merge_sha} is a merge commit with 2 parents", result.stdout)
                self.assertFalse(any(historical_violation_sha in (r["path"] or "") for r in requests))

        # Remove temporary baseline JSON file before subsequent sub-checks
        baseline_json_path = tmpdir / ".github" / "main-push-guardrail-baseline.json"
        if baseline_json_path.exists():
            baseline_json_path.unlink()

        # Case 2: When checkpoint is NEWER than baseline_sha, keep the newer checkpoint (do not walk backward)
        git("checkout", "-b", "clean-pr-2")
        (tmpdir / "clean2.txt").write_text("clean 2\n", encoding="utf-8")
        git("add", "clean2.txt")
        git("commit", "-m", "clean pr 2 commit")
        git("checkout", "main")
        git("merge", "--no-ff", "clean-pr-2", "-m", "Merge pull request #602")
        second_merge_sha = git("rev-parse", "HEAD")

        newer_checkpoint_payload = {
            "workflow_runs": [
                {
                    "id": 802,
                    "head_sha": clean_merge_sha,
                    "head_branch": "main",
                    "event": "push",
                    "conclusion": "success",
                    "created_at": "2026-12-17T01:00:00Z",
                }
            ]
        }
        api_url, _ = self._start_stub_github_api_by_sha(
            {},
            workflow_runs_response=(200, newer_checkpoint_payload),
        )
        result = self._run_merge_check(
            tmpdir,
            checkpoint_workflow="main-push-guardrail.yml",
            baseline_sha=historical_violation_sha,
            event_name="push",
            commit_ref=second_merge_sha,
            api_url=api_url,
            max_attempts=2,
        )
        self.assertEqual(result.returncode, 0, msg=f"stdout:\n{result.stdout}\nstderr:\n{result.stderr}")
        self.assertIn(
            f"Checkpoint/base SHA {clean_merge_sha} is newer than audited baseline {historical_violation_sha}; keeping {clean_merge_sha}",
            result.stdout,
        )
        self.assertIn(f"{second_merge_sha} is a merge commit with 2 parents", result.stdout)

        # Case 3: New unauthorized single-parent direct push AFTER the acknowledged baseline MUST fail
        (tmpdir / "rogue.txt").write_text("new rogue direct push\n", encoding="utf-8")
        git("add", "rogue.txt")
        git("commit", "-m", "new unauthorized direct push after baseline")
        new_direct_push_sha = git("rev-parse", "HEAD")

        api_url, requests = self._start_stub_github_api_by_sha(
            {new_direct_push_sha: (200, [])},
            workflow_runs_response=(200, old_checkpoint_payload),
        )
        result = self._run_merge_check(
            tmpdir,
            checkpoint_workflow="main-push-guardrail.yml",
            baseline_sha=historical_violation_sha,
            event_name="push",
            commit_ref=new_direct_push_sha,
            api_url=api_url,
            max_attempts=2,
        )
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("::error title=Direct push detected on main::", result.stdout)
        self.assertIn(new_direct_push_sha, result.stdout)
        self.assertIn("new unauthorized direct push after baseline", result.stdout)
        self.assertFalse(any(historical_violation_sha in (r["path"] or "") for r in requests))

    def test_check_main_merge_commit_rejects_invalid_or_non_ancestor_baseline_sha(self) -> None:
        tmpdir, git_env = self._init_git_repo()

        def git(*args: str) -> str:
            return subprocess.run(
                ["git", *args],
                cwd=tmpdir,
                env=git_env,
                check=True,
                capture_output=True,
                text=True,
            ).stdout.strip()

        # Create a diverged commit on a side branch (not an ancestor of main)
        git("checkout", "-b", "diverged-branch")
        (tmpdir / "div.txt").write_text("diverged\n", encoding="utf-8")
        git("add", "div.txt")
        git("commit", "-m", "diverged commit")
        diverged_sha = git("rev-parse", "HEAD")

        # Advance main with a clean 2-parent merge
        git("checkout", "main")
        git("checkout", "-b", "valid-pr")
        (tmpdir / "ok.txt").write_text("ok\n", encoding="utf-8")
        git("add", "ok.txt")
        git("commit", "-m", "valid pr commit")
        git("checkout", "main")
        git("merge", "--no-ff", "valid-pr", "-m", "Merge pull request #701")

        api_url, requests = self._start_stub_github_api([(500, {"message": "must not be called"})])

        # Nonexistent SHA
        missing_sha = "cafebabecafebabecafebabecafebabecafebabe"
        res_missing = self._run_merge_check(tmpdir, baseline_sha=missing_sha, api_url=api_url)
        self.assertNotEqual(res_missing.returncode, 0)
        self.assertIn("::error title=Invalid baseline commit for main push verification::", res_missing.stdout)
        self.assertIn(missing_sha, res_missing.stdout)

        # Zero SHA
        zero_sha = "0000000000000000000000000000000000000000"
        res_zero = self._run_merge_check(tmpdir, baseline_sha=zero_sha, api_url=api_url)
        self.assertNotEqual(res_zero.returncode, 0)
        self.assertIn("::error title=Invalid baseline commit for main push verification::", res_zero.stdout)

        # Non-ancestor SHA
        res_diverged = self._run_merge_check(tmpdir, baseline_sha=diverged_sha, api_url=api_url)
        self.assertNotEqual(res_diverged.returncode, 0)
        self.assertIn("::error title=Baseline commit is not an ancestor of target commit::", res_diverged.stdout)
        self.assertIn(diverged_sha, res_diverged.stdout)

        # Malformed baseline JSON file
        bad_file = tmpdir / "bad-baseline.json"
        bad_file.write_text("{not valid json", encoding="utf-8")
        res_bad_json = self._run_merge_check(tmpdir, baseline_file=str(bad_file), api_url=api_url)
        self.assertNotEqual(res_bad_json.returncode, 0)
        self.assertIn("::error title=Invalid baseline file for main push verification::", res_bad_json.stdout)

        self.assertEqual(requests, [])

    def test_committed_main_push_guardrail_baseline_file_is_valid_and_ancestor(self) -> None:
        self.assertTrue(
            BASELINE_FILE.is_file(),
            msg=f"Expected audited baseline file at {BASELINE_FILE}",
        )
        data = json.loads(BASELINE_FILE.read_text(encoding="utf-8"))
        self.assertIsInstance(data, dict, msg="Baseline file must contain a JSON object")

        baseline_sha = data.get("baseline_sha")
        self.assertIsInstance(baseline_sha, str, msg="baseline_sha must be a string")
        assert isinstance(baseline_sha, str)
        self.assertEqual(
            baseline_sha,
            baseline_sha.strip(),
            msg="baseline_sha must not contain leading or trailing whitespace",
        )
        self.assertRegex(
            baseline_sha,
            re.compile(r"^[0-9a-f]{40}$"),
            msg=f"baseline_sha must be a 40-character lowercase hex SHA (got {baseline_sha!r})",
        )
        self.assertNotEqual(
            baseline_sha,
            "0" * 40,
            msg="baseline_sha must not be the zero SHA",
        )

        reason = data.get("reason")
        self.assertIsInstance(reason, str, msg="reason must be a string")
        assert isinstance(reason, str)
        self.assertTrue(reason.strip(), msg="reason must be a non-empty audit note")

        cat_file = subprocess.run(
            ["git", "cat-file", "-e", f"{baseline_sha}^{{commit}}"],
            cwd=REPO_ROOT,
            capture_output=True,
            text=True,
            check=False,
        )
        if cat_file.returncode != 0:
            is_shallow = subprocess.run(
                ["git", "rev-parse", "--is-shallow-repository"],
                cwd=REPO_ROOT,
                capture_output=True,
                text=True,
                check=True,
            ).stdout.strip()
            if is_shallow == "true":
                return
            self.fail(
                f"Committed baseline_sha {baseline_sha} is missing from non-shallow local git history."
            )

        ancestor = subprocess.run(
            ["git", "merge-base", "--is-ancestor", baseline_sha, "HEAD"],
            cwd=REPO_ROOT,
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(
            ancestor.returncode,
            0,
            msg=f"Committed baseline_sha {baseline_sha} is not an ancestor of HEAD.",
        )

    def test_check_main_merge_commit_workflow_dispatch_checkpoint_recovery_and_workflow_step(self) -> None:
        tmpdir, git_env = self._init_git_repo()

        def git(*args: str) -> str:
            return subprocess.run(
                ["git", *args],
                cwd=tmpdir,
                env=git_env,
                check=True,
                capture_output=True,
                text=True,
            ).stdout.strip()

        old_push_checkpoint_sha = git("rev-parse", "HEAD")

        # Historical direct push that deadlocked push runs
        (tmpdir / "hist.txt").write_text("historical\n", encoding="utf-8")
        git("add", "hist.txt")
        git("commit", "-m", "historical direct push")
        historical_sha = git("rev-parse", "HEAD")

        # Clean merge commit that will be verified by workflow_dispatch recovery
        git("checkout", "-b", "pr-801")
        (tmpdir / "p1.txt").write_text("pr 801\n", encoding="utf-8")
        git("add", "p1.txt")
        git("commit", "-m", "pr 801 commit")
        git("checkout", "main")
        git("merge", "--no-ff", "pr-801", "-m", "Merge pull request #801")
        recovered_checkpoint_sha = git("rev-parse", "HEAD")

        # Extract the workflow step from .github/workflows/main-push-guardrail.yml and verify its behavior
        wf_path = REPO_ROOT / ".github/workflows/main-push-guardrail.yml"
        wf_parsed = json.loads(
            subprocess.run(
                [
                    "ruby",
                    "-ryaml",
                    "-rjson",
                    "-e",
                    (
                        'wf = YAML.safe_load(File.read(ARGV[0], encoding: "UTF-8"), permitted_classes: [Symbol], aliases: true); '
                        'on_cfg = wf.key?("on") ? wf["on"] : wf[true]; '
                        'inputs = on_cfg.dig("workflow_dispatch", "inputs") || {}; '
                        'step = wf.dig("jobs", "main-push-guardrail", "steps").find { |s| s["name"].to_s.include?("Verify pull request provenance") }; '
                        'puts JSON.generate({"inputs" => inputs, "step" => step || {}})'
                    ),
                    str(wf_path),
                ],
                capture_output=True,
                text=True,
                check=True,
            ).stdout
        )
        self.assertIn("baseline_sha", wf_parsed["inputs"])
        self.assertIn("acknowledgment_reason", wf_parsed["inputs"])
        step = wf_parsed["step"]
        self.assertEqual(step.get("env", {}).get("INPUT_BASELINE_SHA"), "${{ inputs.baseline_sha }}")
        self.assertEqual(
            step.get("env", {}).get("INPUT_ACKNOWLEDGMENT_REASON"),
            "${{ inputs.acknowledgment_reason }}",
        )
        script = step["run"]

        # Wire the real check_main_merge_commit.sh into tmpdir/tools/ci/
        (tmpdir / "tools" / "ci").mkdir(parents=True, exist_ok=True)
        script_copy = tmpdir / "tools" / "ci" / "check_main_merge_commit.sh"
        script_copy.write_text(MERGE_CHECK_SCRIPT.read_text(encoding="utf-8"), encoding="utf-8")
        script_copy.chmod(script_copy.stat().st_mode | stat.S_IXUSR)

        base_env = os.environ.copy()
        for key in (
            "GITHUB_API_URL",
            "GITHUB_EVENT_BEFORE",
            "CHECK_MAIN_MERGE_BASELINE_SHA",
            "CHECK_MAIN_MERGE_BASELINE_FILE",
        ):
            base_env.pop(key, None)
        base_env.update(
            {
                "GITHUB_REPOSITORY": "Kaleaon/Linkpoint-Android",
                "GITHUB_TOKEN": "test-readonly-token",
                "GITHUB_EVENT_NAME": "workflow_dispatch",
                "GITHUB_RUN_ID": "9001",
                "GITHUB_ACTOR": "maintainer-alice",
                "TARGET_COMMIT": "HEAD",
                "CHECK_MAIN_MERGE_MAX_ATTEMPTS": "2",
                "CHECK_MAIN_MERGE_RETRY_DELAY_SECS": "0",
            }
        )

        # Subcase 1: workflow_dispatch with baseline_sha but empty acknowledgment_reason fails closed
        summary_missing_reason = tmpdir / "summary_missing_reason.md"
        env_no_reason = {
            **base_env,
            "INPUT_BASELINE_SHA": historical_sha,
            "INPUT_ACKNOWLEDGMENT_REASON": "   ",
            "GITHUB_STEP_SUMMARY": str(summary_missing_reason),
        }
        res_no_reason = subprocess.run(
            ["bash", "-c", script],
            cwd=tmpdir,
            env=env_no_reason,
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertNotEqual(res_no_reason.returncode, 0)
        self.assertIn("::error title=Missing acknowledgment reason for baseline override::", res_no_reason.stdout)

        # Subcase 2: workflow_dispatch with baseline_sha + reason passes on clean HEAD and writes audited summary
        summary_ok = tmpdir / "summary_ok.md"
        env_ok = {
            **base_env,
            "INPUT_BASELINE_SHA": historical_sha,
            "INPUT_ACKNOWLEDGMENT_REASON": "Acknowledge historical direct push from incident #800",
            "GITHUB_STEP_SUMMARY": str(summary_ok),
        }
        res_ok = subprocess.run(
            ["bash", "-c", script],
            cwd=tmpdir,
            env=env_ok,
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(res_ok.returncode, 0, msg=f"stdout:\n{res_ok.stdout}\nstderr:\n{res_ok.stderr}")
        summary_text = summary_ok.read_text(encoding="utf-8")
        self.assertIn("Audited Baseline Acknowledgment", summary_text)
        self.assertIn("maintainer-alice", summary_text)
        self.assertIn(historical_sha, summary_text)
        self.assertIn(recovered_checkpoint_sha, summary_text)
        self.assertIn("Acknowledge historical direct push from incident #800", summary_text)

        # Subcase 3: Subsequent push run anchors from the newer workflow_dispatch checkpoint over older push checkpoint
        git("checkout", "-b", "pr-802")
        (tmpdir / "p2.txt").write_text("pr 802\n", encoding="utf-8")
        git("add", "p2.txt")
        git("commit", "-m", "pr 802 commit")
        git("checkout", "main")
        git("merge", "--no-ff", "pr-802", "-m", "Merge pull request #802")
        next_clean_merge_sha = git("rev-parse", "HEAD")

        combined_runs_payload = {
            "workflow_runs": [
                {
                    "id": 9001,
                    "head_sha": recovered_checkpoint_sha,
                    "head_branch": "main",
                    "event": "workflow_dispatch",
                    "conclusion": "success",
                    "created_at": "2026-12-17T12:00:00Z",
                },
                {
                    "id": 8500,
                    "head_sha": old_push_checkpoint_sha,
                    "head_branch": "main",
                    "event": "push",
                    "conclusion": "success",
                    "created_at": "2026-12-16T12:00:00Z",
                },
            ]
        }
        api_url, requests = self._start_stub_github_api_by_sha(
            {historical_sha: (200, [])},
            workflow_runs_response=(200, combined_runs_payload),
        )
        res_push_after_recovery = self._run_merge_check(
            tmpdir,
            checkpoint_workflow="main-push-guardrail.yml",
            event_name="push",
            run_id="9002",
            commit_ref=next_clean_merge_sha,
            api_url=api_url,
            max_attempts=2,
        )
        self.assertEqual(
            res_push_after_recovery.returncode,
            0,
            msg=f"stdout:\n{res_push_after_recovery.stdout}\nstderr:\n{res_push_after_recovery.stderr}",
        )
        self.assertIn(
            f"Resolved last successful 'main-push-guardrail.yml' checkpoint SHA: {recovered_checkpoint_sha}",
            res_push_after_recovery.stdout,
        )
        self.assertFalse(any(historical_sha in (r["path"] or "") for r in requests))

        # Subcase 4: workflow_dispatch with baseline_sha == broken HEAD MUST still fail on HEAD itself
        (tmpdir / "broken.txt").write_text("broken head\n", encoding="utf-8")
        git("add", "broken.txt")
        git("commit", "-m", "unauthorized direct push on HEAD")
        broken_head_sha = git("rev-parse", "HEAD")

        api_url_broken, _ = self._start_stub_github_api_by_sha({broken_head_sha: (200, [])})
        env_broken = {
            **base_env,
            "GITHUB_API_URL": api_url_broken,
            "INPUT_BASELINE_SHA": broken_head_sha,
            "INPUT_ACKNOWLEDGMENT_REASON": "Attempt to bypass broken HEAD",
            "GITHUB_STEP_SUMMARY": str(tmpdir / "summary_broken.md"),
        }
        res_broken = subprocess.run(
            ["bash", "-c", script],
            cwd=tmpdir,
            env=env_broken,
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertNotEqual(res_broken.returncode, 0)
        self.assertIn("::error title=Direct push detected on main::", res_broken.stdout)
        self.assertIn(broken_head_sha, res_broken.stdout)

    def test_push_workflow_step_scopes_to_pushed_range_and_skips_stale_baseline(self) -> None:
        tmpdir, git_env = self._init_git_repo()

        def git(*args: str) -> str:
            return subprocess.run(
                ["git", *args],
                cwd=tmpdir,
                env=git_env,
                check=True,
                capture_output=True,
                text=True,
            ).stdout.strip()

        old_baseline_sha = git("rev-parse", "HEAD")

        # Historical unauthorized direct push AFTER the checked-in baseline file
        (tmpdir / "hist.txt").write_text("historical direct push\n", encoding="utf-8")
        git("add", "hist.txt")
        git("commit", "-m", "historical direct push without PR")
        historical_direct_push_sha = git("rev-parse", "HEAD")

        # Valid 2-parent merge commit pushed on top of the historical direct push
        git("checkout", "-b", "valid-pr-2007")
        (tmpdir / "pr2007.txt").write_text("pr 2007\n", encoding="utf-8")
        git("add", "pr2007.txt")
        git("commit", "-m", "pr 2007 change")
        git("checkout", "main")
        git("merge", "--no-ff", "valid-pr-2007", "-m", "Merge pull request #2007")
        valid_merge_sha = git("rev-parse", "HEAD")

        # Checked-in stale baseline file pointing BEFORE historical_direct_push_sha
        baseline_json = tmpdir / ".github" / "main-push-guardrail-baseline.json"
        baseline_json.parent.mkdir(parents=True, exist_ok=True)
        baseline_json.write_text(
            json.dumps({"baseline_sha": old_baseline_sha, "reason": "Stale historical baseline"}),
            encoding="utf-8",
        )

        # Extract the real workflow step script from .github/workflows/main-push-guardrail.yml
        wf_path = REPO_ROOT / ".github/workflows/main-push-guardrail.yml"
        step_script = subprocess.run(
            [
                "ruby",
                "-ryaml",
                "-e",
                (
                    'wf = YAML.safe_load(File.read(ARGV[0], encoding: "UTF-8"), permitted_classes: [Symbol], aliases: true); '
                    'step = wf.dig("jobs", "main-push-guardrail", "steps").find { |s| s["name"].to_s.include?("Verify pull request provenance") }; '
                    'print step["run"]'
                ),
                str(wf_path),
            ],
            capture_output=True,
            text=True,
            check=True,
        ).stdout

        (tmpdir / "tools" / "ci").mkdir(parents=True, exist_ok=True)
        script_copy = tmpdir / "tools" / "ci" / "check_main_merge_commit.sh"
        script_copy.write_text(MERGE_CHECK_SCRIPT.read_text(encoding="utf-8"), encoding="utf-8")
        script_copy.chmod(script_copy.stat().st_mode | stat.S_IXUSR)

        base_env = os.environ.copy()
        for key in (
            "GITHUB_API_URL",
            "GITHUB_EVENT_BEFORE",
            "CHECK_MAIN_MERGE_BASELINE_SHA",
            "CHECK_MAIN_MERGE_BASELINE_FILE",
            "CHECK_MAIN_MERGE_CHECKPOINT_WORKFLOW",
        ):
            base_env.pop(key, None)
        base_env.update(
            {
                "GITHUB_REPOSITORY": "Kaleaon/Linkpoint-Android",
                "GITHUB_TOKEN": "test-readonly-token",
                "GITHUB_RUN_ID": "9100",
                "GITHUB_ACTOR": "dev-bob",
                "CHECK_MAIN_MERGE_MAX_ATTEMPTS": "2",
                "CHECK_MAIN_MERGE_RETRY_DELAY_SECS": "0",
            }
        )

        # 1. Valid PR merge pushed after historical direct push MUST pass without loading stale baseline
        api_url, requests = self._start_stub_github_api_by_sha(
            {historical_direct_push_sha: (200, [])}
        )
        env_valid_push = {
            **base_env,
            "GITHUB_API_URL": api_url,
            "GITHUB_EVENT_NAME": "push",
            "GITHUB_EVENT_BEFORE": historical_direct_push_sha,
            "TARGET_COMMIT": valid_merge_sha,
            "INPUT_BASELINE_SHA": "",
            "INPUT_ACKNOWLEDGMENT_REASON": "",
        }
        res_valid = subprocess.run(
            ["bash", "-c", step_script],
            cwd=tmpdir,
            env=env_valid_push,
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(
            res_valid.returncode,
            0,
            msg=f"Valid merge push should pass.\nstdout:\n{res_valid.stdout}\nstderr:\n{res_valid.stderr}",
        )
        self.assertIn(f"{valid_merge_sha} is a merge commit with 2 parents", res_valid.stdout)
        self.assertNotIn("Loaded audited baseline SHA", res_valid.stdout)
        self.assertEqual(requests, [])

        # 2. Manual workflow_dispatch without baseline_sha STILL loads baseline file and audits full range
        api_url_audit, audit_requests = self._start_stub_github_api_by_sha(
            {historical_direct_push_sha: (200, [])}
        )
        env_dispatch_audit = {
            **base_env,
            "GITHUB_API_URL": api_url_audit,
            "GITHUB_EVENT_NAME": "workflow_dispatch",
            "GITHUB_EVENT_BEFORE": "",
            "TARGET_COMMIT": valid_merge_sha,
            "INPUT_BASELINE_SHA": "",
            "INPUT_ACKNOWLEDGMENT_REASON": "",
        }
        res_audit = subprocess.run(
            ["bash", "-c", step_script],
            cwd=tmpdir,
            env=env_dispatch_audit,
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertNotEqual(res_audit.returncode, 0)
        self.assertIn(f"Loaded audited baseline SHA {old_baseline_sha}", res_audit.stdout)
        self.assertIn("::error title=Direct push detected on main::", res_audit.stdout)
        self.assertIn(historical_direct_push_sha, res_audit.stdout)
        self.assertTrue(any(historical_direct_push_sha in (r["path"] or "") for r in audit_requests))

        # 3. New unauthorized single-parent direct push MUST still fail on push
        (tmpdir / "new_direct.txt").write_text("new direct push\n", encoding="utf-8")
        git("add", "new_direct.txt")
        git("commit", "-m", "new unauthorized direct push")
        new_direct_sha = git("rev-parse", "HEAD")

        api_url_direct, _ = self._start_stub_github_api_by_sha({new_direct_sha: (200, [])})
        env_direct_push = {
            **base_env,
            "GITHUB_API_URL": api_url_direct,
            "GITHUB_EVENT_NAME": "push",
            "GITHUB_EVENT_BEFORE": valid_merge_sha,
            "TARGET_COMMIT": new_direct_sha,
            "INPUT_BASELINE_SHA": "",
            "INPUT_ACKNOWLEDGMENT_REASON": "",
        }
        res_direct = subprocess.run(
            ["bash", "-c", step_script],
            cwd=tmpdir,
            env=env_direct_push,
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertNotEqual(res_direct.returncode, 0)
        self.assertIn("::error title=Direct push detected on main::", res_direct.stdout)
        self.assertIn(new_direct_sha, res_direct.stdout)

    def test_check_main_merge_commit_unshallows_past_deepen_max_steps_and_fails_closed_if_still_missing(
        self,
    ) -> None:
        origin_dir, git_env = self._init_git_repo()

        def git_origin(*args: str) -> str:
            return subprocess.run(
                ["git", *args],
                cwd=origin_dir,
                env=git_env,
                check=True,
                capture_output=True,
                text=True,
            ).stdout.strip()

        # Diverged commit on another branch (not an ancestor of main)
        git_origin("checkout", "-b", "side-branch")
        (origin_dir / "side.txt").write_text("side\n", encoding="utf-8")
        git_origin("add", "side.txt")
        git_origin("commit", "-m", "side branch commit")
        non_ancestor_sha = git_origin("rev-parse", "HEAD")
        git_origin("checkout", "main")

        base_sha = git_origin("rev-parse", "HEAD")
        commit_shas: list[str] = []
        for idx in range(1, 10):
            (origin_dir / f"c{idx}.txt").write_text(f"commit {idx}\n", encoding="utf-8")
            git_origin("add", f"c{idx}.txt")
            git_origin("commit", "-m", f"feat: commit {idx} (#{900 + idx})")
            commit_shas.append(git_origin("rev-parse", "HEAD"))

        # Clone with depth=2; deepen_step=2 and deepen_max_steps=1 only reaches depth 4,
        # so reaching base_sha (depth 10) requires the --unshallow fallback.
        shallow_parent = Path(self.enterContext(tempfile.TemporaryDirectory()))
        shallow_dir = shallow_parent / "shallow-unshallow-ok"
        subprocess.run(
            ["git", "clone", "--depth=2", f"file://{origin_dir}", str(shallow_dir)],
            env=git_env,
            check=True,
            capture_output=True,
            text=True,
        )

        pr_responses = {
            sha: (
                200,
                [{"number": 901 + idx, "state": "closed", "merged_at": "2026-04-02T12:00:00Z", "base": {"ref": "main"}}],
            )
            for idx, sha in enumerate(commit_shas)
        }
        api_url, _ = self._start_stub_github_api_by_sha(pr_responses)
        res_unshallow = self._run_merge_check(
            shallow_dir,
            before_sha=base_sha,
            event_name="push",
            deepen_step=2,
            deepen_max_steps=1,
            api_url=api_url,
            max_attempts=2,
        )
        self.assertEqual(
            res_unshallow.returncode,
            0,
            msg=f"Expected exit 0 after --unshallow fallback.\nstdout:\n{res_unshallow.stdout}\nstderr:\n{res_unshallow.stderr}",
        )
        self.assertIn("Unshallowed git history from origin", res_unshallow.stdout)
        for idx, sha in enumerate(commit_shas):
            self.assertIn(f"{sha} is associated with merged PR #{901 + idx}", res_unshallow.stdout)

        # Confirm fail-closed behavior when base_sha is truly missing even after --unshallow
        shallow_missing_dir = shallow_parent / "shallow-missing"
        subprocess.run(
            ["git", "clone", "--depth=2", f"file://{origin_dir}", str(shallow_missing_dir)],
            env=git_env,
            check=True,
            capture_output=True,
            text=True,
        )
        missing_sha = "deadbeefdeadbeefdeadbeefdeadbeefdeadbeef"
        res_missing = self._run_merge_check(
            shallow_missing_dir,
            before_sha=missing_sha,
            event_name="push",
            deepen_step=2,
            deepen_max_steps=1,
            api_url=api_url,
            max_attempts=2,
        )
        self.assertNotEqual(res_missing.returncode, 0)
        self.assertIn("::error title=Missing base commit for main push verification::", res_missing.stdout)

        # Confirm fail-closed behavior when base_sha exists after --unshallow but is not an ancestor
        shallow_non_anc_dir = shallow_parent / "shallow-non-ancestor"
        subprocess.run(
            ["git", "clone", "--no-single-branch", "--depth=2", f"file://{origin_dir}", str(shallow_non_anc_dir)],
            env=git_env,
            check=True,
            capture_output=True,
            text=True,
        )
        res_non_anc = self._run_merge_check(
            shallow_non_anc_dir,
            before_sha=non_ancestor_sha,
            event_name="push",
            deepen_step=2,
            deepen_max_steps=1,
            api_url=api_url,
            max_attempts=2,
        )
        self.assertNotEqual(res_non_anc.returncode, 0)
        self.assertIn("::error title=Base commit is not an ancestor of target commit::", res_non_anc.stdout)


if __name__ == "__main__":
    unittest.main()
