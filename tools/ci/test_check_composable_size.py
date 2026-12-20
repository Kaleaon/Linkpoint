"""Unit tests for tools/ci/check_composable_size.py."""

from __future__ import annotations

import sys
import tempfile
import unittest
from pathlib import Path

_TOOLS_CI_DIR = str(Path(__file__).resolve().parent)
if _TOOLS_CI_DIR not in sys.path:
    sys.path.insert(0, _TOOLS_CI_DIR)

from check_composable_size import (
    ALLOWLIST_REL_PATH,
    check_composable_sizes,
    format_allowlist,
    scan_composable_functions_in_source,
)


def _make_composable(name: str, body_lines: int) -> str:
    body = "\n".join(f"    val x{i} = {i}" for i in range(body_lines))
    return f"@Composable\nfun {name}() {{\n{body}\n}}\n"


class CheckComposableSizeTest(unittest.TestCase):
    def test_counts_block_composable_and_ignores_braces_in_strings_and_comments(self) -> None:
        source = (
            "@Composable\n"
            "fun SampleScreen() {\n"
            '    val s = "} not a closing brace {"\n'
            "    // } comment brace\n"
            "    /* } block comment brace */\n"
            "    val ok = 1\n"
            "}\n"
        )
        found = scan_composable_functions_in_source(source)
        self.assertEqual(found, [("SampleScreen", 2, 7, 6)])

    def test_ignores_expression_body_composables(self) -> None:
        source = "@Composable\nfun Tiny() = Unit\n"
        found = scan_composable_functions_in_source(source)
        self.assertEqual(found, [])

    def test_rejects_unlisted_oversized_composable(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            src_dir = root / "app/src/main/kotlin/app/linkpoint/viewer/ui"
            src_dir.mkdir(parents=True)
            (src_dir / "BigScreen.kt").write_text(
                _make_composable("BigScreen", 25), encoding="utf-8"
            )
            allowlist = root / ALLOWLIST_REL_PATH
            allowlist.parent.mkdir(parents=True)
            allowlist.write_text(format_allowlist({}), encoding="utf-8")

            errors, oversized, _ = check_composable_sizes(root, max_lines=20)
            self.assertEqual(len(oversized), 1)
            self.assertTrue(any("unlisted oversized @Composable" in e for e in errors))

    def test_accepts_allowlisted_within_ceiling_and_rejects_growth_or_stale(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            src_dir = root / "app/src/main/kotlin/app/linkpoint/viewer/ui"
            src_dir.mkdir(parents=True)
            kt_file = src_dir / "LegacyScreen.kt"
            kt_file.write_text(_make_composable("LegacyScreen", 25), encoding="utf-8")
            key = "app/src/main/kotlin/app/linkpoint/viewer/ui/LegacyScreen.kt:LegacyScreen"

            allowlist = root / ALLOWLIST_REL_PATH
            allowlist.parent.mkdir(parents=True)
            allowlist.write_text(format_allowlist({key: 27}), encoding="utf-8")

            errors, _, _ = check_composable_sizes(root, max_lines=20)
            self.assertEqual(errors, [])

            # Growing above ceiling fails
            kt_file.write_text(_make_composable("LegacyScreen", 30), encoding="utf-8")
            errors, _, _ = check_composable_sizes(root, max_lines=20)
            self.assertTrue(any("grew to" in e for e in errors))

            # Shrinking below threshold makes allowlist entry stale
            kt_file.write_text(_make_composable("LegacyScreen", 10), encoding="utf-8")
            errors, _, _ = check_composable_sizes(root, max_lines=20)
            self.assertTrue(any("stale allowlist entry" in e for e in errors))

    def test_rejects_unlisted_oversized_wear_composable(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            wear_dir = root / "wear/src/main/kotlin/app/linkpoint/wear/ui"
            wear_dir.mkdir(parents=True)
            (wear_dir / "OversizedWearScreen.kt").write_text(
                _make_composable("OversizedWearScreen", 25), encoding="utf-8"
            )
            allowlist = root / ALLOWLIST_REL_PATH
            allowlist.parent.mkdir(parents=True)
            allowlist.write_text(format_allowlist({}), encoding="utf-8")

            errors, oversized, _ = check_composable_sizes(root, max_lines=20)
            expected_key = (
                "wear/src/main/kotlin/app/linkpoint/wear/ui/OversizedWearScreen.kt"
                ":OversizedWearScreen"
            )
            self.assertIn(expected_key, oversized)
            self.assertTrue(
                any(
                    "unlisted oversized @Composable" in e and expected_key in e
                    for e in errors
                )
            )

    def test_wear_composable_allowlist_ceiling_and_growth_rejection(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            wear_dir = root / "wear/src/main/kotlin/app/linkpoint/wear/ui"
            wear_dir.mkdir(parents=True)
            kt_file = wear_dir / "LegacyWearScreen.kt"
            kt_file.write_text(_make_composable("LegacyWearScreen", 25), encoding="utf-8")
            key = (
                "wear/src/main/kotlin/app/linkpoint/wear/ui/LegacyWearScreen.kt"
                ":LegacyWearScreen"
            )

            allowlist = root / ALLOWLIST_REL_PATH
            allowlist.parent.mkdir(parents=True)
            allowlist.write_text(format_allowlist({key: 27}), encoding="utf-8")

            errors, _, _ = check_composable_sizes(root, max_lines=20)
            self.assertEqual(errors, [])

            # Growing above ceiling fails
            kt_file.write_text(_make_composable("LegacyWearScreen", 30), encoding="utf-8")
            errors, _, _ = check_composable_sizes(root, max_lines=20)
            self.assertTrue(any("grew to" in e and key in e for e in errors))


if __name__ == "__main__":
    unittest.main()
