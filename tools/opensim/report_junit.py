#!/usr/bin/env python3
"""
Backward-compatible OpenSim Live Tests JUnit reporter wrapper.

Delegates to `tools/ci/report_junit.py` with OpenSim-specific defaults so
`.github/workflows/opensim-live.yml` and `tools/opensim/test_live_harness.py`
continue to work unchanged with `permissions: contents: read`.
"""
import argparse
import importlib.util
import os
import sys


def _load_shared_reporter():
    shared_path = os.path.abspath(
        os.path.join(os.path.dirname(__file__), "..", "ci", "report_junit.py")
    )
    spec = importlib.util.spec_from_file_location("_linkpoint_ci_report_junit", shared_path)
    if spec is None or spec.loader is None:
        raise ImportError(f"Unable to load shared JUnit reporter from {shared_path}")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


_shared = _load_shared_reporter()

MAX_TRACE_CHARS = _shared.MAX_TRACE_CHARS
MAX_LOG_LINES = _shared.MAX_LOG_LINES
MAX_LOG_CHARS = _shared.MAX_LOG_CHARS

escape_annotation_value = _shared.escape_annotation_value
escape_annotation_property = _shared.escape_annotation_property
parse_junit_reports = _shared.parse_junit_reports
parse_latency_reports = _shared.parse_latency_reports
read_log_tail = _shared.read_log_tail
emit_annotations = _shared.emit_annotations


def render_markdown(totals, failures, step_outcome, log_tail, latency_reports=None):
    return _shared.render_markdown(
        totals,
        failures,
        step_outcome,
        log_tail,
        title="OpenSim Live Protocol Tests",
        include_log_section=bool(step_outcome and step_outcome != "success"),
        log_title="OpenSim Console Log (tail)",
        log_name="opensim.log",
        latency_reports=latency_reports,
    )


def main(argv=None):
    ap = argparse.ArgumentParser(description="Publish JUnit summary and annotations for OpenSim Live Tests.")
    ap.add_argument("--results-dir", default="core/build/test-results/liveTest")
    ap.add_argument("--latency-dir", default="core/build/reports/live-latency")
    ap.add_argument("--opensim-log", default="/tmp/linkpoint-opensim/opensim.log")
    ap.add_argument("--step-outcome", default="")
    ap.add_argument("--summary-file", default=os.environ.get("GITHUB_STEP_SUMMARY", ""))
    args = ap.parse_args(argv)

    shared_argv = [
        "--title", "OpenSim Live Protocol Tests",
        "--results-dir", args.results_dir,
        "--latency-dir", args.latency_dir,
        "--step-outcome", args.step_outcome,
        "--log-file", args.opensim_log,
        "--log-title", "OpenSim Console Log (tail)",
        "--log-on-failure-only",
        "--summary-file", args.summary_file,
    ]
    return _shared.main(shared_argv)


if __name__ == "__main__":
    sys.exit(main())
