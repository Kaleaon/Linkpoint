#!/usr/bin/env python3
r"""CI guardrail validating AAPT2 string escaping and duplicate keys in Android XML catalogs.

Validates every `<string>`, `<item type="string">`, `<plurals>/<item>`, and
`<string-array>/<item>` entry under `app/src/main/res/values*` and
`wear/src/main/res/values*` using only the Python standard library.

Rejected patterns:
  - Unescaped single quotes (`'`) in unquoted values
  - Even-backslash-escaped apostrophes (`\\'`, `\\\\'`, ...) in unquoted values
  - Redundant multi-backslash apostrophes (`\\\'`, `\\\\\'`, ...)
  - Unescaped double quotes (`"`) in unquoted values (including interior unescaped `"`)
  - Dangling trailing backslashes (odd trailing `\` count)
  - Duplicate resource keys (`string`, `plurals`, `string-array`) within the same
    locale directory (same file or across split `strings*.xml` files)
"""

from __future__ import annotations

import argparse
from dataclasses import dataclass
from pathlib import Path
import sys
from xml.parsers import expat


@dataclass(frozen=True)
class StringEscapingViolation:
    file_path: Path
    line_number: int
    resource_key: str
    resource_label: str
    rule: str
    pattern: str
    detail: str
    snippet: str


def _count_preceding_backslashes(text: str, index: int) -> int:
    count = 0
    pos = index - 1
    while pos >= 0 and text[pos] == "\\":
        count += 1
        pos -= 1
    return count


def _is_outer_quoted(text: str) -> bool:
    """Return True iff `text` (trimmed) is a single outer-quoted `"..."` string literal.

    An outer-quoted string starts with `"`, ends with an unescaped `"`, and contains
    no unescaped `"` in its interior.
    """
    stripped = text.strip()
    if len(stripped) < 2 or stripped[0] != '"' or stripped[-1] != '"':
        return False
    # If the final quote is escaped (odd preceding backslashes), the string is not properly closed.
    if _count_preceding_backslashes(stripped, len(stripped) - 1) % 2 == 1:
        return False
    # Reject values like `"foo" and "bar"` that contain unescaped interior double quotes.
    backslashes = 0
    for ch in stripped[1:-1]:
        if ch == "\\":
            backslashes += 1
            continue
        if ch == '"' and backslashes % 2 == 0:
            return False
        backslashes = 0
    return True


def find_string_escaping_issues(text: str) -> list[tuple[int, str, str, str]]:
    """Return `(char_offset, rule, pattern, detail)` for all AAPT2 escaping issues in `text`."""
    if not text or ("'" not in text and '"' not in text and "\\" not in text):
        return []

    issues: list[tuple[int, str, str, str]] = []
    outer_quoted = _is_outer_quoted(text)

    if outer_quoted:
        # Inside outer quotes: literal `'` and valid escapes (`\'`, `\"`, `\n`, `\uXXXX`, `\\`)
        # are allowed; redundant multi-backslash apostrophes (`\\\'`, `\\\\\'`, ...) are rejected.
        backslashes = 0
        for idx, ch in enumerate(text):
            if ch == "\\":
                backslashes += 1
                continue
            if ch == "'" and backslashes >= 3 and backslashes % 2 == 1:
                seq = "\\" * backslashes + "'"
                issues.append(
                    (
                        idx,
                        "redundant_backslash_apostrophe",
                        seq,
                        f"redundant multi-backslash apostrophe ({seq}, {backslashes} backslashes)",
                    )
                )
            backslashes = 0
        return issues

    # Unquoted value:
    # - `'` must be escaped with exactly one backslash (`\'`).
    # - `"` must be escaped (`\"`); unescaped `"` (even preceding backslashes) is rejected.
    # - Trailing odd number of backslashes is a dangling escape.
    backslashes = 0
    for idx, ch in enumerate(text):
        if ch == "\\":
            backslashes += 1
            continue
        if ch == "'":
            if backslashes == 0:
                issues.append(
                    (
                        idx,
                        "unescaped_apostrophe",
                        "'",
                        "unescaped single quote (') in unquoted value",
                    )
                )
            elif backslashes % 2 == 0:
                seq = "\\" * backslashes + "'"
                issues.append(
                    (
                        idx,
                        "even_backslash_apostrophe",
                        seq,
                        f"even-backslash apostrophe ({seq}, {backslashes} backslashes)",
                    )
                )
            elif backslashes >= 3:
                seq = "\\" * backslashes + "'"
                issues.append(
                    (
                        idx,
                        "redundant_backslash_apostrophe",
                        seq,
                        f"redundant multi-backslash apostrophe ({seq}, {backslashes} backslashes)",
                    )
                )
        elif ch == '"':
            if backslashes % 2 == 0:
                seq = "\\" * backslashes + '"'
                issues.append(
                    (
                        idx,
                        "unescaped_double_quote",
                        seq,
                        f"unescaped double quote ({seq}) in unquoted value",
                    )
                )
        backslashes = 0

    if backslashes % 2 == 1:
        seq = "\\" * backslashes
        issues.append(
            (
                len(text) - 1,
                "dangling_trailing_backslash",
                seq,
                f"dangling trailing backslash ({seq})",
            )
        )

    return issues


