#!/usr/bin/env python3
"""Verify Android APK native ABI allowlist, ABI parity, 16 KB ELF alignment, zipalign, and optional APK size ceiling.

Checks performed on a target APK:
  1. APK file exists, is non-empty, and (when ``--max-apk-bytes`` is set)
     does not exceed the configured byte ceiling.
  2. ``lib/`` contains only the expected ABI directories (default:
     ``arm64-v8a,armeabi-v7a``) and every shipped ABI directory provides
     the exact same set of ``.so`` filenames.
  3. Every 64-bit ELF ``.so`` under ``lib/arm64-v8a/`` and ``lib/x86_64/``
     is a valid ELF64 shared library whose ``PT_LOAD`` program headers all
     declare ``p_align >= 16384`` (``0x4000``) and a multiple of ``0x4000``.
  4. ``zipalign -c -P 16 4 <apk>`` exits with status code 0.
"""

from __future__ import annotations

import argparse
import os
import shutil
import struct
import subprocess
import sys
import zipfile
from collections.abc import Callable, Iterable, Sequence
from dataclasses import dataclass
from pathlib import Path

DEFAULT_EXPECTED_ABIS: tuple[str, ...] = ("arm64-v8a", "armeabi-v7a")
SIXTY_FOUR_BIT_ABIS: frozenset[str] = frozenset({"arm64-v8a", "x86_64"})
DEFAULT_MIN_PAGE_SIZE = 16384  # 0x4000 (16 KB)
DEFAULT_MAX_APK_BYTES = 183_500_800  # 175 MiB unminified universal ARM release APK ceiling
PREFERRED_BUILD_TOOLS_VERSION = "37.0.0"

ELF_MAGIC = b"\x7fELF"
ELFCLASS64 = 2
ELFDATA2LSB = 1
ELFDATA2MSB = 2
PT_LOAD = 1
ELF64_EHDR_SIZE = 64
ELF64_PHDR_MIN_SIZE = 56


@dataclass(frozen=True)
class VerificationResult:
    """Structured result from verifying an APK."""

    apk_path: Path
    abis_found: tuple[str, ...]
    libs_per_abi: dict[str, tuple[str, ...]]
    checked_64bit_libs: int
    zipalign_path: str | None
    errors: tuple[str, ...]
    apk_size_bytes: int | None = None

    @property
    def ok(self) -> bool:
        return not self.errors


def parse_abi_list(raw: str) -> tuple[str, ...]:
    """Parse a comma-separated list of ABI names into a deduplicated tuple."""
    abis: list[str] = []
    for part in raw.split(","):
        abi = part.strip()
        if abi and abi not in abis:
            abis.append(abi)
    if not abis:
        raise ValueError("Expected at least one ABI name.")
    return tuple(abis)


def _version_sort_key(version_name: str) -> tuple[tuple[int, str], ...]:
    parts: list[tuple[int, str]] = []
    for token in version_name.replace("-", ".").split("."):
        if token.isdigit():
            parts.append((int(token), ""))
        else:
            parts.append((-1, token))
    return tuple(parts)


def resolve_zipalign(
    zipalign_override: str | Path | None = None,
    sdk_dir: str | Path | None = None,
    env: dict[str, str] | None = None,
) -> Path | None:
    """Resolve the path to an executable ``zipalign`` binary."""
    if zipalign_override:
        candidate = Path(zipalign_override)
        return candidate if candidate.is_file() and os.access(candidate, os.X_OK) else None

    env_map = os.environ if env is None else env
    sdk_candidates: list[Path] = []
    if sdk_dir:
        sdk_candidates.append(Path(sdk_dir))
    for var in ("SDK_DIR", "ANDROID_HOME", "ANDROID_SDK_ROOT"):
        val = env_map.get(var, "").strip()
        if val:
            path = Path(val)
            if path not in sdk_candidates:
                sdk_candidates.append(path)

    for root in sdk_candidates:
        preferred = root / "build-tools" / PREFERRED_BUILD_TOOLS_VERSION / "zipalign"
        if preferred.is_file() and os.access(preferred, os.X_OK):
            return preferred

        build_tools_dir = root / "build-tools"
        if build_tools_dir.is_dir():
            versions = sorted(
                (p for p in build_tools_dir.iterdir() if p.is_dir()),
                key=lambda p: _version_sort_key(p.name),
                reverse=True,
            )
            for version_dir in versions:
                candidate = version_dir / "zipalign"
                if candidate.is_file() and os.access(candidate, os.X_OK):
                    return candidate

    which_path = shutil.which("zipalign")
    if which_path:
        candidate = Path(which_path)
        if candidate.is_file() and os.access(candidate, os.X_OK):
            return candidate
    return None


