#!/usr/bin/env python3
"""Measure per-phase and overall peak RSS for Gradle/Kotlin build phases.

Samples aggregate RSS and swap across the spawned command's process tree plus
any detached Gradle/Kotlin daemon or worker JVMs via Linux ``/proc/<pid>/status``
(with a ``ps`` fallback on non-Linux hosts), reads ``/proc/meminfo``, and
detects Linux cgroup v2 or v1 memory telemetry when available. Fails with a
non-zero exit code if any phase fails or (when budget enforcement is enabled,
the default) if peak aggregate RSS exceeds the configured container budget
(default: 7.2 GiB for 8 GB containers and CI runners).
"""

from __future__ import annotations

import argparse
from dataclasses import asdict, dataclass
import json
import os
from pathlib import Path
import re
import shlex
import subprocess
import sys
import threading
import time
from typing import Callable, Iterable, Sequence

BYTES_PER_KIB = 1024
BYTES_PER_MIB = 1024 * 1024
BYTES_PER_GIB = 1024 * 1024 * 1024
KIB_PER_MIB = 1024.0
KIB_PER_GIB = 1024.0 * 1024.0
DEFAULT_MAX_RSS_GIB = 7.2
DEFAULT_SAMPLE_INTERVAL_MS = 250
DEFAULT_CGROUP_DIR = Path("/sys/fs/cgroup")

DEFAULT_GRADLE_PHASES: tuple[tuple[str, tuple[str, ...]], ...] = (
    (
        "compileDebugKotlin",
        ("./gradlew", ":app:compileDebugKotlin", "--dependency-verification=strict", "--build-cache"),
    ),
    (
        "testDebugUnitTest",
        ("./gradlew", ":app:testDebugUnitTest", "--dependency-verification=strict", "--build-cache"),
    ),
    (
        "lintDebug",
        ("./gradlew", ":app:lintDebug", "--dependency-verification=strict", "--build-cache"),
    ),
)

DEFAULT_COMBINED_PHASE: tuple[str, tuple[str, ...]] = (
    "compile+test+lint",
    (
        "./gradlew",
        ":app:compileDebugKotlin",
        ":app:testDebugUnitTest",
        ":app:lintDebug",
        "--dependency-verification=strict",
        "--build-cache",
    ),
)

_GRADLE_DAEMON_MARKERS: tuple[str, ...] = (
    "GradleDaemon",
    "KotlinCompileDaemon",
    "GradleWorkerMain",
    "GradleWrapperMain",
    "gradle-wrapper.jar",
    "org.gradle.launcher",
    "org.jetbrains.kotlin.daemon",
    "org.gradle.process.internal.worker",
)

_PROC_STATUS_KB_RE = re.compile(r"^([A-Za-z0-9_]+):\s*(\d+)\s*kB\s*$")
_PROC_STATUS_INT_RE = re.compile(r"^([A-Za-z0-9_]+):\s*(\d+)\s*$")
_PROC_STATUS_STR_RE = re.compile(r"^([A-Za-z0-9_]+):\s*(.+?)\s*$")
_PROC_STATUS_VMRSS_RE = re.compile(r"^VmRSS:\s*(\d+)\s*kB\s*$", re.MULTILINE)
_PROC_STATUS_VMSWAP_RE = re.compile(r"^VmSwap:\s*(\d+)\s*kB\s*$", re.MULTILINE)
_GNU_TIME_MAX_RSS_RE = re.compile(
    r"Maximum resident set size\s*\(kbytes\)\s*:\s*(\d+)",
    re.IGNORECASE,
)


def classify_process_role(comm: str, args: str) -> str:
    """Classify a process into a human-readable Gradle/Kotlin build role."""
    haystack = f"{comm} {args}"
    if "KotlinCompileDaemon" in haystack or "org.jetbrains.kotlin.daemon" in haystack:
        return "kotlin-daemon"
    if "GradleWorkerMain" in haystack or "org.gradle.process.internal.worker" in haystack:
        return "gradle-worker"
    if "GradleDaemon" in haystack or "org.gradle.launcher.daemon.bootstrap.GradleDaemon" in haystack:
        return "gradle-daemon"
    if (
        "GradleWrapperMain" in haystack
        or "gradle-wrapper.jar" in haystack
        or "org.gradle.appname=gradlew" in haystack
        or "gradlew" in comm
    ):
        return "gradle-wrapper"
    if "aapt2" in comm or "/aapt2 " in haystack or haystack.endswith("/aapt2"):
        return "aapt2"
    if "java" in comm.lower():
        return "jvm-other"
    return comm or "process"


