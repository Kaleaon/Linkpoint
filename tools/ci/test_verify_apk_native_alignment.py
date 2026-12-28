#!/usr/bin/env python3
"""Unit tests for tools/ci/verify_apk_native_alignment.py."""

from __future__ import annotations

import os
import stat
import struct
import subprocess
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import verify_apk_native_alignment as verifier  # noqa: E402


def build_minimal_elf64(load_alignments: list[int], endian: str = "<") -> bytes:
    """Construct a minimal ELF64 binary with PT_LOAD program headers using given p_align values."""
    e_ident = bytearray(16)
    e_ident[0:4] = b"\x7fELF"
    e_ident[4] = verifier.ELFCLASS64
    e_ident[5] = verifier.ELFDATA2LSB if endian == "<" else verifier.ELFDATA2MSB
    e_ident[6] = 1  # EV_CURRENT

    e_ehsize = 64
    e_phentsize = 56
    e_phnum = len(load_alignments)
    e_phoff = e_ehsize if e_phnum > 0 else 0

    ehdr_rest = struct.pack(
        f"{endian}HHIQQQIHHHHHH",
        3,  # e_type = ET_DYN
        183,  # e_machine = EM_AARCH64
        1,  # e_version
        0,  # e_entry
        e_phoff,
        0,  # e_shoff
        0,  # e_flags
        e_ehsize,
        e_phentsize,
        e_phnum,
        0,  # e_shentsize
        0,  # e_shnum
        0,  # e_shstrndx
    )

    phdrs = bytearray()
    for p_align in load_alignments:
        phdrs.extend(
            struct.pack(
                f"{endian}IIQQQQQQ",
                verifier.PT_LOAD,  # p_type
                5,  # p_flags (PF_R | PF_X)
                0,  # p_offset
                0,  # p_vaddr
                0,  # p_paddr
                0x100,  # p_filesz
                0x100,  # p_memsz
                p_align,
            )
        )

    return bytes(e_ident) + ehdr_rest + bytes(phdrs)


def build_minimal_elf32() -> bytes:
    """Construct a minimal 32-bit ELF header placeholder for armeabi-v7a."""
    header = bytearray(52)
    header[0:4] = b"\x7fELF"
    header[4] = 1  # ELFCLASS32
    header[5] = 1  # ELFDATA2LSB
    header[6] = 1  # EV_CURRENT
    return bytes(header)


def create_apk(dest: Path, entries: dict[str, bytes]) -> Path:
    """Write a synthetic APK zip archive with uncompressed .so entries."""
    with zipfile.ZipFile(dest, "w", compression=zipfile.ZIP_STORED) as zf:
        zf.writestr("AndroidManifest.xml", b"manifest")
        for name, payload in entries.items():
            zf.writestr(name, payload)
    return dest


def create_stub_executable(dest: Path, exit_code: int = 0, stderr: str = "") -> Path:
    """Create a tiny executable script for CLI zipalign testing."""
    script = "#!/usr/bin/env sh\n"
    if stderr:
        script += f'echo "{stderr}" >&2\n'
    script += f"exit {exit_code}\n"
    dest.write_text(script, encoding="utf-8")
    dest.chmod(dest.stat().st_mode | stat.S_IXUSR | stat.S_IXGRP | stat.S_IXOTH)
    return dest


