#!/usr/bin/env python3
"""Idempotently prune merged or stale PR-less remote branches.

Default mode prunes already-merged remote branches under the configured prefix
(default: ``origin/stitch/*``) that have no open pull request on GitHub, while
strictly protecting ``main``, ``master``, the configured base branch,
``stitch/pr-assets``, ``import-build``, and ``tests-only``.

Opt-in stale mode (``--prune-stale-without-pr``) evaluates unmerged remote
branches that have no open pull request on GitHub and are at least
``--min-commits-behind`` commits behind ``<remote>/<base>`` (default: 500).
Both modes fail closed if open pull request status cannot be determined, and
log the full 40-character commit SHA for every listed or deleted branch for
recoverability.

Usage:
  ./tools/ci/prune_merged_branches.py [--remote origin] [--base main]
      [--prefix stitch/] [--repo owner/repo] [--open-pr-branches-file PATH]
      [--fetch] [--dry-run]
  ./tools/ci/prune_merged_branches.py --prune-stale-without-pr
      [--min-commits-behind 500] [--prefix stitch/] [--prefix fix/]
      [--repo owner/repo] [--open-pr-branches-file PATH] [--dry-run]
"""

from __future__ import annotations

import argparse
import json
import os
import re
import shutil
import subprocess
import sys
import urllib.error
import urllib.request
from collections.abc import Sequence
from dataclasses import dataclass
from pathlib import Path
from typing import Any

DEFAULT_REMOTE = "origin"
DEFAULT_BASE_BRANCH = "main"
DEFAULT_PREFIX = "stitch/"
DEFAULT_MIN_COMMITS_BEHIND = 500
GITHUB_API_URL = "https://api.github.com"

BASE_PROTECTED_BRANCHES: frozenset[str] = frozenset(
    {
        "",
        "main",
        "master",
        "HEAD",
        "stitch/pr-assets",
        "import-build",
        "tests-only",
    }
)

_GITHUB_URL_RE = re.compile(
    r"^(?:https?://github\.com/|ssh://git@github\.com/|git@github\.com:)"
    r"(?P<owner>[A-Za-z0-9_.-]+)/(?P<repo>[A-Za-z0-9_.-]+?)(?:\.git)?/?$"
)


@dataclass(frozen=True)
class BranchCandidate:
    branch: str
    sha: str
    commits_behind: int | None = None


class PruneError(RuntimeError):
    """Raised on fatal configuration, git, or GitHub API errors."""


def run_git(args: Sequence[str], cwd: Path | None = None) -> subprocess.CompletedProcess[str]:
    return subprocess.run(
        ["git", *args],
        cwd=cwd,
        capture_output=True,
        text=True,
        check=False,
    )


def parse_github_repo(remote_url: str) -> str | None:
    """Extract ``owner/repo`` from a GitHub HTTPS or SSH remote URL."""
    match = _GITHUB_URL_RE.match(remote_url.strip())
    if not match:
        return None
    return f"{match.group('owner')}/{match.group('repo')}"


def infer_github_repo(remote: str, cwd: Path | None = None) -> str | None:
    proc = run_git(["remote", "get-url", remote], cwd=cwd)
    if proc.returncode != 0:
        return None
    return parse_github_repo(proc.stdout)


def is_protected_branch(
    branch: str,
    base_branch: str,
    extra_protected: frozenset[str] = frozenset(),
) -> bool:
    return branch in BASE_PROTECTED_BRANCHES or branch == base_branch or branch in extra_protected


def matches_prefixes(branch: str, prefixes: Sequence[str]) -> bool:
    if not prefixes:
        return True
    for prefix in prefixes:
        if prefix == "" or branch.startswith(prefix):
            return True
    return False


def parse_remote_branches(
    raw_output: str,
    remote: str,
    base_branch: str,
    prefixes: Sequence[str],
    extra_protected: frozenset[str] = frozenset(),
) -> list[str]:
    """Parse ``git branch -r`` output into filtered branch names (without remote prefix)."""
    remote_prefix = f"{remote}/"
    branches: list[str] = []
    for raw_line in raw_output.splitlines():
        if "->" in raw_line:
            continue
        ref = raw_line.strip()
        if not ref or not ref.startswith(remote_prefix):
            continue
        branch = ref[len(remote_prefix) :]
        if is_protected_branch(branch, base_branch, extra_protected):
            continue
        if not matches_prefixes(branch, prefixes):
            continue
        branches.append(branch)
    return branches