@dataclass(frozen=True)
class ProcessSample:
    pid: int
    ppid: int
    rss_kib: int
    comm: str
    args: str = ""
    swap_kib: int = 0

    @property
    def total_kib(self) -> int:
        return self.rss_kib + self.swap_kib

    @property
    def role(self) -> str:
        return classify_process_role(self.comm, self.args)

    def label(self) -> str:
        """Return a concise human-readable role label for this process."""
        role = self.role
        if role == "kotlin-daemon":
            return f"KotlinDaemon(pid={self.pid})"
        if role == "gradle-daemon":
            return f"GradleDaemon(pid={self.pid})"
        if role == "gradle-worker":
            return f"GradleWorker(pid={self.pid})"
        if role == "gradle-wrapper":
            return f"GradleWrapper(pid={self.pid})"
        return f"{self.comm}(pid={self.pid})"


@dataclass(frozen=True)
class CgroupMemoryInfo:
    """Memory readings from cgroup v2 or v1, when exposed by the container."""

    version: str
    cgroup_dir: str
    limit_bytes: int | None
    current_bytes: int | None
    peak_bytes: int | None
    anon_bytes: int | None = None


@dataclass(frozen=True)
class MeminfoSnapshot:
    """Key host/container memory counters parsed from ``/proc/meminfo``."""

    mem_total_bytes: int | None
    mem_available_bytes: int | None
    swap_total_bytes: int | None
    swap_free_bytes: int | None


@dataclass(frozen=True)
class MemorySnapshot:
    timestamp_s: float
    aggregate_rss_kib: int
    cgroup_peak_bytes: int | None
    cgroup_anon_bytes: int | None
    processes: tuple[ProcessSample, ...]


@dataclass(frozen=True)
class PhaseResult:
    name: str
    command: tuple[str, ...]
    exit_code: int
    duration_s: float
    peak_rss_kib: int
    peak_cgroup_bytes: int | None
    peak_cgroup_anon_bytes: int | None
    peak_processes: tuple[ProcessSample, ...]
    sample_count: int
    time_max_rss_kib: int | None = None
    peak_swap_kib: int = 0
    peak_footprint_kib: int = 0
    peak_cgroup_current_bytes: int | None = None

    @property
    def peak_rss_gib(self) -> float:
        return self.peak_rss_kib / KIB_PER_GIB


@dataclass(frozen=True)
class BudgetSummary:
    phases: tuple[PhaseResult, ...]
    budget_gib: float
    overall_peak_rss_kib: int
    overall_peak_cgroup_bytes: int | None
    overall_peak_cgroup_anon_bytes: int | None
    passed: bool
    failure_reasons: tuple[str, ...]
    overall_peak_swap_kib: int = 0
    overall_peak_footprint_kib: int = 0
    meminfo: MeminfoSnapshot | None = None
    cgroup_limit_bytes: int | None = None
    within_budget: bool = True
    budget_enforced: bool = True

    @property
    def overall_peak_rss_gib(self) -> float:
        return self.overall_peak_rss_kib / KIB_PER_GIB


def parse_ps_output(output: str) -> list[ProcessSample]:
    """Parse ``ps -eo pid=,ppid=,rss=,comm=,args=`` output into ProcessSample records."""
    samples: list[ProcessSample] = []
    for raw_line in output.splitlines():
        line = raw_line.strip()
        if not line:
            continue
        parts = line.split(None, 4)
        if len(parts) < 4:
            continue
        try:
            pid = int(parts[0])
            ppid = int(parts[1])
            rss_kib = int(parts[2])
        except ValueError:
            continue
        if pid <= 0 or rss_kib < 0:
            continue
        comm = parts[3]
        args = parts[4] if len(parts) > 4 else comm
        samples.append(
            ProcessSample(
                pid=pid,
                ppid=ppid,
                rss_kib=rss_kib,
                comm=comm,
                args=args,
            )
        )
    return samples


def parse_proc_status(text: str) -> dict[str, int | str]:
    """Parse ``/proc/<pid>/status`` fields needed for RSS, swap, PPid, and Name.

    Memory fields (``VmRSS``, ``VmHWM``, ``VmSwap``, ``VmSize``) are returned in bytes.
    """
    parsed: dict[str, int | str] = {}
    for raw_line in text.splitlines():
        line = raw_line.strip()
        if not line:
            continue
        kb_match = _PROC_STATUS_KB_RE.match(line)
        if kb_match:
            key, val = kb_match.group(1), int(kb_match.group(2))
            if key in ("VmRSS", "VmHWM", "VmSwap", "VmSize"):
                parsed[key] = val * BYTES_PER_KIB
            continue
        int_match = _PROC_STATUS_INT_RE.match(line)
        if int_match:
            key, val = int_match.group(1), int(int_match.group(2))
            if key in ("Pid", "PPid"):
                parsed[key] = val
            continue
        str_match = _PROC_STATUS_STR_RE.match(line)
        if str_match and str_match.group(1) == "Name":
            parsed["Name"] = str_match.group(2)
    return parsed


