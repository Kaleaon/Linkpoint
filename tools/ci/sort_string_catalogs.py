#!/usr/bin/env python3
"""Deterministically sort Android string XML catalogs alphabetically by resource name.

Supports --check (CI / pre-commit verification) and --fix (in-place auto-formatting)
across all app/src/main/res/values*/strings*.xml and
wear/src/main/res/values*/strings*.xml catalogs.

Preserves exact XML declarations, <resources ...> attributes, XML escaping,
translatable="false", formatted="false", indentation, and UTF-8 encoding.
"""

from __future__ import annotations

import argparse
from collections.abc import Sequence
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[2]
DEFAULT_RES_DIRS: tuple[Path, ...] = (
    REPO_ROOT / "app/src/main/res",
    REPO_ROOT / "wear/src/main/res",
)


def resolve_default_res_dirs() -> list[Path]:
    """Return existing default Android res directories (falling back to all defaults if none exist)."""
    existing = [res_dir for res_dir in DEFAULT_RES_DIRS if res_dir.is_dir()]
    return existing if existing else list(DEFAULT_RES_DIRS)

# Match opening <resources ...> and closing </resources>
RESOURCES_OPEN_RE = re.compile(r"<resources(?:\s[^>]*)?>", re.DOTALL)
RESOURCES_CLOSE_RE = re.compile(r"</resources\s*>")

# Match top-level <string ...>...</string>, self-closing <string .../>,
# <plurals ...>...</plurals>, or XML comments inside <resources>.
TOKEN_RE = re.compile(
    r"(?P<comment><!--.*?-->)"
    r"|(?P<string_pair>[ \t]*<string\b[^>]*>.*?</string>)"
    r"|(?P<string_self>[ \t]*<string\b[^>]*/>)"
    r"|(?P<plurals>[ \t]*<plurals\b[^>]*>.*?</plurals>)",
    re.DOTALL,
)

NAME_ATTR_RE = re.compile(r'\bname\s*=\s*"([^"]+)"')


def discover_string_catalogs(res_dir: Path) -> list[Path]:
    """Return all values*/strings*.xml files under res_dir in deterministic order."""
    if not res_dir.is_dir():
        return []
    catalogs: list[Path] = []
    for child in sorted(res_dir.iterdir(), key=lambda p: p.name):
        if not child.is_dir():
            continue
        if child.name == "values" or child.name.startswith("values-"):
            for xml_file in sorted(child.glob("strings*.xml"), key=lambda p: p.name):
                if xml_file.is_file():
                    catalogs.append(xml_file)
    return catalogs


def extract_entries(raw_text: str, file_path: Path) -> tuple[str, list[tuple[str, str, str]], str]:
    """Extract (prefix_with_open_tag, [(name, tag, raw_block), ...], suffix_with_close_tag).

    Validates well-formed XML via ElementTree and ensures every child element of
    <resources> is captured losslessly.
    """
    try:
        root = ET.fromstring(raw_text)
    except ET.ParseError as exc:
        raise ValueError(f"{file_path}: invalid XML: {exc}") from exc

    if root.tag != "resources":
        raise ValueError(f"{file_path}: expected <resources> root element, got <{root.tag}>")

    open_match = RESOURCES_OPEN_RE.search(raw_text)
    close_match = RESOURCES_CLOSE_RE.search(raw_text)
    if open_match is None or close_match is None or close_match.start() < open_match.end():
        raise ValueError(f"{file_path}: could not locate <resources>...</resources> boundaries")

    prefix = raw_text[: open_match.end()]
    body = raw_text[open_match.end() : close_match.start()]
    suffix = raw_text[close_match.start() :]

    entries: list[tuple[str, str, str]] = []
    pos = 0
    for match in TOKEN_RE.finditer(body):
        gap = body[pos : match.start()]
        if gap.strip():
            raise ValueError(
                f"{file_path}: unexpected content inside <resources>: {gap.strip()[:80]!r}"
            )
        pos = match.end()

        if match.group("comment") is not None:
            # Standalone section-header comments are omitted on canonical sort so
            # comments do not detach and attach to unrelated keys.
            continue

        raw_block = match.group(0)
        tag = "plurals" if match.group("plurals") is not None else "string"
        name_match = NAME_ATTR_RE.search(raw_block)
        if name_match is None:
            raise ValueError(f"{file_path}: <{tag}> entry missing name attribute: {raw_block[:80]!r}")
        name = name_match.group(1)
        entries.append((name, tag, raw_block))

    trailing_gap = body[pos:]
    if trailing_gap.strip():
        raise ValueError(
            f"{file_path}: unexpected trailing content inside <resources>: {trailing_gap.strip()[:80]!r}"
        )

    expected_count = len(list(root))
    if len(entries) != expected_count:
        raise ValueError(
            f"{file_path}: parsed {len(entries)} entries, expected {expected_count} XML child elements"
        )

    return prefix, entries, suffix


