#!/usr/bin/env python3
"""Deterministically export and optionally publish `import-build` and `tests-only` trees.

`import-build` contains only the minimal production Android/Gradle build files so the
resulting tree stays within the 999-file import-build limit.

`tests-only` contains isolated unit/instrumentation/benchmark/live tests, `:mockgrid`,
`core/src/testFixtures/`, `test-vectors/`, `tools/opensim/`, and `tools/j2k/`, plus a
deterministic `SYNC_MANIFEST.json` recording the exact source `main` commit SHA.
"""

from __future__ import annotations

import argparse
import json
import os
import re
import shutil
import stat
import subprocess
import sys
import tempfile
import time
from collections import Counter
from collections.abc import Sequence
from dataclasses import dataclass
from pathlib import Path

_CI_DIR = str(Path(__file__).resolve().parent)
if _CI_DIR not in sys.path:
    sys.path.insert(0, _CI_DIR)

from import_build_manifest import (  # noqa: E402
    IMPORT_BUILD_EXACT_FILES,
    IMPORT_BUILD_PREFIXES,
    enumerate_import_build_files,
    is_import_build_path,
    normalize_rel_path as _normalize_rel_path,
)

IMPORT_BUILD_BRANCH = "import-build"
TESTS_ONLY_BRANCH = "tests-only"
SYNC_MANIFEST_FILENAME = "SYNC_MANIFEST.json"
DEFAULT_MAX_IMPORT_FILES = 999
IMPORT_BUILD_GRADLE_XMX = "-Xmx2560m"
_GRADLE_JVMARGS_LINE_RE = re.compile(r"^(org\.gradle\.jvmargs\s*=\s*)(.*)$")
_XMX_FLAG_RE = re.compile(r"-Xmx\d+[kKmMgG]\b")
EXTERNAL_TESTS_REPO_ENV = "LINKPOINT_TESTS_REPO"
EXTERNAL_TESTS_TOKEN_ENV = "TESTS_REPO_TOKEN"
EXTERNAL_TESTS_BRANCH = "main"

IMPORT_BUILD_DIR_PREFIXES: tuple[str, ...] = IMPORT_BUILD_PREFIXES

REQUIRED_IMPORT_BUILD_FILES: tuple[str, ...] = (
    "settings.gradle.kts",
    "build.gradle.kts",
    "compose_stability.conf",
    "gradle.properties",
    "gradle/libs.versions.toml",
    "gradlew",
    "core/build.gradle.kts",
    "app/build.gradle.kts",
    "tools/compile_materials.sh",
    "tools/ci/filament_matc.sha256",
)

TESTS_ONLY_DIR_PREFIXES: tuple[str, ...] = (
    "app/src/test/",
    "app/src/androidTest/",
    "app/src/benchmarkTest/",
    "core/src/test/",
    "core/src/testFixtures/",
    "core/src/liveTest/",
    "core/src/benchmarkTest/",
    "core/src/settingsTest/",
    "wear/src/test/",
    "wear/src/androidTest/",
    "mockgrid/",
    "test-vectors/",
    "tools/opensim/",
    "tools/j2k/",
)

DEFAULT_AUTHOR_NAME = "github-actions[bot]"
DEFAULT_AUTHOR_EMAIL = "41898282+github-actions[bot]@users.noreply.github.com"
DEFAULT_REMOTE_GIT_MAX_ATTEMPTS = 3
DEFAULT_REMOTE_GIT_INITIAL_BACKOFF_SECONDS = 2.0

_NON_TRANSIENT_GIT_ERROR_PATTERNS: tuple[re.Pattern[str], ...] = (
    re.compile(r"couldn't find remote ref", re.IGNORECASE),
    re.compile(r"remote ref does not exist", re.IGNORECASE),
    re.compile(r"authentication failed", re.IGNORECASE),
    re.compile(r"could not read (?:username|password)", re.IGNORECASE),
    re.compile(r"permission to .+ denied", re.IGNORECASE),
    re.compile(r"non-fast-forward", re.IGNORECASE),
    re.compile(r"\[\s*rejected\s*\]", re.IGNORECASE),
    re.compile(r"returned error:\s*4\d\d\b", re.IGNORECASE),
    re.compile(r"\bhttp(?:/\d(?:\.\d)?)?\s+4\d\d\b", re.IGNORECASE),
    re.compile(r"repository not found", re.IGNORECASE),
)