def parse_proc_status_rss_kib(status_text: str) -> int | None:
    """Extract ``VmRSS`` in KiB from Linux ``/proc/<pid>/status`` text."""
    match = _PROC_STATUS_VMRSS_RE.search(status_text)
    if not match:
        return None
    return int(match.group(1))


def parse_proc_status_swap_kib(status_text: str) -> int | None:
    """Extract ``VmSwap`` in KiB from Linux ``/proc/<pid>/status`` text."""
    match = _PROC_STATUS_VMSWAP_RE.search(status_text)
    if not match:
        return None
    return int(match.group(1))


def read_proc_swap_kib(pid: int, proc_root: Path = Path("/proc")) -> int:
    """Read ``VmSwap`` in KiB for ``pid`` from ``/proc/<pid>/status`` (0 if unavailable)."""
    try:
        status_text = (proc_root / str(pid) / "status").read_text(encoding="utf-8")
    except OSError:
        return 0
    swap_kib = parse_proc_status_swap_kib(status_text)
    return swap_kib if swap_kib is not None else 0


def parse_meminfo(text: str) -> MeminfoSnapshot:
    """Parse key memory fields from ``/proc/meminfo`` text."""
    values: dict[str, int] = {}
    for raw_line in text.splitlines():
        match = _PROC_STATUS_KB_RE.match(raw_line.strip())
        if not match:
            continue
        key, val = match.group(1), int(match.group(2))
        if key in ("MemTotal", "MemAvailable", "SwapTotal", "SwapFree"):
            values[key] = val * BYTES_PER_KIB
    return MeminfoSnapshot(
        mem_total_bytes=values.get("MemTotal"),
        mem_available_bytes=values.get("MemAvailable"),
        swap_total_bytes=values.get("SwapTotal"),
        swap_free_bytes=values.get("SwapFree"),
    )


def read_proc_meminfo(meminfo_path: Path = Path("/proc/meminfo")) -> MeminfoSnapshot | None:
    """Read ``/proc/meminfo`` if present and readable."""
    try:
        return parse_meminfo(meminfo_path.read_text(encoding="utf-8"))
    except OSError:
        return None


def parse_cgroup_bytes(raw_text: str) -> int | None:
    """Parse a cgroup numeric byte-counter file, returning None for ``max`` or invalid values."""
    text = raw_text.strip()
    if not text or text.lower() == "max":
        return None
    try:
        value = int(text)
    except ValueError:
        return None
    return value if value >= 0 else None


def parse_cgroup_memory_stat_anon(stat_text: str) -> int | None:
    """Extract ``anon`` bytes from Linux cgroup v2 ``memory.stat``."""
    for line in stat_text.splitlines():
        parts = line.strip().split()
        if len(parts) == 2 and parts[0] == "anon":
            try:
                value = int(parts[1])
            except ValueError:
                return None
            return value if value >= 0 else None
    return None


def parse_gnu_time_max_rss_kib(stderr_text: str) -> int | None:
    """Extract ``Maximum resident set size (kbytes)`` from ``/usr/bin/time -v`` output."""
    matches = _GNU_TIME_MAX_RSS_RE.findall(stderr_text)
    if not matches:
        return None
    return int(matches[-1])


def is_gradle_or_kotlin_daemon(proc: ProcessSample) -> bool:
    """Return True if a process looks like a Gradle/Kotlin daemon or Gradle worker JVM."""
    haystack = f"{proc.comm} {proc.args}"
    if "verify_gradle_memory_budget.py" in haystack:
        return False
    return any(marker in haystack for marker in _GRADLE_DAEMON_MARKERS)


def select_tracked_processes(
    all_procs: Sequence[ProcessSample],
    root_pid: int,
    *,
    include_gradle_daemons: bool = True,
    exclude_pids: Iterable[int] = (),
) -> list[ProcessSample]:
    """Select ``root_pid``, all its descendants, and optionally detached Gradle/Kotlin daemons."""
    excluded = set(exclude_pids)
    procs = [proc for proc in all_procs if proc.pid not in excluded]
    children_by_ppid: dict[int, list[int]] = {}
    by_pid: dict[int, ProcessSample] = {}
    for proc in procs:
        by_pid[proc.pid] = proc
        children_by_ppid.setdefault(proc.ppid, []).append(proc.pid)

    tracked_pids: set[int] = set()
    stack: list[int] = [root_pid]
    while stack:
        pid = stack.pop()
        if pid in tracked_pids:
            continue
        if pid in by_pid:
            tracked_pids.add(pid)
        for child_pid in children_by_ppid.get(pid, ()):
            if child_pid not in tracked_pids:
                stack.append(child_pid)

    if include_gradle_daemons:
        for proc in procs:
            if is_gradle_or_kotlin_daemon(proc):
                tracked_pids.add(proc.pid)

    tracked = [by_pid[pid] for pid in tracked_pids if pid in by_pid]
    tracked.sort(key=lambda proc: (-proc.rss_kib, proc.pid))
    return tracked


