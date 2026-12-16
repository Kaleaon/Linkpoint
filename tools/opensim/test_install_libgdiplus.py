#!/usr/bin/env python3
"""Unit tests for tools/opensim/install_libgdiplus.sh."""

from __future__ import annotations

import os
from pathlib import Path
import stat
import subprocess
import tempfile
import unittest

SCRIPT_PATH = Path(__file__).resolve().parent / "install_libgdiplus.sh"


def _write_executable(path: Path, content: str) -> None:
    path.write_text(content, encoding="utf-8")
    path.chmod(path.stat().st_mode | stat.S_IXUSR | stat.S_IXGRP | stat.S_IXOTH)


class InstallLibgdiplusTests(unittest.TestCase):
    def _make_harness(
        self,
        *,
        uid: int = 1001,
        initially_installed: bool = False,
        ldconfig_after_install: bool = True,
        apt_behavior: str = "succeed",
        include_sudo: bool = True,
    ) -> tuple[Path, Path, dict[str, str]]:
        tmpdir = Path(self.enterContext(tempfile.TemporaryDirectory()))
        fake_bin = tmpdir / "bin"
        fake_bin.mkdir()
        state_dir = tmpdir / "state"
        state_dir.mkdir()

        if initially_installed:
            (state_dir / "installed").write_text("1\n", encoding="utf-8")

        _write_executable(
            fake_bin / "id",
            f"#!/usr/bin/env bash\n"
            f"if [[ \"${{1:-}}\" == \"-u\" ]]; then echo {uid}; else /usr/bin/id \"$@\"; fi\n",
        )

        _write_executable(
            fake_bin / "ldconfig",
            f"#!/usr/bin/env bash\n"
            f"echo \"ldconfig $*\" >> \"{state_dir}/calls.log\"\n"
            f"if [[ -f \"{state_dir}/installed\" ]]; then\n"
            f"    echo \"        libgdiplus.so.0 (libc6,x86-64) => /usr/lib/x86_64-linux-gnu/libgdiplus.so.0\"\n"
            f"else\n"
            f"    echo \"        libc.so.6 (libc6,x86-64) => /lib/x86_64-linux-gnu/libc.so.6\"\n"
            f"fi\n",
        )

        _write_executable(
            fake_bin / "sleep",
            f"#!/usr/bin/env bash\n"
            f"echo \"$*\" >> \"{state_dir}/sleep.log\"\n"
            f"echo \"sleep $*\" >> \"{state_dir}/calls.log\"\n",
        )

        if include_sudo:
            _write_executable(
                fake_bin / "sudo",
                f"#!/usr/bin/env bash\n"
                f"echo \"sudo $*\" >> \"{state_dir}/calls.log\"\n"
                f"exec \"$@\"\n",
            )

        mark_installed = (
            f"touch \"{state_dir}/installed\"\n" if ldconfig_after_install else ":\n"
        )

        if apt_behavior == "succeed":
            apt_script = (
                f"#!/usr/bin/env bash\n"
                f"echo \"apt-get [DEBIAN_FRONTEND=${{DEBIAN_FRONTEND:-}}] $*\" >> \"{state_dir}/apt.log\"\n"
                f"echo \"apt-get $*\" >> \"{state_dir}/calls.log\"\n"
                f"if [[ \"$*\" == *\"install\"* ]]; then\n"
                f"    {mark_installed}"
                f"fi\n"
                f"exit 0\n"
            )
        elif apt_behavior == "fail_first_update_100":
            apt_script = (
                f"#!/usr/bin/env bash\n"
                f"echo \"apt-get [DEBIAN_FRONTEND=${{DEBIAN_FRONTEND:-}}] $*\" >> \"{state_dir}/apt.log\"\n"
                f"echo \"apt-get $*\" >> \"{state_dir}/calls.log\"\n"
                f"count_file=\"{state_dir}/update_count\"\n"
                f"if [[ \"$*\" == *\"update\"* ]]; then\n"
                f"    count=$(cat \"$count_file\" 2>/dev/null || echo 0)\n"
                f"    count=$((count + 1))\n"
                f"    echo \"$count\" > \"$count_file\"\n"
                f"    if [[ \"$count\" -eq 1 ]]; then\n"
                f"        echo \"E: Failed to fetch mirror\" >&2\n"
                f"        exit 100\n"
                f"    fi\n"
                f"fi\n"
                f"if [[ \"$*\" == *\"install\"* ]]; then\n"
                f"    {mark_installed}"
                f"fi\n"
                f"exit 0\n"
            )
        elif apt_behavior == "fail_two_installs_100":
            apt_script = (
                f"#!/usr/bin/env bash\n"
                f"echo \"apt-get [DEBIAN_FRONTEND=${{DEBIAN_FRONTEND:-}}] $*\" >> \"{state_dir}/apt.log\"\n"
                f"echo \"apt-get $*\" >> \"{state_dir}/calls.log\"\n"
                f"count_file=\"{state_dir}/install_count\"\n"
                f"if [[ \"$*\" == *\"install\"* ]]; then\n"
                f"    count=$(cat \"$count_file\" 2>/dev/null || echo 0)\n"
                f"    count=$((count + 1))\n"
                f"    echo \"$count\" > \"$count_file\"\n"
                f"    if [[ \"$count\" -le 2 ]]; then\n"
                f"        echo \"E: Unable to fetch some archives\" >&2\n"
                f"        exit 100\n"
                f"    fi\n"
                f"    {mark_installed}"
                f"fi\n"
                f"exit 0\n"
            )
        elif apt_behavior == "always_fail_100":
            apt_script = (
                f"#!/usr/bin/env bash\n"
                f"echo \"apt-get [DEBIAN_FRONTEND=${{DEBIAN_FRONTEND:-}}] $*\" >> \"{state_dir}/apt.log\"\n"
                f"echo \"apt-get $*\" >> \"{state_dir}/calls.log\"\n"
                f"echo \"E: Mirror outage\" >&2\n"
                f"exit 100\n"
            )
        else:
            raise ValueError(f"Unknown apt_behavior: {apt_behavior}")

        _write_executable(fake_bin / "apt-get", apt_script)

        env = dict(os.environ)
        env["PATH"] = f"{fake_bin}:{env.get('PATH', '/usr/bin:/bin')}"
        return fake_bin, state_dir, env

    def _run_script(self, env: dict[str, str]) -> subprocess.CompletedProcess[str]:
        return subprocess.run(
            [str(SCRIPT_PATH)],
            env=env,
            capture_output=True,
            text=True,
            check=False,
        )

    def test_short_circuits_when_libgdiplus_is_already_present(self) -> None:
        _, state_dir, env = self._make_harness(initially_installed=True)
        result = self._run_script(env)

        self.assertEqual(result.returncode, 0, msg=result.stderr)
        self.assertIn("already registered in ldconfig", result.stdout)
        self.assertFalse((state_dir / "apt.log").exists(), "apt-get must not be called when already installed")
        self.assertFalse((state_dir / "sleep.log").exists(), "sleep must not be called when already installed")
        calls = (state_dir / "calls.log").read_text(encoding="utf-8")
        self.assertNotIn("sudo", calls)

    def test_recovers_after_transient_apt_get_update_exit_100(self) -> None:
        _, state_dir, env = self._make_harness(apt_behavior="fail_first_update_100")
        result = self._run_script(env)

        self.assertEqual(result.returncode, 0, msg=result.stderr)
        self.assertIn("Attempt 1/3", result.stdout)
        self.assertIn("Attempt 2/3", result.stdout)
        self.assertIn("attempt 1/3 failed with exit code 100; retrying in 5s", result.stderr)
        self.assertIn("OK: libgdiplus is installed", result.stdout)

        sleeps = (state_dir / "sleep.log").read_text(encoding="utf-8").splitlines()
        self.assertEqual(sleeps, ["5"])

        apt_calls = (state_dir / "apt.log").read_text(encoding="utf-8").splitlines()
        self.assertEqual(
            apt_calls,
            [
                "apt-get [DEBIAN_FRONTEND=noninteractive] -o Acquire::Retries=3 update",
                "apt-get [DEBIAN_FRONTEND=noninteractive] -o Acquire::Retries=3 update",
                "apt-get [DEBIAN_FRONTEND=noninteractive] -o Acquire::Retries=3 install -y --no-install-recommends --fix-missing libgdiplus",
            ],
        )

    def test_recovers_after_two_transient_install_failures_with_bounded_backoff(self) -> None:
        _, state_dir, env = self._make_harness(apt_behavior="fail_two_installs_100")
        result = self._run_script(env)

        self.assertEqual(result.returncode, 0, msg=result.stderr)
        self.assertIn("attempt 1/3 failed with exit code 100; retrying in 5s", result.stderr)
        self.assertIn("attempt 2/3 failed with exit code 100; retrying in 15s", result.stderr)
        self.assertIn("Attempt 3/3", result.stdout)

        sleeps = [int(s) for s in (state_dir / "sleep.log").read_text(encoding="utf-8").splitlines()]
        self.assertEqual(sleeps, [5, 15])
        self.assertLessEqual(sum(sleeps), 30)

    def test_exits_non_zero_after_retry_exhaustion(self) -> None:
        _, state_dir, env = self._make_harness(apt_behavior="always_fail_100")
        result = self._run_script(env)

        self.assertEqual(result.returncode, 100)
        self.assertIn("attempt 1/3 failed with exit code 100; retrying in 5s", result.stderr)
        self.assertIn("attempt 2/3 failed with exit code 100; retrying in 15s", result.stderr)
        self.assertIn("attempt 3/3 failed with exit code 100; no retries remaining", result.stderr)
        self.assertIn("failed to install libgdiplus after 3 attempts (last exit code: 100)", result.stderr)

        sleeps = [int(s) for s in (state_dir / "sleep.log").read_text(encoding="utf-8").splitlines()]
        self.assertEqual(sleeps, [5, 15])
        self.assertLessEqual(sum(sleeps), 30)

    def test_fails_with_diagnostic_when_ldconfig_still_missing_after_install(self) -> None:
        _, _, env = self._make_harness(apt_behavior="succeed", ldconfig_after_install=False)
        result = self._run_script(env)

        self.assertNotEqual(result.returncode, 0)
        self.assertIn("ldconfig -p", result.stderr)
        self.assertIn("gdiplus", result.stderr)

    def test_invokes_apt_directly_when_running_as_root(self) -> None:
        _, state_dir, env = self._make_harness(uid=0, include_sudo=False)
        result = self._run_script(env)

        self.assertEqual(result.returncode, 0, msg=result.stderr)
        calls = (state_dir / "calls.log").read_text(encoding="utf-8")
        self.assertNotIn("sudo", calls)
        apt_calls = (state_dir / "apt.log").read_text(encoding="utf-8").splitlines()
        self.assertEqual(len(apt_calls), 2)
        self.assertTrue(all("DEBIAN_FRONTEND=noninteractive" in line for line in apt_calls))


if __name__ == "__main__":
    unittest.main()
