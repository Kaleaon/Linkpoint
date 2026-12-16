#!/usr/bin/env python3
"""Module-scoped changed-file detector for CI and OpenSim live workflows.

On ``pull_request`` events, inspects ``git diff --name-only --no-renames HEAD^1 HEAD``
(when ``HEAD^2`` is present) and emits boolean outputs to ``$GITHUB_OUTPUT`` so each
job in ``reusable-verify.yml`` and ``opensim-live.yml`` can skip unrelated SDK/Gradle
or simulator work while preserving all required status check job names.

On ``merge_group`` events, inspects ``git diff --name-only --no-renames <base_sha> HEAD``
using ``--merge-group-base-sha`` (or ``--base-sha`` / ``$MERGE_GROUP_BASE_SHA``) when
``base_sha`` is a valid reachable commit.

On other events (``push``, ``workflow_dispatch``) or whenever the PR/merge-group diff
cannot be determined, fails open with all flags set to ``true``.
"""

from __future__ import annotations

import argparse
import json
import os
import re
import subprocess
import sys
import urllib.error
import urllib.request
from collections.abc import Callable, Iterable
from pathlib import Path

_CI_DIR = str(Path(__file__).resolve().parent)
if _CI_DIR not in sys.path:
    sys.path.insert(0, _CI_DIR)

from sensitive_paths import (  # noqa: E402
    DEFAULT_POLICY_REL_PATH,
    REQUIRED_SENSITIVE_CATEGORIES,
    _compile_glob_pattern,
    _normalize_owner,
    _normalize_repo_path,
    _resolve_policy_path,
    _segment_glob_to_regex,
    classify_sensitive_paths,
    load_sensitive_path_owners,
    load_sensitive_path_policy,
    path_matches_pattern,
)

DOC_ONLY_RE = re.compile(r"(\.md$|^docs/)")

SHARED_BUILD_CI_RE = re.compile(
    r"^("
    r"gradle/"
    r"|gradlew$"
    r"|build\.gradle"
    r"|settings\.gradle"
    r"|gradle\.properties$"
    r"|\.github/workflows/(ci|reusable-verify)\.yml$"
    r"|tools/ci/detect_ci_changes\.py$"
    r")"
)

SPOTLESS_RE = re.compile(r"(\.kts?$|^\.editorconfig$)")

CORE_RE = re.compile(
    r"^("
    r"core/"
    r"|test-vectors/"
    r"|tools/ci/wall_clock_polling_baseline\.txt$"
    r")"
)

MOCKGRID_RE = re.compile(
    r"^("
    r"mockgrid/"
    r"|core/src/main/"
    r"|core/src/testFixtures/"
    r"|core/build\.gradle"
    r"|tools/ci/wall_clock_polling_baseline\.txt$"
    r")"
)

APP_TEST_AND_LINT_RE = re.compile(
    r"^("
    r"app/"
    r"|core/src/main/"
    r"|core/src/testFixtures/"
    r"|core/src/test/resources/j2k/"
    r"|core/build\.gradle"
    r"|materials/"
    r"|\.github/actions/setup-(android-sdk|filament-matc)/"
    r"|tools/ci/wall_clock_polling_baseline\.txt$"
    r")"
)

FILAMENT_MATC_RE = re.compile(
    r"^("
    r"materials/"
    r"|app/src/main/assets/materials/"
    r"|gradle/libs\.versions\.toml$"
    r"|tools/compile_materials\.sh$"
    r"|tools/ci/setup_filament_matc\.sh$"
    r"|tools/ci/filament_matc\.sha256$"
    r"|\.github/actions/setup-filament-matc/"
    r"|\.github/workflows/(ci|reusable-verify)\.yml$"
    r"|tools/ci/detect_ci_changes\.py$"
    r")"
)

APP_BUILD_RE = re.compile(
    r"^("
    r"app/src/main/"
    r"|app/src/debug/"
    r"|app/build\.gradle"
    r"|core/src/main/"
    r"|core/build\.gradle"
    r"|materials/"
    r"|\.github/actions/setup-android-sdk/"
    r"|tools/ci/verify_apk_native_alignment\.py$"
    r")"
)

