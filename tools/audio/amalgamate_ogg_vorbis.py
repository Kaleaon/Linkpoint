#!/usr/bin/env python3
"""Deterministically amalgamate vendored Xiph.org libogg 1.3.x and libvorbis 1.3.x C sources.

Produces four files in each output directory (matching tools/j2k/amalgamate_openjpeg.py):
  ogg_dir:
    - ogg_amalgam.c    (bitwise.c + framing.c + crctable.h)
    - ogg/ogg.h        (public Ogg header)
    - ogg/os_types.h   (portable <stdint.h> Ogg integer typedefs)
    - LICENSE          (BSD-3-Clause COPYING from libogg)
  vorbis_dir:
    - vorbis_amalgam.c (libvorbis + libvorbisenc translation units & internal headers/books/modes)
    - vorbis/codec.h   (public Vorbis codec header)
    - vorbis/vorbisenc.h (public Vorbis encoder header)
    - LICENSE          (BSD-3-Clause COPYING from libvorbis)

Usage:
  python3 tools/audio/amalgamate_ogg_vorbis.py \\
    --ogg-source /path/to/libogg-1.3.5 \\
    --vorbis-source /path/to/libvorbis-1.3.7 \\
    --ogg-output app/src/main/cpp/third_party/ogg \\
    --vorbis-output app/src/main/cpp/third_party/vorbis
"""

from __future__ import annotations

import argparse
import hashlib
import re
import sys
from pathlib import Path

OGG_C_SOURCES: tuple[str, ...] = (
    "bitwise.c",
    "framing.c",
)

# Canonical ordered list of libvorbis + libvorbisenc translation units (from upstream lib/CMakeLists.txt).
VORBIS_C_SOURCES: tuple[str, ...] = (
    "mdct.c",
    "smallft.c",
    "block.c",
    "envelope.c",
    "window.c",
    "lsp.c",
    "lpc.c",
    "analysis.c",
    "synthesis.c",
    "psy.c",
    "info.c",
    "floor1.c",
    "floor0.c",
    "res0.c",
    "mapping0.c",
    "registry.c",
    "codebook.c",
    "sharedbook.c",
    "lookup.c",
    "bitrate.c",
    "vorbisenc.c",
)

# File-local static symbols that collide across separate upstream .c files when amalgamated.
VORBIS_STATIC_RENAMES: dict[str, tuple[tuple[str, str], ...]] = {
    "codebook.c": (("bitreverse", "vorbis_codebook_bitreverse"),),
    "floor0.c": (("ilog", "vorbis_floor0_ilog"),),
    "floor1.c": (("ilog", "vorbis_floor1_ilog"), ("ilog2", "vorbis_floor1_ilog2")),
    "info.c": (("ilog2", "vorbis_info_ilog2"),),
    "lsp.c": (("comp", "vorbis_lsp_comp"),),
    "mapping0.c": (("ilog", "vorbis_mapping0_ilog"),),
    "psy.c": (
        ("attenuate_curve", "vorbis_psy_attenuate_curve"),
        ("FLOOR1_fromdB_LOOKUP", "vorbis_psy_FLOOR1_fromdB_LOOKUP"),
    ),
    "res0.c": (("ilog", "vorbis_res0_ilog"), ("icount", "vorbis_res0_icount")),
}

LOCAL_INCLUDE_RE = re.compile(r'^(\s*)#\s*include\s*"([^"]+)"(.*)$')
DEFINE_RE = re.compile(r"^\s*#\s*define\s+([A-Za-z_][A-Za-z0-9_]*)")


def _normalize_newlines(text: str) -> str:
    return text.replace("\r\n", "\n").replace("\r", "\n")


def _sha256_text(text: str) -> str:
    return hashlib.sha256(text.encode("utf-8")).hexdigest()


