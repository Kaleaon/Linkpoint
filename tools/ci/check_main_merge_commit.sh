#!/usr/bin/env bash
# Verifies that the target commit on refs/heads/main either is a merge commit
# (>= 2 parents) or maps to an associated merged pull request via the GitHub API
# (GET /repos/{owner}/{repo}/commits/{sha}/pulls), rejecting unauthorized
# single-parent direct pushes.
#
# Usage:
#   ./tools/ci/check_main_merge_commit.sh [commit_ref]
#
# Environment variables (used when parent count < 2):
#   GITHUB_REPOSITORY                 Repository in "owner/repo" format (required)
#   GITHUB_TOKEN                      Optional Bearer token (read-only pull-requests: read)
#   GITHUB_API_URL                    GitHub REST API base URL (default: https://api.github.com)
#   CHECK_MAIN_MERGE_TARGET_BRANCH    Expected PR base branch (default: main)
#   CHECK_MAIN_MERGE_MAX_ATTEMPTS     Max API attempts for transient/consistency retries (default: 4)
#   CHECK_MAIN_MERGE_RETRY_DELAY_SECS Base backoff delay in seconds between retries (default: 2)
#   CHECK_MAIN_MERGE_TIMEOUT_SECS     Per-request HTTP timeout in seconds (default: 15)

set -euo pipefail

COMMIT_REF="${1:-HEAD}"
PARENTS_LINE="$(git rev-list --parents -n 1 "$COMMIT_REF")"