def _read_cgroup_file_bytes(path: Path) -> int | None:
    try:
        if path.is_file():
            return parse_cgroup_bytes(path.read_text(encoding="utf-8"))
    except OSError:
        return None
    return None


def _read_cgroup_stat_anon(path: Path) -> int | None:
    try:
        if path.is_file():
            return parse_cgroup_memory_stat_anon(path.read_text(encoding="utf-8"))
    except OSError:
        return None
    return None


def _resolve_self_cgroup_v2_dir(
    cgroup_root: Path = DEFAULT_CGROUP_DIR,
    proc_self_cgroup: Path = Path("/proc/self/cgroup"),
) -> Path | None:
    try:
        content = proc_self_cgroup.read_text(encoding="utf-8")
    except OSError:
        return None
    for line in content.splitlines():
        # cgroup v2 unified hierarchy line has format "0::<rel_path>"
        parts = line.strip().split(":", 2)
        if len(parts) == 3 and parts[0] == "0" and parts[1] == "":
            rel = parts[2].lstrip("/")
            candidate = cgroup_root / rel if rel else cgroup_root
            if candidate.is_dir():
                return candidate
    return None


def read_cgroup_memory(
    cgroup_root: Path = DEFAULT_CGROUP_DIR,
    proc_self_cgroup: Path = Path("/proc/self/cgroup"),
) -> CgroupMemoryInfo | None:
    """Read cgroup v2 or v1 memory usage, peak, anon, and limit if available."""
    v2_candidates: list[Path] = []
    self_v2 = _resolve_self_cgroup_v2_dir(cgroup_root=cgroup_root, proc_self_cgroup=proc_self_cgroup)
    if self_v2 is not None:
        v2_candidates.append(self_v2)
    if cgroup_root not in v2_candidates and cgroup_root.is_dir():
        v2_candidates.append(cgroup_root)

    for candidate in v2_candidates:
        current = _read_cgroup_file_bytes(candidate / "memory.current")
        peak = _read_cgroup_file_bytes(candidate / "memory.peak")
        limit = _read_cgroup_file_bytes(candidate / "memory.max")
        anon = _read_cgroup_stat_anon(candidate / "memory.stat")
        if current is not None or peak is not None or limit is not None or anon is not None:
            return CgroupMemoryInfo(
                version="v2",
                cgroup_dir=str(candidate),
                limit_bytes=limit,
                current_bytes=current,
                peak_bytes=peak,
                anon_bytes=anon,
            )

    v1_dir = cgroup_root / "memory"
    if v1_dir.is_dir():
        current = _read_cgroup_file_bytes(v1_dir / "memory.usage_in_bytes")
        peak = _read_cgroup_file_bytes(v1_dir / "memory.max_usage_in_bytes")
        limit = _read_cgroup_file_bytes(v1_dir / "memory.limit_in_bytes")
        if current is not None or peak is not None or limit is not None:
            return CgroupMemoryInfo(
                version="v1",
                cgroup_dir=str(v1_dir),
                limit_bytes=limit,
                current_bytes=current,
                peak_bytes=peak,
                anon_bytes=None,
            )

    return None


def read_cgroup_telemetry(
    cgroup_dir: Path = DEFAULT_CGROUP_DIR,
    proc_self_cgroup: Path = Path("/proc/self/cgroup"),
) -> tuple[int | None, int | None]:
    """Read cgroup ``(peak_bytes, anon_bytes)`` if available (supports v2 and v1)."""
    info = read_cgroup_memory(cgroup_root=cgroup_dir, proc_self_cgroup=proc_self_cgroup)
    if info is None:
        return None, None
    return info.peak_bytes, info.anon_bytes