def _render_portable_os_types_h() -> str:
    return """/********************************************************************
 *                                                                  *
 * THIS FILE IS PART OF THE OggVorbis SOFTWARE CODEC SOURCE CODE.   *
 * USE, DISTRIBUTION AND REPRODUCTION OF THIS LIBRARY SOURCE IS     *
 * GOVERNED BY A BSD-STYLE SOURCE LICENSE INCLUDED WITH THIS SOURCE *
 * IN 'COPYING'. PLEASE READ THESE TERMS BEFORE DISTRIBUTING.       *
 *                                                                  *
 * THE OggVorbis SOURCE CODE IS (C) COPYRIGHT 1994-2002             *
 * by the Xiph.Org Foundation http://www.xiph.org/                  *
 *                                                                  *
 ********************************************************************

 function: Define a consistent set of types on each platform.

 ********************************************************************/
#ifndef _OS_TYPES_H
#define _OS_TYPES_H

#include <stdint.h>

/* make it easy on the folks that want to compile the libs with a
   different malloc than stdlib */
#define _ogg_malloc  malloc
#define _ogg_calloc  calloc
#define _ogg_realloc realloc
#define _ogg_free    free

typedef int16_t  ogg_int16_t;
typedef uint16_t ogg_uint16_t;
typedef int32_t  ogg_int32_t;
typedef uint32_t ogg_uint32_t;
typedef int64_t  ogg_int64_t;
typedef uint64_t ogg_uint64_t;

#endif  /* _OS_TYPES_H */
"""


def _apply_word_renames(text: str, renames: tuple[tuple[str, str], ...]) -> str:
    for old_name, new_name in renames:
        text = re.sub(rf"\b{re.escape(old_name)}\b", new_name, text)
    return text


def _inline_local_includes(
    file_path: Path,
    base_dir: Path,
    included_once: set[str],
    manifest: dict[str, str],
    allow_multiple: bool = False,
) -> str:
    rel = file_path.relative_to(base_dir).as_posix()
    text = _normalize_newlines(file_path.read_text(encoding="utf-8", errors="replace"))
    manifest[rel] = _sha256_text(text)

    out_lines: list[str] = []
    for line in text.splitlines(keepends=True):
        m = LOCAL_INCLUDE_RE.match(line)
        if not m:
            out_lines.append(line)
            continue
        inc_target = m.group(2)
        candidate = (file_path.parent / inc_target).resolve()
        if not candidate.is_file():
            candidate = (base_dir / inc_target).resolve()
        if not candidate.is_file():
            out_lines.append(line)
            continue
        inc_rel = candidate.relative_to(base_dir).as_posix()
        # Codebooks and mode tables under books/ and modes/ are static data headers
        # included by vorbisenc.c and may be included once each cleanly.
        if not allow_multiple and inc_rel in included_once:
            out_lines.append(f"/* [amalgam] already included: {inc_rel} */\n")
            continue
        if not allow_multiple:
            included_once.add(inc_rel)
        out_lines.append(f"/* ===== BEGIN HEADER: {inc_rel} ===== */\n")
        out_lines.append(
            _inline_local_includes(
                candidate,
                base_dir,
                included_once,
                manifest,
                allow_multiple=allow_multiple,
            )
        )
        out_lines.append(f"/* ===== END HEADER: {inc_rel} ===== */\n")
    return "".join(out_lines)


def amalgamate_ogg(ogg_source: Path, ogg_output: Path) -> None:
    src_dir = ogg_source / "src"
    inc_dir = ogg_source / "include" / "ogg"
    license_path = ogg_source / "COPYING"

    license_text = _normalize_newlines(license_path.read_text(encoding="utf-8"))
    ogg_h_text = _normalize_newlines((inc_dir / "ogg.h").read_text(encoding="utf-8"))
    os_types_h_text = _render_portable_os_types_h()

    manifest: dict[str, str] = {
        "COPYING": _sha256_text(license_text),
        "include/ogg/ogg.h": _sha256_text(ogg_h_text),
    }
    included_once: set[str] = set()
    body_parts: list[str] = []

    for c_name in OGG_C_SOURCES:
        c_path = src_dir / c_name
        inlined = _inline_local_includes(c_path, src_dir, included_once, manifest)
        body_parts.append(f"/* ===== BEGIN SOURCE: {c_name} ===== */\n")
        body_parts.append(inlined)
        body_parts.append(f"\n/* ===== END SOURCE: {c_name} ===== */\n\n")

    header_lines = [
        "/*\n",
        " * libogg 1.3.5 deterministic amalgamation for Linkpoint-Android.\n",
        " *\n",
        " * Generated by: tools/audio/amalgamate_ogg_vorbis.py\n",
        " * License: BSD-3-Clause (see LICENSE in this directory)\n",
        " *\n",
        " * Input file SHA-256 manifest:\n",
    ]
    for rel in sorted(manifest):
        header_lines.append(f" *   {manifest[rel]}  {rel}\n")
    header_lines.append(" */\n\n")

    amalgam_text = "".join(header_lines) + "".join(body_parts)

    (ogg_output / "ogg").mkdir(parents=True, exist_ok=True)
    (ogg_output / "LICENSE").write_text(license_text, encoding="utf-8")
    (ogg_output / "ogg" / "ogg.h").write_text(ogg_h_text, encoding="utf-8")
    (ogg_output / "ogg" / "os_types.h").write_text(os_types_h_text, encoding="utf-8")
    (ogg_output / "ogg_amalgam.c").write_text(amalgam_text, encoding="utf-8")


