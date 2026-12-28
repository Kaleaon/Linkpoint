#!/usr/bin/env python3
"""Git three-way key-level XML merge driver for Android string catalogs.

Invoked by Git via .gitattributes (`merge=android-strings`) with:
    python3 tools/ci/merge_strings_xml.py %O %A %B %L

Reuses the lossless XML extraction and canonical `(name, tag)` alphabetical
sorting contract from `tools/ci/sort_string_catalogs.py` so disjoint-key
changes across parallel branches merge cleanly without line-level conflicts,
while genuine same-key conflicts emit standard conflict markers around only
the conflicting entry and return exit code 1.

Falls back safely to `git merge-file` when any input is malformed XML, uses
an unsupported root/child structure, contains duplicate keys within a single
version, or has conflicting `<resources>` wrapper edits.
"""

from __future__ import annotations

import argparse
import subprocess
import sys
from pathlib import Path

SCRIPT_DIR = Path(__file__).resolve().parent
if str(SCRIPT_DIR) not in sys.path:
    sys.path.insert(0, str(SCRIPT_DIR))

from sort_string_catalogs import extract_entries  # noqa: E402

DEFAULT_MARKER_SIZE = 7


def _normalize_newlines(text: str) -> str:
    return text.replace("\r\n", "\n").replace("\r", "\n")


def _parse_catalog(
    raw_text: str,
    file_path: Path,
    *,
    allow_empty: bool = False,
) -> tuple[str | None, dict[tuple[str, str], str], str | None]:
    """Parse an Android string catalog into `(prefix, {(name, tag): block}, suffix)`.

    Raises `ValueError` on malformed XML, unsupported structure, or duplicate
    `(name, tag)` keys within the same input file.
    """
    normalized = _normalize_newlines(raw_text)
    if allow_empty and normalized == "":
        return None, {}, None

    prefix, entries, suffix = extract_entries(normalized, file_path)
    entry_map: dict[tuple[str, str], str] = {}
    for name, tag, raw_block in entries:
        key = (name, tag)
        if key in entry_map:
            raise ValueError(f"{file_path}: duplicate key {tag}:{name!r}")
        entry_map[key] = raw_block.rstrip(" \t\r\n")

    normalized_suffix = suffix.rstrip("\r\n") + "\n"
    return prefix, entry_map, normalized_suffix


def _merge_scalar(base: str | None, ours: str, theirs: str) -> str | None:
    """Three-way merge a wrapper string (`prefix` or `suffix`).

    Returns `None` if both sides changed the wrapper differently.
    """
    if ours == theirs:
        return ours
    if base is None:
        return None
    if ours == base:
        return theirs
    if theirs == base:
        return ours
    return None


def _format_conflict(
    ours_block: str | None,
    theirs_block: str | None,
    marker_size: int,
) -> str:
    lines = [f"{'<' * marker_size} ours"]
    if ours_block is not None:
        lines.append(ours_block)
    lines.append("=" * marker_size)
    if theirs_block is not None:
        lines.append(theirs_block)
    lines.append(f"{'>' * marker_size} theirs")
    return "\n".join(lines)


def _fallback_git_merge_file(
    base_path: Path,
    ours_path: Path,
    theirs_path: Path,
    marker_size: int,
) -> int:
    cmd = [
        "git",
        "merge-file",
        f"--marker-size={marker_size}",
        "-L",
        "ours",
        "-L",
        "base",
        "-L",
        "theirs",
        str(ours_path),
        str(base_path),
        str(theirs_path),
    ]
    result = subprocess.run(cmd, check=False)
    return result.returncode


def merge_string_catalogs(
    base_path: Path,
    ours_path: Path,
    theirs_path: Path,
    *,
    marker_size: int = DEFAULT_MARKER_SIZE,
) -> int:
    """Perform a three-way key-level XML merge, writing the result to `ours_path`.

    Returns `0` on clean merge, `1` on key-level conflict, or the exit code of
    `git merge-file` on fallback.
    """
    if marker_size < 1:
        marker_size = DEFAULT_MARKER_SIZE

    try:
        base_raw = base_path.read_text(encoding="utf-8")
        ours_raw = ours_path.read_text(encoding="utf-8")
        theirs_raw = theirs_path.read_text(encoding="utf-8")
    except (OSError, UnicodeDecodeError):
        return _fallback_git_merge_file(base_path, ours_path, theirs_path, marker_size)

    try:
        base_prefix, base_map, base_suffix = _parse_catalog(
            base_raw, base_path, allow_empty=True
        )
        ours_prefix, ours_map, ours_suffix = _parse_catalog(ours_raw, ours_path)
        theirs_prefix, theirs_map, theirs_suffix = _parse_catalog(theirs_raw, theirs_path)
    except ValueError:
        return _fallback_git_merge_file(base_path, ours_path, theirs_path, marker_size)

    assert ours_prefix is not None and theirs_prefix is not None
    assert ours_suffix is not None and theirs_suffix is not None

    merged_prefix = _merge_scalar(base_prefix, ours_prefix, theirs_prefix)
    merged_suffix = _merge_scalar(base_suffix, ours_suffix, theirs_suffix)
    if merged_prefix is None or merged_suffix is None:
        return _fallback_git_merge_file(base_path, ours_path, theirs_path, marker_size)

    all_keys = sorted(base_map.keys() | ours_map.keys() | theirs_map.keys())
    merged_blocks: list[str] = []
    has_conflict = False

    for key in all_keys:
        b = base_map.get(key)
        o = ours_map.get(key)
        t = theirs_map.get(key)

        if o == t:
            if o is not None:
                merged_blocks.append(o)
        elif o == b:
            if t is not None:
                merged_blocks.append(t)
        elif t == b:
            if o is not None:
                merged_blocks.append(o)
        else:
            has_conflict = True
            merged_blocks.append(_format_conflict(o, t, marker_size))

    if merged_blocks:
        formatted_body = "\n" + "\n".join(merged_blocks) + "\n"
    else:
        formatted_body = "\n"

    merged_text = merged_prefix + formatted_body + merged_suffix
    ours_path.write_text(merged_text, encoding="utf-8", newline="\n")
    return 1 if has_conflict else 0


def _parse_marker_size(raw: str | None) -> int:
    if raw is None:
        return DEFAULT_MARKER_SIZE
    try:
        parsed = int(raw)
    except ValueError:
        return DEFAULT_MARKER_SIZE
    return parsed if parsed >= 1 else DEFAULT_MARKER_SIZE


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description="Git three-way key-level XML merge driver for Android string catalogs."
    )
    parser.add_argument("base", type=Path, help="Path to common ancestor version (%%O).")
    parser.add_argument(
        "ours", type=Path, help="Path to current/ours version (%%A), overwritten in place."
    )
    parser.add_argument("theirs", type=Path, help="Path to other/theirs version (%%B).")
    parser.add_argument(
        "marker_size",
        nargs="?",
        default=None,
        help="Optional conflict marker length (%%L, default: 7).",
    )
    args = parser.parse_args(argv)
    return merge_string_catalogs(
        args.base,
        args.ours,
        args.theirs,
        marker_size=_parse_marker_size(args.marker_size),
    )


if __name__ == "__main__":
    raise SystemExit(main())