_TRANSIENT_GIT_ERROR_PATTERNS: tuple[re.Pattern[str], ...] = (
    re.compile(r"\b(?:connection|operation|fetch|ssl\s+connection)?\s*timed?\s*out\b", re.IGNORECASE),
    re.compile(r"\bfailed to connect to\b", re.IGNORECASE),
    re.compile(r"\bcould not connect to server\b", re.IGNORECASE),
    re.compile(r"\bconnection refused\b", re.IGNORECASE),
    re.compile(r"\bconnection reset(?:\s+by peer)?\b", re.IGNORECASE),
    re.compile(r"\bconnection closed\b", re.IGNORECASE),
    re.compile(r"\bremote end hung up unexpectedly\b", re.IGNORECASE),
    re.compile(r"\bearly eof\b", re.IGNORECASE),
    re.compile(r"\bunexpected disconnect\b", re.IGNORECASE),
    re.compile(r"\bbroken pipe\b", re.IGNORECASE),
    re.compile(r"\bnetwork is unreachable\b", re.IGNORECASE),
    re.compile(r"\bno route to host\b", re.IGNORECASE),
    re.compile(r"\bcould not resolve host(?:name)?\b", re.IGNORECASE),
    re.compile(r"\btemporary failure in name resolution\b", re.IGNORECASE),
    re.compile(r"\bname or service not known\b", re.IGNORECASE),
    re.compile(r"\bservice(?: temporarily)? unavailable\b", re.IGNORECASE),
    re.compile(r"\btemporarily unavailable\b", re.IGNORECASE),
    re.compile(r"\binternal server error\b", re.IGNORECASE),
    re.compile(r"\bbad gateway\b", re.IGNORECASE),
    re.compile(r"\bgateway timeout\b", re.IGNORECASE),
    re.compile(r"\breturned error:\s*5\d\d\b", re.IGNORECASE),
    re.compile(r"\bhttp(?:/\d(?:\.\d)?)?\s+5\d\d\b", re.IGNORECASE),
    re.compile(r"\brpc failed;\s*(?:curl\b|http\s+5\d\d\b)", re.IGNORECASE),
    re.compile(r"\b(?:gnutls|openssl)\b.*(?:reset|eof|timeout|handshake|recv error)", re.IGNORECASE),
)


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


def _is_transient_git_error(stderr: str) -> bool:
    """Return True if git stderr indicates a retryable transient transport or HTTP 5xx error."""
    if not stderr or not stderr.strip():
        return False
    if any(pattern.search(stderr) for pattern in _NON_TRANSIENT_GIT_ERROR_PATTERNS):
        return False
    return any(pattern.search(stderr) for pattern in _TRANSIENT_GIT_ERROR_PATTERNS)


def _run_git_with_retry(
    args: Sequence[str],
    cwd: Path,
    env: dict[str, str] | None = None,
    *,
    max_attempts: int = DEFAULT_REMOTE_GIT_MAX_ATTEMPTS,
    initial_backoff_seconds: float = DEFAULT_REMOTE_GIT_INITIAL_BACKOFF_SECONDS,
    secret: str | None = None,
    operation: str | None = None,
) -> subprocess.CompletedProcess[str]:
    """Run a remote git command via `_run_git` with bounded exponential backoff on transient errors."""
    attempts = max(1, max_attempts)
    op_label = operation or (f"git {args[0]}" if args else "git")
    last_proc: subprocess.CompletedProcess[str] | None = None

    for attempt in range(1, attempts + 1):
        proc = _run_git(args, cwd=cwd, env=env)
        last_proc = proc
        if proc.returncode == 0:
            return proc
        stderr_text = proc.stderr or ""
        if attempt >= attempts or not _is_transient_git_error(stderr_text):
            return proc
        delay = initial_backoff_seconds * (2 ** (attempt - 1))
        log_msg = _redact_secret(
            f"[export_sync_branches] Transient error during {op_label} "
            f"(attempt {attempt}/{attempts}); retrying in {delay:.1f}s: {stderr_text.strip()}",
            secret,
        )
        print(log_msg, file=sys.stderr)
        time.sleep(delay)

    assert last_proc is not None
    return last_proc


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
    if parts[0] in {"app", "core", "wear"} and len(parts) >= 3 and parts[1] == "src":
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