def amalgamate_vorbis(vorbis_source: Path, vorbis_output: Path) -> None:
    lib_dir = vorbis_source / "lib"
    inc_dir = vorbis_source / "include" / "vorbis"
    license_path = vorbis_source / "COPYING"

    license_text = _normalize_newlines(license_path.read_text(encoding="utf-8"))
    codec_h_text = _normalize_newlines((inc_dir / "codec.h").read_text(encoding="utf-8"))
    vorbisenc_h_text = _normalize_newlines((inc_dir / "vorbisenc.h").read_text(encoding="utf-8"))

    manifest: dict[str, str] = {
        "COPYING": _sha256_text(license_text),
        "include/vorbis/codec.h": _sha256_text(codec_h_text),
        "include/vorbis/vorbisenc.h": _sha256_text(vorbisenc_h_text),
    }

    # Include core internal headers once up front so structs/macros are visible across all TUs.
    included_once: set[str] = set()
    body_parts: list[str] = []

    for c_name in VORBIS_C_SOURCES:
        c_path = lib_dir / c_name
        inlined = _inline_local_includes(c_path, lib_dir, included_once, manifest)
        renames = VORBIS_STATIC_RENAMES.get(c_name, ())
        if renames:
            inlined = _apply_word_renames(inlined, renames)
        body_parts.append(f"/* ===== BEGIN SOURCE: {c_name} ===== */\n")
        body_parts.append(inlined)
        body_parts.append(f"\n/* ===== END SOURCE: {c_name} ===== */\n\n")

    header_lines = [
        "/*\n",
        " * libvorbis + libvorbisenc 1.3.7 deterministic amalgamation for Linkpoint-Android.\n",
        " *\n",
        " * Generated by: tools/audio/amalgamate_ogg_vorbis.py\n",
        " * License: BSD-3-Clause (see LICENSE in this directory)\n",
        " *\n",
        " * Input file SHA-256 manifest:\n",
    ]
    for rel in sorted(manifest):
        header_lines.append(f" *   {manifest[rel]}  {rel}\n")
    header_lines.append(" */\n\n")

    amalgam_text = "".join(header_lines) + "".join(body_parts)

    (vorbis_output / "vorbis").mkdir(parents=True, exist_ok=True)
    (vorbis_output / "LICENSE").write_text(license_text, encoding="utf-8")
    (vorbis_output / "vorbis" / "codec.h").write_text(codec_h_text, encoding="utf-8")
    (vorbis_output / "vorbis" / "vorbisenc.h").write_text(vorbisenc_h_text, encoding="utf-8")
    (vorbis_output / "vorbis_amalgam.c").write_text(amalgam_text, encoding="utf-8")


def main(argv: list[str] | None = None) -> int:
    repo_root = Path(__file__).resolve().parents[2]
    parser = argparse.ArgumentParser(
        prog="amalgamate_ogg_vorbis",
        description="Deterministically amalgamate libogg and libvorbis/libvorbisenc for Linkpoint-Android.",
    )
    parser.add_argument("--ogg-source", type=Path, required=True)
    parser.add_argument("--vorbis-source", type=Path, required=True)
    parser.add_argument(
        "--ogg-output",
        type=Path,
        default=repo_root / "app/src/main/cpp/third_party/ogg",
    )
    parser.add_argument(
        "--vorbis-output",
        type=Path,
        default=repo_root / "app/src/main/cpp/third_party/vorbis",
    )
    args = parser.parse_args(argv)

    amalgamate_ogg(args.ogg_source.resolve(), args.ogg_output.resolve())
    amalgamate_vorbis(args.vorbis_source.resolve(), args.vorbis_output.resolve())
    print(f"[amalgamate_ogg_vorbis] Wrote libogg to {args.ogg_output} and libvorbis to {args.vorbis_output}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