APP_INSTRUMENTATION_RE = re.compile(
    r"^("
    r"app/src/androidTest/"
    r"|app/src/debug/"
    r"|app/src/main/AndroidManifest\.xml$"
    r"|app/src/main/res/xml/"
    r"|app/src/main/cpp/"
    r"|app/build\.gradle"
    r"|core/src/main/"
    r"|core/build\.gradle"
    r"|\.github/actions/setup-android-(sdk|gmd)/"
    r"|app/src/main/kotlin/app/linkpoint/viewer/(LinkpointApp|MainActivity|ViewerService|LocalGridService|McpBridgeService|ViewerHost|BackgroundNotificationManager)\.kt$"
    r"|app/src/main/kotlin/app/linkpoint/viewer/(notifications|tiles|widgets|voice)/"
    r"|app/src/main/kotlin/app/linkpoint/viewer/chat/MlKitChatTranslationEngine\.kt$"
    r"|app/src/main/kotlin/app/linkpoint/viewer/data/Prefs\.kt$"
    r"|app/src/main/kotlin/app/linkpoint/viewer/diagnostics/AutoBugReporter\.kt$"
    r"|app/src/main/kotlin/app/linkpoint/viewer/ui/LoginScreen\.kt$"
    r"|app/src/main/kotlin/app/linkpoint/viewer/world/(NativeTextureCompressor|NativeJ2kDecoder|BoundedRenderCaches|Geometry)\.kt$"
    r"|app/src/main/kotlin/app/linkpoint/viewer/world/gles/(GlesContextManager|GlesGeometryCache)\.kt$"
    r"|app/src/main/kotlin/app/linkpoint/viewer/world/shared/SharedRenderResourcePool\.kt$"
    r"|app/src/main/kotlin/app/linkpoint/viewer/(?:.*/)?(NativeVoiceApmBridge|LinkpointAudioProcessingFactory)\.kt$"
    r")"
)

OPENSIM_RE = re.compile(
    r"^("
    r"core/"
    r"|mockgrid/"
    r"|tools/opensim/"
    r"|tools/ci/report_junit\.py$"
    r"|tools/ci/detect_ci_changes\.py$"
    r"|gradle/"
    r"|gradlew$"
    r"|build\.gradle(\.kts)?$"
    r"|settings\.gradle(\.kts)?$"
    r"|gradle\.properties$"
    r"|\.github/workflows/opensim-live\.yml$"
    r")"
)

ALL_TRUE_FLAGS: dict[str, bool] = {
    "code": True,
    "spotless": True,
    "core": True,
    "mockgrid": True,
    "jvm_gradle": True,
    "jvm_tests": True,
    "app": True,
    "filament_matc": True,
    "app_build": True,
    "app_instrumentation": True,
    "opensim": True,
}

def detect_sensitive_classification(
    event_name: str,
    repo_root: str = ".",
    policy_path: str | Path | None = None,
    changed_files: list[str] | None = None,
) -> tuple[dict[str, object], str]:
    """Compute sensitive-path classification and reason (fail-closed when diff is unavailable)."""
    if event_name != "pull_request":
        return (
            {
                "sensitive": True,
                "sensitive_categories": ["non_pr_event"],
                "automerge_eligible": False,
            },
            f"Non-PR event ({event_name or 'unknown'}); marking sensitive=true (fail-closed).",
        )

    files = changed_files if changed_files is not None else get_pr_changed_files(repo_root)
    if files is None:
        return (
            {
                "sensitive": True,
                "sensitive_categories": ["diff_unavailable"],
                "automerge_eligible": False,
            },
            "Could not determine PR merge-commit diff; failing closed with sensitive=true and automerge_eligible=false.",
        )

    result = classify_sensitive_paths(files, repo_root=repo_root, policy_path=policy_path)
    if result["sensitive"]:
        cats = ",".join(result["sensitive_categories"])
        return result, f"Sensitive path categories detected: {cats} (automerge_eligible=false)."
    return result, "No sensitive paths modified (automerge_eligible=true)."