def tune_import_build_gradle_properties(text: str) -> str:
    """Tune `org.gradle.jvmargs` down to `-Xmx2560m` for 12 GB `import-build` containers.

    `main` keeps `-Xmx5120m` so Android Lint (`lintAnalyzeDebug` / `lintVitalAnalyzeRelease`)
    does not OOM in CI. Because `import-build` skips Android Lint, lowering the Gradle daemon
    heap while preserving `kotlin.daemon.jvmargs` (`-Xmx4g`) leaves headroom for parallel
    native CMake/clang and AAPT2 builds.
    """
    updated_lines: list[str] = []
    found_gradle_jvmargs = False
    for raw_line in text.splitlines(keepends=True):
        line_ending = ""
        if raw_line.endswith("\r\n"):
            line_body, line_ending = raw_line[:-2], "\r\n"
        elif raw_line.endswith("\n"):
            line_body, line_ending = raw_line[:-1], "\n"
        else:
            line_body = raw_line

        match = _GRADLE_JVMARGS_LINE_RE.match(line_body)
        if match:
            found_gradle_jvmargs = True
            prefix, value = match.group(1), match.group(2)
            if _XMX_FLAG_RE.search(value):
                new_value = _XMX_FLAG_RE.sub(IMPORT_BUILD_GRADLE_XMX, value, count=1)
            elif value.strip():
                new_value = f"{IMPORT_BUILD_GRADLE_XMX} {value.lstrip()}"
            else:
                new_value = IMPORT_BUILD_GRADLE_XMX
            updated_lines.append(f"{prefix}{new_value}{line_ending}")
        else:
            updated_lines.append(raw_line)

    if not found_gradle_jvmargs:
        if updated_lines and not updated_lines[-1].endswith(("\n", "\r\n")):
            updated_lines.append("\n")
        updated_lines.append(f"org.gradle.jvmargs={IMPORT_BUILD_GRADLE_XMX}\n")

    return "".join(updated_lines)


def _tune_import_build_gradle_properties(import_dir: Path) -> None:
    props_path = import_dir / "gradle.properties"
    if not props_path.is_file():
        raise ExportError(f"{IMPORT_BUILD_BRANCH} export: missing required gradle.properties")
    original = props_path.read_text(encoding="utf-8")
    tuned = tune_import_build_gradle_properties(original)
    if tuned != original:
        props_path.write_text(tuned, encoding="utf-8")


def _validate_required_import_files(rel_paths: Sequence[str], context: str) -> None:
    present = set(rel_paths)
    missing = [req for req in REQUIRED_IMPORT_BUILD_FILES if req not in present]
    if missing:
        raise ExportError(
            f"{context}: missing required build file(s): {', '.join(missing)}"
        )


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
    try:
        import_files = enumerate_import_build_files(resolved_source)
    except RuntimeError as exc:
        raise ExportError(str(exc)) from exc
    all_files = list_source_files(resolved_source)
    tests_files = sorted(f for f in all_files if is_tests_only_path(f))

    _validate_required_import_files(import_files, f"{IMPORT_BUILD_BRANCH} export")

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
    _tune_import_build_gradle_properties(import_dir)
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


def _redact_secret(text: str, secret: str | None) -> str:
    if not secret:
        return text
    return text.replace(secret, "***")


_EXTERNAL_REPO_SLUG_RE = re.compile(
    r"^[A-Za-z0-9](?:[A-Za-z0-9-]{0,38})/[A-Za-z0-9._-]{1,100}$"
)
_SOURCE_COMMIT_TRAILER_RE = re.compile(r"^Source-Commit:\s*([0-9a-fA-F]{7,64})\s*$")


def _resolve_external_repo_url(repo_spec: str) -> str:
    """Resolve a strict GitHub `owner/repo` slug to its pinned HTTPS remote URL.

    Cleartext HTTP, SSH, file://, local filesystem paths, arbitrary hosts, and
    malformed specs are rejected so `TESTS_REPO_TOKEN` can never be sent to an
    unintended host or protocol.
    """
    cleaned = repo_spec.strip()
    if not cleaned:
        raise ExportError("external tests repository must not be empty.")
    if not _EXTERNAL_REPO_SLUG_RE.fullmatch(cleaned):
        raise ExportError(
            f"invalid external tests repository '{cleaned}': expected strict 'owner/repo' GitHub slug."
        )
    _, repo_name = cleaned.split("/", 1)
    if repo_name in {".", ".."} or repo_name.endswith(".git"):
        raise ExportError(
            f"invalid external tests repository '{cleaned}': expected strict 'owner/repo' GitHub slug."
        )
    return f"https://github.com/{cleaned}.git"


