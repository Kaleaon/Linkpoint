#!/usr/bin/env python3
"""15-minute open pull request conflict triage and Merge Queue eligibility auditor.

Inspects open non-draft pull requests against ``origin/main`` (or the configured
base branch), classifies each PR as ``conflicting``, ``excluded``, ``waiting``,
or ``queue-eligible``, applies/removes managed labels idempotently, maintains at
most one bot triage comment per PR, enables GitHub auto-merge via GraphQL
``enablePullRequestAutoMerge`` only for eligible, non-excluded, green PRs with
no blocking reviews, and disables auto-merge via ``disablePullRequestAutoMerge``
when an auto-merge PR regresses out of ``queue-eligible``.

Never rewrites Git history or pushes to any PR branch.
"""

from __future__ import annotations

import argparse
import json
import os
import subprocess
import sys
import urllib.error
import urllib.parse
import urllib.request
from collections.abc import Iterable, Sequence
from dataclasses import dataclass
from pathlib import Path
from typing import Any

_CI_DIR = str(Path(__file__).resolve().parent)
if _CI_DIR not in sys.path:
    sys.path.insert(0, _CI_DIR)

import sensitive_paths  # noqa: E402

_sensitive_paths = sensitive_paths

COMMENT_MARKER = "<!-- linkpoint-pr-audit -->"

DEFAULT_BOT_AUTHOR_LOGINS: frozenset[str] = frozenset(
    {
        "github-actions",
        "github-actions[bot]",
    }
)

LABEL_MERGE_CONFLICT = "merge-conflict"
LABEL_STALE_BRANCH = "stale-branch"
LABEL_AUTO_MERGE_EXCLUDED = "auto-merge-excluded"

MANAGED_LABELS: dict[str, dict[str, str]] = {
    LABEL_MERGE_CONFLICT: {
        "color": "b60205",
        "description": "Pull request has merge conflicts with main",
    },
    LABEL_STALE_BRANCH: {
        "color": "fbca04",
        "description": "Pull request branch is significantly behind main",
    },
    LABEL_AUTO_MERGE_EXCLUDED: {
        "color": "5319e7",
        "description": "Pull request touches protected paths or fork and requires manual merge",
    },
}

DEFAULT_SENSITIVE_PATHS = str(_sensitive_paths.DEFAULT_POLICY_REL_PATH)

DEFAULT_REQUIRED_CHECKS: tuple[str, ...] = (
    "verify / Sensitive Path Gate",
    "verify / Verify Gate",
    "OpenSim Live Gate",
)

DEFAULT_MERGE_METHOD = "MERGE"
DEFAULT_STALE_THRESHOLD = 20
MAX_PAGINATION_PAGES = 20

OPEN_PRS_GRAPHQL_QUERY = """
query($owner: String!, $name: String!, $baseRefName: String!, $cursor: String) {
  repository(owner: $owner, name: $name) {
    pullRequests(
      states: OPEN
      baseRefName: $baseRefName
      first: 50
      after: $cursor
      orderBy: { field: CREATED_AT, direction: ASC }
    ) {
      pageInfo {
        hasNextPage
        endCursor
      }
      nodes {
        id
        number
        title
        url
        isDraft
        isCrossRepository
        mergeable
        mergeStateStatus
        reviewDecision
        baseRefName
        baseRefOid
        headRefName
        headRefOid
        autoMergeRequest {
          enabledAt
          mergeMethod
        }
        mergeQueueEntry {
          position
          state
        }
        labels(first: 100) {
          nodes {
            name
          }
        }
        files(first: 100) {
          pageInfo {
            hasNextPage
            endCursor
          }
          nodes {
            path
          }
        }
        reviewThreads(first: 100) {
          pageInfo {
            hasNextPage
            endCursor
          }
          nodes {
            isResolved
            isOutdated
          }
        }
        latestReviews(first: 100) {
          pageInfo {
            hasNextPage
            endCursor
          }
          nodes {
            state
            author {
              login
            }
          }
        }
        comments(first: 100) {
          pageInfo {
            hasNextPage
            endCursor
          }
          nodes {
            id
            databaseId
            body
            author {
              login
            }
          }
        }
        commits(last: 1) {
          nodes {
            commit {
              oid
              statusCheckRollup {
                contexts(first: 100) {
                  pageInfo {
                    hasNextPage
                    endCursor
                  }
                  nodes {
                    __typename
                    ... on CheckRun {
                      name
                      status
                      conclusion
                      startedAt
                      completedAt
                    }
                    ... on StatusContext {
                      context
                      state
                      createdAt
                    }
                  }
                }
              }
            }
          }
        }
      }
    }
  }
}
"""

PR_FILES_PAGE_QUERY = """
query($id: ID!, $cursor: String!) {
  node(id: $id) {
    ... on PullRequest {
      files(first: 100, after: $cursor) {
        pageInfo {
          hasNextPage
          endCursor
        }
        nodes {
          path
        }
      }
    }
  }
}
"""

PR_THREADS_PAGE_QUERY = """
query($id: ID!, $cursor: String!) {
  node(id: $id) {
    ... on PullRequest {
      reviewThreads(first: 100, after: $cursor) {
        pageInfo {
          hasNextPage
          endCursor
        }
        nodes {
          isResolved
          isOutdated
        }
      }
    }
  }
}
"""

PR_COMMENTS_PAGE_QUERY = """
query($id: ID!, $cursor: String!) {
  node(id: $id) {
    ... on PullRequest {
      comments(first: 100, after: $cursor) {
        pageInfo {
          hasNextPage
          endCursor
        }
        nodes {
          id
          databaseId
          body
          author {
            login
          }
        }
      }
    }
  }
}
"""

PR_LATEST_REVIEWS_PAGE_QUERY = """
query($id: ID!, $cursor: String!) {
  node(id: $id) {
    ... on PullRequest {
      latestReviews(first: 100, after: $cursor) {
        pageInfo {
          hasNextPage
          endCursor
        }
        nodes {
          state
          author {
            login
          }
        }
      }
    }
  }
}
"""

PR_CHECK_CONTEXTS_PAGE_QUERY = """
query($id: ID!, $cursor: String!) {
  node(id: $id) {
    ... on PullRequest {
      commits(last: 1) {
        nodes {
          commit {
            oid
            statusCheckRollup {
              contexts(first: 100, after: $cursor) {
                pageInfo {
                  hasNextPage
                  endCursor
                }
                nodes {
                  __typename
                  ... on CheckRun {
                    name
                    status
                    conclusion
                    startedAt
                    completedAt
                  }
                  ... on StatusContext {
                    context
                    state
                    createdAt
                  }
                }
              }
            }
          }
        }
      }
    }
  }
}
"""

ENABLE_AUTO_MERGE_MUTATION = """
mutation($pullRequestId: ID!, $mergeMethod: PullRequestMergeMethod!) {
  enablePullRequestAutoMerge(
    input: { pullRequestId: $pullRequestId, mergeMethod: $mergeMethod }
  ) {
    pullRequest {
      number
      autoMergeRequest {
        enabledAt
        mergeMethod
      }
    }
  }
}
"""

