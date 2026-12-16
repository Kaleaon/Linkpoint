#!/usr/bin/env python3
"""Shared sensitive-path policy loader and CODEOWNERS-style glob matcher for CI.

Loads and validates ``.github/sensitive-paths.json`` using only the Python standard
library so both ``tools/ci/detect_ci_changes.py`` and ``tools/ci/audit_open_prs.py``
enforce one authoritative policy with zero external dependencies.
"""

from __future__ import annotations

import json
import re
from collections.abc import Iterable
from functools import lru_cache
from pathlib import Path

REQUIRED_SENSITIVE_CATEGORIES: tuple[str, ...] = (
    "core_protocol",
    "filament_rendering",
    "security",
)

DEFAULT_POLICY_REL_PATH = Path(".github") / "sensitive-paths.json"


def normalize_repo_path(path: str) -> str:
    """Normalize a repository-relative path for policy/glob matching."""
    normalized = path.strip().replace("\\", "/")
    while normalized.startswith("./"):
        normalized = normalized[2:]
    return normalized.lstrip("/")


_normalize_repo_path = normalize_repo_path


def resolve_policy_path(
    repo_root: str | Path = ".",
    policy_path: str | Path | None = None,
) -> Path:
    """Resolve the sensitive-paths.json policy path."""
    if policy_path is not None:
        return Path(policy_path)
    repo_candidate = Path(repo_root) / DEFAULT_POLICY_REL_PATH
    if repo_candidate.is_file():
        return repo_candidate
    return Path(__file__).resolve().parents[2] / DEFAULT_POLICY_REL_PATH


_resolve_policy_path = resolve_policy_path


def _normalize_owner(owner: str) -> str:
    return owner.strip().lstrip("@").lower()


def load_sensitive_path_policy(
    repo_root: str | Path = ".",
    policy_path: str | Path | None = None,
) -> dict[str, list[str]]:
    """Load category -> path patterns mapping from .github/sensitive-paths.json."""
    candidate = resolve_policy_path(repo_root=repo_root, policy_path=policy_path)

    raw = json.loads(candidate.read_text(encoding="utf-8"))
    if not isinstance(raw, dict):
        raise ValueError("sensitive-paths policy must be a JSON object")
    categories = raw.get("categories")
    if not isinstance(categories, dict) or not categories:
        raise ValueError("sensitive-paths policy must define a non-empty 'categories' object")

    policy: dict[str, list[str]] = {}
    for category, cfg in categories.items():
        if not isinstance(category, str) or not category.strip():
            raise ValueError(f"invalid sensitive category name: {category!r}")
        if not isinstance(cfg, dict):
            raise ValueError(f"sensitive category {category!r} must be an object")
        paths = cfg.get("paths")
        if not isinstance(paths, list) or not paths or not all(isinstance(p, str) and p.strip() for p in paths):
            raise ValueError(f"sensitive category {category!r} must define a non-empty list of path strings")
        policy[category] = [p.strip() for p in paths]

    missing = [cat for cat in REQUIRED_SENSITIVE_CATEGORIES if cat not in policy]
    if missing:
        raise ValueError(f"sensitive-paths policy missing required categories: {', '.join(missing)}")

    return policy


def load_sensitive_path_owners(
    repo_root: str | Path = ".",
    policy_path: str | Path | None = None,
) -> tuple[set[str], dict[str, set[str]]]:
    """Load (default_owners, category -> owners) normalized lowercase handles from .github/sensitive-paths.json."""
    candidate = resolve_policy_path(repo_root=repo_root, policy_path=policy_path)

    raw = json.loads(candidate.read_text(encoding="utf-8"))
    if not isinstance(raw, dict):
        raise ValueError("sensitive-paths policy must be a JSON object")

    raw_default_owners = raw.get("default_owners")
    if not isinstance(raw_default_owners, list) or not raw_default_owners:
        raise ValueError("sensitive-paths policy must define a non-empty 'default_owners' list")
    default_owners = {
        _normalize_owner(owner)
        for owner in raw_default_owners
        if isinstance(owner, str) and _normalize_owner(owner)
    }
    if not default_owners:
        raise ValueError("sensitive-paths policy 'default_owners' contains no valid owner handles")

    categories = raw.get("categories")
    if not isinstance(categories, dict) or not categories:
        raise ValueError("sensitive-paths policy must define a non-empty 'categories' object")

    category_owners: dict[str, set[str]] = {}
    for category, cfg in categories.items():
        if not isinstance(category, str) or not category.strip():
            raise ValueError(f"invalid sensitive category name: {category!r}")
        if not isinstance(cfg, dict):
            raise ValueError(f"sensitive category {category!r} must be an object")
        raw_owners = cfg.get("owners")
        if isinstance(raw_owners, list) and raw_owners:
            owners = {
                _normalize_owner(owner)
                for owner in raw_owners
                if isinstance(owner, str) and _normalize_owner(owner)
            }
            category_owners[category] = owners or set(default_owners)
        else:
            category_owners[category] = set(default_owners)

    return default_owners, category_owners