def classify_changed_files(changed_files: Iterable[str]) -> dict[str, bool]:
    """Return CI execution flags for the given list of repo-relative file paths."""
    files = [path.strip() for path in changed_files if path and path.strip()]
    if not files:
        return dict(ALL_TRUE_FLAGS)

    non_doc_files = [path for path in files if not DOC_ONLY_RE.search(path)]
    if not non_doc_files:
        return {key: False for key in ALL_TRUE_FLAGS}

    shared_build = any(SHARED_BUILD_CI_RE.search(path) for path in non_doc_files)
    spotless = shared_build or any(SPOTLESS_RE.search(path) for path in non_doc_files)
    core = shared_build or any(CORE_RE.search(path) for path in non_doc_files)
    mockgrid = shared_build or any(MOCKGRID_RE.search(path) for path in non_doc_files)
    app = shared_build or any(APP_TEST_AND_LINT_RE.search(path) for path in non_doc_files)
    filament_matc = any(FILAMENT_MATC_RE.search(path) for path in non_doc_files)
    app_build = shared_build or any(APP_BUILD_RE.search(path) for path in non_doc_files)
    app_instrumentation = shared_build or any(APP_INSTRUMENTATION_RE.search(path) for path in non_doc_files)
    opensim = any(OPENSIM_RE.search(path) for path in non_doc_files)

    return {
        "code": True,
        "spotless": spotless,
        "core": core,
        "mockgrid": mockgrid,
        "jvm_gradle": spotless or core or mockgrid,
        "jvm_tests": core or mockgrid,
        "app": app,
        "filament_matc": filament_matc,
        "app_build": app_build,
        "app_instrumentation": app_instrumentation,
        "opensim": opensim,
    }


def get_pr_changed_files(repo_root: str = ".") -> list[str] | None:
    """Return changed files between HEAD^1 and HEAD for a PR merge commit, or None to fail open."""
    verify = subprocess.run(
        ["git", "rev-parse", "--verify", "HEAD^2"],
        cwd=repo_root,
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
        check=False,
    )
    if verify.returncode != 0:
        return None

    diff = subprocess.run(
        ["git", "-c", "core.quotepath=false", "diff", "--name-only", "--no-renames", "HEAD^1", "HEAD"],
        cwd=repo_root,
        capture_output=True,
        text=True,
        check=False,
    )
    if diff.returncode != 0:
        return None

    files = [line.strip() for line in diff.stdout.splitlines() if line.strip()]
    return files or None


ZERO_SHA = "0" * 40
MAX_PR_FILES_API_PAGES = 30
MAX_PR_FILES_API_COUNT = 3000


def fetch_pr_changed_files_from_api(
    repo: str,
    pr_number: str,
    token: str | None = None,
    *,
    api_url: str = "https://api.github.com",
    max_pages: int = MAX_PR_FILES_API_PAGES,
    max_files: int = MAX_PR_FILES_API_COUNT,
) -> list[str] | None:
    """Fetch changed file paths for a PR via the GitHub REST API.

    Returns ``None`` if required parameters are missing, the API call fails,
    the response hits the pagination cap (``max_pages`` or ``max_files``), or
    no files are returned, allowing callers to fall back to a local git diff.
    """
    repo = (repo or "").strip()
    pr_number = str(pr_number or "").strip()
    if not repo or not pr_number:
        return None

    base_url = (api_url or "https://api.github.com").rstrip("/")
    headers = {
        "Accept": "application/vnd.github+json",
        "X-GitHub-Api-Version": "2022-11-28",
        "User-Agent": "linkpoint-detect-ci-changes",
    }
    if token:
        headers["Authorization"] = f"Bearer {token}"

    next_url: str | None = f"{base_url}/repos/{repo}/pulls/{pr_number}/files?per_page=100"
    files: list[str] = []
    total_entries = 0
    pages = 0

    try:
        while next_url and pages < max_pages:
            req = urllib.request.Request(next_url, headers=headers)
            with urllib.request.urlopen(req, timeout=15) as resp:
                payload = json.loads(resp.read().decode("utf-8"))
                if not isinstance(payload, list):
                    return None
                pages += 1
                total_entries += len(payload)
                for item in payload:
                    if not isinstance(item, dict):
                        continue
                    filename = str(item.get("filename") or "").strip()
                    if filename:
                        files.append(filename)
                    prev_filename = str(item.get("previous_filename") or "").strip()
                    if prev_filename:
                        files.append(prev_filename)
                link_header = resp.headers.get("Link", "")
                next_match = re.search(r'<([^>]+)>;\s*rel="next"', link_header)
                next_url = next_match.group(1) if next_match else None
                if total_entries >= max_files:
                    return None
    except (urllib.error.URLError, OSError, TimeoutError, ValueError):
        return None

    if next_url is not None or not files:
        return None
    return files


