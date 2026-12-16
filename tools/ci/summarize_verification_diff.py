#!/usr/bin/env python3
"""Summarize gradle/verification-metadata.xml diffs for PR review comments.

Also validates that strict supply-chain invariants remain intact in the updated
verification metadata file:
  - <verify-metadata>true</verify-metadata>
  - <verify-signatures>true</verify-signatures>
  - <key-servers enabled="false"/>
  - No newly added unscoped <trusted-key> entries (every added <trusted-key> or
    <trusting> child must specify a non-empty Maven group)
"""

from __future__ import annotations

import sys
import xml.etree.ElementTree as ET
from dataclasses import dataclass
from pathlib import Path
from typing import Dict, List, Set, Tuple

MAX_ROWS_PER_SECTION = 60


def _local_tag(tag: str) -> str:
    if "}" in tag:
        return tag.split("}", 1)[1]
    return tag


@dataclass(frozen=True)
class ArtifactEntry:
    component: str
    artifact: str
    kind: str  # "sha256" or "pgp"
    value: str
    reason: str


def _format_scope(elem: ET.Element) -> str:
    group = elem.attrib.get("group", "").strip()
    if not group:
        return "(unscoped)"
    scope = group
    name = elem.attrib.get("name", "").strip()
    if name:
        scope += f":{name}"
    version = elem.attrib.get("version", "").strip()
    if version:
        scope += f":{version}"
    if elem.attrib.get("regex", "").strip().lower() == "true":
        scope += " (regex)"
    return scope


def _parse_metadata(path: Path) -> Tuple[Dict[str, str], Set[Tuple[str, str]], Set[Tuple[str, str]], Set[ArtifactEntry]]:
    tree = ET.parse(path)
    root = tree.getroot()

    config: Dict[str, str] = {}
    trusted_keys: Set[Tuple[str, str]] = set()
    ignored_keys: Set[Tuple[str, str]] = set()
    artifacts: Set[ArtifactEntry] = set()

    for child in root:
        tag = _local_tag(child.tag)
        if tag == "configuration":
            for cfg in child:
                ctag = _local_tag(cfg.tag)
                if ctag in ("verify-metadata", "verify-signatures"):
                    config[ctag] = (cfg.text or "").strip().lower()
                elif ctag == "key-servers":
                    config["key-servers-enabled"] = cfg.attrib.get("enabled", "").strip().lower()
                elif ctag == "trusted-keys":
                    for tk in cfg:
                        if _local_tag(tk.tag) != "trusted-key":
                            continue
                        key_id = tk.attrib.get("id", "")
                        trusting_children = [sub for sub in tk if _local_tag(sub.tag) == "trusting"]
                        scopes: List[str] = []
                        if "group" in tk.attrib or not trusting_children:
                            scopes.append(_format_scope(tk))
                        for sub in trusting_children:
                            scopes.append(_format_scope(sub))
                        for scope in scopes:
                            trusted_keys.add((key_id, scope))
                elif ctag == "ignored-keys":
                    for ik in cfg:
                        if _local_tag(ik.tag) != "ignored-key":
                            continue
                        ignored_keys.add((ik.attrib.get("id", ""), ik.attrib.get("reason", "")))
        elif tag == "components":
            for comp in child:
                if _local_tag(comp.tag) != "component":
                    continue
                comp_coord = f"{comp.attrib.get('group', '')}:{comp.attrib.get('name', '')}:{comp.attrib.get('version', '')}"
                for art in comp:
                    if _local_tag(art.tag) != "artifact":
                        continue
                    art_name = art.attrib.get("name", "")
                    for check in art:
                        ktag = _local_tag(check.tag)
                        if ktag in ("sha256", "pgp"):
                            artifacts.add(
                                ArtifactEntry(
                                    component=comp_coord,
                                    artifact=art_name,
                                    kind=ktag,
                                    value=check.attrib.get("value", ""),
                                    reason=check.attrib.get("reason", ""),
                                )
                            )

    return config, trusted_keys, ignored_keys, artifacts


def validate_strict_config(config: Dict[str, str]) -> List[str]:
    errors: List[str] = []
    if config.get("verify-metadata") != "true":
        errors.append(f"<verify-metadata> must be true, got {config.get('verify-metadata')!r}")
    if config.get("verify-signatures") != "true":
        errors.append(f"<verify-signatures> must be true, got {config.get('verify-signatures')!r}")
    if config.get("key-servers-enabled") != "false":
        errors.append(f"<key-servers enabled=\"false\"/> must be preserved, got enabled={config.get('key-servers-enabled')!r}")
    return errors


