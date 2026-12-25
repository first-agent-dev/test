"""The Android SDK setup step exists once, behaves correctly, and cannot drift.

`Configure Android SDK` used to be an inline bash block pasted into three places:
twice in android-ci.yml and once in android-release.yml. Nobody noticed that the
release copy had lost both diagnostics lines that explain a missing sdkmanager, and
nothing in the gate could have noticed either - a YAML block cannot be unit tested.

It is now `.github/scripts/configure_android_sdk.sh`. These tests cover the script's
behaviour against a fake SDK and pin the workflow side, so the copy cannot creep back.
"""
from __future__ import annotations

import os
from pathlib import Path
import re
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[4]
SCRIPT = ROOT / ".github" / "scripts" / "configure_android_sdk.sh"
WORKFLOWS = ROOT / ".github" / "workflows"
CI = WORKFLOWS / "android-ci.yml"
RELEASE = WORKFLOWS / "android-release.yml"

INVOCATION = "bash .github/scripts/configure_android_sdk.sh"


def job_blocks(text: str, step_name: str) -> list[str]:
    """Every `<step_name>` step body in a workflow, in file order."""
    pattern = rf"(      - name: {re.escape(step_name)}\n(?:        .*\n|          .*\n)+?)\n"
    return re.findall(pattern, text)


