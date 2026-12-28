#!/usr/bin/env python3
"""Unit tests for tools/ci/prune_merged_branches.py and tools/ci/prune_merged_branches.sh."""

from __future__ import annotations

import contextlib
import io
import json
import os
import stat
import subprocess
import sys
import tempfile
import unittest
import urllib.error
import urllib.request
from pathlib import Path
from unittest import mock

REPO_ROOT = Path(__file__).resolve().parents[2]
PRUNE_SCRIPT = REPO_ROOT / "tools/ci/prune_merged_branches.sh"
PRUNE_PY_SCRIPT = REPO_ROOT / "tools/ci/prune_merged_branches.py"

sys.path.insert(0, str(REPO_ROOT / "tools/ci"))
import prune_merged_branches  # noqa: E402


class PruneMergedBranchesTest(unittest.TestCase):
    def _git(self, cwd: Path, *args: str) -> str:
        return subprocess.check_output(["git", *args], cwd=cwd, text=True).strip()

    def _commit_file(self, work: Path, filename: str, content: str, message: str) -> str:
        (work / filename).write_text(content, encoding="utf-8")
        self._git(work, "add", filename)
        self._git(work, "commit", "-m", message)
        return self._git(work, "rev-parse", "HEAD")

    def _setup_repo_with_remote(self) -> tuple[Path, Path]:
        base = Path(self.enterContext(tempfile.TemporaryDirectory()))
        remote = base / "remote.git"
        remote.mkdir()
        self._git(remote, "init", "--bare", "-b", "main")

        work = base / "work"
        work.mkdir()
        self._git(work, "init", "-b", "main")
        self._git(work, "config", "user.email", "ci@example.com")
        self._git(work, "config", "user.name", "CI")
        self._git(work, "remote", "add", "origin", str(remote))

        (work / "README.md").write_text("init\n", encoding="utf-8")
        self._git(work, "add", ".")
        self._git(work, "commit", "-m", "initial")
        self._git(work, "push", "-u", "origin", "main")

        # Merged stitch branch
        self._git(work, "checkout", "-b", "stitch/merged-feature")
        (work / "merged.txt").write_text("merged\n", encoding="utf-8")
        self._git(work, "add", ".")
        self._git(work, "commit", "-m", "merged feature")
        self._git(work, "push", "-u", "origin", "stitch/merged-feature")

        self._git(work, "checkout", "main")
        self._git(work, "merge", "--no-ff", "stitch/merged-feature", "-m", "Merge feature")
        self._git(work, "push", "origin", "main")

        # Unmerged stitch branch
        self._git(work, "checkout", "-b", "stitch/open-feature")
        (work / "open.txt").write_text("open\n", encoding="utf-8")
        self._git(work, "add", ".")
        self._git(work, "commit", "-m", "open feature")
        self._git(work, "push", "-u", "origin", "stitch/open-feature")

        # Protected stitch/pr-assets branch (even if pointing at main)
        self._git(work, "checkout", "main")
        self._git(work, "checkout", "-b", "stitch/pr-assets")
        self._git(work, "push", "-u", "origin", "stitch/pr-assets")

        self._git(work, "checkout", "main")
        self._git(work, "fetch", "--prune", "origin")
        return remote, work

    def _setup_stale_unmerged_repo(self) -> tuple[Path, dict[str, str]]:
        """Create a repo with stale, recent, open-PR, legacy fix/, and protected branches."""
        base = Path(self.enterContext(tempfile.TemporaryDirectory()))
        remote = base / "remote.git"
        remote.mkdir()
        self._git(remote, "init", "--bare", "-b", "main")

        work = base / "work"
        work.mkdir()
        self._git(work, "init", "-b", "main")
        self._git(work, "config", "user.email", "ci@example.com")
        self._git(work, "config", "user.name", "CI")
        self._git(work, "remote", "add", "origin", str(remote))

        self._commit_file(work, "README.md", "c0\n", "initial")
        self._git(work, "push", "-u", "origin", "main")

        shas: dict[str, str] = {}

        # Branch 1: abandoned stitch branch (will end up 5 commits behind main)
        self._git(work, "checkout", "-b", "stitch/abandoned-old-branch")
        shas["stitch/abandoned-old-branch"] = self._commit_file(work, "old.txt", "old\n", "old work")
        self._git(work, "push", "-u", "origin", "stitch/abandoned-old-branch")

        # Branch 2: legacy fix/* branch (will end up 5 commits behind main)
        self._git(work, "checkout", "main")
        self._git(work, "checkout", "-b", "fix/legacy-stale-branch")
        shas["fix/legacy-stale-branch"] = self._commit_file(work, "fix.txt", "fix\n", "legacy fix")
        self._git(work, "push", "-u", "origin", "fix/legacy-stale-branch")

        # Branch 3: protected stitch/pr-assets (unmerged and 5 commits behind main)
        self._git(work, "checkout", "main")
        self._git(work, "checkout", "-b", "stitch/pr-assets")
        shas["stitch/pr-assets"] = self._commit_file(work, "asset.txt", "img\n", "pr screenshot")
        self._git(work, "push", "-u", "origin", "stitch/pr-assets")

        # Branch 4: stale unmerged branch that STILL has an open PR
        self._git(work, "checkout", "main")
        open_pr_branch = "stitch/raise-minsdk-29-remove-legacy-shims-jm0-567fa696-a484-4b13-8cbf-ad895c5b9d8c"
        self._git(work, "checkout", "-b", open_pr_branch)
        shas[open_pr_branch] = self._commit_file(work, "pr683.txt", "pr683\n", "PR #683 work")
        self._git(work, "push", "-u", "origin", open_pr_branch)

        # Advance main by 3 commits
        self._git(work, "checkout", "main")
        for idx in range(1, 4):
            self._commit_file(work, f"main_{idx}.txt", f"m{idx}\n", f"main commit {idx}")

        # Branch 5: recent unmerged stitch branch (will end up only 2 commits behind main)
        self._git(work, "checkout", "-b", "stitch/recent-branch")
        shas["stitch/recent-branch"] = self._commit_file(work, "recent.txt", "recent\n", "recent work")
        self._git(work, "push", "-u", "origin", "stitch/recent-branch")

        # Advance main by 2 more commits (total 5 behind for old branches, 2 behind for recent)
        self._git(work, "checkout", "main")
        for idx in range(4, 6):
            self._commit_file(work, f"main_{idx}.txt", f"m{idx}\n", f"main commit {idx}")
        self._git(work, "push", "origin", "main")

        self._git(work, "fetch", "--prune", "origin")
        return work, shas

    def test_dry_run_and_idempotent_prune_protect_main_and_pr_assets(self) -> None:
        _, work = self._setup_repo_with_remote()
        open_prs_file = work / "open_prs.json"
        open_prs_file.write_text("[]", encoding="utf-8")

        dry = subprocess.run(
            [str(PRUNE_SCRIPT), "--open-pr-branches-file", str(open_prs_file), "--dry-run"],
            cwd=work,
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(dry.returncode, 0, msg=dry.stderr)
        self.assertIn("origin/stitch/merged-feature", dry.stdout)
        self.assertNotIn("origin/main", dry.stdout)
        self.assertNotIn("origin/stitch/open-feature", dry.stdout)
        self.assertNotIn("origin/stitch/pr-assets", dry.stdout)

        prune = subprocess.run(
            [str(PRUNE_SCRIPT), "--open-pr-branches-file", str(open_prs_file)],
            cwd=work,
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(prune.returncode, 0, msg=prune.stderr)
        self.assertIn("Deleted 1/1 merged branch(es)", prune.stdout)

        # Verify remote branches after prune
        self._git(work, "fetch", "--prune", "origin")
        remaining = self._git(work, "branch", "-r")
        self.assertIn("origin/main", remaining)
        self.assertIn("origin/stitch/open-feature", remaining)
        self.assertIn("origin/stitch/pr-assets", remaining)
        self.assertNotIn("origin/stitch/merged-feature", remaining)

        # Second run is idempotent
        second = subprocess.run(
            [str(PRUNE_SCRIPT), "--open-pr-branches-file", str(open_prs_file)],
            cwd=work,
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(second.returncode, 0, msg=second.stderr)
        self.assertIn("No merged remote branches", second.stdout)

    def test_merged_mode_preserves_open_pr_branches(self) -> None:
        _, work = self._setup_repo_with_remote()

        # Create a branch whose head is an ancestor of origin/main (i.e. shows up in --merged)
        # while still backing an open PR.
        self._git(work, "checkout", "main")
        self._git(work, "checkout", "-b", "stitch/merged-open-pr")
        self._git(work, "push", "-u", "origin", "stitch/merged-open-pr")
        self._git(work, "checkout", "main")
        self._git(work, "fetch", "--prune", "origin")

        open_prs_file = work / "open_prs.json"
        open_prs_file.write_text(json.dumps(["stitch/merged-open-pr"]), encoding="utf-8")

        dry = subprocess.run(
            [
                sys.executable,
                str(PRUNE_PY_SCRIPT),
                "--open-pr-branches-file",
                str(open_prs_file),
                "--dry-run",
            ],
            cwd=work,
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(dry.returncode, 0, msg=dry.stderr)
        self.assertIn("skipped_open_pr=1", dry.stdout)
        candidate_block = "\n".join(line for line in dry.stdout.splitlines() if line.startswith("  "))
        self.assertIn("origin/stitch/merged-feature", candidate_block)
        self.assertNotIn("origin/stitch/merged-open-pr", candidate_block)

        prune = subprocess.run(
            [
                sys.executable,
                str(PRUNE_PY_SCRIPT),
                "--open-pr-branches-file",
                str(open_prs_file),
            ],
            cwd=work,
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(prune.returncode, 0, msg=prune.stderr)
        self.assertIn("Deleted 1/1 merged branch(es)", prune.stdout)

        self._git(work, "fetch", "--prune", "origin")
        remaining = self._git(work, "branch", "-r")
        self.assertNotIn("origin/stitch/merged-feature", remaining)
        self.assertIn("origin/stitch/merged-open-pr", remaining)

    def test_merged_mode_fails_closed_when_open_prs_cannot_be_verified(self) -> None:
        _, work = self._setup_repo_with_remote()
        # Local bare remote URL is not a GitHub URL and no --repo / --open-pr-branches-file is provided
        result = subprocess.run(
            [sys.executable, str(PRUNE_PY_SCRIPT)],
            cwd=work,
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("cannot determine GitHub owner/repo", result.stderr)

        # Confirm nothing was deleted
        self._git(work, "fetch", "--prune", "origin")
        remaining = self._git(work, "branch", "-r")
        self.assertIn("origin/stitch/merged-feature", remaining)

    def test_live_delete_treats_missing_remote_ref_as_warning_and_exits_zero(self) -> None:
        remote, work = self._setup_repo_with_remote()

        # Add a second merged branch and then delete it directly on the bare remote
        # without fetching in the working tree so git push --delete hits "remote ref does not exist".
        self._git(work, "checkout", "main")
        self._git(work, "checkout", "-b", "stitch/already-gone")
        self._git(work, "push", "-u", "origin", "stitch/already-gone")
        self._git(work, "checkout", "main")
        self._git(work, "fetch", "--prune", "origin")
        self._git(remote, "branch", "-D", "stitch/already-gone")

        open_prs_file = work / "open_prs.json"
        open_prs_file.write_text("[]", encoding="utf-8")

        result = subprocess.run(
            [
                sys.executable,
                str(PRUNE_PY_SCRIPT),
                "--open-pr-branches-file",
                str(open_prs_file),
            ],
            cwd=work,
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(result.returncode, 0, msg=result.stderr)
        self.assertIn("remote ref does not exist", result.stderr)
        self.assertIn("prune_merged_branches warning: failed to delete origin/stitch/already-gone", result.stderr)
        self.assertIn("Deleted 1/2 merged branch(es) on 'origin'.", result.stdout)
        self.assertIn("recover with: git push origin ", result.stdout)

        self._git(work, "fetch", "--prune", "origin")
        remaining = self._git(work, "branch", "-r")
        self.assertNotIn("origin/stitch/already-gone", remaining)
        self.assertNotIn("origin/stitch/merged-feature", remaining)

    def test_live_delete_propagates_push_error_continues_batch_and_exits_one(self) -> None:
        remote, work = self._setup_repo_with_remote()

        # Create a second merged branch whose deletion will be rejected by the remote hook.
        self._git(work, "checkout", "main")
        self._git(work, "checkout", "-b", "stitch/a-blocked-branch")
        self._git(work, "push", "-u", "origin", "stitch/a-blocked-branch")
        self._git(work, "checkout", "main")
        self._git(work, "fetch", "--prune", "origin")

        merged_sha = self._git(work, "rev-parse", "origin/stitch/merged-feature")

        self._git(remote, "config", "core.hooksPath", str(remote / "hooks"))
        hook = remote / "hooks" / "pre-receive"
        hook.write_text(
            "#!/bin/sh\n"
            "while read oldrev newrev refname; do\n"
            "  if [ \"$refname\" = \"refs/heads/stitch/a-blocked-branch\" ]; then\n"
            "    echo \"ruleset rejection: deletion forbidden\" >&2\n"
            "    exit 1\n"
            "  fi\n"
            "done\n"
            "exit 0\n",
            encoding="utf-8",
        )
        os.chmod(hook, os.stat(hook).st_mode | stat.S_IXUSR | stat.S_IXGRP | stat.S_IXOTH)

        open_prs_file = work / "open_prs.json"
        open_prs_file.write_text("[]", encoding="utf-8")

        result = subprocess.run(
            [
                sys.executable,
                str(PRUNE_PY_SCRIPT),
                "--open-pr-branches-file",
                str(open_prs_file),
            ],
            cwd=work,
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(result.returncode, 1)
        self.assertIn("prune_merged_branches error: failed to delete origin/stitch/a-blocked-branch", result.stderr)
        self.assertIn("ruleset rejection: deletion forbidden", result.stderr)
        self.assertNotIn("may already be deleted", result.stderr)
        self.assertIn("Deleted 1/2 merged branch(es) on 'origin'.", result.stdout)
        self.assertIn(
            f"recover with: git push origin {merged_sha}:refs/heads/stitch/merged-feature",
            result.stdout,
        )

        # Verify partial batch succeeded for the unblocked branch and preserved the blocked one.
        self._git(work, "fetch", "--prune", "origin")
        remaining = self._git(work, "branch", "-r")
        self.assertIn("origin/stitch/a-blocked-branch", remaining)
        self.assertNotIn("origin/stitch/merged-feature", remaining)

    def test_stale_without_pr_dry_run_and_live_deletion_logs_shas_and_preserves_open_pr(self) -> None:
        work, shas = self._setup_stale_unmerged_repo()
        open_pr_branch = "stitch/raise-minsdk-29-remove-legacy-shims-jm0-567fa696-a484-4b13-8cbf-ad895c5b9d8c"
        open_prs_file = work / "open_prs.json"
        open_prs_file.write_text(json.dumps([open_pr_branch]), encoding="utf-8")

        dry = subprocess.run(
            [
                sys.executable,
                str(PRUNE_PY_SCRIPT),
                "--prune-stale-without-pr",
                "--min-commits-behind",
                "4",
                "--open-pr-branches-file",
                str(open_prs_file),
                "--dry-run",
            ],
            cwd=work,
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(dry.returncode, 0, msg=dry.stderr)
        candidate_lines = [line for line in dry.stdout.splitlines() if line.startswith("  ")]
        candidate_block = "\n".join(candidate_lines)
        self.assertIn("origin/stitch/abandoned-old-branch", candidate_block)
        self.assertIn(f"sha={shas['stitch/abandoned-old-branch']}", candidate_block)
        self.assertIn("behind=5", candidate_block)
        # Preserved: open PR branch, recent branch, protected branches, and non-matching prefix
        self.assertNotIn(open_pr_branch, candidate_block)
        self.assertNotIn("origin/stitch/recent-branch", candidate_block)
        self.assertNotIn("origin/stitch/pr-assets", candidate_block)
        self.assertNotIn("origin/main", candidate_block)
        self.assertNotIn("origin/fix/legacy-stale-branch", candidate_block)

        # Live deletion with both stitch/ and fix/ prefixes
        prune = subprocess.run(
            [
                sys.executable,
                str(PRUNE_PY_SCRIPT),
                "--prune-stale-without-pr",
                "--min-commits-behind",
                "4",
                "--prefix",
                "stitch/",
                "--prefix",
                "fix/",
                "--open-pr-branches-file",
                str(open_prs_file),
            ],
            cwd=work,
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(prune.returncode, 0, msg=prune.stderr)
        self.assertIn("Deleted 2/2 stale unmerged PR-less branch(es)", prune.stdout)
        # Verify full 40-char SHAs and recovery commands are logged
        self.assertIn(shas["stitch/abandoned-old-branch"], prune.stdout)
        self.assertIn(
            f"git push origin {shas['stitch/abandoned-old-branch']}:refs/heads/stitch/abandoned-old-branch",
            prune.stdout,
        )
        self.assertIn(shas["fix/legacy-stale-branch"], prune.stdout)
        self.assertIn(
            f"git push origin {shas['fix/legacy-stale-branch']}:refs/heads/fix/legacy-stale-branch",
            prune.stdout,
        )

        self._git(work, "fetch", "--prune", "origin")
        remaining = self._git(work, "branch", "-r")
        self.assertNotIn("origin/stitch/abandoned-old-branch", remaining)
        self.assertNotIn("origin/fix/legacy-stale-branch", remaining)
        self.assertIn(f"origin/{open_pr_branch}", remaining)
        self.assertIn("origin/stitch/recent-branch", remaining)
        self.assertIn("origin/stitch/pr-assets", remaining)
        self.assertIn("origin/main", remaining)

        # Second run is idempotent
        second = subprocess.run(
            [
                sys.executable,
                str(PRUNE_PY_SCRIPT),
                "--prune-stale-without-pr",
                "--min-commits-behind",
                "4",
                "--prefix",
                "stitch/",
                "--prefix",
                "fix/",
                "--open-pr-branches-file",
                str(open_prs_file),
            ],
            cwd=work,
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(second.returncode, 0, msg=second.stderr)
        self.assertIn("No stale unmerged PR-less remote branches", second.stdout)

    def test_stale_mode_fails_closed_when_open_prs_cannot_be_verified(self) -> None:
        work, _ = self._setup_stale_unmerged_repo()
        # Local bare remote URL is not a GitHub URL and no --repo / --open-pr-branches-file is provided
        result = subprocess.run(
            [
                sys.executable,
                str(PRUNE_PY_SCRIPT),
                "--prune-stale-without-pr",
                "--min-commits-behind",
                "4",
            ],
            cwd=work,
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("cannot determine GitHub owner/repo", result.stderr)

        # Confirm nothing was deleted
        self._git(work, "fetch", "--prune", "origin")
        remaining = self._git(work, "branch", "-r")
        self.assertIn("origin/stitch/abandoned-old-branch", remaining)

    def test_rejects_negative_min_commits_behind(self) -> None:
        work, _ = self._setup_stale_unmerged_repo()
        result = subprocess.run(
            [
                sys.executable,
                str(PRUNE_PY_SCRIPT),
                "--prune-stale-without-pr",
                "--min-commits-behind",
                "-1",
            ],
            cwd=work,
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(result.returncode, 2)
        self.assertIn("non-negative integer", result.stderr)

    def test_parse_github_repo_variants(self) -> None:
        self.assertEqual(
            prune_merged_branches.parse_github_repo("https://github.com/Kaleaon/Linkpoint-Android.git"),
            "Kaleaon/Linkpoint-Android",
        )
        self.assertEqual(
            prune_merged_branches.parse_github_repo("https://github.com/Kaleaon/Linkpoint-Android"),
            "Kaleaon/Linkpoint-Android",
        )
        self.assertEqual(
            prune_merged_branches.parse_github_repo("git@github.com:Kaleaon/Linkpoint-Android.git"),
            "Kaleaon/Linkpoint-Android",
        )
        self.assertEqual(
            prune_merged_branches.parse_github_repo("ssh://git@github.com/Kaleaon/Linkpoint-Android.git"),
            "Kaleaon/Linkpoint-Android",
        )
        self.assertIsNone(prune_merged_branches.parse_github_repo("/tmp/local-bare.git"))

    def test_fetch_open_pr_branches_via_rest_paginates_and_fails_closed(self) -> None:
        page1 = [{"head": {"ref": f"stitch/pr-{i}"}} for i in range(100)]
        page2 = [{"head": {"ref": "stitch/pr-100"}}]

        class _FakeResponse:
            def __init__(self, payload: object) -> None:
                self._body = json.dumps(payload).encode("utf-8")

            def read(self) -> bytes:
                return self._body

            def __enter__(self) -> _FakeResponse:
                return self

            def __exit__(self, *args: object) -> None:
                return None

        with mock.patch("urllib.request.urlopen", side_effect=[_FakeResponse(page1), _FakeResponse(page2)]):
            refs = prune_merged_branches.fetch_open_pr_branches_via_rest("Kaleaon/Linkpoint-Android", token="tok")
        self.assertEqual(len(refs), 101)
        self.assertIn("stitch/pr-0", refs)
        self.assertIn("stitch/pr-100", refs)

        http_err = urllib.error.HTTPError(
            url="https://api.github.com/repos/Kaleaon/Linkpoint-Android/pulls",
            code=403,
            msg="Forbidden",
            hdrs=None,  # type: ignore[arg-type]
            fp=io.BytesIO(b'{"message": "rate limit"}'),
        )
        with mock.patch("urllib.request.urlopen", side_effect=http_err):
            with self.assertRaises(prune_merged_branches.PruneError):
                prune_merged_branches.fetch_open_pr_branches_via_rest("Kaleaon/Linkpoint-Android", token="tok")

    def test_load_open_pr_branches_from_text_and_json_files(self) -> None:
        tmpdir = Path(self.enterContext(tempfile.TemporaryDirectory()))

        txt_file = tmpdir / "open.txt"
        txt_file.write_text("# comment\norigin/stitch/branch-a\nstitch/branch-b\n\n", encoding="utf-8")
        self.assertEqual(
            prune_merged_branches.load_open_pr_branches_from_file(txt_file, "origin"),
            {"stitch/branch-a", "stitch/branch-b"},
        )

        json_file = tmpdir / "open.json"
        json_file.write_text(
            json.dumps([{"head": {"ref": "stitch/from-api"}}, "origin/fix/from-list"]),
            encoding="utf-8",
        )
        self.assertEqual(
            prune_merged_branches.load_open_pr_branches_from_file(json_file, "origin"),
            {"stitch/from-api", "fix/from-list"},
        )

    def test_import_build_and_tests_only_survive_merged_and_stale_pruning_with_empty_prefix(self) -> None:
        self.assertIn("import-build", prune_merged_branches.BASE_PROTECTED_BRANCHES)
        self.assertIn("tests-only", prune_merged_branches.BASE_PROTECTED_BRANCHES)

        # Merged pruning with --prefix ""
        _, merged_work = self._setup_repo_with_remote()
        for branch in ("import-build", "tests-only", "misc/merged-unprotected"):
            self._git(merged_work, "checkout", "main")
            self._git(merged_work, "checkout", "-b", branch)
            self._git(merged_work, "push", "-u", "origin", branch)
        self._git(merged_work, "checkout", "main")
        self._git(merged_work, "fetch", "--prune", "origin")

        empty_merged_open_prs = merged_work / "empty_open_prs.json"
        empty_merged_open_prs.write_text("[]", encoding="utf-8")

        merged_res = subprocess.run(
            [
                sys.executable,
                str(PRUNE_PY_SCRIPT),
                "--prefix",
                "",
                "--open-pr-branches-file",
                str(empty_merged_open_prs),
            ],
            cwd=merged_work,
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(merged_res.returncode, 0, msg=merged_res.stderr)
        self._git(merged_work, "fetch", "--prune", "origin")
        remaining_merged = self._git(merged_work, "branch", "-r")
        self.assertIn("origin/import-build", remaining_merged)
        self.assertIn("origin/tests-only", remaining_merged)
        self.assertNotIn("origin/misc/merged-unprotected", remaining_merged)

        # Stale unmerged pruning with --prefix "" and no open PRs
        stale_work, _ = self._setup_stale_unmerged_repo()
        initial_sha = self._git(stale_work, "rev-list", "--max-parents=0", "origin/main")
        for branch, fname in (
            ("import-build", "import_build.txt"),
            ("tests-only", "tests_only.txt"),
            ("misc/stale-unprotected", "stale_unprotected.txt"),
        ):
            self._git(stale_work, "checkout", "-b", branch, initial_sha)
            self._commit_file(stale_work, fname, f"{branch}\n", f"commit on {branch}")
            self._git(stale_work, "push", "-u", "origin", branch)
        self._git(stale_work, "checkout", "main")
        self._git(stale_work, "fetch", "--prune", "origin")

        empty_open_prs = stale_work / "empty_open_prs.json"
        empty_open_prs.write_text("[]", encoding="utf-8")

        stale_res = subprocess.run(
            [
                sys.executable,
                str(PRUNE_PY_SCRIPT),
                "--prune-stale-without-pr",
                "--min-commits-behind",
                "4",
                "--prefix",
                "",
                "--open-pr-branches-file",
                str(empty_open_prs),
            ],
            cwd=stale_work,
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(stale_res.returncode, 0, msg=stale_res.stderr)
        self._git(stale_work, "fetch", "--prune", "origin")
        remaining_stale = self._git(stale_work, "branch", "-r")
        self.assertIn("origin/import-build", remaining_stale)
        self.assertIn("origin/tests-only", remaining_stale)
        self.assertNotIn("origin/misc/stale-unprotected", remaining_stale)

    def test_import_build_and_tests_only_branches_are_always_protected(self) -> None:
        self.assertIn("import-build", prune_merged_branches.BASE_PROTECTED_BRANCHES)
        self.assertIn("tests-only", prune_merged_branches.BASE_PROTECTED_BRANCHES)
        self.assertTrue(prune_merged_branches.is_protected_branch("import-build", "main"))
        self.assertTrue(prune_merged_branches.is_protected_branch("tests-only", "main"))

        raw_branches = "\n".join(
            [
                "  origin/HEAD -> origin/main",
                "  origin/main",
                "  origin/import-build",
                "  origin/tests-only",
                "  origin/stitch/pr-assets",
                "  origin/stitch/cleanup-me",
            ]
        )
        parsed = prune_merged_branches.parse_remote_branches(
            raw_branches,
            remote="origin",
            base_branch="main",
            prefixes=("",),
        )
        self.assertEqual(parsed, ["stitch/cleanup-me"])

    def test_classify_pr_close_all_guardrails(self) -> None:
        head_sha = "a" * 40
        moved_sha = "b" * 40

        # Same-repo merged PR matching remote ref SHA -> delete_merged_pr
        d_merged = prune_merged_branches.classify_pr_close(
            branch="stitch/feature-a",
            pr_number=1600,
            pr_head_sha=head_sha,
            pr_merged=True,
            head_repo_full_name="Kaleaon/Linkpoint-Android",
            base_repo_full_name="Kaleaon/Linkpoint-Android",
            current_ref_sha=head_sha,
        )
        self.assertEqual(d_merged.action, "delete_merged_pr")

        # Same-repo closed-unmerged PR matching remote ref SHA -> delete_closed_pr
        d_closed = prune_merged_branches.classify_pr_close(
            branch="fix/abandoned-pr",
            pr_number=1577,
            pr_head_sha=head_sha,
            pr_merged=False,
            head_repo_full_name="Kaleaon/Linkpoint-Android",
            base_repo_full_name="Kaleaon/Linkpoint-Android",
            current_ref_sha=head_sha,
        )
        self.assertEqual(d_closed.action, "delete_closed_pr")

        # Fork PR or deleted fork (None) -> skip_fork
        for fork_repo in ("Contributor/Linkpoint-Android", None):
            d_fork = prune_merged_branches.classify_pr_close(
                branch="stitch/fork-pr",
                pr_number=1601,
                pr_head_sha=head_sha,
                pr_merged=True,
                head_repo_full_name=fork_repo,
                base_repo_full_name="Kaleaon/Linkpoint-Android",
                current_ref_sha=head_sha,
            )
            self.assertEqual(d_fork.action, "skip_fork")

        # Protected branches -> skip_protected
        for protected in ("main", "master", "HEAD", "import-build", "tests-only", "stitch/pr-assets"):
            d_prot = prune_merged_branches.classify_pr_close(
                branch=protected,
                pr_number=1602,
                pr_head_sha=head_sha,
                pr_merged=True,
                head_repo_full_name="Kaleaon/Linkpoint-Android",
                base_repo_full_name="Kaleaon/Linkpoint-Android",
                current_ref_sha=head_sha,
            )
            self.assertEqual(d_prot.action, "skip_protected", msg=protected)

        # Other open PR on same branch -> skip_open_pr (while ignoring closed PR's own number)
        d_open = prune_merged_branches.classify_pr_close(
            branch="stitch/shared-branch",
            pr_number=1603,
            pr_head_sha=head_sha,
            pr_merged=False,
            head_repo_full_name="Kaleaon/Linkpoint-Android",
            base_repo_full_name="Kaleaon/Linkpoint-Android",
            other_open_pr_numbers=[1603, 1604],
            current_ref_sha=head_sha,
        )
        self.assertEqual(d_open.action, "skip_open_pr")

        d_self_only = prune_merged_branches.classify_pr_close(
            branch="stitch/shared-branch",
            pr_number=1603,
            pr_head_sha=head_sha,
            pr_merged=True,
            head_repo_full_name="Kaleaon/Linkpoint-Android",
            base_repo_full_name="Kaleaon/Linkpoint-Android",
            other_open_pr_numbers=[1603],
            current_ref_sha=head_sha,
        )
        self.assertEqual(d_self_only.action, "delete_merged_pr")

        # Already deleted remote ref -> skip_already_deleted
        d_gone = prune_merged_branches.classify_pr_close(
            branch="stitch/already-gone",
            pr_number=1605,
            pr_head_sha=head_sha,
            pr_merged=True,
            head_repo_full_name="Kaleaon/Linkpoint-Android",
            base_repo_full_name="Kaleaon/Linkpoint-Android",
            current_ref_sha=None,
        )
        self.assertEqual(d_gone.action, "skip_already_deleted")

        # Newer commit pushed after merge -> skip_post_merge_commits
        d_post_merge = prune_merged_branches.classify_pr_close(
            branch="stitch/pr1592",
            pr_number=1592,
            pr_head_sha=head_sha,
            pr_merged=True,
            head_repo_full_name="Kaleaon/Linkpoint-Android",
            base_repo_full_name="Kaleaon/Linkpoint-Android",
            current_ref_sha=moved_sha,
        )
        self.assertEqual(d_post_merge.action, "skip_post_merge_commits")

        # Newer commit pushed after unmerged close -> skip_sha_mismatch
        d_mismatch = prune_merged_branches.classify_pr_close(
            branch="stitch/pr1577",
            pr_number=1577,
            pr_head_sha=head_sha,
            pr_merged=False,
            head_repo_full_name="Kaleaon/Linkpoint-Android",
            base_repo_full_name="Kaleaon/Linkpoint-Android",
            current_ref_sha=moved_sha,
        )
        self.assertEqual(d_mismatch.action, "skip_sha_mismatch")

    def test_classify_post_merge_push_cases(self) -> None:
        sha = "c" * 40
        open_pr = prune_merged_branches.PullRequestInfo(
            number=1700,
            state="open",
            head_ref="stitch/active",
            head_sha=sha,
        )
        merged_pr = prune_merged_branches.PullRequestInfo(
            number=1592,
            state="closed",
            head_ref="stitch/pr1592",
            head_sha="a" * 40,
            merged=True,
            merged_at="2026-12-17T10:00:00Z",
        )
        closed_unmerged_pr = prune_merged_branches.PullRequestInfo(
            number=1577,
            state="closed",
            head_ref="stitch/pr1577",
            head_sha="a" * 40,
            merged=False,
            closed_at="2026-12-17T10:00:00Z",
        )

        self.assertEqual(
            prune_merged_branches.classify_post_merge_push(
                branch="stitch/pr1592", pushed_sha=sha, deleted=True
            ).action,
            "skip_deleted_ref",
        )
        self.assertEqual(
            prune_merged_branches.classify_post_merge_push(
                branch="stitch/pr1592", pushed_sha=prune_merged_branches.ZERO_SHA
            ).action,
            "skip_deleted_ref",
        )
        self.assertEqual(
            prune_merged_branches.classify_post_merge_push(
                branch="import-build", pushed_sha=sha, closed_prs=[merged_pr]
            ).action,
            "skip_protected",
        )
        self.assertEqual(
            prune_merged_branches.classify_post_merge_push(
                branch="stitch/active", pushed_sha=sha, open_prs=[open_pr], closed_prs=[merged_pr]
            ).action,
            "skip_open_pr",
        )
        self.assertEqual(
            prune_merged_branches.classify_post_merge_push(
                branch="stitch/pr1577", pushed_sha=sha, closed_prs=[closed_unmerged_pr]
            ).action,
            "skip_no_merged_pr",
        )
        warn = prune_merged_branches.classify_post_merge_push(
            branch="stitch/pr1592", pushed_sha=sha, closed_prs=[merged_pr]
        )
        self.assertEqual(warn.action, "warn_post_merge_push")
        self.assertIsNotNone(warn.pr)
        assert warn.pr is not None
        self.assertEqual(warn.pr.number, 1592)

    def test_classify_reconciliation_branch_protects_post_merge_commits_in_both_modes(self) -> None:
        merged_sha = "1" * 40
        post_merge_sha = "2" * 40
        merged_pr = prune_merged_branches.PullRequestInfo(
            number=1518,
            state="closed",
            head_ref="stitch/resurrected",
            head_sha=merged_sha,
            merged=True,
            merged_at="2026-12-10T00:00:00Z",
        )

        # Exact squash-merged SHA -> delete_merged_pr in merged mode, skipped in stale mode
        d_exact = prune_merged_branches.classify_reconciliation_branch(
            branch="stitch/resurrected",
            current_sha=merged_sha,
            is_git_merged=False,
            open_pr_branches=set(),
            closed_prs=[merged_pr],
            stale_mode=False,
        )
        self.assertEqual(d_exact.action, "delete_merged_pr")

        # Post-merge commit -> skip_post_merge_commits in BOTH merged mode and stale mode (even 800 commits behind)
        for stale_mode in (False, True):
            d_post = prune_merged_branches.classify_reconciliation_branch(
                branch="stitch/resurrected",
                current_sha=post_merge_sha,
                is_git_merged=False,
                open_pr_branches=set(),
                closed_prs=[merged_pr],
                stale_mode=stale_mode,
                commits_behind=800,
                min_commits_behind=500,
            )
            self.assertEqual(d_post.action, "skip_post_merge_commits", msg=f"stale_mode={stale_mode}")

        # Stale PR-less branch >= threshold -> delete_stale_prless
        d_stale = prune_merged_branches.classify_reconciliation_branch(
            branch="fix/ci-compile-sdk-37-1",
            current_sha=post_merge_sha,
            is_git_merged=False,
            open_pr_branches=set(),
            closed_prs=[],
            stale_mode=True,
            commits_behind=550,
            min_commits_behind=500,
        )
        self.assertEqual(d_stale.action, "delete_stale_prless")

    def test_handle_pr_close_deletes_safe_branch_and_skips_fork_without_api_calls(self) -> None:
        tmpdir = Path(self.enterContext(tempfile.TemporaryDirectory()))
        summary = tmpdir / "summary.md"
        head_sha = "d" * 40

        # Fork PR makes zero GitHub API calls
        with mock.patch("urllib.request.urlopen") as mock_open:
            rc = prune_merged_branches.handle_pr_close(
                repo="Kaleaon/Linkpoint-Android",
                pr_number=1610,
                head_ref="stitch/fork-fix",
                head_sha=head_sha,
                head_repo="ForkUser/Linkpoint-Android",
                pr_merged=True,
                summary_file=summary,
            )
        self.assertEqual(rc, 0)
        mock_open.assert_not_called()
        self.assertIn("skip_fork", summary.read_text(encoding="utf-8"))

        # Safe same-repo PR deletes branch and logs 40-char recovery SHA
        summary2 = tmpdir / "summary2.md"

        class _FakeResp:
            def __init__(self, payload: object, status: int = 200) -> None:
                self._body = json.dumps(payload).encode("utf-8") if payload is not None else b""
                self.status = status

            def read(self) -> bytes:
                return self._body

            def __enter__(self) -> _FakeResp:
                return self

            def __exit__(self, *args: object) -> None:
                return None

        responses = [
            _FakeResp([]),  # GET open PRs for branch
            _FakeResp({"object": {"sha": head_sha}}),  # GET git/ref/heads/...
            _FakeResp(None, status=204),  # DELETE git/refs/heads/...
        ]
        with mock.patch("urllib.request.urlopen", side_effect=responses) as mock_open:
            rc2 = prune_merged_branches.handle_pr_close(
                repo="Kaleaon/Linkpoint-Android",
                pr_number=1611,
                head_ref="stitch/squash-merged-branch",
                head_sha=head_sha,
                head_repo="Kaleaon/Linkpoint-Android",
                pr_merged=True,
                token="tok",
                summary_file=summary2,
            )
        self.assertEqual(rc2, 0)
        self.assertEqual(mock_open.call_count, 3)
        summary_text = summary2.read_text(encoding="utf-8")
        self.assertIn("`deleted`", summary_text)
        self.assertIn(f"git push origin {head_sha}:refs/heads/stitch/squash-merged-branch", summary_text)

    def test_handle_pr_close_is_idempotent_on_404_and_fails_closed_on_api_error(self) -> None:
        head_sha = "e" * 40

        class _FakeResp:
            def __init__(self, payload: object) -> None:
                self._body = json.dumps(payload).encode("utf-8")
                self.status = 200

            def read(self) -> bytes:
                return self._body

            def __enter__(self) -> _FakeResp:
                return self

            def __exit__(self, *args: object) -> None:
                return None

        not_found = urllib.error.HTTPError(
            url="https://api.github.com/repos/Kaleaon/Linkpoint-Android/git/ref/heads/stitch/gone",
            code=404,
            msg="Not Found",
            hdrs=None,  # type: ignore[arg-type]
            fp=io.BytesIO(b'{"message": "Not Found"}'),
        )
        with mock.patch("urllib.request.urlopen", side_effect=[_FakeResp([]), not_found]):
            rc = prune_merged_branches.handle_pr_close(
                repo="Kaleaon/Linkpoint-Android",
                pr_number=1612,
                head_ref="stitch/gone",
                head_sha=head_sha,
                head_repo="Kaleaon/Linkpoint-Android",
                pr_merged=True,
                token="tok",
            )
        self.assertEqual(rc, 0)

        server_err = urllib.error.HTTPError(
            url="https://api.github.com/repos/Kaleaon/Linkpoint-Android/pulls",
            code=500,
            msg="Internal Server Error",
            hdrs=None,  # type: ignore[arg-type]
            fp=io.BytesIO(b'{"message": "boom"}'),
        )
        with mock.patch("urllib.request.urlopen", side_effect=server_err):
            with self.assertRaises(prune_merged_branches.PruneError):
                prune_merged_branches.handle_pr_close(
                    repo="Kaleaon/Linkpoint-Android",
                    pr_number=1613,
                    head_ref="stitch/fail-closed",
                    head_sha=head_sha,
                    head_repo="Kaleaon/Linkpoint-Android",
                    pr_merged=True,
                    token="tok",
                )

    def test_handle_post_merge_push_fast_path_and_warning_comment(self) -> None:
        tmpdir = Path(self.enterContext(tempfile.TemporaryDirectory()))
        summary = tmpdir / "push-summary.md"
        pushed_sha = "7" * 40
        merged_sha = "6" * 40

        class _FakeResp:
            def __init__(self, payload: object, status: int = 200) -> None:
                self._body = json.dumps(payload).encode("utf-8")
                self.status = status

            def read(self) -> bytes:
                return self._body

            def __enter__(self) -> _FakeResp:
                return self

            def __exit__(self, *args: object) -> None:
                return None

        # Fast path: branch with active open PR makes only 1 bounded API call and returns 0
        open_pr_payload = [{"number": 1701, "state": "open", "head": {"ref": "stitch/active", "sha": pushed_sha}}]
        with mock.patch("urllib.request.urlopen", side_effect=[_FakeResp(open_pr_payload)]) as mock_open:
            rc_open = prune_merged_branches.handle_post_merge_push(
                repo="Kaleaon/Linkpoint-Android",
                branch="stitch/active",
                pushed_sha=pushed_sha,
                token="tok",
            )
        self.assertEqual(rc_open, 0)
        self.assertEqual(mock_open.call_count, 1)
        req_url = mock_open.call_args_list[0].args[0].full_url
        self.assertIn("per_page=1", req_url)

        # Post-merge push: posts warning comment with commit SHA and follow-up PR instructions, never deletes
        closed_pr_payload = [
            {
                "number": 1592,
                "state": "closed",
                "merged_at": "2026-12-17T09:00:00Z",
                "head": {"ref": "stitch/pr1592", "sha": merged_sha},
            }
        ]
        posted_bodies: list[str] = []

        def _fake_urlopen(req: urllib.request.Request, timeout: int = 30) -> _FakeResp:
            if req.method == "POST":
                assert req.data is not None
                posted_bodies.append(json.loads(req.data.decode("utf-8"))["body"])
                return _FakeResp({"id": 999}, status=201)
            if "state=open" in req.full_url:
                return _FakeResp([])
            if "state=closed" in req.full_url:
                return _FakeResp(closed_pr_payload)
            if "/issues/1592/comments" in req.full_url:
                return _FakeResp([])
            raise AssertionError(f"unexpected request: {req.method} {req.full_url}")

        with mock.patch("urllib.request.urlopen", side_effect=_fake_urlopen):
            rc_warn = prune_merged_branches.handle_post_merge_push(
                repo="Kaleaon/Linkpoint-Android",
                branch="stitch/pr1592",
                pushed_sha=pushed_sha,
                actor="dev-bot",
                token="tok",
                summary_file=summary,
            )
        self.assertEqual(rc_warn, 0)
        self.assertEqual(len(posted_bodies), 1)
        self.assertIn(pushed_sha, posted_bodies[0])
        self.assertIn("PR #1592", posted_bodies[0])
        self.assertIn("follow-up pull request", posted_bodies[0].lower())
        self.assertIn("cherry-pick", posted_bodies[0])
        self.assertIn(pushed_sha, summary.read_text(encoding="utf-8"))

        # Idempotent retry: skips duplicate comment when marker already exists
        existing_comment = [{"body": posted_bodies[0]}]

        def _fake_urlopen_duplicate(req: urllib.request.Request, timeout: int = 30) -> _FakeResp:
            if req.method == "POST":
                raise AssertionError("should not post duplicate comment")
            if "state=open" in req.full_url:
                return _FakeResp([])
            if "state=closed" in req.full_url:
                return _FakeResp(closed_pr_payload)
            if "/issues/1592/comments" in req.full_url:
                return _FakeResp(existing_comment)
            raise AssertionError(f"unexpected request: {req.method} {req.full_url}")

        with mock.patch("urllib.request.urlopen", side_effect=_fake_urlopen_duplicate):
            rc_dup = prune_merged_branches.handle_post_merge_push(
                repo="Kaleaon/Linkpoint-Android",
                branch="stitch/pr1592",
                pushed_sha=pushed_sha,
                token="tok",
            )
        self.assertEqual(rc_dup, 0)

    def test_daily_reconciliation_prunes_squash_merged_and_closed_prs_while_preserving_post_merge_commits(
        self,
    ) -> None:
        work, shas = self._setup_stale_unmerged_repo()
        initial_sha = self._git(work, "rev-list", "--max-parents=0", "origin/main")

        # Squash-merged branch (unmerged in git history, matches merged PR head SHA)
        self._git(work, "checkout", "-b", "stitch/squash-merged-pr", initial_sha)
        squash_sha = self._commit_file(work, "squash.txt", "squash\n", "squash feature")
        self._git(work, "push", "-u", "origin", "stitch/squash-merged-pr")

        # Closed-unmerged non-stitch branch (matches closed PR head SHA)
        self._git(work, "checkout", "-b", "fix/closed-unmerged-pr", initial_sha)
        closed_sha = self._commit_file(work, "closed.txt", "closed\n", "abandoned fix")
        self._git(work, "push", "-u", "origin", "fix/closed-unmerged-pr")

        # Resurrected post-merge branch (5 commits behind main, moved past merged PR head SHA)
        self._git(work, "checkout", "-b", "stitch/resurrected-post-merge", initial_sha)
        merged_head_sha = self._commit_file(work, "part1.txt", "part1\n", "merged part")
        post_merge_sha = self._commit_file(work, "part2.txt", "part2\n", "post-merge bugfix")
        self._git(work, "push", "-u", "origin", "stitch/resurrected-post-merge")

        self._git(work, "checkout", "main")
        self._git(work, "fetch", "--prune", "origin")

        open_pr_branch = "stitch/raise-minsdk-29-remove-legacy-shims-jm0-567fa696-a484-4b13-8cbf-ad895c5b9d8c"
        open_prs_file = work / "open_prs.json"
        open_prs_file.write_text(json.dumps([open_pr_branch]), encoding="utf-8")

        closed_prs_file = work / "closed_prs.json"
        closed_prs_file.write_text(
            json.dumps(
                [
                    {
                        "number": 1590,
                        "state": "closed",
                        "merged_at": "2026-12-16T00:00:00Z",
                        "head": {"ref": "stitch/squash-merged-pr", "sha": squash_sha},
                    },
                    {
                        "number": 1577,
                        "state": "closed",
                        "merged_at": None,
                        "closed_at": "2026-12-15T00:00:00Z",
                        "head": {"ref": "fix/closed-unmerged-pr", "sha": closed_sha},
                    },
                    {
                        "number": 1592,
                        "state": "closed",
                        "merged_at": "2026-12-14T00:00:00Z",
                        "head": {"ref": "stitch/resurrected-post-merge", "sha": merged_head_sha},
                    },
                ]
            ),
            encoding="utf-8",
        )

        # Step 1: Default (merged/closed PR) reconciliation with --prefix ""
        merged_res = subprocess.run(
            [
                sys.executable,
                str(PRUNE_PY_SCRIPT),
                "--prefix",
                "",
                "--open-pr-branches-file",
                str(open_prs_file),
                "--closed-prs-file",
                str(closed_prs_file),
            ],
            cwd=work,
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(merged_res.returncode, 0, msg=merged_res.stderr)
        self.assertIn("Deleted 2/2 merged branch(es)", merged_res.stdout)
        self.assertIn("skipped_post_merge_commits=1", merged_res.stdout)
        self.assertIn(f"sha={post_merge_sha}; post-merge commits beyond PR #1592", merged_res.stdout)

        self._git(work, "fetch", "--prune", "origin")
        after_merged = self._git(work, "branch", "-r")
        self.assertNotIn("origin/stitch/squash-merged-pr", after_merged)
        self.assertNotIn("origin/fix/closed-unmerged-pr", after_merged)
        self.assertIn("origin/stitch/resurrected-post-merge", after_merged)
        self.assertIn("origin/fix/legacy-stale-branch", after_merged)

        # Step 2: Stale PR-less sweep with --prefix "" deletes PR-less stale branches (including fix/*)
        # while STILL preserving stitch/resurrected-post-merge even though it is 5 commits behind main!
        stale_res = subprocess.run(
            [
                sys.executable,
                str(PRUNE_PY_SCRIPT),
                "--prune-stale-without-pr",
                "--min-commits-behind",
                "4",
                "--prefix",
                "",
                "--open-pr-branches-file",
                str(open_prs_file),
                "--closed-prs-file",
                str(closed_prs_file),
            ],
            cwd=work,
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(stale_res.returncode, 0, msg=stale_res.stderr)
        self.assertIn("Deleted 2/2 stale unmerged PR-less branch(es)", stale_res.stdout)
        self.assertIn("skipped_post_merge_commits=1", stale_res.stdout)

        self._git(work, "fetch", "--prune", "origin")
        after_stale = self._git(work, "branch", "-r")
        self.assertNotIn("origin/stitch/abandoned-old-branch", after_stale)
        self.assertNotIn("origin/fix/legacy-stale-branch", after_stale)
        self.assertIn("origin/stitch/resurrected-post-merge", after_stale)
        self.assertIn(f"origin/{open_pr_branch}", after_stale)
        self.assertIn("origin/stitch/recent-branch", after_stale)
        self.assertIn("origin/stitch/pr-assets", after_stale)
        self.assertIn("origin/main", after_stale)

    def test_workflows_configure_event_cleanup_and_full_prefix_reconciliation(self) -> None:
        pr_cleanup_wf = (REPO_ROOT / ".github/workflows/pr-branch-cleanup.yml").read_text(encoding="utf-8")
        self.assertIn("pull_request:", pr_cleanup_wf)
        self.assertIn("types: [closed]", pr_cleanup_wf)
        self.assertIn("push:", pr_cleanup_wf)
        self.assertIn("branches-ignore:", pr_cleanup_wf)
        self.assertNotIn("pull_request_target", pr_cleanup_wf)
        self.assertIn("contents: write", pr_cleanup_wf)
        self.assertIn("pull-requests: write", pr_cleanup_wf)
        self.assertIn("--handle-pr-close", pr_cleanup_wf)
        self.assertIn("--handle-post-merge-push", pr_cleanup_wf)
        self.assertIn("cancel-in-progress: false", pr_cleanup_wf)

        # post-merge-push-guard runs with pull-requests: write, so it must check out the
        # trusted default branch helper script without persisting git credentials.
        post_merge_section = pr_cleanup_wf.split("post-merge-push-guard:", 1)[1]
        post_merge_checkout = post_merge_section.split("Warn on push to already-merged PR branch", 1)[0]
        self.assertIn("Check out default branch helper script", post_merge_checkout)
        self.assertIn("ref: ${{ github.event.repository.default_branch }}", post_merge_checkout)
        self.assertIn("persist-credentials: false", post_merge_checkout)

        hygiene_wf = (REPO_ROOT / ".github/workflows/branch-hygiene.yml").read_text(encoding="utf-8")
        self.assertGreaterEqual(hygiene_wf.count('--prefix ""'), 2)
        self.assertIn("--report-json", hygiene_wf)
        self.assertIn("render_hygiene_triage_markdown", hygiene_wf)
        self.assertIn("workflow_dispatch:", pr_cleanup_wf)
        self.assertIn("--fetch", post_merge_section)
        self.assertIn("contents: write", post_merge_section)

    def test_evaluate_tree_equivalence_noop_clean_conflict_and_error(self) -> None:
        _, work = self._setup_repo_with_remote()
        base_sha = self._git(work, "rev-parse", "origin/main")

        # 1. Merge-only no-op: squash-merged branch that later merged origin/main
        self._git(work, "checkout", "-b", "stitch/merge-only-noop", base_sha)
        self._commit_file(work, "feature_a.txt", "alpha\n", "feature a")
        # Land the same file on main (simulating squash merge + extra main commit)
        self._git(work, "checkout", "main")
        self._commit_file(work, "feature_a.txt", "alpha\n", "squash merge feature a")
        self._commit_file(work, "main_extra.txt", "extra\n", "extra main commit")
        self._git(work, "push", "origin", "main")
        self._git(work, "checkout", "stitch/merge-only-noop")
        self._git(work, "merge", "--no-ff", "origin/main", "-m", "Merge origin/main")
        self._git(work, "push", "-u", "origin", "stitch/merge-only-noop")

        # 2. Already-landed patch no-op: branch with commit whose diff is already on main
        self._git(work, "checkout", "-b", "stitch/already-landed-noop", base_sha)
        self._commit_file(work, "feature_a.txt", "alpha\n", "already landed patch")
        self._git(work, "push", "-u", "origin", "stitch/already-landed-noop")

        # 3. Non-empty clean diff
        self._git(work, "checkout", "-b", "stitch/clean-diff", base_sha)
        self._commit_file(work, "clean_fix.txt", "fix\n", "clean review fix")
        self._git(work, "push", "-u", "origin", "stitch/clean-diff")

        # 4. Conflicting diff
        self._git(work, "checkout", "-b", "stitch/conflict-diff", base_sha)
        self._commit_file(work, "feature_a.txt", "conflicting content\n", "conflicting change")
        self._git(work, "push", "-u", "origin", "stitch/conflict-diff")

        self._git(work, "checkout", "main")
        self._git(work, "fetch", "--prune", "origin")

        ev_merge_noop = prune_merged_branches.evaluate_tree_equivalence(
            "origin/main", "origin/stitch/merge-only-noop", cwd=work
        )
        self.assertEqual(ev_merge_noop.status, "noop")
        self.assertTrue(ev_merge_noop.is_noop)
        self.assertEqual(ev_merge_noop.merged_tree_oid, ev_merge_noop.base_tree_oid)

        ev_landed_noop = prune_merged_branches.evaluate_tree_equivalence(
            "origin/main", "origin/stitch/already-landed-noop", cwd=work
        )
        self.assertEqual(ev_landed_noop.status, "noop")
        self.assertTrue(ev_landed_noop.is_noop)

        ev_clean = prune_merged_branches.evaluate_tree_equivalence(
            "origin/main", "origin/stitch/clean-diff", cwd=work
        )
        self.assertEqual(ev_clean.status, "clean")
        self.assertTrue(ev_clean.is_clean_diff)
        self.assertNotEqual(ev_clean.merged_tree_oid, ev_clean.base_tree_oid)

        ev_conflict = prune_merged_branches.evaluate_tree_equivalence(
            "origin/main", "origin/stitch/conflict-diff", cwd=work
        )
        self.assertEqual(ev_conflict.status, "conflict")
        self.assertTrue(ev_conflict.is_conflict)
        self.assertFalse(ev_conflict.is_noop)

        ev_error = prune_merged_branches.evaluate_tree_equivalence(
            "origin/main", "origin/stitch/does-not-exist", cwd=work
        )
        self.assertEqual(ev_error.status, "error")
        self.assertFalse(ev_error.is_noop)

    def test_classify_reconciliation_branch_noop_and_fail_closed(self) -> None:
        merged_sha = "1" * 40
        moved_sha = "2" * 40
        merged_pr = prune_merged_branches.PullRequestInfo(
            number=1898,
            state="closed",
            head_ref="stitch/merged-pr",
            head_sha=merged_sha,
            merged=True,
            merged_at="2026-12-18T16:44:33Z",
        )
        closed_pr = prune_merged_branches.PullRequestInfo(
            number=1577,
            state="closed",
            head_ref="stitch/closed-pr",
            head_sha=merged_sha,
            merged=False,
            closed_at="2026-12-10T00:00:00Z",
        )
        noop_eval = prune_merged_branches.TreeMergeEvaluation(
            status="noop", merged_tree_oid="a" * 40, base_tree_oid="a" * 40
        )
        clean_eval = prune_merged_branches.TreeMergeEvaluation(
            status="clean", merged_tree_oid="b" * 40, base_tree_oid="a" * 40
        )
        conflict_eval = prune_merged_branches.TreeMergeEvaluation(
            status="conflict", base_tree_oid="a" * 40, detail="CONFLICT"
        )
        error_eval = prune_merged_branches.TreeMergeEvaluation(status="error", detail="git error")

        # Merged PR + noop -> delete_post_merge_noop (skipped in stale_mode)
        self.assertEqual(
            prune_merged_branches.classify_reconciliation_branch(
                branch="stitch/merged-pr",
                current_sha=moved_sha,
                is_git_merged=False,
                open_pr_branches=set(),
                closed_prs=[merged_pr],
                stale_mode=False,
                tree_eval=noop_eval,
            ).action,
            "delete_post_merge_noop",
        )
        self.assertEqual(
            prune_merged_branches.classify_reconciliation_branch(
                branch="stitch/merged-pr",
                current_sha=moved_sha,
                is_git_merged=False,
                open_pr_branches=set(),
                closed_prs=[merged_pr],
                stale_mode=True,
                tree_eval=noop_eval,
            ).action,
            "skip_handled_by_pr_reconciliation",
        )

        # Closed PR + noop -> delete_closed_pr_noop (skipped in stale_mode)
        self.assertEqual(
            prune_merged_branches.classify_reconciliation_branch(
                branch="stitch/closed-pr",
                current_sha=moved_sha,
                is_git_merged=False,
                open_pr_branches=set(),
                closed_prs=[closed_pr],
                stale_mode=False,
                tree_eval=noop_eval,
            ).action,
            "delete_closed_pr_noop",
        )
        self.assertEqual(
            prune_merged_branches.classify_reconciliation_branch(
                branch="stitch/closed-pr",
                current_sha=moved_sha,
                is_git_merged=False,
                open_pr_branches=set(),
                closed_prs=[closed_pr],
                stale_mode=True,
                tree_eval=noop_eval,
            ).action,
            "skip_handled_by_pr_reconciliation",
        )

        # Fail closed on clean, conflict, error, or None
        for ev in (clean_eval, conflict_eval, error_eval, None):
            self.assertEqual(
                prune_merged_branches.classify_reconciliation_branch(
                    branch="stitch/merged-pr",
                    current_sha=moved_sha,
                    is_git_merged=False,
                    open_pr_branches=set(),
                    closed_prs=[merged_pr],
                    tree_eval=ev,
                ).action,
                "skip_post_merge_commits",
            )
            self.assertEqual(
                prune_merged_branches.classify_reconciliation_branch(
                    branch="stitch/closed-pr",
                    current_sha=moved_sha,
                    is_git_merged=False,
                    open_pr_branches=set(),
                    closed_prs=[closed_pr],
                    tree_eval=ev,
                ).action,
                "skip_sha_mismatch",
            )

    def test_reconciliation_prunes_post_merge_and_closed_noops_and_renders_triage_report(self) -> None:
        _, work = self._setup_repo_with_remote()
        # Delete the default merged-feature branch first so counts are isolated to this test.
        self._git(work, "push", "origin", "--delete", "stitch/merged-feature")
        self._git(work, "fetch", "--prune", "origin")
        base_sha = self._git(work, "rev-parse", "origin/main")

        # Land base files on main to simulate squash-merged PRs and later main commits
        self._git(work, "checkout", "-b", "stitch/merge-only-noop", base_sha)
        pr1_head = self._commit_file(work, "pr1.txt", "pr1\n", "pr1 commit")

        self._git(work, "checkout", "-b", "stitch/already-landed-noop", base_sha)
        pr2_head = self._commit_file(work, "pr2.txt", "pr2\n", "pr2 commit")
        pr2_post_sha = self._commit_file(work, "pr2_fix.txt", "pr2 fix\n", "already landed fix")
        self._git(work, "push", "-u", "origin", "stitch/already-landed-noop")

        self._git(work, "checkout", "-b", "stitch/closed-pr-noop", base_sha)
        pr3_head = self._commit_file(work, "pr3.txt", "pr3\n", "closed pr commit")
        pr3_moved_sha = self._commit_file(work, "pr3_more.txt", "pr3 more\n", "already on main")
        self._git(work, "push", "-u", "origin", "stitch/closed-pr-noop")

        self._git(work, "checkout", "-b", "stitch/post-merge-clean", base_sha)
        pr4_head = self._commit_file(work, "pr4.txt", "pr4\n", "pr4 commit")
        pr4_post_sha = self._commit_file(work, "pr4_review_fix.txt", "review fix\n", "clean post-merge fix")
        self._git(work, "push", "-u", "origin", "stitch/post-merge-clean")

        self._git(work, "checkout", "-b", "stitch/post-merge-conflict", base_sha)
        pr5_head = self._commit_file(work, "pr5.txt", "pr5\n", "pr5 commit")
        pr5_post_sha = self._commit_file(work, "conflict.txt", "branch version\n", "conflicting post-merge fix")
        self._git(work, "push", "-u", "origin", "stitch/post-merge-conflict")

        self._git(work, "checkout", "-b", "stitch/closed-pr-1577", base_sha)
        pr1577_head = self._commit_file(work, "pr1577.txt", "old\n", "closed pr 1577")
        pr1577_moved_sha = self._commit_file(work, "conflict.txt", "pr1577 conflict\n", "pr1577 newer commit")
        self._git(work, "push", "-u", "origin", "stitch/closed-pr-1577")

        # Advance main with squash-merged contents of pr1, pr2+pr2_fix, pr3+pr3_more, pr4, pr5, and conflict.txt
        self._git(work, "checkout", "main")
        self._commit_file(work, "pr1.txt", "pr1\n", "squash pr1")
        self._commit_file(work, "pr2.txt", "pr2\n", "squash pr2")
        self._commit_file(work, "pr2_fix.txt", "pr2 fix\n", "landed pr2 fix")
        self._commit_file(work, "pr3.txt", "pr3\n", "landed pr3")
        self._commit_file(work, "pr3_more.txt", "pr3 more\n", "landed pr3 more")
        self._commit_file(work, "pr4.txt", "pr4\n", "squash pr4")
        self._commit_file(work, "pr5.txt", "pr5\n", "squash pr5")
        self._commit_file(work, "conflict.txt", "main version\n", "main conflict file")
        self._git(work, "push", "origin", "main")

        # Merge origin/main into stitch/merge-only-noop to create a merge-only no-op branch
        self._git(work, "checkout", "stitch/merge-only-noop")
        self._git(work, "merge", "--no-ff", "origin/main", "-m", "Merge origin/main")
        pr1_merge_sha = self._git(work, "rev-parse", "HEAD")
        self._git(work, "push", "-u", "origin", "stitch/merge-only-noop")

        self._git(work, "checkout", "main")
        self._git(work, "fetch", "--prune", "origin")

        open_prs_file = work / "open_prs.json"
        open_prs_file.write_text("[]", encoding="utf-8")
        closed_prs_file = work / "closed_prs.json"
        closed_prs_file.write_text(
            json.dumps(
                [
                    {"number": 2001, "state": "closed", "merged_at": "2026-12-18T00:00:00Z", "head": {"ref": "stitch/merge-only-noop", "sha": pr1_head}},
                    {"number": 2002, "state": "closed", "merged_at": "2026-12-18T00:00:00Z", "head": {"ref": "stitch/already-landed-noop", "sha": pr2_head}},
                    {"number": 2003, "state": "closed", "merged_at": None, "closed_at": "2026-12-18T00:00:00Z", "head": {"ref": "stitch/closed-pr-noop", "sha": pr3_head}},
                    {"number": 1898, "state": "closed", "merged_at": "2026-12-18T00:00:00Z", "head": {"ref": "stitch/post-merge-clean", "sha": pr4_head}},
                    {"number": 1899, "state": "closed", "merged_at": "2026-12-18T00:00:00Z", "head": {"ref": "stitch/post-merge-conflict", "sha": pr5_head}},
                    {"number": 1577, "state": "closed", "merged_at": None, "closed_at": "2026-12-10T00:00:00Z", "head": {"ref": "stitch/closed-pr-1577", "sha": pr1577_head}},
                ]
            ),
            encoding="utf-8",
        )

        dry_report_path = work / "dry_report.json"
        dry = subprocess.run(
            [
                sys.executable,
                str(PRUNE_PY_SCRIPT),
                "--prefix",
                "",
                "--open-pr-branches-file",
                str(open_prs_file),
                "--closed-prs-file",
                str(closed_prs_file),
                "--report-json",
                str(dry_report_path),
                "--dry-run",
            ],
            cwd=work,
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(dry.returncode, 0, msg=dry.stderr)
        self.assertIn("Dry-run: 3 merged branch(es) eligible", dry.stdout)
        self.assertIn("reason=delete_post_merge_noop", dry.stdout)
        self.assertIn("reason=delete_closed_pr_noop", dry.stdout)

        dry_report = json.loads(dry_report_path.read_text(encoding="utf-8"))
        self.assertEqual(dry_report["eligible_by_reason"]["delete_post_merge_noop"], 2)
        self.assertEqual(dry_report["eligible_by_reason"]["delete_closed_pr_noop"], 1)

        live_report_path = work / "live_report.json"
        live = subprocess.run(
            [
                sys.executable,
                str(PRUNE_PY_SCRIPT),
                "--prefix",
                "",
                "--open-pr-branches-file",
                str(open_prs_file),
                "--closed-prs-file",
                str(closed_prs_file),
                "--report-json",
                str(live_report_path),
            ],
            cwd=work,
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(live.returncode, 0, msg=live.stderr)
        self.assertIn("Deleted 3/3 merged branch(es)", live.stdout)
        # Verify 40-char recovery SHAs logged for all deleted no-ops
        self.assertIn(f"git push origin {pr1_merge_sha}:refs/heads/stitch/merge-only-noop", live.stdout)
        self.assertIn(f"git push origin {pr2_post_sha}:refs/heads/stitch/already-landed-noop", live.stdout)
        self.assertIn(f"git push origin {pr3_moved_sha}:refs/heads/stitch/closed-pr-noop", live.stdout)

        # Verify remote branches after live deletion
        self._git(work, "fetch", "--prune", "origin")
        remaining = self._git(work, "branch", "-r")
        self.assertNotIn("origin/stitch/merge-only-noop", remaining)
        self.assertNotIn("origin/stitch/already-landed-noop", remaining)
        self.assertNotIn("origin/stitch/closed-pr-noop", remaining)
        self.assertIn("origin/stitch/post-merge-clean", remaining)
        self.assertIn("origin/stitch/post-merge-conflict", remaining)
        self.assertIn("origin/stitch/closed-pr-1577", remaining)

        # Verify triage report JSON and rendered Markdown
        live_report = json.loads(live_report_path.read_text(encoding="utf-8"))
        self.assertEqual(live_report["deleted_by_reason"]["delete_post_merge_noop"], 2)
        self.assertEqual(live_report["deleted_by_reason"]["delete_closed_pr_noop"], 1)
        triage_md = "\n".join(prune_merged_branches.render_hygiene_triage_markdown(live_report, dry_run=False))
        self.assertIn("Deleted post-merge no-op branches (`delete_post_merge_noop`):** `2`", triage_md)
        self.assertIn("Deleted closed-PR no-op branches (`delete_closed_pr_noop`):** `1`", triage_md)
        self.assertIn("##### Cleanly Recoverable Post-Merge Branches (1)", triage_md)
        self.assertIn("##### Conflicting / Manual-Rebase Post-Merge Branches (1)", triage_md)
        self.assertIn("##### Closed-PR SHA-Mismatch Branches (1)", triage_md)
        self.assertIn(f"| #1898 | `stitch/post-merge-clean` | `{pr4_post_sha}` |", triage_md)
        self.assertIn(f"| #1899 | `stitch/post-merge-conflict` | `{pr5_post_sha}` |", triage_md)
        self.assertIn(f"| #1577 | `stitch/closed-pr-1577` | `{pr1577_moved_sha}` |", triage_md)

    def test_handle_post_merge_push_noop_clean_recovery_idempotent_dry_run_and_conflict(self) -> None:
        _, work = self._setup_repo_with_remote()
        base_sha = self._git(work, "rev-parse", "origin/main")

        # Create 3 post-merge branches: noop, clean fix, and conflicting fix
        self._git(work, "checkout", "-b", "stitch/pr1898", base_sha)
        pr1898_merged_sha = self._commit_file(work, "base1898.txt", "base\n", "pr1898 original")
        pr1898_clean_sha = self._commit_file(work, "review_fix.txt", "fix +163/-10\n", "review fix")
        self._git(work, "push", "-u", "origin", "stitch/pr1898")

        self._git(work, "checkout", "-b", "stitch/pr1899", base_sha)
        pr1899_merged_sha = self._commit_file(work, "base1899.txt", "base\n", "pr1899 original")
        pr1899_conflict_sha = self._commit_file(work, "shared.txt", "branch conflict\n", "conflicting fix")
        self._git(work, "push", "-u", "origin", "stitch/pr1899")

        self._git(work, "checkout", "main")
        self._commit_file(work, "base1898.txt", "base\n", "squash pr1898")
        self._commit_file(work, "base1899.txt", "base\n", "squash pr1899")
        self._commit_file(work, "shared.txt", "main version\n", "main shared")
        self._git(work, "push", "origin", "main")

        # No-op branch: merges origin/main cleanly with zero tree diff
        self._git(work, "checkout", "-b", "stitch/pr1900", base_sha)
        pr1900_merged_sha = self._commit_file(work, "base1898.txt", "base\n", "pr1900 original")
        self._git(work, "merge", "--no-ff", "origin/main", "-m", "Merge origin/main")
        pr1900_noop_sha = self._git(work, "rev-parse", "HEAD")
        self._git(work, "push", "-u", "origin", "stitch/pr1900")
        self._git(work, "checkout", "main")
        self._git(work, "fetch", "--prune", "origin")

        class _FakeResp:
            def __init__(self, payload: object, status: int = 200) -> None:
                self._body = json.dumps(payload).encode("utf-8")
                self.status = status

            def read(self) -> bytes:
                return self._body

            def __enter__(self) -> _FakeResp:
                return self

            def __exit__(self, *args: object) -> None:
                return None

        # 1. No-op push: skips warning comment and makes zero POST calls
        closed_1900 = [
            {"number": 1900, "state": "closed", "merged_at": "2026-12-18T16:00:00Z", "head": {"ref": "stitch/pr1900", "sha": pr1900_merged_sha}}
        ]

        def _noop_urlopen(req: urllib.request.Request, timeout: int = 30) -> _FakeResp:
            if req.method == "POST":
                raise AssertionError(f"no-op push should not POST: {req.full_url}")
            if "state=open" in req.full_url:
                return _FakeResp([])
            if "state=closed" in req.full_url:
                return _FakeResp(closed_1900)
            raise AssertionError(f"unexpected request: {req.method} {req.full_url}")

        noop_summary = work / "noop_summary.md"
        with mock.patch("urllib.request.urlopen", side_effect=_noop_urlopen):
            rc_noop = prune_merged_branches.handle_post_merge_push(
                repo="Kaleaon/Linkpoint-Android",
                branch="stitch/pr1900",
                pushed_sha=pr1900_noop_sha,
                token="tok",
                cwd=work,
                summary_file=noop_summary,
            )
        self.assertEqual(rc_noop, 0)
        self.assertIn("No-Op Skipped", noop_summary.read_text(encoding="utf-8"))

        # 2. Clean non-empty push in dry-run mode: no branch pushed, no POST calls
        closed_1898 = [
            {"number": 1898, "state": "closed", "merged_at": "2026-12-18T16:44:33Z", "head": {"ref": "stitch/pr1898", "sha": pr1898_merged_sha}}
        ]

        def _dry_urlopen(req: urllib.request.Request, timeout: int = 30) -> _FakeResp:
            if req.method == "POST":
                raise AssertionError(f"dry-run should not POST: {req.full_url}")
            if "state=open" in req.full_url:
                return _FakeResp([])
            if "state=closed" in req.full_url:
                return _FakeResp(closed_1898)
            raise AssertionError(f"unexpected request: {req.method} {req.full_url}")

        dry_summary = work / "dry_recovery_summary.md"
        with mock.patch("urllib.request.urlopen", side_effect=_dry_urlopen):
            rc_dry = prune_merged_branches.handle_post_merge_push(
                repo="Kaleaon/Linkpoint-Android",
                branch="stitch/pr1898",
                pushed_sha=pr1898_clean_sha,
                token="tok",
                dry_run=True,
                cwd=work,
                summary_file=dry_summary,
            )
        self.assertEqual(rc_dry, 0)
        self.assertIn("dry-run: would push recovery commit to `follow-up/pr-1898`", dry_summary.read_text(encoding="utf-8"))
        self._git(work, "fetch", "--prune", "origin")
        self.assertNotIn("origin/follow-up/pr-1898", self._git(work, "branch", "-r"))

        # 3. Clean non-empty push in live mode: pushes follow-up/pr-1898, opens draft PR, links it on PR #1898
        created_prs: list[dict[str, object]] = []
        posted_comments: list[str] = []

        def _live_clean_urlopen(req: urllib.request.Request, timeout: int = 30) -> _FakeResp:
            if req.method == "POST" and req.full_url.endswith("/pulls"):
                assert req.data is not None
                payload = json.loads(req.data.decode("utf-8"))
                created_prs.append(payload)
                return _FakeResp(
                    {"number": 2100, "html_url": "https://github.com/Kaleaon/Linkpoint-Android/pull/2100"},
                    status=201,
                )
            if req.method == "POST" and "/issues/1898/comments" in req.full_url:
                assert req.data is not None
                posted_comments.append(json.loads(req.data.decode("utf-8"))["body"])
                return _FakeResp({"id": 777}, status=201)
            if "state=open" in req.full_url:
                return _FakeResp([])
            if "state=closed" in req.full_url:
                return _FakeResp(closed_1898)
            if "/git/ref/heads/follow-up/pr-1898" in req.full_url:
                raise urllib.error.HTTPError(
                    url=req.full_url,
                    code=404,
                    msg="Not Found",
                    hdrs=None,  # type: ignore[arg-type]
                    fp=io.BytesIO(b'{"message": "Not Found"}'),
                )
            if "/issues/1898/comments" in req.full_url:
                return _FakeResp([])
            raise AssertionError(f"unexpected request: {req.method} {req.full_url}")

        live_summary = work / "live_recovery_summary.md"
        with mock.patch("urllib.request.urlopen", side_effect=_live_clean_urlopen):
            rc_live = prune_merged_branches.handle_post_merge_push(
                repo="Kaleaon/Linkpoint-Android",
                branch="stitch/pr1898",
                pushed_sha=pr1898_clean_sha,
                actor="dev-bot",
                token="tok",
                cwd=work,
                summary_file=live_summary,
            )
        self.assertEqual(rc_live, 0)
        self.assertEqual(len(created_prs), 1)
        self.assertEqual(created_prs[0]["head"], "follow-up/pr-1898")
        self.assertEqual(created_prs[0]["base"], "main")
        self.assertTrue(created_prs[0]["draft"])
        self.assertEqual(len(posted_comments), 1)
        self.assertIn("#2100", posted_comments[0])
        self.assertIn("follow-up/pr-1898", posted_comments[0])

        # Verify follow-up/pr-1898 was pushed to bare remote with exact recovered file on top of main
        self._git(work, "fetch", "--prune", "origin")
        self.assertIn("origin/follow-up/pr-1898", self._git(work, "branch", "-r"))
        recovered_content = self._git(work, "show", "origin/follow-up/pr-1898:review_fix.txt")
        self.assertEqual(recovered_content, "fix +163/-10")
        parent_sha = self._git(work, "rev-parse", "origin/follow-up/pr-1898^")
        self.assertEqual(parent_sha, self._git(work, "rev-parse", "origin/main"))

        # 4. Idempotent repeat push: existing open draft PR #2100 is reused, no second PR opened
        repeat_comments: list[str] = []

        def _idempotent_urlopen(req: urllib.request.Request, timeout: int = 30) -> _FakeResp:
            if req.method == "POST" and req.full_url.endswith("/pulls"):
                raise AssertionError("must not create duplicate draft PR")
            if req.method == "POST" and "/issues/1898/comments" in req.full_url:
                assert req.data is not None
                repeat_comments.append(json.loads(req.data.decode("utf-8"))["body"])
                return _FakeResp({"id": 778}, status=201)
            if "state=open" in req.full_url and "follow-up" in req.full_url:
                return _FakeResp([{"number": 2100, "state": "open", "head": {"ref": "follow-up/pr-1898", "sha": "a" * 40}}])
            if "state=open" in req.full_url:
                return _FakeResp([])
            if "state=closed" in req.full_url:
                return _FakeResp(closed_1898)
            if "/issues/1898/comments" in req.full_url:
                return _FakeResp([{"body": posted_comments[0]}])
            raise AssertionError(f"unexpected request: {req.method} {req.full_url}")

        with mock.patch("urllib.request.urlopen", side_effect=_idempotent_urlopen):
            rc_idem = prune_merged_branches.handle_post_merge_push(
                repo="Kaleaon/Linkpoint-Android",
                branch="stitch/pr1898",
                pushed_sha=pr1898_clean_sha,
                token="tok",
                cwd=work,
            )
        self.assertEqual(rc_idem, 0)
        self.assertEqual(len(repeat_comments), 0)

        # 5. Conflicting push: preserves branch, creates zero draft PRs, posts manual-rebase warning
        closed_1899 = [
            {"number": 1899, "state": "closed", "merged_at": "2026-12-18T16:44:33Z", "head": {"ref": "stitch/pr1899", "sha": pr1899_merged_sha}}
        ]
        conflict_comments: list[str] = []

        def _conflict_urlopen(req: urllib.request.Request, timeout: int = 30) -> _FakeResp:
            if req.method == "POST" and req.full_url.endswith("/pulls"):
                raise AssertionError("conflicting push must not create draft PR")
            if req.method == "POST" and "/issues/1899/comments" in req.full_url:
                assert req.data is not None
                conflict_comments.append(json.loads(req.data.decode("utf-8"))["body"])
                return _FakeResp({"id": 779}, status=201)
            if "state=open" in req.full_url:
                return _FakeResp([])
            if "state=closed" in req.full_url:
                return _FakeResp(closed_1899)
            if "/issues/1899/comments" in req.full_url:
                return _FakeResp([])
            raise AssertionError(f"unexpected request: {req.method} {req.full_url}")

        with mock.patch("urllib.request.urlopen", side_effect=_conflict_urlopen):
            rc_conflict = prune_merged_branches.handle_post_merge_push(
                repo="Kaleaon/Linkpoint-Android",
                branch="stitch/pr1899",
                pushed_sha=pr1899_conflict_sha,
                token="tok",
                cwd=work,
            )
        self.assertEqual(rc_conflict, 0)
        self.assertEqual(len(conflict_comments), 1)
        self.assertIn("Conflicts with `origin/main`", conflict_comments[0])
        self.assertIn("cherry-pick", conflict_comments[0])
        self._git(work, "fetch", "--prune", "origin")
        self.assertNotIn("origin/follow-up/pr-1899", self._git(work, "branch", "-r"))

    def test_handle_post_merge_push_http_403_falls_back_to_compare_link_comment_and_is_idempotent(self) -> None:
        _, work = self._setup_repo_with_remote()
        base_sha = self._git(work, "rev-parse", "origin/main")

        self._git(work, "checkout", "-b", "stitch/pr2041", base_sha)
        pr2041_merged_sha = self._commit_file(work, "base2041.txt", "base\n", "pr2041 original")
        pr2041_clean_sha = self._commit_file(work, "recovery_2041.txt", "follow-up fix\n", "post-merge fix")
        self._git(work, "push", "-u", "origin", "stitch/pr2041")

        self._git(work, "checkout", "main")
        self._commit_file(work, "base2041.txt", "base\n", "squash pr2041")
        self._git(work, "push", "origin", "main")
        self._git(work, "fetch", "--prune", "origin")

        class _FakeResp:
            def __init__(self, payload: object, status: int = 200) -> None:
                self._body = json.dumps(payload).encode("utf-8")
                self.status = status

            def read(self) -> bytes:
                return self._body

            def __enter__(self) -> _FakeResp:
                return self

            def __exit__(self, *args: object) -> None:
                return None

        closed_2041 = [
            {
                "number": 2041,
                "state": "closed",
                "merged_at": "2026-12-20T00:00:00Z",
                "head": {"ref": "stitch/pr2041", "sha": pr2041_merged_sha},
            }
        ]
        expected_compare_url = (
            "https://github.com/Kaleaon/Linkpoint-Android/compare/main...follow-up/pr-2041?expand=1"
        )
        api_403_message = "GitHub Actions is not permitted to create or approve pull requests."
        posted_comments: list[str] = []

        def _403_urlopen(req: urllib.request.Request, timeout: int = 30) -> _FakeResp:
            if req.method == "POST" and req.full_url.endswith("/pulls"):
                raise urllib.error.HTTPError(
                    url=req.full_url,
                    code=403,
                    msg="Forbidden",
                    hdrs=None,  # type: ignore[arg-type]
                    fp=io.BytesIO(json.dumps({"message": api_403_message}).encode("utf-8")),
                )
            if req.method == "POST" and "/issues/2041/comments" in req.full_url:
                assert req.data is not None
                posted_comments.append(json.loads(req.data.decode("utf-8"))["body"])
                return _FakeResp({"id": 901}, status=201)
            if "state=open" in req.full_url:
                return _FakeResp([])
            if "state=closed" in req.full_url:
                return _FakeResp(closed_2041)
            if "/git/ref/heads/follow-up/pr-2041" in req.full_url:
                raise urllib.error.HTTPError(
                    url=req.full_url,
                    code=404,
                    msg="Not Found",
                    hdrs=None,  # type: ignore[arg-type]
                    fp=io.BytesIO(b'{"message": "Not Found"}'),
                )
            if "/issues/2041/comments" in req.full_url:
                return _FakeResp([])
            raise AssertionError(f"unexpected request: {req.method} {req.full_url}")

        summary_path = work / "http403_summary.md"
        stdout_buf = io.StringIO()
        with (
            mock.patch("urllib.request.urlopen", side_effect=_403_urlopen),
            contextlib.redirect_stdout(stdout_buf),
        ):
            rc = prune_merged_branches.handle_post_merge_push(
                repo="Kaleaon/Linkpoint-Android",
                branch="stitch/pr2041",
                pushed_sha=pr2041_clean_sha,
                actor="dev-bot",
                token="tok",
                cwd=work,
                summary_file=summary_path,
            )

        self.assertEqual(rc, 0)
        stdout_text = stdout_buf.getvalue()
        self.assertIn("::warning title=Draft recovery PR blocked on stitch/pr2041::", stdout_text)
        self.assertIn(api_403_message, stdout_text)
        self.assertIn(expected_compare_url, stdout_text)

        self.assertEqual(len(posted_comments), 1)
        comment_body = posted_comments[0]
        self.assertIn(f"<!-- post-merge-push-guard:stitch/pr2041:{pr2041_clean_sha} -->", comment_body)
        self.assertIn("`follow-up/pr-2041`", comment_body)
        self.assertIn("HTTP 403", comment_body)
        self.assertIn(expected_compare_url, comment_body)
        self.assertIn(api_403_message, comment_body)

        summary_text = summary_path.read_text(encoding="utf-8")
        self.assertIn("follow-up/pr-2041", summary_text)
        self.assertIn("HTTP 403", summary_text)
        self.assertIn(expected_compare_url, summary_text)

        self._git(work, "fetch", "--prune", "origin")
        self.assertIn("origin/follow-up/pr-2041", self._git(work, "branch", "-r"))
        pushed_follow_up_sha = self._git(work, "rev-parse", "origin/follow-up/pr-2041")
        self.assertEqual(self._git(work, "show", "origin/follow-up/pr-2041:recovery_2041.txt"), "follow-up fix")
        self.assertEqual(
            self._git(work, "rev-parse", "origin/follow-up/pr-2041^"),
            self._git(work, "rev-parse", "origin/main"),
        )

        # Repeat push after HTTP 403: reuses existing remote follow-up/pr-2041 ref and posts no duplicate comment
        repeat_comments: list[str] = []

        def _repeat_403_urlopen(req: urllib.request.Request, timeout: int = 30) -> _FakeResp:
            if req.method == "POST" and req.full_url.endswith("/pulls"):
                raise urllib.error.HTTPError(
                    url=req.full_url,
                    code=403,
                    msg="Forbidden",
                    hdrs=None,  # type: ignore[arg-type]
                    fp=io.BytesIO(json.dumps({"message": api_403_message}).encode("utf-8")),
                )
            if req.method == "POST" and "/issues/2041/comments" in req.full_url:
                assert req.data is not None
                repeat_comments.append(json.loads(req.data.decode("utf-8"))["body"])
                return _FakeResp({"id": 902}, status=201)
            if "state=open" in req.full_url:
                return _FakeResp([])
            if "state=closed" in req.full_url:
                return _FakeResp(closed_2041)
            if "/git/ref/heads/follow-up/pr-2041" in req.full_url:
                return _FakeResp({"object": {"sha": pushed_follow_up_sha}})
            if "/issues/2041/comments" in req.full_url:
                return _FakeResp([{"body": comment_body}])
            raise AssertionError(f"unexpected request: {req.method} {req.full_url}")

        with (
            mock.patch("urllib.request.urlopen", side_effect=_repeat_403_urlopen),
            mock.patch.object(
                prune_merged_branches,
                "push_recovery_branch",
                side_effect=AssertionError("must reuse existing follow-up/pr-2041 ref without pushing again"),
            ),
            contextlib.redirect_stdout(io.StringIO()),
        ):
            rc_repeat = prune_merged_branches.handle_post_merge_push(
                repo="Kaleaon/Linkpoint-Android",
                branch="stitch/pr2041",
                pushed_sha=pr2041_clean_sha,
                actor="dev-bot",
                token="tok",
                cwd=work,
            )

        self.assertEqual(rc_repeat, 0)
        self.assertEqual(len(repeat_comments), 0)

    def test_handle_post_merge_push_reraises_non_403_pr_creation_errors(self) -> None:
        _, work = self._setup_repo_with_remote()
        base_sha = self._git(work, "rev-parse", "origin/main")

        self._git(work, "checkout", "-b", "stitch/pr2042", base_sha)
        pr2042_merged_sha = self._commit_file(work, "base2042.txt", "base\n", "pr2042 original")
        pr2042_clean_sha = self._commit_file(work, "recovery_2042.txt", "follow-up fix\n", "post-merge fix")
        self._git(work, "push", "-u", "origin", "stitch/pr2042")

        self._git(work, "checkout", "main")
        self._commit_file(work, "base2042.txt", "base\n", "squash pr2042")
        self._git(work, "push", "origin", "main")
        self._git(work, "fetch", "--prune", "origin")

        class _FakeResp:
            def __init__(self, payload: object, status: int = 200) -> None:
                self._body = json.dumps(payload).encode("utf-8")
                self.status = status

            def read(self) -> bytes:
                return self._body

            def __enter__(self) -> _FakeResp:
                return self

            def __exit__(self, *args: object) -> None:
                return None

        closed_2042 = [
            {
                "number": 2042,
                "state": "closed",
                "merged_at": "2026-12-20T00:00:00Z",
                "head": {"ref": "stitch/pr2042", "sha": pr2042_merged_sha},
            }
        ]

        for error_code, error_msg in ((422, "Validation Failed"), (500, "Internal Server Error")):
            with self.subTest(http_status=error_code):
                def _error_urlopen(
                    req: urllib.request.Request,
                    timeout: int = 30,
                    *,
                    code: int = error_code,
                    msg: str = error_msg,
                ) -> _FakeResp:
                    if req.method == "POST" and req.full_url.endswith("/pulls"):
                        raise urllib.error.HTTPError(
                            url=req.full_url,
                            code=code,
                            msg=msg,
                            hdrs=None,  # type: ignore[arg-type]
                            fp=io.BytesIO(json.dumps({"message": msg}).encode("utf-8")),
                        )
                    if req.method == "POST" and "/issues/2042/comments" in req.full_url:
                        raise AssertionError(f"HTTP {code} must re-raise before posting comments")
                    if "state=open" in req.full_url:
                        return _FakeResp([])
                    if "state=closed" in req.full_url:
                        return _FakeResp(closed_2042)
                    if "/git/ref/heads/follow-up/pr-2042" in req.full_url:
                        return _FakeResp({"object": {"sha": "b" * 40}})
                    raise AssertionError(f"unexpected request: {req.method} {req.full_url}")

                with (
                    mock.patch("urllib.request.urlopen", side_effect=_error_urlopen),
                    self.assertRaises(prune_merged_branches.PruneError) as ctx,
                ):
                    prune_merged_branches.handle_post_merge_push(
                        repo="Kaleaon/Linkpoint-Android",
                        branch="stitch/pr2042",
                        pushed_sha=pr2042_clean_sha,
                        token="tok",
                        cwd=work,
                    )

                self.assertEqual(ctx.exception.http_status, error_code)
                self.assertIn(f"HTTP {error_code}", str(ctx.exception))

    def test_pr_branch_cleanup_workflow_uses_disjoint_job_concurrency_groups(self) -> None:
        workflow_path = REPO_ROOT / ".github/workflows/pr-branch-cleanup.yml"
        ruby_script = (
            'require "yaml"; require "json"; '
            'wf = YAML.safe_load(File.read(ARGV[0], encoding: "UTF-8"), permitted_classes: [Symbol], aliases: true); '
            "puts JSON.generate(wf)"
        )
        proc = subprocess.run(
            ["ruby", "-e", ruby_script, str(workflow_path)],
            capture_output=True,
            text=True,
            check=True,
        )
        workflow = json.loads(proc.stdout)

        self.assertNotIn(
            "concurrency",
            workflow,
            "pr-branch-cleanup.yml must not share a workflow-level concurrency group across pull_request and push",
        )

        jobs = workflow.get("jobs", {})
        close_conc = jobs["pr-close-cleanup"].get("concurrency")
        guard_conc = jobs["post-merge-push-guard"].get("concurrency")

        self.assertIsInstance(close_conc, dict)
        self.assertIsInstance(guard_conc, dict)

        close_group = close_conc.get("group")
        guard_group = guard_conc.get("group")

        self.assertIsInstance(close_group, str)
        self.assertIsInstance(guard_group, str)
        self.assertTrue(close_group.strip(), "pr-close-cleanup must define a non-empty concurrency.group")
        self.assertTrue(guard_group.strip(), "post-merge-push-guard must define a non-empty concurrency.group")
        self.assertNotEqual(
            close_group.strip(),
            guard_group.strip(),
            "pr-close-cleanup and post-merge-push-guard must use distinct concurrency.group expressions",
        )
        self.assertEqual(close_group.strip(), "pr-close-cleanup-${{ github.event.pull_request.head.ref }}")
        self.assertEqual(guard_group.strip(), "post-merge-push-guard-${{ github.ref_name }}")
        self.assertIs(
            close_conc.get("cancel-in-progress"),
            False,
            "pr-close-cleanup must set cancel-in-progress: false to avoid cancelling pending branch deletions",
        )
        self.assertIs(
            guard_conc.get("cancel-in-progress"),
            True,
            "post-merge-push-guard should set cancel-in-progress: true so newer pushes supersede stale guard checks",
        )

    def test_handle_post_merge_push_warns_gracefully_when_pr_creation_forbidden_403(self) -> None:
        _, work = self._setup_repo_with_remote()
        base_sha = self._git(work, "rev-parse", "origin/main")

        self._git(work, "checkout", "-b", "stitch/pr2292", base_sha)
        merged_sha = self._commit_file(work, "base2292.txt", "base\n", "pr2292 original")
        clean_sha = self._commit_file(work, "followup2292.txt", "fix\n", "post-merge fix")
        self._git(work, "push", "-u", "origin", "stitch/pr2292")

        self._git(work, "checkout", "main")
        self._commit_file(work, "base2292.txt", "base\n", "squash pr2292")
        self._git(work, "push", "origin", "main")
        self._git(work, "fetch", "--prune", "origin")

        class _FakeResp:
            def __init__(self, payload: object, status: int = 200) -> None:
                self._body = json.dumps(payload).encode("utf-8")
                self.status = status

            def read(self) -> bytes:
                return self._body

            def __enter__(self) -> _FakeResp:
                return self

            def __exit__(self, *args: object) -> None:
                return None

        closed_2292 = [
            {
                "number": 2292,
                "state": "closed",
                "merged_at": "2026-12-20T19:00:00Z",
                "head": {"ref": "stitch/pr2292", "sha": merged_sha},
            }
        ]
        posted_comments: list[str] = []

        def _forbidden_pr_urlopen(req: urllib.request.Request, timeout: int = 30) -> _FakeResp:
            if req.method == "POST" and req.full_url.endswith("/pulls"):
                raise urllib.error.HTTPError(
                    req.full_url,
                    403,
                    "Forbidden",
                    {},
                    io.BytesIO(
                        json.dumps(
                            {"message": "GitHub Actions is not permitted to create or approve pull requests."}
                        ).encode("utf-8")
                    ),
                )
            if req.method == "POST" and "/issues/2292/comments" in req.full_url:
                assert req.data is not None
                posted_comments.append(json.loads(req.data.decode("utf-8"))["body"])
                return _FakeResp({"id": 888}, status=201)
            if "issues/2292/comments" in req.full_url and req.method == "GET":
                return _FakeResp([])
            if "state=open" in req.full_url:
                return _FakeResp([])
            if "state=closed" in req.full_url:
                return _FakeResp(closed_2292)
            if "/git/ref/heads/follow-up/pr-2292" in req.full_url:
                raise urllib.error.HTTPError(req.full_url, 404, "Not Found", {}, io.BytesIO(b"{}"))
            raise AssertionError(f"unexpected request: {req.method} {req.full_url}")

        summary = work / "forbidden_summary.md"
        with mock.patch("urllib.request.urlopen", side_effect=_forbidden_pr_urlopen):
            rc = prune_merged_branches.handle_post_merge_push(
                repo="Kaleaon/Linkpoint-Android",
                branch="stitch/pr2292",
                pushed_sha=clean_sha,
                token="tok",
                cwd=work,
                summary_file=summary,
            )

        self.assertEqual(rc, 0)
        self.assertEqual(len(posted_comments), 1)
        self.assertIn("staged on recovery branch `follow-up/pr-2292`", posted_comments[0])
        self.assertIn(
            "https://github.com/Kaleaon/Linkpoint-Android/compare/main...follow-up/pr-2292",
            posted_comments[0],
        )
        self.assertIn("GitHub Actions is not permitted to create pull requests", posted_comments[0])
        summary_text = summary.read_text(encoding="utf-8")
        self.assertIn("draft PR auto-creation is disabled", summary_text)
        self._git(work, "fetch", "--prune", "origin")
        self.assertIn("origin/follow-up/pr-2292", self._git(work, "branch", "-r"))


if __name__ == "__main__":
    unittest.main()
