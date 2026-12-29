#!/usr/bin/env python3
"""Git three-way component-level XML merge driver for Gradle verification metadata.

Invoked by Git via .gitattributes (`merge=gradle-verification-metadata`) with:
    python3 tools/ci/merge_verification_metadata_xml.py %O %A %B %L

Parses `gradle/verification-metadata.xml` losslessly and merges:
  - `<component>` entries under `<components>` by `(group, name, version)` in
    canonical sorted order.
  - `<ignored-key>` and `<trusted-key>` entries under `<configuration>` by
    `(id, group, name, version)` in canonical sorted order. The same key id
    may legitimately appear once per trusted scope (e.g. one signing key
    trusted for two versions of a component), so `id` alone is not unique.

Fails closed (emits standard Git conflict markers and returns exit code 1) when:
  - Both sides modify the same `(group, name, version)` component differently
    (differing `<artifact>`, `<sha256>`, or `<pgp>` values, or edit vs. delete).
  - Both sides modify the same `<ignored-key>` or `<trusted-key>`
    `(id, group, name, version)` entry differently (e.g., conflicting key
    scopes or edit vs. delete).
  - Either side differs on `<verify-metadata>`, `<verify-signatures>`, or
    `<key-servers>` so security flags can never be silently weakened.

Falls back safely to `git merge-file` on malformed XML, unsupported tags,
missing required attributes, duplicate component/key coordinates within a single
input file, or conflicting root/section wrapper edits.
"""

from __future__ import annotations

import argparse
from dataclasses import dataclass
import re
import subprocess
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

DEFAULT_MARKER_SIZE = 7
CONFIG_SCALAR_TAGS = ("verify-metadata", "verify-signatures", "key-servers")
ALLOWED_CONFIG_TAGS = frozenset((*CONFIG_SCALAR_TAGS, "ignored-keys", "trusted-keys"))
ALLOWED_ARTIFACT_CHECK_TAGS = frozenset(("sha256", "pgp"))

ROOT_OPEN_RE = re.compile(r"<verification-metadata(?:\s[^>]*)?>", re.DOTALL)
ROOT_CLOSE_RE = re.compile(r"</verification-metadata\s*>")

TOP_SECTION_RE = re.compile(
    r"(?P<configuration>[ \t]*<configuration\b[^>]*>.*?</configuration>)"
    r"|(?P<components_pair>[ \t]*<components\b[^>]*>.*?</components>)"
    r"|(?P<components_self>[ \t]*<components\b[^>]*/>)",
    re.DOTALL,
)

CONFIG_CHILD_RE = re.compile(
    r"(?P<verify_metadata>[ \t]*<verify-metadata\b[^>]*>.*?</verify-metadata>)"
    r"|(?P<verify_signatures>[ \t]*<verify-signatures\b[^>]*>.*?</verify-signatures>)"
    r"|(?P<key_servers_self>[ \t]*<key-servers\b[^>]*/>)"
    r"|(?P<key_servers_pair>[ \t]*<key-servers\b[^>]*>.*?</key-servers>)"
    r"|(?P<ignored_keys_self>[ \t]*<ignored-keys\b[^>]*/>)"
    r"|(?P<ignored_keys_pair>[ \t]*<ignored-keys\b[^>]*>.*?</ignored-keys>)"
    r"|(?P<trusted_keys_self>[ \t]*<trusted-keys\b[^>]*/>)"
    r"|(?P<trusted_keys_pair>[ \t]*<trusted-keys\b[^>]*>.*?</trusted-keys>)",
    re.DOTALL,
)

IGNORED_KEY_RE = re.compile(
    r"(?P<self>[ \t]*<ignored-key\b[^>]*/>)"
    r"|(?P<pair>[ \t]*<ignored-key\b[^>]*>.*?</ignored-key>)",
    re.DOTALL,
)

TRUSTED_KEY_RE = re.compile(
    r"(?P<self>[ \t]*<trusted-key\b[^>]*/>)"
    r"|(?P<pair>[ \t]*<trusted-key\b[^>]*>.*?</trusted-key>)",
    re.DOTALL,
)

COMPONENT_RE = re.compile(
    r"(?P<pair>[ \t]*<component\b[^>]*>.*?</component>)"
    r"|(?P<self>[ \t]*<component\b[^>]*/>)",
    re.DOTALL,
)

