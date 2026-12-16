#!/usr/bin/env python3
"""Deterministically export and optionally publish `import-build` and `tests-only` trees.

`import-build` contains only the minimal production Android/Gradle build files so the
resulting tree stays within the 999-file import-build limit.

`tests-only` contains isolated unit/instrumentation/benchmark/live tests, `:mockgrid`,
`core/src/testFixtures/`, and `test-vectors/`, plus a deterministic `SYNC_MANIFEST.json`
recording the exact source `main` commit SHA.
"""

from __future__ import annotations

import argparse
import json
import os
import shutil
import subprocess
import sys
import tempfile
from collections import Counter
from collections.abc import Sequence
from dataclasses import dataclass
from pathlib import Path

IMPORT_BUILD_BRANCH = "import-build"
TESTS_ONLY_BRANCH = "tests-only"
SYNC_MANIFEST_FILENAME = "SYNC_MANIFEST.json"
DEFAULT_MAX_IMPORT_FILES = 999

IMPORT_BUILD_DIR_PREFIXES: tuple[str, ...] = (
    "app/src/main/",
    "app/src/debug/",
    "core/src/main/",
    "gradle/",
)

IMPORT_BUILD_EXACT_FILES: frozenset[str] = frozenset(
    {
        "settings.gradle.kts",
        "build.gradle.kts",
        "gradle.properties",
        "gradlew",
        "gradlew.bat",
        "app/build.gradle.kts",
        "core/build.gradle.kts",
        "LICENSE",
        ".gitignore",
        ".gitattributes",
    }
)

TESTS_ONLY_DIR_PREFIXES: tuple[str, ...] = (
    "app/src/test/",
    "app/src/androidTest/",
    "app/src/benchmarkTest/",
    "core/src/test/",
    "core/src/testFixtures/",
    "core/src/liveTest/",
    "core/src/benchmarkTest/",
    "mockgrid/",
    "test-vectors/",
)

DEFAULT_AUTHOR_NAME = "github-actions[bot]"
DEFAULT_AUTHOR_EMAIL = "41898282+github-actions[bot]@users.noreply.github.com"


class ExportError(RuntimeError):
    """Raised when exporting or publishing sync branches fails."""


@dataclass(frozen=True)
class ExportResult:
    source_sha: str
    source_ref: str
    import_build_dir: Path
    tests_only_dir: Path
    import_build_files: tuple[str, ...]
    tests_only_files: tuple[str, ...]
    manifest_path: Path

    @property
    def import_build_count(self) -> int:
        return len(self.import_build_files)

    @property
    def tests_only_count(self) -> int:
        return len(self.tests_only_files)


def _run_git(
    args: Sequence[str],
    cwd: Path,
    env: dict[str, str] | None = None,
) -> subprocess.CompletedProcess[str]:
    return subprocess.run(
        ["git", *args],
        cwd=cwd,
        env=env,
        capture_output=True,
        text=True,
        check=False,
    )


def _normalize_rel_path(path: str) -> str:
    norm = path.replace("\\", "/")
    while norm.startswith("./"):
        norm = norm[2:]
    return norm.lstrip("/")


def is_import_build_path(rel_path: str) -> bool:
    norm = _normalize_rel_path(rel_path)
    return norm in IMPORT_BUILD_EXACT_FILES or norm.startswith(IMPORT_BUILD_DIR_PREFIXES)


def is_tests_only_path(rel_path: str) -> bool:
    norm = _normalize_rel_path(rel_path)
    return norm.startswith(TESTS_ONLY_DIR_PREFIXES)


def list_source_files(source_dir: Path) -> list[str]:
    """Return sorted POSIX relative file paths from git index (or filesystem fallback)."""
    in_git = _run_git(["rev-parse", "--is-inside-work-tree"], cwd=source_dir)
    if in_git.returncode == 0 and in_git.stdout.strip() == "true":
        proc = subprocess.run(
            ["git", "ls-files", "-z"],
            cwd=source_dir,
            capture_output=True,
            check=False,
        )
        if proc.returncode != 0:
            stderr = proc.stderr.decode("utf-8", errors="replace").strip()
            raise ExportError(f"git ls-files failed in '{source_dir}': {stderr}")
        entries = [
            _normalize_rel_path(raw.decode("utf-8"))
            for raw in proc.stdout.split(b"\x00")
            if raw
        ]
        return sorted(entries)

    files: list[str] = []
    for root, dirs, filenames in os.walk(source_dir):
        dirs[:] = sorted(d for d in dirs if d not in {".git", ".gradle", "build"})
        root_path = Path(root)
        for name in sorted(filenames):
            rel = (root_path / name).relative_to(source_dir).as_posix()
            files.append(_normalize_rel_path(rel))
    return sorted(files)


