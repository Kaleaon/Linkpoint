#!/usr/bin/env python3
"""Unit and Git integration tests for tools/ci/merge_strings_xml.py."""

from __future__ import annotations

import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

SCRIPT_DIR = Path(__file__).resolve().parent
MERGE_SCRIPT = SCRIPT_DIR / "merge_strings_xml.py"
SORT_SCRIPT = SCRIPT_DIR / "sort_string_catalogs.py"


class MergeStringsXmlTest(unittest.TestCase):
    def _run_driver(
        self,
        base: str,
        ours: str,
        theirs: str,
        *,
        marker_size: int | None = None,
    ) -> tuple[subprocess.CompletedProcess[str], str]:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            base_path = root / "base.xml"
            ours_path = root / "ours.xml"
            theirs_path = root / "theirs.xml"
            base_path.write_text(base, encoding="utf-8", newline="")
            ours_path.write_text(ours, encoding="utf-8", newline="")
            theirs_path.write_text(theirs, encoding="utf-8", newline="")

            cmd = [sys.executable, str(MERGE_SCRIPT), str(base_path), str(ours_path), str(theirs_path)]
            if marker_size is not None:
                cmd.append(str(marker_size))

            result = subprocess.run(cmd, capture_output=True, text=True, check=False)
            merged_bytes = ours_path.read_bytes()
            return result, merged_bytes.decode("utf-8")

    def _assert_sorted_valid_catalog(self, xml_text: str) -> None:
        self.assertNotIn("\r", xml_text, msg="Expected LF-only line endings")
        with tempfile.TemporaryDirectory() as tmp:
            res_dir = Path(tmp) / "res"
            values = res_dir / "values"
            values.mkdir(parents=True)
            (values / "strings_test.xml").write_text(xml_text, encoding="utf-8", newline="\n")
            check = subprocess.run(
                [sys.executable, str(SORT_SCRIPT), "--check", "--res-dir", str(res_dir)],
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertEqual(check.returncode, 0, msg=f"sort check failed:\n{check.stderr}")

    def test_disjoint_insertions_at_same_alphabetical_slot_merge_cleanly(self) -> None:
        base = (
            '<?xml version="1.0" encoding="utf-8"?>\n'
            '<resources xmlns:tools="http://schemas.android.com/tools">\n'
            '    <string name="alpha" translatable="false">Alpha</string>\n'
            '    <string name="zeta">Zeta &amp; \\"end\\"</string>\n'
            '</resources>\n'
        )
        ours = (
            '<?xml version="1.0" encoding="utf-8"?>\n'
            '<resources xmlns:tools="http://schemas.android.com/tools">\n'
            '    <string name="alpha" translatable="false">Alpha</string>\n'
            '    <string name="event_reminder_cross_grid_body">Switch grids?</string>\n'
            '    <string name="zeta">Zeta &amp; \\"end\\"</string>\n'
            '</resources>\n'
        )
        theirs = (
            '<?xml version="1.0" encoding="utf-8"?>\n'
            '<resources xmlns:tools="http://schemas.android.com/tools">\n'
            '    <string name="alpha" translatable="false">Alpha</string>\n'
            '    <string name="event_reminder_exact_alarm_hint" formatted="false">100% exact</string>\n'
            '    <string name="zeta">Zeta &amp; \\"end\\"</string>\n'
            '</resources>\n'
        )

        result, merged = self._run_driver(base, ours, theirs)
        self.assertEqual(result.returncode, 0, msg=result.stderr)
        self.assertEqual(
            merged,
            '<?xml version="1.0" encoding="utf-8"?>\n'
            '<resources xmlns:tools="http://schemas.android.com/tools">\n'
            '    <string name="alpha" translatable="false">Alpha</string>\n'
            '    <string name="event_reminder_cross_grid_body">Switch grids?</string>\n'
            '    <string name="event_reminder_exact_alarm_hint" formatted="false">100% exact</string>\n'
            '    <string name="zeta">Zeta &amp; \\"end\\"</string>\n'
            '</resources>\n',
        )
        self._assert_sorted_valid_catalog(merged)

    def test_adjacent_line_edits_merge_cleanly(self) -> None:
        base = (
            '<resources>\n'
            '    <string name="key_a">A base</string>\n'
            '    <string name="key_b">B base</string>\n'
            '    <string name="key_c">C base</string>\n'
            '</resources>\n'
        )
        ours = (
            '<resources>\n'
            '    <string name="key_a">A ours</string>\n'
            '    <string name="key_b">B base</string>\n'
            '    <string name="key_c">C base</string>\n'
            '</resources>\n'
        )
        theirs = (
            '<resources>\n'
            '    <string name="key_a">A base</string>\n'
            '    <string name="key_b">B theirs</string>\n'
            '    <string name="key_c">C base</string>\n'
            '</resources>\n'
        )

        result, merged = self._run_driver(base, ours, theirs)
        self.assertEqual(result.returncode, 0, msg=result.stderr)
        self.assertEqual(
            merged,
            '<resources>\n'
            '    <string name="key_a">A ours</string>\n'
            '    <string name="key_b">B theirs</string>\n'
            '    <string name="key_c">C base</string>\n'
            '</resources>\n',
        )
        self._assert_sorted_valid_catalog(merged)

    def test_identical_edits_and_identical_additions_merge_cleanly(self) -> None:
        base = (
            '<resources>\n'
            '    <string name="existing">Old</string>\n'
            '</resources>\n'
        )
        updated = (
            '<resources>\n'
            '    <string name="added">Shared new</string>\n'
            '    <string name="existing">Shared updated</string>\n'
            '</resources>\n'
        )

        result, merged = self._run_driver(base, updated, updated)
        self.assertEqual(result.returncode, 0, msg=result.stderr)
        self.assertEqual(merged, updated)
        self._assert_sorted_valid_catalog(merged)

    def test_one_sided_and_both_sided_deletions_merge_cleanly(self) -> None:
        base = (
            '<resources>\n'
            '    <string name="delete_both">Both</string>\n'
            '    <string name="delete_ours">Ours</string>\n'
            '    <string name="delete_theirs">Theirs</string>\n'
            '    <string name="keep">Keep</string>\n'
            '</resources>\n'
        )
        ours = (
            '<resources>\n'
            '    <string name="delete_theirs">Theirs</string>\n'
            '    <string name="keep">Keep</string>\n'
            '</resources>\n'
        )
        theirs = (
            '<resources>\n'
            '    <string name="delete_ours">Ours</string>\n'
            '    <string name="keep">Keep</string>\n'
            '</resources>\n'
        )

        result, merged = self._run_driver(base, ours, theirs)
        self.assertEqual(result.returncode, 0, msg=result.stderr)
        self.assertEqual(
            merged,
            '<resources>\n'
            '    <string name="keep">Keep</string>\n'
            '</resources>\n',
        )
        self._assert_sorted_valid_catalog(merged)

    def test_same_key_modify_conflict_marks_only_conflicting_entry(self) -> None:
        base = (
            '<resources>\n'
            '    <string name="a_clean">Base A</string>\n'
            '    <string name="m_conflict">Base M</string>\n'
            '    <string name="z_clean">Base Z</string>\n'
            '</resources>\n'
        )
        ours = (
            '<resources>\n'
            '    <string name="a_clean">Ours A</string>\n'
            '    <string name="m_conflict">Ours M</string>\n'
            '    <string name="z_clean">Base Z</string>\n'
            '</resources>\n'
        )
        theirs = (
            '<resources>\n'
            '    <string name="a_clean">Base A</string>\n'
            '    <string name="m_conflict">Theirs M</string>\n'
            '    <string name="z_clean">Theirs Z</string>\n'
            '</resources>\n'
        )

        result, merged = self._run_driver(base, ours, theirs, marker_size=9)
        self.assertEqual(result.returncode, 1)
        self.assertEqual(
            merged,
            '<resources>\n'
            '    <string name="a_clean">Ours A</string>\n'
            '<<<<<<<<< ours\n'
            '    <string name="m_conflict">Ours M</string>\n'
            '=========\n'
            '    <string name="m_conflict">Theirs M</string>\n'
            '>>>>>>>>> theirs\n'
            '    <string name="z_clean">Theirs Z</string>\n'
            '</resources>\n',
        )

    def test_edit_versus_delete_conflict_emits_markers_and_returns_one(self) -> None:
        base = (
            '<resources>\n'
            '    <string name="contested">Base</string>\n'
            '    <string name="other">Other</string>\n'
            '</resources>\n'
        )
        ours = (
            '<resources>\n'
            '    <string name="contested">Edited in ours</string>\n'
            '    <string name="other">Other</string>\n'
            '</resources>\n'
        )
        theirs = (
            '<resources>\n'
            '    <string name="other">Other</string>\n'
            '</resources>\n'
        )

        result, merged = self._run_driver(base, ours, theirs)
        self.assertEqual(result.returncode, 1)
        self.assertEqual(
            merged,
            '<resources>\n'
            '<<<<<<< ours\n'
            '    <string name="contested">Edited in ours</string>\n'
            '=======\n'
            '>>>>>>> theirs\n'
            '    <string name="other">Other</string>\n'
            '</resources>\n',
        )

    def test_plurals_blocks_merge_cleanly_and_detect_conflicts(self) -> None:
        base = (
            '<resources>\n'
            '    <plurals name="b_items">\n'
            '        <item quantity="one">%1$d item</item>\n'
            '        <item quantity="other">%1$d items</item>\n'
            '    </plurals>\n'
            '</resources>\n'
        )
        ours = (
            '<resources>\n'
            '    <plurals name="a_alerts">\n'
            '        <item quantity="one">%1$d alert</item>\n'
            '        <item quantity="other">%1$d alerts</item>\n'
            '    </plurals>\n'
            '    <plurals name="b_items">\n'
            '        <item quantity="one">%1$d item</item>\n'
            '        <item quantity="other">%1$d items</item>\n'
            '    </plurals>\n'
            '</resources>\n'
        )
        theirs = (
            '<resources>\n'
            '    <plurals name="b_items">\n'
            '        <item quantity="one">%1$d entry</item>\n'
            '        <item quantity="other">%1$d entries</item>\n'
            '    </plurals>\n'
            '    <string name="c_label">Done</string>\n'
            '</resources>\n'
        )

        result, merged = self._run_driver(base, ours, theirs)
        self.assertEqual(result.returncode, 0, msg=result.stderr)
        self.assertEqual(
            merged,
            '<resources>\n'
            '    <plurals name="a_alerts">\n'
            '        <item quantity="one">%1$d alert</item>\n'
            '        <item quantity="other">%1$d alerts</item>\n'
            '    </plurals>\n'
            '    <plurals name="b_items">\n'
            '        <item quantity="one">%1$d entry</item>\n'
            '        <item quantity="other">%1$d entries</item>\n'
            '    </plurals>\n'
            '    <string name="c_label">Done</string>\n'
            '</resources>\n',
        )
        self._assert_sorted_valid_catalog(merged)

    def test_malformed_xml_falls_back_to_git_merge_file(self) -> None:
        base = "<resources>\n    <string name=\"a\">base\n"
        ours = "<resources>\n    <string name=\"a\">ours\n"
        theirs = "<resources>\n    <string name=\"a\">theirs\n"

        result, merged = self._run_driver(base, ours, theirs)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("<<<<<<< ours", merged)
        self.assertIn("=======", merged)
        self.assertIn(">>>>>>> theirs", merged)

    def test_unsupported_root_element_falls_back_to_git_merge_file(self) -> None:
        base = "<manifest>\n    <item>base</item>\n</manifest>\n"
        ours = "<manifest>\n    <item>ours</item>\n</manifest>\n"
        theirs = "<manifest>\n    <item>theirs</item>\n</manifest>\n"

        result, merged = self._run_driver(base, ours, theirs)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("<<<<<<< ours", merged)
        self.assertIn(">>>>>>> theirs", merged)

    def test_git_merge_integration_via_gitattributes(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            repo = Path(tmp) / "repo"
            repo.mkdir()

            def git(*args: str, check: bool = True) -> subprocess.CompletedProcess[str]:
                return subprocess.run(
                    ["git", *args],
                    cwd=repo,
                    capture_output=True,
                    text=True,
                    check=check,
                )

            git("init")
            git("config", "user.name", "Test User")
            git("config", "user.email", "test@example.com")
            git("config", "commit.gpgsign", "false")
            git("config", "merge.android-strings.name", "Android string XML key-level merge driver")
            git(
                "config",
                "merge.android-strings.driver",
                f"{sys.executable} {MERGE_SCRIPT} %O %A %B %L",
            )

            (repo / ".gitattributes").write_text(
                "app/src/main/res/values*/strings*.xml merge=android-strings\n",
                encoding="utf-8",
            )
            catalog = repo / "app/src/main/res/values/strings_shell.xml"
            catalog.parent.mkdir(parents=True)
            catalog.write_text(
                '<resources xmlns:tools="http://schemas.android.com/tools">\n'
                '    <string name="alpha">Alpha</string>\n'
                '    <string name="omega">Omega</string>\n'
                '</resources>\n',
                encoding="utf-8",
            )
            git("add", ".gitattributes", "app/src/main/res/values/strings_shell.xml")
            git("commit", "-m", "base")

            git("checkout", "-b", "branch-theirs")
            catalog.write_text(
                '<resources xmlns:tools="http://schemas.android.com/tools">\n'
                '    <string name="alpha">Alpha</string>\n'
                '    <string name="beta_theirs">From theirs</string>\n'
                '    <string name="omega">Omega</string>\n'
                '</resources>\n',
                encoding="utf-8",
            )
            git("commit", "-am", "add beta_theirs")

            git("checkout", "-")
            catalog.write_text(
                '<resources xmlns:tools="http://schemas.android.com/tools">\n'
                '    <string name="alpha">Alpha</string>\n'
                '    <string name="beta_ours">From ours</string>\n'
                '    <string name="omega">Omega</string>\n'
                '</resources>\n',
                encoding="utf-8",
            )
            git("commit", "-am", "add beta_ours")

            merge = git("merge", "--no-edit", "branch-theirs", check=False)
            self.assertEqual(merge.returncode, 0, msg=f"stdout:\n{merge.stdout}\nstderr:\n{merge.stderr}")
            merged_text = catalog.read_text(encoding="utf-8")
            self.assertEqual(
                merged_text,
                '<resources xmlns:tools="http://schemas.android.com/tools">\n'
                '    <string name="alpha">Alpha</string>\n'
                '    <string name="beta_ours">From ours</string>\n'
                '    <string name="beta_theirs">From theirs</string>\n'
                '    <string name="omega">Omega</string>\n'
                '</resources>\n',
            )
            self._assert_sorted_valid_catalog(merged_text)


if __name__ == "__main__":
    unittest.main()