def get_merge_group_changed_files(base_sha: str, repo_root: str = ".") -> list[str] | None:
    """Return changed files between merge_group base_sha and HEAD, or None to fail open."""
    sha = (base_sha or "").strip()
    if not sha or sha == ZERO_SHA:
        return None

    verify = subprocess.run(
        ["git", "cat-file", "-e", f"{sha}^{{commit}}"],
        cwd=repo_root,
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
        check=False,
    )
    if verify.returncode != 0:
        return None

    diff = subprocess.run(
        ["git", "-c", "core.quotepath=false", "diff", "--name-only", "--no-renames", sha, "HEAD", "--"],
        cwd=repo_root,
        capture_output=True,
        text=True,
        check=False,
    )
    if diff.returncode != 0:
        return None

    files = [line.strip() for line in diff.stdout.splitlines() if line.strip()]
    return files or None


get_base_sha_changed_files = get_merge_group_changed_files


def resolve_pr_changed_files(
    repo_root: str = ".",
    *,
    use_github_api: bool = False,
    repo: str = "",
    pr_number: str = "",
    token: str | None = None,
    api_url: str = "https://api.github.com",
    files_fetcher: Callable[[str, str, str | None], list[str] | None] | None = None,
) -> tuple[list[str] | None, str]:
    """Resolve changed files for a pull_request event via GitHub API (when enabled) or local git diff."""
    changed_files: list[str] | None = None
    source = "pull request"
    if use_github_api:
        if files_fetcher is not None:
            changed_files = files_fetcher(repo, pr_number, token)
        else:
            changed_files = fetch_pr_changed_files_from_api(
                repo=repo,
                pr_number=pr_number,
                token=token,
                api_url=api_url,
            )
        if changed_files is not None:
            source = "pull request via GitHub API"
    if changed_files is None:
        changed_files = get_pr_changed_files(repo_root)
    return changed_files, source


def _classify_pr_flags(
    changed_files: list[str] | None,
    source: str = "pull request",
) -> tuple[dict[str, bool], str]:
    """Classify CI flags and build a reason message from resolved pull request files."""
    if changed_files is None:
        return dict(ALL_TRUE_FLAGS), "Could not determine PR merge-commit diff; running full verification."

    flags = classify_changed_files(changed_files)
    if not flags["code"]:
        return flags, "Docs-only pull request detected."

    return flags, f"Detected {len(changed_files)} changed file(s) in {source}."