def _line_for_offset(chunks: list[tuple[int, int, str]], char_offset: int) -> int:
    """Resolve the 1-based source line number for `char_offset` across text chunks."""
    line_no = 1
    for start_offset, chunk_line, chunk_text in chunks:
        end_offset = start_offset + len(chunk_text)
        if start_offset <= char_offset < end_offset:
            return chunk_line + chunk_text[: char_offset - start_offset].count("\n")
        line_no = chunk_line + chunk_text.count("\n")
    return line_no


def _make_snippet(text: str, char_offset: int, radius: int = 24) -> str:
    start = max(0, char_offset - radius)
    end = min(len(text), char_offset + radius + 1)
    snippet = text[start:end].replace("\n", "\\n")
    if start > 0:
        snippet = "..." + snippet
    if end < len(text):
        snippet = snippet + "..."
    return snippet


def parse_string_xml_content(
    xml_text: str,
    file_path: Path,
) -> tuple[list[tuple[str, str, int]], list[StringEscapingViolation]]:
    """Parse an Android XML file, returning `(declared_keys, escaping_violations)`.

    `declared_keys` is a list of `(resource_type, resource_name, line_number)`.
    """
    declared_keys: list[tuple[str, str, int]] = []
    violations: list[StringEscapingViolation] = []
    parser = expat.ParserCreate()

    tag_stack: list[tuple[str, dict[str, str]]] = []
    active_depth: int | None = None
    active_key: str = ""
    active_label: str = ""
    active_chunks: list[tuple[int, int, str]] = []
    active_len: int = 0

    def start_element(name: str, attrs: dict[str, str]) -> None:
        nonlocal active_depth, active_key, active_label, active_chunks, active_len
        parent_tag = tag_stack[-1][0] if tag_stack else None
        parent_attrs = tag_stack[-1][1] if tag_stack else {}
        tag_stack.append((name, attrs))
        line_no = parser.CurrentLineNumber

        # Record top-level resource declarations for duplicate-key detection.
        if parent_tag == "resources":
            res_name = attrs.get("name", "")
            if name in ("string", "plurals", "string-array") and res_name:
                declared_keys.append((name, res_name, line_no))
            elif name == "item" and attrs.get("type") == "string" and res_name:
                declared_keys.append(("string", res_name, line_no))

        if active_depth is not None:
            return

        if name == "string" and parent_tag == "resources":
            res_name = attrs.get("name", "<unnamed>")
            active_depth = len(tag_stack)
            active_key = res_name
            active_label = f'<string name="{res_name}">'
            active_chunks = []
            active_len = 0
        elif name == "item" and parent_tag == "plurals":
            res_name = parent_attrs.get("name", "<unnamed>")
            qty = attrs.get("quantity", "<unknown>")
            active_depth = len(tag_stack)
            active_key = f"{res_name}[quantity={qty}]"
            active_label = f'<plurals name="{res_name}"><item quantity="{qty}">'
            active_chunks = []
            active_len = 0
        elif name == "item" and parent_tag == "string-array":
            res_name = parent_attrs.get("name", "<unnamed>")
            active_depth = len(tag_stack)
            active_key = res_name
            active_label = f'<string-array name="{res_name}"><item>'
            active_chunks = []
            active_len = 0
        elif name == "item" and parent_tag == "resources" and attrs.get("type") == "string":
            res_name = attrs.get("name", "<unnamed>")
            active_depth = len(tag_stack)
            active_key = res_name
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
        nonlocal active_depth, active_key, active_label, active_chunks, active_len
        current_depth = len(tag_stack)
        if active_depth is not None and current_depth == active_depth:
            full_text = "".join(chunk_text for _, _, chunk_text in active_chunks)
            for char_offset, rule, pattern, detail in find_string_escaping_issues(full_text):
                line_no = _line_for_offset(active_chunks, char_offset)
                violations.append(
                    StringEscapingViolation(
                        file_path=file_path,
                        line_number=line_no,
                        resource_key=active_key,
                        resource_label=active_label,
                        rule=rule,
                        pattern=pattern,
                        detail=detail,
                        snippet=_make_snippet(full_text, char_offset),
                    )
                )
            active_depth = None
            active_key = ""
            active_label = ""
            active_chunks = []
            active_len = 0
        if tag_stack:
            tag_stack.pop()

    parser.StartElementHandler = start_element
    parser.CharacterDataHandler = char_data
    parser.EndElementHandler = end_element
    parser.Parse(xml_text, True)
    return declared_keys, violations