# Format: "<commit_sha> [<parent1_sha> [<parent2_sha> ...]]"
read -r -a FIELDS <<< "$PARENTS_LINE"
COMMIT_SHA="${FIELDS[0]}"
PARENT_COUNT=$((${#FIELDS[@]} - 1))

if [ "$PARENT_COUNT" -ge 2 ]; then
    echo "[check_main_merge_commit] OK: ${COMMIT_SHA} is a merge commit with ${PARENT_COUNT} parents."
    exit 0
fi

SUBJECT="$(git log -1 --pretty=format:%s "$COMMIT_SHA")"

if ! command -v python3 >/dev/null 2>&1; then
    echo "::error title=GitHub API error verifying PR provenance::python3 is required to verify pull request provenance for commit ${COMMIT_SHA}"
    echo "check_main_merge_commit error: python3 is required to verify pull request provenance for ${COMMIT_SHA}." >&2
    exit 1
fi

COMMIT_SHA="$COMMIT_SHA" \
PARENT_COUNT="$PARENT_COUNT" \
COMMIT_SUBJECT="$SUBJECT" \
python3 - <<'PY'
import json
import os
import sys
import time
import urllib.error
import urllib.parse
import urllib.request


def escape_annotation(value: str) -> str:
    return (
        value.replace("%", "%25")
        .replace("\r", "%0D")
        .replace("\n", "%0A")
    )


def parse_positive_int(env_name: str, default: int) -> int:
    raw = os.environ.get(env_name, "").strip()
    if not raw:
        return default
    try:
        parsed = int(raw)
    except ValueError:
        return default
    return max(1, parsed)


def parse_non_negative_float(env_name: str, default: float) -> float:
    raw = os.environ.get(env_name, "").strip()
    if not raw:
        return default
    try:
        parsed = float(raw)
    except ValueError:
        return default
    return max(0.0, parsed)


sha = os.environ["COMMIT_SHA"]
parent_count = os.environ["PARENT_COUNT"]
subject = os.environ.get("COMMIT_SUBJECT", "")
repo = os.environ.get("GITHUB_REPOSITORY", "").strip()
token = os.environ.get("GITHUB_TOKEN", "").strip()
api_url = os.environ.get("GITHUB_API_URL", "https://api.github.com").strip() or "https://api.github.com"
target_branch = os.environ.get("CHECK_MAIN_MERGE_TARGET_BRANCH", "main").strip() or "main"
max_attempts = parse_positive_int("CHECK_MAIN_MERGE_MAX_ATTEMPTS", 4)
retry_delay = parse_non_negative_float("CHECK_MAIN_MERGE_RETRY_DELAY_SECS", 2.0)
timeout_secs = parse_non_negative_float("CHECK_MAIN_MERGE_TIMEOUT_SECS", 15.0)
if timeout_secs <= 0.0:
    timeout_secs = 15.0

if not repo or repo.count("/") != 1:
    msg = (
        f"Commit {sha} on refs/heads/{target_branch} has {parent_count} parent(s) "
        f"and GITHUB_REPOSITORY is unset or invalid so pull request provenance could not be verified: {subject}"
    )
    print(f"::error title=Direct push detected on main::{escape_annotation(msg)}")
    print(
        f"check_main_merge_commit error: single-parent direct push detected on main "
        f"(GITHUB_REPOSITORY unset/invalid; {sha}: {subject}).",
        file=sys.stderr,
    )
    sys.exit(1)

owner, repo_name = repo.split("/", 1)
if not owner or not repo_name:
    msg = (
        f"Commit {sha} on refs/heads/{target_branch} has {parent_count} parent(s) "
        f"and GITHUB_REPOSITORY ({repo}) is invalid so pull request provenance could not be verified: {subject}"
    )
    print(f"::error title=Direct push detected on main::{escape_annotation(msg)}")
    print(
        f"check_main_merge_commit error: single-parent direct push detected on main "
        f"(invalid GITHUB_REPOSITORY={repo!r}; {sha}: {subject}).",
        file=sys.stderr,
    )
    sys.exit(1)

endpoint = (
    f"{api_url.rstrip('/')}/repos/"
    f"{urllib.parse.quote(owner, safe='')}/"
    f"{urllib.parse.quote(repo_name, safe='')}/commits/"
    f"{urllib.parse.quote(sha, safe='')}/pulls?per_page=100"
)

headers = {
    "Accept": "application/vnd.github+json",
    "X-GitHub-Api-Version": "2022-11-28",
    "User-Agent": "Linkpoint-Android-check-main-merge-commit",
}
if token:
    headers["Authorization"] = f"Bearer {token}"

retryable_statuses = {404, 408, 422, 429, 500, 502, 503, 504}
last_api_error: str | None = None
attempts_made = 0

for attempt in range(1, max_attempts + 1):
    attempts_made = attempt
    req = urllib.request.Request(endpoint, headers=headers, method="GET")
    try:
        with urllib.request.urlopen(req, timeout=timeout_secs) as resp:
            raw_body = resp.read().decode("utf-8", errors="replace")
        payload = json.loads(raw_body)
        if not isinstance(payload, list):
            raise ValueError(f"Expected JSON array from GitHub pulls API, got {type(payload).__name__}")

        last_api_error = None
        for pr in payload:
            if not isinstance(pr, dict):
                continue
            merged_at = pr.get("merged_at")
            if not isinstance(merged_at, str) or not merged_at.strip():
                continue
            base = pr.get("base")
            if isinstance(base, dict):
                base_ref = base.get("ref")
                if isinstance(base_ref, str) and base_ref and base_ref != target_branch:
                    continue
            pr_number = pr.get("number")
            pr_url = pr.get("html_url")
            suffix = f" ({pr_url})" if isinstance(pr_url, str) and pr_url else ""
            print(
                f"[check_main_merge_commit] OK: {sha} is associated with merged PR #{pr_number}{suffix}."
            )
            sys.exit(0)

        # No merged PR found yet; retry briefly to absorb post-merge eventual consistency.
        if attempt < max_attempts and retry_delay > 0:
            time.sleep(retry_delay * attempt)
    except urllib.error.HTTPError as exc:
        body_snippet = ""
        try:
            body_snippet = exc.read().decode("utf-8", errors="replace").strip().replace("\n", " ")[:200]
        except Exception:
            body_snippet = ""
        last_api_error = f"HTTP {exc.code}" + (f" ({body_snippet})" if body_snippet else "")

        is_rate_limited_403 = exc.code == 403 and (
            exc.headers.get("X-RateLimit-Remaining") == "0"
            or bool(exc.headers.get("Retry-After"))
        )
        should_retry = exc.code in retryable_statuses or is_rate_limited_403
        if should_retry and attempt < max_attempts:
            if retry_delay > 0:
                time.sleep(retry_delay * attempt)
            continue
        break
    except (urllib.error.URLError, TimeoutError, OSError, json.JSONDecodeError, ValueError) as exc:
        last_api_error = f"{type(exc).__name__}: {exc}"
        if attempt < max_attempts:
            if retry_delay > 0:
                time.sleep(retry_delay * attempt)
            continue
        break

if last_api_error is not None:
    msg = (
        f"Failed to verify pull request provenance for commit {sha} ({subject}) "
        f"via GitHub API after {attempts_made} attempt(s): {last_api_error}"
    )
    print(f"::error title=GitHub API error verifying PR provenance::{escape_annotation(msg)}")
    print(f"check_main_merge_commit error: {msg}", file=sys.stderr)
    sys.exit(1)

msg = (
    f"Commit {sha} on refs/heads/{target_branch} has {parent_count} parent(s) "
    f"and no associated merged pull request: {subject}"
)
print(f"::error title=Direct push detected on main::{escape_annotation(msg)}")
print(
    f"check_main_merge_commit error: single-parent direct push detected on main "
    f"with no associated merged pull request ({sha}: {subject}).",
    file=sys.stderr,
)
sys.exit(1)
PY
