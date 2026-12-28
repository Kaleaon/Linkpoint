#!/usr/bin/env python3
"""Unit tests for tools/ci/check_revyl_config.py."""

from __future__ import annotations

import contextlib
import io
from pathlib import Path
import sys
import tempfile
import unittest

TOOLS_CI_DIR = Path(__file__).resolve().parent
REPO_ROOT = TOOLS_CI_DIR.parents[1]
if str(TOOLS_CI_DIR) not in sys.path:
    sys.path.insert(0, str(TOOLS_CI_DIR))

import check_revyl_config as revyl_guard  # noqa: E402


class CheckRevylConfigTest(unittest.TestCase):
    def test_repo_revyl_config_passes(self) -> None:
        stdout_buf = io.StringIO()
        stderr_buf = io.StringIO()
        with contextlib.redirect_stdout(stdout_buf), contextlib.redirect_stderr(stderr_buf):
            rc = revyl_guard.main(["--repo-root", str(REPO_ROOT)])
        self.assertEqual(rc, 0, msg=f"stderr:\n{stderr_buf.getvalue()}")
        self.assertIn("[check_revyl_config] OK:", stdout_buf.getvalue())

    def test_allows_clean_pr_review_and_benign_placeholders(self) -> None:
        config = (
            "project:\n"
            "  id: test\n"
            "pr_review:\n"
            "  enabled: true\n"
            "  proof_of_changes:\n"
            "    system_prompt: >-\n"
            "      Use On-device Local Region for PR {{pr.number}} in {{global.APP_ENV}}.\n"
        )
        self.assertEqual(revyl_guard.find_pr_review_secret_placeholders(config), [])

    def test_rejects_sign_in_password_and_email_placeholders(self) -> None:
        config = (
            "pr_review:\n"
            "  proof_of_changes:\n"
            "    system_prompt: >-\n"
            "      Type {{global.REVYL_SIGN_IN_EMAIL_48E14E87A570}} and\n"
            "      {{global.REVYL_SIGN_IN_PASSWORD_48E14E87A570}}.\n"
        )
        violations = revyl_guard.find_pr_review_secret_placeholders(config)
        self.assertEqual(
            [v.placeholder for v in violations],
            [
                "{{global.REVYL_SIGN_IN_EMAIL_48E14E87A570}}",
                "{{global.REVYL_SIGN_IN_PASSWORD_48E14E87A570}}",
            ],
        )
        self.assertEqual([v.line_number for v in violations], [4, 5])

    def test_rejects_password_secret_token_api_key_credential_variants(self) -> None:
        placeholders = (
            "{{global.MY_PASSWORD}}",
            "{{ global.app_secret_key }}",
            "{{global.FOOSECRET}}",
            "{{global.AUTH_TOKEN}}",
            "{{global.API_KEY}}",
            "{{global.TEST_CREDENTIALS}}",
            "{{env.PRIVATE_KEY}}",
        )
        for placeholder in placeholders:
            with self.subTest(placeholder=placeholder):
                config = (
                    "pr_review:\n"
                    "  proof_of_changes:\n"
                    f"    system_prompt: \"Use {placeholder}\"\n"
                )
                violations = revyl_guard.find_pr_review_secret_placeholders(config)
                self.assertEqual(len(violations), 1)
                self.assertEqual(violations[0].placeholder, placeholder)

    def test_rejects_inline_flow_mapping_under_pr_review(self) -> None:
        config = 'pr_review: { proof_of_changes: { system_prompt: "{{global.API_SECRET}}" } }\n'
        violations = revyl_guard.find_pr_review_secret_placeholders(config)
        self.assertEqual(len(violations), 1)
        self.assertEqual(violations[0].line_number, 1)
        self.assertEqual(violations[0].placeholder, "{{global.API_SECRET}}")

    def test_ignores_yaml_comments_outside_block_scalar_but_scans_hash_inside_block_scalar(
        self,
    ) -> None:
        config = (
            "pr_review:\n"
            "  # Never put {{global.TEST_PASSWORD}} here\n"
            "  enabled: true # not {{global.TEST_SECRET}}\n"
            "  proof_of_changes:\n"
            "    system_prompt: |\n"
            "      # Heading with {{global.REAL_SECRET}} inside block scalar\n"
        )
        violations = revyl_guard.find_pr_review_secret_placeholders(config)
        self.assertEqual(len(violations), 1)
        self.assertEqual(violations[0].line_number, 6)
        self.assertEqual(violations[0].placeholder, "{{global.REAL_SECRET}}")

    def test_ignores_placeholders_outside_pr_review(self) -> None:
        config = (
            "build:\n"
            "  env:\n"
            "    KEY: '{{global.BUILD_SECRET}}'\n"
            "pr_review:\n"
            "  enabled: true\n"
            "  proof_of_changes:\n"
            "    system_prompt: Use On-device Local Region.\n"
            "other_section:\n"
            "  token: '{{global.OTHER_PASSWORD}}'\n"
        )
        self.assertEqual(revyl_guard.find_pr_review_secret_placeholders(config), [])

    def test_cli_fails_when_config_missing(self) -> None:
        with tempfile.TemporaryDirectory() as tmpdir:
            stdout_buf = io.StringIO()
            stderr_buf = io.StringIO()
            with contextlib.redirect_stdout(stdout_buf), contextlib.redirect_stderr(stderr_buf):
                rc = revyl_guard.main(["--repo-root", tmpdir])
        self.assertEqual(rc, 1)
        self.assertIn("check_revyl_config error:", stderr_buf.getvalue())

    def test_cli_reports_github_annotation_and_remediation_on_violation(self) -> None:
        with tempfile.TemporaryDirectory() as tmpdir:
            root = Path(tmpdir)
            cfg = root / ".revyl/config.yaml"
            cfg.parent.mkdir(parents=True, exist_ok=True)
            cfg.write_text(
                "pr_review:\n"
                "  proof_of_changes:\n"
                "    system_prompt: >-\n"
                "      Sign in with {{global.DEMO_PASSWORD}}.\n",
                encoding="utf-8",
            )
            stdout_buf = io.StringIO()
            stderr_buf = io.StringIO()
            with contextlib.redirect_stdout(stdout_buf), contextlib.redirect_stderr(stderr_buf):
                rc = revyl_guard.main(["--repo-root", str(root)])
        self.assertEqual(rc, 1)
        stderr = stderr_buf.getvalue()
        self.assertIn("::error file=.revyl/config.yaml,line=4,", stderr)
        self.assertIn("{{global.DEMO_PASSWORD}}", stderr)
        self.assertIn("On-device Local Region", stderr)


if __name__ == "__main__":
    unittest.main()