def _mirror_tests_only_to_external_repo(
    tests_dir: Path,
    external_repo: str,
    token: str | None,
    source_sha: str,
    author_name: str = DEFAULT_AUTHOR_NAME,
    author_email: str = DEFAULT_AUTHOR_EMAIL,
    target_branch: str = "main",
) -> str | None:
    """Mirror staged `tests-only` tree to an external repository using an isolated repo."""
    try:
        remote_url = _resolve_external_repo_url(external_repo)
    except ExportError as exc:
        raise ExportError(_redact_secret(str(exc), token)) from exc
    with tempfile.TemporaryDirectory(prefix="sync-external-tests-") as tmpdir:
        tmp_path = Path(tmpdir)
        mirror_repo = tmp_path / "repo"
        mirror_repo.mkdir(parents=True, exist_ok=True)

        env = os.environ.copy()
        env.update(
            {
                "GIT_AUTHOR_NAME": author_name,
                "GIT_AUTHOR_EMAIL": author_email,
                "GIT_COMMITTER_NAME": author_name,
                "GIT_COMMITTER_EMAIL": author_email,
                "GIT_TERMINAL_PROMPT": "0",
            }
        )

        if token:
            askpass = tmp_path / "git-askpass.sh"
            askpass.write_text(
                "#!/usr/bin/env sh\n"
                "case \"$1\" in\n"
                "  *Username*) printf '%s\\n' 'x-access-token' ;;\n"
                "  *) printf '%s\\n' \"$LINKPOINT_EXTERNAL_TESTS_TOKEN\" ;;\n"
                "esac\n",
                encoding="utf-8",
            )
            askpass.chmod(stat.S_IRWXU)
            env["GIT_ASKPASS"] = str(askpass)
            env["LINKPOINT_EXTERNAL_TESTS_TOKEN"] = token

        init_proc = _run_git(["init", "-b", target_branch], cwd=mirror_repo, env=env)
        if init_proc.returncode != 0:
            raise ExportError(
                f"external mirror git init failed: {_redact_secret(init_proc.stderr.strip(), token)}"
            )

        remote_add = _run_git(["remote", "add", "external", remote_url], cwd=mirror_repo, env=env)
        if remote_add.returncode != 0:
            raise ExportError(
                f"external mirror git remote add failed: {_redact_secret(remote_add.stderr.strip(), token)}"
            )

        remote_ref = f"refs/remotes/external/{target_branch}"
        ls_proc = _run_git_with_retry(
            ["ls-remote", "--heads", "external", f"refs/heads/{target_branch}"],
            cwd=mirror_repo,
            env=env,
            secret=token,
            operation=f"external mirror git ls-remote ({external_repo})",
        )
        if ls_proc.returncode != 0:
            raise ExportError(
                _redact_secret(
                    f"external mirror git ls-remote for '{external_repo}' failed: {ls_proc.stderr.strip()}",
                    token,
                )
            )

        parent_sha: str | None = None
        if ls_proc.stdout.strip():
            fetch_proc = _run_git_with_retry(
                [
                    "fetch",
                    "--no-tags",
                    "--depth=1",
                    "external",
                    f"refs/heads/{target_branch}:{remote_ref}",
                ],
                cwd=mirror_repo,
                env=env,
                secret=token,
                operation=f"external mirror git fetch ({external_repo})",
            )
            if fetch_proc.returncode != 0:
                raise ExportError(
                    _redact_secret(
                        f"external mirror git fetch from '{external_repo}' failed: {fetch_proc.stderr.strip()}",
                        token,
                    )
                )
            rev_proc = _run_git(["rev-parse", "--verify", remote_ref], cwd=mirror_repo, env=env)
            if rev_proc.returncode != 0 or not rev_proc.stdout.strip():
                raise ExportError(
                    _redact_secret(
                        f"external mirror git rev-parse failed for '{remote_ref}': {rev_proc.stderr.strip()}",
                        token,
                    )
                )
            parent_sha = rev_proc.stdout.strip()

        tree_sha = _build_tree_from_dir(mirror_repo, tests_dir)
        if parent_sha is not None:
            parent_tree_proc = _run_git(
                ["rev-parse", f"{parent_sha}^{{tree}}"],
                cwd=mirror_repo,
                env=env,
            )
            if parent_tree_proc.returncode == 0 and parent_tree_proc.stdout.strip() == tree_sha:
                return None

        commit_args = ["commit-tree", tree_sha]
        if parent_sha is not None:
            commit_args.extend(["-p", parent_sha])
        commit_args.extend(
            ["-m", f"Sync {TESTS_ONLY_BRANCH} from main ({source_sha[:12]})\n\nSource-Commit: {source_sha}"]
        )
        commit_proc = _run_git(commit_args, cwd=mirror_repo, env=env)
        if commit_proc.returncode != 0:
            raise ExportError(
                f"external mirror git commit-tree failed: {_redact_secret(commit_proc.stderr.strip(), token)}"
            )
        new_sha = commit_proc.stdout.strip()

        push_proc = _run_git_with_retry(
            ["push", remote_url, f"{new_sha}:refs/heads/{target_branch}"],
            cwd=mirror_repo,
            env=env,
            secret=token,
            operation=f"external mirror git push ({external_repo})",
        )
        if push_proc.returncode != 0:
            raise ExportError(
                _redact_secret(
                    f"external mirror git push to '{external_repo}' failed: {push_proc.stderr.strip()}",
                    token,
                )
            )
        return new_sha


