#!/usr/bin/env python3
"""CI ratchet guardrail preventing oversized @Composable functions.

Scans app/src/main/kotlin/**/*.kt and wear/src/main/kotlin/**/*.kt for
@Composable functions exceeding the configured line threshold (default: 600 lines),
enforces per-function ceilings from tools/ci/composable_size_allowlist.txt for
legacy functions, rejects unlisted oversized @Composable functions, and rejects
stale allowlist entries so the allowlist ratchets downward over time.
"""

from __future__ import annotations

import argparse
import re
import sys
from pathlib import Path

DEFAULT_MAX_LINES = 600
ALLOWLIST_REL_PATH = Path("tools/ci/composable_size_allowlist.txt")
SOURCE_ROOT_REL_PATH = Path("app/src/main/kotlin")
SOURCE_ROOT_REL_PATHS: tuple[Path, ...] = (
    Path("app/src/main/kotlin"),
    Path("wear/src/main/kotlin"),
)

ALLOWLIST_HEADER = """# Allowlist of legacy @Composable functions exceeding the 600-line ceiling.
# Do NOT add new entries or increase ceilings here; decompose oversized
# @Composable functions into focused sub-composables and remove entries once
# they drop to <= 600 lines.
#
# Format: <repo-relative-path>:<function-name> <max_lines>
"""

_KOTLIN_TOKEN_RE = re.compile(
    r'"""[\s\S]*?"""'
    r'|"(?:\\.|[^"\\])*"'
    r"|'(?:\\.|[^'\\])*'"
    r"|//[^\n]*"
    r"|/\*[\s\S]*?\*/"
)

_COMPOSABLE_ANNOTATION_RE = re.compile(r"@Composable\b")
_FUN_DECL_RE = re.compile(
    r"^\s*(?:(?:private|internal|public|protected|override|inline|noinline|crossinline|suspend|actual|expect)\s+)*"
    r"fun\s+(?:<[^>]+>\s+)?(?:[A-Za-z0-9_?.<>]+\.)?([A-Za-z0-9_]+)\s*\("
)


def mask_kotlin_strings_and_comments(source: str) -> str:
    """Replace comments and string/char literals with spaces while preserving line numbers."""

    def _replace(match: re.Match[str]) -> str:
        token = match.group(0)
        return "".join("\n" if ch == "\n" else " " for ch in token)

    return _KOTLIN_TOKEN_RE.sub(_replace, source)


def scan_composable_functions_in_source(source: str) -> list[tuple[str, int, int, int]]:
    """Return [(name, start_line, end_line, line_count)] for @Composable functions with block bodies."""
    masked = mask_kotlin_strings_and_comments(source)
    lines = masked.splitlines()
    results: list[tuple[str, int, int, int]] = []
    n = len(lines)
    i = 0

    while i < n:
        if _COMPOSABLE_ANNOTATION_RE.search(lines[i]):
            # Look ahead past stacked annotations/modifiers to find a top-level or member `fun`
            j = i
            fun_name: str | None = None
            fun_line = -1
            while j < min(i + 15, n):
                m = _FUN_DECL_RE.match(lines[j])
                if m:
                    fun_name = m.group(1)
                    fun_line = j
                    break
                # Stop if we hit a closing brace or another declaration type (not an annotation/blank)
                stripped = lines[j].strip()
                if j > i and stripped and not stripped.startswith("@") and not stripped.startswith("("):
                    # Could be multi-line annotation arguments or modifier line; keep scanning unless ';' or '{'
                    if "{" in stripped or ";" in stripped or stripped.startswith("val ") or stripped.startswith("var "):
                        break
                j += 1

            if fun_name is not None:
                # Find the opening '{' of the function body (tracking paren depth for signature params)
                k = fun_line
                paren_depth = 0
                saw_open_paren = False
                brace_depth = 0
                body_started = False
                is_expression_body = False

                while k < n:
                    line = lines[k]
                    for ch in line:
                        if not body_started:
                            if ch == "(":
                                paren_depth += 1
                                saw_open_paren = True
                            elif ch == ")":
                                paren_depth = max(0, paren_depth - 1)
                            elif saw_open_paren and paren_depth == 0:
                                if ch == "{":
                                    brace_depth = 1
                                    body_started = True
                                elif ch == "=":
                                    is_expression_body = True
                                    break
                        else:
                            if ch == "{":
                                brace_depth += 1
                            elif ch == "}":
                                brace_depth -= 1
                                if brace_depth == 0:
                                    break
                    if is_expression_body:
                        break
                    if body_started and brace_depth == 0:
                        line_count = k - fun_line + 1
                        results.append((fun_name, fun_line + 1, k + 1, line_count))
                        break
                    k += 1
                i = fun_line + 1
                continue
        i += 1

    return results


