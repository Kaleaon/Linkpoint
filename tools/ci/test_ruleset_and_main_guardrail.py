#!/usr/bin/env python3
"""Unit tests for ruleset drift verification, main push guardrail, and workflows."""

from __future__ import annotations

import copy
import http.server
import json
import os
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
        (tmpdir / "list.json").write_text(list_payload, encoding="utf-8")
        (tmpdir / "detail.json").write_text(detail_payload, encoding="utf-8")
        (tmpdir / "shared_detail.json").write_text(shared_detail_payload, encoding="utf-8")
        (tmpdir / "sync_detail.json").write_text(sync_detail_payload, encoding="utf-8")
        (tmpdir / "repo.json").write_text(repo_payload, encoding="utf-8")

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
        env["CHECK_MAIN_MERGE_MAX_ATTEMPTS"] = str(max_attempts)
        env["CHECK_MAIN_MERGE_RETRY_DELAY_SECS"] = "0"
        cmd = [str(MERGE_CHECK_SCRIPT)]
        if before_sha is not None:
            cmd.extend(["--before", before_sha])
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
        self.assertIn("contents: read", push_guard_text)
        self.assertIn("pull-requests: read", push_guard_text)
        self.assertNotIn("contents: write", push_guard_text)
        self.assertNotIn("pull-requests: write", push_guard_text)
        self.assertNotIn("concurrency:", push_guard_text)
        self.assertNotIn("main-push-guardrail-${{ github.ref }}", push_guard_text)
        self.assertIn("fetch-depth: 0", push_guard_text)
        self.assertNotIn("fetch-depth: 2", push_guard_text)
        self.assertIn("GITHUB_TOKEN: ${{ secrets.GITHUB_TOKEN }}", push_guard_text)
        self.assertIn("GITHUB_REPOSITORY: ${{ github.repository }}", push_guard_text)
        self.assertIn("github.event.before", push_guard_text)
        self.assertIn("github.sha", push_guard_text)
        self.assertIn("check_main_merge_commit.sh --before", push_guard_text)
        self.assertIn("check_repo_guardrails.sh", push_guard_text)
        self.assertIn("python3 -m unittest discover -s tools/ci", push_guard_text)
        self.assertIn("if: ${{ !cancelled() && steps.checkout.outcome == 'success' }}", push_guard_text)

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
                        'puts JSON.generate({'
                        '  "drift_cancel" => drift.dig("concurrency", "cancel-in-progress"),'
                        '  "drift_push_paths" => drift_on.dig("push", "paths")'
                        '})'
                    ),
                    str(REPO_ROOT / ".github/workflows/ruleset-drift-check.yml"),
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

        # Case 2: RULESET_ADMIN_TOKEN set -> runs apply then --verify with GH_TOKEN=admin-token and GITHUB_TOKEN unset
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
                "ARGS=--repo Kaleaon/Linkpoint-Android|GH_TOKEN=admin-sync-secret|GITHUB_TOKEN=",
                "ARGS=--repo Kaleaon/Linkpoint-Android --verify|GH_TOKEN=admin-sync-secret|GITHUB_TOKEN=",
            ],
        )
        self.assertIn("Ruleset Sync Applied & Verified", summary_set.read_text(encoding="utf-8"))


if __name__ == "__main__":
    unittest.main()
