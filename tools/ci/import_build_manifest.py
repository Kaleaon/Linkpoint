#!/usr/bin/env python3
"""Canonical allowlist and file-selection manifest for the minimal `import-build` tree.

Shared single source of truth used by:
  - `tools/ci/check_import_build_budget.py`
  - `tools/ci/export_sync_branches.py`
so the file-budget guardrail and the `import-build` exporter cannot drift.
"""

from __future__ import annotations

import argparse
from collections.abc import Sequence
import os
from pathlib import Path
import subprocess
import sys

IMPORT_BUILD_PREFIXES: tuple[str, ...] = (
    "app/src/main/",
    "app/src/debug/",
    "core/src/main/",
    "gradle/",
    "materials/",
)

IMPORT_BUILD_EXACT_FILES: frozenset[str] = frozenset(
    {
        ".gitattributes",
        ".gitignore",
        "LICENSE",
        "app/build.gradle.kts",
        "build.gradle.kts",
        "compose_stability.conf",
        "core/build.gradle.kts",
        "gradle.properties",
        "gradlew",
        "gradlew.bat",
        "settings.gradle.kts",
        "tools/ci/filament_matc.sha256",
        "tools/ci/setup_filament_matc.sh",
        "tools/compile_materials.sh",
    }
)

IMPORT_BUILD_EXCLUDED_PREFIXES: tuple[str, ...] = (
    "app/src/main/design-tokens/",
)

IMPORT_BUILD_EXCLUDED_EXACT_FILES: frozenset[str] = frozenset(
    {
        "materials/README.md",
    }
)

_IGNORED_FS_DIRS: frozenset[str] = frozenset({".git", ".gradle", "__pycache__", "build"})


def normalize_rel_path(path: str) -> str:
    """Normalize a repository-relative path to POSIX separators without leading ./ or /."""
    normalized = path.replace("\\", "/")
    while normalized.startswith("./") or normalized.startswith("/"):
        if normalized.startswith("./"):
            normalized = normalized[2:]
        else:
            normalized = normalized[1:]
    return normalized


def is_import_build_path(rel_path: str) -> bool:
    """Return True if rel_path belongs to the canonical minimal import-build file set."""
    normalized = normalize_rel_path(rel_path)
    if normalized in IMPORT_BUILD_EXCLUDED_EXACT_FILES:
        return False
    if normalized.startswith(IMPORT_BUILD_EXCLUDED_PREFIXES):
        return False
    if normalized in IMPORT_BUILD_EXACT_FILES:
        return True
    return normalized.startswith(IMPORT_BUILD_PREFIXES)


def _is_git_repo_root(repo_root: Path) -> bool:
    """Return True iff repo_root itself is the top-level of a Git working tree."""
    proc = subprocess.run(
        ["git", "rev-parse", "--show-toplevel"],
        cwd=repo_root,
        capture_output=True,
        text=True,
        check=False,
    )
    if proc.returncode != 0:
        return False
    toplevel = proc.stdout.strip()
    if not toplevel:
        return False
    try:
        return Path(toplevel).resolve() == repo_root.resolve()
    except OSError:
        return False


def _enumerate_git_index_paths(repo_root: Path) -> list[str]:
    """Return sorted unique tracked and staged repo-relative paths from the Git index."""
    proc = subprocess.run(
        ["git", "ls-files", "-z"],
        cwd=repo_root,
        capture_output=True,
        check=False,
    )
    if proc.returncode != 0:
        stderr = proc.stderr.decode("utf-8", errors="replace").strip()
        raise RuntimeError(f"git ls-files failed (exit {proc.returncode}): {stderr}")
    raw_entries = proc.stdout.split(b"\0")
    paths = {
        normalize_rel_path(entry.decode("utf-8", errors="surrogateescape"))
        for entry in raw_entries
        if entry
    }
    return sorted(paths)


def _enumerate_git_ref_paths(repo_root: Path, git_ref: str) -> list[str]:
    """Return sorted unique repo-relative paths from a Git tree/commit reference."""
    proc = subprocess.run(
        ["git", "ls-tree", "-r", "-z", "--name-only", git_ref],
        cwd=repo_root,
        capture_output=True,
        check=False,
    )
    if proc.returncode != 0:
        stderr = proc.stderr.decode("utf-8", errors="replace").strip()
        raise RuntimeError(
            f"git ls-tree failed for ref '{git_ref}' (exit {proc.returncode}): {stderr}"
        )
    raw_entries = proc.stdout.split(b"\0")
    paths = {
        normalize_rel_path(entry.decode("utf-8", errors="surrogateescape"))
        for entry in raw_entries
        if entry
    }
    return sorted(paths)


def _enumerate_filesystem_paths(repo_root: Path) -> list[str]:
    """Fallback filesystem enumeration for non-Git directory trees/fixtures."""
    paths: set[str] = set()
    for rel_file in IMPORT_BUILD_EXACT_FILES:
        candidate = repo_root / rel_file
        if candidate.is_file() or (candidate.is_symlink() and not candidate.is_dir()):
            paths.add(rel_file)

    for prefix in IMPORT_BUILD_PREFIXES:
        prefix_dir = repo_root / prefix.rstrip("/")
        if not prefix_dir.is_dir():
            continue
        visited_dirs: set[tuple[int, int]] = set()
        for dirpath, dirnames, filenames in os.walk(prefix_dir, followlinks=True):
            try:
                dir_stat = os.stat(dirpath)
            except OSError:
                dirnames[:] = []
                continue
            dir_key = (dir_stat.st_dev, dir_stat.st_ino)
            if dir_key in visited_dirs:
                dirnames[:] = []
                continue
            visited_dirs.add(dir_key)
            dirnames[:] = sorted(d for d in dirnames if d not in _IGNORED_FS_DIRS)
            dir_path = Path(dirpath)
            for filename in sorted(filenames):
                file_path = dir_path / filename
                if file_path.is_file() or (file_path.is_symlink() and not file_path.is_dir()):
                    rel = file_path.relative_to(repo_root).as_posix()
                    paths.add(normalize_rel_path(rel))

    return sorted(paths)


def enumerate_import_build_files(
    repo_root: Path,
    *,
    git_ref: str | None = None,
) -> list[str]:
    """Enumerate all canonical minimal import-build files in repo_root (or at git_ref)."""
    resolved_root = repo_root.resolve()
    if git_ref is not None:
        all_paths = _enumerate_git_ref_paths(resolved_root, git_ref)
    elif _is_git_repo_root(resolved_root):
        all_paths = _enumerate_git_index_paths(resolved_root)
    else:
        all_paths = _enumerate_filesystem_paths(resolved_root)
    return sorted(p for p in all_paths if is_import_build_path(p))


def main(argv: Sequence[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        prog="import_build_manifest",
        description="Emit canonical sorted repo-relative paths belonging to the import-build tree.",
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
        help="Optional Git ref/commit to enumerate via git ls-tree instead of the working index.",
    )
    parser.add_argument(
        "--print0",
        action="store_true",
        help="Delimit output paths with NUL bytes instead of newlines.",
    )
    args = parser.parse_args(argv)

    try:
        files = enumerate_import_build_files(args.repo_root, git_ref=args.git_ref)
    except RuntimeError as exc:
        print(f"import_build_manifest error: {exc}", file=sys.stderr)
        return 1

    terminator = "\0" if args.print0 else "\n"
    for rel_path in files:
        sys.stdout.write(f"{rel_path}{terminator}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
