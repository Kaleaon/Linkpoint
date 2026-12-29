#!/usr/bin/env python3
"""CI and pre-commit guardrail enforcing the minimal import-build file budget.

Enumerates tracked and staged files belonging to the minimal import-build tree:
  - app/src/main/ (excluding app/src/main/design-tokens/)
  - app/src/debug/
  - core/src/main/
  - gradle/
  - materials/ (excluding materials/README.md)
  - required root, module, and material compilation build files

Reports total file count, remaining headroom under the 999-file hard ceiling,
and a sorted per-directory breakdown. Emits a warning (with a GitHub Actions
::warning annotation) at 900-999 files while exiting 0, and exits non-zero with
remediation guidance when the count exceeds 999 files.
"""

from __future__ import annotations

import argparse
from collections import Counter
from dataclasses import dataclass
from pathlib import Path
import sys

_CI_DIR = str(Path(__file__).resolve().parent)
if _CI_DIR not in sys.path:
    sys.path.insert(0, _CI_DIR)

from import_build_manifest import (  # noqa: E402
    IMPORT_BUILD_EXACT_FILES,
    IMPORT_BUILD_EXCLUDED_EXACT_FILES,
    IMPORT_BUILD_EXCLUDED_PREFIXES,
    IMPORT_BUILD_PREFIXES,
    enumerate_import_build_files,
    is_import_build_path,
    normalize_rel_path,
)

DEFAULT_WARN_FILES = 900
DEFAULT_MAX_FILES = 999

BUCKET_APP_KOTLIN = "app/src/main/kotlin"
BUCKET_CORE_KOTLIN = "core/src/main/kotlin"
BUCKET_APP_RES = "app/src/main/res"
BUCKET_OPENJPEG = "app/src/main/cpp/third_party/openjpeg"
BUCKET_CORE_RESOURCES = "core/src/main/resources"
BUCKET_APP_ASSETS = "app/src/main/assets"
BUCKET_APP_CPP_FIRST_PARTY = "app/src/main/cpp (first-party)"
BUCKET_GRADLE = "gradle/"
BUCKET_MATERIALS = "materials/"
BUCKET_ROOT_AND_DEBUG = "root/debug build files"
BUCKET_APP_MAIN_OTHER = "app/src/main (other)"
BUCKET_CORE_MAIN_OTHER = "core/src/main (other)"


@dataclass(frozen=True)
class BudgetReport:
    total_files: int
    warn_files: int
    max_files: int
    breakdown: tuple[tuple[str, int], ...]

    @property
    def headroom(self) -> int:
        return max(0, self.max_files - self.total_files)

    @property
    def excess(self) -> int:
        return max(0, self.total_files - self.max_files)

    @property
    def status(self) -> str:
        if self.total_files > self.max_files:
            return "fail"
        if self.total_files >= self.warn_files:
            return "warn"
        return "ok"


def classify_bucket(rel_path: str) -> str:
    """Map an import-build relative path to its reporting directory bucket."""
    normalized = normalize_rel_path(rel_path)
    if normalized.startswith("app/src/main/kotlin/"):
        return BUCKET_APP_KOTLIN
    if normalized.startswith("core/src/main/kotlin/"):
        return BUCKET_CORE_KOTLIN
    if normalized.startswith("app/src/main/res/"):
        return BUCKET_APP_RES
    if normalized.startswith("app/src/main/cpp/third_party/openjpeg/"):
        return BUCKET_OPENJPEG
    if normalized.startswith("app/src/main/cpp/"):
        return BUCKET_APP_CPP_FIRST_PARTY
    if normalized.startswith("core/src/main/resources/"):
        return BUCKET_CORE_RESOURCES
    if normalized.startswith("app/src/main/assets/"):
        return BUCKET_APP_ASSETS
    if normalized.startswith("gradle/"):
        return BUCKET_GRADLE
    if normalized.startswith("materials/"):
        return BUCKET_MATERIALS
    if normalized.startswith("app/src/debug/") or normalized in IMPORT_BUILD_EXACT_FILES:
        return BUCKET_ROOT_AND_DEBUG
    if normalized.startswith("app/src/main/"):
        return BUCKET_APP_MAIN_OTHER
    if normalized.startswith("core/src/main/"):
        return BUCKET_CORE_MAIN_OTHER
    return BUCKET_ROOT_AND_DEBUG


