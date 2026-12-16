#!/usr/bin/env python3
"""Behavioral simulation tests for .github/workflows/publish.yml release job scripts."""

from __future__ import annotations

import hashlib
import json
import os
from pathlib import Path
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
import sys

state_path = Path(os.environ["FAKE_GH_STATE"])
state = json.loads(state_path.read_text(encoding="utf-8"))
args = sys.argv[1:]
state.setdefault("log", []).append(args)


def save() -> None:
    state_path.write_text(json.dumps(state, indent=2), encoding="utf-8")


if len(args) >= 2 and args[0] == "api":
    endpoint = args[1]
    if endpoint.startswith("repos/") and "/releases" in endpoint:
        releases_list = []
        for tag, rel in state.get("releases", {}).items():
            releases_list.append({
                "tag_name": tag,
                "draft": bool(rel.get("isDraft", False)),
            })
        save()
        print(json.dumps(releases_list))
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


def _load_publish_release_steps() -> dict[str, str]:
    ruby_script = (
        'require "yaml"; require "json"; '
        'wf = YAML.safe_load(File.read(ARGV[0], encoding: "UTF-8"), permitted_classes: [Symbol], aliases: true); '
        'steps = wf.fetch("jobs").fetch("release").fetch("steps"); '
        'out = {}; '
        'steps.each { |s| out[s["id"] || s["name"]] = s["run"] if s.is_a?(Hash) && s["run"] }; '
        'puts JSON.generate(out)'
    )
    proc = subprocess.run(
        ["ruby", "-e", ruby_script, str(PUBLISH_YML)],
        capture_output=True,
        text=True,
        check=True,
    )
    return json.loads(proc.stdout)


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

    def _setup_workspace(
        self,
        *,
        run_number: int,
        initial_state: dict,
        include_native_symbols: bool = False,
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
        version_name = f"2.0.{run_number - 102}"
        apk_name = f"Linkpoint-{version_name}.apk"
        apk_bytes = b"PK\x03\x04fake-signed-release-apk-bytes"
        (assets_dir / apk_name).write_bytes(apk_bytes)
        apk_sha = hashlib.sha256(apk_bytes).hexdigest()
        (assets_dir / f"{apk_name}.sha256").write_text(f"{apk_sha}  {apk_name}\n", encoding="utf-8")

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
            "GITHUB_REPOSITORY": "Kaleaon/Linkpoint-Android",
            "RUN_NUMBER": str(run_number),
            "COMMIT_SHA": "0123456789abcdef0123456789abcdef01234567",
            "UPLOAD_RETRY_BASE_SECONDS": "0",
        })
        return workdir, state_file, base_env

    def _run_step(
        self,
        step_key: str,
        workdir: Path,
        env: dict[str, str],
    ) -> tuple[subprocess.CompletedProcess[str], dict[str, str]]:
        out_file = workdir / f"github_output_{step_key.replace(' ', '_')}.txt"
        out_file.write_text("", encoding="utf-8")
        step_env = env.copy()
        step_env["GITHUB_OUTPUT"] = str(out_file)
        proc = subprocess.run(
            ["bash", "-c", self._scripts[step_key]],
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

    def _env_with_metadata(self, base_env: dict[str, str], metadata: dict[str, str], run_number: int) -> dict[str, str]:
        env = base_env.copy()
        env.update({
            "RELEASE_TAG": f"v2.0.0.{run_number}",
            "RELEASE_TITLE": f"Linkpoint {metadata['version_name']}",
            "APK_FILENAME": metadata["apk_filename"],
            "SHA256_FILENAME": metadata["sha256_filename"],
            "HAS_NATIVE_SYMBOLS": metadata["has_native_symbols"],
            "NATIVE_SYMBOLS_FILENAME": metadata["native_symbols_filename"],
            "NATIVE_SYMBOLS_SHA256_FILENAME": metadata["native_symbols_sha256_filename"],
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
                "Linkpoint-2.0.98-native-symbols.zip",
                "Linkpoint-2.0.98-native-symbols.zip.sha256",
            },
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
            {"Linkpoint-2.0.103.apk", "Linkpoint-2.0.103.apk.sha256"},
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
            {"Linkpoint-2.0.108.apk", "Linkpoint-2.0.108.apk.sha256"},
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


if __name__ == "__main__":
    unittest.main()