class AndroidSdkConfigurationScriptTest(unittest.TestCase):
    def make_sdk(self, root: Path, *, licences_exit: int = 0) -> Path:
        sdk = root / "sdk"
        manager = sdk / "cmdline-tools" / "latest" / "bin" / "sdkmanager"
        manager.parent.mkdir(parents=True)
        manager.write_text(
            "#!/usr/bin/env bash\n"
            'printf \'%s\\n\' "$*" >> "$SDKMANAGER_LOG"\n'
            'if [ "${1:-}" = "--licenses" ]; then exit "$SDKMANAGER_EXIT"; fi\n'
            "exit 0\n",
            encoding="utf-8",
        )
        manager.chmod(0o755)
        return sdk

    def run_script(self, sdk: Path, root: Path, *, licences_exit: int = 0,
                   export_env: bool = True) -> tuple[subprocess.CompletedProcess[str], Path, Path]:
        env_file = root / "github-env"
        path_file = root / "github-path"
        env = {
            **os.environ,
            "ANDROID_HOME": str(sdk),
            "ANDROID_SDK_ROOT": str(sdk),
            "SDKMANAGER_LOG": str(root / "sdkmanager.log"),
            "SDKMANAGER_EXIT": str(licences_exit),
        }
        if export_env:
            env["GITHUB_ENV"] = str(env_file)
            env["GITHUB_PATH"] = str(path_file)
        else:
            env.pop("GITHUB_ENV", None)
            env.pop("GITHUB_PATH", None)
        completed = subprocess.run(
            ["bash", str(SCRIPT)],
            cwd=root,
            env=env,
            capture_output=True,
            text=True,
            check=False,
            timeout=20,
        )
        return completed, env_file, path_file

    def test_script_is_executable_and_parses(self):
        self.assertTrue(SCRIPT.is_file())
        self.assertTrue(os.access(SCRIPT, os.X_OK), "configure_android_sdk.sh must be executable")
        syntax = subprocess.run(
            ["bash", "-n", str(SCRIPT)], capture_output=True, text=True, check=False, timeout=10
        )
        self.assertEqual(syntax.returncode, 0, syntax.stderr)

    def test_healthy_sdk_exports_root_and_path_and_accepts_licences(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            sdk = self.make_sdk(root)
            completed, env_file, path_file = self.run_script(sdk, root)
            self.assertEqual(completed.returncode, 0, completed.stdout + completed.stderr)
            self.assertIn(f"Android SDK root: {sdk}", completed.stdout)
            self.assertIn(f"ANDROID_HOME={sdk}", env_file.read_text(encoding="utf-8"))
            self.assertIn(f"ANDROID_SDK_ROOT={sdk}", env_file.read_text(encoding="utf-8"))
            exported_path = path_file.read_text(encoding="utf-8").splitlines()
            self.assertIn(f"{sdk}/cmdline-tools/latest/bin", exported_path)
            self.assertIn(f"{sdk}/platform-tools", exported_path)
            calls = (root / "sdkmanager.log").read_text(encoding="utf-8").split()
            self.assertIn("--version", calls)
            self.assertIn("--licenses", calls)

    def test_missing_sdkmanager_fails_loudly_with_the_directory_listing(self):
        """This is the diagnostic the release copy had silently lost."""
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            sdk = root / "sdk"
            (sdk / "cmdline-tools").mkdir(parents=True)
            completed, env_file, _ = self.run_script(sdk, root)
            self.assertEqual(completed.returncode, 1, completed.stdout + completed.stderr)
            self.assertIn("::error::sdkmanager not found or not executable:", completed.stdout)
            self.assertIn("Android SDK root:", completed.stdout, "the root must be named before failing")
            self.assertFalse(env_file.exists(), "nothing may be exported when the SDK is unusable")

    def test_licence_failure_is_reported_and_propagates_its_exit_code(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            sdk = self.make_sdk(root, licences_exit=29)
            completed, _, _ = self.run_script(sdk, root, licences_exit=29)
            self.assertEqual(completed.returncode, 29, completed.stdout + completed.stderr)
            self.assertIn("::error::sdkmanager --licenses failed with exit code 29", completed.stdout)

    def test_runs_outside_actions_without_github_env_or_path(self):
        """The gate can run this script locally precisely because both are optional."""
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            sdk = self.make_sdk(root)
            completed, env_file, path_file = self.run_script(sdk, root, export_env=False)
            self.assertEqual(completed.returncode, 0, completed.stdout + completed.stderr)
            self.assertFalse(env_file.exists())
            self.assertFalse(path_file.exists())
            self.assertIn(f"Android SDK root: {sdk}", completed.stdout)


class AndroidSdkConfigurationWiringTest(unittest.TestCase):
    def test_every_workflow_job_calls_the_one_script_and_keeps_no_inline_copy(self):
        expected = {CI: 2, RELEASE: 1}
        for workflow, count in expected.items():
            with self.subTest(workflow=workflow.name):
                text = workflow.read_text(encoding="utf-8")
                self.assertEqual(text.count(INVOCATION), count)
                self.assertEqual(
                    text.count("sdkmanager"),
                    0,
                    "an inline sdkmanager block is back; put the logic in the shared script",
                )
                self.assertNotIn("--licenses", text)
                for block in job_blocks(text, "Configure Android SDK"):
                    self.assertIn(INVOCATION, block)

    def test_shared_setup_blocks_are_identical_across_workflows(self):
        """`actions/setup-java` and `gradle/actions/setup-gradle` are YAML with no logic, so
        they stay inline - but the copies must not drift apart again."""
        ci_text = CI.read_text(encoding="utf-8")
        release_text = RELEASE.read_text(encoding="utf-8")
        for step_name in ("Set up JDK 17", "Set up Gradle 9.6.0"):
            with self.subTest(step=step_name):
                ci_blocks = job_blocks(ci_text, step_name)
                release_blocks = job_blocks(release_text, step_name)
                self.assertTrue(ci_blocks, f"{step_name} missing from android-ci.yml")
                self.assertTrue(release_blocks, f"{step_name} missing from android-release.yml")
                for block in ci_blocks:
                    self.assertEqual(
                        block,
                        release_blocks[0],
                        f"{step_name} has drifted between android-ci.yml and android-release.yml",
                    )
                self.assertEqual(len(set(ci_blocks)), 1, f"{step_name} differs between the CI jobs")

    def test_only_the_two_expected_workflows_exist(self):
        """`publish-release-apk.yml` was removed: it never ran once and only listened for v0.5.* tags.
        It must not come back unnoticed."""
        self.assertEqual(
            sorted(path.name for path in WORKFLOWS.glob("*.yml")),
            ["android-ci.yml", "android-release.yml"],
        )

    def test_the_gradle_cache_override_stays_explained_everywhere(self):
        """The only place that explains the recurring Maven resolution flake is this comment;
        it went missing from the release copy once already."""
        for workflow in (CI, RELEASE):
            with self.subTest(workflow=workflow.name):
                text = workflow.read_text(encoding="utf-8")
                self.assertEqual(text.count("cache-read-only: false"), text.count("cold-downloads Maven dependencies"))
                self.assertGreaterEqual(text.count("cold-downloads Maven dependencies"), 1)


if __name__ == "__main__":
    unittest.main()