class VerifyApkNativeAlignmentTest(unittest.TestCase):
    def _make_passing_runner(self) -> tuple[list[list[str]], object]:
        calls: list[list[str]] = []

        def fake_runner(cmd: list[str], **_kwargs: object) -> subprocess.CompletedProcess[str]:
            calls.append(cmd)
            return subprocess.CompletedProcess(cmd, 0, stdout="Verification succesful\n", stderr="")

        return calls, fake_runner

    def test_passing_release_apk_with_16kb_and_64kb_segments(self) -> None:
        tmpdir = Path(self.enterContext(tempfile.TemporaryDirectory()))
        apk = create_apk(
            tmpdir / "app-release.apk",
            {
                "lib/arm64-v8a/liblinkpoint_texcomp.so": build_minimal_elf64([0x4000, 0x4000]),
                "lib/arm64-v8a/libfilament-jni.so": build_minimal_elf64([0x10000]),
                "lib/armeabi-v7a/liblinkpoint_texcomp.so": build_minimal_elf32(),
                "lib/armeabi-v7a/libfilament-jni.so": build_minimal_elf32(),
            },
        )
        fake_zipalign = create_stub_executable(tmpdir / "zipalign")
        calls, fake_runner = self._make_passing_runner()

        result = verifier.verify_apk(
            apk,
            expected_abis=("arm64-v8a", "armeabi-v7a"),
            zipalign_override=fake_zipalign,
            runner=fake_runner,  # type: ignore[arg-type]
        )

        self.assertTrue(result.ok, msg=f"Unexpected errors: {result.errors}")
        self.assertEqual(result.abis_found, ("arm64-v8a", "armeabi-v7a"))
        self.assertEqual(result.checked_64bit_libs, 2)
        self.assertEqual(calls, [[str(fake_zipalign), "-c", "-P", "16", "4", str(apk)]])

    def test_fails_on_unexpected_abi_directory(self) -> None:
        tmpdir = Path(self.enterContext(tempfile.TemporaryDirectory()))
        apk = create_apk(
            tmpdir / "app-release.apk",
            {
                "lib/arm64-v8a/libfoo.so": build_minimal_elf64([0x4000]),
                "lib/armeabi-v7a/libfoo.so": build_minimal_elf32(),
                "lib/x86_64/libfoo.so": build_minimal_elf64([0x4000]),
            },
        )
        fake_zipalign = create_stub_executable(tmpdir / "zipalign")
        _, fake_runner = self._make_passing_runner()

        result = verifier.verify_apk(
            apk,
            expected_abis=("arm64-v8a", "armeabi-v7a"),
            zipalign_override=fake_zipalign,
            runner=fake_runner,  # type: ignore[arg-type]
        )

        self.assertFalse(result.ok)
        self.assertTrue(
            any("Unexpected ABI directory(ies) in lib/: x86_64" in err for err in result.errors),
            msg=result.errors,
        )

    def test_fails_on_missing_expected_abi(self) -> None:
        tmpdir = Path(self.enterContext(tempfile.TemporaryDirectory()))
        apk = create_apk(
            tmpdir / "app-release.apk",
            {
                "lib/arm64-v8a/libfoo.so": build_minimal_elf64([0x4000]),
            },
        )
        fake_zipalign = create_stub_executable(tmpdir / "zipalign")
        _, fake_runner = self._make_passing_runner()

        result = verifier.verify_apk(
            apk,
            expected_abis=("arm64-v8a", "armeabi-v7a"),
            zipalign_override=fake_zipalign,
            runner=fake_runner,  # type: ignore[arg-type]
        )

        self.assertFalse(result.ok)
        self.assertTrue(
            any("Missing expected ABI directory(ies) in lib/: armeabi-v7a" in err for err in result.errors),
            msg=result.errors,
        )

    def test_fails_on_abi_library_parity_mismatch(self) -> None:
        tmpdir = Path(self.enterContext(tempfile.TemporaryDirectory()))
        apk = create_apk(
            tmpdir / "app-release.apk",
            {
                "lib/arm64-v8a/libfoo.so": build_minimal_elf64([0x4000]),
                "lib/arm64-v8a/libbar.so": build_minimal_elf64([0x4000]),
                "lib/armeabi-v7a/libfoo.so": build_minimal_elf32(),
            },
        )
        fake_zipalign = create_stub_executable(tmpdir / "zipalign")
        _, fake_runner = self._make_passing_runner()

        result = verifier.verify_apk(
            apk,
            expected_abis=("arm64-v8a", "armeabi-v7a"),
            zipalign_override=fake_zipalign,
            runner=fake_runner,  # type: ignore[arg-type]
        )

        self.assertFalse(result.ok)
        self.assertTrue(
            any("ABI parity mismatch in lib/armeabi-v7a/" in err and "libbar.so" in err for err in result.errors),
            msg=result.errors,
        )

    def test_fails_on_4kb_aligned_arm64_pt_load_segment(self) -> None:
        tmpdir = Path(self.enterContext(tempfile.TemporaryDirectory()))
        apk = create_apk(
            tmpdir / "app-release.apk",
            {
                "lib/arm64-v8a/libbad.so": build_minimal_elf64([0x4000, 0x1000]),
                "lib/armeabi-v7a/libbad.so": build_minimal_elf32(),
            },
        )
        fake_zipalign = create_stub_executable(tmpdir / "zipalign")
        _, fake_runner = self._make_passing_runner()

        result = verifier.verify_apk(
            apk,
            expected_abis=("arm64-v8a", "armeabi-v7a"),
            zipalign_override=fake_zipalign,
            runner=fake_runner,  # type: ignore[arg-type]
        )

        self.assertFalse(result.ok)
        self.assertTrue(
            any("lib/arm64-v8a/libbad.so" in err and "p_align=0x1000" in err for err in result.errors),
            msg=result.errors,
        )

    def test_fails_on_4kb_aligned_x86_64_pt_load_segment(self) -> None:
        tmpdir = Path(self.enterContext(tempfile.TemporaryDirectory()))
        apk = create_apk(
            tmpdir / "app-debug.apk",
            {
                "lib/arm64-v8a/libfoo.so": build_minimal_elf64([0x4000]),
                "lib/x86_64/libfoo.so": build_minimal_elf64([0x1000]),
            },
        )
        fake_zipalign = create_stub_executable(tmpdir / "zipalign")
        _, fake_runner = self._make_passing_runner()

        result = verifier.verify_apk(
            apk,
            expected_abis=("arm64-v8a", "x86_64"),
            zipalign_override=fake_zipalign,
            runner=fake_runner,  # type: ignore[arg-type]
        )

        self.assertFalse(result.ok)
        self.assertTrue(
            any("lib/x86_64/libfoo.so" in err and "p_align=0x1000" in err for err in result.errors),
            msg=result.errors,
        )

    def test_fails_on_non_elf64_binary_in_arm64_dir(self) -> None:
        tmpdir = Path(self.enterContext(tempfile.TemporaryDirectory()))
        apk = create_apk(
            tmpdir / "app-release.apk",
            {
                "lib/arm64-v8a/libbroken.so": build_minimal_elf32() + b"\x00" * 32,
                "lib/armeabi-v7a/libbroken.so": build_minimal_elf32(),
            },
        )
        fake_zipalign = create_stub_executable(tmpdir / "zipalign")
        _, fake_runner = self._make_passing_runner()

        result = verifier.verify_apk(
            apk,
            expected_abis=("arm64-v8a", "armeabi-v7a"),
            zipalign_override=fake_zipalign,
            runner=fake_runner,  # type: ignore[arg-type]
        )

        self.assertFalse(result.ok)
        self.assertTrue(
            any("expected ELF64" in err for err in result.errors),
            msg=result.errors,
        )

    def test_fails_when_zipalign_exits_nonzero(self) -> None:
        tmpdir = Path(self.enterContext(tempfile.TemporaryDirectory()))
        apk = create_apk(
            tmpdir / "app-release.apk",
            {
                "lib/arm64-v8a/libfoo.so": build_minimal_elf64([0x4000]),
                "lib/armeabi-v7a/libfoo.so": build_minimal_elf32(),
            },
        )
        fake_zipalign = create_stub_executable(tmpdir / "zipalign")

        def failing_runner(cmd: list[str], **_kwargs: object) -> subprocess.CompletedProcess[str]:
            return subprocess.CompletedProcess(cmd, 1, stdout="", stderr="Verification FAILED")

        result = verifier.verify_apk(
            apk,
            expected_abis=("arm64-v8a", "armeabi-v7a"),
            zipalign_override=fake_zipalign,
            runner=failing_runner,  # type: ignore[arg-type]
        )

        self.assertFalse(result.ok)
        self.assertTrue(
            any("zipalign -c -P 16 4 failed with exit code 1" in err for err in result.errors),
            msg=result.errors,
        )

    def test_resolve_zipalign_prefers_build_tools_37_0_0(self) -> None:
        tmpdir = Path(self.enterContext(tempfile.TemporaryDirectory()))
        bt35 = tmpdir / "build-tools" / "35.0.0"
        bt37 = tmpdir / "build-tools" / "37.0.0"
        bt35.mkdir(parents=True)
        bt37.mkdir(parents=True)
        create_stub_executable(bt35 / "zipalign")
        z37 = create_stub_executable(bt37 / "zipalign")

        resolved = verifier.resolve_zipalign(sdk_dir=tmpdir, env={})
        self.assertEqual(resolved, z37)

    def test_cli_main_exit_codes(self) -> None:
        tmpdir = Path(self.enterContext(tempfile.TemporaryDirectory()))
        apk = create_apk(
            tmpdir / "app-release.apk",
            {
                "lib/arm64-v8a/libfoo.so": build_minimal_elf64([0x4000]),
                "lib/armeabi-v7a/libfoo.so": build_minimal_elf32(),
            },
        )
        ok_zipalign = create_stub_executable(tmpdir / "zipalign-ok", exit_code=0)
        bad_zipalign = create_stub_executable(tmpdir / "zipalign-bad", exit_code=1, stderr="misaligned")

        self.assertEqual(
            verifier.main(["--zipalign", str(ok_zipalign), str(apk)]),
            0,
        )
        self.assertEqual(
            verifier.main(["--zipalign", str(bad_zipalign), str(apk)]),
            1,
        )

    def test_default_max_apk_bytes_matches_210_mib_ceiling(self) -> None:
        self.assertEqual(verifier.DEFAULT_MAX_APK_BYTES, 220_200_960)

    def test_passes_when_apk_size_is_under_and_at_max_apk_bytes(self) -> None:
        tmpdir = Path(self.enterContext(tempfile.TemporaryDirectory()))
        apk = create_apk(
            tmpdir / "app-release.apk",
            {
                "lib/arm64-v8a/libfoo.so": build_minimal_elf64([0x4000]),
                "lib/armeabi-v7a/libfoo.so": build_minimal_elf32(),
            },
        )
        apk_size = apk.stat().st_size
        fake_zipalign = create_stub_executable(tmpdir / "zipalign")
        _, fake_runner = self._make_passing_runner()

        for limit in (apk_size, apk_size + 1024, verifier.DEFAULT_MAX_APK_BYTES):
            with self.subTest(max_apk_bytes=limit):
                result = verifier.verify_apk(
                    apk,
                    expected_abis=("arm64-v8a", "armeabi-v7a"),
                    zipalign_override=fake_zipalign,
                    runner=fake_runner,  # type: ignore[arg-type]
                    max_apk_bytes=limit,
                )
                self.assertTrue(result.ok, msg=f"Unexpected errors: {result.errors}")
                self.assertEqual(result.apk_size_bytes, apk_size)

        self.assertEqual(
            verifier.main(["--zipalign", str(fake_zipalign), "--max-apk-bytes", str(apk_size), str(apk)]),
            0,
        )

    def test_fails_when_apk_size_exceeds_max_apk_bytes(self) -> None:
        tmpdir = Path(self.enterContext(tempfile.TemporaryDirectory()))
        apk = create_apk(
            tmpdir / "app-release.apk",
            {
                "lib/arm64-v8a/libfoo.so": build_minimal_elf64([0x4000]),
                "lib/armeabi-v7a/libfoo.so": build_minimal_elf32(),
            },
        )
        apk_size = apk.stat().st_size
        limit = apk_size - 1
        fake_zipalign = create_stub_executable(tmpdir / "zipalign")
        _, fake_runner = self._make_passing_runner()

        result = verifier.verify_apk(
            apk,
            expected_abis=("arm64-v8a", "armeabi-v7a"),
            zipalign_override=fake_zipalign,
            runner=fake_runner,  # type: ignore[arg-type]
            max_apk_bytes=limit,
        )

        self.assertFalse(result.ok)
        self.assertEqual(result.apk_size_bytes, apk_size)
        self.assertTrue(
            any("exceeds budget" in err and f"{apk_size:,} bytes" in err for err in result.errors),
            msg=result.errors,
        )
        self.assertEqual(
            verifier.main(["--zipalign", str(fake_zipalign), "--max-apk-bytes", str(limit), str(apk)]),
            1,
        )

    def test_rejects_empty_apk(self) -> None:
        tmpdir = Path(self.enterContext(tempfile.TemporaryDirectory()))
        empty_apk = tmpdir / "empty.apk"
        empty_apk.write_bytes(b"")
        fake_zipalign = create_stub_executable(tmpdir / "zipalign")
        _, fake_runner = self._make_passing_runner()

        result = verifier.verify_apk(
            empty_apk,
            expected_abis=("arm64-v8a", "armeabi-v7a"),
            zipalign_override=fake_zipalign,
            runner=fake_runner,  # type: ignore[arg-type]
            max_apk_bytes=220200960,
        )

        self.assertFalse(result.ok)
        self.assertEqual(result.apk_size_bytes, 0)
        self.assertTrue(
            any("empty (0 bytes)" in err for err in result.errors),
            msg=result.errors,
        )
        self.assertEqual(
            verifier.main(["--zipalign", str(fake_zipalign), "--max-apk-bytes", "220200960", str(empty_apk)]),
            1,
        )

    def test_rejects_invalid_max_apk_bytes(self) -> None:
        tmpdir = Path(self.enterContext(tempfile.TemporaryDirectory()))
        apk = create_apk(
            tmpdir / "app-release.apk",
            {
                "lib/arm64-v8a/libfoo.so": build_minimal_elf64([0x4000]),
                "lib/armeabi-v7a/libfoo.so": build_minimal_elf32(),
            },
        )
        fake_zipalign = create_stub_executable(tmpdir / "zipalign")
        _, fake_runner = self._make_passing_runner()

        for invalid_value in (0, -1, -220200960):
            with self.assertRaises(ValueError):
                verifier.verify_apk(
                    apk,
                    expected_abis=("arm64-v8a", "armeabi-v7a"),
                    zipalign_override=fake_zipalign,
                    runner=fake_runner,  # type: ignore[arg-type]
                    max_apk_bytes=invalid_value,
                )
            self.assertEqual(
                verifier.main(
                    ["--zipalign", str(fake_zipalign), "--max-apk-bytes", str(invalid_value), str(apk)]
                ),
                2,
            )


if __name__ == "__main__":
    unittest.main()