def format_catalog(raw_text: str, file_path: Path) -> tuple[str, bool, list[str]]:
    """Return (formatted_text, is_already_sorted, out_of_order_descriptions)."""
    prefix, entries, suffix = extract_entries(raw_text, file_path)

    out_of_order: list[str] = []
    for idx in range(1, len(entries)):
        prev_name, prev_tag, _ = entries[idx - 1]
        curr_name, curr_tag, _ = entries[idx]
        if (curr_name, curr_tag) < (prev_name, prev_tag):
            out_of_order.append(f"{curr_tag}:{curr_name} after {prev_tag}:{prev_name}")

    sorted_entries = sorted(entries, key=lambda item: (item[0], item[1]))

    normalized_suffix = suffix.rstrip("\r\n") + "\n"
    if sorted_entries:
        formatted_body = "\n" + "\n".join(block.rstrip(" \t\r\n") for _, _, block in sorted_entries) + "\n"
    else:
        formatted_body = "\n"

    formatted_text = prefix + formatted_body + normalized_suffix
    is_sorted = len(out_of_order) == 0
    return formatted_text, is_sorted, out_of_order


def check_or_fix_catalogs(res_dirs: Path | Sequence[Path], *, fix: bool) -> int:
    target_dirs = [res_dirs] if isinstance(res_dirs, Path) else list(res_dirs)
    if not target_dirs:
        print("sort_string_catalogs error: no resource directories specified", file=sys.stderr)
        return 1

    catalogs: list[Path] = []
    seen: set[Path] = set()
    for res_dir in target_dirs:
        dir_catalogs = discover_string_catalogs(res_dir)
        if not dir_catalogs:
            print(
                f"sort_string_catalogs error: no values*/strings*.xml files found under {res_dir}",
                file=sys.stderr,
            )
            return 1
        for catalog in dir_catalogs:
            resolved = catalog.resolve()
            if resolved not in seen:
                seen.add(resolved)
                catalogs.append(catalog)

    unsorted_files: list[tuple[Path, list[str]]] = []
    fixed_count = 0

    for catalog in catalogs:
        raw_text = catalog.read_text(encoding="utf-8")
        formatted_text, is_sorted, out_of_order = format_catalog(raw_text, catalog)

        if fix:
            if raw_text != formatted_text:
                catalog.write_text(formatted_text, encoding="utf-8", newline="\n")
                fixed_count += 1
        elif not is_sorted:
            unsorted_files.append((catalog, out_of_order))

    if fix:
        print(f"[sort_string_catalogs] Sorted {fixed_count} of {len(catalogs)} string catalog(s).")
        return 0

    if unsorted_files:
        print(
            f"sort_string_catalogs error: {len(unsorted_files)} of {len(catalogs)} string catalog(s) are not alphabetically sorted by name:",
            file=sys.stderr,
        )
        for path, details in unsorted_files[:20]:
            try:
                rel = path.relative_to(REPO_ROOT)
            except ValueError:
                rel = path
            sample = ", ".join(details[:3])
            suffix = f" (+{len(details) - 3} more)" if len(details) > 3 else ""
            print(f"  - {rel}: {sample}{suffix}", file=sys.stderr)
        if len(unsorted_files) > 20:
            print(f"  ... and {len(unsorted_files) - 20} more file(s).", file=sys.stderr)
        print(
            "Fix with: python3 tools/ci/sort_string_catalogs.py --fix",
            file=sys.stderr,
        )
        return 1

    print(f"[sort_string_catalogs] OK: all {len(catalogs)} string catalog(s) are alphabetically sorted.")
    return 0


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description="Check or canonically sort Android string XML catalogs alphabetically by name."
    )
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument(
        "--check",
        action="store_true",
        help="Verify all string catalogs are alphabetically sorted (exit 1 if not).",
    )
    mode.add_argument(
        "--fix",
        action="store_true",
        help="Sort all string catalogs in place.",
    )
    parser.add_argument(
        "--res-dir",
        action="append",
        type=Path,
        default=None,
        help=(
            "Path to Android res directory (may be specified multiple times; "
            "defaults to existing directories in app/src/main/res and wear/src/main/res)."
        ),
    )
    args = parser.parse_args(argv)
    res_dirs = args.res_dir if args.res_dir is not None else resolve_default_res_dirs()
    return check_or_fix_catalogs(res_dirs, fix=args.fix)


if __name__ == "__main__":
    raise SystemExit(main())