def sample_processes_procfs(proc_root: Path = Path("/proc")) -> list[ProcessSample]:
    """Read running processes and RSS/swap directly from Linux ``/proc/<pid>/status``."""
    samples: list[ProcessSample] = []
    try:
        entries = list(proc_root.iterdir())
    except OSError:
        return samples

    for entry in entries:
        if not entry.name.isdigit():
            continue
        pid = int(entry.name)
        try:
            status_text = (entry / "status").read_text(encoding="utf-8", errors="replace")
        except OSError:
            continue
        parsed = parse_proc_status(status_text)
        rss_kib = int(parsed.get("VmRSS", 0)) // BYTES_PER_KIB
        swap_kib = int(parsed.get("VmSwap", 0)) // BYTES_PER_KIB
        ppid = int(parsed.get("PPid", 0))
        comm = str(parsed.get("Name", ""))
        try:
            raw_cmdline = (entry / "cmdline").read_bytes()
            args = " ".join(
                part for part in raw_cmdline.decode("utf-8", errors="replace").split("\x00") if part
            )
        except OSError:
            args = comm
        if not args:
            args = comm
        samples.append(
            ProcessSample(
                pid=pid,
                ppid=ppid,
                rss_kib=rss_kib,
                comm=comm,
                args=args,
                swap_kib=swap_kib,
            )
        )
    return samples


def sample_processes_ps() -> list[ProcessSample]:
    """Fallback process sampler using ``ps`` when ``/proc`` is unavailable."""
    try:
        completed = subprocess.run(
            ["ps", "-eo", "pid=,ppid=,rss=,comm=,args="],
            capture_output=True,
            text=True,
            check=False,
        )
    except OSError:
        return []
    if completed.returncode != 0:
        return []
    return parse_ps_output(completed.stdout)


def sample_system_processes(proc_root: Path = Path("/proc")) -> list[ProcessSample]:
    """Query the current process table via Linux ``/proc`` or fall back to ``ps``."""
    if proc_root.is_dir():
        return sample_processes_procfs(proc_root)
    return sample_processes_ps()


def format_kib(kib: int) -> str:
    """Format KiB as ``X.XX GiB (YYYY.Y MiB)``."""
    return f"{kib / KIB_PER_GIB:.2f} GiB ({kib / KIB_PER_MIB:.1f} MiB)"