def check_elf64_load_alignment(
    entry_name: str,
    data: bytes,
    min_page_size: int = DEFAULT_MIN_PAGE_SIZE,
) -> list[str]:
    """Validate that an ELF64 binary's PT_LOAD segments meet ``min_page_size`` alignment."""
    if len(data) < ELF64_EHDR_SIZE:
        return [
            f"{entry_name}: file too small ({len(data)} bytes) to contain an ELF64 header"
        ]

    if data[:4] != ELF_MAGIC:
        return [f"{entry_name}: not a valid ELF binary (bad magic {data[:4]!r})"]

    ei_class = data[4]
    if ei_class != ELFCLASS64:
        return [
            f"{entry_name}: expected ELF64 (EI_CLASS=2) in 64-bit ABI directory, found EI_CLASS={ei_class}"
        ]

    ei_data = data[5]
    if ei_data == ELFDATA2LSB:
        endian = "<"
    elif ei_data == ELFDATA2MSB:
        endian = ">"
    else:
        return [f"{entry_name}: unsupported ELF data encoding EI_DATA={ei_data}"]

    e_phoff = struct.unpack_from(f"{endian}Q", data, 32)[0]
    e_phentsize, e_phnum = struct.unpack_from(f"{endian}HH", data, 54)

    if e_phnum == 0:
        return [f"{entry_name}: ELF64 binary has 0 program headers"]
    if e_phentsize < ELF64_PHDR_MIN_SIZE:
        return [
            f"{entry_name}: invalid ELF64 e_phentsize={e_phentsize} (expected >= {ELF64_PHDR_MIN_SIZE})"
        ]

    table_end = e_phoff + e_phnum * e_phentsize
    if table_end > len(data):
        return [
            f"{entry_name}: program header table out of bounds "
            f"(offset={e_phoff}, count={e_phnum}, entsize={e_phentsize}, size={len(data)})"
        ]

    errors: list[str] = []
    load_count = 0
    for idx in range(e_phnum):
        phdr_offset = e_phoff + idx * e_phentsize
        p_type, _p_flags, _p_offset, _p_vaddr, _p_paddr, _p_filesz, _p_memsz, p_align = (
            struct.unpack_from(f"{endian}IIQQQQQQ", data, phdr_offset)
        )
        if p_type != PT_LOAD:
            continue
        load_count += 1
        if p_align < min_page_size or (p_align % min_page_size) != 0:
            errors.append(
                f"{entry_name}: PT_LOAD segment #{idx} has p_align=0x{p_align:x} ({p_align} bytes); "
                f"expected >= 0x{min_page_size:x} ({min_page_size} bytes) and a multiple of {min_page_size}"
            )

    if load_count == 0:
        errors.append(f"{entry_name}: ELF64 binary contains no PT_LOAD segments")

    return errors


def run_zipalign_check(
    zipalign_path: Path,
    apk_path: Path,
    runner: Callable[..., subprocess.CompletedProcess[str]] = subprocess.run,
) -> list[str]:
    """Run ``zipalign -c -P 16 4 <apk>`` and return any error messages."""
    cmd = [str(zipalign_path), "-c", "-P", "16", "4", str(apk_path)]
    proc = runner(cmd, capture_output=True, text=True, check=False)
    if proc.returncode == 0:
        return []
    detail = (proc.stderr or proc.stdout or "").strip()
    if len(detail) > 600:
        detail = detail[:600] + "..."
    msg = f"zipalign -c -P 16 4 failed with exit code {proc.returncode}"
    if detail:
        msg = f"{msg}: {detail}"
    return [msg]