def detect_flags(
    event_name: str,
    repo_root: str = ".",
    merge_group_base_sha: str = "",
    *,
    base_sha: str | None = None,
    use_github_api: bool = False,
    repo: str = "",
    pr_number: str = "",
    token: str | None = None,
    api_url: str = "https://api.github.com",
    files_fetcher: Callable[[str, str, str | None], list[str] | None] | None = None,
) -> tuple[dict[str, bool], str]:
    """Compute CI flags and a human-readable reason for the current event."""
    if event_name == "pull_request":
        changed_files, source = resolve_pr_changed_files(
            repo_root=repo_root,
            use_github_api=use_github_api,
            repo=repo,
            pr_number=pr_number,
            token=token,
            api_url=api_url,
            files_fetcher=files_fetcher,
        )
        return _classify_pr_flags(changed_files, source)

    if event_name == "merge_group":
        effective_base_sha = merge_group_base_sha or (base_sha or "")
        changed_files = get_merge_group_changed_files(effective_base_sha, repo_root)
        if changed_files is None:
            return dict(ALL_TRUE_FLAGS), "Could not determine merge_group diff; running full verification."

        flags = classify_changed_files(changed_files)
        if not flags["code"]:
            return flags, "Docs-only merge_group detected."

        return flags, f"Detected {len(changed_files)} changed file(s) in merge_group."

    return dict(ALL_TRUE_FLAGS), f"Non-PR event ({event_name or 'unknown'}); running full verification."


def format_job_summary(job: str, flags: dict[str, bool], reason: str) -> str:
    """Build a concise, informative log message for the active job."""
    lines = [reason]
    if job == "core-and-mockgrid":
        if not flags["code"]:
            lines.append("Skipping CI helper unit tests, JDK/Gradle setup, Spotless, :core:test, and :mockgrid:test.")
        elif not flags["jvm_gradle"]:
            lines.append(
                "No Kotlin/Gradle, core, or mockgrid changes detected; "
                "skipping JDK/Gradle setup and JVM Gradle tasks (still running guardrails and tools/ci + tools/opensim unit tests)."
            )
        else:
            enabled = [name for name in ("spotless", "core", "mockgrid") if flags[name]]
            skipped = [name for name in ("spotless", "core", "mockgrid") if not flags[name]]
            msg = f"Running JVM Gradle checks: {', '.join(enabled)}."
            if skipped:
                msg += f" Skipping: {', '.join(skipped)}."
            lines.append(msg)
    elif job == "app-test-and-lint":
        if not flags["app"] and not flags["filament_matc"]:
            lines.append("No app, core main, or material changes detected; skipping Android SDK, Filament matc, and Gradle checks.")
        elif not flags["app"] and flags["filament_matc"]:
            lines.append("Only Filament material tooling changed; running matc freshness check and skipping Android SDK/Gradle.")
        elif flags["app"] and not flags["filament_matc"]:
            lines.append("Running Android app unit tests and lint; skipping Filament matc (no shader/material changes).")
        else:
            lines.append("Running Filament matc freshness check, Android app unit tests, and lint.")
    elif job == "app-build":
        if not flags["app_build"]:
            lines.append("No production app, core main, material, or build changes detected; skipping Android SDK and release APK build.")
        else:
            lines.append("Running Android SDK setup and release APK build.")
    elif job == "app-instrumentation":
        if not flags["app_instrumentation"]:
            lines.append(
                "No manifest, native JNI, component entry-point, androidTest, or build changes detected; "
                "skipping Android Managed Device instrumentation tests."
            )
        else:
            lines.append("Running Android SDK/GMD setup and Gradle Managed Device instrumentation tests.")
    elif job == "opensim-live":
        if not flags["opensim"]:
            lines.append("No OpenSim-relevant paths changed; skipping simulator boot.")
        else:
            lines.append("OpenSim-relevant paths changed; enabling OpenSim live tests.")
    return "\n".join(lines)


def write_github_outputs(
    flags: dict[str, bool],
    output_path: str | None,
    extra_outputs: dict[str, str] | None = None,
) -> None:
    """Append key=value lines to GITHUB_OUTPUT when configured."""
    if not output_path:
        return
    with open(output_path, "a", encoding="utf-8") as fh:
        for key, value in flags.items():
            fh.write(f"{key}={'true' if value else 'false'}\n")
        if extra_outputs:
            for key, value in extra_outputs.items():
                fh.write(f"{key}={value}\n")