def check_string_xml_content(xml_text: str, file_path: Path) -> list[StringEscapingViolation]:
    """Validate a single Android XML document for escaping and within-file duplicate keys."""
    declared_keys, violations = parse_string_xml_content(xml_text, file_path)
    seen: dict[tuple[str, str], int] = {}
    for res_type, res_name, line_no in declared_keys:
        key = (res_type, res_name)
        if key in seen:
            first_line = seen[key]
            violations.append(
                StringEscapingViolation(
                    file_path=file_path,
                    line_number=line_no,
                    resource_key=res_name,
                    resource_label=f'<{res_type} name="{res_name}">',
                    rule="duplicate_resource_key",
                    pattern=f"{res_type}:{res_name}",
                    detail=f"duplicate {res_type} resource key '{res_name}' (first declared at line {first_line})",
                    snippet=f'<{res_type} name="{res_name}">',
                )
            )
        else:
            seen[key] = line_no
    return violations


def discover_string_xml_files(repo_root: Path) -> list[Path]:
    """Find all `values*/*.xml` files under `app/src/main/res` and `wear/src/main/res`."""
    res_dirs = [
        repo_root / "app/src/main/res",
        repo_root / "wear/src/main/res",
    ]
    files: list[Path] = []
    for res_dir in res_dirs:
        if not res_dir.is_dir():
            continue
        for candidate in res_dir.glob("values*/*.xml"):
            if candidate.is_file():
                files.append(candidate)
    files.sort(key=lambda p: p.relative_to(repo_root).as_posix())
    return files


def check_repo_string_escaping(repo_root: Path) -> tuple[list[Path], list[StringEscapingViolation]]:
    """Validate all Android string resources and per-locale duplicate keys in `repo_root`."""
    xml_files = discover_string_xml_files(repo_root)
    violations: list[StringEscapingViolation] = []
    seen_by_locale: dict[Path, dict[tuple[str, str], tuple[Path, int]]] = {}

    for xml_path in xml_files:
        xml_text = xml_path.read_text(encoding="utf-8")
        declared_keys, file_violations = parse_string_xml_content(xml_text, xml_path)
        violations.extend(file_violations)

        locale_seen = seen_by_locale.setdefault(xml_path.parent, {})
        for res_type, res_name, line_no in declared_keys:
            key = (res_type, res_name)
            if key in locale_seen:
                first_path, first_line = locale_seen[key]
                try:
                    first_rel = first_path.resolve().relative_to(repo_root.resolve()).as_posix()
                except ValueError:
                    first_rel = str(first_path)
                violations.append(
                    StringEscapingViolation(
                        file_path=xml_path,
                        line_number=line_no,
                        resource_key=res_name,
                        resource_label=f'<{res_type} name="{res_name}">',
                        rule="duplicate_resource_key",
                        pattern=f"{res_type}:{res_name}",
                        detail=(
                            f"duplicate {res_type} resource key '{res_name}' in locale "
                            f"'{xml_path.parent.name}' (first declared at {first_rel}:{first_line})"
                        ),
                        snippet=f'<{res_type} name="{res_name}">',
                    )
                )
            else:
                locale_seen[key] = (xml_path, line_no)

    return xml_files, violations


def format_violation(violation: StringEscapingViolation, repo_root: Path) -> str:
    try:
        rel_display = violation.file_path.resolve().relative_to(repo_root.resolve()).as_posix()
    except ValueError:
        rel_display = str(violation.file_path)
    return (
        f"check_android_string_escaping error: {rel_display}:{violation.line_number}: "
        f"key={violation.resource_key} ({violation.resource_label}) "
        f"[{violation.rule}] {violation.detail} near \"{violation.snippet}\"."
    )


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description=(
            "Validate AAPT2 string escaping and per-locale duplicate resource keys across "
            "app/src/main/res and wear/src/main/res."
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
        xml_files, violations = check_repo_string_escaping(repo_root)
    except (OSError, expat.ExpatError) as exc:
        print(f"check_android_string_escaping error: {exc}", file=sys.stderr)
        return 1

    if violations:
        for violation in violations:
            try:
                rel_display = violation.file_path.resolve().relative_to(repo_root).as_posix()
            except ValueError:
                rel_display = str(violation.file_path)
            print(
                f"::error file={rel_display},line={violation.line_number},"
                f"title=Invalid Android string resource ({violation.rule})::"
                f"{rel_display}:{violation.line_number} key={violation.resource_key} "
                f"({violation.resource_label}): {violation.detail} near \"{violation.snippet}\".",
                file=sys.stderr,
            )
            print(format_violation(violation, repo_root), file=sys.stderr)
        print(
            "  remediation: Escape apostrophes with \\' and double quotes with \\\" in unquoted "
            "strings (or wrap the whole value in \"...\"), remove redundant or dangling "
            "backslashes, and ensure resource keys are unique within each values* directory.",
            file=sys.stderr,
        )
        return 1

    print(
        f"[check_android_string_escaping] OK: {len(xml_files)} Android resource XML "
        "file(s) passed AAPT2 string escaping and duplicate-key validation."
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