def verify_apk(
    apk_path: Path,
    expected_abis: Iterable[str] = DEFAULT_EXPECTED_ABIS,
    min_page_size: int = DEFAULT_MIN_PAGE_SIZE,
    zipalign_override: str | Path | None = None,
    sdk_dir: str | Path | None = None,
    runner: Callable[..., subprocess.CompletedProcess[str]] = subprocess.run,
    env: dict[str, str] | None = None,
    max_apk_bytes: int | None = None,
) -> VerificationResult:
    """Inspect an APK for size budget, ABI allowlist, ABI parity, 16 KB ELF alignment, and zipalign."""
    if max_apk_bytes is not None and max_apk_bytes <= 0:
        raise ValueError(f"max_apk_bytes must be a positive integer (got {max_apk_bytes}).")

    expected_set = set(expected_abis)
    errors: list[str] = []
    libs_by_abi: dict[str, set[str]] = {}
    checked_64bit_libs = 0

    if not apk_path.is_file():
        return VerificationResult(
            apk_path=apk_path,
            abis_found=(),
            libs_per_abi={},
            checked_64bit_libs=0,
            zipalign_path=None,
            errors=(f"APK file not found: {apk_path}",),
            apk_size_bytes=None,
        )

    try:
        apk_size_bytes = apk_path.stat().st_size
    except OSError as exc:
        return VerificationResult(
            apk_path=apk_path,
            abis_found=(),
            libs_per_abi={},
            checked_64bit_libs=0,
            zipalign_path=None,
            errors=(f"Failed to stat APK '{apk_path}': {exc}",),
            apk_size_bytes=None,
        )

    if apk_size_bytes <= 0:
        return VerificationResult(
            apk_path=apk_path,
            abis_found=(),
            libs_per_abi={},
            checked_64bit_libs=0,
            zipalign_path=None,
            errors=(f"APK file is empty (0 bytes): {apk_path}",),
            apk_size_bytes=apk_size_bytes,
        )

    if max_apk_bytes is not None and apk_size_bytes > max_apk_bytes:
        actual_mib = apk_size_bytes / (1024 * 1024)
        budget_mib = max_apk_bytes / (1024 * 1024)
        overrun_bytes = apk_size_bytes - max_apk_bytes
        errors.append(
            f"APK size {apk_size_bytes:,} bytes ({actual_mib:.2f} MiB) exceeds budget "
            f"{max_apk_bytes:,} bytes ({budget_mib:.2f} MiB) by {overrun_bytes:,} bytes."
        )

    try:
        with zipfile.ZipFile(apk_path, "r") as zf:
            for info in zf.infolist():
                name = info.filename
                if not name.startswith("lib/") or info.is_dir():
                    continue
                parts = name.split("/")
                if len(parts) != 3 or not parts[1] or not parts[2].endswith(".so"):
                    errors.append(
                        f"Unexpected entry under lib/: {name} (expected lib/<abi>/<name>.so)"
                    )
                    continue
                abi, lib_name = parts[1], parts[2]
                libs_by_abi.setdefault(abi, set()).add(lib_name)

                if abi in SIXTY_FOUR_BIT_ABIS:
                    checked_64bit_libs += 1
                    so_bytes = zf.read(info)
                    errors.extend(
                        check_elf64_load_alignment(name, so_bytes, min_page_size=min_page_size)
                    )
    except zipfile.BadZipFile as exc:
        return VerificationResult(
            apk_path=apk_path,
            abis_found=(),
            libs_per_abi={},
            checked_64bit_libs=0,
            zipalign_path=None,
            errors=(f"Invalid APK/ZIP archive '{apk_path}': {exc}",),
            apk_size_bytes=apk_size_bytes,
        )

    discovered_abis = set(libs_by_abi.keys())
    unexpected_abis = sorted(discovered_abis - expected_set)
    missing_abis = sorted(expected_set - discovered_abis)

    if unexpected_abis:
        errors.append(
            f"Unexpected ABI directory(ies) in lib/: {', '.join(unexpected_abis)} "
            f"(expected only: {', '.join(sorted(expected_set))})"
        )
    if missing_abis:
        errors.append(
            f"Missing expected ABI directory(ies) in lib/: {', '.join(missing_abis)} "
            f"(found: {', '.join(sorted(discovered_abis)) or 'none'})"
        )

    if discovered_abis:
        all_libs = set().union(*libs_by_abi.values())
        if not all_libs:
            errors.append("No native .so libraries found under lib/")
        else:
            for abi in sorted(discovered_abis):
                missing_libs = sorted(all_libs - libs_by_abi[abi])
                if missing_libs:
                    errors.append(
                        f"ABI parity mismatch in lib/{abi}/: missing {len(missing_libs)} "
                        f"library(ies): {', '.join(missing_libs)}"
                    )

    zipalign_path = resolve_zipalign(
        zipalign_override=zipalign_override,
        sdk_dir=sdk_dir,
        env=env,
    )
    if zipalign_path is None:
        errors.append(
            "Unable to locate executable zipalign binary "
            "(checked --zipalign, SDK_DIR/ANDROID_HOME/ANDROID_SDK_ROOT build-tools, and PATH)"
        )
    else:
        errors.extend(run_zipalign_check(zipalign_path, apk_path, runner=runner))

    return VerificationResult(
        apk_path=apk_path,
        abis_found=tuple(sorted(discovered_abis)),
        libs_per_abi={abi: tuple(sorted(libs)) for abi, libs in sorted(libs_by_abi.items())},
        checked_64bit_libs=checked_64bit_libs,
        zipalign_path=str(zipalign_path) if zipalign_path else None,
        errors=tuple(errors),
        apk_size_bytes=apk_size_bytes,
    )