OPEN_TAG_RE = re.compile(r"^([ \t]*<[a-zA-Z0-9_-]+(?:\s[^>]*)?>)", re.DOTALL)
CLOSE_TAG_RE = re.compile(r"([ \t]*</[a-zA-Z0-9_-]+\s*>)$", re.DOTALL)


@dataclass(frozen=True)
class ParsedMetadata:
    prefix: str
    suffix: str
    config_open: str
    config_close: str
    scalar_config: dict[str, str | None]
    ignored_keys_present: bool
    ignored_keys_open: str | None
    ignored_keys_close: str | None
    ignored_keys: dict[tuple[str, str, str, str], str]
    trusted_keys_present: bool
    trusted_keys_open: str | None
    trusted_keys_close: str | None
    trusted_keys: dict[tuple[str, str, str, str], str]
    components_open: str
    components_close: str
    components: dict[tuple[str, str, str], str]


def _normalize_newlines(text: str) -> str:
    return text.replace("\r\n", "\n").replace("\r", "\n")


def _local_tag(tag: str) -> str:
    if "}" in tag:
        return tag.split("}", 1)[1]
    return tag


def _split_container_wrapper(raw_block: str, tag_name: str, file_path: Path) -> tuple[str, str, str]:
    """Return `(open_tag, inner_body, close_tag)` for a non-self-closing container."""
    open_match = OPEN_TAG_RE.match(raw_block)
    close_match = CLOSE_TAG_RE.search(raw_block)
    if (
        open_match is None
        or close_match is None
        or close_match.start() < open_match.end()
    ):
        raise ValueError(f"{file_path}: could not locate <{tag_name}> wrapper boundaries")
    return (
        open_match.group(1),
        raw_block[open_match.end() : close_match.start()],
        close_match.group(1),
    )


def _extract_raw_blocks(
    body: str,
    pattern: re.Pattern[str],
    expected_count: int,
    section_name: str,
    file_path: Path,
) -> list[str]:
    blocks: list[str] = []
    pos = 0
    for match in pattern.finditer(body):
        gap = body[pos : match.start()]
        if gap.strip():
            raise ValueError(
                f"{file_path}: unexpected content inside <{section_name}>: {gap.strip()[:80]!r}"
            )
        pos = match.end()
        blocks.append(match.group(0).rstrip(" \t\r\n"))

    trailing_gap = body[pos:]
    if trailing_gap.strip():
        raise ValueError(
            f"{file_path}: unexpected trailing content inside <{section_name}>: "
            f"{trailing_gap.strip()[:80]!r}"
        )

    if len(blocks) != expected_count:
        raise ValueError(
            f"{file_path}: parsed {len(blocks)} entries in <{section_name}>, "
            f"expected {expected_count}"
        )
    return blocks


def _parse_key_section(
    raw_block: str | None,
    elem: ET.Element | None,
    section_name: str,
    item_tag: str,
    pattern: re.Pattern[str],
    file_path: Path,
    *,
    allowed_grandchild_tag: str | None = None,
) -> tuple[bool, str | None, str | None, dict[tuple[str, str, str, str], str]]:
    if raw_block is None or elem is None:
        return False, None, None, {}

    children = list(elem)
    for child in children:
        if _local_tag(child.tag) != item_tag:
            raise ValueError(
                f"{file_path}: unsupported tag <{_local_tag(child.tag)}> inside <{section_name}>"
            )
        if allowed_grandchild_tag is None:
            if len(child) != 0:
                raise ValueError(
                    f"{file_path}: unexpected nested elements inside <{item_tag}>"
                )
        else:
            for grandchild in child:
                if _local_tag(grandchild.tag) != allowed_grandchild_tag:
                    raise ValueError(
                        f"{file_path}: unsupported tag <{_local_tag(grandchild.tag)}> "
                        f"inside <{item_tag}>"
                    )
                if len(grandchild) != 0:
                    raise ValueError(
                        f"{file_path}: unexpected nested elements inside <{allowed_grandchild_tag}>"
                    )

    stripped = raw_block.rstrip(" \t\r\n")
    if stripped.endswith("/>"):
        if children:
            raise ValueError(f"{file_path}: self-closing <{section_name}/> has children")
        indent = stripped[: len(stripped) - len(stripped.lstrip(" \t"))]
        return True, f"{indent}<{section_name}>", f"{indent}</{section_name}>", {}

    open_tag, body, close_tag = _split_container_wrapper(stripped, section_name, file_path)
    raw_items = _extract_raw_blocks(body, pattern, len(children), section_name, file_path)

    entry_map: dict[tuple[str, str, str, str], str] = {}
    for child_elem, item_block in zip(children, raw_items):
        key_id = child_elem.attrib.get("id", "").strip()
        if not key_id:
            raise ValueError(f"{file_path}: <{item_tag}> missing non-empty id attribute")
        # Gradle emits one <trusted-key> per (key, scope): the same id
        # recurs for each trusted group/name/version, so identity is the
        # full scope tuple, not the id alone.
        coord = (
            key_id,
            child_elem.attrib.get("group", ""),
            child_elem.attrib.get("name", ""),
            child_elem.attrib.get("version", ""),
        )
        if coord in entry_map:
            raise ValueError(
                f"{file_path}: duplicate <{item_tag}> id/scope {coord!r}"
            )
        entry_map[coord] = item_block

    return True, open_tag, close_tag, entry_map