DISABLE_AUTO_MERGE_MUTATION = """
mutation($pullRequestId: ID!) {
  disablePullRequestAutoMerge(
    input: { pullRequestId: $pullRequestId }
  ) {
    pullRequest {
      number
      autoMergeRequest {
        enabledAt
      }
    }
  }
}
"""

IGNORABLE_DISABLE_AUTO_MERGE_ERRORS: tuple[str, ...] = (
    "auto merge is not enabled",
    "auto-merge is not enabled",
    "auto merge is already disabled",
    "auto-merge is already disabled",
    "already merged",
    "pull request is closed",
)


@dataclass(frozen=True)
class ExistingComment:
    database_id: int
    body: str
    author_login: str = ""


@dataclass(frozen=True)
class PullRequestReview:
    author_login: str
    state: str


@dataclass(frozen=True)
class PullRequestSnapshot:
    node_id: str
    number: int
    title: str
    url: str
    is_draft: bool
    is_cross_repository: bool
    mergeable: str
    merge_state_status: str
    base_ref_name: str
    base_ref_oid: str
    head_ref_name: str
    head_ref_oid: str
    auto_merge_enabled: bool
    in_merge_queue: bool
    labels: tuple[str, ...]
    changed_files: tuple[str, ...]
    files_complete: bool
    unresolved_thread_count: int
    threads_complete: bool
    check_contexts: tuple[dict[str, Any], ...]
    comments: tuple[ExistingComment, ...]
    behind_by: int | None = None
    conflicting_files: tuple[str, ...] = ()
    review_decision: str = ""
    latest_reviews: tuple[PullRequestReview, ...] = ()
    reviews_complete: bool = True
    check_contexts_complete: bool = True


@dataclass(frozen=True)
class AuditDecision:
    classification: str  # "conflicting" | "excluded" | "waiting" | "queue-eligible"
    is_conflicting: bool
    is_stale: bool
    is_excluded: bool
    exclusion_reasons: tuple[str, ...]
    protected_paths: tuple[str, ...]
    passing_checks: tuple[str, ...]
    failing_checks: tuple[str, ...]
    pending_checks: tuple[str, ...]
    unresolved_thread_count: int
    behind_by: int | None
    conflicting_files: tuple[str, ...]
    desired_labels: frozenset[str]
    should_enable_auto_merge: bool
    waiting_reasons: tuple[str, ...] = ()
    review_decision: str = ""
    changes_requested_by: tuple[str, ...] = ()
    has_blocking_review: bool = False
    should_disable_auto_merge: bool = False


@dataclass(frozen=True)
class AuditActionPlan:
    labels_to_add: tuple[str, ...] = ()
    labels_to_remove: tuple[str, ...] = ()
    comment_action: str = "none"  # "none" | "create" | "update"
    comment_id: int | None = None
    comment_body: str | None = None
    enable_auto_merge: bool = False
    disable_auto_merge: bool = False


def load_ruleset_config(ruleset_path: Path) -> tuple[tuple[str, ...], str]:
    """Load required status check contexts and merge_queue merge_method from main-protection.json."""
    if not ruleset_path.is_file():
        return DEFAULT_REQUIRED_CHECKS, DEFAULT_MERGE_METHOD

    data = json.loads(ruleset_path.read_text(encoding="utf-8"))
    rules = data.get("rules") or []

    required_checks: list[str] = []
    merge_method = DEFAULT_MERGE_METHOD

    for rule in rules:
        if not isinstance(rule, dict):
            continue
        rule_type = rule.get("type")
        params = rule.get("parameters") or {}
        if rule_type == "required_status_checks":
            for item in params.get("required_status_checks") or []:
                if isinstance(item, dict) and item.get("context"):
                    required_checks.append(str(item["context"]))
        elif rule_type == "merge_queue":
            candidate = str(params.get("merge_method") or "").upper()
            if candidate in ("MERGE", "SQUASH"):
                merge_method = candidate

    checks_tuple = tuple(required_checks) if required_checks else DEFAULT_REQUIRED_CHECKS
    return checks_tuple, merge_method


def normalize_repo_path(path: str) -> str:
    """Normalize a repository-relative path for prefix/glob matching."""
    return sensitive_paths.normalize_repo_path(path)


def is_protected_path(
    path: str,
    policy: dict[str, list[str]] | None = None,
    *,
    repo_root: str | Path = ".",
    policy_path: str | Path | None = None,
    sensitive_paths: str | Path | None = None,
) -> bool:
    """Return True if path falls under any auto-merge-excluded sensitive path."""
    normalized = normalize_repo_path(path)
    if not normalized:
        return False
    effective_policy_path = policy_path if policy_path is not None else sensitive_paths
    resolved_policy = (
        policy
        if policy is not None
        else _sensitive_paths.load_sensitive_path_policy(
            repo_root=repo_root,
            policy_path=effective_policy_path,
        )
    )
    return _sensitive_paths.path_matches_policy(normalized, resolved_policy)


def find_protected_paths(
    changed_files: Iterable[str],
    policy: dict[str, list[str]] | None = None,
    *,
    repo_root: str | Path = ".",
    policy_path: str | Path | None = None,
    sensitive_paths: str | Path | None = None,
) -> tuple[str, ...]:
    """Return sorted unique changed file paths that match protected path rules."""
    effective_policy_path = policy_path if policy_path is not None else sensitive_paths
    resolved_policy = (
        policy
        if policy is not None
        else _sensitive_paths.load_sensitive_path_policy(
            repo_root=repo_root,
            policy_path=effective_policy_path,
        )
    )
    return _sensitive_paths.find_sensitive_paths(changed_files, resolved_policy)


def _context_sort_key(ctx: dict[str, Any]) -> tuple[int, str, str]:
    """Return a deterministic recency sort key for CheckRun / StatusContext nodes."""
    typename = ctx.get("__typename", "")
    if typename == "CheckRun":
        started_at = str(ctx.get("startedAt") or "")
        completed_at = str(ctx.get("completedAt") or "")
        status = str(ctx.get("status") or "").upper()
        primary_ts = started_at or completed_at
        is_unstarted_active = (
            1 if (status and status != "COMPLETED" and not primary_ts) else 0
        )
        return (is_unstarted_active, primary_ts, completed_at)
    return (0, str(ctx.get("createdAt") or ""), "")


