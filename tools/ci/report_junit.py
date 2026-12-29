#!/usr/bin/env python3
"""
Parse JUnit XML test reports and publish:
- GitHub Actions `::error` workflow annotations for every failed/errored test case
- Markdown summary to `$GITHUB_STEP_SUMMARY` with test counts, the slowest tests
  by JUnit testcase `time` (so a single budget-eating test, e.g. a 60s idle
  timeout, is visible even in a green run), failing test details, and an
  optional trailing log file section.

Uses only the Python standard library and works with `permissions: contents: read`
(no GitHub API token scopes required).
"""
import argparse
import glob
import json
import math
import os
import sys
import xml.etree.ElementTree as ET


MAX_TRACE_CHARS = 3000
DEFAULT_SLOWEST_LIMIT = 10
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


def _parse_testcase_time_seconds(case):
    """JUnit testcase `time` in seconds, or None if absent/invalid.

    Missing, unparsable, negative, NaN and infinite values are ignored for
    duration reporting only; the testcase still counts toward the totals.
    """
    raw = case.attrib.get("time")
    if raw is None:
        return None
    try:
        seconds = float(raw)
    except (TypeError, ValueError):
        return None
    if not math.isfinite(seconds) or seconds < 0:
        return None
    return seconds


def parse_junit_reports(results_paths, slowest_limit=DEFAULT_SLOWEST_LIMIT):
    xml_files = discover_junit_files(results_paths)
    totals = {
        "files": len(xml_files),
        "tests": 0,
        "failures": 0,
        "errors": 0,
        "skipped": 0,
        "timed_tests": 0,
        "total_time_seconds": 0.0,
        "slowest": [],
    }
    failures = []
    timed = []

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
                    outcome = "failure"
                elif error_el is not None:
                    outcome = "error"
                elif skipped_el is not None:
                    outcome = "skipped"
                else:
                    outcome = "passed"
                seconds = _parse_testcase_time_seconds(case)
                if seconds is not None:
                    totals["timed_tests"] += 1
                    totals["total_time_seconds"] += seconds
                    if seconds > 0:
                        timed.append({
                            "classname": classname,
                            "name": name,
                            "time_seconds": seconds,
                            "outcome": outcome,
                        })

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
    # Deterministic order: duration descending, then classname/name, so equal
    # durations never reorder between runs or filesystems.
    timed.sort(key=lambda item: (-item["time_seconds"], item["classname"], item["name"]))
    totals["slowest"] = timed[: max(0, slowest_limit)]
    return totals, failures


def discover_latency_files(latency_paths):
    if isinstance(latency_paths, (str, os.PathLike)):
        entries = [os.fspath(latency_paths)]
    else:
        entries = [os.fspath(p) for p in (latency_paths or []) if p]

    seen = {}
    for entry in entries:
        candidates = []
        if os.path.isdir(entry):
            candidates = glob.glob(os.path.join(entry, "**", "*.json"), recursive=True)
        elif os.path.isfile(entry):
            candidates = [entry]
        else:
            for match in glob.glob(entry, recursive=True):
                if os.path.isdir(match):
                    candidates.extend(glob.glob(os.path.join(match, "**", "*.json"), recursive=True))
                elif os.path.isfile(match):
                    candidates.append(match)

        for path in candidates:
            if not os.path.isfile(path):
                continue
            key = os.path.abspath(path)
            if key not in seen:
                seen[key] = os.path.normpath(path)

    return sorted(seen.values())


def parse_latency_reports(latency_paths):
    json_files = discover_latency_files(latency_paths)
    reports = []
    for path in json_files:
        try:
            with open(path, encoding="utf-8") as f:
                data = json.load(f)
        except (OSError, ValueError):
            continue
        if not isinstance(data, dict):
            continue
        test_name = str(data.get("testName") or os.path.splitext(os.path.basename(path))[0])
        suite = str(data.get("suite") or data.get("testClass") or "")
        operations = data.get("operations") if isinstance(data.get("operations"), list) else []
        violations = data.get("budgetViolations") if isinstance(data.get("budgetViolations"), list) else []
        assets = data.get("assets") if isinstance(data.get("assets"), dict) else None
        reports.append({
            "suite": suite,
            "testName": test_name,
            "status": str(data.get("status") or data.get("budgetStatus") or "PASS"),
            "enforcementMode": str(data.get("enforcementMode") or data.get("budgetMode") or "warn"),
            "totalElapsedMs": data.get("totalElapsedMs") if data.get("totalElapsedMs") is not None else data.get("elapsedMs"),
            "lastPingRttMs": data.get("lastPingRttMs"),
            "packetLossRatio": data.get("packetLossRatio"),
            "operations": operations,
            "assets": assets,
            "budgetViolations": violations,
        })
    return reports


