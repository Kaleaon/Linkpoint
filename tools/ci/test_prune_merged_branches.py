#!/usr/bin/env python3
"""Unit tests for tools/ci/prune_merged_branches.py and tools/ci/prune_merged_branches.sh."""

from __future__ import annotations

import io
import json
import os
import stat
import subprocess
import sys
import tempfile
import unittest
import urllib.error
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


if __name__ == "__main__":
    unittest.main()