def compute_budget_report(
    import_build_files: list[str],
    *,
    warn_files: int = DEFAULT_WARN_FILES,
    max_files: int = DEFAULT_MAX_FILES,
) -> BudgetReport:
    """Compute total count, headroom, and sorted per-directory breakdown."""
    counts: Counter[str] = Counter()
    for rel_path in import_build_files:
        counts[classify_bucket(rel_path)] += 1

    sorted_breakdown = tuple(
        sorted(counts.items(), key=lambda item: (-item[1], item[0]))
    )
    return BudgetReport(
        total_files=len(import_build_files),
        warn_files=warn_files,
        max_files=max_files,
        breakdown=sorted_breakdown,
    )


def format_breakdown_lines(breakdown: tuple[tuple[str, int], ...]) -> list[str]:
    """Format per-directory breakdown lines sorted by descending count."""
    if not breakdown:
        return ["  breakdown: (0 files)"]
    lines = ["  breakdown:"]
    for bucket, count in breakdown:
        lines.append(f"    {bucket}: {count}")
    return lines


def emit_report(report: BudgetReport) -> int:
    """Print budget status/warning/error and return the process exit code."""
    breakdown_lines = format_breakdown_lines(report.breakdown)

    if report.status == "fail":
        plural = "file" if report.excess == 1 else "files"
        print(
            f"::error title=Import-build file budget exceeded::"
            f"import-build file count is {report.total_files} / {report.max_files} "
            f"(exceeded by {report.excess} {plural}). Consolidate or remove files "
            f"under app/src/main/, app/src/debug/, core/src/main/, gradle/, or materials/ to stay "
            f"within the {report.max_files}-file budget.",
            file=sys.stderr,
        )
        print(
            f"check_import_build_budget error: import-build file count is "
            f"{report.total_files} / {report.max_files} "
            f"(exceeded by {report.excess} {plural}; 0 files of headroom remaining).",
            file=sys.stderr,
        )
        for line in breakdown_lines:
            print(line, file=sys.stderr)
        print(
            f"  remediation: Consolidate or remove at least {report.excess} {plural} "
            f"from the largest buckets above so the minimal import-build tree stays at "
            f"or below {report.max_files} files.",
            file=sys.stderr,
        )
        return 1

    if report.status == "warn":
        print(
            f"::warning title=Import-build file budget warning::"
            f"import-build file count is {report.total_files} / {report.max_files} "
            f"({report.headroom} files of headroom remaining; warning threshold is "
            f"{report.warn_files})."
        )
        print(
            f"[check_import_build_budget] WARNING: import-build file count is "
            f"{report.total_files} / {report.max_files} "
            f"({report.headroom} files of headroom remaining; warn >= {report.warn_files})."
        )
        for line in breakdown_lines:
            print(line)
        return 0

    print(
        f"[check_import_build_budget] OK: import-build file count is "
        f"{report.total_files} / {report.max_files} "
        f"({report.headroom} files of headroom remaining; warn >= {report.warn_files})."
    )
    for line in breakdown_lines:
        print(line)
    return 0


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description=(
            "Check minimal import-build file count against the 999-file budget "
            "(warning at 900+)."
        )
    )
    parser.add_argument(
        "--repo-root",
        type=Path,
        default=Path(__file__).resolve().parents[2],
        help="Repository root directory.",
    )
    parser.add_argument(
        "--git-ref",
        default=None,
        help="Optional Git ref/commit to audit via git ls-tree instead of the working index.",
    )
    parser.add_argument(
        "--warn-files",
        type=int,
        default=DEFAULT_WARN_FILES,
        help=f"Warning threshold (default: {DEFAULT_WARN_FILES}).",
    )
    parser.add_argument(
        "--max-files",
        type=int,
        default=DEFAULT_MAX_FILES,
        help=f"Hard maximum file budget (default: {DEFAULT_MAX_FILES}).",
    )
    args = parser.parse_args(argv)

    if args.max_files < 1:
        print(
            "check_import_build_budget error: --max-files must be a positive integer.",
            file=sys.stderr,
        )
        return 2
    if args.warn_files < 0 or args.warn_files > args.max_files:
        print(
            f"check_import_build_budget error: --warn-files ({args.warn_files}) must be "
            f"between 0 and --max-files ({args.max_files}).",
            file=sys.stderr,
        )
        return 2

    try:
        files = enumerate_import_build_files(args.repo_root, git_ref=args.git_ref)
    except RuntimeError as exc:
        print(f"check_import_build_budget error: {exc}", file=sys.stderr)
        return 1

    report = compute_budget_report(
        files,
        warn_files=args.warn_files,
        max_files=args.max_files,
    )
    return emit_report(report)


if __name__ == "__main__":
    raise SystemExit(main())
