#!/usr/bin/env python3
"""CI guardrail validating AAPT2 apostrophe escaping in Android string XML catalogs.

AAPT2 rejects unescaped apostrophes (`'`) and even-backslash-escaped apostrophes
(`\\'`, `\\\\'`, ...) outside double-quoted string literals with errors such as
`Invalid unicode escape sequence in string` or `Apostrophe not preceded by \\`.
Python's `xml.etree.ElementTree` well-formedness check does not catch these, so
this script runs in Preflight to fail fast before Gradle/AAPT2 resource merging.
"""

from __future__ import annotations

import argparse
from dataclasses import dataclass
from pathlib import Path
import sys
from xml.parsers import expat


@dataclass(frozen=True)
class StringEscapeViolation:
    file_path: Path
    line_number: int
    resource_label: str
    backslash_count: int
    snippet: str


def find_unescaped_apostrophes(text: str) -> list[tuple[int, int]]:
    """Return `(char_index, backslash_count)` for apostrophes rejected by AAPT2.

    Mirrors AAPT2's `StringBuilder::AppendText` quote/escape rules:
    - An unescaped `"` (preceded by an even number of backslashes) toggles quote mode.
    - Inside quote mode, literal `'` is permitted.
    - Outside quote mode, `'` preceded by an even number of backslashes (0, 2, 4, ...)
      is unescaped and rejected by AAPT2.
    - Typographic apostrophes (`’`, U+2019) are unaffected.
    """
    violations: list[tuple[int, int]] = []
    in_quote = False
    backslashes = 0
    for idx, ch in enumerate(text):
        if ch == "\\":
            backslashes += 1
            continue
        if ch == '"':
            if backslashes % 2 == 0:
                in_quote = not in_quote
        elif ch == "'":
            if not in_quote and backslashes % 2 == 0:
                violations.append((idx, backslashes))
        backslashes = 0
    return violations


def _line_for_offset(chunks: list[tuple[int, int, str]], char_offset: int) -> int:
    """Resolve the 1-based source line number for `char_offset` across text chunks."""
    line_no = 1
    for start_offset, chunk_line, chunk_text in chunks:
        end_offset = start_offset + len(chunk_text)
        if start_offset <= char_offset < end_offset:
            return chunk_line + chunk_text[: char_offset - start_offset].count("\n")
        line_no = chunk_line + chunk_text.count("\n")
    return line_no


def _make_snippet(text: str, char_offset: int, radius: int = 20) -> str:
    start = max(0, char_offset - radius)
    end = min(len(text), char_offset + radius + 1)
    snippet = text[start:end].replace("\n", "\\n")
    if start > 0:
        snippet = "..." + snippet
    if end < len(text):
        snippet = snippet + "..."
    return snippet


def check_string_xml_content(xml_text: str, file_path: Path) -> list[StringEscapeViolation]:
    """Parse an Android strings XML document and return all AAPT2 apostrophe violations."""
    violations: list[StringEscapeViolation] = []
    parser = expat.ParserCreate()

    tag_stack: list[tuple[str, dict[str, str]]] = []
    # Active string-valued element being collected: (depth, resource_label, chunks)
    # where each chunk is (start_char_offset, line_number, text).
    active_depth: int | None = None
    active_label: str = ""
    active_chunks: list[tuple[int, int, str]] = []
    active_len: int = 0

    def start_element(name: str, attrs: dict[str, str]) -> None:
        nonlocal active_depth, active_label, active_chunks, active_len
        parent_tag = tag_stack[-1][0] if tag_stack else None
        parent_attrs = tag_stack[-1][1] if tag_stack else {}
        tag_stack.append((name, attrs))

        if active_depth is not None:
            return

        if name == "string" and parent_tag == "resources":
            res_name = attrs.get("name", "<unnamed>")
            active_depth = len(tag_stack)
            active_label = f'<string name="{res_name}">'
            active_chunks = []
            active_len = 0
        elif name == "item" and parent_tag == "plurals":
            res_name = parent_attrs.get("name", "<unnamed>")
            qty = attrs.get("quantity", "<unknown>")
            active_depth = len(tag_stack)
            active_label = f'<plurals name="{res_name}"><item quantity="{qty}">'
            active_chunks = []
            active_len = 0
        elif name == "item" and parent_tag == "string-array":
            res_name = parent_attrs.get("name", "<unnamed>")
            active_depth = len(tag_stack)
            active_label = f'<string-array name="{res_name}"><item>'
            active_chunks = []
            active_len = 0
        elif name == "item" and parent_tag == "resources" and attrs.get("type") == "string":
            res_name = attrs.get("name", "<unnamed>")
            active_depth = len(tag_stack)
            active_label = f'<item type="string" name="{res_name}">'
            active_chunks = []
            active_len = 0

    def char_data(data: str) -> None:
        nonlocal active_len
        if active_depth is None or not data:
            return
        active_chunks.append((active_len, parser.CurrentLineNumber, data))
        active_len += len(data)

    def end_element(_name: str) -> None:
        nonlocal active_depth, active_label, active_chunks, active_len
        current_depth = len(tag_stack)
        if active_depth is not None and current_depth == active_depth:
            full_text = "".join(chunk_text for _, _, chunk_text in active_chunks)
            for char_offset, bs_count in find_unescaped_apostrophes(full_text):
                line_no = _line_for_offset(active_chunks, char_offset)
                violations.append(
                    StringEscapeViolation(
                        file_path=file_path,
                        line_number=line_no,
                        resource_label=active_label,
                        backslash_count=bs_count,
                        snippet=_make_snippet(full_text, char_offset),
                    )
                )
            active_depth = None
            active_label = ""
            active_chunks = []
            active_len = 0
        if tag_stack:
            tag_stack.pop()

    parser.StartElementHandler = start_element
    parser.CharacterDataHandler = char_data
    parser.EndElementHandler = end_element
    parser.Parse(xml_text, True)
    return violations