def resolve_ref_sha(ref: str, cwd: Path | None = None) -> str:
    proc = run_git(["rev-parse", "--verify", ref], cwd=cwd)
    if proc.returncode != 0:
        raise PruneError(f"failed to resolve SHA for '{ref}': {proc.stderr.strip()}")
    return proc.stdout.strip()


def count_commits_behind(base_ref: str, branch_ref: str, cwd: Path | None = None) -> int:
    """Return the number of commits reachable from ``base_ref`` but not ``branch_ref``."""
    proc = run_git(["rev-list", "--count", f"{branch_ref}..{base_ref}"], cwd=cwd)
    if proc.returncode != 0:
        raise PruneError(
            f"failed to compute commits behind for '{branch_ref}' vs '{base_ref}': {proc.stderr.strip()}"
        )
    try:
        return int(proc.stdout.strip())
    except ValueError as exc:
        raise PruneError(f"unexpected rev-list output for '{branch_ref}': {proc.stdout!r}") from exc


def load_open_pr_branches_from_file(path: Path, remote: str) -> set[str]:
    """Load open PR head branch names from a JSON array or newline-delimited text file."""
    try:
        raw = path.read_text(encoding="utf-8")
    except OSError as exc:
        raise PruneError(f"unable to read --open-pr-branches-file '{path}': {exc}") from exc

    stripped = raw.strip()
    if not stripped:
        return set()

    remote_prefix = f"{remote}/"
    branches: set[str] = set()

    if stripped.startswith("["):
        try:
            payload = json.loads(stripped)
        except json.JSONDecodeError as exc:
            raise PruneError(f"invalid JSON in --open-pr-branches-file '{path}': {exc}") from exc
        if not isinstance(payload, list):
            raise PruneError(f"expected JSON array in --open-pr-branches-file '{path}'.")
        for item in payload:
            if isinstance(item, str) and item.strip():
                name = item.strip()
                branches.add(name[len(remote_prefix) :] if name.startswith(remote_prefix) else name)
            elif isinstance(item, dict):
                head = item.get("head")
                if isinstance(head, dict) and isinstance(head.get("ref"), str) and head["ref"].strip():
                    branches.add(head["ref"].strip())
                elif isinstance(item.get("headRefName"), str) and item["headRefName"].strip():
                    branches.add(item["headRefName"].strip())
        return branches

    for line in raw.splitlines():
        text = line.strip()
        if not text or text.startswith("#"):
            continue
        branches.add(text[len(remote_prefix) :] if text.startswith(remote_prefix) else text)
    return branches


def _extract_pr_head_refs(payload: Any) -> set[str]:
    if not isinstance(payload, list):
        raise PruneError("unexpected GitHub pulls API response (expected JSON list).")
    refs: set[str] = set()
    for pr in payload:
        if not isinstance(pr, dict):
            continue
        head = pr.get("head")
        if isinstance(head, dict):
            ref = head.get("ref")
            if isinstance(ref, str) and ref.strip():
                refs.add(ref.strip())
    return refs


def fetch_open_pr_branches_via_rest(
    repo: str,
    token: str | None = None,
    api_url: str = GITHUB_API_URL,
) -> set[str]:
    """Query GitHub REST API for all open pull requests (including drafts) with pagination."""
    open_refs: set[str] = set()
    page = 1
    while True:
        url = f"{api_url.rstrip('/')}/repos/{repo}/pulls?state=open&per_page=100&page={page}"
        headers = {
            "Accept": "application/vnd.github+json",
            "X-GitHub-Api-Version": "2022-11-28",
            "User-Agent": "Linkpoint-Android-prune-merged-branches",
        }
        if token:
            headers["Authorization"] = f"Bearer {token}"
        request = urllib.request.Request(url, headers=headers)
        try:
            with urllib.request.urlopen(request, timeout=30) as response:
                body = response.read().decode("utf-8")
        except urllib.error.HTTPError as exc:
            detail = exc.read().decode("utf-8", errors="replace").strip()
            raise PruneError(f"GitHub API HTTP {exc.code} querying open PRs for '{repo}': {detail}") from exc
        except (urllib.error.URLError, TimeoutError, OSError) as exc:
            raise PruneError(f"GitHub API network error querying open PRs for '{repo}': {exc}") from exc

        try:
            payload = json.loads(body)
        except json.JSONDecodeError as exc:
            raise PruneError(f"invalid JSON from GitHub API for '{repo}': {exc}") from exc

        page_refs = _extract_pr_head_refs(payload)
        open_refs.update(page_refs)
        if len(payload) < 100:
            break
        page += 1
    return open_refs