def resolve_source_sha(source_dir: Path, explicit_sha: str | None = None) -> str:
    if explicit_sha:
        sha = explicit_sha.strip()
        if not sha:
            raise ExportError("--source-sha must not be empty.")
        return sha
    proc = _run_git(["rev-parse", "HEAD"], cwd=source_dir)
    if proc.returncode != 0:
        raise ExportError(
            f"failed to resolve HEAD commit SHA in '{source_dir}': {proc.stderr.strip()}"
        )
    return proc.stdout.strip()


def directory_bucket(rel_path: str) -> str:
    norm = _normalize_rel_path(rel_path)
    parts = norm.split("/")
    if len(parts) == 1:
        return "<root>"
    if parts[0] in {"app", "core"} and len(parts) >= 3 and parts[1] == "src":
        return "/".join(parts[:3]) + "/"
    if len(parts) >= 2:
        return parts[0] + "/"
    return "<root>"


def count_files_by_directory(paths: Sequence[str]) -> list[tuple[str, int]]:
    counts: Counter[str] = Counter(directory_bucket(p) for p in paths)
    return sorted(counts.items(), key=lambda item: (-item[1], item[0]))


def format_directory_counts(paths: Sequence[str]) -> str:
    lines = [f"  {bucket}: {count}" for bucket, count in count_files_by_directory(paths)]
    return "\n".join(lines) if lines else "  (empty)"


def _copy_selected_files(source_dir: Path, dest_dir: Path, rel_paths: Sequence[str]) -> None:
    if dest_dir.exists():
        shutil.rmtree(dest_dir)
    dest_dir.mkdir(parents=True, exist_ok=True)

    for rel in rel_paths:
        src = source_dir / rel
        if not src.exists() and not src.is_symlink():
            raise ExportError(f"tracked allowlisted file is missing on disk: {rel}")
        dst = dest_dir / rel
        dst.parent.mkdir(parents=True, exist_ok=True)
        if src.is_symlink():
            os.symlink(os.readlink(src), dst)
        else:
            shutil.copy2(src, dst)


def export_sync_trees(
    source_dir: Path,
    output_dir: Path,
    max_import_files: int = DEFAULT_MAX_IMPORT_FILES,
    source_sha: str | None = None,
    source_ref: str = "refs/heads/main",
) -> ExportResult:
    if max_import_files < 1:
        raise ExportError("--max-import-files must be a positive integer.")

    resolved_source = source_dir.resolve()
    resolved_output = output_dir.resolve()
    if resolved_output == resolved_source:
        raise ExportError("--output-dir must be distinct from --source-dir.")

    sha = resolve_source_sha(resolved_source, explicit_sha=source_sha)
    all_files = list_source_files(resolved_source)

    import_files = sorted(f for f in all_files if is_import_build_path(f))
    tests_files = sorted(f for f in all_files if is_tests_only_path(f))

    if len(import_files) > max_import_files:
        breakdown = format_directory_counts(import_files)
        raise ExportError(
            f"{IMPORT_BUILD_BRANCH} file budget exceeded: {len(import_files)} files > "
            f"limit {max_import_files} (over by {len(import_files) - max_import_files}).\n"
            f"Per-directory file counts:\n{breakdown}"
        )

    import_dir = resolved_output / IMPORT_BUILD_BRANCH
    tests_dir = resolved_output / TESTS_ONLY_BRANCH

    _copy_selected_files(resolved_source, import_dir, import_files)
    _copy_selected_files(resolved_source, tests_dir, tests_files)

    manifest_payload = {
        "schema_version": 1,
        "branch": TESTS_ONLY_BRANCH,
        "source_ref": source_ref,
        "source_sha": sha,
        "import_build_file_count": len(import_files),
        "tests_only_file_count": len(tests_files),
        "tests_only_total_files": len(tests_files) + 1,
        "included_prefixes": list(TESTS_ONLY_DIR_PREFIXES),
    }
    manifest_path = tests_dir / SYNC_MANIFEST_FILENAME
    manifest_path.write_text(
        json.dumps(manifest_payload, indent=2, sort_keys=True) + "\n",
        encoding="utf-8",
    )

    return ExportResult(
        source_sha=sha,
        source_ref=source_ref,
        import_build_dir=import_dir,
        tests_only_dir=tests_dir,
        import_build_files=tuple(import_files),
        tests_only_files=tuple(tests_files),
        manifest_path=manifest_path,
    )


def _count_files_in_dir(root_dir: Path) -> list[str]:
    found: list[str] = []
    for root, dirs, filenames in os.walk(root_dir):
        dirs[:] = sorted(d for d in dirs if d != ".git")
        root_path = Path(root)
        for name in sorted(filenames):
            found.append((root_path / name).relative_to(root_dir).as_posix())
    return sorted(found)