def _format_sensitive_outputs(classification: dict[str, object]) -> dict[str, str]:
    sensitive = bool(classification["sensitive"])
    categories = classification["sensitive_categories"]
    if isinstance(categories, list):
        categories_str = ",".join(str(c) for c in categories)
    else:
        categories_str = str(categories or "")
    automerge_eligible = bool(classification["automerge_eligible"])
    return {
        "sensitive": "true" if sensitive else "false",
        "sensitive_categories": categories_str,
        "automerge_eligible": "true" if automerge_eligible else "false",
    }


def _fetch_pr_reviews(repo: str, pr_number: str, token: str | None) -> list[dict[str, object]]:
    """Fetch pull request reviews from the GitHub REST API."""
    url = f"https://api.github.com/repos/{repo}/pulls/{pr_number}/reviews?per_page=100"
    headers = {
        "Accept": "application/vnd.github+json",
        "X-GitHub-Api-Version": "2022-11-28",
        "User-Agent": "linkpoint-sensitive-path-gate",
    }
    if token:
        headers["Authorization"] = f"Bearer {token}"

    reviews: list[dict[str, object]] = []
    next_url: str | None = url
    while next_url:
        req = urllib.request.Request(next_url, headers=headers)
        with urllib.request.urlopen(req, timeout=15) as resp:
            payload = json.loads(resp.read().decode("utf-8"))
            if not isinstance(payload, list):
                raise ValueError("Unexpected GitHub reviews API response payload")
            reviews.extend(item for item in payload if isinstance(item, dict))
            link_header = resp.headers.get("Link", "")
            next_match = re.search(r'<([^>]+)>;\s*rel="next"', link_header)
            next_url = next_match.group(1) if next_match else None
    return reviews


