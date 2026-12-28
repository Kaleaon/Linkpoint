#!/usr/bin/env python3
"""Pack the bundled Second Life built-in `.anim` assets into one resource file.

The 27 individual files under `core/src/main/resources/avatar/anims/` count
against the 999-file minimal import-build budget (docs/IMPORT-BUILD.md), so
they ship as a single deterministic pack,
`core/src/main/resources/avatar/anims.pack`, parsed by `BundledAnims.kt`.

Pack format v1 (all header lines ASCII, LF-terminated):
    LINKPOINT-ANIMS-PACK-1\n
    <filename> <byte-length> <sha256-hex>\n<raw .anim bytes>\n   (per entry, sorted by filename)

Usage:
    python3 tools/avatar/pack_bundled_anims.py \
        --source-dir /path/to/anims \
        --output core/src/main/resources/avatar/anims.pack
    python3 tools/avatar/pack_bundled_anims.py \
        --verify core/src/main/resources/avatar/anims.pack \
        --source-dir /path/to/anims
"""

from __future__ import annotations

import argparse
import hashlib
from pathlib import Path
import sys

MAGIC = b"LINKPOINT-ANIMS-PACK-1\n"


def pack(source_dir: Path) -> bytes:
    entries = sorted(source_dir.glob("*.anim"), key=lambda p: p.name)
    if not entries:
        raise SystemExit(f"no .anim files in {source_dir}")
    out = bytearray(MAGIC)
    for entry in entries:
        data = entry.read_bytes()
        digest = hashlib.sha256(data).hexdigest()
        out += f"{entry.name} {len(data)} {digest}\n".encode("ascii")
        out += data
        out += b"\n"
    return bytes(out)


def unpack(blob: bytes) -> dict[str, bytes]:
    if not blob.startswith(MAGIC):
        raise ValueError("bad pack magic")
    pos = len(MAGIC)
    entries: dict[str, bytes] = {}
    while pos < len(blob):
        newline = blob.index(b"\n", pos)
        name, length, digest = blob[pos:newline].decode("ascii").split(" ")
        start = newline + 1
        end = start + int(length)
        data = blob[start:end]
        if len(data) != int(length) or hashlib.sha256(data).hexdigest() != digest:
            raise ValueError(f"corrupt pack entry {name}")
        if blob[end : end + 1] != b"\n":
            raise ValueError(f"missing separator after {name}")
        entries[name] = data
        pos = end + 1
    return entries


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source-dir", type=Path, required=True)
    parser.add_argument("--output", type=Path)
    parser.add_argument("--verify", type=Path)
    args = parser.parse_args()

    if args.verify is not None:
        entries = unpack(args.verify.read_bytes())
        expected = {p.name: p.read_bytes() for p in args.source_dir.glob("*.anim")}
        if entries != expected:
            print("pack does not match source dir", file=sys.stderr)
            return 1
        print(f"verified {len(entries)} entries in {args.verify}")
        return 0

    if args.output is None:
        parser.error("--output is required unless --verify is given")
    blob = pack(args.source_dir)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_bytes(blob)
    print(f"wrote {args.output} ({len(blob)} bytes)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