def evaluate_required_checks(
    required_checks: Sequence[str],
    check_contexts: Sequence[dict[str, Any]],
) -> tuple[tuple[str, ...], tuple[str, ...], tuple[str, ...]]:
    """Evaluate required checks against statusCheckRollup contexts.

    Returns ``(passing, failing, pending_or_missing)``.
    """
    latest_by_name: dict[str, dict[str, Any]] = {}
    for ctx in check_contexts:
        if not isinstance(ctx, dict):
            continue
        typename = ctx.get("__typename", "")
        if typename == "CheckRun":
            name = str(ctx.get("name") or "")
        elif typename == "StatusContext":
            name = str(ctx.get("context") or "")
        else:
            name = str(ctx.get("name") or ctx.get("context") or "")
        if not name:
            continue

        existing = latest_by_name.get(name)
        if existing is None or _context_sort_key(ctx) >= _context_sort_key(existing):
            latest_by_name[name] = ctx

    passing: list[str] = []
    failing: list[str] = []
    pending: list[str] = []

    for check_name in required_checks:
        ctx = latest_by_name.get(check_name)
        if ctx is None:
            pending.append(check_name)
            continue

        typename = ctx.get("__typename", "")
        if typename == "StatusContext":
            state = str(ctx.get("state") or "").upper()
            if state == "SUCCESS":
                passing.append(check_name)
            elif state in ("PENDING", "EXPECTED", ""):
                pending.append(check_name)
            else:
                failing.append(check_name)
        else:
            status = str(ctx.get("status") or "").upper()
            conclusion = str(ctx.get("conclusion") or "").upper()
            if status != "COMPLETED":
                pending.append(check_name)
            elif conclusion == "SUCCESS":
                passing.append(check_name)
            else:
                failing.append(check_name)

    return tuple(passing), tuple(failing), tuple(pending)


def parse_merge_tree_conflicts(returncode: int, stdout: str) -> tuple[str, ...]:
    """Parse conflicting file paths from ``git merge-tree --write-tree --name-only --no-messages``."""
    if returncode == 0:
        return ()
    lines = stdout.splitlines()
    if len(lines) <= 1:
        return ()
    # Line 0 is the resulting tree OID; subsequent non-empty lines until blank line are conflicted paths.
    conflicts: list[str] = []
    for line in lines[1:]:
        stripped = line.strip()
        if not stripped:
            break
        if stripped.startswith("CONFLICT"):
            break
        conflicts.append(stripped)
    return tuple(sorted(set(conflicts)))


def detect_conflicting_files_git(
    repo_root: str,
    base_sha: str,
    pr_number: int,
    head_sha: str,
    base_ref: str | None = None,
) -> tuple[str, ...]:
    """Read-only conflict file detection using ``git merge-tree --write-tree``.

    Never creates or modifies local branches or rewrites history.
    """
    normalized_base_ref = (base_ref or "").strip().removeprefix("refs/heads/")
    if not head_sha or (not base_sha and not normalized_base_ref):
        return ()
    try:
        shallow_check = subprocess.run(
            ["git", "rev-parse", "--is-shallow-repository"],
            cwd=repo_root,
            capture_output=True,
            text=True,
            check=False,
        )
        if shallow_check.returncode == 0 and shallow_check.stdout.strip() == "true":
            unshallow = subprocess.run(
                ["git", "fetch", "--unshallow", "--no-tags", "origin"],
                cwd=repo_root,
                capture_output=True,
                text=True,
                check=False,
                timeout=60,
            )
            if unshallow.returncode != 0:
                print(
                    f"[audit_open_prs] warning: git fetch --unshallow failed for PR #{pr_number} "
                    f"(exit={unshallow.returncode}): {unshallow.stderr.strip()}",
                    file=sys.stderr,
                )
                return ()

        target_base_sha = ""
        if normalized_base_ref:
            remote_ref = f"refs/remotes/origin/{normalized_base_ref}"
            fetch_base_ref = subprocess.run(
                [
                    "git",
                    "fetch",
                    "--no-tags",
                    "origin",
                    f"+refs/heads/{normalized_base_ref}:{remote_ref}",
                ],
                cwd=repo_root,
                capture_output=True,
                text=True,
                check=False,
                timeout=30,
            )
            if fetch_base_ref.returncode == 0:
                resolved_base = subprocess.run(
                    ["git", "rev-parse", "--verify", f"{remote_ref}^{{commit}}"],
                    cwd=repo_root,
                    capture_output=True,
                    text=True,
                    check=False,
                )
                if resolved_base.returncode == 0 and resolved_base.stdout.strip():
                    target_base_sha = resolved_base.stdout.strip()

        if not target_base_sha:
            if not base_sha:
                return ()
            target_base_sha = base_sha
            fetch_base = subprocess.run(
                ["git", "cat-file", "-e", f"{target_base_sha}^{{commit}}"],
                cwd=repo_root,
                capture_output=True,
                text=True,
                check=False,
            )
            if fetch_base.returncode != 0:
                subprocess.run(
                    ["git", "fetch", "--no-tags", "origin", target_base_sha],
                    cwd=repo_root,
                    capture_output=True,
                    text=True,
                    check=False,
                    timeout=30,
                )

        fetch_pr = subprocess.run(
            ["git", "fetch", "--no-tags", "origin", f"pull/{pr_number}/head"],
            cwd=repo_root,
            capture_output=True,
            text=True,
            check=False,
            timeout=30,
        )
        if fetch_pr.returncode != 0:
            return ()

        merge_tree = subprocess.run(
            [
                "git",
                "merge-tree",
                "--write-tree",
                "--name-only",
                "--no-messages",
                target_base_sha,
                "FETCH_HEAD",
            ],
            cwd=repo_root,
            capture_output=True,
            text=True,
            check=False,
            timeout=30,
        )
        if merge_tree.returncode not in (0, 1):
            print(
                f"[audit_open_prs] warning: git merge-tree failed for PR #{pr_number} "
                f"(exit={merge_tree.returncode}): {merge_tree.stderr.strip()}",
                file=sys.stderr,
            )
            return ()
        return parse_merge_tree_conflicts(merge_tree.returncode, merge_tree.stdout)
    except (OSError, subprocess.SubprocessError) as exc:
        print(
            f"[audit_open_prs] warning: conflict detection failed for PR #{pr_number}: {exc}",
            file=sys.stderr,
        )
        return ()


