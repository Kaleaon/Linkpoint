#!/usr/bin/env python3
"""CI ratchet guardrail preventing new .kt source-scraping tests.

Scans every module test source set (app, core, wear, mockgrid; test,
androidTest, benchmarkTest, liveTest, settingsTest) for files that read
production .kt source paths via readText(), readLines(), useLines, forEachLine, or Java NIO
Files.readAllLines()/Files.readString()/Files.lines()/Files.readAllBytes(),
enforces per-file scraping-check ceilings from
tools/ci/source_scraping_test_allowlist.txt, rejects unlisted .kt scrapers,
and rejects stale allowlist entries so the allowlist ratchets downward over
time.
"""

from __future__ import annotations

import argparse
import re
import sys
from pathlib import Path

ALLOWLIST_REL_PATH = Path("tools/ci/source_scraping_test_allowlist.txt")
# Every Kotlin test source set in the repo. core/src/testFixtures is
# deliberately excluded: it holds shared harness/scanner fixtures
# (e.g. WallClockPollingScanner), not tests. Roots that do not exist
# in a given tree (sparse/import checkouts, guardrail test fixtures)
# are skipped; a missing root cannot hide an allowlisted scraper,
# because its allowlist entries then fail as stale.
TEST_ROOT_REL_PATHS = (
    Path("app/src/test/kotlin"),
    Path("app/src/androidTest/kotlin"),
    Path("app/src/benchmarkTest/kotlin"),
    Path("core/src/test/kotlin"),
    Path("core/src/settingsTest/kotlin"),
    Path("core/src/benchmarkTest/kotlin"),
    Path("core/src/liveTest/kotlin"),
    Path("mockgrid/src/test/kotlin"),
    Path("wear/src/test/kotlin"),
)
ROBOLECTRIC_EXAMPLE_PATH = (
    "app/src/test/kotlin/app/linkpoint/viewer/ui/CoreScreensComposeRobolectricTest.kt"
)

_READ_CALL_PATTERN = (
    r"\b(?:"
    r"(?:readText|readLines|Files\.(?:readAllLines|readString|lines|readAllBytes))\s*\("
    r"|(?:useLines|forEachLine)\s*[({]"
    r")"
)
READ_CALL_RE = re.compile(_READ_CALL_PATTERN)
KT_SOURCE_REF_RE = re.compile(
    r'(?:"[^"\n]*\.kt"|\'[^\'\n]*\.kt\'|\bextension\s*==\s*"kt"|\bendsWith\s*\(\s*"\.kt"\s*\)|src/main/kotlin)'
)
SCRAPING_CHECK_RE = re.compile(
    _READ_CALL_PATTERN
    + r"|\.(?:contains|substringAfter|substringBefore|substring|indexOf|lastIndexOf|findAll|containsMatchIn)\s*\("
)

ALLOWLIST_HEADER = """# Allowlist of legacy tests (any module/source set) that read production .kt
# source files
# via readText()/readLines(), useLines/forEachLine, or Java NIO Files.* reads.
# Do NOT add new files or increase ceilings here; write pure-Kotlin or
# Robolectric Compose behavioral tests instead
# (see app/src/test/kotlin/app/linkpoint/viewer/ui/CoreScreensComposeRobolectricTest.kt),
# or move repository-wide static source checks to tools/ci/, and remove entries
# once migrated.
#
# Format: <repo-relative-path> <max_scraping_checks>
"""


_KOTLIN_TOKEN_RE = re.compile(
    r'"""[\s\S]*?"""'
    r'|"(?:\\.|[^"\\])*"'
    r"|//[^\n]*"
    r"|/\*[\s\S]*?\*/"
)


def strip_kotlin_comments(source: str) -> str:
    """Strip // and /* ... */ comments while preserving string literals."""
    def _replace(match: re.Match[str]) -> str:
        token = match.group(0)
        if token.startswith('"'):
            return token
        return "\n" * token.count("\n")

    return _KOTLIN_TOKEN_RE.sub(_replace, source)


def analyze_test_file(path: Path) -> tuple[bool, int]:
    """Return (is_kt_source_scraper, scraping_check_count) for a Kotlin test file."""
    raw = path.read_text(encoding="utf-8")
    code = strip_kotlin_comments(raw)
    if not READ_CALL_RE.search(code):
        return False, 0
    if not KT_SOURCE_REF_RE.search(code):
        return False, 0
    count = len(SCRAPING_CHECK_RE.findall(code))
    return True, count


def scan_test_tree(repo_root: Path) -> dict[str, int]:
    """Scan all test source sets; return {rel_path: scraping_check_count}."""
    scrapers: dict[str, int] = {}
    present_roots = [
        repo_root / rel for rel in TEST_ROOT_REL_PATHS if (repo_root / rel).is_dir()
    ]
    if not present_roots:
        raise FileNotFoundError(
            f"Expected at least one test directory under '{repo_root}' "
            f"(looked for {[rel.as_posix() for rel in TEST_ROOT_REL_PATHS]})"
        )
    for test_root in present_roots:
        for kt_file in sorted(test_root.rglob("*.kt")):
            is_scraper, count = analyze_test_file(kt_file)
            if is_scraper:
                rel_path = kt_file.relative_to(repo_root).as_posix()
                scrapers[rel_path] = count
    return scrapers


