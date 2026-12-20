#!/usr/bin/env python3
"""Unit tests for tools/ci/sort_string_catalogs.py."""

from __future__ import annotations

import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

SCRIPT_PATH = Path(__file__).resolve().parent / "sort_string_catalogs.py"


class SortStringCatalogsTest(unittest.TestCase):
    def _run(self, *args: str) -> subprocess.CompletedProcess[str]:
        return subprocess.run(
            [sys.executable, str(SCRIPT_PATH), *args],
            capture_output=True,
            text=True,
            check=False,
        )

    def test_check_fails_on_unsorted_and_passes_after_fix(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            res_dir = Path(tmp) / "res"
            values = res_dir / "values"
            values_ar = res_dir / "values-ar"
            values.mkdir(parents=True)
            values_ar.mkdir(parents=True)

            base_xml = (
                '<resources xmlns:tools="http://schemas.android.com/tools">\n'
                '    <string name="z_last">Last &amp; \\"quoted\\"</string>\n'
                '    <plurals name="m_items">\n'
                '        <item quantity="one">%1$d item</item>\n'
                '        <item quantity="other">%1$d items</item>\n'
                '    </plurals>\n'
                '    <string name="a_brand" translatable="false">Linkpoint</string>\n'
                '    <string name="b_raw" formatted="false">100% raw</string>\n'
                '</resources>\n'
            )
            ar_xml = (
                '<?xml version="1.0" encoding="utf-8"?>\n'
                '<resources>\n'
                '    <string name="z_last">الأخير</string>\n'
                '    <string name="b_raw" formatted="false">100% خام</string>\n'
                '</resources>\n'
            )
            (values / "strings_feature.xml").write_text(base_xml, encoding="utf-8")
            (values_ar / "strings_feature.xml").write_text(ar_xml, encoding="utf-8")

            check_before = self._run("--check", "--res-dir", str(res_dir))
            self.assertNotEqual(check_before.returncode, 0)
            self.assertIn("python3 tools/ci/sort_string_catalogs.py --fix", check_before.stderr)

            fix_res = self._run("--fix", "--res-dir", str(res_dir))
            self.assertEqual(fix_res.returncode, 0, msg=fix_res.stderr)

            check_after = self._run("--check", "--res-dir", str(res_dir))
            self.assertEqual(check_after.returncode, 0, msg=check_after.stderr)

            sorted_base = (values / "strings_feature.xml").read_text(encoding="utf-8")
            self.assertEqual(
                sorted_base,
                '<resources xmlns:tools="http://schemas.android.com/tools">\n'
                '    <string name="a_brand" translatable="false">Linkpoint</string>\n'
                '    <string name="b_raw" formatted="false">100% raw</string>\n'
                '    <plurals name="m_items">\n'
                '        <item quantity="one">%1$d item</item>\n'
                '        <item quantity="other">%1$d items</item>\n'
                '    </plurals>\n'
                '    <string name="z_last">Last &amp; \\"quoted\\"</string>\n'
                '</resources>\n',
            )

            sorted_ar = (values_ar / "strings_feature.xml").read_text(encoding="utf-8")
            self.assertTrue(sorted_ar.startswith('<?xml version="1.0" encoding="utf-8"?>\n'))
            self.assertLess(sorted_ar.index('name="b_raw"'), sorted_ar.index('name="z_last"'))

    def test_check_accepts_newly_added_feature_catalog(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            res_dir = Path(tmp) / "res"
            (res_dir / "values").mkdir(parents=True)
            (res_dir / "values" / "strings_poser.xml").write_text(
                '<resources>\n'
                '    <string name="poser_a">A</string>\n'
                '    <string name="poser_b">B</string>\n'
                '</resources>\n',
                encoding="utf-8",
            )
            res = self._run("--check", "--res-dir", str(res_dir))
            self.assertEqual(res.returncode, 0, msg=res.stderr)

    def test_repeatable_res_dir_checks_and_fixes_all_directories(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            app_res = Path(tmp) / "app/src/main/res"
            wear_res = Path(tmp) / "wear/src/main/res"
            (app_res / "values").mkdir(parents=True)
            (wear_res / "values").mkdir(parents=True)

            (app_res / "values/strings.xml").write_text(
                '<?xml version="1.0" encoding="utf-8"?>\n'
                "<resources>\n"
                '    <string name="app_a">A</string>\n'
                '    <string name="app_b">B</string>\n'
                "</resources>\n",
                encoding="utf-8",
            )
            (wear_res / "values/strings.xml").write_text(
                '<?xml version="1.0" encoding="utf-8"?>\n'
                "<resources>\n"
                '    <plurals name="wear_friends_count">\n'
                '        <item quantity="one">%1$d friend</item>\n'
                '        <item quantity="other">%1$d friends</item>\n'
                "    </plurals>\n"
                '    <string name="wear_action_away">Away</string>\n'
                "</resources>\n",
                encoding="utf-8",
            )

            check_before = self._run(
                "--check",
                "--res-dir",
                str(app_res),
                "--res-dir",
                str(wear_res),
            )
            self.assertNotEqual(check_before.returncode, 0)
            self.assertIn("1 of 2 string catalog(s)", check_before.stderr)
            self.assertIn("wear_action_away", check_before.stderr)

            fix_res = self._run(
                "--fix",
                "--res-dir",
                str(app_res),
                "--res-dir",
                str(wear_res),
            )
            self.assertEqual(fix_res.returncode, 0, msg=fix_res.stderr)
            self.assertIn("Sorted 1 of 2 string catalog(s).", fix_res.stdout)

            check_after = self._run(
                "--check",
                "--res-dir",
                str(app_res),
                "--res-dir",
                str(wear_res),
            )
            self.assertEqual(check_after.returncode, 0, msg=check_after.stderr)
            self.assertIn("all 2 string catalog(s)", check_after.stdout)

            sorted_wear = (wear_res / "values/strings.xml").read_text(encoding="utf-8")
            self.assertLess(
                sorted_wear.index('name="wear_action_away"'),
                sorted_wear.index('name="wear_friends_count"'),
            )

    def test_explicit_missing_res_dir_fails(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            app_res = Path(tmp) / "app/src/main/res"
            missing_wear_res = Path(tmp) / "wear/src/main/res"
            (app_res / "values").mkdir(parents=True)
            (app_res / "values/strings.xml").write_text(
                '<resources>\n    <string name="app_a">A</string>\n</resources>\n',
                encoding="utf-8",
            )

            res = self._run(
                "--check",
                "--res-dir",
                str(app_res),
                "--res-dir",
                str(missing_wear_res),
            )
            self.assertNotEqual(res.returncode, 0)
            self.assertIn("no values*/strings*.xml files found under", res.stderr)


if __name__ == "__main__":
    unittest.main()