def _build_tree_from_dir(repo_dir: Path, work_tree: Path) -> str:
    git_dir_proc = _run_git(["rev-parse", "--absolute-git-dir"], cwd=repo_dir)
    if git_dir_proc.returncode != 0:
        raise ExportError(f"failed to locate git dir in '{repo_dir}': {git_dir_proc.stderr.strip()}")
    git_dir = git_dir_proc.stdout.strip()

    with tempfile.TemporaryDirectory(prefix="sync-index-") as tmpdir:
        index_path = Path(tmpdir) / "index"
        env = os.environ.copy()
        env["GIT_INDEX_FILE"] = str(index_path)

        add_proc = _run_git(
            ["--git-dir", git_dir, "--work-tree", str(work_tree), "add", "-A", "-f"],
            cwd=repo_dir,
            env=env,
        )
        if add_proc.returncode != 0:
            raise ExportError(f"git add failed for '{work_tree}': {add_proc.stderr.strip()}")

        tree_proc = _run_git(["--git-dir", git_dir, "write-tree"], cwd=repo_dir, env=env)
        if tree_proc.returncode != 0:
            raise ExportError(f"git write-tree failed for '{work_tree}': {tree_proc.stderr.strip()}")
        return tree_proc.stdout.strip()


def publish_staged_branches(
    repo_dir: Path,
    staging_dir: Path,
    remote: str = "origin",
    source_sha: str | None = None,
    max_import_files: int = DEFAULT_MAX_IMPORT_FILES,
    dry_run: bool = False,
) -> dict[str, str | None]:
    """Commit staged `import-build` and `tests-only` trees and push atomically.

    Returns a mapping ``{branch: new_commit_sha_or_None_if_unchanged}``.
    """
    resolved_repo = repo_dir.resolve()
    resolved_staging = staging_dir.resolve()
    sha = resolve_source_sha(resolved_repo, explicit_sha=source_sha)

    import_dir = resolved_staging / IMPORT_BUILD_BRANCH
    tests_dir = resolved_staging / TESTS_ONLY_BRANCH
    for branch_name, branch_dir in (
        (IMPORT_BUILD_BRANCH, import_dir),
        (TESTS_ONLY_BRANCH, tests_dir),
    ):
        if not branch_dir.is_dir():
            raise ExportError(f"staged directory for '{branch_name}' not found: {branch_dir}")

    staged_import_files = _count_files_in_dir(import_dir)
    if len(staged_import_files) > max_import_files:
        breakdown = format_directory_counts(staged_import_files)
        raise ExportError(
            f"staged {IMPORT_BUILD_BRANCH} file budget exceeded: {len(staged_import_files)} > "
            f"{max_import_files}.\nPer-directory file counts:\n{breakdown}"
        )

    author_name = os.environ.get("GIT_AUTHOR_NAME", DEFAULT_AUTHOR_NAME)
    author_email = os.environ.get("GIT_AUTHOR_EMAIL", DEFAULT_AUTHOR_EMAIL)
    commit_env = os.environ.copy()
    commit_env.update(
        {
            "GIT_AUTHOR_NAME": author_name,
            "GIT_AUTHOR_EMAIL": author_email,
            "GIT_COMMITTER_NAME": author_name,
            "GIT_COMMITTER_EMAIL": author_email,
        }
    )

    updates: dict[str, str | None] = {}
    push_refspecs: list[str] = []

    for branch_name, branch_dir in (
        (IMPORT_BUILD_BRANCH, import_dir),
        (TESTS_ONLY_BRANCH, tests_dir),
    ):
        remote_ref = f"refs/remotes/{remote}/{branch_name}"
        fetch_proc = _run_git(
            ["fetch", "--no-tags", "--depth=1", remote, f"refs/heads/{branch_name}:{remote_ref}"],
            cwd=resolved_repo,
        )
        parent_sha: str | None = None
        if fetch_proc.returncode == 0:
            rev_proc = _run_git(["rev-parse", "--verify", remote_ref], cwd=resolved_repo)
            if rev_proc.returncode == 0:
                parent_sha = rev_proc.stdout.strip()

        tree_sha = _build_tree_from_dir(resolved_repo, branch_dir)

        if parent_sha is not None:
            parent_tree_proc = _run_git(["rev-parse", f"{parent_sha}^{{tree}}"], cwd=resolved_repo)
            if parent_tree_proc.returncode == 0 and parent_tree_proc.stdout.strip() == tree_sha:
                updates[branch_name] = None
                continue

        commit_args = ["commit-tree", tree_sha]
        if parent_sha is not None:
            commit_args.extend(["-p", parent_sha])
        commit_args.extend(["-m", f"Sync {branch_name} from main ({sha[:12]})\n\nSource-Commit: {sha}"])

        commit_proc = _run_git(commit_args, cwd=resolved_repo, env=commit_env)
        if commit_proc.returncode != 0:
            raise ExportError(
                f"git commit-tree failed for '{branch_name}': {commit_proc.stderr.strip()}"
            )
        new_sha = commit_proc.stdout.strip()
        updates[branch_name] = new_sha
        push_refspecs.append(f"{new_sha}:refs/heads/{branch_name}")

    if push_refspecs and not dry_run:
        push_proc = _run_git(["push", "--atomic", remote, *push_refspecs], cwd=resolved_repo)
        if push_proc.returncode != 0:
            raise ExportError(
                f"atomic git push to '{remote}' failed: {push_proc.stderr.strip()}"
            )

    return updates


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        prog="export_sync_branches",
        description=(
            "Export minimal `import-build` (<=999 files) and `tests-only` staging trees "
            "from the repository, and optionally publish them atomically to a git remote."
        ),
    )
    parser.add_argument(
        "--source-dir",
        type=Path,
        default=Path.cwd(),
        help="Path to the source repository (default: current working directory).",
    )
    parser.add_argument(
        "--output-dir",
        type=Path,
        default=None,
        help="Directory where `import-build/` and `tests-only/` staging trees will be written.",
    )
    parser.add_argument(
        "--publish-from-staging",
        type=Path,
        default=None,
        help=(
            "Create commits from an already-verified staging directory containing "
            "`import-build/` and `tests-only/` and push them atomically to --remote."
        ),
    )
    parser.add_argument(
        "--remote",
        default="origin",
        help="Git remote name for --publish-from-staging (default: origin).",
    )
    parser.add_argument(
        "--max-import-files",
        type=int,
        default=DEFAULT_MAX_IMPORT_FILES,
        help=f"Maximum allowed file count in `{IMPORT_BUILD_BRANCH}` (default: {DEFAULT_MAX_IMPORT_FILES}).",
    )
    parser.add_argument(
        "--source-sha",
        default=None,
        help="Override source commit SHA recorded in SYNC_MANIFEST.json and commit messages.",
    )
    parser.add_argument(
        "--source-ref",
        default="refs/heads/main",
        help="Source ref recorded in SYNC_MANIFEST.json (default: refs/heads/main).",
    )
    parser.add_argument(
        "--dry-run",
        action="store_true",
        help="With --publish-from-staging, create commits locally without pushing to --remote.",
    )
    return parser