def _segment_glob_to_regex(segment: str) -> str:
    """Translate a single path-segment glob (no '/') into a regex without crossing '/'."""
    out: list[str] = []
    i = 0
    n = len(segment)
    while i < n:
        ch = segment[i]
        if ch == "*":
            out.append("[^/]*")
            i += 1
        elif ch == "?":
            out.append("[^/]")
            i += 1
        elif ch == "[":
            j = i + 1
            if j < n and segment[j] in ("!", "^"):
                j += 1
            if j < n and segment[j] == "]":
                j += 1
            while j < n and segment[j] != "]":
                j += 1
            if j >= n:
                out.append(re.escape(ch))
                i += 1
            else:
                stuff = segment[i + 1 : j].replace("\\", "\\\\")
                if stuff.startswith(("!", "^")):
                    out.append(f"[^/{stuff[1:]}]")
                else:
                    out.append(f"(?!/)[{stuff}]")
                i = j + 1
        else:
            out.append(re.escape(ch))
            i += 1
    return "".join(out)


@lru_cache(maxsize=256)
def _compile_glob_pattern(norm_pattern: str) -> re.Pattern[str]:
    """Compile a normalized CODEOWNERS/gitignore-style repo-relative glob into a regex."""
    is_dir = norm_pattern.endswith("/")
    core = norm_pattern.rstrip("/")
    raw_segments = [seg for seg in core.split("/") if seg]
    segments: list[str] = []
    for seg in raw_segments:
        if seg == "**" and segments and segments[-1] == "**":
            continue
        segments.append(seg)

    parts: list[str] = ["^"]
    for idx, seg in enumerate(segments):
        if seg == "**":
            if idx == 0 and len(segments) == 1:
                parts.append(".+")
            elif idx == 0:
                parts.append("(?:.+/)?")
            elif idx == len(segments) - 1:
                parts.append("/.+")
            else:
                parts.append("/(?:.+/)?")
        else:
            if idx > 0 and segments[idx - 1] != "**":
                parts.append("/")
            parts.append(_segment_glob_to_regex(seg))

    if is_dir and segments[-1] != "**":
        parts.append("/.+")
    parts.append("$")
    return re.compile("".join(parts))


def path_matches_pattern(path: str, pattern: str) -> bool:
    """Match a repo-relative file path against a .github/sensitive-paths.json pattern."""
    norm_path = normalize_repo_path(path)
    norm_pattern = pattern.strip().replace("\\", "/")
    while norm_pattern.startswith("./"):
        norm_pattern = norm_pattern[2:]
    norm_pattern = norm_pattern.lstrip("/")
    if not norm_path or not norm_pattern or not norm_pattern.rstrip("/"):
        return False
    return bool(_compile_glob_pattern(norm_pattern).match(norm_path))


def path_matches_policy(path: str, policy: dict[str, list[str]]) -> bool:
    """Return True if path matches any pattern in the loaded sensitive-path policy."""
    norm_path = normalize_repo_path(path)
    if not norm_path:
        return False
    return any(
        path_matches_pattern(norm_path, pattern)
        for patterns in policy.values()
        for pattern in patterns
    )


def find_sensitive_paths(
    changed_files: Iterable[str],
    policy: dict[str, list[str]],
) -> tuple[str, ...]:
    """Return sorted unique normalized paths matching any pattern in policy."""
    matches = {
        normalize_repo_path(path)
        for path in changed_files
        if path_matches_policy(path, policy)
    }
    return tuple(sorted(matches))


def classify_sensitive_paths(
    changed_files: Iterable[str] | None,
    policy: dict[str, list[str]] | None = None,
    repo_root: str | Path = ".",
    policy_path: str | Path | None = None,
) -> dict[str, object]:
    """Classify changed files against .github/sensitive-paths.json (fail-closed on errors)."""
    if changed_files is None:
        return {
            "sensitive": True,
            "sensitive_categories": ["diff_unavailable"],
            "automerge_eligible": False,
        }

    files = [normalize_repo_path(path) for path in changed_files if path and path.strip()]
    if not files:
        return {
            "sensitive": True,
            "sensitive_categories": ["diff_unavailable"],
            "automerge_eligible": False,
        }

    if policy is None:
        try:
            policy = load_sensitive_path_policy(repo_root=repo_root, policy_path=policy_path)
        except Exception:
            return {
                "sensitive": True,
                "sensitive_categories": ["policy_unavailable"],
                "automerge_eligible": False,
            }

    matched_categories: set[str] = set()
    for file_path in files:
        for category, patterns in policy.items():
            if any(path_matches_pattern(file_path, pattern) for pattern in patterns):
                matched_categories.add(category)

    categories_sorted = sorted(matched_categories)
    is_sensitive = bool(categories_sorted)
    return {
        "sensitive": is_sensitive,
        "sensitive_categories": categories_sorted,
        "automerge_eligible": not is_sensitive,
    }
