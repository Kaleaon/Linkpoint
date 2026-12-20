#!/usr/bin/env python3
"""Deterministically amalgamate vendored OpenJPEG 2.5.x C sources into a single translation unit.

Produces four files in the output directory:
  - openjp2_amalgam.c  (all internal headers + 22 OpenJPEG translation units)
  - openjpeg.h         (public OpenJPEG header)
  - opj_config.h       (pinned OpenJPEG version header)
  - LICENSE            (OpenJPEG BSD-2-Clause license)

Usage:
  python3 tools/j2k/amalgamate_openjpeg.py \\
    --source-dir /path/to/openjpeg-2.5.3/src/lib/openjp2 \\
    --license /path/to/openjpeg-2.5.3/LICENSE \\
    --output-dir app/src/main/cpp/third_party/openjpeg
"""

from __future__ import annotations

import argparse
import hashlib
import re
import sys
from pathlib import Path

DEFAULT_VERSION = "2.5.3"

# Canonical sorted list of OpenJPEG 2.5.x translation units required by Linkpoint.
OPENJPEG_C_SOURCES: tuple[str, ...] = (
    "bio.c",
    "cio.c",
    "dwt.c",
    "event.c",
    "function_list.c",
    "ht_dec.c",
    "image.c",
    "invert.c",
    "j2k.c",
    "jp2.c",
    "mct.c",
    "mqc.c",
    "openjpeg.c",
    "opj_clock.c",
    "opj_malloc.c",
    "pi.c",
    "sparse_array.c",
    "t1.c",
    "t2.c",
    "tcd.c",
    "tgt.c",
    "thread.c",
)

# Public headers kept as standalone files in the output directory so C/C++ callers
# (such as app/src/main/cpp/linkpoint_j2k.cpp) can `#include "openjpeg.h"` directly.
EXTERNAL_PUBLIC_HEADERS: frozenset[str] = frozenset({"openjpeg.h", "opj_config.h"})

# Optional upstream headers guarded by #ifdef USE_JPIP / #ifdef USE_JPWL that are not
# built or vendored in Linkpoint.
OPTIONAL_ABSENT_HEADERS: frozenset[str] = frozenset(
    {
        "cidx_manager.h",
        "indexbox_manager.h",
        "openjpwl/jpwl.h",
    }
)

# File-local static symbols that share a name across separate upstream .c files and
# must be renamed in one translation unit when amalgamated.
STATIC_SYMBOL_RENAMES: dict[str, tuple[tuple[str, str], ...]] = {
    "ht_dec.c": (("opj_t1_allocate_buffers", "opj_ht_dec_t1_allocate_buffers"),),
}

# Macros that must remain defined across the amalgamated translation unit.
PRESERVED_MACROS: frozenset[str] = frozenset(
    {
        "OPJ_SKIP_POISON",
        "OPJ_UNUSED",
        "SIZE_MAX",
    }
)

LOCAL_INCLUDE_RE = re.compile(r'^(\s*)#\s*include\s*"([^"]+)"(.*)$')
DEFINE_RE = re.compile(r"^\s*#\s*define\s+([A-Za-z_][A-Za-z0-9_]*)")
SKIP_POISON_DEFINE_RE = re.compile(r"^\s*#\s*define\s+OPJ_SKIP_POISON\b")
MALLOC_POISON_PRAGMA_RE = re.compile(
    r"^\s*#\s*pragma\s+GCC\s+poison\s+.*\bmalloc\b"
)
PI_UINT32_OVERRIDE_RE = re.compile(
    r"^\s*#\s*define\s+OPJ_UINT32_SEMANTICALLY_BUT_INT32\b"
)
VERSION_DEFINE_RE = re.compile(
    r"^\s*#\s*define\s+OPJ_VERSION_(MAJOR|MINOR|BUILD)\s+(\d+)\b",
    re.MULTILINE,
)


def _render_default_opj_config_h(version: str) -> str:
    parts = version.split(".")
    if len(parts) != 3 or not all(p.isdigit() for p in parts):
        raise ValueError(f"Expected semantic version MAJOR.MINOR.BUILD, got '{version}'")
    major, minor, build = parts
    return (
        "#ifndef OPJ_CONFIG_H_INCLUDED\n"
        "#define OPJ_CONFIG_H_INCLUDED\n"
        "\n"
        f"/* OpenJPEG {version} vendored configuration for Linkpoint Android & host builds. */\n"
        f"#define OPJ_VERSION_MAJOR {major}\n"
        f"#define OPJ_VERSION_MINOR {minor}\n"
        f"#define OPJ_VERSION_BUILD {build}\n"
        "\n"
        "#endif\n"
    )