def _parse_components_section(
    raw_block: str,
    elem: ET.Element,
    file_path: Path,
) -> tuple[str, str, dict[tuple[str, str, str], str]]:
    children = list(elem)
    for comp in children:
        if _local_tag(comp.tag) != "component":
            raise ValueError(
                f"{file_path}: unsupported tag <{_local_tag(comp.tag)}> inside <components>"
            )
        for art in comp:
            if _local_tag(art.tag) != "artifact":
                raise ValueError(
                    f"{file_path}: unsupported tag <{_local_tag(art.tag)}> inside <component>"
                )
            for check in art:
                check_tag = _local_tag(check.tag)
                if check_tag not in ALLOWED_ARTIFACT_CHECK_TAGS:
                    raise ValueError(
                        f"{file_path}: unsupported tag <{check_tag}> inside <artifact>"
                    )
                if len(check) != 0:
                    raise ValueError(
                        f"{file_path}: unexpected nested elements inside <{check_tag}>"
                    )

    stripped = raw_block.rstrip(" \t\r\n")
    if stripped.endswith("/>"):
        if children:
            raise ValueError(f"{file_path}: self-closing <components/> has children")
        indent = stripped[: len(stripped) - len(stripped.lstrip(" \t"))]
        return f"{indent}<components>", f"{indent}</components>", {}

    open_tag, body, close_tag = _split_container_wrapper(stripped, "components", file_path)
    raw_items = _extract_raw_blocks(body, COMPONENT_RE, len(children), "components", file_path)

    comp_map: dict[tuple[str, str, str], str] = {}
    for comp_elem, comp_block in zip(children, raw_items):
        group = comp_elem.attrib.get("group", "")
        name = comp_elem.attrib.get("name", "")
        version = comp_elem.attrib.get("version", "")
        if not group or not name or not version:
            raise ValueError(
                f"{file_path}: <component> missing required group/name/version attributes"
            )
        coord = (group, name, version)
        if coord in comp_map:
            raise ValueError(
                f"{file_path}: duplicate <component> coordinate {group}:{name}:{version}"
            )
        comp_map[coord] = comp_block

    return open_tag, close_tag, comp_map


