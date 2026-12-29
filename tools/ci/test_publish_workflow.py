#!/usr/bin/env python3
"""Behavioral simulation tests for .github/workflows/publish.yml workflow scripts."""

from __future__ import annotations

import hashlib
import json
import os
from pathlib import Path
import re
import shlex
import stat
import subprocess
import tempfile
import unittest

REPO_ROOT = Path(__file__).resolve().parents[2]
PUBLISH_YML = REPO_ROOT / ".github" / "workflows" / "publish.yml"

FAKE_GH_SCRIPT = """#!/usr/bin/env python3
import json
import os
from pathlib import Path
import subprocess
import sys
from urllib.parse import parse_qs, urlsplit

state_path = Path(os.environ["FAKE_GH_STATE"])
state = json.loads(state_path.read_text(encoding="utf-8"))
args = sys.argv[1:]
state.setdefault("log", []).append(args)


def save() -> None:
    state_path.write_text(json.dumps(state, indent=2), encoding="utf-8")


def emit_json(payload_text: str, jq_expr: str | None) -> None:
    if jq_expr is not None:
        proc = subprocess.run(
            ["jq", "-r", jq_expr],
            input=payload_text,
            text=True,
            capture_output=True,
            check=False,
        )
        if proc.returncode != 0:
            sys.stderr.write(proc.stderr)
            sys.exit(proc.returncode)
        sys.stdout.write(proc.stdout)
    else:
        print(payload_text)


if len(args) >= 2 and args[0] == "api":
    paginate = False
    slurp = False
    jq_expr = None
    endpoint = None
    i = 1
    while i < len(args):
        arg = args[i]
        if arg == "--paginate":
            paginate = True
        elif arg == "--slurp":
            slurp = True
        elif arg == "--jq" and i + 1 < len(args):
            jq_expr = args[i + 1]
            i += 1
        elif arg.startswith("--jq="):
            jq_expr = arg.split("=", 1)[1]
        elif not arg.startswith("-") and endpoint is None:
            endpoint = arg
        i += 1

    if endpoint is None:
        save()
        sys.stderr.write(f"Missing api endpoint: {args}\\n")
        sys.exit(1)

    parsed = urlsplit(endpoint)
    path = parsed.path
    query = parse_qs(parsed.query)

    if path.startswith("repos/") and path.endswith("/releases"):
        raw_per_page = query.get("per_page", ["30"])[0]
        try:
            per_page = int(raw_per_page)
        except ValueError:
            per_page = 30
        per_page = max(1, min(per_page, 100))

        releases_list = []
        for tag, rel in state.get("releases", {}).items():
            releases_list.append({
                "tag_name": tag,
                "draft": bool(rel.get("isDraft", False)),
            })

        save()
        if paginate:
            pages = [
                releases_list[idx:idx + per_page]
                for idx in range(0, len(releases_list), per_page)
            ]
            if not pages:
                pages = [[]]
            if slurp:
                payload_text = json.dumps(pages)
            else:
                payload_text = "\\n".join(json.dumps(page) for page in pages)
        else:
            payload_text = json.dumps(releases_list[:per_page])

        emit_json(payload_text, jq_expr)
        sys.exit(0)

    if path.startswith("repos/") and "/commits/" in path:
        ref = path.split("/commits/", 1)[1]
        commits = state.get("commits", {})
        if ref not in commits:
            save()
            sys.stderr.write(f"commit not found: {ref}\\n")
            sys.exit(1)
        commit_val = commits[ref]
        payload = commit_val if isinstance(commit_val, dict) else {"sha": commit_val}
        save()
        emit_json(json.dumps(payload), jq_expr)
        sys.exit(0)

    if path.startswith("repos/") and "/compare/" in path:
        spec = path.split("/compare/", 1)[1]
        compares = state.get("compare", {})
        if spec not in compares:
            save()
            sys.stderr.write(f"compare not found: {spec}\\n")
            sys.exit(1)
        save()
        emit_json(json.dumps(compares[spec]), jq_expr)
        sys.exit(0)

    save()
    sys.stderr.write(f"Unsupported api endpoint: {endpoint}\\n")
    sys.exit(1)

if len(args) >= 3 and args[0] == "release":
    sub = args[1]
    tag = args[2]
    releases = state.setdefault("releases", {})

    if sub == "view":
        if tag not in releases:
            save()
            sys.stderr.write(f"release not found: {tag}\\n")
            sys.exit(1)
        rel = releases[tag]
        out = {
            "isDraft": bool(rel.get("isDraft", False)),
            "assets": rel.get("assets", []),
        }
        save()
        print(json.dumps(out))
        sys.exit(0)

    if sub == "create":
        if tag in releases:
            save()
            sys.stderr.write(f"release already exists: {tag}\\n")
            sys.exit(1)
        is_draft = "--draft" in args
        is_latest = any(a == "--latest=true" for a in args)
        title = ""
        if "--title" in args:
            title = args[args.index("--title") + 1]
        releases[tag] = {
            "isDraft": is_draft,
            "isLatest": is_latest,
            "title": title,
            "assets": [],
        }
        if not is_draft and is_latest:
            state["latest_tag"] = tag
        save()
        sys.exit(0)

    if sub == "edit":
        if tag not in releases:
            save()
            sys.stderr.write(f"release not found: {tag}\\n")
            sys.exit(1)
        rel = releases[tag]
        if "--title" in args:
            rel["title"] = args[args.index("--title") + 1]
        if "--draft=false" in args:
            rel["isDraft"] = False
        elif "--draft=true" in args:
            rel["isDraft"] = True
        for a in args:
            if a == "--latest=true":
                rel["isLatest"] = True
                if not rel["isDraft"]:
                    state["latest_tag"] = tag
            elif a == "--latest=false":
                rel["isLatest"] = False
        save()
        sys.exit(0)

    if sub == "upload":
        if tag not in releases:
            save()
            sys.stderr.write(f"release not found: {tag}\\n")
            sys.exit(1)
        remaining_failures = int(state.get("fail_next_uploads", 0))
        if remaining_failures > 0:
            state["fail_next_uploads"] = remaining_failures - 1
            save()
            sys.stderr.write("simulated transient upload timeout\\n")
            sys.exit(1)
        rel = releases[tag]
        clobber = "--clobber" in args
        file_args = [a for a in args[3:] if not a.startswith("-")]
        by_name = {a["name"]: a for a in rel.get("assets", [])}
        for file_path in file_args:
            p = Path(file_path)
            name = p.name
            if name in by_name and not clobber:
                save()
                sys.stderr.write(f"asset already exists without --clobber: {name}\\n")
                sys.exit(1)
            by_name[name] = {"name": name, "size": p.stat().st_size}
        rel["assets"] = list(by_name.values())
        save()
        sys.exit(0)

save()
sys.stderr.write(f"Unsupported gh invocation: {args}\\n")
sys.exit(1)
"""