def _render_default_opj_config_private_h(version: str) -> str:
    return (
        "#ifndef OPJ_CONFIG_PRIVATE_H_INCLUDED\n"
        "#define OPJ_CONFIG_PRIVATE_H_INCLUDED\n"
        "\n"
        f"/* OpenJPEG {version} vendored private configuration for Android NDK & POSIX hosts. */\n"
        f'#define OPJ_PACKAGE_VERSION "{version}"\n'
        "\n"
        "#define _LARGEFILE_SOURCE\n"
        "#define _FILE_OFFSET_BITS 64\n"
        "#define OPJ_HAVE_FSEEKO 1\n"
        "\n"
        "#if defined(__linux__) || defined(__ANDROID__)\n"
        "#define OPJ_HAVE_MALLOC_H 1\n"
        "#endif\n"
        "\n"
        "#if defined(__unix__) || defined(__APPLE__) || defined(__ANDROID__)\n"
        "#define OPJ_HAVE_POSIX_MEMALIGN 1\n"
        "#endif\n"
        "\n"
        "#if defined(_WIN32)\n"
        "#define OPJ_HAVE__ALIGNED_MALLOC 1\n"
        "#endif\n"
        "\n"
        "#if !defined(_POSIX_C_SOURCE) && !defined(_WIN32)\n"
        "#if defined(OPJ_HAVE_FSEEKO) || defined(OPJ_HAVE_POSIX_MEMALIGN)\n"
        "#define _POSIX_C_SOURCE 200112L\n"
        "#endif\n"
        "#endif\n"
        "\n"
        "#if defined(__BYTE_ORDER__) && defined(__ORDER_BIG_ENDIAN__)\n"
        "#if __BYTE_ORDER__ == __ORDER_BIG_ENDIAN__\n"
        "#define OPJ_BIG_ENDIAN 1\n"
        "#endif\n"
        "#elif defined(__BIG_ENDIAN__)\n"
        "#define OPJ_BIG_ENDIAN 1\n"
        "#endif\n"
        "\n"
        "#endif\n"
    )


def _normalize_newlines(text: str) -> str:
    return text.replace("\r\n", "\n").replace("\r", "\n")


def _sha256_text(text: str) -> str:
    return hashlib.sha256(text.encode("utf-8")).hexdigest()


def _detect_version(opj_config_text: str) -> str | None:
    found = dict(VERSION_DEFINE_RE.findall(opj_config_text))
    if {"MAJOR", "MINOR", "BUILD"} <= found.keys():
        return f"{found['MAJOR']}.{found['MINOR']}.{found['BUILD']}"
    return None


def _read_source_text(
    source_dir: Path,
    rel_name: str,
    virtual_files: dict[str, str],
) -> str:
    if rel_name in virtual_files:
        return virtual_files[rel_name]
    path = source_dir / rel_name
    if not path.is_file():
        raise FileNotFoundError(f"Required OpenJPEG source file not found: {path}")
    return _normalize_newlines(path.read_text(encoding="utf-8"))


def _inline_header(
    header_name: str,
    source_dir: Path,
    virtual_files: dict[str, str],
    inlined_headers: set[str],
    checksums: dict[str, str],
) -> list[str]:
    if header_name in inlined_headers:
        return [f"/* [amalgam] already included: {header_name} */\n"]

    inlined_headers.add(header_name)
    text = _read_source_text(source_dir, header_name, virtual_files)
    checksums[header_name] = _sha256_text(text)

    out: list[str] = [f"/* ===== BEGIN HEADER: {header_name} ===== */\n"]
    for line in text.splitlines(keepends=True):
        m = LOCAL_INCLUDE_RE.match(line)
        if m:
            inc_name = m.group(2)
            if inc_name in EXTERNAL_PUBLIC_HEADERS:
                out.append(line)
            elif inc_name in OPTIONAL_ABSENT_HEADERS:
                out.append(line)
            else:
                out.extend(
                    _inline_header(
                        inc_name,
                        source_dir,
                        virtual_files,
                        inlined_headers,
                        checksums,
                    )
                )
        else:
            out.append(line)
    if out and not out[-1].endswith("\n"):
        out.append("\n")
    out.append(f"/* ===== END HEADER: {header_name} ===== */\n")
    return out


