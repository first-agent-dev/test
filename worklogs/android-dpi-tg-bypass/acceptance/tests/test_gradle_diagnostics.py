"""Contract tests for fail-closed Gradle diagnostics and transient-failure retries in GitHub Actions."""
from __future__ import annotations

import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[4]
RUNNER = ROOT / ".github" / "scripts" / "run_gradle_with_diagnostics.sh"
WORKFLOW = ROOT / ".github" / "workflows" / "android-ci.yml"
GRADLE_PROPERTIES = ROOT / "gradle.properties"


def _write_fake_gradle(bin_dir: Path, body: str) -> None:
    gradle = bin_dir / "gradle"
    gradle.write_text("#!/usr/bin/env bash\n" + body, encoding="utf-8")
    gradle.chmod(0o755)


def _run_wrapper(sandbox: Path, bin_dir: Path, args: list[str], env_extra: dict[str, str]) -> subprocess.CompletedProcess[str]:
    env = os.environ.copy()
    env.update(
        {
            "PATH": f"{bin_dir}{os.pathsep}{env['PATH']}",
            "GRADLE_DIAGNOSTICS_LOG": str(sandbox / "gradle.log"),
            "GRADLE_RETRY_BACKOFF_SECONDS": "0",
            **env_extra,
        }
    )
    return subprocess.run(
        ["bash", str(RUNNER), *args],
        cwd=ROOT,
        env=env,
        capture_output=True,
        text=True,
        check=False,
        timeout=15,
    )


def _attempts(sandbox: Path) -> int:
    attempts_file = sandbox / "attempts.txt"
    if not attempts_file.exists():
        return 0
    return len(attempts_file.read_text(encoding="utf-8").splitlines())