def check_string_xml_file(xml_path: Path) -> list[StringEscapeViolation]:
    """Read and validate a single Android strings XML file."""
    return check_string_xml_content(xml_path.read_text(encoding="utf-8"), xml_path)


def discover_string_xml_files(repo_root: Path) -> list[Path]:
    """Find all `values*/strings*.xml` files under `app/` and (when present) `wear/`."""
    res_dirs = [repo_root / "app/src/main/res"]
    if (repo_root / "wear/build.gradle.kts").is_file():
        res_dirs.append(repo_root / "wear/src/main/res")

    files: list[Path] = []
    for res_dir in res_dirs:
        if not res_dir.is_dir():
            continue
        for candidate in res_dir.glob("values*/strings*.xml"):
            if candidate.is_file():
                files.append(candidate)

    files.sort(key=lambda p: p.relative_to(repo_root).as_posix())
    return files


def check_repo_string_escapes(repo_root: Path) -> tuple[list[Path], list[StringEscapeViolation]]:
    """Validate all Android string XML catalogs in `repo_root`."""
    xml_files = discover_string_xml_files(repo_root)
    violations: list[StringEscapeViolation] = []
    for xml_path in xml_files:
        violations.extend(check_string_xml_file(xml_path))
    return xml_files, violations


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description=(
            "Fail if any Android strings*.xml resource contains an unescaped or "
            "even-backslash-escaped apostrophe outside double quotes (rejected by AAPT2)."
        )
    )
    parser.add_argument(
        "--repo-root",
        type=Path,
        default=Path(__file__).resolve().parents[2],
        help="Repository root directory.",
    )
    args = parser.parse_args(argv)
    repo_root = args.repo_root.resolve()

    try:
        xml_files, violations = check_repo_string_escapes(repo_root)
    except (OSError, expat.ExpatError) as exc:
        print(f"check_android_string_escapes error: {exc}", file=sys.stderr)
        return 1

    if violations:
        for violation in violations:
            try:
                rel_display = violation.file_path.resolve().relative_to(repo_root).as_posix()
            except ValueError:
                rel_display = str(violation.file_path)
            if violation.backslash_count == 0:
                detail = "unescaped apostrophe (')"
            else:
                seq = "\\" * violation.backslash_count + "'"
                detail = (
                    f"even-backslash-escaped apostrophe ({seq}, "
                    f"{violation.backslash_count} backslashes)"
                )
            print(
                f"::error file={rel_display},line={violation.line_number},"
                f"title=Invalid AAPT2 apostrophe escape::"
                f"{rel_display}:{violation.line_number} in {violation.resource_label}: "
                f"{detail} near \"{violation.snippet}\". Use \\' (single backslash) or wrap "
                f"the string in double quotes.",
                file=sys.stderr,
            )
            print(
                f"check_android_string_escapes error: {rel_display}:{violation.line_number}: "
                f"{violation.resource_label} has {detail} near \"{violation.snippet}\".",
                file=sys.stderr,
            )
        print(
            "  remediation: Escape apostrophes with a single backslash (\\') or enclose "
            "the string value in double quotes (\"...\") so AAPT2 compiles it cleanly.",
            file=sys.stderr,
        )
        return 1

    print(
        f"[check_android_string_escapes] OK: {len(xml_files)} Android string XML "
        "catalogs passed AAPT2 apostrophe escape validation."
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