def format_bytes(num_bytes: int | None) -> str:
    """Format a byte count as GiB/MiB or ``n/a`` when unavailable."""
    if num_bytes is None:
        return "n/a"
    return format_kib(num_bytes // 1024)


def run_monitored_phase(
    name: str,
    command: Sequence[str],
    *,
    cwd: Path | None = None,
    sample_interval_s: float = DEFAULT_SAMPLE_INTERVAL_MS / 1000.0,
    include_gradle_daemons: bool = True,
    cgroup_dir: Path = DEFAULT_CGROUP_DIR,
    process_sampler: Callable[[], list[ProcessSample]] = sample_system_processes,
    stream_output: bool = True,
) -> PhaseResult:
    """Run one phase command while sampling aggregate RSS in a background thread."""
    self_pid = os.getpid()
    start = time.monotonic()
    stdout_target = None if stream_output else subprocess.DEVNULL
    stderr_target = None if stream_output else subprocess.DEVNULL
    proc = subprocess.Popen(
        list(command),
        cwd=str(cwd) if cwd else None,
        stdout=stdout_target,
        stderr=stderr_target,
    )

    stop_event = threading.Event()
    peak_rss_kib = 0
    peak_swap_kib = 0
    peak_footprint_kib = 0
    peak_cgroup_bytes: int | None = None
    peak_cgroup_current_bytes: int | None = None
    peak_cgroup_anon_bytes: int | None = None
    peak_processes: tuple[ProcessSample, ...] = ()
    sample_count = 0

    enrich_swap_from_proc = process_sampler is sample_processes_ps

    def take_sample() -> None:
        nonlocal peak_rss_kib, peak_swap_kib, peak_footprint_kib
        nonlocal peak_cgroup_bytes, peak_cgroup_current_bytes, peak_cgroup_anon_bytes
        nonlocal peak_processes, sample_count
        all_procs = process_sampler()
        tracked = select_tracked_processes(
            all_procs,
            proc.pid,
            include_gradle_daemons=include_gradle_daemons,
            exclude_pids=(self_pid,),
        )
        if enrich_swap_from_proc:
            tracked = [
                ProcessSample(
                    pid=item.pid,
                    ppid=item.ppid,
                    rss_kib=item.rss_kib,
                    comm=item.comm,
                    args=item.args,
                    swap_kib=item.swap_kib if item.swap_kib > 0 else read_proc_swap_kib(item.pid),
                )
                for item in tracked
            ]
        rss_kib = sum(item.rss_kib for item in tracked)
        swap_kib = sum(item.swap_kib for item in tracked)
        footprint_kib = rss_kib + swap_kib
        cg_info = read_cgroup_memory(cgroup_root=cgroup_dir)
        cg_peak = cg_info.peak_bytes if cg_info else None
        cg_current = cg_info.current_bytes if cg_info else None
        cg_anon = cg_info.anon_bytes if cg_info else None
        sample_count += 1
        if rss_kib >= peak_rss_kib:
            if rss_kib > peak_rss_kib or not peak_processes:
                peak_processes = tuple(tracked)
            peak_rss_kib = rss_kib
        if swap_kib > peak_swap_kib:
            peak_swap_kib = swap_kib
        if footprint_kib > peak_footprint_kib:
            peak_footprint_kib = footprint_kib
        if cg_peak is not None and (peak_cgroup_bytes is None or cg_peak > peak_cgroup_bytes):
            peak_cgroup_bytes = cg_peak
        if cg_current is not None and (
            peak_cgroup_current_bytes is None or cg_current > peak_cgroup_current_bytes
        ):
            peak_cgroup_current_bytes = cg_current
        if cg_anon is not None and (
            peak_cgroup_anon_bytes is None or cg_anon > peak_cgroup_anon_bytes
        ):
            peak_cgroup_anon_bytes = cg_anon

    def monitor_loop() -> None:
        while not stop_event.is_set():
            take_sample()
            stop_event.wait(sample_interval_s)

    monitor_thread = threading.Thread(target=monitor_loop, daemon=True)
    monitor_thread.start()
    try:
        exit_code = proc.wait()
    finally:
        stop_event.set()
        monitor_thread.join(timeout=2.0)

    duration_s = time.monotonic() - start
    return PhaseResult(
        name=name,
        command=tuple(command),
        exit_code=exit_code,
        duration_s=duration_s,
        peak_rss_kib=peak_rss_kib,
        peak_cgroup_bytes=peak_cgroup_bytes,
        peak_cgroup_anon_bytes=peak_cgroup_anon_bytes,
        peak_processes=peak_processes,
        sample_count=sample_count,
        peak_swap_kib=peak_swap_kib,
        peak_footprint_kib=peak_footprint_kib,
        peak_cgroup_current_bytes=peak_cgroup_current_bytes,
    )


def evaluate_budget(
    phases: Sequence[PhaseResult],
    *,
    budget_gib: float = DEFAULT_MAX_RSS_GIB,
    enforce_budget: bool = True,
    meminfo: MeminfoSnapshot | None = None,
    cgroup_limit_bytes: int | None = None,
) -> BudgetSummary:
    """Evaluate per-phase results against exit codes and the peak RSS budget."""
    overall_peak_rss_kib = max((phase.peak_rss_kib for phase in phases), default=0)
    overall_peak_swap_kib = max((phase.peak_swap_kib for phase in phases), default=0)
    overall_peak_footprint_kib = max(
        (phase.peak_footprint_kib or phase.peak_rss_kib for phase in phases),
        default=0,
    )
    cgroup_peaks = [phase.peak_cgroup_bytes for phase in phases if phase.peak_cgroup_bytes is not None]
    cgroup_anons = [
        phase.peak_cgroup_anon_bytes for phase in phases if phase.peak_cgroup_anon_bytes is not None
    ]
    overall_peak_cgroup_bytes = max(cgroup_peaks) if cgroup_peaks else None
    overall_peak_cgroup_anon_bytes = max(cgroup_anons) if cgroup_anons else None

    failure_reasons: list[str] = []
    for phase in phases:
        if phase.exit_code != 0:
            failure_reasons.append(
                f"phase '{phase.name}' failed with exit code {phase.exit_code}"
            )

    budget_kib = int(budget_gib * KIB_PER_GIB)
    within_budget = overall_peak_rss_kib <= budget_kib
    if enforce_budget and not within_budget:
        failure_reasons.append(
            f"overall peak RSS {format_kib(overall_peak_rss_kib)} exceeds budget {budget_gib:.2f} GiB"
        )

    return BudgetSummary(
        phases=tuple(phases),
        budget_gib=budget_gib,
        overall_peak_rss_kib=overall_peak_rss_kib,
        overall_peak_cgroup_bytes=overall_peak_cgroup_bytes,
        overall_peak_cgroup_anon_bytes=overall_peak_cgroup_anon_bytes,
        passed=len(failure_reasons) == 0,
        failure_reasons=tuple(failure_reasons),
        overall_peak_swap_kib=overall_peak_swap_kib,
        overall_peak_footprint_kib=overall_peak_footprint_kib,
        meminfo=meminfo,
        cgroup_limit_bytes=cgroup_limit_bytes,
        within_budget=within_budget,
        budget_enforced=enforce_budget,
    )


def parse_phase_spec(spec: str) -> tuple[str, tuple[str, ...]]:
    """Parse a ``NAME=COMMAND`` CLI argument into ``(name, argv_tuple)``."""
    if "=" not in spec:
        raise ValueError(f"invalid --phase '{spec}': expected NAME=COMMAND")
    name, raw_cmd = spec.split("=", 1)
    name = name.strip()
    cmd_parts = tuple(shlex.split(raw_cmd))
    if not name or not cmd_parts:
        raise ValueError(f"invalid --phase '{spec}': both NAME and COMMAND must be non-empty")
    return name, cmd_parts


def format_report(summary: BudgetSummary) -> str:
    """Format a human-readable summary table of per-phase and overall peak RSS."""
    lines: list[str] = [
        "",
        "=== Gradle Peak-Memory Budget Report ===",
    ]
    if summary.meminfo is not None:
        lines.append(
            f"Host/Container RAM: total={format_bytes(summary.meminfo.mem_total_bytes)} | "
            f"available={format_bytes(summary.meminfo.mem_available_bytes)} | "
            f"swap_total={format_bytes(summary.meminfo.swap_total_bytes)}"
        )
    if summary.cgroup_limit_bytes is not None:
        lines.append(f"cgroup memory limit: {format_bytes(summary.cgroup_limit_bytes)}")
    lines.append(f"Budget: {summary.budget_gib:.2f} GiB ({summary.budget_gib * 1024:.0f} MiB)")
    lines.append("")
    for phase in summary.phases:
        status = "PASS" if phase.exit_code == 0 else f"FAIL(rc={phase.exit_code})"
        swap_part = (
            f" | peak_swap={format_kib(phase.peak_swap_kib)}"
            if phase.peak_swap_kib > 0
            else ""
        )
        lines.append(
            f"  - {phase.name}: {status} | duration={phase.duration_s:.1f}s | "
            f"peak_rss={format_kib(phase.peak_rss_kib)}{swap_part} | "
            f"cgroup_anon={format_bytes(phase.peak_cgroup_anon_bytes)} | "
            f"cgroup_peak={format_bytes(phase.peak_cgroup_bytes)} | "
            f"samples={phase.sample_count}"
        )
        if phase.peak_processes:
            top_procs = ", ".join(
                f"{proc.label()}={proc.rss_kib / KIB_PER_MIB:.1f} MiB"
                + (f"+{proc.swap_kib / KIB_PER_MIB:.1f} MiB swap" if proc.swap_kib > 0 else "")
                for proc in phase.peak_processes[:5]
            )
            lines.append(f"      top processes at peak: {top_procs}")

    lines.append("")
    lines.append(
        f"Overall peak RSS: {format_kib(summary.overall_peak_rss_kib)} "
        f"(budget: {summary.budget_gib:.2f} GiB)"
    )
    if summary.overall_peak_swap_kib > 0:
        lines.append(
            f"Overall peak RSS+Swap: {format_kib(summary.overall_peak_footprint_kib)} "
            f"(peak swap: {format_kib(summary.overall_peak_swap_kib)})"
        )
    if summary.overall_peak_cgroup_anon_bytes is not None:
        lines.append(
            f"Overall peak cgroup anon: {format_bytes(summary.overall_peak_cgroup_anon_bytes)}"
        )
    if summary.overall_peak_cgroup_bytes is not None:
        lines.append(f"Overall cgroup memory.peak: {format_bytes(summary.overall_peak_cgroup_bytes)}")

    if summary.passed:
        headroom_gib = summary.budget_gib - summary.overall_peak_rss_gib
        suffix = "" if summary.budget_enforced else " [budget not enforced]"
        lines.append(f"Result: PASS (headroom: {headroom_gib:.2f} GiB){suffix}")
    else:
        lines.append("Result: FAIL")
        for reason in summary.failure_reasons:
            lines.append(f"  * {reason}")
    return "\n".join(lines)


def build_arg_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        description=(
            "Run Gradle compile/test/lint phases while sampling aggregate process RSS "
            "via /proc/<pid>/status (or ps fallback) and cgroup v1/v2 memory telemetry "
            "against an 8 GB container budget."
        ),
    )
    parser.add_argument(
        "--phase",
        action="append",
        default=[],
        metavar="NAME=CMD",
        help="Custom phase specification (repeatable). Overrides default Gradle phases.",
    )
    parser.add_argument(
        "--combined",
        action="store_true",
        help=(
            "Run :app:compileDebugKotlin :app:testDebugUnitTest :app:lintDebug in a single "
            "./gradlew invocation instead of three separate phases."
        ),
    )
    parser.add_argument(
        "--extra-gradle-arg",
        action="append",
        default=[],
        metavar="ARG",
        help="Additional argument appended to default Gradle phase commands (repeatable).",
    )
    parser.add_argument(
        "--no-daemon",
        action="store_true",
        help="Append --no-daemon to default Gradle phase commands.",
    )
    parser.add_argument(
        "--max-rss-gib",
        "--budget-gib",
        dest="max_rss_gib",
        type=float,
        default=DEFAULT_MAX_RSS_GIB,
        help=f"Maximum allowed peak aggregate RSS in GiB (default: {DEFAULT_MAX_RSS_GIB}).",
    )
    parser.add_argument(
        "--sample-interval-ms",
        type=int,
        default=DEFAULT_SAMPLE_INTERVAL_MS,
        help=f"Sampling interval in milliseconds (default: {DEFAULT_SAMPLE_INTERVAL_MS}).",
    )
    parser.add_argument(
        "--no-include-daemons",
        action="store_true",
        help="Only sum RSS for direct descendants of the spawned command (skip detached Gradle/Kotlin daemons).",
    )
    budget_group = parser.add_mutually_exclusive_group()
    budget_group.add_argument(
        "--enforce-budget",
        dest="enforce_budget",
        action="store_true",
        default=True,
        help="Exit non-zero if overall peak RSS exceeds --max-rss-gib (default).",
    )
    budget_group.add_argument(
        "--no-enforce-budget",
        dest="enforce_budget",
        action="store_false",
        help="Report peak RSS against --max-rss-gib without failing solely for exceeding the budget.",
    )
    parser.add_argument(
        "--cgroup-dir",
        type=Path,
        default=DEFAULT_CGROUP_DIR,
        help=f"Path to cgroup root directory (default: {DEFAULT_CGROUP_DIR}).",
    )
    parser.add_argument(
        "--cwd",
        type=Path,
        default=None,
        help="Working directory for spawned phase commands (default: current directory).",
    )
    parser.add_argument(
        "--json-out",
        type=Path,
        default=None,
        help="Optional path to write the structured JSON summary.",
    )
    parser.add_argument(
        "--quiet",
        action="store_true",
        help="Suppress child command stdout/stderr and print only the summary.",
    )
    return parser