def fetch_open_pr_branches_via_gh(repo: str) -> set[str] | None:
    """Query open PR head refs via ``gh api`` when available and authenticated."""
    if shutil.which("gh") is None:
        return None
    proc = subprocess.run(
        ["gh", "api", "--paginate", f"repos/{repo}/pulls?state=open&per_page=100"],
        capture_output=True,
        text=True,
        check=False,
    )
    if proc.returncode != 0:
        return None
    raw = proc.stdout.strip()
    if not raw:
        return set()
    # ``gh api --paginate`` concatenates JSON arrays across pages (e.g. ``[...][...]``).
    decoder = json.JSONDecoder()
    idx = 0
    open_refs: set[str] = set()
    while idx < len(raw):
        while idx < len(raw) and raw[idx].isspace():
            idx += 1
        if idx >= len(raw):
            break
        try:
            chunk, next_idx = decoder.raw_decode(raw, idx)
        except json.JSONDecodeError:
            return None
        open_refs.update(_extract_pr_head_refs(chunk))
        idx = next_idx
    return open_refs


def resolve_open_pr_branches(
    remote: str,
    repo: str | None,
    open_pr_branches_file: Path | None,
    cwd: Path | None = None,
) -> set[str]:
    """Resolve open PR head branch names, failing closed if status cannot be verified."""
    if open_pr_branches_file is not None:
        return load_open_pr_branches_from_file(open_pr_branches_file, remote)

    resolved_repo = repo or infer_github_repo(remote, cwd=cwd)
    if not resolved_repo:
        raise PruneError(
            f"cannot determine GitHub owner/repo from remote '{remote}'; "
            "pass --repo owner/repo or --open-pr-branches-file PATH so open PR branches can be verified."
        )

    token = os.environ.get("GH_TOKEN") or os.environ.get("GITHUB_TOKEN")
    if token:
        return fetch_open_pr_branches_via_rest(resolved_repo, token=token)

    gh_result = fetch_open_pr_branches_via_gh(resolved_repo)
    if gh_result is not None:
        return gh_result

    return fetch_open_pr_branches_via_rest(resolved_repo, token=None)


def collect_merged_candidates(
    remote: str,
    base_branch: str,
    prefixes: Sequence[str],
    open_pr_branches: set[str] | frozenset[str] = frozenset(),
    extra_protected: frozenset[str] = frozenset(),
    cwd: Path | None = None,
) -> tuple[list[BranchCandidate], list[str]]:
    """Return ``(eligible, skipped_open_pr)`` for merged branches."""
    base_ref = f"{remote}/{base_branch}"
    proc = run_git(["branch", "-r", "--merged", base_ref], cwd=cwd)
    if proc.returncode != 0:
        raise PruneError(f"git branch --merged failed: {proc.stderr.strip()}")
    branches = parse_remote_branches(proc.stdout, remote, base_branch, prefixes, extra_protected)
    eligible: list[BranchCandidate] = []
    skipped_open_pr: list[str] = []
    for branch in branches:
        if branch in open_pr_branches:
            skipped_open_pr.append(branch)
            continue
        eligible.append(
            BranchCandidate(branch=branch, sha=resolve_ref_sha(f"{remote}/{branch}", cwd=cwd))
        )
    return eligible, skipped_open_pr