def classify_pr(
    pr: PullRequestSnapshot,
    required_checks: Sequence[str],
    stale_threshold: int = DEFAULT_STALE_THRESHOLD,
    *,
    sensitive_policy: dict[str, list[str]] | None = None,
    repo_root: str | Path = ".",
    policy_path: str | Path | None = None,
    sensitive_paths: str | Path | None = None,
    policy_error: str | None = None,
) -> AuditDecision:
    """Classify an open non-draft PR and compute desired labels and auto-merge eligibility."""
    mergeable = pr.mergeable.upper()
    merge_state = pr.merge_state_status.upper()

    is_conflicting = (
        mergeable == "CONFLICTING"
        or merge_state == "DIRTY"
        or bool(pr.conflicting_files)
    )
    is_stale = pr.behind_by is not None and pr.behind_by >= stale_threshold

    exclusion_reasons: list[str] = []
    effective_policy_error = policy_error
    effective_policy_path = policy_path if policy_path is not None else sensitive_paths
    protected_paths: tuple[str, ...] = ()
    if effective_policy_error is None:
        try:
            policy = (
                sensitive_policy
                if sensitive_policy is not None
                else _sensitive_paths.load_sensitive_path_policy(
                    repo_root=repo_root,
                    policy_path=effective_policy_path,
                )
            )
            protected_paths = find_protected_paths(pr.changed_files, policy=policy)
        except Exception as exc:
            effective_policy_error = str(exc) or exc.__class__.__name__

    if pr.is_cross_repository:
        exclusion_reasons.append("PR originates from an external fork")
    if effective_policy_error is not None:
        exclusion_reasons.append(
            f"Failed to load sensitive-paths policy ({effective_policy_error}); failing closed for safety"
        )
    if protected_paths:
        exclusion_reasons.append(
            f"PR modifies protected path(s): {', '.join(protected_paths)}"
        )
    if not pr.files_complete:
        exclusion_reasons.append("Changed file list was truncated; failing closed for safety")

    is_excluded = bool(exclusion_reasons)

    passing_checks, failing_checks, pending_checks = evaluate_required_checks(
        required_checks,
        pr.check_contexts,
    )

    desired_labels: set[str] = set()
    if is_conflicting:
        desired_labels.add(LABEL_MERGE_CONFLICT)
    if is_stale:
        desired_labels.add(LABEL_STALE_BRANCH)
    if is_excluded:
        desired_labels.add(LABEL_AUTO_MERGE_EXCLUDED)

    waiting_reasons: list[str] = []
    if mergeable != "MERGEABLE":
        waiting_reasons.append(f"GitHub mergeability is {mergeable or 'UNKNOWN'}")
    if not pr.check_contexts_complete:
        waiting_reasons.append("Status check context list was truncated; failing closed")
    if failing_checks:
        waiting_reasons.append(f"Failing required check(s): {', '.join(failing_checks)}")
    if pending_checks:
        waiting_reasons.append(f"Pending/missing required check(s): {', '.join(pending_checks)}")
    if not pr.threads_complete:
        waiting_reasons.append("Review thread list was truncated; failing closed")
    elif pr.unresolved_thread_count > 0:
        waiting_reasons.append(
            f"{pr.unresolved_thread_count} unresolved review thread(s)"
        )

    review_decision = pr.review_decision.upper()
    changes_requested_by = tuple(
        sorted(
            {
                f"@{review.author_login}" if review.author_login else "unknown reviewer"
                for review in pr.latest_reviews
                if review.state.upper() == "CHANGES_REQUESTED"
            }
        )
    )
    has_blocking_review = (
        not pr.reviews_complete
        or bool(changes_requested_by)
        or review_decision == "CHANGES_REQUESTED"
    )
    if not pr.reviews_complete:
        waiting_reasons.append("Review list was truncated; failing closed")
    if changes_requested_by:
        waiting_reasons.append(
            f"Changes requested by: {', '.join(changes_requested_by)}"
        )
    elif review_decision == "CHANGES_REQUESTED":
        waiting_reasons.append("GitHub review decision is CHANGES_REQUESTED")

    if is_conflicting:
        classification = "conflicting"
    elif is_excluded:
        classification = "excluded"
    elif not waiting_reasons:
        classification = "queue-eligible"
    else:
        classification = "waiting"

    should_enable_auto_merge = (
        classification == "queue-eligible"
        and merge_state != "CLEAN"
        and not pr.auto_merge_enabled
        and not pr.in_merge_queue
    )
    should_disable_auto_merge = (
        classification != "queue-eligible"
        and pr.auto_merge_enabled
    )

    return AuditDecision(
        classification=classification,
        is_conflicting=is_conflicting,
        is_stale=is_stale,
        is_excluded=is_excluded,
        exclusion_reasons=tuple(exclusion_reasons),
        protected_paths=protected_paths,
        passing_checks=passing_checks,
        failing_checks=failing_checks,
        pending_checks=pending_checks,
        unresolved_thread_count=pr.unresolved_thread_count,
        behind_by=pr.behind_by,
        conflicting_files=pr.conflicting_files,
        desired_labels=frozenset(desired_labels),
        should_enable_auto_merge=should_enable_auto_merge,
        waiting_reasons=tuple(waiting_reasons),
        review_decision=review_decision,
        changes_requested_by=changes_requested_by,
        has_blocking_review=has_blocking_review,
        should_disable_auto_merge=should_disable_auto_merge,
    )


def render_triage_comment(decision: AuditDecision, pr: PullRequestSnapshot) -> str:
    """Render a deterministic Markdown triage comment containing ``COMMENT_MARKER``."""
    lines: list[str] = [
        COMMENT_MARKER,
        "### Automated PR Conflict & Merge Queue Triage",
        "",
        f"- **Status**: `{decision.classification}`",
    ]
    if decision.behind_by is not None:
        drift_note = " (stale)" if decision.is_stale else ""
        lines.append(
            f"- **Drift behind `{pr.base_ref_name}`**: {decision.behind_by} commit(s){drift_note}"
        )

    if decision.is_conflicting:
        lines.append("")
        lines.append("#### Merge Conflicts Detected")
        lines.append(
            f"This branch conflicts with `{pr.base_ref_name}` and cannot enter the Merge Queue until resolved."
        )
        if decision.conflicting_files:
            lines.append("")
            lines.append("Conflicting files:")
            for path in decision.conflicting_files:
                lines.append(f"- `{path}`")
        else:
            lines.append("")
            lines.append(
                "Merge `origin/main` into your branch locally to inspect and resolve the conflicting files."
            )

    if decision.is_excluded:
        lines.append("")
        lines.append("#### Auto-Merge Excluded")
        lines.append(
            "This PR is excluded from automatic Merge Queue enrollment and requires manual maintainer review/merge:"
        )
        for reason in decision.exclusion_reasons:
            lines.append(f"- {reason}")

    if decision.classification == "waiting" and decision.waiting_reasons:
        lines.append("")
        lines.append("#### Waiting Before Merge Queue")
        for reason in decision.waiting_reasons:
            lines.append(f"- {reason}")

    if decision.classification == "queue-eligible":
        lines.append("")
        lines.append("#### Merge Queue Ready")
        if pr.in_merge_queue:
            lines.append("This PR is currently in the GitHub Merge Queue.")
        elif pr.auto_merge_enabled or decision.should_enable_auto_merge:
            lines.append(
                "All required checks passed with zero unresolved review threads and no blocking reviews; auto-merge is enabled for Merge Queue."
            )
        elif pr.merge_state_status.upper() == "CLEAN":
            lines.append(
                "All required checks passed with zero unresolved review threads and no blocking reviews; this PR is already in `CLEAN` status and ready for direct merge without auto-merge enrollment."
            )

    return "\n".join(lines) + "\n"


def _normalize_allowed_bot_logins(
    allowed_bot_logins: Iterable[str] | None = None,
) -> frozenset[str]:
    """Normalize allowed bot logins to match both GraphQL (`name`) and REST (`name[bot]`) forms."""
    raw_logins = DEFAULT_BOT_AUTHOR_LOGINS if allowed_bot_logins is None else allowed_bot_logins
    normalized: set[str] = set()
    for login in raw_logins:
        cleaned = str(login).strip().lower()
        if not cleaned:
            continue
        normalized.add(cleaned)
        if cleaned.endswith("[bot]"):
            base = cleaned[:-5]
            if base:
                normalized.add(base)
        else:
            normalized.add(f"{cleaned}[bot]")
    return frozenset(normalized)