def _resolve_license(source_dir: Path, license_arg: Path | None) -> Path:
    candidates: list[Path] = []
    if license_arg is not None:
        candidates.append(license_arg)
    else:
        candidates.extend(
            [
                source_dir / "LICENSE",
                source_dir.parent / "LICENSE",
                source_dir.parent.parent / "LICENSE",
                source_dir.parent.parent.parent / "LICENSE",
            ]
        )
    for candidate in candidates:
        if candidate.is_file():
            return candidate
    raise FileNotFoundError(
        "Could not locate OpenJPEG LICENSE file. Pass --license /path/to/LICENSE."
    )


def amalgamate_openjpeg(
    source_dir: Path,
    output_dir: Path,
    *,
    license_path: Path | None = None,
    version: str | None = None,
) -> dict[str, str]:
    """Generate amalgamated OpenJPEG outputs in output_dir and return output SHA-256 digests."""
    resolved_source = source_dir.resolve()
    resolved_output = output_dir.resolve()

    resolved_license = _resolve_license(resolved_source, license_path)
    license_text = _normalize_newlines(resolved_license.read_text(encoding="utf-8"))

    openjpeg_h_path = resolved_source / "openjpeg.h"
    if not openjpeg_h_path.is_file():
        raise FileNotFoundError(f"Required public header not found: {openjpeg_h_path}")
    openjpeg_h_text = _normalize_newlines(openjpeg_h_path.read_text(encoding="utf-8"))

    opj_config_h_path = resolved_source / "opj_config.h"
    if opj_config_h_path.is_file():
        opj_config_h_text = _normalize_newlines(opj_config_h_path.read_text(encoding="utf-8"))
        detected = _detect_version(opj_config_h_text)
        effective_version = version or detected or DEFAULT_VERSION
        if version is not None and detected is not None and detected != version:
            opj_config_h_text = _render_default_opj_config_h(version)
    else:
        effective_version = version or DEFAULT_VERSION
        opj_config_h_text = _render_default_opj_config_h(effective_version)

    virtual_files: dict[str, str] = {}
    opj_config_private_path = resolved_source / "opj_config_private.h"
    if not opj_config_private_path.is_file():
        virtual_files["opj_config_private.h"] = _render_default_opj_config_private_h(
            effective_version
        )

    checksums: dict[str, str] = {
        "LICENSE": _sha256_text(license_text),
        "opj_config.h": _sha256_text(opj_config_h_text),
        "openjpeg.h": _sha256_text(openjpeg_h_text),
    }

    inlined_headers: set[str] = set()
    header_lines = _inline_header(
        "opj_includes.h",
        resolved_source,
        virtual_files,
        inlined_headers,
        checksums,
    )

    header_macros: set[str] = set(PRESERVED_MACROS)
    for line in header_lines:
        m = DEFINE_RE.match(line)
        if m:
            header_macros.add(m.group(1))
    for line in openjpeg_h_text.splitlines():
        m = DEFINE_RE.match(line)
        if m:
            header_macros.add(m.group(1))
    for line in opj_config_h_text.splitlines():
        m = DEFINE_RE.match(line)
        if m:
            header_macros.add(m.group(1))

    body_lines: list[str] = []
    for c_name in OPENJPEG_C_SOURCES:
        c_text = _read_source_text(resolved_source, c_name, virtual_files)
        checksums[c_name] = _sha256_text(c_text)

        renames = STATIC_SYMBOL_RENAMES.get(c_name, ())
        local_macros: list[str] = []
        seen_local_macros: set[str] = set()

        body_lines.append(f"\n/* ===== BEGIN SOURCE: {c_name} ===== */\n")
        for orig_sym, renamed_sym in renames:
            body_lines.append(f"#define {orig_sym} {renamed_sym}\n")

        for line in c_text.splitlines(keepends=True):
            if SKIP_POISON_DEFINE_RE.match(line):
                body_lines.append("/* [amalgam] OPJ_SKIP_POISON defined at top of file */\n")
                continue

            if MALLOC_POISON_PRAGMA_RE.match(line):
                body_lines.append(
                    "/* [amalgam] omitted #pragma GCC poison for amalgamated TU */\n"
                )
                continue

            if PI_UINT32_OVERRIDE_RE.match(line):
                body_lines.append(
                    "/* [amalgam] OPJ_UINT32_SEMANTICALLY_BUT_INT32 already set by openjpeg.h */\n"
                )
                continue

            inc_match = LOCAL_INCLUDE_RE.match(line)
            if inc_match:
                inc_name = inc_match.group(2)
                if inc_name in inlined_headers:
                    body_lines.append(f"/* [amalgam] already included: {inc_name} */\n")
                    continue
                if inc_name in EXTERNAL_PUBLIC_HEADERS or inc_name in OPTIONAL_ABSENT_HEADERS:
                    body_lines.append(line)
                    continue
                lut_lines = _inline_header(
                    inc_name,
                    resolved_source,
                    virtual_files,
                    inlined_headers,
                    checksums,
                )
                body_lines.extend(lut_lines)
                continue

            def_match = DEFINE_RE.match(line)
            if def_match:
                macro_name = def_match.group(1)
                if macro_name not in header_macros and macro_name not in seen_local_macros:
                    seen_local_macros.add(macro_name)
                    local_macros.append(macro_name)

            body_lines.append(line)

        if body_lines and not body_lines[-1].endswith("\n"):
            body_lines.append("\n")

        for macro_name in reversed(local_macros):
            body_lines.append(f"#undef {macro_name}\n")
        for orig_sym, _ in reversed(renames):
            body_lines.append(f"#undef {orig_sym}\n")

        body_lines.append(f"/* ===== END SOURCE: {c_name} ===== */\n")

    banner_lines = [
        "/*\n",
        f" * OpenJPEG {effective_version} deterministic amalgamation for Linkpoint-Android.\n",
        " *\n",
        " * Generated by: tools/j2k/amalgamate_openjpeg.py\n",
        " * License: BSD-2-Clause (see LICENSE in this directory)\n",
        " *\n",
        " * Input file SHA-256 manifest:\n",
    ]
    for name in sorted(checksums):
        banner_lines.append(f" *   {checksums[name]}  {name}\n")
    banner_lines.extend(
        [
            " */\n",
            "\n",
            "/* Prevent #pragma GCC poison from blocking opj_malloc.c / dwt.c / t1.c in this TU. */\n",
            "#ifndef OPJ_SKIP_POISON\n",
            "#define OPJ_SKIP_POISON 1\n",
            "#endif\n",
            "\n",
        ]
    )

    amalgam_text = "".join(banner_lines) + "".join(header_lines) + "".join(body_lines)

    resolved_output.mkdir(parents=True, exist_ok=True)
    outputs = {
        "LICENSE": license_text,
        "opj_config.h": opj_config_h_text,
        "openjpeg.h": openjpeg_h_text,
        "openjp2_amalgam.c": amalgam_text,
    }
    output_digests: dict[str, str] = {}
    for filename, content in outputs.items():
        target = resolved_output / filename
        target.write_text(content, encoding="utf-8", newline="\n")
        output_digests[filename] = _sha256_text(content)

    return output_digests


