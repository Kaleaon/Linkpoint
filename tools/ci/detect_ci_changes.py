#!/usr/bin/env python3
"""Module-scoped changed-file detector for .github/workflows/reusable-verify.yml.

On ``pull_request`` events, inspects ``git diff --name-only --no-renames HEAD^1 HEAD``
(when ``HEAD^2`` is present) and emits boolean outputs to ``$GITHUB_OUTPUT`` so each
job in ``reusable-verify.yml`` can skip unrelated SDK/Gradle work while preserving all
required status check job names.

On non-PR events (``merge_group``, ``push``, ``workflow_dispatch``) or whenever the PR
merge commit diff cannot be determined, fails open with all flags set to ``true``.
"""

from __future__ import annotations

import argparse
import os
import re
import subprocess
import sys
from collections.abc import Iterable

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

CORE_RE = re.compile(r"^core/")

MOCKGRID_RE = re.compile(
    r"^("
    r"mockgrid/"
    r"|core/src/main/"
    r"|core/src/testFixtures/"
    r"|core/build\.gradle"
    r")"
)

APP_TEST_AND_LINT_RE = re.compile(
    r"^("
    r"app/"
    r"|core/src/main/"
    r"|core/src/testFixtures/"
    r"|core/build\.gradle"
    r"|materials/"
    r"|\.github/actions/setup-(android-sdk|filament-matc)/"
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
    r"|app/build\.gradle"
    r"|app/proguard"
    r"|core/src/main/"
    r"|core/build\.gradle"
    r"|materials/"
    r"|\.github/actions/setup-android-sdk/"
    r")"
)

APP_INSTRUMENTATION_RE = re.compile(
    r"^("
    r"app/src/main/"
    r"|app/src/androidTest/"
    r"|app/build\.gradle"
    r"|core/src/main/"
    r"|core/build\.gradle"
    r"|materials/"
    r"|\.github/actions/setup-android-(sdk|gmd)/"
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
}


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


def detect_flags(event_name: str, repo_root: str = ".") -> tuple[dict[str, bool], str]:
    """Compute CI flags and a human-readable reason for the current event."""
    if event_name != "pull_request":
        return dict(ALL_TRUE_FLAGS), f"Non-PR event ({event_name or 'unknown'}); running full verification."

    changed_files = get_pr_changed_files(repo_root)
    if changed_files is None:
        return dict(ALL_TRUE_FLAGS), "Could not determine PR merge-commit diff; running full verification."

    flags = classify_changed_files(changed_files)
    if not flags["code"]:
        return flags, "Docs-only pull request detected."

    return flags, f"Detected {len(changed_files)} changed file(s) in pull request."


def format_job_summary(job: str, flags: dict[str, bool], reason: str) -> str:
    """Build a concise, informative log message for the active job."""
    lines = [reason]
    if job == "core-and-mockgrid":
        if not flags["code"]:
            lines.append("Skipping CI helper unit tests, JDK/Gradle setup, Spotless, :core:test, and :mockgrid:test.")
        elif not flags["jvm_gradle"]:
            lines.append(
                "No Kotlin/Gradle, core, or mockgrid changes detected; "
                "skipping JDK/Gradle setup and JVM Gradle tasks (still running guardrails and tools/ci unit tests)."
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
                "No app runtime, instrumentation test, core main, material, or build changes detected; "
                "skipping Android Managed Device instrumentation tests."
            )
        else:
            lines.append("Running Android SDK/GMD setup and Gradle Managed Device instrumentation tests.")
    return "\n".join(lines)


def write_github_outputs(flags: dict[str, bool], output_path: str | None) -> None:
    """Append key=true|false lines to GITHUB_OUTPUT when configured."""
    if not output_path:
        return
    with open(output_path, "a", encoding="utf-8") as fh:
        for key, value in flags.items():
            fh.write(f"{key}={'true' if value else 'false'}\n")


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Detect module-scoped CI changes for reusable-verify.yml.")
    parser.add_argument(
        "--event",
        default=os.environ.get("GITHUB_EVENT_NAME", ""),
        help="GitHub Actions event name (default: $GITHUB_EVENT_NAME).",
    )
    parser.add_argument(
        "--job",
        choices=("core-and-mockgrid", "app-test-and-lint", "app-build", "app-instrumentation"),
        default="",
        help="Optional job name for tailored skip/run log output.",
    )
    parser.add_argument(
        "--repo-root",
        default=".",
        help="Path to the git repository root (default: current directory).",
    )
    parser.add_argument(
        "--github-output",
        default=os.environ.get("GITHUB_OUTPUT", ""),
        help="Path to GITHUB_OUTPUT file (default: $GITHUB_OUTPUT).",
    )
    args = parser.parse_args(argv)

    flags, reason = detect_flags(args.event, repo_root=args.repo_root)
    print(format_job_summary(args.job, flags, reason))
    for key, value in flags.items():
        print(f"  {key}={'true' if value else 'false'}")
    write_github_outputs(flags, args.github_output or None)
    return 0


if __name__ == "__main__":
    sys.exit(main())
