"""Contract tests for fail-closed Gradle diagnostics in GitHub Actions."""
from __future__ import annotations

import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[4]
RUNNER = ROOT / ".github" / "scripts" / "run_gradle_with_diagnostics.sh"


class GradleDiagnosticsTest(unittest.TestCase):
    def test_wrapper_surfaces_failure_and_preserves_exact_exit_status(self):
        with tempfile.TemporaryDirectory() as temporary:
            sandbox = Path(temporary)
            bin_dir = sandbox / "bin"
            bin_dir.mkdir()
            args_file = sandbox / "args.txt"
            gradle = bin_dir / "gradle"
            gradle.write_text(
                "#!/usr/bin/env bash\n"
                "printf '%s\\n' \"$@\" > \"$FAKE_GRADLE_ARGS_FILE\"\n"
                "printf '%s\\n' 'FAILURE: Build failed with an exception.' '* What went wrong:' 'Execution failed for task :app:lintDebug' 'Could not resolve https://ci-user:ci-secret@example.invalid/repo'\n"
                "exit \"$FAKE_GRADLE_STATUS\"\n",
                encoding="utf-8",
            )
            gradle.chmod(0o755)
            env = os.environ.copy()
            env.update({
                "PATH": f"{bin_dir}{os.pathsep}{env['PATH']}",
                "FAKE_GRADLE_ARGS_FILE": str(args_file),
                "FAKE_GRADLE_STATUS": "23",
                "GRADLE_DIAGNOSTICS_LOG": str(sandbox / "gradle.log"),
            })
            completed = subprocess.run(
                ["bash", str(RUNNER), "--no-daemon", ":app:lintDebug", ":app:assembleDebug"],
                cwd=ROOT,
                env=env,
                capture_output=True,
                text=True,
                check=False,
                timeout=10,
            )
            self.assertEqual(completed.returncode, 23)
            self.assertEqual(
                args_file.read_text(encoding="utf-8").splitlines(),
                ["--no-daemon", ":app:lintDebug", ":app:assembleDebug", "--console=plain"],
            )
            self.assertIn("::error title=Gradle build diagnostics::", completed.stdout)
            self.assertIn("Execution failed for task", completed.stdout)
            self.assertIn("[REDACTED]@example.invalid/repo", completed.stdout)
            self.assertNotIn("ci-secret", completed.stdout)
            self.assertIn("FAILURE: Build failed", (sandbox / "gradle.log").read_text(encoding="utf-8"))

    def test_wrapper_does_not_emit_failure_annotation_for_success(self):
        with tempfile.TemporaryDirectory() as temporary:
            sandbox = Path(temporary)
            bin_dir = sandbox / "bin"
            bin_dir.mkdir()
            gradle = bin_dir / "gradle"
            gradle.write_text("#!/usr/bin/env bash\necho 'BUILD SUCCESSFUL'\nexit 0\n", encoding="utf-8")
            gradle.chmod(0o755)
            env = os.environ.copy()
            env.update({"PATH": f"{bin_dir}{os.pathsep}{env['PATH']}", "GRADLE_DIAGNOSTICS_LOG": str(sandbox / "gradle.log")})
            completed = subprocess.run(
                ["bash", str(RUNNER), ":app:assembleDebug"],
                cwd=ROOT,
                env=env,
                capture_output=True,
                text=True,
                check=False,
                timeout=10,
            )
            self.assertEqual(completed.returncode, 0)
            self.assertNotIn("::error", completed.stdout)


if __name__ == "__main__":
    unittest.main()