def main(argv: list[str] | None = None) -> int:
    repo_root = Path(__file__).resolve().parents[2]
    parser = argparse.ArgumentParser(
        prog="amalgamate_openjpeg",
        description="Deterministically amalgamate OpenJPEG 2.5.x sources into openjp2_amalgam.c.",
    )
    parser.add_argument(
        "--source-dir",
        type=Path,
        required=True,
        help="Directory containing upstream OpenJPEG src/lib/openjp2 .c and .h files.",
    )
    parser.add_argument(
        "--output-dir",
        type=Path,
        default=repo_root / "app/src/main/cpp/third_party/openjpeg",
        help="Destination directory for amalgamated OpenJPEG outputs.",
    )
    parser.add_argument(
        "--license",
        type=Path,
        default=None,
        help="Optional explicit path to the OpenJPEG LICENSE file.",
    )
    parser.add_argument(
        "--version",
        default=None,
        help="Optional OpenJPEG version override (MAJOR.MINOR.BUILD).",
    )
    args = parser.parse_args(argv)

    try:
        digests = amalgamate_openjpeg(
            source_dir=args.source_dir,
            output_dir=args.output_dir,
            license_path=args.license,
            version=args.version,
        )
    except (FileNotFoundError, ValueError, OSError) as exc:
        print(f"amalgamate_openjpeg error: {exc}", file=sys.stderr)
        return 1

    print(f"[amalgamate_openjpeg] Wrote 4 files to {args.output_dir}:")
    for name in sorted(digests):
        print(f"  {digests[name]}  {name}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