def is_allowed_bot_author(
    author_login: str,
    allowed_bot_logins: Iterable[str] | None = None,
) -> bool:
    """Return True only when author_login matches an allowed audit bot login."""
    cleaned = str(author_login or "").strip().lower()
    if not cleaned:
        return False
    return cleaned in _normalize_allowed_bot_logins(allowed_bot_logins)


def _extract_http_status_code(exc: Exception) -> int | None:
    """Extract an HTTP status code from urllib HTTPError or GitHubClient RuntimeError."""
    if isinstance(exc, urllib.error.HTTPError):
        return int(exc.code)
    message = str(exc)
    lowered = message.lower()
    for code in (403, 404):
        if f"({code})" in message or f"http {code}" in lowered:
            return code
    return None


def plan_actions(
    pr: PullRequestSnapshot,
    decision: AuditDecision,
    *,
    allowed_bot_logins: Iterable[str] | None = None,
) -> AuditActionPlan:
    """Compute idempotent label, comment, and auto-merge mutations for a PR."""
    current_labels = set(pr.labels)
    managed_names = set(MANAGED_LABELS.keys())

    labels_to_add = tuple(sorted(decision.desired_labels - current_labels))
    labels_to_remove = tuple(
        sorted((current_labels & managed_names) - decision.desired_labels)
    )

    existing_bot_comments = [
        c
        for c in pr.comments
        if COMMENT_MARKER in c.body
        and is_allowed_bot_author(c.author_login, allowed_bot_logins=allowed_bot_logins)
    ]
    needs_triage_comment = (
        decision.is_conflicting
        or decision.is_stale
        or decision.is_excluded
        or decision.has_blocking_review
        or decision.should_disable_auto_merge
    )

    comment_action = "none"
    comment_id: int | None = None
    comment_body: str | None = None

    if existing_bot_comments:
        target_comment = existing_bot_comments[-1]
        rendered = render_triage_comment(decision, pr)
        if target_comment.body.strip() != rendered.strip():
            comment_action = "update"
            comment_id = target_comment.database_id
            comment_body = rendered
    elif needs_triage_comment:
        comment_action = "create"
        comment_body = render_triage_comment(decision, pr)

    return AuditActionPlan(
        labels_to_add=labels_to_add,
        labels_to_remove=labels_to_remove,
        comment_action=comment_action,
        comment_id=comment_id,
        comment_body=comment_body,
        enable_auto_merge=decision.should_enable_auto_merge,
        disable_auto_merge=decision.should_disable_auto_merge,
    )


class GitHubGraphQLError(RuntimeError):
    """Raised when the GitHub GraphQL API returns an ``errors`` payload."""

    def __init__(self, errors: Sequence[Any]) -> None:
        errors_list = list(errors) if isinstance(errors, (list, tuple)) else [errors]
        self.errors: tuple[Any, ...] = tuple(errors_list)
        self.error_types: frozenset[str] = frozenset(
            str(err.get("type") or "").upper()
            for err in self.errors
            if isinstance(err, dict) and err.get("type")
        )
        super().__init__(f"GitHub GraphQL error: {errors_list}")

    def has_error_type(self, error_type: str) -> bool:
        return error_type.upper() in self.error_types