class GradleDiagnosticsTest(unittest.TestCase):
    def test_wrapper_surfaces_failure_and_preserves_exact_exit_status(self):
        with tempfile.TemporaryDirectory() as temporary:
            sandbox = Path(temporary)
            bin_dir = sandbox / "bin"
            bin_dir.mkdir()
            args_file = sandbox / "args.txt"
            _write_fake_gradle(
                bin_dir,
                "printf '%s\\n' \"$@\" > \"$FAKE_GRADLE_ARGS_FILE\"\n"
                "printf '1\\n' >> \"$FAKE_GRADLE_ATTEMPTS_FILE\"\n"
                "printf '%s\\n' 'FAILURE: Build failed with an exception.' '* What went wrong:' "
                "'Execution failed for task :app:lintDebug' "
                "'Could not resolve https://ci-user:ci-secret@example.invalid/repo'\n"
                "exit \"$FAKE_GRADLE_STATUS\"\n",
            )
            completed = _run_wrapper(
                sandbox,
                bin_dir,
                ["--no-daemon", ":app:lintDebug", ":app:assembleDebug"],
                {
                    "FAKE_GRADLE_ARGS_FILE": str(args_file),
                    "FAKE_GRADLE_ATTEMPTS_FILE": str(sandbox / "attempts.txt"),
                    "FAKE_GRADLE_STATUS": "23",
                },
            )
            self.assertEqual(completed.returncode, 23)
            # A transient-looking failure keeps the bounded retry contract: default3 attempts.
            self.assertEqual(_attempts(sandbox), 3)
            self.assertIn("retrying", completed.stdout)
            self.assertEqual(
                args_file.read_text(encoding="utf-8").splitlines(),
                ["--no-daemon", ":app:lintDebug", ":app:assembleDebug", "--console=plain"],
            )
            self.assertIn("::error title=Gradle build diagnostics::", completed.stdout)
            self.assertIn("Execution failed for task", completed.stdout)
            self.assertIn("[REDACTED]@example.invalid/repo", completed.stdout)
            self.assertNotIn("ci-secret", completed.stdout)
            self.assertIn("FAILURE: Build failed", (sandbox / "gradle.log").read_text(encoding="utf-8"))

    def test_transient_resolution_failure_is_retried_then_succeeds(self):
        with tempfile.TemporaryDirectory() as temporary:
            sandbox = Path(temporary)
            bin_dir = sandbox / "bin"
            bin_dir.mkdir()
            _write_fake_gradle(
                bin_dir,
                "printf '1\\n' >> \"$FAKE_GRADLE_ATTEMPTS_FILE\"\n"
                "n=$(wc -l < \"$FAKE_GRADLE_ATTEMPTS_FILE\")\n"
                "if [ \"$n\" -eq 1 ]; then\n"
                "  printf '%s\\n' '* What went wrong:' "
                "'Could not resolve all files for configuration :app:debugRuntimeClasspath.' "
                "'> Could not GET https://repo.example/x.jar > Read timed out'\n"
                "  exit 9\n"
                "fi\n"
                "printf '%s\\n' 'BUILD SUCCESSFUL'\n"
                "exit 0\n",
            )
            completed = _run_wrapper(
                sandbox,
                bin_dir,
                [":app:assembleDebug"],
                {"FAKE_GRADLE_ATTEMPTS_FILE": str(sandbox / "attempts.txt")},
            )
            self.assertEqual(completed.returncode, 0)
            self.assertEqual(_attempts(sandbox), 2)
            self.assertIn("::warning title=Gradle transient failure::", completed.stdout)
            self.assertNotIn("::error", completed.stdout)
            self.assertIn("BUILD SUCCESSFUL", (sandbox / "gradle.log").read_text(encoding="utf-8"))

    def test_missing_artifact_failure_is_not_retried(self):
        with tempfile.TemporaryDirectory() as temporary:
            sandbox = Path(temporary)
            bin_dir = sandbox / "bin"
            bin_dir.mkdir()
            _write_fake_gradle(
                bin_dir,
                "printf '1\\n' >> \"$FAKE_GRADLE_ATTEMPTS_FILE\"\n"
                "printf '%s\\n' '* What went wrong:' "
                "'Could not resolve com.example:missing:1.0.' "
                "'> Could not find com.example:missing:1.0.'\n"
                "exit 17\n",
            )
            completed = _run_wrapper(
                sandbox,
                bin_dir,
                [":app:assembleDebug"],
                {"FAKE_GRADLE_ATTEMPTS_FILE": str(sandbox / "attempts.txt")},
            )
            self.assertEqual(completed.returncode, 17)
            self.assertEqual(_attempts(sandbox), 1, "a missing artifact must not be retried")
            self.assertIn("::error title=Gradle build diagnostics::", completed.stdout)

    def test_compile_failure_is_not_retried(self):
        with tempfile.TemporaryDirectory() as temporary:
            sandbox = Path(temporary)
            bin_dir = sandbox / "bin"
            bin_dir.mkdir()
            _write_fake_gradle(
                bin_dir,
                "printf '1\\n' >> \"$FAKE_GRADLE_ATTEMPTS_FILE\"\n"
                "printf '%s\\n' 'e: file:///src/Main.kt:1:1 unresolved reference: candidatePhase'\n"
                "exit 1\n",
            )
            completed = _run_wrapper(
                sandbox,
                bin_dir,
                [":app:assembleDebug"],
                {"FAKE_GRADLE_ATTEMPTS_FILE": str(sandbox / "attempts.txt")},
            )
            self.assertEqual(completed.returncode, 1)
            self.assertEqual(_attempts(sandbox), 1, "a compile failure must not be retried")
            self.assertIn("::error title=Gradle build diagnostics::", completed.stdout)

    def test_wrapper_does_not_emit_failure_annotation_for_success(self):
        with tempfile.TemporaryDirectory() as temporary:
            sandbox = Path(temporary)
            bin_dir = sandbox / "bin"
            bin_dir.mkdir()
            _write_fake_gradle(
                bin_dir,
                "printf '1\\n' >> \"$FAKE_GRADLE_ATTEMPTS_FILE\"\n"
                "echo 'BUILD SUCCESSFUL'\n"
                "exit 0\n",
            )
            completed = _run_wrapper(
                sandbox,
                bin_dir,
                [":app:assembleDebug"],
                {"FAKE_GRADLE_ATTEMPTS_FILE": str(sandbox / "attempts.txt")},
            )
            self.assertEqual(completed.returncode, 0)
            self.assertEqual(_attempts(sandbox), 1)
            self.assertNotIn("::error", completed.stdout)

    def test_workflow_gradle_cache_is_writable_and_network_retries_configured(self):
        workflow = WORKFLOW.read_text(encoding="utf-8")
        properties = GRADLE_PROPERTIES.read_text(encoding="utf-8")
        # Every setup-gradle step must save caches on non-default work branches; otherwise the
        # Gradle User Home is never warmed and every run cold-downloads Maven dependencies.
        self.assertIn("cache-provider: basic", workflow)
        self.assertEqual(
            workflow.count("cache-provider: basic"),
            workflow.count("cache-read-only: false"),
            "each setup-gradle step needs an explicit writable cache",
        )
        for line in (
            "systemProp.org.gradle.internal.network.retry.max.attempts=5",
            "systemProp.org.gradle.internal.network.retry.initial.backOff=1000",
            "systemProp.org.gradle.internal.http.connectionTimeout=30000",
            "systemProp.org.gradle.internal.http.socketTimeout=60000",
        ):
            self.assertIn(line, properties, line)
        self.assertIn("org.gradle.caching=true", properties)


if __name__ == "__main__":
    unittest.main()
