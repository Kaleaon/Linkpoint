#!/usr/bin/env python3
"""CI guardrail rejecting secret/credential placeholders in `.revyl/config.yaml` under `pr_review`.

Revyl `pr_review` builds compile untrusted pull request branches on a public repository.
Injecting Revyl global secrets or test-account credentials (for example
`{{global.*PASSWORD*}}`, `{{global.*SECRET*}}`, `{{global.*TOKEN*}}`, or
`{{global.REVYL_SIGN_IN_*}}`) into `pr_review` allows any PR to exfiltrate those
credentials at runtime.
"""

from __future__ import annotations

import argparse
from dataclasses import dataclass
from pathlib import Path
import re
import sys

DEFAULT_CONFIG_REL_PATH = ".revyl/config.yaml"

TOP_LEVEL_PR_REVIEW_RE = re.compile(
    r"""^(?:pr_review|"pr_review"|'pr_review')\s*:(.*)$"""
)
BLOCK_SCALAR_HEADER_RE = re.compile(r"(?::|-)\s*[|>][+-]?\d*[+-]?\s*$")
PLACEHOLDER_RE = re.compile(r"\{\{\s*([^}]+?)\s*\}\}")
SECRET_PLACEHOLDER_RE = re.compile(
    r"(?:"
    r"PASSWORD|PASSWD|SECRET|TOKEN|CREDENTIAL|API_?KEY|PRIVATE_?KEY|"
    r"ACCESS_?KEY|SIGN_?IN|LOGIN_?(?:EMAIL|USER|PASS)|"
    r"AUTH_?(?:KEY|TOKEN|SECRET|PASS)|COOKIE|SESSION_?KEY|BEARER"
    r")",
    re.IGNORECASE,
)


@dataclass(frozen=True)
class RevylSecretViolation:
    line_number: int
    placeholder: str
    expression: str


def _strip_yaml_inline_comment(line: str) -> str:
    """Strip a YAML `# ...` comment outside single- or double-quoted strings."""
    in_single = False
    in_double = False
    escaped = False
    for idx, ch in enumerate(line):
        if in_double:
            if escaped:
                escaped = False
            elif ch == "\\":
                escaped = True
            elif ch == '"':
                in_double = False
            continue
        if in_single:
            if ch == "'":
                in_single = False
            continue
        if ch == '"':
            in_double = True
        elif ch == "'":
            in_single = True
        elif ch == "#" and (idx == 0 or line[idx - 1].isspace()):
            return line[:idx]
    return line


def extract_pr_review_lines(yaml_text: str) -> list[tuple[int, str]]:
    """Return `(line_number, content)` tuples belonging to top-level `pr_review` sections."""
    extracted: list[tuple[int, str]] = []
    in_pr_review = False
    block_scalar_indent: int | None = None
    block_scalar_content_indent: int | None = None

    for line_no, raw_line in enumerate(yaml_text.splitlines(), start=1):
        if in_pr_review and block_scalar_indent is not None:
            if not raw_line.strip():
                continue
            indent = len(raw_line) - len(raw_line.lstrip(" "))
            if block_scalar_content_indent is None:
                if indent > block_scalar_indent:
                    block_scalar_content_indent = indent
                    extracted.append((line_no, raw_line))
                    continue
                block_scalar_indent = None
            elif indent >= block_scalar_content_indent:
                extracted.append((line_no, raw_line))
                continue
            else:
                block_scalar_indent = None
                block_scalar_content_indent = None

        stripped = raw_line.strip()
        if not stripped or stripped.startswith("#"):
            continue
        if raw_line.startswith("---") or raw_line.startswith("..."):
            in_pr_review = False
            block_scalar_indent = None
            block_scalar_content_indent = None
            continue

        indent = len(raw_line) - len(raw_line.lstrip(" "))
        if indent == 0:
            match = TOP_LEVEL_PR_REVIEW_RE.match(raw_line)
            if match:
                in_pr_review = True
                rest = _strip_yaml_inline_comment(match.group(1))
                if re.match(r"^\s*[|>][+-]?\d*[+-]?\s*$", rest):
                    block_scalar_indent = 0
                    block_scalar_content_indent = None
                elif rest.strip():
                    extracted.append((line_no, rest))
            else:
                in_pr_review = False
            continue

        if not in_pr_review:
            continue

        code_part = _strip_yaml_inline_comment(raw_line)
        if code_part.strip():
            extracted.append((line_no, code_part))
            if BLOCK_SCALAR_HEADER_RE.search(code_part):
                block_scalar_indent = indent
                block_scalar_content_indent = None

    return extracted


def find_pr_review_secret_placeholders(yaml_text: str) -> list[RevylSecretViolation]:
    """Find secret/credential template placeholders inside `pr_review` in a Revyl config."""
    violations: list[RevylSecretViolation] = []
    for line_no, content in extract_pr_review_lines(yaml_text):
        for match in PLACEHOLDER_RE.finditer(content):
            expression = match.group(1).strip()
            if SECRET_PLACEHOLDER_RE.search(expression):
                violations.append(
                    RevylSecretViolation(
                        line_number=line_no,
                        placeholder=match.group(0),
                        expression=expression,
                    )
                )
    return violations


def check_revyl_config_file(config_path: Path) -> list[RevylSecretViolation]:
    """Read and validate a `.revyl/config.yaml` file."""
    if not config_path.is_file():
        raise FileNotFoundError(f"Required Revyl config file is missing: {config_path}")
    text = config_path.read_text(encoding="utf-8")
    return find_pr_review_secret_placeholders(text)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description=(
            "Fail if .revyl/config.yaml references secret or credential placeholders "
            "inside pr_review."
        )
    )
    parser.add_argument(
        "--repo-root",
        type=Path,
        default=Path(__file__).resolve().parents[2],
        help="Repository root directory.",
    )
    parser.add_argument(
        "--config",
        type=Path,
        default=None,
        help=f"Optional explicit path to Revyl config (default: <repo-root>/{DEFAULT_CONFIG_REL_PATH}).",
    )
    args = parser.parse_args(argv)

    config_path = args.config if args.config is not None else args.repo_root / DEFAULT_CONFIG_REL_PATH
    try:
        rel_display = config_path.resolve().relative_to(args.repo_root.resolve()).as_posix()
    except ValueError:
        rel_display = str(config_path)

    try:
        violations = check_revyl_config_file(config_path)
    except OSError as exc:
        print(f"check_revyl_config error: {exc}", file=sys.stderr)
        return 1

    if violations:
        for violation in violations:
            print(
                f"::error file={rel_display},line={violation.line_number},"
                f"title=Secret placeholder in Revyl pr_review::"
                f"{rel_display}:{violation.line_number} references forbidden secret/credential "
                f"placeholder {violation.placeholder} under pr_review. PR builds are untrusted "
                f"and must use Linkpoint's built-in On-device Local Region / offline sandbox "
                f"instead of real account credentials.",
                file=sys.stderr,
            )
            print(
                f"check_revyl_config error: {rel_display}:{violation.line_number}: "
                f"forbidden secret/credential placeholder {violation.placeholder} under pr_review.",
                file=sys.stderr,
            )
        print(
            "  remediation: Remove secret/credential placeholders from pr_review in "
            ".revyl/config.yaml and use Linkpoint's built-in On-device Local Region / "
            "offline sandbox mode for automated PR review.",
            file=sys.stderr,
        )
        return 1

    print(
        f"[check_revyl_config] OK: {rel_display} contains no secret/credential "
        "placeholders under pr_review."
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