def _parse_verification_metadata(
    raw_text: str,
    file_path: Path,
    *,
    allow_empty: bool = False,
) -> ParsedMetadata | None:
    """Parse `verification-metadata.xml` losslessly.

    Returns `None` only when `allow_empty=True` and `raw_text` is empty.
    Raises `ValueError` on malformed XML, unsupported tags, missing required
    attributes, or duplicate component/key id-and-scope coordinates in one file.
    """
    normalized = _normalize_newlines(raw_text)
    if allow_empty and normalized == "":
        return None

    try:
        root = ET.fromstring(normalized)
    except ET.ParseError as exc:
        raise ValueError(f"{file_path}: invalid XML: {exc}") from exc

    if _local_tag(root.tag) != "verification-metadata":
        raise ValueError(
            f"{file_path}: expected <verification-metadata> root element, "
            f"got <{_local_tag(root.tag)}>"
        )

    root_children = list(root)
    if [ _local_tag(c.tag) for c in root_children ] != ["configuration", "components"]:
        raise ValueError(
            f"{file_path}: expected [<configuration>, <components>] under <verification-metadata>, "
            f"got {[ _local_tag(c.tag) for c in root_children ]!r}"
        )
    config_elem, components_elem = root_children

    open_match = ROOT_OPEN_RE.search(normalized)
    close_match = ROOT_CLOSE_RE.search(normalized)
    if open_match is None or close_match is None or close_match.start() < open_match.end():
        raise ValueError(
            f"{file_path}: could not locate <verification-metadata>...</verification-metadata> boundaries"
        )

    prefix = normalized[: open_match.end()]
    root_body = normalized[open_match.end() : close_match.start()]
    suffix = normalized[close_match.start() :].rstrip("\r\n") + "\n"

    top_blocks = _extract_raw_blocks(
        root_body, TOP_SECTION_RE, 2, "verification-metadata", file_path
    )
    config_raw, components_raw = top_blocks

    # Parse <configuration>
    config_open, config_body, config_close = _split_container_wrapper(
        config_raw, "configuration", file_path
    )
    cfg_children = list(config_elem)
    cfg_tags = [_local_tag(c.tag) for c in cfg_children]
    for ctag in cfg_tags:
        if ctag not in ALLOWED_CONFIG_TAGS:
            raise ValueError(
                f"{file_path}: unsupported tag <{ctag}> inside <configuration>"
            )
    if len(set(cfg_tags)) != len(cfg_tags):
        raise ValueError(f"{file_path}: duplicate child element inside <configuration>")

    cfg_blocks = _extract_raw_blocks(
        config_body, CONFIG_CHILD_RE, len(cfg_children), "configuration", file_path
    )
    cfg_by_tag: dict[str, tuple[ET.Element, str]] = {
        _local_tag(elem.tag): (elem, block)
        for elem, block in zip(cfg_children, cfg_blocks)
    }

    scalar_config: dict[str, str | None] = {}
    for stag in CONFIG_SCALAR_TAGS:
        pair = cfg_by_tag.get(stag)
        scalar_config[stag] = pair[1] if pair is not None else None

    ik_pair = cfg_by_tag.get("ignored-keys")
    (
        ignored_keys_present,
        ignored_keys_open,
        ignored_keys_close,
        ignored_keys,
    ) = _parse_key_section(
        ik_pair[1] if ik_pair is not None else None,
        ik_pair[0] if ik_pair is not None else None,
        "ignored-keys",
        "ignored-key",
        IGNORED_KEY_RE,
        file_path,
    )

    tk_pair = cfg_by_tag.get("trusted-keys")
    (
        trusted_keys_present,
        trusted_keys_open,
        trusted_keys_close,
        trusted_keys,
    ) = _parse_key_section(
        tk_pair[1] if tk_pair is not None else None,
        tk_pair[0] if tk_pair is not None else None,
        "trusted-keys",
        "trusted-key",
        TRUSTED_KEY_RE,
        file_path,
        allowed_grandchild_tag="trusting",
    )

    components_open, components_close, components = _parse_components_section(
        components_raw, components_elem, file_path
    )

    return ParsedMetadata(
        prefix=prefix,
        suffix=suffix,
        config_open=config_open,
        config_close=config_close,
        scalar_config=scalar_config,
        ignored_keys_present=ignored_keys_present,
        ignored_keys_open=ignored_keys_open,
        ignored_keys_close=ignored_keys_close,
        ignored_keys=ignored_keys,
        trusted_keys_present=trusted_keys_present,
        trusted_keys_open=trusted_keys_open,
        trusted_keys_close=trusted_keys_close,
        trusted_keys=trusted_keys,
        components_open=components_open,
        components_close=components_close,
        components=components,
    )


def _merge_scalar(base: str | None, ours: str, theirs: str) -> str | None:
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


def _merge_keyed_blocks(
    base_map: dict,
    ours_map: dict,
    theirs_map: dict,
    marker_size: int,
) -> tuple[list[str], bool]:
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

    return merged_blocks, has_conflict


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