def _read_source_commit_trailer(repo_dir: Path, commit_sha: str) -> str | None:
    """Return the `Source-Commit` trailer SHA from `commit_sha`, or None if absent."""
    proc = _run_git(["show", "-s", "--format=%B", commit_sha], cwd=repo_dir)
    if proc.returncode != 0:
        return None
    found: str | None = None
    for line in proc.stdout.splitlines():
        match = _SOURCE_COMMIT_TRAILER_RE.match(line.strip())
        if match:
            found = match.group(1)
    return found


def _ensure_monotonic_source_commit(
    repo_dir: Path,
    remote: str,
    branch_name: str,
    parent_sha: str,
    source_sha: str,
) -> None:
    """Reject publishing `source_sha` if it is strictly older than `parent_sha`'s `Source-Commit`."""
    existing_source_sha = _read_source_commit_trailer(repo_dir, parent_sha)
    if existing_source_sha is None or existing_source_sha == source_sha:
        return

    has_existing = (
        _run_git(["cat-file", "-e", f"{existing_source_sha}^{{commit}}"], cwd=repo_dir).returncode == 0
    )
    shallow_proc = _run_git(["rev-parse", "--is-shallow-repository"], cwd=repo_dir)
    is_shallow = shallow_proc.returncode == 0 and shallow_proc.stdout.strip() == "true"

    if not has_existing or is_shallow:
        fetch_sha = _run_git_with_retry(
            ["fetch", "--no-tags", remote, existing_source_sha],
            cwd=repo_dir,
            operation=f"git fetch ({remote} {existing_source_sha[:12]})",
        )
        if fetch_sha.returncode != 0:
            fallback_args = (
                ["fetch", "--no-tags", "--unshallow", remote, "refs/heads/main"]
                if is_shallow
                else ["fetch", "--no-tags", remote, "refs/heads/main"]
            )
            fallback_proc = _run_git_with_retry(
                fallback_args,
                cwd=repo_dir,
                operation=f"git fetch ({remote} refs/heads/main)",
            )
            if fallback_proc.returncode != 0 and is_shallow:
                _run_git_with_retry(
                    ["fetch", "--no-tags", remote, "refs/heads/main"],
                    cwd=repo_dir,
                    operation=f"git fetch ({remote} refs/heads/main)",
                )

    ancestry_proc = _run_git(
        ["merge-base", "--is-ancestor", source_sha, existing_source_sha],
        cwd=repo_dir,
    )
    if ancestry_proc.returncode == 0:
        raise ExportError(
            f"refusing to regress '{branch_name}': source commit {source_sha} is strictly older "
            f"than already-published Source-Commit {existing_source_sha} on {parent_sha}."
        )
    if ancestry_proc.returncode != 1:
        raise ExportError(
            f"failed to verify Source-Commit ordering for '{branch_name}' "
            f"({source_sha} vs {existing_source_sha}): {ancestry_proc.stderr.strip()}"
        )