def _format_latency_cell_ops(operations):
    parts = []
    for op in operations:
        if not isinstance(op, dict):
            continue
        name = op.get("name")
        if not name:
            continue
        status = op.get("status")
        if isinstance(status, str) and status.strip() and status.strip().upper() not in ("OK", "PASS"):
            parts.append(f"{name}={status.strip()}")
            continue
        elapsed = op.get("elapsedMs")
        if elapsed is None:
            continue
        p50 = op.get("p50Ms")
        p95 = op.get("p95Ms")
        if p50 is not None and p95 is not None:
            parts.append(f"{name}={elapsed} (p50={p50}, p95={p95})")
        elif p95 is not None:
            parts.append(f"{name}={elapsed} (p95={p95})")
        elif p50 is not None:
            parts.append(f"{name}={elapsed} (p50={p50})")
        else:
            parts.append(f"{name}={elapsed}")
    return ", ".join(parts) if parts else "—"


def _format_assets_cell(assets):
    if not isinstance(assets, dict):
        return "—"
    requested = assets.get("requested")
    decoded = assets.get("decoded")
    if requested is None or decoded is None:
        return "—"
    ratio = assets.get("completionRatio")
    if isinstance(ratio, (int, float)):
        return f"{decoded}/{requested} ({ratio * 100.0:.0f}%)"
    return f"{decoded}/{requested}"


def _escape_md_cell(text):
    return str(text).replace("|", "\\|").replace("\n", " ")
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
    latency_reports=None,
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

    slowest = totals.get("slowest") or []
    if slowest:
        total_time = totals.get("total_time_seconds") or 0.0
        lines.extend([
            "### Slowest Tests",
            "",
            f"Summed testcase time: {total_time:.1f} s across "
            f"{totals.get('timed_tests', 0)} timed tests (parallel forks overlap, "
            "so this is not job wall-clock).",
            "",
            "| Duration (s) | Share | Test | Outcome |",
            "| ---: | ---: | :--- | :--- |",
        ])
        for item in slowest:
            seconds = item["time_seconds"]
            share = (seconds / total_time * 100.0) if total_time > 0 else 0.0
            fqn = f"{item['classname']}.{item['name']}"
            lines.append(
                f"| {seconds:.3f} | {share:.1f}% | `{_escape_md_cell(fqn)}` "
                f"| {item.get('outcome', 'passed')} |"
            )
        lines.append("")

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

    if latency_reports:
        lines.extend([
            "### Protocol Latency & Packet-Loss Baselines",
            "",
            "| Test | Total (ms) | Operations (ms) | Ping RTT (ms) | Packet Loss | Assets | Budget |",
            "| :--- | ---: | :--- | ---: | ---: | :--- | :--- |",
        ])
        all_violations = []
        for report in latency_reports:
            label = f"{report['suite']}.{report['testName']}" if report.get("suite") else report["testName"]
            total_ms = report.get("totalElapsedMs")
            total_str = str(total_ms) if isinstance(total_ms, (int, float)) else "—"
            ops_str = _format_latency_cell_ops(report.get("operations") or [])
            ping_ms = report.get("lastPingRttMs")
            ping_str = str(ping_ms) if isinstance(ping_ms, (int, float)) and ping_ms >= 0 else "—"
            loss = report.get("packetLossRatio")
            loss_str = f"{loss * 100.0:.2f}%" if isinstance(loss, (int, float)) and loss >= 0 else "—"
            assets_str = _format_assets_cell(report.get("assets"))
            status = report.get("status") or "PASS"
            lines.append(
                f"| `{_escape_md_cell(label)}` | {total_str} | {_escape_md_cell(ops_str)} | "
                f"{ping_str} | {loss_str} | {_escape_md_cell(assets_str)} | `{_escape_md_cell(status)}` |"
            )
            for v in report.get("budgetViolations") or []:
                if isinstance(v, dict) and v.get("message"):
                    all_violations.append((label, v["message"]))
        lines.append("")
        if all_violations:
            lines.append("#### Budget Threshold Notices")
            lines.append("")
            for label, msg in all_violations:
                lines.append(f"- **`{label}`**: {msg}")
            lines.append("")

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
        "--slowest-tests",
        type=int,
        default=DEFAULT_SLOWEST_LIMIT,
        help="Slowest tests (by JUnit testcase time) to list in the summary; 0 disables.",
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
        "--latency-dir",
        "--latency-metrics",
        dest="latency_dirs",
        action="append",
        default=[],
        help="Optional directory, JSON file, or glob pattern containing live latency metrics (may be repeated).",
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
    totals, failures = parse_junit_reports(result_inputs, slowest_limit=args.slowest_tests)
    latency_reports = parse_latency_reports(args.latency_dirs)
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
        latency_reports=latency_reports,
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