def collect_stale_unmerged_candidates(
    remote: str,
    base_branch: str,
    prefixes: Sequence[str],
    min_commits_behind: int,
    open_pr_branches: set[str],
    extra_protected: frozenset[str] = frozenset(),
    cwd: Path | None = None,
) -> tuple[list[BranchCandidate], list[str], list[tuple[str, int]]]:
    """Return ``(eligible, skipped_open_pr, skipped_below_threshold)`` for unmerged branches."""
    base_ref = f"{remote}/{base_branch}"
    proc = run_git(["branch", "-r", "--no-merged", base_ref], cwd=cwd)
    if proc.returncode != 0:
        raise PruneError(f"git branch --no-merged failed: {proc.stderr.strip()}")

    branches = parse_remote_branches(proc.stdout, remote, base_branch, prefixes, extra_protected)
    eligible: list[BranchCandidate] = []
    skipped_open_pr: list[str] = []
    skipped_below_threshold: list[tuple[str, int]] = []

    for branch in branches:
        if branch in open_pr_branches:
            skipped_open_pr.append(branch)
            continue
        branch_ref = f"{remote}/{branch}"
        behind = count_commits_behind(base_ref, branch_ref, cwd=cwd)
        if behind < min_commits_behind:
            skipped_below_threshold.append((branch, behind))
            continue
        sha = resolve_ref_sha(branch_ref, cwd=cwd)
        eligible.append(BranchCandidate(branch=branch, sha=sha, commits_behind=behind))

    return eligible, skipped_open_pr, skipped_below_threshold


def format_prefix_display(remote: str, prefixes: Sequence[str]) -> str:
    if len(prefixes) == 1:
        return f"{remote}/{prefixes[0]}*"
    return ", ".join(f"{remote}/{p}*" for p in prefixes)


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        prog="prune_merged_branches",
        description=(
            "Idempotently prune already-merged remote branches, or (with "
            "--prune-stale-without-pr) stale unmerged remote branches with no open PR."
        ),
    )
    parser.add_argument("--remote", default=DEFAULT_REMOTE, help="Git remote name (default: origin).")
    parser.add_argument("--base", default=DEFAULT_BASE_BRANCH, help="Base branch name (default: main).")
    parser.add_argument(
        "--prefix",
        action="append",
        default=None,
        help=(
            "Branch prefix to filter (default: stitch/). May be repeated (e.g. "
            "--prefix stitch/ --prefix fix/); pass --prefix '' to match all non-protected branches."
        ),
    )
    parser.add_argument(
        "--protect",
        action="append",
        default=[],
        help="Additional branch name to protect from deletion (may be repeated).",
    )
    parser.add_argument("--fetch", action="store_true", help="Run 'git fetch --prune <remote>' first.")
    parser.add_argument(
        "--dry-run",
        action="store_true",
        help="List eligible branches (and SHAs) without deleting anything.",
    )
    parser.add_argument(
        "--prune-stale-without-pr",
        action="store_true",
        help=(
            "Opt-in mode: target unmerged remote branches with no open PR that are at least "
            "--min-commits-behind commits behind <remote>/<base>."
        ),
    )
    parser.add_argument(
        "--min-commits-behind",
        type=int,
        default=DEFAULT_MIN_COMMITS_BEHIND,
        help=f"Minimum commits behind <remote>/<base> for stale pruning (default: {DEFAULT_MIN_COMMITS_BEHIND}).",
    )
    parser.add_argument(
        "--repo",
        default=None,
        help="GitHub repository in 'owner/repo' format (inferred from --remote URL if omitted).",
    )
    parser.add_argument(
        "--open-pr-branches-file",
        type=Path,
        default=None,
        help="Optional path to a JSON array or newline-delimited list of open PR head branch names.",
    )
    return parser