def _format_truncated(lines: List[str], limit: int = MAX_ROWS_PER_SECTION) -> List[str]:
    if len(lines) <= limit:
        return lines
    remaining = len(lines) - limit
    return lines[:limit] + [f"- ... and {remaining} more (inspect the commit diff for full details)"]


def summarize_diff(before_path: Path, after_path: Path) -> Tuple[str, bool]:
    _, before_tk, before_ik, before_art = _parse_metadata(before_path)
    after_cfg, after_tk, after_ik, after_art = _parse_metadata(after_path)

    cfg_errors = validate_strict_config(after_cfg)
    if cfg_errors:
        raise ValueError("Strict verification invariants violated:\n  - " + "\n  - ".join(cfg_errors))

    added_tk = sorted(after_tk - before_tk)
    unscoped_added_tk = [kid for kid, scope in added_tk if scope == "(unscoped)"]
    if unscoped_added_tk:
        keys_desc = ", ".join(unscoped_added_tk)
        raise ValueError(
            "Strict verification invariants violated:\n"
            f"  - Newly added unscoped <trusted-key> entries are forbidden (must specify a non-empty Maven group): {keys_desc}"
        )

    removed_tk = sorted(before_tk - after_tk)
    added_ik = sorted(after_ik - before_ik)
    removed_ik = sorted(before_ik - after_ik)
    added_art = sorted(after_art - before_art, key=lambda e: (e.component, e.artifact, e.kind, e.value))
    removed_art = sorted(before_art - after_art, key=lambda e: (e.component, e.artifact, e.kind, e.value))

    has_changes = bool(added_tk or removed_tk or added_ik or removed_ik or added_art or removed_art)

    out: List[str] = ["### Gradle Verification Metadata Refresh Summary", ""]
    out.append(
        "- Strict config verified: `verify-metadata=true`, `verify-signatures=true`, `key-servers enabled=\"false\"`"
    )

    if not has_changes:
        out.append("- No checksum or key entries changed in `gradle/verification-metadata.xml`.")
        return "\n".join(out) + "\n", False

    out.append(
        f"- Summary: **+{len(added_art)} / -{len(removed_art)}** artifact verification entries, "
        f"**+{len(added_tk)} / -{len(removed_tk)}** trusted key scopes, "
        f"**+{len(added_ik)} / -{len(removed_ik)}** ignored keys."
    )
    out.append("")

    if added_tk:
        out.append("#### Added Trusted Keys")
        rows = [f"- `{kid}` -> `{scope}`" for kid, scope in added_tk]
        out.extend(_format_truncated(rows))
        out.append("")

    if removed_tk:
        out.append("#### Removed Trusted Keys")
        rows = [f"- `{kid}` -> `{scope}`" for kid, scope in removed_tk]
        out.extend(_format_truncated(rows))
        out.append("")

    if added_ik:
        out.append("#### Added Ignored Keys")
        rows = [f"- `{kid}` ({reason or 'no reason'})" for kid, reason in added_ik]
        out.extend(_format_truncated(rows))
        out.append("")

    if removed_ik:
        out.append("#### Removed Ignored Keys")
        rows = [f"- `{kid}` ({reason or 'no reason'})" for kid, reason in removed_ik]
        out.extend(_format_truncated(rows))
        out.append("")

    if added_art:
        out.append("#### Added / Updated Artifact Entries")
        rows = []
        for entry in added_art:
            reason_suffix = f" — _{entry.reason}_" if entry.reason else ""
            rows.append(
                f"- `{entry.component}` (`{entry.artifact}`): `{entry.kind}`=`{entry.value}`{reason_suffix}"
            )
        out.extend(_format_truncated(rows))
        out.append("")

    if removed_art:
        out.append("#### Removed Artifact Entries")
        rows = [
            f"- `{entry.component}` (`{entry.artifact}`): `{entry.kind}`=`{entry.value}`"
            for entry in removed_art
        ]
        out.extend(_format_truncated(rows))
        out.append("")

    out.append(
        "> Please review every new checksum and key above against upstream release artifacts before approving this PR."
    )
    return "\n".join(out) + "\n", True


def main(argv: List[str]) -> int:
    if len(argv) != 3:
        print(f"Usage: {argv[0]} <before-verification-metadata.xml> <after-verification-metadata.xml>", file=sys.stderr)
        return 2

    before_path = Path(argv[1])
    after_path = Path(argv[2])
    try:
        markdown, _ = summarize_diff(before_path, after_path)
    except Exception as exc:  # noqa: BLE001
        print(f"summarize_verification_diff error: {exc}", file=sys.stderr)
        return 1

    sys.stdout.write(markdown)
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv))