def evaluate_sensitive_gate(
    event_name: str,
    sensitive: bool,
    sensitive_categories: str = "",
    repo: str = "",
    pr_number: str = "",
    head_sha: str = "",
    token: str | None = None,
    reviews_fetcher: Callable[[str, str, str | None], list[dict[str, object]]] | None = None,
    repo_root: str = ".",
    policy_path: str | Path | None = None,
) -> tuple[bool, str]:
    """Evaluate the Sensitive Path Gate status check (fail-closed on PRs)."""
    if not sensitive:
        return True, "Sensitive Path Gate passed: no sensitive paths modified (automerge_eligible=true)."

    if event_name == "merge_group":
        return True, (
            "Sensitive Path Gate passed on merge_group: branch ruleset code-owner review "
            f"enforcement already satisfied (categories: {sensitive_categories or 'unspecified'})."
        )

    if event_name in ("push", "workflow_dispatch"):
        return True, f"Sensitive Path Gate passed on non-PR event ({event_name})."

    if event_name != "pull_request":
        return False, f"Sensitive Path Gate failed closed: unsupported event '{event_name or 'unknown'}'."

    repo = repo.strip()
    pr_number = str(pr_number).strip()
    head_sha = head_sha.strip()
    if not repo or not pr_number or not head_sha:
        missing_fields = [
            name
            for name, value in (
                ("repository", repo),
                ("pull request number", pr_number),
                ("head commit SHA", head_sha),
            )
            if not value
        ]
        return False, (
            f"Sensitive Path Gate failed closed: missing {', '.join(missing_fields)} "
            f"for sensitive categories ({sensitive_categories or 'unspecified'})."
        )

    try:
        default_owners, category_owners = load_sensitive_path_owners(
            repo_root=repo_root,
            policy_path=policy_path,
        )
    except Exception as exc:
        return False, (
            f"Sensitive Path Gate failed closed: unable to load sensitive-path owners policy "
            f"for sensitive categories ({sensitive_categories or 'unspecified'}): {exc}"
        )

    matched_categories = [cat.strip() for cat in sensitive_categories.split(",") if cat.strip()]
    required_owners_by_category: dict[str, set[str]] = {}
    if not matched_categories:
        required_owners_by_category["unspecified"] = set(default_owners)
    else:
        for cat in matched_categories:
            owners = category_owners.get(cat)
            required_owners_by_category[cat] = set(owners) if owners else set(default_owners)

    all_authorized_owners: set[str] = set().union(*required_owners_by_category.values())
    if not all_authorized_owners:
        return False, (
            "Sensitive Path Gate failed closed: no authorized code owners configured "
            f"for sensitive categories ({sensitive_categories or 'unspecified'})."
        )

    fetcher = reviews_fetcher or _fetch_pr_reviews
    try:
        reviews = fetcher(repo, pr_number, token)
    except Exception as exc:
        return False, (
            f"Sensitive Path Gate failed closed: unable to query PR #{pr_number} reviews "
            f"for sensitive categories ({sensitive_categories or 'unspecified'}): {exc}"
        )

    latest_state_by_reviewer: dict[str, tuple[str, str, str]] = {}
    for review in reviews:
        state = str(review.get("state", "")).upper()
        if state not in ("APPROVED", "CHANGES_REQUESTED", "DISMISSED"):
            continue
        user = review.get("user")
        login = str(user.get("login", "")).strip() if isinstance(user, dict) else ""
        if not login:
            continue
        commit_id = str(review.get("commit_id") or "").strip()
        latest_state_by_reviewer[login.lower()] = (login, state, commit_id)

    changes_requested_owners = sorted(
        login
        for login_lower, (login, state, _commit_id) in latest_state_by_reviewer.items()
        if login_lower in all_authorized_owners and state == "CHANGES_REQUESTED"
    )
    if changes_requested_owners:
        return False, (
            f"Sensitive Path Gate blocked merge: authorized code owner(s) {', '.join(changes_requested_owners)} "
            f"requested changes for sensitive categories ({sensitive_categories or 'unspecified'})."
        )

    current_head_approvers: dict[str, str] = {
        login_lower: login
        for login_lower, (login, state, commit_id) in latest_state_by_reviewer.items()
        if state == "APPROVED" and commit_id == head_sha
    }

    uncovered_categories: list[str] = []
    satisfying_approvers: set[str] = set()
    for cat, required_owners in required_owners_by_category.items():
        matched_approvers = [
            current_head_approvers[owner]
            for owner in required_owners
            if owner in current_head_approvers
        ]
        if matched_approvers:
            satisfying_approvers.update(matched_approvers)
        else:
            uncovered_categories.append(cat)

    if not uncovered_categories:
        return True, (
            f"Sensitive Path Gate passed: sensitive categories ({sensitive_categories or 'unspecified'}) "
            f"verified by authorized code owner approving review(s) on current head from "
            f"{', '.join(sorted(satisfying_approvers))}."
        )

    return False, (
        f"Sensitive Path Gate blocked merge: sensitive categories ({', '.join(uncovered_categories)}) "
        "modified (automerge_eligible=false). An approving code owner review on the current commit is required "
        "for every matched category before merging; re-run this check after approval."
    )


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Detect module-scoped CI changes for reusable-verify.yml.")
    parser.add_argument(
        "--event",
        default=os.environ.get("GITHUB_EVENT_NAME", ""),
        help="GitHub Actions event name (default: $GITHUB_EVENT_NAME).",
    )
    parser.add_argument(
        "--job",
        choices=("core-and-mockgrid", "app-test-and-lint", "app-build", "app-instrumentation", "opensim-live"),
        default="",
        help="Optional job name for tailored skip/run log output.",
    )
    parser.add_argument(
        "--repo-root",
        default=".",
        help="Path to the git repository root (default: current directory).",
    )
    parser.add_argument(
        "--policy",
        default="",
        help="Optional explicit path to sensitive-paths.json.",
    )
    parser.add_argument(
        "--merge-group-base-sha",
        "--base-sha",
        dest="merge_group_base_sha",
        default=os.environ.get("MERGE_GROUP_BASE_SHA", ""),
        help="Base commit SHA for merge_group events (default: $MERGE_GROUP_BASE_SHA).",
    )
    parser.add_argument(
        "--github-output",
        default=os.environ.get("GITHUB_OUTPUT", ""),
        help="Path to GITHUB_OUTPUT file (default: $GITHUB_OUTPUT).",
    )
    parser.add_argument(
        "--check-gate",
        action="store_true",
        help="Evaluate the Sensitive Path Gate status check instead of detecting changed files.",
    )
    parser.add_argument(
        "--sensitive",
        default=os.environ.get("SENSITIVE", "true"),
        help="Sensitive flag ('true' or 'false') for --check-gate.",
    )
    parser.add_argument(
        "--sensitive-categories",
        default=os.environ.get("SENSITIVE_CATEGORIES", ""),
        help="Comma-separated sensitive categories for --check-gate.",
    )
    parser.add_argument(
        "--repo",
        default=os.environ.get("GITHUB_REPOSITORY", ""),
        help="Repository in owner/repo format for --check-gate.",
    )
    parser.add_argument(
        "--pr-number",
        default=os.environ.get("PR_NUMBER", ""),
        help="Pull request number for --check-gate.",
    )
    parser.add_argument(
        "--head-sha",
        default=os.environ.get("PR_HEAD_SHA", ""),
        help="Pull request head commit SHA for --check-gate.",
    )
    parser.add_argument(
        "--use-pr-files-api",
        action="store_true",
        help="Try listing PR changed files via the GitHub Pull Requests API before falling back to git diff.",
    )
    parser.add_argument(
        "--api-url",
        default=os.environ.get("GITHUB_API_URL", "https://api.github.com"),
        help="GitHub REST API base URL (default: $GITHUB_API_URL or https://api.github.com).",
    )
    args = parser.parse_args(argv)

    if args.check_gate:
        is_sensitive = args.sensitive.strip().lower() != "false"
        passed, message = evaluate_sensitive_gate(
            event_name=args.event,
            sensitive=is_sensitive,
            sensitive_categories=args.sensitive_categories,
            repo=args.repo,
            pr_number=args.pr_number,
            head_sha=args.head_sha,
            token=os.environ.get("GITHUB_TOKEN") or None,
            repo_root=args.repo_root,
            policy_path=args.policy or None,
        )
        print(message, file=sys.stdout if passed else sys.stderr)
        return 0 if passed else 1

    policy_arg = args.policy or None
    token = os.environ.get("GITHUB_TOKEN") or None
    if args.event == "pull_request":
        pr_files, pr_source = resolve_pr_changed_files(
            repo_root=args.repo_root,
            use_github_api=args.use_pr_files_api,
            repo=args.repo,
            pr_number=args.pr_number,
            token=token,
            api_url=args.api_url,
        )
        flags, reason = _classify_pr_flags(pr_files, pr_source)
        sensitive_info, sensitive_reason = detect_sensitive_classification(
            args.event,
            repo_root=args.repo_root,
            policy_path=policy_arg,
            changed_files=pr_files,
        )
    else:
        flags, reason = detect_flags(
            args.event,
            repo_root=args.repo_root,
            merge_group_base_sha=args.merge_group_base_sha,
            use_github_api=args.use_pr_files_api,
            repo=args.repo,
            pr_number=args.pr_number,
            token=token,
            api_url=args.api_url,
        )
        sensitive_info, sensitive_reason = detect_sensitive_classification(
            args.event,
            repo_root=args.repo_root,
            policy_path=policy_arg,
        )
    sensitive_outputs = _format_sensitive_outputs(sensitive_info)
    print(format_job_summary(args.job, flags, reason))
    print(sensitive_reason)
    for key, value in flags.items():
        print(f"  {key}={'true' if value else 'false'}")
    for key, value in sensitive_outputs.items():
        print(f"  {key}={value}")
    write_github_outputs(flags, args.github_output or None, extra_outputs=sensitive_outputs)
    return 0


if __name__ == "__main__":
    sys.exit(main())