class GitHubClient:
    """Minimal standard-library GitHub GraphQL + REST API client."""

    def __init__(self, repo: str, token: str, api_base: str = "https://api.github.com") -> None:
        if "/" not in repo:
            raise ValueError(f"Expected repo in 'owner/name' format, got {repo!r}")
        self.repo = repo
        self.owner, self.name = repo.split("/", 1)
        self.token = token
        self.api_base = api_base.rstrip("/")
        self._ensured_labels: set[str] = set()

    def _request_json(
        self,
        method: str,
        url: str,
        payload: dict[str, Any] | None = None,
    ) -> Any:
        data = None
        headers = {
            "Accept": "application/vnd.github+json",
            "Authorization": f"Bearer {self.token}",
            "X-GitHub-Api-Version": "2022-11-28",
            "User-Agent": "linkpoint-pr-audit",
        }
        if payload is not None:
            data = json.dumps(payload).encode("utf-8")
            headers["Content-Type"] = "application/json"

        req = urllib.request.Request(url, data=data, headers=headers, method=method)
        try:
            with urllib.request.urlopen(req, timeout=30) as resp:
                raw = resp.read().decode("utf-8")
                return json.loads(raw) if raw else None
        except urllib.error.HTTPError as exc:
            body = exc.read().decode("utf-8", errors="replace")
            raise RuntimeError(f"GitHub API {method} {url} failed ({exc.code}): {body}") from exc

    def graphql(self, query: str, variables: dict[str, Any]) -> dict[str, Any]:
        result = self._request_json(
            "POST",
            f"{self.api_base}/graphql",
            {"query": query, "variables": variables},
        )
        if isinstance(result, dict) and result.get("errors"):
            raise GitHubGraphQLError(result["errors"])
        return result.get("data") or {}

    def _paginate_pr_connection(
        self,
        pr_id: str,
        query: str,
        field_name: str,
        initial_conn: dict[str, Any],
        max_pages: int = MAX_PAGINATION_PAGES,
    ) -> tuple[list[dict[str, Any]], bool]:
        nodes = list(initial_conn.get("nodes") or [])
        page_info = initial_conn.get("pageInfo") or {}
        has_next = bool(page_info.get("hasNextPage"))
        cursor = page_info.get("endCursor")
        pages = 0
        while has_next and cursor and pages < max_pages:
            data = self.graphql(query, {"id": pr_id, "cursor": cursor})
            node = data.get("node") or {}
            conn = node.get(field_name) or {}
            nodes.extend(conn.get("nodes") or [])
            page_info = conn.get("pageInfo") or {}
            has_next = bool(page_info.get("hasNextPage"))
            cursor = page_info.get("endCursor")
            pages += 1
        return nodes, not has_next

    def _paginate_check_contexts(
        self,
        pr_id: str,
        initial_conn: dict[str, Any],
        expected_commit_oid: str = "",
        max_pages: int = MAX_PAGINATION_PAGES,
    ) -> tuple[list[dict[str, Any]], bool]:
        nodes = [c for c in (initial_conn.get("nodes") or []) if isinstance(c, dict)]
        page_info = initial_conn.get("pageInfo") or {}
        has_next = bool(page_info.get("hasNextPage"))
        cursor = page_info.get("endCursor")
        pages = 0
        while has_next and cursor and pages < max_pages:
            data = self.graphql(
                PR_CHECK_CONTEXTS_PAGE_QUERY,
                {"id": pr_id, "cursor": cursor},
            )
            node = data.get("node") or {}
            commits_nodes = (node.get("commits") or {}).get("nodes") or []
            if not commits_nodes:
                return nodes, False
            commit = commits_nodes[-1].get("commit") or {}
            page_oid = str(commit.get("oid") or "")
            if expected_commit_oid and page_oid and page_oid != expected_commit_oid:
                return nodes, False
            rollup = commit.get("statusCheckRollup") or {}
            conn = rollup.get("contexts") or {}
            nodes.extend(c for c in (conn.get("nodes") or []) if isinstance(c, dict))
            page_info = conn.get("pageInfo") or {}
            has_next = bool(page_info.get("hasNextPage"))
            cursor = page_info.get("endCursor")
            pages += 1
        return nodes, not has_next

    def fetch_compare_behind_by(self, base_ref: str, head_sha: str) -> int | None:
        encoded_base = urllib.parse.quote(base_ref, safe="")
        encoded_head = urllib.parse.quote(head_sha, safe="")
        url = f"{self.api_base}/repos/{self.repo}/compare/{encoded_base}...{encoded_head}"
        try:
            data = self._request_json("GET", url)
            behind = data.get("behind_by")
            return int(behind) if isinstance(behind, int) else None
        except RuntimeError:
            return None

    def fetch_open_pull_requests(
        self,
        base_branch: str,
        pr_number: int | None = None,
    ) -> list[PullRequestSnapshot]:
        snapshots: list[PullRequestSnapshot] = []
        cursor: str | None = None
        while True:
            data = self.graphql(
                OPEN_PRS_GRAPHQL_QUERY,
                {
                    "owner": self.owner,
                    "name": self.name,
                    "baseRefName": base_branch,
                    "cursor": cursor,
                },
            )
            pr_conn = (data.get("repository") or {}).get("pullRequests") or {}
            for node in pr_conn.get("nodes") or []:
                if not isinstance(node, dict):
                    continue
                number = int(node["number"])
                if pr_number is not None and number != pr_number:
                    continue
                if bool(node.get("isDraft")):
                    continue

                pr_id = str(node["id"])
                file_nodes, files_complete = self._paginate_pr_connection(
                    pr_id, PR_FILES_PAGE_QUERY, "files", node.get("files") or {}
                )
                thread_nodes, threads_complete = self._paginate_pr_connection(
                    pr_id, PR_THREADS_PAGE_QUERY, "reviewThreads", node.get("reviewThreads") or {}
                )
                review_nodes, reviews_complete = self._paginate_pr_connection(
                    pr_id, PR_LATEST_REVIEWS_PAGE_QUERY, "latestReviews", node.get("latestReviews") or {}
                )
                comment_nodes, _ = self._paginate_pr_connection(
                    pr_id, PR_COMMENTS_PAGE_QUERY, "comments", node.get("comments") or {}
                )

                head_oid = str(node.get("headRefOid") or "")
                commits_nodes = (node.get("commits") or {}).get("nodes") or []
                latest_commit = (
                    (commits_nodes[-1].get("commit") or {})
                    if commits_nodes
                    else {}
                )
                latest_commit_oid = str(latest_commit.get("oid") or head_oid)
                rollup = latest_commit.get("statusCheckRollup") or {}
                check_context_nodes, check_contexts_complete = self._paginate_check_contexts(
                    pr_id,
                    rollup.get("contexts") or {},
                    expected_commit_oid=latest_commit_oid,
                )
                check_contexts = tuple(check_context_nodes)

                unresolved_count = sum(
                    1 for t in thread_nodes if isinstance(t, dict) and not bool(t.get("isResolved"))
                )
                latest_reviews = tuple(
                    PullRequestReview(
                        author_login=str((r.get("author") or {}).get("login") or ""),
                        state=str(r.get("state") or ""),
                    )
                    for r in review_nodes
                    if isinstance(r, dict) and r.get("state")
                )
                comments = tuple(
                    ExistingComment(
                        database_id=int(c["databaseId"]),
                        body=str(c.get("body") or ""),
                        author_login=str((c.get("author") or {}).get("login") or ""),
                    )
                    for c in comment_nodes
                    if isinstance(c, dict) and c.get("databaseId") is not None
                )
                labels = tuple(
                    str(lbl["name"])
                    for lbl in ((node.get("labels") or {}).get("nodes") or [])
                    if isinstance(lbl, dict) and lbl.get("name")
                )
                changed_files = tuple(
                    str(f["path"])
                    for f in file_nodes
                    if isinstance(f, dict) and f.get("path")
                )

                behind_by = self.fetch_compare_behind_by(base_branch, head_oid) if head_oid else None

                snapshots.append(
                    PullRequestSnapshot(
                        node_id=pr_id,
                        number=number,
                        title=str(node.get("title") or ""),
                        url=str(node.get("url") or ""),
                        is_draft=False,
                        is_cross_repository=bool(node.get("isCrossRepository")),
                        mergeable=str(node.get("mergeable") or "UNKNOWN"),
                        merge_state_status=str(node.get("mergeStateStatus") or "UNKNOWN"),
                        base_ref_name=str(node.get("baseRefName") or base_branch),
                        base_ref_oid=str(node.get("baseRefOid") or ""),
                        head_ref_name=str(node.get("headRefName") or ""),
                        head_ref_oid=head_oid,
                        auto_merge_enabled=node.get("autoMergeRequest") is not None,
                        in_merge_queue=node.get("mergeQueueEntry") is not None,
                        labels=labels,
                        changed_files=changed_files,
                        files_complete=files_complete,
                        unresolved_thread_count=unresolved_count,
                        threads_complete=threads_complete,
                        check_contexts=check_contexts,
                        comments=comments,
                        behind_by=behind_by,
                        review_decision=str(node.get("reviewDecision") or ""),
                        latest_reviews=latest_reviews,
                        reviews_complete=reviews_complete,
                        check_contexts_complete=check_contexts_complete,
                    )
                )

            page_info = pr_conn.get("pageInfo") or {}
            if not page_info.get("hasNextPage") or not page_info.get("endCursor"):
                break
            cursor = str(page_info["endCursor"])

        return sorted(snapshots, key=lambda item: item.number)

    def ensure_label(self, label_name: str) -> None:
        if label_name in self._ensured_labels:
            return
        meta = MANAGED_LABELS.get(label_name)
        if not meta:
            return
        encoded = urllib.parse.quote(label_name, safe="")
        try:
            self._request_json("GET", f"{self.api_base}/repos/{self.repo}/labels/{encoded}")
        except RuntimeError:
            try:
                self._request_json(
                    "POST",
                    f"{self.api_base}/repos/{self.repo}/labels",
                    {
                        "name": label_name,
                        "color": meta["color"],
                        "description": meta["description"],
                    },
                )
            except RuntimeError:
                pass
        self._ensured_labels.add(label_name)

    def add_labels(self, pr_number: int, labels: Sequence[str]) -> None:
        for label in labels:
            self.ensure_label(label)
        self._request_json(
            "POST",
            f"{self.api_base}/repos/{self.repo}/issues/{pr_number}/labels",
            {"labels": list(labels)},
        )

    def remove_label(self, pr_number: int, label: str) -> None:
        encoded = urllib.parse.quote(label, safe="")
        try:
            self._request_json(
                "DELETE",
                f"{self.api_base}/repos/{self.repo}/issues/{pr_number}/labels/{encoded}",
            )
        except RuntimeError as exc:
            if "(404)" not in str(exc):
                raise

    def create_comment(self, pr_number: int, body: str) -> None:
        self._request_json(
            "POST",
            f"{self.api_base}/repos/{self.repo}/issues/{pr_number}/comments",
            {"body": body},
        )

    def update_comment(self, comment_id: int, body: str) -> None:
        self._request_json(
            "PATCH",
            f"{self.api_base}/repos/{self.repo}/issues/comments/{comment_id}",
            {"body": body},
        )

    def enable_auto_merge(self, pull_request_id: str, merge_method: str) -> None:
        self.graphql(
            ENABLE_AUTO_MERGE_MUTATION,
            {"pullRequestId": pull_request_id, "mergeMethod": merge_method},
        )

    def disable_auto_merge(self, pull_request_id: str) -> None:
        try:
            self.graphql(
                DISABLE_AUTO_MERGE_MUTATION,
                {"pullRequestId": pull_request_id},
            )
        except RuntimeError as exc:
            lowered = str(exc).lower()
            if not any(msg in lowered for msg in IGNORABLE_DISABLE_AUTO_MERGE_ERRORS):
                raise


