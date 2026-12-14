#!/usr/bin/env python3
"""
Parse JUnit XML test reports and publish:
- GitHub Actions `::error` workflow annotations for every failed/errored test case
- Markdown summary to `$GITHUB_STEP_SUMMARY` with test counts, failing test details,
  and an optional trailing log file section.

Uses only the Python standard library and works with `permissions: contents: read`
(no GitHub API token scopes required).
"""
import argparse
import glob
import os
import sys
import xml.etree.ElementTree as ET


MAX_TRACE_CHARS = 3000
MAX_LOG_LINES = 80
MAX_LOG_CHARS = 12000


def escape_annotation_value(value):
    return (
        value.replace("%", "%25")
        .replace("\r", "%0D")
        .replace("\n", "%0A")
    )


def escape_annotation_property(value):
    return (
        escape_annotation_value(value)
        .replace(":", "%3A")
        .replace(",", "%2C")
    )


def discover_junit_files(results_paths):
    if isinstance(results_paths, (str, os.PathLike)):
        entries = [os.fspath(results_paths)]
    else:
        entries = [os.fspath(p) for p in (results_paths or []) if p]

    seen = {}
    for entry in entries:
        candidates = []
        if os.path.isdir(entry):
            candidates = glob.glob(os.path.join(entry, "**", "*.xml"), recursive=True)
        elif os.path.isfile(entry):
            candidates = [entry]
        else:
            for match in glob.glob(entry, recursive=True):
                if os.path.isdir(match):
                    candidates.extend(glob.glob(os.path.join(match, "**", "*.xml"), recursive=True))
                elif os.path.isfile(match):
                    candidates.append(match)

        for path in candidates:
            if not os.path.isfile(path):
                continue
            key = os.path.abspath(path)
            if key not in seen:
                seen[key] = os.path.normpath(path)

    return sorted(seen.values())


def parse_junit_reports(results_paths):
    xml_files = discover_junit_files(results_paths)
    totals = {"files": len(xml_files), "tests": 0, "failures": 0, "errors": 0, "skipped": 0}
    failures = []

    for path in xml_files:
        try:
            tree = ET.parse(path)
        except (ET.ParseError, OSError) as exc:
            totals["errors"] += 1
            failures.append({
                "classname": os.path.basename(path),
                "name": "<xml-parse-error>",
                "kind": "error",
                "message": f"Failed to parse JUnit XML: {exc}",
                "detail": "",
            })
            continue

        root = tree.getroot()
        suites = list(root.iter("testsuite"))
        for suite in suites:
            for case in suite.findall("testcase"):
                totals["tests"] += 1
                classname = case.attrib.get("classname", suite.attrib.get("name", "unknown"))
                name = case.attrib.get("name", "unknown")

                failure_el = case.find("failure")
                error_el = case.find("error")
                skipped_el = case.find("skipped")

                if failure_el is not None:
                    totals["failures"] += 1
                    msg = (failure_el.attrib.get("message") or "").strip()
                    detail = (failure_el.text or "").strip()
                    if not msg and detail:
                        msg = detail.splitlines()[0].strip()
                    failures.append({
                        "classname": classname,
                        "name": name,
                        "kind": "failure",
                        "message": msg or "Assertion failed",
                        "detail": detail,
                    })
                elif error_el is not None:
                    totals["errors"] += 1
                    msg = (error_el.attrib.get("message") or "").strip()
                    detail = (error_el.text or "").strip()
                    if not msg and detail:
                        msg = detail.splitlines()[0].strip()
                    failures.append({
                        "classname": classname,
                        "name": name,
                        "kind": "error",
                        "message": msg or "Test errored",
                        "detail": detail,
                    })
                elif skipped_el is not None:
                    totals["skipped"] += 1

    totals["passed"] = max(0, totals["tests"] - totals["failures"] - totals["errors"] - totals["skipped"])
    return totals, failures


def read_log_tail(log_path, max_lines=MAX_LOG_LINES, max_chars=MAX_LOG_CHARS):
    if not log_path or not os.path.isfile(log_path):
        return None
    try:
        with open(log_path, encoding="utf-8", errors="replace") as f:
            lines = f.readlines()
    except OSError:
        return None
    tail = "".join(lines[-max_lines:]).rstrip()
    if len(tail) > max_chars:
        tail = "...(truncated)...\n" + tail[-max_chars:]
    return tail


def emit_annotations(failures, stream=None):
    out = stream or sys.stdout
    for item in failures:
        title = escape_annotation_property(f"{item['classname']}.{item['name']}")
        body = escape_annotation_value(item["message"])
        print(f"::error title={title}::{body}", file=out)


