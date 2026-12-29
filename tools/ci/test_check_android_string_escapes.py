#!/usr/bin/env python3
"""Unit tests for tools/ci/check_android_string_escapes.py."""

from __future__ import annotations

import contextlib
import io
from pathlib import Path
import sys
import tempfile
import unittest

TOOLS_CI_DIR = Path(__file__).resolve().parent
if str(TOOLS_CI_DIR) not in sys.path:
    sys.path.insert(0, str(TOOLS_CI_DIR))

import check_android_string_escapes as string_guard  # noqa: E402


class CheckAndroidStringEscapesTest(unittest.TestCase):
    def test_accepts_valid_escaped_and_quoted_apostrophes(self) -> None:
        xml_text = (
            '<?xml version="1.0" encoding="utf-8"?>\n'
            "<resources>\n"
            '    <string name="single_escaped">Point de terminaison d\\\'envoi effacé.</string>\n'
            '    <string name="double_quoted">"It\'s valid inside double quotes."</string>\n'
            '    <string name="inline_quoted">Say "don\'t stop" now.</string>\n'
            '    <string name="typographic_apostrophe">Fermer l’invite de rapport</string>\n'
            '    <string name="escaped_quotes_and_apos">\\"%1$s\\" n\\\'est pas une copie.</string>\n'
            '    <string name="escaped_backslash_no_apos">Path C:\\\\Users\\\\Alice</string>\n'
            '    <plurals name="items_count">\n'
            '        <item quantity="one">l\\\'élément</item>\n'
            '        <item quantity="other">"%d items\' total"</item>\n'
            "    </plurals>\n"
            '    <string-array name="choices">\n'
            "        <item>Option d\\'abord</item>\n"
            '        <item>"Option\'s second"</item>\n'
            "    </string-array>\n"
            "</resources>\n"
        )
        violations = string_guard.check_string_xml_content(xml_text, Path("strings.xml"))
        self.assertEqual(violations, [])

    def test_rejects_unescaped_apostrophe_in_string(self) -> None:
        xml_text = (
            '<?xml version="1.0" encoding="utf-8"?>\n'
            "<resources>\n"
            "    <string name=\"broken_unescaped\">It's broken</string>\n"
            "</resources>\n"
        )
        violations = string_guard.check_string_xml_content(xml_text, Path("strings.xml"))
        self.assertEqual(len(violations), 1)
        self.assertEqual(violations[0].line_number, 3)
        self.assertEqual(violations[0].resource_label, '<string name="broken_unescaped">')
        self.assertEqual(violations[0].backslash_count, 0)

    def test_rejects_double_and_quadruple_backslash_apostrophes(self) -> None:
        xml_text = (
            '<?xml version="1.0" encoding="utf-8"?>\n'
            "<resources>\n"
            '    <string name="double_bs">Point de terminaison d\\\\\'envoi effacé.</string>\n'
            '    <string name="quad_bs">Avec l\\\\\\\\\'analyse des métadonnées.</string>\n'
            "</resources>\n"
        )
        violations = string_guard.check_string_xml_content(xml_text, Path("strings.xml"))
        self.assertEqual(len(violations), 2)
        self.assertEqual(violations[0].line_number, 3)
        self.assertEqual(violations[0].resource_label, '<string name="double_bs">')
        self.assertEqual(violations[0].backslash_count, 2)
        self.assertEqual(violations[1].line_number, 4)
        self.assertEqual(violations[1].resource_label, '<string name="quad_bs">')
        self.assertEqual(violations[1].backslash_count, 4)

    def test_rejects_invalid_apostrophe_in_plurals_and_string_array(self) -> None:
        xml_text = (
            '<?xml version="1.0" encoding="utf-8"?>\n'
            "<resources>\n"
            '    <plurals name="plural_broken">\n'
            '        <item quantity="one">l\\\\\'élément</item>\n'
            '        <item quantity="other">user\'s items</item>\n'
            "    </plurals>\n"
            '    <string-array name="array_broken">\n'
            "        <item>can't do that</item>\n"
            "    </string-array>\n"
            "</resources>\n"
        )
        violations = string_guard.check_string_xml_content(xml_text, Path("strings.xml"))
        self.assertEqual(len(violations), 3)
        self.assertEqual(violations[0].line_number, 4)
        self.assertEqual(
            violations[0].resource_label,
            '<plurals name="plural_broken"><item quantity="one">',
        )
        self.assertEqual(violations[0].backslash_count, 2)
        self.assertEqual(violations[1].line_number, 5)
        self.assertEqual(
            violations[1].resource_label,
            '<plurals name="plural_broken"><item quantity="other">',
        )
        self.assertEqual(violations[1].backslash_count, 0)
        self.assertEqual(violations[2].line_number, 8)
        self.assertEqual(
            violations[2].resource_label,
            '<string-array name="array_broken"><item>',
        )
        self.assertEqual(violations[2].backslash_count, 0)

    def test_escaped_double_quote_does_not_open_quote_mode(self) -> None:
        xml_text = (
            '<?xml version="1.0" encoding="utf-8"?>\n'
            "<resources>\n"
            '    <string name="escaped_quote_broken">\\"%1$s\\" n\'est pas valide.</string>\n'
            "</resources>\n"
        )
        violations = string_guard.check_string_xml_content(xml_text, Path("strings.xml"))
        self.assertEqual(len(violations), 1)
        self.assertEqual(violations[0].line_number, 3)
        self.assertEqual(violations[0].backslash_count, 0)

    def test_tracks_line_numbers_across_multiline_and_nested_tags(self) -> None:
        xml_text = (
            '<?xml version="1.0" encoding="utf-8"?>\n'
            "<resources>\n"
            '    <string name="multiline_broken">Line one\n'
            "Line two with <b>can't</b> fail</string>\n"
            "</resources>\n"
        )
        violations = string_guard.check_string_xml_content(xml_text, Path("strings.xml"))
        self.assertEqual(len(violations), 1)
        self.assertEqual(violations[0].line_number, 4)
        self.assertEqual(violations[0].backslash_count, 0)

    def test_ignores_xml_comments_containing_apostrophes(self) -> None:
        xml_text = (
            '<?xml version="1.0" encoding="utf-8"?>\n'
            "<resources>\n"
            "    <!-- Don't flag apostrophes in XML comments -->\n"
            '    <string name="ok">Hello<!-- can\'t flag this either --> world</string>\n'
            "</resources>\n"
        )
        violations = string_guard.check_string_xml_content(xml_text, Path("strings.xml"))
        self.assertEqual(violations, [])

    def test_cli_scans_app_and_wear_and_skips_wear_when_absent(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            app_strings = root / "app/src/main/res/values-fr/strings_shell.xml"
            app_strings.parent.mkdir(parents=True, exist_ok=True)
            app_strings.write_text(
                '<?xml version="1.0" encoding="utf-8"?>\n'
                "<resources>\n"
                '    <string name="ok">d\\\'envoi</string>\n'
                "</resources>\n",
                encoding="utf-8",
            )
            wear_strings = root / "wear/src/main/res/values/strings.xml"
            wear_strings.parent.mkdir(parents=True, exist_ok=True)
            wear_strings.write_text(
                '<?xml version="1.0" encoding="utf-8"?>\n'
                "<resources>\n"
                "    <string name=\"wear_bad\">It's broken</string>\n"
                "</resources>\n",
                encoding="utf-8",
            )

            # Without wear/build.gradle.kts, wear/ is skipped and CLI succeeds.
            stdout_buf = io.StringIO()
            stderr_buf = io.StringIO()
            with (
                contextlib.redirect_stdout(stdout_buf),
                contextlib.redirect_stderr(stderr_buf),
            ):
                rc = string_guard.main(["--repo-root", str(root)])
            self.assertEqual(rc, 0, msg=stderr_buf.getvalue())
            self.assertIn("[check_android_string_escapes] OK: 1 Android string XML", stdout_buf.getvalue())

            # With wear/build.gradle.kts present, wear/ is validated and fails.
            (root / "wear/build.gradle.kts").write_text("// wear\n", encoding="utf-8")
            stdout_buf = io.StringIO()
            stderr_buf = io.StringIO()
            with (
                contextlib.redirect_stdout(stdout_buf),
                contextlib.redirect_stderr(stderr_buf),
            ):
                rc = string_guard.main(["--repo-root", str(root)])
            self.assertEqual(rc, 1)
            self.assertIn("wear/src/main/res/values/strings.xml:3", stderr_buf.getvalue())
            self.assertIn("check_android_string_escapes error:", stderr_buf.getvalue())


if __name__ == "__main__":
    unittest.main()