def apply_actions(
    client: Any,
    pr: PullRequestSnapshot,
    plan: AuditActionPlan,
    merge_method: str,
    dry_run: bool = False,
) -> list[str]:
    """Execute (or log in dry-run mode) the planned idempotent actions for a PR."""
    executed: list[str] = []
    prefix = "[dry-run] " if dry_run else ""

    if plan.labels_to_add:
        if not dry_run:
            client.add_labels(pr.number, plan.labels_to_add)
        executed.append(f"{prefix}add labels {list(plan.labels_to_add)}")

    for label in plan.labels_to_remove:
        if not dry_run:
            client.remove_label(pr.number, label)
        executed.append(f"{prefix}remove label {label!r}")

    if plan.comment_action == "create" and plan.comment_body is not None:
        if not dry_run:
            client.create_comment(pr.number, plan.comment_body)
        executed.append(f"{prefix}create triage comment")
    elif (
        plan.comment_action == "update"
        and plan.comment_id is not None
        and plan.comment_body is not None
    ):
        if not dry_run:
            try:
                client.update_comment(plan.comment_id, plan.comment_body)
            except (RuntimeError, urllib.error.HTTPError) as exc:
                status_code = _extract_http_status_code(exc)
                if status_code in (403, 404):
                    print(
                        f"[audit_open_prs] warning: failed to update triage comment #{plan.comment_id} "
                        f"on PR #{pr.number} (HTTP {status_code}): {exc}",
                        file=sys.stderr,
                    )
                    executed.append(
                        f"warning: failed to update triage comment #{plan.comment_id} (HTTP {status_code})"
                    )
                else:
                    raise
            else:
                executed.append(f"{prefix}update triage comment #{plan.comment_id}")
        else:
            executed.append(f"{prefix}update triage comment #{plan.comment_id}")

    if plan.disable_auto_merge:
        if not dry_run:
            client.disable_auto_merge(pr.node_id)
        executed.append(f"{prefix}disable auto-merge")

    if plan.enable_auto_merge:
        if not dry_run:
            try:
                client.enable_auto_merge(pr.node_id, merge_method)
            except GitHubGraphQLError as exc:
                if exc.error_types == frozenset({"UNPROCESSABLE"}):
                    print(
                        f"[audit_open_prs] warning: skipping auto-merge for PR #{pr.number} "
                        f"(GraphQL UNPROCESSABLE): {exc}",
                        file=sys.stderr,
                    )
                    executed.append(
                        f"{prefix}skip auto-merge ({merge_method}): GraphQL UNPROCESSABLE"
                    )
                else:
                    raise
            else:
                executed.append(f"{prefix}enable auto-merge ({merge_method})")
        else:
            executed.append(f"{prefix}enable auto-merge ({merge_method})")

    return executed


def audit_pull_requests(
    client: Any,
    pull_requests: Sequence[PullRequestSnapshot],
    required_checks: Sequence[str],
    merge_method: str,
    stale_threshold: int = DEFAULT_STALE_THRESHOLD,
    dry_run: bool = False,
    repo_root: str | None = None,
    sensitive_policy: dict[str, list[str]] | None = None,
    policy_path: str | Path | None = None,
    sensitive_paths: str | Path | None = None,
    allowed_bot_logins: Iterable[str] | None = None,
) -> list[dict[str, Any]]:
    """Audit a sequence of open non-draft PRs deterministically."""
    resolved_policy = sensitive_policy
    policy_error: str | None = None
    if resolved_policy is None:
        explicit_policy_path = policy_path if policy_path is not None else sensitive_paths
        effective_policy_path: str | Path | None
        if explicit_policy_path is not None:
            effective_policy_path = explicit_policy_path
        elif repo_root is not None:
            effective_policy_path = Path(repo_root) / _sensitive_paths.DEFAULT_POLICY_REL_PATH
        else:
            effective_policy_path = None
        try:
            resolved_policy = _sensitive_paths.load_sensitive_path_policy(
                repo_root=repo_root or ".",
                policy_path=effective_policy_path,
            )
        except Exception as exc:
            policy_error = str(exc) or exc.__class__.__name__

    results: list[dict[str, Any]] = []
    for pr in sorted(pull_requests, key=lambda item: item.number):
        enriched = pr
        if (
            repo_root
            and not pr.conflicting_files
            and (pr.mergeable.upper() == "CONFLICTING" or pr.merge_state_status.upper() == "DIRTY")
        ):
            conflict_files = detect_conflicting_files_git(
                repo_root=repo_root,
                base_sha=pr.base_ref_oid,
                pr_number=pr.number,
                head_sha=pr.head_ref_oid,
                base_ref=pr.base_ref_name,
            )
            if conflict_files:
                enriched = PullRequestSnapshot(
                    **{**pr.__dict__, "conflicting_files": conflict_files}
                )

        decision = classify_pr(
            enriched,
            required_checks=required_checks,
            stale_threshold=stale_threshold,
            sensitive_policy=resolved_policy,
            policy_error=policy_error,
        )
        plan = plan_actions(
            enriched,
            decision,
            allowed_bot_logins=allowed_bot_logins,
        )
        error_message: str | None = None
        try:
            actions = apply_actions(
                client=client,
                pr=enriched,
                plan=plan,
                merge_method=merge_method,
                dry_run=dry_run,
            )
        except Exception as exc:
            error_message = str(exc) or exc.__class__.__name__
            print(
                f"[audit_open_prs] error: failed to apply actions for PR #{enriched.number}: {error_message}",
                file=sys.stderr,
            )
            actions = [f"error: {error_message}"]
        auto_merge_skipped = any(
            action.startswith("skip auto-merge") for action in actions
        )
        if auto_merge_skipped:
            auto_merge_action = "skip"
        elif plan.enable_auto_merge:
            auto_merge_action = "enable"
        elif plan.disable_auto_merge:
            auto_merge_action = "disable"
        else:
            auto_merge_action = "none"

        results.append(
            {
                "number": enriched.number,
                "title": enriched.title,
                "classification": decision.classification,
                "behind_by": decision.behind_by,
                "desired_labels": sorted(decision.desired_labels),
                "conflicting_files": list(decision.conflicting_files),
                "protected_paths": list(decision.protected_paths),
                "failing_checks": list(decision.failing_checks),
                "pending_checks": list(decision.pending_checks),
                "unresolved_threads": decision.unresolved_thread_count,
                "review_decision": decision.review_decision,
                "changes_requested_by": list(decision.changes_requested_by),
                "waiting_reasons": list(decision.waiting_reasons),
                "auto_merge_action": auto_merge_action,
                "enable_auto_merge": plan.enable_auto_merge and not auto_merge_skipped,
                "disable_auto_merge": plan.disable_auto_merge,
                "actions": actions,
                "error": error_message,
            }
        )
    return results