def scan_source_tree(repo_root: Path, max_lines: int = DEFAULT_MAX_LINES) -> dict[str, int]:
    """Scan configured Kotlin source roots and return {rel_path:func_name: max_line_count} for functions > max_lines."""
    oversized: dict[str, int] = {}
    for rel_root in SOURCE_ROOT_REL_PATHS:
        source_root = repo_root / rel_root
        if not source_root.is_dir():
            continue

        for kt_file in sorted(source_root.rglob("*.kt")):
            rel_path = kt_file.relative_to(repo_root).as_posix()
            source = kt_file.read_text(encoding="utf-8")
            for name, _start, _end, line_count in scan_composable_functions_in_source(source):
                if line_count > max_lines:
                    key = f"{rel_path}:{name}"
                    # If overloaded composables share a name in one file, track the largest
                    if key not in oversized or line_count > oversized[key]:
                        oversized[key] = line_count
    return oversized


def parse_allowlist(allowlist_path: Path) -> tuple[dict[str, int], list[str]]:
    """Parse allowlist entries and return (entries_map, format_errors)."""
    errors: list[str] = []
    entries: dict[str, int] = {}
    ordered_keys: list[str] = []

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
                f"{ALLOWLIST_REL_PATH.as_posix()}:{line_no}: expected '<path>:<function> <ceiling>', got {raw_line!r}"
            )
            continue
        key, raw_ceiling = parts
        if ":" not in key:
            errors.append(
                f"{ALLOWLIST_REL_PATH.as_posix()}:{line_no}: key '{key}' must have '<path>:<function>' format"
            )
            continue
        if not raw_ceiling.isdigit() or int(raw_ceiling) <= 0:
            errors.append(
                f"{ALLOWLIST_REL_PATH.as_posix()}:{line_no}: ceiling for '{key}' must be a positive integer, got {raw_ceiling!r}"
            )
            continue
        if key in entries:
            errors.append(
                f"{ALLOWLIST_REL_PATH.as_posix()}:{line_no}: duplicate allowlist entry '{key}'"
            )
            continue
        entries[key] = int(raw_ceiling)
        ordered_keys.append(key)

    if ordered_keys != sorted(ordered_keys):
        errors.append(
            f"{ALLOWLIST_REL_PATH.as_posix()}: entries must be sorted alphabetically."
        )

    return entries, errors


def check_composable_sizes(
    repo_root: Path,
    max_lines: int = DEFAULT_MAX_LINES,
) -> tuple[list[str], dict[str, int], dict[str, int]]:
    """Validate oversized @Composable functions against the ratchet allowlist."""
    allowlist_path = repo_root / ALLOWLIST_REL_PATH
    allowlist, errors = parse_allowlist(allowlist_path)
    oversized = scan_source_tree(repo_root, max_lines=max_lines)

    for key, line_count in sorted(oversized.items()):
        if key not in allowlist:
            errors.append(
                f"unlisted oversized @Composable '{key}' is {line_count} lines (max {max_lines}). "
                f"Decompose it into focused sub-composables <= {max_lines} lines."
            )
        elif line_count > allowlist[key]:
            errors.append(
                f"oversized @Composable '{key}' grew to {line_count} lines "
                f"(allowlist ceiling is {allowlist[key]}). Decompose instead of growing it."
            )

    for key in sorted(allowlist):
        if key not in oversized:
            errors.append(
                f"stale allowlist entry '{key}' is now <= {max_lines} lines (or removed). "
                f"Remove it from {ALLOWLIST_REL_PATH.as_posix()} to lock in progress."
            )

    return errors, oversized, allowlist


def format_allowlist(oversized: dict[str, int]) -> str:
    """Format an allowlist file from scanned oversized @Composable functions."""
    body = "".join(f"{key} {count}\n" for key, count in sorted(oversized.items()))
    return ALLOWLIST_HEADER + body


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description="Enforce the @Composable function line-count ratchet allowlist."
    )
    parser.add_argument(
        "--repo-root",
        type=Path,
        default=Path(__file__).resolve().parents[2],
        help="Repository root directory (defaults to two levels above this script).",
    )
    parser.add_argument(
        "--max-lines",
        type=int,
        default=DEFAULT_MAX_LINES,
        help=f"Maximum allowed lines for non-allowlisted @Composable functions (default: {DEFAULT_MAX_LINES}).",
    )
    parser.add_argument(
        "--write-allowlist",
        action="store_true",
        help="Rewrite tools/ci/composable_size_allowlist.txt from the current source tree.",
    )
    args = parser.parse_args(argv)
    repo_root = args.repo_root.resolve()

    if args.write_allowlist:
        oversized = scan_source_tree(repo_root, max_lines=args.max_lines)
        allowlist_path = repo_root / ALLOWLIST_REL_PATH
        allowlist_path.write_text(format_allowlist(oversized), encoding="utf-8")
        print(
            f"[check_composable_size] Wrote {len(oversized)} legacy @Composable entries "
            f"(>{args.max_lines} lines) to {ALLOWLIST_REL_PATH.as_posix()}."
        )
        return 0

    errors, oversized, allowlist = check_composable_sizes(
        repo_root, max_lines=args.max_lines
    )
    if errors:
        for err in errors:
            sys.stderr.write(f"check_composable_size error: {err}\n")
        return 1

    print(
        f"[check_composable_size] OK: {len(oversized)} allowlisted legacy @Composable function(s) "
        f"within ceilings (threshold={args.max_lines} lines, 0 unlisted, 0 stale)."
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