def build_arg_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        description=(
            "Verify APK size budget, native ABI allowlist, library parity, 16 KB ELF64 PT_LOAD "
            "alignment, and zipalign -c -P 16 4 compliance."
        )
    )
    parser.add_argument("apk", type=Path, help="Path to the APK file to verify.")
    parser.add_argument(
        "--expected-abis",
        default=",".join(DEFAULT_EXPECTED_ABIS),
        help=(
            "Comma-separated list of expected ABI directories under lib/ "
            f"(default: {','.join(DEFAULT_EXPECTED_ABIS)})."
        ),
    )
    parser.add_argument(
        "--min-page-size",
        type=int,
        default=DEFAULT_MIN_PAGE_SIZE,
        help=f"Minimum ELF64 PT_LOAD p_align in bytes (default: {DEFAULT_MIN_PAGE_SIZE}).",
    )
    parser.add_argument(
        "--max-apk-bytes",
        type=int,
        default=None,
        help=(
            "Optional maximum allowed APK size in bytes "
            f"(for example, {DEFAULT_MAX_APK_BYTES} for the 175 MiB release ceiling). "
            "When set, fails if the APK exceeds this byte ceiling."
        ),
    )
    parser.add_argument(
        "--sdk-dir",
        type=Path,
        default=None,
        help="Android SDK root directory containing build-tools/<version>/zipalign.",
    )
    parser.add_argument(
        "--zipalign",
        type=Path,
        default=None,
        help="Explicit path to the zipalign executable.",
    )
    return parser


def main(argv: Sequence[str] | None = None) -> int:
    parser = build_arg_parser()
    args = parser.parse_args(argv)

    try:
        expected_abis = parse_abi_list(args.expected_abis)
    except ValueError as exc:
        print(f"[verify_apk_native_alignment] ERROR: {exc}", file=sys.stderr)
        return 2

    if args.min_page_size <= 0:
        print(
            "[verify_apk_native_alignment] ERROR: --min-page-size must be a positive integer.",
            file=sys.stderr,
        )
        return 2

    if args.max_apk_bytes is not None and args.max_apk_bytes <= 0:
        print(
            "[verify_apk_native_alignment] ERROR: --max-apk-bytes must be a positive integer.",
            file=sys.stderr,
        )
        return 2

    result = verify_apk(
        apk_path=args.apk,
        expected_abis=expected_abis,
        min_page_size=args.min_page_size,
        zipalign_override=args.zipalign,
        sdk_dir=args.sdk_dir,
        max_apk_bytes=args.max_apk_bytes,
    )

    if not result.ok:
        print(
            f"[verify_apk_native_alignment] FAILED ({len(result.errors)} error(s)) for {result.apk_path}:",
            file=sys.stderr,
        )
        for err in result.errors:
            print(f"  - {err}", file=sys.stderr)
        return 1

    lib_count = len(next(iter(result.libs_per_abi.values()))) if result.libs_per_abi else 0
    size_summary = ""
    if result.apk_size_bytes is not None:
        if args.max_apk_bytes is not None:
            size_summary = f", size={result.apk_size_bytes:,}/{args.max_apk_bytes:,} B"
        else:
            size_summary = f", size={result.apk_size_bytes:,} B"
    print(
        f"[verify_apk_native_alignment] OK: {result.apk_path} "
        f"(ABIs={','.join(result.abis_found)}, {lib_count} .so/ABI, "
        f"{result.checked_64bit_libs} 64-bit ELF .so >= {args.min_page_size} B PT_LOAD aligned, "
        f"zipalign -c -P 16 4 passed via {result.zipalign_path}{size_summary})."
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