def _load_publish_job_steps(job_name: str) -> dict[str, str]:
    ruby_script = (
        'require "yaml"; require "json"; '
        'wf = YAML.safe_load(File.read(ARGV[0], encoding: "UTF-8"), permitted_classes: [Symbol], aliases: true); '
        'steps = wf.fetch("jobs").fetch(ARGV[1]).fetch("steps"); '
        'out = {}; '
        'steps.each { |s| out[s["id"] || s["name"]] = s["run"] if s.is_a?(Hash) && s["run"] }; '
        'puts JSON.generate(out)'
    )
    proc = subprocess.run(
        ["ruby", "-e", ruby_script, str(PUBLISH_YML), job_name],
        capture_output=True,
        text=True,
        check=True,
    )
    return json.loads(proc.stdout)


def _load_all_publish_run_steps() -> dict[str, dict[str, str]]:
    ruby_script = (
        'require "yaml"; require "json"; '
        'wf = YAML.safe_load(File.read(ARGV[0], encoding: "UTF-8"), permitted_classes: [Symbol], aliases: true); '
        'out = {}; '
        'wf.fetch("jobs").each do |job_name, job| '
        '  next unless job.is_a?(Hash) && job["steps"].is_a?(Array); '
        '  job_steps = {}; '
        '  job["steps"].each { |s| job_steps[s["id"] || s["name"]] = s["run"] if s.is_a?(Hash) && s["run"] }; '
        '  out[job_name] = job_steps unless job_steps.empty?; '
        'end; '
        'puts JSON.generate(out)'
    )
    proc = subprocess.run(
        ["ruby", "-e", ruby_script, str(PUBLISH_YML)],
        capture_output=True,
        text=True,
        check=True,
    )
    return json.loads(proc.stdout)


def _load_publish_release_steps() -> dict[str, str]:
    return _load_publish_job_steps("release")


def _parse_github_output(path: Path) -> dict[str, str]:
    outputs: dict[str, str] = {}
    lines = path.read_text(encoding="utf-8").splitlines()
    i = 0
    while i < len(lines):
        line = lines[i]
        if "<<EOF" in line:
            key = line.split("<<EOF", 1)[0]
            val_lines: list[str] = []
            i += 1
            while i < len(lines) and lines[i] != "EOF":
                val_lines.append(lines[i])
                i += 1
            outputs[key] = "\n".join(val_lines)
        elif "=" in line:
            key, val = line.split("=", 1)
            outputs[key] = val
        i += 1
    return outputs


class PublishWorkflowSimulationTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        super().setUpClass()
        cls._scripts = _load_publish_release_steps()
        cls._check_changes_scripts = _load_publish_job_steps("check-changes")

    def _setup_workspace(
        self,
        *,
        run_number: int,
        initial_state: dict,
        include_native_symbols: bool = False,
        include_wear_apk: bool = True,
    ) -> tuple[Path, Path, dict[str, str]]:
        workdir = Path(self.enterContext(tempfile.TemporaryDirectory()))
        bin_dir = workdir / "bin"
        bin_dir.mkdir()
        gh_bin = bin_dir / "gh"
        gh_bin.write_text(FAKE_GH_SCRIPT, encoding="utf-8")
        gh_bin.chmod(gh_bin.stat().st_mode | stat.S_IXUSR)

        state_file = workdir / "gh_state.json"
        state_file.write_text(json.dumps(initial_state, indent=2), encoding="utf-8")

        assets_dir = workdir / "release-assets"
        assets_dir.mkdir()
        n = run_number - 102
        version_name = f"2.{n // 1000}.{n % 1000}"
        apk_name = f"Linkpoint-{version_name}.apk"
        apk_bytes = b"PK\x03\x04fake-signed-release-apk-bytes"
        (assets_dir / apk_name).write_bytes(apk_bytes)
        apk_sha = hashlib.sha256(apk_bytes).hexdigest()
        (assets_dir / f"{apk_name}.sha256").write_text(f"{apk_sha}  {apk_name}\n", encoding="utf-8")

        if include_wear_apk:
            wear_apk_name = f"Linkpoint-Wear-{version_name}.apk"
            wear_apk_bytes = b"PK\x03\x04fake-signed-wear-release-apk-bytes"
            (assets_dir / wear_apk_name).write_bytes(wear_apk_bytes)
            wear_apk_sha = hashlib.sha256(wear_apk_bytes).hexdigest()
            (assets_dir / f"{wear_apk_name}.sha256").write_text(
                f"{wear_apk_sha}  {wear_apk_name}\n",
                encoding="utf-8",
            )

        if include_native_symbols:
            sym_name = f"Linkpoint-{version_name}-native-symbols.zip"
            sym_bytes = b"PK\x03\x04fake-native-debug-symbols-zip"
            (assets_dir / sym_name).write_bytes(sym_bytes)
            sym_sha = hashlib.sha256(sym_bytes).hexdigest()
            (assets_dir / f"{sym_name}.sha256").write_text(f"{sym_sha}  {sym_name}\n", encoding="utf-8")

        (workdir / "release-body.md").write_text("Test release notes\n", encoding="utf-8")

        base_env = os.environ.copy()
        base_env.update({
            "PATH": f"{bin_dir}:{os.environ['PATH']}",
            "FAKE_GH_STATE": str(state_file),
            "GH_TOKEN": "fake-token",
            "GH_REPO": "Kaleaon/Linkpoint-Android",
            "REPO": "Kaleaon/Linkpoint-Android",
            "GITHUB_REPOSITORY": "Kaleaon/Linkpoint-Android",
            "RUN_NUMBER": str(run_number),
            "COMMIT_SHA": "0123456789abcdef0123456789abcdef01234567",
            "UPLOAD_RETRY_BASE_SECONDS": "0",
            "INSTRUMENTATION_OVERRIDE": "false",
        })
        return workdir, state_file, base_env

    def _run_step(
        self,
        step_key: str,
        workdir: Path,
        env: dict[str, str],
        *,
        job: str = "release",
    ) -> tuple[subprocess.CompletedProcess[str], dict[str, str]]:
        scripts = self._scripts if job == "release" else self._check_changes_scripts
        out_file = workdir / f"github_output_{job}_{step_key.replace(' ', '_')}.txt"
        out_file.write_text("", encoding="utf-8")
        step_env = env.copy()
        step_env["GITHUB_OUTPUT"] = str(out_file)
        proc = subprocess.run(
            ["bash", "-c", scripts[step_key]],
            cwd=workdir,
            env=step_env,
            capture_output=True,
            text=True,
            check=False,
        )
        return proc, _parse_github_output(out_file)

    def _run_metadata(self, workdir: Path, env: dict[str, str]) -> dict[str, str]:
        proc, outputs = self._run_step("metadata", workdir, env)
        self.assertEqual(proc.returncode, 0, msg=f"metadata failed:\n{proc.stdout}\n{proc.stderr}")
        return outputs

    def test_display_version_rolls_2_0_999_to_2_1_0(self) -> None:
        # Joe, Dec 19, 2026: n = run - 102; display 2.(n/1000).(n%1000),
        # so n=999 -> 2.0.999 and n=1000 -> 2.1.0, never 2.0.1000.
        # Tags stay v2.0.0.<run> and versionCode stays 1000 + run.
        for run_number, expected_name in ((1101, "2.0.999"), (1102, "2.1.0")):
            with self.subTest(run_number=run_number):
                workdir, _state_file, env = self._setup_workspace(
                    run_number=run_number,
                    initial_state={"releases": {}, "latest_tag": None, "commits": {}},
                )
                metadata = self._run_metadata(workdir, env)
                self.assertEqual(metadata["version_name"], expected_name)
                self.assertEqual(metadata["version_code"], str(1000 + run_number))
                self.assertEqual(metadata["apk_filename"], f"Linkpoint-{expected_name}.apk")

    def _env_with_metadata(self, base_env: dict[str, str], metadata: dict[str, str], run_number: int) -> dict[str, str]:
        env = base_env.copy()
        env.update({
            "RELEASE_TAG": f"v2.0.0.{run_number}",
            "RELEASE_TITLE": f"Linkpoint {metadata['version_name']}",
            "VERSION_CODE": metadata["version_code"],
            "APK_FILENAME": metadata["apk_filename"],
            "SHA256_FILENAME": metadata["sha256_filename"],
            "APK_SHA256": metadata["apk_sha256"],
            "WEAR_APK_FILENAME": metadata["wear_apk_filename"],
            "WEAR_SHA256_FILENAME": metadata["wear_sha256_filename"],
            "WEAR_APK_SHA256": metadata["wear_apk_sha256"],
            "HAS_NATIVE_SYMBOLS": metadata["has_native_symbols"],
            "NATIVE_SYMBOLS_FILENAME": metadata["native_symbols_filename"],
            "NATIVE_SYMBOLS_SHA256_FILENAME": metadata["native_symbols_sha256_filename"],
            "NATIVE_SYMBOLS_SHA256": metadata["native_symbols_sha256"],
        })
        return env

    def test_normal_publish_creates_draft_uploads_and_promotes_with_native_symbols(self) -> None:
        run_number = 200
        initial_state = {
            "latest_tag": "v2.0.0.199",
            "releases": {
                "v2.0.0.199": {"isDraft": False, "isLatest": True, "assets": []},
            },
        }
        workdir, state_file, base_env = self._setup_workspace(
            run_number=run_number,
            initial_state=initial_state,
            include_native_symbols=True,
        )
        metadata = self._run_metadata(workdir, base_env)
        env = self._env_with_metadata(base_env, metadata, run_number)

        guard_proc, guard_out = self._run_step("release-guard", workdir, env)
        self.assertEqual(guard_proc.returncode, 0, msg=guard_proc.stderr)
        self.assertEqual(guard_out["should_publish"], "true")
        self.assertEqual(guard_out["is_latest"], "true")
        self.assertEqual(guard_out["release_state"], "missing")

        env["IS_LATEST"] = guard_out["is_latest"]
        env["RELEASE_STATE"] = guard_out["release_state"]
        pub_proc, _ = self._run_step("Publish GitHub Release", workdir, env)
        self.assertEqual(pub_proc.returncode, 0, msg=f"{pub_proc.stdout}\n{pub_proc.stderr}")

        state = json.loads(state_file.read_text(encoding="utf-8"))
        rel = state["releases"]["v2.0.0.200"]
        self.assertFalse(rel["isDraft"])
        self.assertTrue(rel["isLatest"])
        self.assertEqual(state["latest_tag"], "v2.0.0.200")
        self.assertEqual(
            {a["name"] for a in rel["assets"]},
            {
                "Linkpoint-2.0.98.apk",
                "Linkpoint-2.0.98.apk.sha256",
                "Linkpoint-Wear-2.0.98.apk",
                "Linkpoint-Wear-2.0.98.apk.sha256",
                "Linkpoint-2.0.98-native-symbols.zip",
                "Linkpoint-2.0.98-native-symbols.zip.sha256",
            },
        )
        # Phone APK must be uploaded before the Wear OS APK so older phone updaters match phone first.
        upload_cmds = [cmd for cmd in state["log"] if cmd[:2] == ["release", "upload"]]
        self.assertEqual(len(upload_cmds), 1)
        uploaded_names = [Path(arg).name for arg in upload_cmds[0][3:] if not arg.startswith("-")]
        self.assertLess(
            uploaded_names.index("Linkpoint-2.0.98.apk"),
            uploaded_names.index("Linkpoint-Wear-2.0.98.apk"),
        )

        # Rerun after complete published release skips cleanly with exit 0.
        rerun_proc, rerun_out = self._run_step("release-guard", workdir, env)
        self.assertEqual(rerun_proc.returncode, 0, msg=rerun_proc.stderr)
        self.assertEqual(rerun_out["should_publish"], "false")
        self.assertEqual(rerun_out["release_state"], "published")

    def test_upload_failure_leaves_draft_without_changing_latest_and_recovers_on_rerun(self) -> None:
        run_number = 205
        initial_state = {
            "latest_tag": "v2.0.0.204",
            "fail_next_uploads": 3,
            "releases": {
                "v2.0.0.204": {"isDraft": False, "isLatest": True, "assets": []},
            },
        }
        workdir, state_file, base_env = self._setup_workspace(
            run_number=run_number,
            initial_state=initial_state,
            include_native_symbols=False,
        )
        metadata = self._run_metadata(workdir, base_env)
        env = self._env_with_metadata(base_env, metadata, run_number)

        guard_proc, guard_out = self._run_step("release-guard", workdir, env)
        self.assertEqual(guard_proc.returncode, 0, msg=guard_proc.stderr)
        self.assertEqual(guard_out["release_state"], "missing")

        env["IS_LATEST"] = guard_out["is_latest"]
        env["RELEASE_STATE"] = guard_out["release_state"]
        pub_proc, _ = self._run_step("Publish GitHub Release", workdir, env)
        self.assertNotEqual(pub_proc.returncode, 0)
        self.assertIn("Failed to upload release assets", pub_proc.stderr)

        # After failure: release is still a draft and /releases/latest is untouched.
        state = json.loads(state_file.read_text(encoding="utf-8"))
        self.assertTrue(state["releases"]["v2.0.0.205"]["isDraft"])
        self.assertEqual(state["latest_tag"], "v2.0.0.204")

        # Rerun: release-guard detects draft and resumes; Publish edits draft, uploads, promotes.
        rerun_guard_proc, rerun_guard_out = self._run_step("release-guard", workdir, env)
        self.assertEqual(rerun_guard_proc.returncode, 0, msg=rerun_guard_proc.stderr)
        self.assertEqual(rerun_guard_out["should_publish"], "true")
        self.assertEqual(rerun_guard_out["is_latest"], "true")
        self.assertEqual(rerun_guard_out["release_state"], "draft")

        env["IS_LATEST"] = rerun_guard_out["is_latest"]
        env["RELEASE_STATE"] = rerun_guard_out["release_state"]
        rerun_pub_proc, _ = self._run_step("Publish GitHub Release", workdir, env)
        self.assertEqual(rerun_pub_proc.returncode, 0, msg=f"{rerun_pub_proc.stdout}\n{rerun_pub_proc.stderr}")

        final_state = json.loads(state_file.read_text(encoding="utf-8"))
        self.assertFalse(final_state["releases"]["v2.0.0.205"]["isDraft"])
        self.assertTrue(final_state["releases"]["v2.0.0.205"]["isLatest"])
        self.assertEqual(final_state["latest_tag"], "v2.0.0.205")
        self.assertEqual(
            {a["name"] for a in final_state["releases"]["v2.0.0.205"]["assets"]},
            {
                "Linkpoint-2.0.103.apk",
                "Linkpoint-2.0.103.apk.sha256",
                "Linkpoint-Wear-2.0.103.apk",
                "Linkpoint-Wear-2.0.103.apk.sha256",
            },
        )

    def test_partial_published_release_is_repaired_instead_of_skipped(self) -> None:
        run_number = 210
        initial_state = {
            "latest_tag": "v2.0.0.209",
            "releases": {
                "v2.0.0.209": {"isDraft": False, "isLatest": True, "assets": []},
                # Published release missing its .sha256 asset (and wrong APK size).
                "v2.0.0.210": {
                    "isDraft": False,
                    "isLatest": False,
                    "assets": [{"name": "Linkpoint-2.0.108.apk", "size": 1}],
                },
            },
        }
        workdir, state_file, base_env = self._setup_workspace(
            run_number=run_number,
            initial_state=initial_state,
            include_native_symbols=False,
        )
        metadata = self._run_metadata(workdir, base_env)
        env = self._env_with_metadata(base_env, metadata, run_number)

        guard_proc, guard_out = self._run_step("release-guard", workdir, env)
        self.assertEqual(guard_proc.returncode, 0, msg=guard_proc.stderr)
        self.assertEqual(guard_out["should_publish"], "true")
        self.assertEqual(guard_out["is_latest"], "true")
        self.assertEqual(guard_out["release_state"], "partial_published")

        env["IS_LATEST"] = guard_out["is_latest"]
        env["RELEASE_STATE"] = guard_out["release_state"]
        pub_proc, _ = self._run_step("Publish GitHub Release", workdir, env)
        self.assertEqual(pub_proc.returncode, 0, msg=f"{pub_proc.stdout}\n{pub_proc.stderr}")

        state = json.loads(state_file.read_text(encoding="utf-8"))
        self.assertFalse(state["releases"]["v2.0.0.210"]["isDraft"])
        self.assertTrue(state["releases"]["v2.0.0.210"]["isLatest"])
        self.assertEqual(state["latest_tag"], "v2.0.0.210")
        self.assertEqual(
            {a["name"] for a in state["releases"]["v2.0.0.210"]["assets"]},
            {
                "Linkpoint-2.0.108.apk",
                "Linkpoint-2.0.108.apk.sha256",
                "Linkpoint-Wear-2.0.108.apk",
                "Linkpoint-Wear-2.0.108.apk.sha256",
            },
        )

    def test_is_latest_ignores_higher_drafts_and_respects_higher_published(self) -> None:
        run_number = 215
        # Higher draft v2.0.0.220 should be ignored when computing is_latest.
        initial_state = {
            "latest_tag": "v2.0.0.214",
            "releases": {
                "v2.0.0.214": {"isDraft": False, "isLatest": True, "assets": []},
                "v2.0.0.220": {"isDraft": True, "isLatest": False, "assets": []},
            },
        }
        workdir, _, base_env = self._setup_workspace(
            run_number=run_number,
            initial_state=initial_state,
        )
        metadata = self._run_metadata(workdir, base_env)
        env = self._env_with_metadata(base_env, metadata, run_number)

        guard_proc, guard_out = self._run_step("release-guard", workdir, env)
        self.assertEqual(guard_proc.returncode, 0, msg=guard_proc.stderr)
        self.assertEqual(guard_out["is_latest"], "true")

        # Higher published v2.0.0.220 should force is_latest=false.
        initial_state2 = {
            "latest_tag": "v2.0.0.220",
            "releases": {
                "v2.0.0.220": {"isDraft": False, "isLatest": True, "assets": []},
            },
        }
        workdir2, _, base_env2 = self._setup_workspace(
            run_number=run_number,
            initial_state=initial_state2,
        )
        metadata2 = self._run_metadata(workdir2, base_env2)
        env2 = self._env_with_metadata(base_env2, metadata2, run_number)

        guard_proc2, guard_out2 = self._run_step("release-guard", workdir2, env2)
        self.assertEqual(guard_proc2.returncode, 0, msg=guard_proc2.stderr)
        self.assertEqual(guard_out2["is_latest"], "false")

    def test_release_guard_paginates_past_first_100_releases(self) -> None:
        # Place 100 drafts on page 1 and the highest published release on page 2.
        releases: dict[str, dict] = {
            f"v2.0.0.{i}": {"isDraft": True, "isLatest": False, "assets": []}
            for i in range(500, 600)
        }
        releases["v2.0.0.120"] = {"isDraft": False, "isLatest": False, "assets": []}
        releases["v2.0.0.350"] = {"isDraft": False, "isLatest": True, "assets": []}

        # Current run 300 is older than page-2 published release v2.0.0.350 -> is_latest=false.
        workdir, _, base_env = self._setup_workspace(
            run_number=300,
            initial_state={"latest_tag": "v2.0.0.350", "releases": releases},
        )
        metadata = self._run_metadata(workdir, base_env)
        env = self._env_with_metadata(base_env, metadata, 300)
        guard_proc, guard_out = self._run_step("release-guard", workdir, env)
        self.assertEqual(guard_proc.returncode, 0, msg=guard_proc.stderr)
        self.assertEqual(guard_out["should_publish"], "true")
        self.assertEqual(guard_out["is_latest"], "false")
        self.assertIn("latest published tag: v2.0.0.350, latest run: 350", guard_proc.stdout)

        # Current run 360 is newer than page-2 published release v2.0.0.350 -> is_latest=true.
        workdir2, _, base_env2 = self._setup_workspace(
            run_number=360,
            initial_state={"latest_tag": "v2.0.0.350", "releases": releases},
        )
        metadata2 = self._run_metadata(workdir2, base_env2)
        env2 = self._env_with_metadata(base_env2, metadata2, 360)
        guard_proc2, guard_out2 = self._run_step("release-guard", workdir2, env2)
        self.assertEqual(guard_proc2.returncode, 0, msg=guard_proc2.stderr)
        self.assertEqual(guard_out2["should_publish"], "true")
        self.assertEqual(guard_out2["is_latest"], "true")
        self.assertIn("latest published tag: v2.0.0.350, latest run: 350", guard_proc2.stdout)

    def test_check_changes_paginates_past_first_100_releases(self) -> None:
        # Page 1 has 100 older releases; page 2 has the newest published release v2.0.0.250.
        releases: dict[str, dict] = {
            f"v2.0.0.{i}": {"isDraft": False, "isLatest": False, "assets": []}
            for i in range(1, 101)
        }
        releases["v2.0.0.250"] = {"isDraft": False, "isLatest": True, "assets": []}
        head_sha = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        prev_sha = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"

        # Same commit as page-2 v2.0.0.250 -> should_publish=false.
        workdir, _, base_env = self._setup_workspace(
            run_number=251,
            initial_state={
                "releases": releases,
                "commits": {"v2.0.0.250": head_sha},
            },
        )
        env = base_env.copy()
        env.update({"EVENT_NAME": "schedule", "HEAD_SHA": head_sha})
        proc, out = self._run_step("check", workdir, env, job="check-changes")
        self.assertEqual(proc.returncode, 0, msg=f"{proc.stdout}\n{proc.stderr}")
        self.assertEqual(out["should_publish"], "false")
        self.assertIn("Latest release tag: v2.0.0.250", proc.stdout)

        # Non-docs change since page-2 v2.0.0.250 -> should_publish=true.
        workdir2, _, base_env2 = self._setup_workspace(
            run_number=251,
            initial_state={
                "releases": releases,
                "commits": {"v2.0.0.250": prev_sha},
                "compare": {
                    f"{prev_sha}...{head_sha}": {
                        "status": "ahead",
                        "files": [{"filename": "app/src/main/kotlin/App.kt"}],
                    }
                },
            },
        )
        env2 = base_env2.copy()
        env2.update({"EVENT_NAME": "schedule", "HEAD_SHA": head_sha})
        proc2, out2 = self._run_step("check", workdir2, env2, job="check-changes")
        self.assertEqual(proc2.returncode, 0, msg=f"{proc2.stdout}\n{proc2.stderr}")
        self.assertEqual(out2["should_publish"], "true")
        self.assertIn("Latest release tag: v2.0.0.250", proc2.stdout)

    def test_zero_releases_handles_empty_slurped_pages(self) -> None:
        workdir, _, base_env = self._setup_workspace(
            run_number=105,
            initial_state={"releases": {}},
        )
        check_env = base_env.copy()
        check_env.update({
            "EVENT_NAME": "schedule",
            "HEAD_SHA": "cccccccccccccccccccccccccccccccccccccccc",
        })
        check_proc, check_out = self._run_step("check", workdir, check_env, job="check-changes")
        self.assertEqual(check_proc.returncode, 0, msg=f"{check_proc.stdout}\n{check_proc.stderr}")
        self.assertEqual(check_out["should_publish"], "true")

        metadata = self._run_metadata(workdir, base_env)
        guard_env = self._env_with_metadata(base_env, metadata, 105)
        guard_proc, guard_out = self._run_step("release-guard", workdir, guard_env)
        self.assertEqual(guard_proc.returncode, 0, msg=f"{guard_proc.stdout}\n{guard_proc.stderr}")
        self.assertEqual(guard_out["should_publish"], "true")
        self.assertEqual(guard_out["is_latest"], "true")

    def test_all_publish_workflow_releases_api_calls_use_paginate_and_slurp(self) -> None:
        all_jobs = _load_all_publish_run_steps()
        releases_api_calls: list[tuple[str, str, list[str]]] = []

        for job_name, steps in all_jobs.items():
            for step_name, run_script in steps.items():
                normalized = re.sub(r"\\\n\s*", " ", run_script)
                for line in normalized.splitlines():
                    if "gh api" not in line or "/releases" not in line:
                        continue
                    lexer = shlex.shlex(line, posix=True, punctuation_chars=True)
                    lexer.whitespace_split = True
                    tokens = list(lexer)
                    segments: list[list[str]] = [[]]
                    for tok in tokens:
                        if tok in {"|", "||", "&", "&&", ";"}:
                            segments.append([])
                        else:
                            segments[-1].append(tok)
                    for seg_tokens in segments:
                        for idx in range(len(seg_tokens) - 1):
                            if seg_tokens[idx] == "gh" and seg_tokens[idx + 1] == "api":
                                cmd_tokens = seg_tokens[idx:]
                                if any(re.search(r"/releases(?:$|\?)", t) for t in cmd_tokens):
                                    releases_api_calls.append((job_name, step_name, cmd_tokens))
                                break

        self.assertGreaterEqual(
            len(releases_api_calls),
            2,
            msg=f"Expected at least 2 gh api /releases calls in publish.yml, found: {releases_api_calls}",
        )
        for job_name, step_name, cmd_tokens in releases_api_calls:
            self.assertIn(
                "--paginate",
                cmd_tokens,
                msg=f"{job_name}/{step_name}: gh api /releases call missing --paginate: {cmd_tokens}",
            )
            self.assertIn(
                "--slurp",
                cmd_tokens,
                msg=f"{job_name}/{step_name}: gh api /releases call missing --slurp: {cmd_tokens}",
            )

    def test_build_job_excludes_lint_vital_release_and_depends_on_verify(self) -> None:
        ruby_script = (
            'require "yaml"; require "json"; '
            'wf = YAML.safe_load(File.read(ARGV[0], encoding: "UTF-8"), permitted_classes: [Symbol], aliases: true); '
            'puts JSON.generate(wf.fetch("jobs"))'
        )
        proc = subprocess.run(
            ["ruby", "-e", ruby_script, str(PUBLISH_YML)],
            capture_output=True,
            text=True,
            check=True,
        )
        jobs = json.loads(proc.stdout)

        build_job = jobs["build"]
        needs = build_job.get("needs", [])
        if isinstance(needs, str):
            needs = [needs]
        self.assertIn("verify", needs, "publish.yml build job must remain gated by verify")

        gradle_runs = [
            str(step.get("run") or "")
            for step in build_job.get("steps", [])
            if isinstance(step, dict) and "./gradlew" in str(step.get("run") or "")
        ]
        self.assertTrue(gradle_runs, "Expected a ./gradlew step in publish.yml build job")
        build_cmd = " ".join(gradle_runs)
        self.assertIn(":app:checkReleaseAarMetadata", build_cmd)
        self.assertIn(":app:assembleRelease", build_cmd)
        self.assertIn(":app:mergeReleaseNativeDebugMetadata", build_cmd)
        self.assertRegex(build_cmd, r"(?:^|\s)-x\s+lintVitalRelease(?:\s|$)")
        self.assertNotIn("-x :app:lintVitalRelease", build_cmd)

    def test_build_job_persists_build_cache_on_failure_without_config_cache(self) -> None:
        ruby_script = (
            'require "yaml"; require "json"; '
            'wf = YAML.safe_load(File.read(ARGV[0], encoding: "UTF-8"), permitted_classes: [Symbol], aliases: true); '
            'puts JSON.generate(wf.fetch("jobs").fetch("build").fetch("steps"))'
        )
        proc = subprocess.run(
            ["ruby", "-e", ruby_script, str(PUBLISH_YML)],
            capture_output=True,
            text=True,
            check=True,
        )
        steps = json.loads(proc.stdout)

        expected_sha = "55cc8345863c7cc4c66a329aec7e433d2d1c52a9"
        expected_key = "gradle-build-cache-v2-${{ runner.os }}-release-${{ github.sha }}-${{ github.run_attempt }}"

        restore_steps = [
            s for s in steps
            if isinstance(s, dict)
            and s.get("uses") == f"actions/cache/restore@{expected_sha}"
            and s.get("with", {}).get("path") == "~/.gradle/caches/build-cache-1"
        ]
        save_steps = [
            s for s in steps
            if isinstance(s, dict)
            and s.get("uses") == f"actions/cache/save@{expected_sha}"
            and s.get("with", {}).get("path") == "~/.gradle/caches/build-cache-1"
        ]
        self.assertEqual(len(restore_steps), 1, "Expected exactly one build-cache-1 restore step")
        self.assertEqual(len(save_steps), 1, "Expected exactly one build-cache-1 save step")

        # Must not use combined actions/cache@ for build-cache-1 or cache .gradle/configuration-cache.
        for step in steps:
            if not isinstance(step, dict):
                continue
            uses = str(step.get("uses") or "")
            path = str((step.get("with") or {}).get("path") or "")
            self.assertFalse(
                uses.startswith("actions/cache@"),
                f"publish.yml build job should use split cache restore/save, got {uses}",
            )
            self.assertNotIn(
                "configuration-cache",
                path,
                "publish.yml build job runs with production signing secrets and must not cache .gradle/configuration-cache",
            )

        restore = restore_steps[0]
        save = save_steps[0]
        self.assertEqual(restore.get("id"), "restore-build-cache")
        self.assertEqual(restore["with"]["key"], expected_key)
        self.assertEqual(save["with"]["key"], expected_key)

        restore_keys = [line.strip() for line in restore["with"]["restore-keys"].splitlines() if line.strip()]
        self.assertEqual(
            restore_keys,
            [
                "gradle-build-cache-v2-${{ runner.os }}-release-",
                "gradle-build-cache-v2-${{ runner.os }}-app-lint-release-",
                "gradle-build-cache-v2-${{ runner.os }}-app-build-",
                "gradle-build-cache-v2-${{ runner.os }}-app-test-",
                "gradle-build-cache-v2-${{ runner.os }}-core-",
            ],
        )

        save_if = str(save.get("if") or "")
        self.assertIn("always()", save_if)
        self.assertIn("!cancelled()", save_if)
        self.assertIn("github.event_name != 'pull_request'", save_if)
        self.assertIn("steps.restore-build-cache.outputs.cache-hit != 'true'", save_if)

        ccache_restores = [
            s for s in steps
            if isinstance(s, dict)
            and s.get("uses") == f"actions/cache/restore@{expected_sha}"
            and s.get("with", {}).get("path") == "~/.cache/ccache"
        ]
        ccache_saves = [
            s for s in steps
            if isinstance(s, dict)
            and s.get("uses") == f"actions/cache/save@{expected_sha}"
            and s.get("with", {}).get("path") == "~/.cache/ccache"
        ]
        self.assertEqual(len(ccache_restores), 1, "Expected exactly one ccache restore step")
        self.assertEqual(len(ccache_saves), 1, "Expected exactly one ccache save step")
        expected_ccache_key = (
            "ccache-v1-${{ runner.os }}-publish-release-ndk-28.2.13676358-"
            "${{ hashFiles('app/src/main/cpp/**') }}"
        )
        self.assertEqual(ccache_restores[0].get("id"), "restore-ccache")
        self.assertEqual(ccache_restores[0]["with"]["key"], expected_ccache_key)
        self.assertEqual(ccache_saves[0]["with"]["key"], expected_ccache_key)
        self.assertIn(
            "ccache-v1-${{ runner.os }}-publish-release-ndk-28.2.13676358-",
            str(ccache_restores[0]["with"].get("restore-keys") or ""),
        )
        ccache_save_if = str(ccache_saves[0].get("if") or "")
        self.assertIn("success()", ccache_save_if)
        self.assertNotIn("always()", ccache_save_if)
        self.assertIn("github.event_name != 'pull_request'", ccache_save_if)
        self.assertIn("steps.restore-ccache.outcome == 'success'", ccache_save_if)
        self.assertIn("steps.restore-ccache.outputs.cache-hit != 'true'", ccache_save_if)

        setup_runs = [str(s.get("run") or "") for s in steps if isinstance(s, dict) and "./tools/ci/install_ccache.sh" in str(s.get("run") or "")]
        self.assertEqual(len(setup_runs), 1)
        self.assertIn("CCACHE_DIR=", setup_runs[0])
        self.assertIn("CCACHE_MAXSIZE=", setup_runs[0])
        self.assertIn("CCACHE_COMPRESS=1", setup_runs[0])

        gradle_runs = [str(s.get("run") or "") for s in steps if isinstance(s, dict) and "./gradlew" in str(s.get("run") or "")]
        self.assertEqual(len(gradle_runs), 1)
        self.assertIn("-Plinkpoint.ccachePath=$(command -v ccache)", gradle_runs[0])
        self.assertIn("--dependency-verification=strict", gradle_runs[0])

        stats_steps = [s for s in steps if isinstance(s, dict) and "ccache -s" in str(s.get("run") or "")]
        self.assertEqual(len(stats_steps), 1)
        stats_if = str(stats_steps[0].get("if") or "")
        self.assertIn("always()", stats_if)
        self.assertIn("!cancelled()", stats_if)
        self.assertIn("steps.restore-ccache.outcome != 'skipped'", stats_if)

    def test_wear_metadata_verification_attest_subjects_and_release_notes(self) -> None:
        run_number = 225
        workdir, _state_file, base_env = self._setup_workspace(
            run_number=run_number,
            initial_state={"releases": {}},
            include_native_symbols=True,
            include_wear_apk=True,
        )
        metadata = self._run_metadata(workdir, base_env)
        self.assertEqual(metadata["wear_apk_filename"], "Linkpoint-Wear-2.0.123.apk")
        self.assertEqual(metadata["wear_sha256_filename"], "Linkpoint-Wear-2.0.123.apk.sha256")
        self.assertEqual(len(metadata["wear_apk_sha256"]), 64)
        self.assertEqual(
            metadata["attest_subjects"].splitlines(),
            [
                "release-assets/Linkpoint-2.0.123.apk",
                "release-assets/Linkpoint-Wear-2.0.123.apk",
                "release-assets/Linkpoint-2.0.123-native-symbols.zip",
            ],
        )

        env = self._env_with_metadata(base_env, metadata, run_number)
        notes_proc, _ = self._run_step("Prepare GitHub Release notes", workdir, env)
        self.assertEqual(notes_proc.returncode, 0, msg=f"{notes_proc.stdout}\n{notes_proc.stderr}")
        release_body = (workdir / "release-body.md").read_text(encoding="utf-8")
        self.assertIn(metadata["wear_apk_sha256"], release_body)
        self.assertIn("sha256sum -c Linkpoint-Wear-2.0.123.apk.sha256", release_body)
        self.assertIn(
            "gh attestation verify Linkpoint-Wear-2.0.123.apk --repo Kaleaon/Linkpoint-Android",
            release_body,
        )

    def test_metadata_fails_when_wear_apk_is_missing_or_checksum_mismatches(self) -> None:
        workdir_missing, _, base_env_missing = self._setup_workspace(
            run_number=226,
            initial_state={"releases": {}},
            include_wear_apk=False,
        )
        proc_missing, _ = self._run_step("metadata", workdir_missing, base_env_missing)
        self.assertNotEqual(proc_missing.returncode, 0)

        workdir_bad, _, base_env_bad = self._setup_workspace(
            run_number=227,
            initial_state={"releases": {}},
            include_wear_apk=True,
        )
        bad_sha_path = workdir_bad / "release-assets" / "Linkpoint-Wear-2.0.125.apk.sha256"
        bad_sha_path.write_text(f"{'0' * 64}  Linkpoint-Wear-2.0.125.apk\n", encoding="utf-8")
        proc_bad, _ = self._run_step("metadata", workdir_bad, base_env_bad)
        self.assertNotEqual(proc_bad.returncode, 0)

    def test_partial_published_release_missing_only_wear_assets_is_repaired(self) -> None:
        run_number = 230
        phone_apk_bytes = b"PK\x03\x04fake-signed-release-apk-bytes"
        phone_sha_bytes = f"{hashlib.sha256(phone_apk_bytes).hexdigest()}  Linkpoint-2.0.128.apk\n".encode("utf-8")
        initial_state = {
            "latest_tag": "v2.0.0.229",
            "releases": {
                "v2.0.0.229": {"isDraft": False, "isLatest": True, "assets": []},
                "v2.0.0.230": {
                    "isDraft": False,
                    "isLatest": False,
                    "assets": [
                        {"name": "Linkpoint-2.0.128.apk", "size": len(phone_apk_bytes)},
                        {"name": "Linkpoint-2.0.128.apk.sha256", "size": len(phone_sha_bytes)},
                    ],
                },
            },
        }
        workdir, state_file, base_env = self._setup_workspace(
            run_number=run_number,
            initial_state=initial_state,
            include_native_symbols=False,
            include_wear_apk=True,
        )
        metadata = self._run_metadata(workdir, base_env)
        env = self._env_with_metadata(base_env, metadata, run_number)

        guard_proc, guard_out = self._run_step("release-guard", workdir, env)
        self.assertEqual(guard_proc.returncode, 0, msg=guard_proc.stderr)
        self.assertEqual(guard_out["should_publish"], "true")
        self.assertEqual(guard_out["release_state"], "partial_published")

        env["IS_LATEST"] = guard_out["is_latest"]
        env["RELEASE_STATE"] = guard_out["release_state"]
        pub_proc, _ = self._run_step("Publish GitHub Release", workdir, env)
        self.assertEqual(pub_proc.returncode, 0, msg=f"{pub_proc.stdout}\n{pub_proc.stderr}")

        state = json.loads(state_file.read_text(encoding="utf-8"))
        self.assertEqual(
            {a["name"] for a in state["releases"]["v2.0.0.230"]["assets"]},
            {
                "Linkpoint-2.0.128.apk",
                "Linkpoint-2.0.128.apk.sha256",
                "Linkpoint-Wear-2.0.128.apk",
                "Linkpoint-Wear-2.0.128.apk.sha256",
            },
        )

    def test_build_wear_job_invariants(self) -> None:
        ruby_script = (
            'require "yaml"; require "json"; '
            'wf = YAML.safe_load(File.read(ARGV[0], encoding: "UTF-8"), permitted_classes: [Symbol], aliases: true); '
            'puts JSON.generate(wf.fetch("jobs"))'
        )
        proc = subprocess.run(
            ["ruby", "-e", ruby_script, str(PUBLISH_YML)],
            capture_output=True,
            text=True,
            check=True,
        )
        jobs = json.loads(proc.stdout)

        wear_job = jobs["build-wear"]
        self.assertEqual(wear_job.get("needs"), ["verify"])
        self.assertEqual(wear_job.get("if"), "github.ref == 'refs/heads/main'")
        self.assertEqual(wear_job.get("environment"), "production-release")
        self.assertEqual(wear_job.get("permissions"), {"contents": "read"})
        self.assertIsNone(wear_job.get("outputs"))

        steps = wear_job.get("steps", [])
        uses_list = [str(s.get("uses") or "") for s in steps if isinstance(s, dict)]
        self.assertIn("./.github/actions/setup-android-sdk", uses_list)
        self.assertNotIn("./.github/actions/setup-filament-matc", uses_list)

        gradle_runs = [
            str(s.get("run") or "")
            for s in steps
            if isinstance(s, dict) and "./gradlew" in str(s.get("run") or "")
        ]
        self.assertEqual(len(gradle_runs), 1)
        wear_cmd = gradle_runs[0]
        self.assertIn(":wear:checkReleaseAarMetadata", wear_cmd)
        self.assertIn(":wear:lintRelease", wear_cmd)
        self.assertIn(":wear:assembleRelease", wear_cmd)
        self.assertIn("-PrequireReleaseSigning=true", wear_cmd)
        self.assertIn("--dependency-verification=strict", wear_cmd)

        verify_runs = [
            str(s.get("run") or "")
            for s in steps
            if isinstance(s, dict) and "apksigner" in str(s.get("run") or "")
        ]
        self.assertEqual(len(verify_runs), 1)
        self.assertIn("--min-sdk-version 30", verify_runs[0])
        self.assertIn("CN=Android Debug", verify_runs[0])
        self.assertIn("bd1f908d53b8cd33bbc57cba968791a2dfe219cf8299cb17b4a530fece521487", verify_runs[0])

        for step in steps:
            if not isinstance(step, dict):
                continue
            path = str((step.get("with") or {}).get("path") or "")
            self.assertNotIn(
                "configuration-cache",
                path,
                "publish.yml build-wear job runs with production signing secrets and must not cache .gradle/configuration-cache",
            )

    def test_build_and_release_jobs_target_production_release_environment(self) -> None:
        ruby_script = (
            'require "yaml"; require "json"; '
            'wf = YAML.safe_load(File.read(ARGV[0], encoding: "UTF-8"), permitted_classes: [Symbol], aliases: true); '
            'puts JSON.generate(wf.fetch("jobs"))'
        )
        proc = subprocess.run(
            ["ruby", "-e", ruby_script, str(PUBLISH_YML)],
            capture_output=True,
            text=True,
            check=True,
        )
        jobs = json.loads(proc.stdout)

        for job_name in ("build", "build-wear", "release"):
            with self.subTest(job=job_name):
                job = jobs[job_name]
                raw_env = job.get("environment")
                env_name = raw_env.get("name") if isinstance(raw_env, dict) else raw_env
                self.assertEqual(
                    env_name,
                    "production-release",
                    f"publish.yml jobs.{job_name} must target environment: production-release",
                )
                self.assertEqual(
                    job.get("if"),
                    "github.ref == 'refs/heads/main'",
                    f"publish.yml jobs.{job_name} must remain guarded by if: github.ref == 'refs/heads/main'",
                )

        release_job = jobs["release"]
        self.assertEqual(
            release_job.get("concurrency"),
            {"group": "publish-release-main", "cancel-in-progress": False},
        )
        self.assertEqual(
            release_job.get("permissions"),
            {"contents": "write", "attestations": "write", "id-token": "write"},
        )

    def test_prepare_release_notes_gates_override_notice_on_failure_outcome(self) -> None:
        cases = [
            ("override_true_outcome_failure", "true", "failure", True),
            ("override_true_outcome_success", "true", "success", False),
            ("override_true_outcome_empty", "true", "", False),
            ("override_true_outcome_skipped", "true", "skipped", False),
            ("override_false_outcome_failure", "false", "failure", False),
            ("override_false_outcome_success", "false", "success", False),
        ]
        for label, override_val, outcome_val, expect_notice in cases:
            with self.subTest(case=label):
                workdir, _state_file, base_env = self._setup_workspace(
                    run_number=250,
                    initial_state={"releases": {}, "latest_tag": None, "commits": {}},
                    include_native_symbols=False,
                )
                metadata = self._run_metadata(workdir, base_env)
                env = self._env_with_metadata(base_env, metadata, 250)
                env.update({
                    "REPO": base_env["GITHUB_REPOSITORY"],
                    "VERSION_CODE": metadata["version_code"],
                    "APK_SHA256": metadata["apk_sha256"],
                    "NATIVE_SYMBOLS_SHA256": metadata["native_symbols_sha256"],
                    "INSTRUMENTATION_OVERRIDE": override_val,
                    "INSTRUMENTATION_OUTCOME": outcome_val,
                })

                proc, _ = self._run_step("Prepare GitHub Release notes", workdir, env)
                self.assertEqual(proc.returncode, 0, msg=f"{proc.stdout}\n{proc.stderr}")

                body = (workdir / "release-body.md").read_text(encoding="utf-8")
                self.assertIn(f"Automatic build of `main` at {base_env['COMMIT_SHA']}.", body)
                if expect_notice:
                    self.assertIn("**Instrumentation override:**", body)
                else:
                    self.assertNotIn("**Instrumentation override:**", body)


if __name__ == "__main__":
    unittest.main()