def merge_verification_metadata(
    base_path: Path,
    ours_path: Path,
    theirs_path: Path,
    *,
    marker_size: int = DEFAULT_MARKER_SIZE,
) -> int:
    """Perform a three-way component-level XML merge, writing the result to `ours_path`.

    Returns `0` on clean merge, `1` on conflict, or the exit code of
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
        base_doc = _parse_verification_metadata(base_raw, base_path, allow_empty=True)
        ours_doc = _parse_verification_metadata(ours_raw, ours_path)
        theirs_doc = _parse_verification_metadata(theirs_raw, theirs_path)
    except ValueError:
        return _fallback_git_merge_file(base_path, ours_path, theirs_path, marker_size)

    assert ours_doc is not None and theirs_doc is not None

    merged_prefix = _merge_scalar(
        base_doc.prefix if base_doc is not None else None,
        ours_doc.prefix,
        theirs_doc.prefix,
    )
    merged_suffix = _merge_scalar(
        base_doc.suffix if base_doc is not None else None,
        ours_doc.suffix,
        theirs_doc.suffix,
    )
    merged_config_open = _merge_scalar(
        base_doc.config_open if base_doc is not None else None,
        ours_doc.config_open,
        theirs_doc.config_open,
    )
    merged_config_close = _merge_scalar(
        base_doc.config_close if base_doc is not None else None,
        ours_doc.config_close,
        theirs_doc.config_close,
    )
    merged_components_open = _merge_scalar(
        base_doc.components_open if base_doc is not None else None,
        ours_doc.components_open,
        theirs_doc.components_open,
    )
    merged_components_close = _merge_scalar(
        base_doc.components_close if base_doc is not None else None,
        ours_doc.components_close,
        theirs_doc.components_close,
    )
    if (
        merged_prefix is None
        or merged_suffix is None
        or merged_config_open is None
        or merged_config_close is None
        or merged_components_open is None
        or merged_components_close is None
    ):
        return _fallback_git_merge_file(base_path, ours_path, theirs_path, marker_size)

    has_conflict = False
    config_lines: list[str] = [merged_config_open]

    # Security-sensitive scalar flags: fail closed whenever ours != theirs so
    # merges can never silently weaken verify-metadata, verify-signatures, or key-servers.
    for stag in CONFIG_SCALAR_TAGS:
        o_val = ours_doc.scalar_config[stag]
        t_val = theirs_doc.scalar_config[stag]
        if o_val == t_val:
            if o_val is not None:
                config_lines.append(o_val)
        else:
            has_conflict = True
            config_lines.append(_format_conflict(o_val, t_val, marker_size))

    # Merge <ignored-keys>
    base_ik = base_doc.ignored_keys if base_doc is not None else {}
    merged_ik, ik_conflict = _merge_keyed_blocks(
        base_ik, ours_doc.ignored_keys, theirs_doc.ignored_keys, marker_size
    )
    has_conflict = has_conflict or ik_conflict
    if merged_ik:
        ik_open = ours_doc.ignored_keys_open or theirs_doc.ignored_keys_open or "      <ignored-keys>"
        ik_close = ours_doc.ignored_keys_close or theirs_doc.ignored_keys_close or "      </ignored-keys>"
        config_lines.append(ik_open)
        config_lines.extend(merged_ik)
        config_lines.append(ik_close)

    # Merge <trusted-keys>
    base_tk = base_doc.trusted_keys if base_doc is not None else {}
    merged_tk, tk_conflict = _merge_keyed_blocks(
        base_tk, ours_doc.trusted_keys, theirs_doc.trusted_keys, marker_size
    )
    has_conflict = has_conflict or tk_conflict
    if merged_tk:
        tk_open = ours_doc.trusted_keys_open or theirs_doc.trusted_keys_open or "      <trusted-keys>"
        tk_close = ours_doc.trusted_keys_close or theirs_doc.trusted_keys_close or "      </trusted-keys>"
        config_lines.append(tk_open)
        config_lines.extend(merged_tk)
        config_lines.append(tk_close)

    config_lines.append(merged_config_close)

    # Merge <components>
    base_comp = base_doc.components if base_doc is not None else {}
    merged_comp, comp_conflict = _merge_keyed_blocks(
        base_comp, ours_doc.components, theirs_doc.components, marker_size
    )
    has_conflict = has_conflict or comp_conflict

    components_lines: list[str] = [merged_components_open]
    components_lines.extend(merged_comp)
    components_lines.append(merged_components_close)

    merged_body = "\n".join(config_lines + components_lines)
    merged_text = f"{merged_prefix}\n{merged_body}\n{merged_suffix}"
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
        description="Git three-way component-level XML merge driver for Gradle verification metadata."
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
    return merge_verification_metadata(
        args.base,
        args.ours,
        args.theirs,
        marker_size=_parse_marker_size(args.marker_size),
    )


if __name__ == "__main__":
    raise SystemExit(main())