def publish_staged_branches(
    repo_dir: Path,
    staging_dir: Path,
    remote: str = "origin",
    source_sha: str | None = None,
    max_import_files: int = DEFAULT_MAX_IMPORT_FILES,
    dry_run: bool = False,
    external_tests_repo: str | None = None,
    external_tests_token: str | None = None,
) -> dict[str, str | None]:
    """Commit staged `import-build` and `tests-only` trees and push atomically.

    Returns a mapping ``{branch: new_commit_sha_or_None_if_unchanged}``.
    When ``external_tests_repo`` and ``external_tests_token`` are both non-empty
    and ``dry_run`` is False, mirrors the verified ``tests-only`` tree to the
    external repository's ``main`` branch only after the atomic push to
    ``remote`` succeeds.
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
    _validate_required_import_files(staged_import_files, f"staged {IMPORT_BUILD_BRANCH}")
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
        fetch_proc = _run_git_with_retry(
            ["fetch", "--no-tags", "--depth=1", remote, f"refs/heads/{branch_name}:{remote_ref}"],
            cwd=resolved_repo,
            operation=f"git fetch ({remote} {branch_name})",
        )
        parent_sha: str | None = None
        if fetch_proc.returncode == 0:
            rev_proc = _run_git(["rev-parse", "--verify", remote_ref], cwd=resolved_repo)
            if rev_proc.returncode == 0:
                parent_sha = rev_proc.stdout.strip()

        if parent_sha is not None:
            _ensure_monotonic_source_commit(
                repo_dir=resolved_repo,
                remote=remote,
                branch_name=branch_name,
                parent_sha=parent_sha,
                source_sha=sha,
            )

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
        push_proc = _run_git_with_retry(
            ["push", "--atomic", remote, *push_refspecs],
            cwd=resolved_repo,
            operation=f"atomic git push ({remote})",
        )
        if push_proc.returncode != 0:
            raise ExportError(
                f"atomic git push to '{remote}' failed: {push_proc.stderr.strip()}"
            )

    if external_tests_repo and not external_tests_repo.strip():
        raise ExportError("external tests repository must not be empty.")
    ext_repo = (external_tests_repo or "").strip()
    ext_token = (external_tests_token or "").strip()
    if ext_repo and ext_token and not dry_run:
        _mirror_tests_only_to_external_repo(
            tests_dir=tests_dir,
            external_repo=ext_repo,
            token=ext_token,
            source_sha=sha,
            author_name=author_name,
            author_email=author_email,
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
        "--external-tests-repo",
        default=None,
        help=(
            "Optional external GitHub repository slug ('owner/repo' only; mapped to "
            "https://github.com/<owner>/<repo>.git) to mirror `tests-only` to after "
            f"atomic push succeeds (defaults to ${EXTERNAL_TESTS_REPO_ENV}; "
            f"requires ${EXTERNAL_TESTS_TOKEN_ENV})."
        ),
    )
    parser.add_argument(
        "--dry-run",
        action="store_true",
        help="With --publish-from-staging, create commits locally without pushing to --remote.",
    )
    parser.add_argument(
        "--external-tests-token-env",
        default="TESTS_REPO_TOKEN",
        help="Environment variable holding the token for --external-tests-repo (default: TESTS_REPO_TOKEN).",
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
            external_repo = (
                args.external_tests_repo
                if args.external_tests_repo is not None
                else os.environ.get(EXTERNAL_TESTS_REPO_ENV)
            )
            external_token = os.environ.get(args.external_tests_token_env)
            updates = publish_staged_branches(
                repo_dir=args.source_dir,
                staging_dir=args.publish_from_staging,
                remote=args.remote,
                source_sha=args.source_sha,
                max_import_files=args.max_import_files,
                dry_run=args.dry_run,
                external_tests_repo=external_repo,
                external_tests_token=external_token,
            )
            action = "Prepared (dry-run)" if args.dry_run else "Published"
            for branch_name, new_sha in updates.items():
                if new_sha is None:
                    print(f"[export_sync_branches] {branch_name}: unchanged; skipped push.")
                else:
                    print(f"[export_sync_branches] {action} {branch_name} -> {new_sha}")
            ext_repo_clean = (external_repo or "").strip()
            ext_token_clean = (external_token or "").strip()
            if ext_repo_clean and ext_token_clean and not args.dry_run:
                print(
                    f"[export_sync_branches] Mirrored {TESTS_ONLY_BRANCH} to external repo "
                    f"{ext_repo_clean} ({EXTERNAL_TESTS_BRANCH})"
                )
            elif ext_repo_clean and not ext_token_clean:
                print(
                    f"[export_sync_branches] External mirror to '{ext_repo_clean}' skipped "
                    f"({args.external_tests_token_env} unset)."
                )
    except ExportError as exc:
        print(f"export_sync_branches error: {exc}", file=sys.stderr)
        return 1

    return 0


if __name__ == "__main__":
    raise SystemExit(main())