def render_markdown(
    totals,
    failures,
    step_outcome="",
    log_tail=None,
    *,
    title="JUnit Test Report",
    include_log_section=False,
    log_title="Console Log (tail)",
    log_name="log file",
):
    lines = [f"## {title}", ""]
    if step_outcome:
        if step_outcome == "skipped":
            status_label = "SKIPPED"
        elif step_outcome == "success" and not failures:
            status_label = "PASSED"
        else:
            status_label = f"FAILED ({step_outcome})"
        lines.append(f"**Step outcome:** `{status_label}`")
        lines.append("")

    if totals["files"] == 0:
        lines.append("No JUnit XML reports were found in the test results directory.")
        lines.append("")
    else:
        lines.extend([
            "| Total | Passed | Failed | Errors | Skipped |",
            "| ---: | ---: | ---: | ---: | ---: |",
            f"| {totals['tests']} | {totals['passed']} | {totals['failures']} | {totals['errors']} | {totals['skipped']} |",
            "",
        ])

    if failures:
        lines.append("### Failing Tests")
        lines.append("")
        for item in failures:
            fqn = f"{item['classname']}.{item['name']}"
            lines.append(f"- **`{fqn}`** ({item['kind']}): {item['message']}")
            detail = item["detail"]
            if detail:
                if len(detail) > MAX_TRACE_CHARS:
                    detail = detail[:MAX_TRACE_CHARS].rstrip() + "\n...(truncated)..."
                lines.extend([
                    "",
                    "  <details><summary>Stack trace</summary>",
                    "",
                    "  ```text",
                    *[f"  {ln}" for ln in detail.splitlines()],
                    "  ```",
                    "",
                    "  </details>",
                    "",
                ])

    if include_log_section:
        lines.append(f"### {log_title}")
        lines.append("")
        if log_tail:
            lines.extend([
                "```text",
                log_tail,
                "```",
                "",
            ])
        else:
            lines.append(f"_`{log_name}` was not found._")
            lines.append("")

    return "\n".join(lines).rstrip() + "\n"


def build_arg_parser():
    ap = argparse.ArgumentParser(
        description="Publish read-only JUnit XML test summaries and GitHub Actions workflow annotations."
    )
    ap.add_argument(
        "--title",
        default="JUnit Test Report",
        help="Markdown heading for the step summary section.",
    )
    ap.add_argument(
        "--results-dir",
        "--results",
        dest="results",
        action="append",
        default=[],
        help="Directory, JUnit XML file, or glob pattern to scan (may be repeated).",
    )
    ap.add_argument(
        "paths",
        nargs="*",
        help="Optional positional JUnit XML directories, files, or glob patterns.",
    )
    ap.add_argument(
        "--step-outcome",
        default="",
        help="Optional GitHub Actions step outcome label (e.g. success, failure, skipped).",
    )
    ap.add_argument(
        "--log-file",
        default="",
        help="Optional trailing log file to append to the summary.",
    )
    ap.add_argument(
        "--log-title",
        default="Console Log (tail)",
        help="Heading for the optional trailing log section.",
    )
    ap.add_argument(
        "--log-on-failure-only",
        action="store_true",
        help="Only include the trailing log section when --step-outcome is set and not 'success'.",
    )
    ap.add_argument(
        "--summary-file",
        default=os.environ.get("GITHUB_STEP_SUMMARY", ""),
        help="Path to append Markdown summary (defaults to $GITHUB_STEP_SUMMARY).",
    )
    return ap


def main(argv=None):
    ap = build_arg_parser()
    args = ap.parse_args(argv)

    result_inputs = list(args.results) + list(args.paths)
    totals, failures = parse_junit_reports(result_inputs)
    emit_annotations(failures)

    include_log = False
    log_tail = None
    log_name = os.path.basename(args.log_file) if args.log_file else "log file"
    if args.log_file:
        if not args.log_on_failure_only or (args.step_outcome and args.step_outcome != "success"):
            include_log = True
            log_tail = read_log_tail(args.log_file)

    markdown = render_markdown(
        totals,
        failures,
        args.step_outcome,
        log_tail,
        title=args.title,
        include_log_section=include_log,
        log_title=args.log_title,
        log_name=log_name,
    )

    if args.summary_file:
        os.makedirs(os.path.dirname(os.path.abspath(args.summary_file)), exist_ok=True)
        with open(args.summary_file, "a", encoding="utf-8") as f:
            f.write(markdown)
    else:
        print(markdown)
    return 0


if __name__ == "__main__":
    sys.exit(main())