def main(argv: Sequence[str] | None = None) -> int:
    parser = build_parser()
    args = parser.parse_args(argv)

    if args.min_commits_behind < 0:
        print(
            "prune_merged_branches error: --min-commits-behind must be a non-negative integer.",
            file=sys.stderr,
        )
        return 2

    prefixes: tuple[str, ...] = tuple(args.prefix) if args.prefix is not None else (DEFAULT_PREFIX,)
    extra_protected = frozenset(args.protect)

    if args.fetch:
        fetch_proc = run_git(["fetch", "--prune", args.remote])
        if fetch_proc.returncode != 0:
            print(
                f"prune_merged_branches error: git fetch --prune '{args.remote}' failed: "
                f"{fetch_proc.stderr.strip()}",
                file=sys.stderr,
            )
            return 1

    base_ref = f"{args.remote}/{args.base}"
    if run_git(["rev-parse", "--verify", base_ref]).returncode != 0:
        print(f"prune_merged_branches error: base ref '{base_ref}' not found.", file=sys.stderr)
        return 1

    try:
        open_pr_branches = resolve_open_pr_branches(
            remote=args.remote,
            repo=args.repo,
            open_pr_branches_file=args.open_pr_branches_file,
        )
        if args.prune_stale_without_pr:
            candidates, skipped_open_pr, skipped_below_threshold = collect_stale_unmerged_candidates(
                remote=args.remote,
                base_branch=args.base,
                prefixes=prefixes,
                min_commits_behind=args.min_commits_behind,
                open_pr_branches=open_pr_branches,
                extra_protected=extra_protected,
            )
            kind = "stale unmerged PR-less"
        else:
            candidates, skipped_open_pr = collect_merged_candidates(
                remote=args.remote,
                base_branch=args.base,
                prefixes=prefixes,
                open_pr_branches=open_pr_branches,
                extra_protected=extra_protected,
            )
            skipped_below_threshold = []
            kind = "merged"
    except PruneError as exc:
        print(f"prune_merged_branches error: {exc}", file=sys.stderr)
        return 1

    prefix_display = format_prefix_display(args.remote, prefixes)

    if args.prune_stale_without_pr:
        print(
            f"[prune_merged_branches] Stale-branch audit against '{base_ref}' "
            f"(min_commits_behind={args.min_commits_behind}, "
            f"skipped_open_pr={len(skipped_open_pr)}, "
            f"skipped_below_threshold={len(skipped_below_threshold)})."
        )
    elif skipped_open_pr:
        print(
            f"[prune_merged_branches] Merged-branch audit against '{base_ref}' "
            f"(skipped_open_pr={len(skipped_open_pr)})."
        )

    if not candidates:
        print(f"[prune_merged_branches] No {kind} remote branches matching '{prefix_display}' found.")
        return 0

    if args.dry_run:
        print(
            f"[prune_merged_branches] Dry-run: {len(candidates)} {kind} branch(es) "
            f"eligible for deletion on '{args.remote}':"
        )
        for cand in candidates:
            if cand.commits_behind is not None:
                print(f"  {args.remote}/{cand.branch} (sha={cand.sha}, behind={cand.commits_behind})")
            else:
                print(f"  {args.remote}/{cand.branch} (sha={cand.sha})")
        return 0

    deleted = 0
    failed = 0
    for cand in candidates:
        if cand.commits_behind is not None:
            print(
                f"[prune_merged_branches] Deleting {args.remote}/{cand.branch} "
                f"(sha={cand.sha}, behind={cand.commits_behind})..."
            )
        else:
            print(f"[prune_merged_branches] Deleting {args.remote}/{cand.branch} (sha={cand.sha})...")

        push_proc = run_git(["push", args.remote, "--delete", cand.branch])
        if push_proc.returncode == 0:
            deleted += 1
            print(
                f"[prune_merged_branches] Deleted {args.remote}/{cand.branch} "
                f"(sha={cand.sha}; recover with: git push {args.remote} {cand.sha}:refs/heads/{cand.branch})"
            )
        else:
            combined_output = f"{push_proc.stderr}\n{push_proc.stdout}"
            if "remote ref does not exist" in combined_output.lower():
                print(
                    f"prune_merged_branches warning: failed to delete {args.remote}/{cand.branch} "
                    "(remote ref does not exist; may already be deleted).",
                    file=sys.stderr,
                )
            else:
                failed += 1
                detail = push_proc.stderr.strip() or push_proc.stdout.strip()
                if detail:
                    print(
                        f"prune_merged_branches error: failed to delete {args.remote}/{cand.branch} "
                        f"(exit {push_proc.returncode}): {detail}",
                        file=sys.stderr,
                    )
                else:
                    print(
                        f"prune_merged_branches error: failed to delete {args.remote}/{cand.branch} "
                        f"(exit {push_proc.returncode}).",
                        file=sys.stderr,
                    )

    print(
        f"[prune_merged_branches] Deleted {deleted}/{len(candidates)} {kind} branch(es) on '{args.remote}'."
    )
    return 1 if failed > 0 else 0


if __name__ == "__main__":
    raise SystemExit(main())
