#!/usr/bin/env python3
"""Unit tests for tools/ci/check_android_string_escaping.py."""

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

import check_android_string_escaping as guard  # noqa: E402


class CheckAndroidStringEscapingTest(unittest.TestCase):
    def test_accepts_valid_quoted_strings_escapes_cdata_and_inline_markup(self) -> None:
        xml_text = (
            '<?xml version="1.0" encoding="utf-8"?>\n'
            '<resources xmlns:xliff="urn:oasis:names:tc:xliff:document:1.2">\n'
            '    <string name="valid_single_escaped_apos">Point de terminaison d\\\'envoi effacé.</string>\n'
            '    <string name="valid_escaped_double_quotes">File \\"%1$s\\" failed to load.</string>\n'
            '    <string name="valid_newlines_and_unicode">Line 1\\nLine 2\\t\\u2026\\\\end</string>\n'
            '    <string name="valid_outer_quoted">"It\'s valid with \\"quotes\\" and \\u00A0 inside."</string>\n'
            '    <string name="valid_empty_outer_quoted">""</string>\n'
            '    <string name="valid_typographic">Fermer l’invite</string>\n'
            '    <string name="valid_inline_markup">Hello <b>%1$s</b> <xliff:g id="count">%2$d</xliff:g>!</string>\n'
            '    <string name="valid_cdata"><![CDATA[<b>Hello</b> d\\\'ici]]></string>\n'
            '    <string name="valid_cdata_quoted"><![CDATA["It\'s <b>bold</b>"]]></string>\n'
            "    <!-- Comments with unescaped ' and \" are ignored -->\n"
            '    <string name="valid_with_comment">Hello<!-- can\'t "break" this --> world</string>\n'
            '    <string name="valid_trailing_even_backslash">Path C:\\\\</string>\n'
            '    <item type="string" name="valid_item_string">Item d\\\'essai</item>\n'
            '    <plurals name="valid_plurals">\n'
            '        <item quantity="one">l\\\'élément \\"%1$s\\"</item>\n'
            '        <item quantity="other">"%d items\' total"</item>\n'
            "    </plurals>\n"
            '    <string-array name="valid_array">\n'
            "        <item>Option d\\'abord</item>\n"
            '        <item>"Option\'s second"</item>\n'
            "    </string-array>\n"
            "</resources>\n"
        )
        violations = guard.check_string_xml_content(xml_text, Path("strings.xml"))
        self.assertEqual(violations, [])

    def test_rejects_unescaped_single_quote_in_unquoted_value(self) -> None:
        xml_text = (
            '<?xml version="1.0" encoding="utf-8"?>\n'
            "<resources>\n"
            "    <string name=\"broken_apos\">It's broken</string>\n"
            "</resources>\n"
        )
        violations = guard.check_string_xml_content(xml_text, Path("strings.xml"))
        self.assertEqual(len(violations), 1)
        self.assertEqual(violations[0].line_number, 3)
        self.assertEqual(violations[0].resource_key, "broken_apos")
        self.assertEqual(violations[0].rule, "unescaped_apostrophe")
        self.assertEqual(violations[0].pattern, "'")

    def test_rejects_even_backslash_apostrophes(self) -> None:
        xml_text = (
            '<?xml version="1.0" encoding="utf-8"?>\n'
            "<resources>\n"
            '    <string name="double_bs">d\\\\\'envoi</string>\n'
            '    <string name="quad_bs">l\\\\\\\\\'analyse</string>\n'
            "</resources>\n"
        )
        violations = guard.check_string_xml_content(xml_text, Path("strings.xml"))
        self.assertEqual(len(violations), 2)
        self.assertEqual(violations[0].line_number, 3)
        self.assertEqual(violations[0].resource_key, "double_bs")
        self.assertEqual(violations[0].rule, "even_backslash_apostrophe")
        self.assertEqual(violations[0].pattern, "\\\\'")
        self.assertEqual(violations[1].line_number, 4)
        self.assertEqual(violations[1].resource_key, "quad_bs")
        self.assertEqual(violations[1].rule, "even_backslash_apostrophe")
        self.assertEqual(violations[1].pattern, "\\\\\\\\'")

    def test_rejects_redundant_multi_backslash_apostrophes(self) -> None:
        xml_text = (
            '<?xml version="1.0" encoding="utf-8"?>\n'
            "<resources>\n"
            '    <string name="triple_bs">Tuer l\\\\\\\'interrupteur</string>\n'
            '    <string name="five_bs">Tests d\\\\\\\\\\\'application</string>\n'
            '    <string name="quoted_triple_bs">"Tuer l\\\\\\\'interrupteur"</string>\n'
            "</resources>\n"
        )
        violations = guard.check_string_xml_content(xml_text, Path("strings.xml"))
        self.assertEqual(len(violations), 3)
        self.assertEqual([v.line_number for v in violations], [3, 4, 5])
        self.assertEqual([v.rule for v in violations], ["redundant_backslash_apostrophe"] * 3)
        self.assertEqual(violations[0].pattern, "\\\\\\'")
        self.assertEqual(violations[1].pattern, "\\\\\\\\\\'")

    def test_rejects_unescaped_double_quotes_in_unquoted_values(self) -> None:
        xml_text = (
            '<?xml version="1.0" encoding="utf-8"?>\n'
            "<resources>\n"
            '    <string name="inline_dq">Could not open "%1$s".</string>\n'
            '    <string name="entity_dq">Could not open &quot;%1$s&quot;.</string>\n'
            '    <string name="two_quoted_segments">"%1$s" and "%2$s"</string>\n'
            '    <string name="unclosed_dq">"Hello world</string>\n'
            '    <plurals name="plural_dq">\n'
            '        <item quantity="one">Delete "%1$s" item</item>\n'
            "    </plurals>\n"
            '    <string-array name="array_dq">\n'
            '        <item>Mode "fast"</item>\n'
            "    </string-array>\n"
            "</resources>\n"
        )
        violations = guard.check_string_xml_content(xml_text, Path("strings.xml"))
        keys = [v.resource_key for v in violations]
        self.assertIn("inline_dq", keys)
        self.assertIn("entity_dq", keys)
        self.assertIn("two_quoted_segments", keys)
        self.assertIn("unclosed_dq", keys)
        self.assertIn("plural_dq[quantity=one]", keys)
        self.assertIn("array_dq", keys)
        self.assertTrue(all(v.rule == "unescaped_double_quote" for v in violations))

    def test_rejects_dangling_trailing_backslashes(self) -> None:
        xml_text = (
            '<?xml version="1.0" encoding="utf-8"?>\n'
            "<resources>\n"
            '    <string name="trailing_one">Trailing backslash \\</string>\n'
            '    <string name="trailing_three">Trailing three \\\\\\</string>\n'
            '    <string name="escaped_closing_quote">"unclosed\\"</string>\n'
            "</resources>\n"
        )
        violations = guard.check_string_xml_content(xml_text, Path("strings.xml"))
        by_key = {v.resource_key: v for v in violations}
        self.assertEqual(by_key["trailing_one"].rule, "dangling_trailing_backslash")
        self.assertEqual(by_key["trailing_one"].line_number, 3)
        self.assertEqual(by_key["trailing_three"].rule, "dangling_trailing_backslash")
        self.assertEqual(by_key["trailing_three"].line_number, 4)
        self.assertEqual(by_key["escaped_closing_quote"].rule, "unescaped_double_quote")

    def test_rejects_duplicate_keys_across_split_files_in_same_locale(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            fr_a = root / "app/src/main/res/values-fr/strings_a.xml"
            fr_b = root / "app/src/main/res/values-fr/strings_b.xml"
            de_a = root / "app/src/main/res/values-de/strings_a.xml"
            for path in (fr_a, fr_b, de_a):
                path.parent.mkdir(parents=True, exist_ok=True)

            fr_a.write_text(
                '<?xml version="1.0" encoding="utf-8"?>\n'
                "<resources>\n"
                '    <string name="shared_key">Bonjour</string>\n'
                "</resources>\n",
                encoding="utf-8",
            )
            fr_b.write_text(
                '<?xml version="1.0" encoding="utf-8"?>\n'
                "<resources>\n"
                '    <string name="shared_key">Salut</string>\n'
                "</resources>\n",
                encoding="utf-8",
            )
            # Same key in a different locale is completely valid.
            de_a.write_text(
                '<?xml version="1.0" encoding="utf-8"?>\n'
                "<resources>\n"
                '    <string name="shared_key">Hallo</string>\n'
                "</resources>\n",
                encoding="utf-8",
            )

            _, violations = guard.check_repo_string_escaping(root)
            self.assertEqual(len(violations), 1)
            self.assertEqual(violations[0].rule, "duplicate_resource_key")
            self.assertEqual(violations[0].resource_key, "shared_key")
            self.assertEqual(violations[0].file_path, fr_b)
            self.assertEqual(violations[0].line_number, 3)
            self.assertIn("app/src/main/res/values-fr/strings_a.xml:3", violations[0].detail)

    def test_cli_scans_app_and_wear_and_reports_deterministic_errors(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            app_strings = root / "app/src/main/res/values/strings.xml"
            wear_strings = root / "wear/src/main/res/values/strings.xml"
            app_strings.parent.mkdir(parents=True, exist_ok=True)
            wear_strings.parent.mkdir(parents=True, exist_ok=True)

            app_strings.write_text(
                '<?xml version="1.0" encoding="utf-8"?>\n'
                "<resources>\n"
                '    <string name="ok">Valid \\"%1$s\\" and d\\\'ici</string>\n'
                "</resources>\n",
                encoding="utf-8",
            )
            wear_strings.write_text(
                '<?xml version="1.0" encoding="utf-8"?>\n'
                "<resources>\n"
                '    <string name="wear_bad">Tuer l\\\\\\\'interrupteur</string>\n'
                "</resources>\n",
                encoding="utf-8",
            )

            stdout_buf = io.StringIO()
            stderr_buf = io.StringIO()
            with (
                contextlib.redirect_stdout(stdout_buf),
                contextlib.redirect_stderr(stderr_buf),
            ):
                rc = guard.main(["--repo-root", str(root)])
            self.assertEqual(rc, 1)
            err = stderr_buf.getvalue()
            self.assertIn("wear/src/main/res/values/strings.xml:3", err)
            self.assertIn("key=wear_bad", err)
            self.assertIn("redundant_backslash_apostrophe", err)

            # Repair wear string and verify exit code 0.
            wear_strings.write_text(
                '<?xml version="1.0" encoding="utf-8"?>\n'
                "<resources>\n"
                '    <string name="wear_bad">Tuer l\\\'interrupteur</string>\n'
                "</resources>\n",
                encoding="utf-8",
            )
            stdout_buf = io.StringIO()
            stderr_buf = io.StringIO()
            with (
                contextlib.redirect_stdout(stdout_buf),
                contextlib.redirect_stderr(stderr_buf),
            ):
                rc = guard.main(["--repo-root", str(root)])
            self.assertEqual(rc, 0, msg=stderr_buf.getvalue())
            self.assertIn("[check_android_string_escaping] OK: 2 Android resource XML", stdout_buf.getvalue())


if __name__ == "__main__":
    unittest.main()
