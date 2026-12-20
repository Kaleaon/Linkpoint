#!/usr/bin/env python3
"""Structural tests for .github/workflows/reusable-verify.yml caching and lint gating."""

from __future__ import annotations

import json
from pathlib import Path
import subprocess
import unittest

REPO_ROOT = Path(__file__).resolve().parents[2]
REUSABLE_VERIFY_YML = REPO_ROOT / ".github" / "workflows" / "reusable-verify.yml"
BENCHMARK_BASELINE_REFRESH_YML = (
    REPO_ROOT / ".github" / "workflows" / "benchmark-baseline-refresh.yml"
)
PUBLISH_YML = REPO_ROOT / ".github" / "workflows" / "publish.yml"
EXPECTED_CACHE_SHA = "55cc8345863c7cc4c66a329aec7e433d2d1c52a9"

EXPECTED_BUILD_CACHE_SPECS = {
    "core-and-mockgrid": (
        "core",
        ["core-"],
    ),
    "app-test-and-lint": (
        "app-test",
        ["app-test-", "app-build-", "core-"],
    ),
    "app-lint-debug": (
        "app-lint-debug",
        ["app-lint-debug-", "app-test-", "app-build-", "core-"],
    ),
    "app-lint-release": (
        "app-lint-release",
        ["app-lint-release-", "app-build-", "app-test-", "core-"],
    ),
    "app-build": (
        "app-build",
        ["app-build-", "app-lint-release-", "app-test-", "core-"],
    ),
    "app-instrumentation": (
        "app-instrumentation",
        ["app-instrumentation-", "app-test-", "core-"],
    ),
    "app-macrobenchmark": (
        "app-macrobenchmark",
        ["app-macrobenchmark-", "app-instrumentation-", "app-test-", "core-"],
    ),
    "wear-test-and-lint": (
        "wear-test",
        ["wear-test-", "core-"],
    ),
    "import-build-compile": (
        "import-build-compile",
        ["import-build-compile-", "app-build-", "app-test-", "core-"],
    ),
    "benchmarks": (
        "benchmarks",
        ["benchmarks-", "app-test-", "core-"],
    ),
}

EXPECTED_CONFIG_CACHE_HASH = (
    "hashFiles('gradle.properties', 'settings.gradle.kts', '**/build.gradle.kts', "
    "'gradle/libs.versions.toml', 'gradle/wrapper/gradle-wrapper.properties', "
    "'gradle/signing.gradle.kts')"
)
EXPECTED_IMPORT_BUILD_CONFIG_CACHE_HASH = (
    "hashFiles('gradle.properties', 'settings.gradle.kts', '**/build.gradle.kts', "
    "'gradle/libs.versions.toml', 'gradle/wrapper/gradle-wrapper.properties', "
    "'gradle/signing.gradle.kts', 'tools/ci/export_sync_branches.py')"
)

EXPECTED_MODE_SCOPED_CONFIG_CACHE_KEYS = {
    "core-and-mockgrid": (
        "gradle-config-cache-v2-${{ runner.os }}-core-and-mockgrid-"
        "${{ github.event_name == 'pull_request' && 'pr' || 'full' }}-"
        "spotless-${{ needs.preflight.outputs.spotless }}-"
        "core-${{ needs.preflight.outputs.core }}-"
        "mockgrid-${{ needs.preflight.outputs.mockgrid }}-"
        "oar-${{ inputs.verify_mockgrid_oar }}-"
        f"${{{{ {EXPECTED_CONFIG_CACHE_HASH} }}}}"
    ),
    "wear-test-and-lint": (
        "gradle-config-cache-v2-${{ runner.os }}-wear-test-and-lint-"
        "${{ github.event_name != 'pull_request' && inputs.assemble_apks && 'release' || 'debug' }}-"
        f"${{{{ {EXPECTED_CONFIG_CACHE_HASH} }}}}"
    ),
}


def _load_workflow(path: Path) -> dict:
    ruby_script = (
        'require "yaml"; require "json"; '
        'wf = YAML.safe_load(File.read(ARGV[0], encoding: "UTF-8"), permitted_classes: [Symbol], aliases: true); '
        'puts JSON.generate(wf)'
    )
    proc = subprocess.run(
        ["ruby", "-e", ruby_script, str(path)],
        capture_output=True,
        text=True,
        check=True,
    )
    return json.loads(proc.stdout)


def _load_reusable_verify_jobs() -> dict:
    return _load_workflow(REUSABLE_VERIFY_YML)["jobs"]


class ReusableVerifyWorkflowTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        super().setUpClass()
        cls._jobs = _load_reusable_verify_jobs()

    def test_all_gradle_jobs_use_split_build_and_config_caches_with_fallbacks(self) -> None:
        for job_id, (prefix, expected_fallback_prefixes) in EXPECTED_BUILD_CACHE_SPECS.items():
            with self.subTest(job=job_id):
                steps = self._jobs[job_id]["steps"]

                for step in steps:
                    if not isinstance(step, dict):
                        continue
                    uses = str(step.get("uses") or "")
                    self.assertFalse(
                        uses.startswith("actions/cache@"),
                        f"{job_id}: expected split actions/cache/restore+save, found {uses}",
                    )

                build_restores = [
                    s for s in steps
                    if isinstance(s, dict)
                    and s.get("uses") == f"actions/cache/restore@{EXPECTED_CACHE_SHA}"
                    and s.get("with", {}).get("path") == "~/.gradle/caches/build-cache-1"
                ]
                build_saves = [
                    s for s in steps
                    if isinstance(s, dict)
                    and s.get("uses") == f"actions/cache/save@{EXPECTED_CACHE_SHA}"
                    and s.get("with", {}).get("path") == "~/.gradle/caches/build-cache-1"
                ]
                self.assertEqual(len(build_restores), 1, f"{job_id}: expected 1 build-cache restore step")
                self.assertEqual(len(build_saves), 1, f"{job_id}: expected 1 build-cache save step")

                expected_build_key = (
                    f"gradle-build-cache-v2-${{{{ runner.os }}}}-{prefix}"
                    "-${{ github.sha }}-${{ github.run_attempt }}"
                )
                self.assertEqual(build_restores[0].get("id"), "restore-build-cache")
                self.assertEqual(build_restores[0]["with"]["key"], expected_build_key)
                self.assertEqual(build_saves[0]["with"]["key"], expected_build_key)

                actual_fallbacks = [
                    line.strip()
                    for line in build_restores[0]["with"]["restore-keys"].splitlines()
                    if line.strip()
                ]
                expected_fallbacks = [
                    f"gradle-build-cache-v2-${{{{ runner.os }}}}-{fb}"
                    for fb in expected_fallback_prefixes
                ]
                self.assertEqual(actual_fallbacks, expected_fallbacks)

                build_save_if = str(build_saves[0].get("if") or "")
                self.assertIn("always()", build_save_if)
                self.assertIn("!cancelled()", build_save_if)
                self.assertIn("github.event_name != 'pull_request'", build_save_if)
                self.assertIn("steps.restore-build-cache.outputs.cache-hit != 'true'", build_save_if)

                expected_config_path = (
                    "${{ runner.temp }}/import-build-verify/import-build/.gradle/configuration-cache"
                    if job_id == "import-build-compile"
                    else ".gradle/configuration-cache"
                )
                config_restores = [
                    s for s in steps
                    if isinstance(s, dict)
                    and s.get("uses") == f"actions/cache/restore@{EXPECTED_CACHE_SHA}"
                    and s.get("with", {}).get("path") == expected_config_path
                ]
                config_saves = [
                    s for s in steps
                    if isinstance(s, dict)
                    and s.get("uses") == f"actions/cache/save@{EXPECTED_CACHE_SHA}"
                    and s.get("with", {}).get("path") == expected_config_path
                ]
                self.assertEqual(len(config_restores), 1, f"{job_id}: expected 1 config-cache restore step")
                self.assertEqual(len(config_saves), 1, f"{job_id}: expected 1 config-cache save step")

                expected_config_hash = (
                    EXPECTED_IMPORT_BUILD_CONFIG_CACHE_HASH
                    if job_id == "import-build-compile"
                    else EXPECTED_CONFIG_CACHE_HASH
                )
                expected_config_key = EXPECTED_MODE_SCOPED_CONFIG_CACHE_KEYS.get(
                    job_id,
                    f"gradle-config-cache-v2-${{{{ runner.os }}}}-{job_id}-${{{{ {expected_config_hash} }}}}",
                )
                self.assertEqual(config_restores[0].get("id"), "restore-config-cache")
                self.assertEqual(config_restores[0]["with"]["key"], expected_config_key)
                self.assertEqual(config_saves[0]["with"]["key"], expected_config_key)

                config_save_if = str(config_saves[0].get("if") or "")
                self.assertIn(
                    "success()",
                    config_save_if,
                    f"{job_id}: config cache save must be gated on success()",
                )
                self.assertNotIn(
                    "always()",
                    config_save_if,
                    f"{job_id}: config cache save must not use always()",
                )
                if job_id in EXPECTED_MODE_SCOPED_CONFIG_CACHE_KEYS:
                    self.assertNotIn("github.event_name != 'pull_request'", config_save_if)
                else:
                    self.assertIn("github.event_name != 'pull_request'", config_save_if)
                self.assertIn("steps.restore-config-cache.outcome == 'success'", config_save_if)
                self.assertIn("steps.restore-config-cache.outputs.cache-hit != 'true'", config_save_if)
                if job_id == "app-test-and-lint":
                    self.assertIn("needs.preflight.outputs.app == 'true'", config_save_if)

    def test_benchmark_baseline_refresh_uses_split_build_and_config_caches(self) -> None:
        wf = _load_workflow(BENCHMARK_BASELINE_REFRESH_YML)
        steps = wf["jobs"]["refresh-baseline"]["steps"]

        for step in steps:
            if not isinstance(step, dict):
                continue
            uses = str(step.get("uses") or "")
            self.assertFalse(
                uses.startswith("actions/cache@"),
                f"refresh-baseline: expected split actions/cache/restore+save, found {uses}",
            )

        build_restores = [
            (idx, s)
            for idx, s in enumerate(steps)
            if isinstance(s, dict)
            and s.get("uses") == f"actions/cache/restore@{EXPECTED_CACHE_SHA}"
            and s.get("with", {}).get("path") == "~/.gradle/caches/build-cache-1"
        ]
        build_saves = [
            (idx, s)
            for idx, s in enumerate(steps)
            if isinstance(s, dict)
            and s.get("uses") == f"actions/cache/save@{EXPECTED_CACHE_SHA}"
            and s.get("with", {}).get("path") == "~/.gradle/caches/build-cache-1"
        ]
        self.assertEqual(len(build_restores), 1)
        self.assertEqual(len(build_saves), 1)

        build_restore_idx, build_restore = build_restores[0]
        build_save_idx, build_save = build_saves[0]
        expected_build_key = (
            "gradle-build-cache-v2-${{ runner.os }}-benchmarks-"
            "${{ github.sha }}-${{ github.run_attempt }}"
        )
        self.assertEqual(build_restore.get("id"), "restore-build-cache")
        self.assertEqual(build_restore["with"]["key"], expected_build_key)
        self.assertEqual(build_save["with"]["key"], expected_build_key)

        actual_fallbacks = [
            line.strip()
            for line in build_restore["with"]["restore-keys"].splitlines()
            if line.strip()
        ]
        expected_fallbacks = [
            "gradle-build-cache-v2-${{ runner.os }}-benchmarks-",
            "gradle-build-cache-v2-${{ runner.os }}-app-test-",
            "gradle-build-cache-v2-${{ runner.os }}-core-",
        ]
        self.assertEqual(actual_fallbacks, expected_fallbacks)

        build_save_if = str(build_save.get("if") or "")
        self.assertIn("always()", build_save_if)
        self.assertIn("!cancelled()", build_save_if)
        self.assertIn("steps.restore-build-cache.outcome == 'success'", build_save_if)
        self.assertIn("steps.restore-build-cache.outputs.cache-hit != 'true'", build_save_if)

        config_restores = [
            (idx, s)
            for idx, s in enumerate(steps)
            if isinstance(s, dict)
            and s.get("uses") == f"actions/cache/restore@{EXPECTED_CACHE_SHA}"
            and s.get("with", {}).get("path") == ".gradle/configuration-cache"
        ]
        config_saves = [
            (idx, s)
            for idx, s in enumerate(steps)
            if isinstance(s, dict)
            and s.get("uses") == f"actions/cache/save@{EXPECTED_CACHE_SHA}"
            and s.get("with", {}).get("path") == ".gradle/configuration-cache"
        ]
        self.assertEqual(len(config_restores), 1)
        self.assertEqual(len(config_saves), 1)

        config_restore_idx, config_restore = config_restores[0]
        config_save_idx, config_save = config_saves[0]
        expected_config_key = (
            "gradle-config-cache-v2-${{ runner.os }}-benchmarks-"
            f"${{{{ {EXPECTED_CONFIG_CACHE_HASH} }}}}"
        )
        self.assertEqual(config_restore.get("id"), "restore-config-cache")
        self.assertEqual(config_restore["with"]["key"], expected_config_key)
        self.assertEqual(config_save["with"]["key"], expected_config_key)

        config_save_if = str(config_save.get("if") or "")
        self.assertIn(
            "success()",
            config_save_if,
            "refresh-baseline: config cache save must be gated on success()",
        )
        self.assertNotIn(
            "always()",
            config_save_if,
            "refresh-baseline: config cache save must not use always()",
        )
        self.assertIn("steps.restore-config-cache.outcome == 'success'", config_save_if)
        self.assertIn("steps.restore-config-cache.outputs.cache-hit != 'true'", config_save_if)

        gradle_indices = [
            idx
            for idx, s in enumerate(steps)
            if isinstance(s, dict) and "./gradlew" in str(s.get("run") or "")
        ]
        self.assertEqual(len(gradle_indices), 1)
        gradle_idx = gradle_indices[0]
        self.assertLess(build_restore_idx, gradle_idx)
        self.assertLess(config_restore_idx, gradle_idx)
        self.assertGreater(build_save_idx, gradle_idx)
        self.assertGreater(config_save_idx, gradle_idx)

    def test_app_lint_debug_runs_in_parallel_job_independent_of_unit_tests(self) -> None:
        steps = self._jobs["app-test-and-lint"]["steps"]
        by_id = {s.get("id"): (idx, s) for idx, s in enumerate(steps) if isinstance(s, dict) and s.get("id")}

        self.assertIn("app-tests", by_id)
        self.assertNotIn("app-lint-debug", by_id)
        _, tests_step = by_id["app-tests"]

        tests_run = str(tests_step.get("run") or "")
        for task in (
            ":app:verifyDesignTokensParity",
            ":app:testNativeTexcomp",
            ":app:testNativeJ2k",
            ":app:testNativeVorbis",
            ":app:testDebugUnitTest",
            ":app:compileDebugAndroidTestKotlin",
            ":app:checkDebugAarMetadata",
        ):
            self.assertIn(task, tests_run)
        self.assertIn("--dependency-verification=strict", tests_run)
        self.assertIn("--continue", tests_run)
        self.assertNotIn(":app:lintDebug", tests_run)

        junit_steps = [s for s in steps if isinstance(s, dict) and "report_junit.py" in str(s.get("run") or "")]
        self.assertEqual(len(junit_steps), 1)
        self.assertIn("!cancelled()", str(junit_steps[0].get("if") or ""))
        self.assertIn("steps.app-tests.outcome != 'skipped'", str(junit_steps[0].get("if") or ""))

        lint_job = self._jobs["app-lint-debug"]
        self.assertEqual(lint_job.get("needs"), ["preflight"])
        self.assertEqual(lint_job.get("if"), "needs.preflight.outputs.app == 'true'")

        lint_steps = lint_job["steps"]
        gradle_steps = [s for s in lint_steps if isinstance(s, dict) and "./gradlew" in str(s.get("run") or "")]
        self.assertEqual(len(gradle_steps), 1)
        lint_run = str(gradle_steps[0].get("run") or "")
        self.assertIn(":app:lintDebug", lint_run)
        self.assertIn("--dependency-verification=strict", lint_run)
        self.assertIn("--build-cache", lint_run)
        self.assertIn("--no-daemon", lint_run)
        self.assertIn("--stacktrace", lint_run)

        upload_steps = [
            s for s in lint_steps
            if isinstance(s, dict) and str(s.get("uses") or "").startswith("actions/upload-artifact@")
        ]
        self.assertEqual(len(upload_steps), 1)
        self.assertEqual(upload_steps[0].get("if"), "failure() || cancelled()")
        self.assertEqual(upload_steps[0]["with"]["name"], "app-lint-debug-reports-${{ github.run_attempt }}")
        self.assertIn("app/build/reports/lint-results-*.*", upload_steps[0]["with"]["path"])


    def test_instrumentation_override_is_manual_publish_only_and_default_off(self) -> None:
        publish = _load_workflow(PUBLISH_YML)
        # Ruby YAML 1.1 parses the bare key `on` as boolean true.
        triggers = publish.get("on") or publish.get("true") or publish.get(True)
        dispatch = triggers["workflow_dispatch"]
        override = dispatch["inputs"]["override_instrumentation_failure"]
        self.assertEqual(override["type"], "boolean")
        self.assertIs(override["default"], False)
        self.assertIs(override["required"], False)

        verify_with = publish["jobs"]["verify"]["with"]
        self.assertEqual(
            verify_with["instrumentation_non_blocking"],
            "${{ github.event_name == 'workflow_dispatch' && "
            "inputs.override_instrumentation_failure }}",
        )

        reusable = _load_workflow(REUSABLE_VERIFY_YML)
        reusable_triggers = reusable.get("on") or reusable.get("true") or reusable.get(True)
        reusable_input = reusable_triggers["workflow_call"]["inputs"][
            "instrumentation_non_blocking"
        ]
        self.assertEqual(reusable_input["type"], "boolean")
        self.assertIs(reusable_input["default"], False)

        reusable_outputs = reusable_triggers["workflow_call"].get("outputs", {})
        self.assertEqual(
            reusable_outputs.get("instrumentation_outcome", {}).get("value"),
            "${{ jobs.app-instrumentation.outputs.instrumentation_outcome }}",
        )

        instrumentation_job = self._jobs["app-instrumentation"]
        self.assertEqual(
            instrumentation_job.get("outputs", {}).get("instrumentation_outcome"),
            "${{ steps.app-instrumentation-tests.outcome }}",
        )

        steps = instrumentation_job["steps"]
        by_id = {s.get("id"): s for s in steps if isinstance(s, dict) and s.get("id")}
        self.assertEqual(
            by_id["app-instrumentation-tests"].get("continue-on-error"),
            "${{ inputs.instrumentation_non_blocking }}",
        )

        upload_steps = [
            s for s in steps
            if isinstance(s, dict)
            and s.get("name") == "Upload instrumentation JUnit XML and HTML failure reports"
        ]
        self.assertEqual(len(upload_steps), 1)
        upload_step = upload_steps[0]
        self.assertEqual(
            upload_step.get("if"),
            "${{ !cancelled() && (failure() || steps.app-instrumentation-tests.outcome == 'failure') }}",
        )
        self.assertEqual(
            upload_step.get("uses"),
            "actions/upload-artifact@cf430e030ddbb5b0abf93d22962f4752f3646cd9",
        )
        self.assertEqual(
            upload_step.get("with", {}).get("name"),
            "app-instrumentation-reports-${{ github.run_attempt }}",
        )
        self.assertEqual(
            upload_step.get("with", {}).get("if-no-files-found"),
            "ignore",
        )

        release_steps = publish["jobs"]["release"]["steps"]
        notes_steps = [
            s for s in release_steps
            if isinstance(s, dict) and s.get("name") == "Prepare GitHub Release notes"
        ]
        self.assertEqual(len(notes_steps), 1)
        self.assertEqual(
            notes_steps[0].get("env", {}).get("INSTRUMENTATION_OUTCOME"),
            "${{ needs.verify.outputs.instrumentation_outcome }}",
        )

    def test_device_test_step_timeouts_fire_before_job_timeouts(self) -> None:
        # Publish #694: the instrumentation step hung until the 60-minute
        # job timeout cancelled the whole job. Job cancellation is not
        # absorbed by the step's continue-on-error override and skips the
        # warn/report/upload steps, so the manual override never took
        # effect and the Verify Gate failed. A step-level timeout is a
        # step failure instead: the override absorbs it (warn fires,
        # reports upload), and without the override the job still fails
        # and the Verify Gate still blocks. Pin both device-test steps
        # strictly inside their job timeouts, with headroom for setup and
        # the post steps, and pin the job timeouts so the gap cannot be
        # closed by raising them.
        cases = [
            (
                "app-instrumentation",
                "app-instrumentation-tests",
                60,
                55,
                "Warn that instrumentation failure was overridden for this manual Publish",
                "${{ inputs.instrumentation_non_blocking && "
                "steps.app-instrumentation-tests.outcome == 'failure' }}",
            ),
            (
                "app-macrobenchmark",
                "app-macrobenchmark-tests",
                90,
                80,
                "Warn that macrobenchmark failure was overridden for this manual Publish",
                "${{ inputs.instrumentation_non_blocking && "
                "(steps.app-macrobenchmark-tests.outcome == 'failure' || "
                "steps.macrobenchmark-report.outcome == 'failure') }}",
            ),
        ]
        for job_id, step_id, job_timeout, step_timeout, warn_name, warn_if in cases:
            with self.subTest(job=job_id):
                job = self._jobs[job_id]
                self.assertEqual(int(job.get("timeout-minutes", 0)), job_timeout)
                steps = job["steps"]
                by_id = {
                    s.get("id"): s
                    for s in steps
                    if isinstance(s, dict) and s.get("id")
                }
                self.assertIn(step_id, by_id)
                step = by_id[step_id]
                self.assertEqual(int(step.get("timeout-minutes", 0)), step_timeout)
                self.assertLess(step_timeout, job_timeout)
                self.assertGreaterEqual(job_timeout - step_timeout, 5)
                self.assertEqual(
                    step.get("continue-on-error"),
                    "${{ inputs.instrumentation_non_blocking }}",
                )
                warn_steps = [
                    s for s in steps
                    if isinstance(s, dict) and s.get("name") == warn_name
                ]
                self.assertEqual(len(warn_steps), 1)
                self.assertEqual(warn_steps[0].get("if"), warn_if)

    def test_ci_helper_tests_run_in_parallel_job_gated_by_verify_gate(self) -> None:
        preflight_steps = self._jobs["preflight"]["steps"]
        preflight_runs = "\n".join(
            str(step.get("run") or "")
            for step in preflight_steps
            if isinstance(step, dict)
        )
        self.assertNotIn(
            "unittest discover",
            preflight_runs,
            "preflight must not run serial unittest discover steps",
        )

        self.assertIn("ci-helper-tests", self._jobs)
        helper_job = self._jobs["ci-helper-tests"]
        self.assertEqual(helper_job.get("needs"), ["preflight"])
        self.assertEqual(
            helper_job.get("if"),
            "needs.preflight.outputs.ci_helpers == 'true' || github.event_name != 'pull_request'",
        )

        helper_steps = helper_job.get("steps", [])
        checkout_steps = [
            step
            for step in helper_steps
            if isinstance(step, dict)
            and str(step.get("uses") or "").startswith("actions/checkout@")
        ]
        self.assertEqual(len(checkout_steps), 1, "ci-helper-tests must check out the repository")
        helper_runs = "\n".join(
            str(step.get("run") or "")
            for step in helper_steps
            if isinstance(step, dict)
        )
        self.assertIn("python3 -m unittest discover -s tools/ci", helper_runs)
        self.assertIn("python3 -m unittest discover -s tools/opensim", helper_runs)

        verify_gate = self._jobs["verify-gate"]
        self.assertIn("ci-helper-tests", verify_gate.get("needs", []))
        gate_step = verify_gate["steps"][0]
        gate_env = gate_step.get("env", {})
        self.assertEqual(
            gate_env.get("RUN_CI_HELPER_TESTS"),
            "${{ needs.preflight.outputs.ci_helpers == 'true' || github.event_name != 'pull_request' }}",
        )
        self.assertEqual(
            gate_env.get("CI_HELPER_TESTS_RESULT"),
            "${{ needs.ci-helper-tests.result }}",
        )
        gate_run = str(gate_step.get("run") or "")
        self.assertIn(
            'check_job "ci-helper-tests" "${RUN_CI_HELPER_TESTS}" "${CI_HELPER_TESTS_RESULT}"',
            gate_run,
        )

    def test_benchmarks_job_and_verify_gate_use_preflight_benchmarks_output(self) -> None:
        preflight_outputs = self._jobs["preflight"]["outputs"]
        self.assertEqual(
            preflight_outputs.get("benchmarks"),
            "${{ steps.changes.outputs.benchmarks }}",
        )

        benchmarks_job = self._jobs["benchmarks"]
        self.assertEqual(
            benchmarks_job.get("if"),
            "needs.preflight.outputs.benchmarks == 'true'",
        )

        verify_gate_steps = self._jobs["verify-gate"]["steps"]
        gate_envs = [
            step.get("env", {})
            for step in verify_gate_steps
            if isinstance(step, dict) and isinstance(step.get("env"), dict)
        ]
        self.assertTrue(gate_envs, "verify-gate must define an env block")
        self.assertEqual(
            gate_envs[0].get("RUN_BENCHMARKS"),
            "${{ needs.preflight.outputs.benchmarks == 'true' }}",
        )

    def test_app_macrobenchmark_runs_in_parallel_job_with_iterations_and_baseline_gate(self) -> None:
        instr_steps = self._jobs["app-instrumentation"]["steps"]
        instr_by_id = {
            s.get("id"): (idx, s)
            for idx, s in enumerate(instr_steps)
            if isinstance(s, dict) and s.get("id")
        }
        self.assertIn("app-instrumentation-tests", instr_by_id)
        self.assertNotIn("macrobenchmark-report", instr_by_id)
        _, instr_tests_step = instr_by_id["app-instrumentation-tests"]
        instr_tests_run = str(instr_tests_step.get("run") or "")
        self.assertIn(":app:pixel6Api34AtdDebugAndroidTest", instr_tests_run)
        self.assertNotIn(":macrobenchmark:", instr_tests_run)

        self.assertIn("app-macrobenchmark", self._jobs)
        macro_job = self._jobs["app-macrobenchmark"]
        self.assertEqual(macro_job.get("needs"), ["preflight"])
        self.assertEqual(macro_job.get("if"), self._jobs["app-instrumentation"].get("if"))
        self.assertGreaterEqual(int(macro_job.get("timeout-minutes", 0)), 60)

        steps = macro_job["steps"]
        by_id = {s.get("id"): (idx, s) for idx, s in enumerate(steps) if isinstance(s, dict) and s.get("id")}

        self.assertIn("app-macrobenchmark-tests", by_id)
        self.assertIn("macrobenchmark-report", by_id)
        tests_idx, tests_step = by_id["app-macrobenchmark-tests"]
        report_idx, report_step = by_id["macrobenchmark-report"]
        self.assertLess(tests_idx, report_idx, "macrobenchmark-report must run after app-macrobenchmark-tests")

        self.assertEqual(
            tests_step.get("continue-on-error"),
            "${{ inputs.instrumentation_non_blocking }}",
        )
        tests_run = str(tests_step.get("run") or "")
        self.assertIn(":macrobenchmark:assembleBenchmark", tests_run)
        self.assertIn(":macrobenchmark:pixel6Api34AtdBenchmarkAndroidTest", tests_run)
        self.assertIn("linkpoint.benchmark.iterations=3", tests_run)
        self.assertIn("linkpoint.benchmark.suiteTier=${{ github.event_name == 'pull_request' && 'pr' || 'full' }}", tests_run)
        self.assertIn("notClass=app.linkpoint.macrobenchmark.BaselineProfileGenerator", tests_run)
        self.assertIn("--dependency-verification=strict", tests_run)

        report_run = str(report_step.get("run") or "")
        self.assertIn("tools/ci/report_benchmarks.py", report_run)
        self.assertIn("tools/ci/macrobenchmark_baseline.json", report_run)
        self.assertEqual(
            report_step.get("continue-on-error"),
            "${{ inputs.instrumentation_non_blocking }}",
        )

        upload_steps = [
            s for s in steps
            if isinstance(s, dict)
            and s.get("name") == "Upload macrobenchmark JSON and instrumentation reports"
        ]
        self.assertEqual(len(upload_steps), 1)
        self.assertEqual(
            upload_steps[0].get("with", {}).get("name"),
            "app-macrobenchmark-reports-${{ github.run_attempt }}",
        )

        verify_gate = self._jobs["verify-gate"]
        self.assertIn("app-macrobenchmark", verify_gate.get("needs", []))
        gate_step = verify_gate["steps"][0]
        gate_env = gate_step.get("env", {})
        self.assertEqual(
            gate_env.get("RUN_APP_MACROBENCHMARK"),
            gate_env.get("RUN_APP_INSTRUMENTATION"),
        )
        self.assertEqual(
            gate_env.get("APP_MACROBENCHMARK_RESULT"),
            "${{ needs.app-macrobenchmark.result }}",
        )
        gate_run = str(gate_step.get("run") or "")
        self.assertIn(
            'check_job "app-macrobenchmark" "${RUN_APP_MACROBENCHMARK}" "${APP_MACROBENCHMARK_RESULT}"',
            gate_run,
        )

    def test_app_instrumentation_publishes_pss_soak_summary_after_upload(self) -> None:
        steps = self._jobs["app-instrumentation"]["steps"]
        upload_idx = next(
            idx for idx, s in enumerate(steps)
            if isinstance(s, dict)
            and s.get("name") == "Upload multi-teleport PSS soak and trim summary reports"
        )
        summary_idx = next(
            idx for idx, s in enumerate(steps)
            if isinstance(s, dict)
            and "report_pss_soak.py" in str(s.get("run") or "")
        )
        self.assertEqual(summary_idx, upload_idx + 1)
        self.assertEqual(steps[summary_idx].get("id"), "pss-soak-report")
        self.assertEqual(steps[summary_idx].get("if"), steps[upload_idx].get("if"))
        self.assertEqual(
            steps[summary_idx].get("continue-on-error"),
            "${{ inputs.instrumentation_non_blocking }}",
        )
        self.assertIn("--baseline tools/ci/pss_soak_baseline.json", str(steps[summary_idx].get("run") or ""))

    def test_native_build_jobs_wire_ccache_restore_save_and_diagnostics(self) -> None:
        expected_jobs = {
            "app-build": ("app-build", None),
            "app-instrumentation": ("app-instrumentation", "app-instrumentation-tests"),
            "app-macrobenchmark": ("app-macrobenchmark", "app-macrobenchmark-tests"),
        }
        for job_id, (scope, required_test_step_id) in expected_jobs.items():
            with self.subTest(job=job_id):
                steps = self._jobs[job_id]["steps"]
                setup_steps = [
                    (idx, s)
                    for idx, s in enumerate(steps)
                    if isinstance(s, dict) and "./tools/ci/install_ccache.sh" in str(s.get("run") or "")
                ]
                self.assertEqual(len(setup_steps), 1)
                setup_idx, setup_step = setup_steps[0]
                setup_run = str(setup_step.get("run") or "")
                self.assertIn("CCACHE_DIR=", setup_run)
                self.assertIn("CCACHE_MAXSIZE=", setup_run)
                self.assertIn("CCACHE_COMPRESS=1", setup_run)

                ccache_restores = [
                    (idx, s)
                    for idx, s in enumerate(steps)
                    if isinstance(s, dict)
                    and s.get("uses") == f"actions/cache/restore@{EXPECTED_CACHE_SHA}"
                    and s.get("with", {}).get("path") == "~/.cache/ccache"
                ]
                ccache_saves = [
                    (idx, s)
                    for idx, s in enumerate(steps)
                    if isinstance(s, dict)
                    and s.get("uses") == f"actions/cache/save@{EXPECTED_CACHE_SHA}"
                    and s.get("with", {}).get("path") == "~/.cache/ccache"
                ]
                self.assertEqual(len(ccache_restores), 1)
                self.assertEqual(len(ccache_saves), 1)

                restore_idx, restore_step = ccache_restores[0]
                save_idx, save_step = ccache_saves[0]
                expected_key = (
                    f"ccache-v1-${{{{ runner.os }}}}-{scope}-ndk-28.2.13676358-"
                    "${{ hashFiles('app/src/main/cpp/**') }}"
                )
                self.assertEqual(restore_step.get("id"), "restore-ccache")
                self.assertEqual(restore_step["with"]["key"], expected_key)
                self.assertEqual(save_step["with"]["key"], expected_key)
                self.assertIn(
                    f"ccache-v1-${{{{ runner.os }}}}-{scope}-ndk-28.2.13676358-",
                    str(restore_step["with"].get("restore-keys") or ""),
                )

                save_if = str(save_step.get("if") or "")
                self.assertIn("success()", save_if)
                self.assertNotIn("always()", save_if)
                if required_test_step_id is not None:
                    self.assertIn(
                        f"steps.{required_test_step_id}.outcome == 'success'",
                        save_if,
                    )
                self.assertIn("github.event_name != 'pull_request'", save_if)
                self.assertIn("steps.restore-ccache.outcome == 'success'", save_if)
                self.assertIn("steps.restore-ccache.outputs.cache-hit != 'true'", save_if)

                gradle_steps = [
                    (idx, s)
                    for idx, s in enumerate(steps)
                    if isinstance(s, dict) and "./gradlew" in str(s.get("run") or "")
                ]
                self.assertEqual(len(gradle_steps), 1)
                gradle_idx, gradle_step = gradle_steps[0]
                gradle_run = str(gradle_step.get("run") or "")
                self.assertIn("-Plinkpoint.ccachePath=$(command -v ccache)", gradle_run)
                self.assertIn("--dependency-verification=strict", gradle_run)

                stats_steps = [
                    (idx, s)
                    for idx, s in enumerate(steps)
                    if isinstance(s, dict) and "ccache -s" in str(s.get("run") or "")
                ]
                self.assertEqual(len(stats_steps), 1)
                stats_idx, stats_step = stats_steps[0]
                stats_if = str(stats_step.get("if") or "")
                self.assertIn("always()", stats_if)
                self.assertIn("!cancelled()", stats_if)
                self.assertIn("steps.restore-ccache.outcome != 'skipped'", stats_if)

                self.assertLess(setup_idx, gradle_idx)
                self.assertLess(restore_idx, gradle_idx)
                self.assertGreater(stats_idx, gradle_idx)
                self.assertGreater(save_idx, gradle_idx)

    def test_app_instrumentation_uploads_and_verifies_thermal_stability_reports(self) -> None:
        steps = self._jobs["app-instrumentation"]["steps"]
        upload_idx = next(
            idx for idx, s in enumerate(steps)
            if isinstance(s, dict)
            and s.get("name") == "Upload thermal stability and SceneDiagnostics reports"
        )
        verify_idx = next(
            idx for idx, s in enumerate(steps)
            if isinstance(s, dict)
            and "verify_thermal_stability_report.py" in str(s.get("run") or "")
        )
        self.assertEqual(verify_idx, upload_idx + 1)
        upload_step = steps[upload_idx]
        self.assertEqual(
            upload_step.get("uses"),
            "actions/upload-artifact@cf430e030ddbb5b0abf93d22962f4752f3646cd9",
        )
        self.assertEqual(
            upload_step.get("with", {}).get("name"),
            "app-instrumentation-thermal-stability-reports-${{ github.run_attempt }}",
        )
        self.assertIn(
            "--results-dir app/build/outputs/managed_device_android_test_additional_output",
            str(steps[verify_idx].get("run") or ""),
        )


if __name__ == "__main__":
    unittest.main()