def parse_allowlist(allowlist_path: Path) -> tuple[dict[str, int], list[str]]:
    """Parse allowlist entries and return (entries_map, format_errors)."""
    errors: list[str] = []
    entries: dict[str, int] = {}
    ordered_paths: list[str] = []

    if not allowlist_path.is_file():
        errors.append(f"allowlist file '{ALLOWLIST_REL_PATH.as_posix()}' is missing.")
        return entries, errors

    for line_no, raw_line in enumerate(
        allowlist_path.read_text(encoding="utf-8").splitlines(), start=1
    ):
        line = raw_line.strip()
        if not line or line.startswith("#"):
            continue
        parts = line.split()
        if len(parts) != 2:
            errors.append(
                f"{ALLOWLIST_REL_PATH.as_posix()}:{line_no}: expected '<path> <ceiling>', got {raw_line!r}"
            )
            continue
        rel_path, raw_ceiling = parts
        if not raw_ceiling.isdigit() or int(raw_ceiling) <= 0:
            errors.append(
                f"{ALLOWLIST_REL_PATH.as_posix()}:{line_no}: ceiling for '{rel_path}' must be a positive integer, got {raw_ceiling!r}"
            )
            continue
        if rel_path in entries:
            errors.append(
                f"{ALLOWLIST_REL_PATH.as_posix()}:{line_no}: duplicate allowlist entry '{rel_path}'"
            )
            continue
        entries[rel_path] = int(raw_ceiling)
        ordered_paths.append(rel_path)

    if ordered_paths != sorted(ordered_paths):
        errors.append(
            f"{ALLOWLIST_REL_PATH.as_posix()}: entries must be sorted alphabetically."
        )

    return entries, errors


def write_allowlist(repo_root: Path, scrapers: dict[str, int]) -> None:
    allowlist_path = repo_root / ALLOWLIST_REL_PATH
    lines = [ALLOWLIST_HEADER.rstrip("\n")]
    for rel_path in sorted(scrapers):
        lines.append(f"{rel_path} {scrapers[rel_path]}")
    allowlist_path.write_text("\n".join(lines) + "\n", encoding="utf-8")


def verify_repo(repo_root: Path) -> tuple[list[str], int]:
    """Verify repo against allowlist. Returns (errors, allowlisted_count)."""
    errors: list[str] = []
    try:
        actual_scrapers = scan_test_tree(repo_root)
    except FileNotFoundError as exc:
        return [str(exc)], 0

    allowlist_path = repo_root / ALLOWLIST_REL_PATH
    allowlist, format_errors = parse_allowlist(allowlist_path)
    errors.extend(format_errors)
    if format_errors and not allowlist:
        return errors, 0

    # 1. Reject any unlisted file reading .kt source via Kotlin or Java NIO file reads.
    for rel_path in sorted(actual_scrapers):
        if rel_path not in allowlist:
            errors.append(
                f"unlisted .kt source-scraping test '{rel_path}' "
                f"({actual_scrapers[rel_path]} scraping checks). "
                f"New tests must not read production .kt files via readText()/readLines(), "
                f"useLines/forEachLine, or Java NIO Files.read*/Files.lines; "
                f"write pure-Kotlin or Robolectric Compose behavioral assertions instead "
                f"(see {ROBOLECTRIC_EXAMPLE_PATH}) or add a static guardrail under tools/ci/."
            )

    # 2. Enforce per-file ceilings and reject stale entries.
    for rel_path, ceiling in sorted(allowlist.items()):
        actual_count = actual_scrapers.get(rel_path)
        if actual_count is None:
            errors.append(
                f"stale allowlist entry '{rel_path}' in {ALLOWLIST_REL_PATH.as_posix()} "
                f"(file no longer reads .kt source or was removed). "
                f"Remove this entry to ratchet the allowlist downward."
            )
        elif actual_count > ceiling:
            errors.append(
                f"allowlisted test '{rel_path}' increased scraping checks from ceiling {ceiling} to {actual_count}. "
                f"Do not add new substring checks or character-offset slices; "
                f"write behavioral assertions instead (see {ROBOLECTRIC_EXAMPLE_PATH})."
            )

    return errors, len(allowlist)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description="Enforce the source-scraping unit test ratchet allowlist."
    )
    parser.add_argument(
        "--repo-root",
        type=Path,
        default=Path(__file__).resolve().parents[2],
        help="Repository root directory.",
    )
    parser.add_argument(
        "--write-allowlist",
        action="store_true",
        help="Regenerate tools/ci/source_scraping_test_allowlist.txt from current test files.",
    )
    args = parser.parse_args(argv)
    repo_root = args.repo_root.resolve()

    if args.write_allowlist:
        scrapers = scan_test_tree(repo_root)
        write_allowlist(repo_root, scrapers)
        print(
            f"[check_source_scraping_tests] Wrote {len(scrapers)} entries to {ALLOWLIST_REL_PATH.as_posix()}."
        )
        return 0

    errors, allowlisted_count = verify_repo(repo_root)
    if errors:
        for err in errors:
            sys.stderr.write(f"check_source_scraping_tests error: {err}\n")
        return 1

    print(
        f"[check_source_scraping_tests] OK: {allowlisted_count} allowlisted .kt source-scraping test files within ceilings (0 unlisted, 0 stale)."
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