def main(argv: Sequence[str] | None = None) -> int:
    parser = build_arg_parser()
    args = parser.parse_args(argv)

    if args.max_rss_gib <= 0:
        sys.stderr.write("verify_gradle_memory_budget error: --max-rss-gib must be positive.\n")
        return 2
    if args.sample_interval_ms <= 0:
        sys.stderr.write(
            "verify_gradle_memory_budget error: --sample-interval-ms must be positive.\n"
        )
        return 2

    extra_args = list(args.extra_gradle_arg)
    if args.no_daemon and "--no-daemon" not in extra_args:
        extra_args.append("--no-daemon")

    phases_to_run: list[tuple[str, tuple[str, ...]]] = []
    if args.phase:
        for spec in args.phase:
            try:
                phases_to_run.append(parse_phase_spec(spec))
            except ValueError as exc:
                sys.stderr.write(f"verify_gradle_memory_budget error: {exc}\n")
                return 2
    elif args.combined:
        name, cmd = DEFAULT_COMBINED_PHASE
        phases_to_run.append((name, cmd + tuple(extra_args)))
    else:
        for name, cmd in DEFAULT_GRADLE_PHASES:
            phases_to_run.append((name, cmd + tuple(extra_args)))

    meminfo = read_proc_meminfo()
    cgroup_initial = read_cgroup_memory(cgroup_root=args.cgroup_dir)

    results: list[PhaseResult] = []
    for name, command in phases_to_run:
        if not args.quiet:
            print(f"[memory-budget] Starting phase '{name}': {' '.join(command)}", flush=True)
        result = run_monitored_phase(
            name,
            command,
            cwd=args.cwd,
            sample_interval_s=args.sample_interval_ms / 1000.0,
            include_gradle_daemons=not args.no_include_daemons,
            cgroup_dir=args.cgroup_dir,
            stream_output=not args.quiet,
        )
        results.append(result)
        if not args.quiet:
            print(
                f"[memory-budget] Finished phase '{name}': rc={result.exit_code}, "
                f"duration={result.duration_s:.1f}s, peak_rss={format_kib(result.peak_rss_kib)}",
                flush=True,
            )
        if result.exit_code != 0:
            break

    summary = evaluate_budget(
        results,
        budget_gib=args.max_rss_gib,
        enforce_budget=args.enforce_budget,
        meminfo=meminfo,
        cgroup_limit_bytes=cgroup_initial.limit_bytes if cgroup_initial else None,
    )
    print(format_report(summary), flush=True)

    if args.json_out is not None:
        args.json_out.parent.mkdir(parents=True, exist_ok=True)
        args.json_out.write_text(json.dumps(asdict(summary), indent=2) + "\n", encoding="utf-8")

    return 0 if summary.passed else 1


if __name__ == "__main__":
    raise SystemExit(main())