def main(argv: Sequence[str] | None = None) -> int:
    parser = build_parser()
    args = parser.parse_args(argv)

    if args.output_dir is None and args.publish_from_staging is None:
        parser.error("either --output-dir or --publish-from-staging must be specified.")

    try:
        if args.output_dir is not None:
            result = export_sync_trees(
                source_dir=args.source_dir,
                output_dir=args.output_dir,
                max_import_files=args.max_import_files,
                source_sha=args.source_sha,
                source_ref=args.source_ref,
            )
            headroom = args.max_import_files - result.import_build_count
            print(
                f"[export_sync_branches] Exported {IMPORT_BUILD_BRANCH}: "
                f"{result.import_build_count}/{args.max_import_files} files "
                f"({headroom} headroom) -> {result.import_build_dir}"
            )
            print("  Per-directory breakdown (import-build):")
            print(format_directory_counts(result.import_build_files))
            print(
                f"[export_sync_branches] Exported {TESTS_ONLY_BRANCH}: "
                f"{result.tests_only_count} files + {SYNC_MANIFEST_FILENAME} "
                f"(source_sha={result.source_sha}) -> {result.tests_only_dir}"
            )
            print("  Per-directory breakdown (tests-only):")
            print(format_directory_counts(result.tests_only_files))

        if args.publish_from_staging is not None:
            updates = publish_staged_branches(
                repo_dir=args.source_dir,
                staging_dir=args.publish_from_staging,
                remote=args.remote,
                source_sha=args.source_sha,
                max_import_files=args.max_import_files,
                dry_run=args.dry_run,
            )
            action = "Prepared (dry-run)" if args.dry_run else "Published"
            for branch_name, new_sha in updates.items():
                if new_sha is None:
                    print(f"[export_sync_branches] {branch_name}: unchanged; skipped push.")
                else:
                    print(f"[export_sync_branches] {action} {branch_name} -> {new_sha}")
    except ExportError as exc:
        print(f"export_sync_branches error: {exc}", file=sys.stderr)
        return 1

    return 0


if __name__ == "__main__":
    raise SystemExit(main())