def _sanitize_markdown_cell(text: str) -> str:
    """Escape pipe characters and collapse newlines for Markdown table cells."""
    return " ".join(text.splitlines()).replace("|", "\\|").strip()


def format_step_summary(results: Sequence[dict[str, Any]], dry_run: bool) -> str:
    """Format a deterministic Markdown table for GITHUB_STEP_SUMMARY."""
    mode = "Dry-Run" if dry_run else "Live"
    error_count = sum(1 for item in results if item.get("error"))
    lines = [
        f"## PR Conflict & Merge Queue Audit ({mode})",
        "",
        f"Audited **{len(results)}** open non-draft pull request(s).",
        "",
    ]
    if error_count:
        lines.append(
            f"Encountered errors on **{error_count}** pull request(s); remaining pull requests were still audited."
        )
        lines.append("")
    if not results:
        lines.append("No open non-draft pull requests found.")
        return "\n".join(lines) + "\n"

    lines.extend(
        [
            "| PR | Classification | Behind `main` | Auto-Merge | Labels | Actions |",
            "| --- | --- | ---: | --- | --- | --- |",
        ]
    )
    for item in results:
        behind = "—" if item["behind_by"] is None else str(item["behind_by"])
        auto_merge_raw = item.get("auto_merge_action", "none")
        auto_merge = (
            f"`{auto_merge_raw}`"
            if auto_merge_raw in ("enable", "disable", "skip")
            else "—"
        )
        labels = ", ".join(f"`{lbl}`" for lbl in item["desired_labels"]) or "—"
        actions = (
            "; ".join(_sanitize_markdown_cell(str(action)) for action in item["actions"])
            or "no changes"
        )
        lines.append(
            f"| #{item['number']} | `{item['classification']}` | {behind} | {auto_merge} | {labels} | {actions} |"
        )
    return "\n".join(lines) + "\n"


def parse_args(argv: Sequence[str] | None = None) -> argparse.Namespace:
    parser = argparse.ArgumentParser(
        description="Audit open PRs for merge conflicts, drift, exclusions, and Merge Queue eligibility."
    )
    parser.add_argument(
        "--repo",
        default=os.environ.get("GITHUB_REPOSITORY", "Kaleaon/Linkpoint-Android"),
        help="Target GitHub repository in owner/repo format.",
    )
    parser.add_argument(
        "--base-branch",
        default="main",
        help="Target base branch name (default: main).",
    )
    parser.add_argument(
        "--ruleset",
        default=".github/rulesets/main-protection.json",
        help="Path to main-protection.json ruleset file.",
    )
    parser.add_argument(
        "--sensitive-paths",
        default=DEFAULT_SENSITIVE_PATHS,
        help=f"Path to sensitive-paths.json policy file (default: {DEFAULT_SENSITIVE_PATHS}).",
    )
    parser.add_argument(
        "--stale-threshold",
        type=int,
        default=DEFAULT_STALE_THRESHOLD,
        help=f"Commits behind base branch before applying {LABEL_STALE_BRANCH} (default: {DEFAULT_STALE_THRESHOLD}).",
    )
    parser.add_argument(
        "--pr-number",
        type=int,
        default=None,
        help="Optional single PR number to audit.",
    )
    parser.add_argument(
        "--repo-root",
        default=".",
        help="Local git checkout path used for read-only conflict file detection.",
    )
    parser.add_argument(
        "--bot-login",
        default=None,
        help="Optional bot author login override allowed for triage comment updates (defaults to github-actions / github-actions[bot]).",
    )
    parser.add_argument(
        "--dry-run",
        action="store_true",
        help="Compute and log deterministic decisions without modifying labels, comments, or auto-merge.",
    )
    parser.add_argument(
        "--json",
        action="store_true",
        help="Print structured JSON summary to stdout.",
    )
    return parser.parse_args(argv)


def main(argv: Sequence[str] | None = None) -> int:
    args = parse_args(argv)
    raw_sensitive_paths = (
        Path(args.sensitive_paths)
        if args.sensitive_paths
        else _sensitive_paths.DEFAULT_POLICY_REL_PATH
    )
    sensitive_paths_file = (
        raw_sensitive_paths
        if raw_sensitive_paths.is_absolute()
        else Path(args.repo_root) / raw_sensitive_paths
    )
    try:
        sensitive_policy = _sensitive_paths.load_sensitive_path_policy(
            policy_path=sensitive_paths_file,
        )
    except Exception as exc:
        print(
            f"audit_open_prs error: failed to load sensitive-paths policy from {sensitive_paths_file}: {exc}",
            file=sys.stderr,
        )
        return 1

    token = os.environ.get("GH_TOKEN") or os.environ.get("GITHUB_TOKEN") or ""
    if not token:
        print(
            "audit_open_prs error: GH_TOKEN or GITHUB_TOKEN environment variable is required.",
            file=sys.stderr,
        )
        return 1

    required_checks, merge_method = load_ruleset_config(Path(args.ruleset))
    client = GitHubClient(repo=args.repo, token=token)
    open_prs = client.fetch_open_pull_requests(
        base_branch=args.base_branch,
        pr_number=args.pr_number,
    )
    allowed_bot_logins = (args.bot_login,) if args.bot_login else None
    results = audit_pull_requests(
        client=client,
        pull_requests=open_prs,
        required_checks=required_checks,
        merge_method=merge_method,
        stale_threshold=args.stale_threshold,
        dry_run=args.dry_run,
        repo_root=args.repo_root,
        sensitive_policy=sensitive_policy,
        allowed_bot_logins=allowed_bot_logins,
    )

    if args.json:
        print(json.dumps(results, indent=2, sort_keys=True))
    else:
        mode = "dry-run" if args.dry_run else "live"
        print(
            f"[audit_open_prs] Audited {len(results)} open non-draft PR(s) in {args.repo} "
            f"(mode={mode}, merge_method={merge_method}, stale_threshold={args.stale_threshold})."
        )
        for item in results:
            actions_text = "; ".join(item["actions"]) if item["actions"] else "no changes"
            print(
                f"  PR #{item['number']}: classification={item['classification']} "
                f"behind={item['behind_by']} labels={item['desired_labels']} actions=[{actions_text}]"
            )

    summary_path = os.environ.get("GITHUB_STEP_SUMMARY")
    if summary_path:
        with open(summary_path, "a", encoding="utf-8") as fh:
            fh.write(format_step_summary(results, dry_run=args.dry_run))

    return 0


if __name__ == "__main__":
    sys.exit(main())
