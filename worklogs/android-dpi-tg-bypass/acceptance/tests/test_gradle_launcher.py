"""Host regressions for the project Gradle launcher and its offline binary override."""
from __future__ import annotations

import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[4]
LAUNCHER = ROOT / "scripts" / "gradle.sh"


class GradleLauncherTest(unittest.TestCase):
    def test_preprovisioned_binary_is_version_checked_and_receives_arguments(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            sandbox = Path(temporary)
            java_home = sandbox / "jdk"
            java = java_home / "bin" / "java"
            java.parent.mkdir(parents=True)
            java.write_text("#!/bin/sh\nexit 0\n", encoding="utf-8")
            java.chmod(0o755)

            args_path = sandbox / "args.txt"
            gradle = sandbox / "gradle"
            gradle.write_text(
                "#!/usr/bin/env bash\n"
                "if [[ \"${1:-}\" == --version ]]; then echo 'Gradle 9.6.0'; exit 0; fi\n"
                "printf '%s\\n' \"$@\" > \"$CAPTURE_ARGS\"\n",
                encoding="utf-8",
            )
            gradle.chmod(0o755)
            env = os.environ.copy()
            env.update(
                {
                    "JAVA_HOME": str(java_home),
                    "ANDROID_GRADLE_BIN": str(gradle),
                    "CAPTURE_ARGS": str(args_path),
                }
            )

            result = subprocess.run(
                [str(LAUNCHER), ":app:compileDebugAndroidTestKotlin", "--no-daemon"],
                cwd=ROOT,
                env=env,
                text=True,
                capture_output=True,
                check=False,
            )
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertEqual(
                args_path.read_text(encoding="utf-8").splitlines(),
                [":app:compileDebugAndroidTestKotlin", "--no-daemon"],
            )

    def test_rejects_a_preprovisioned_binary_with_a_different_version(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            sandbox = Path(temporary)
            java_home = sandbox / "jdk"
            java = java_home / "bin" / "java"
            java.parent.mkdir(parents=True)
            java.write_text("#!/bin/sh\nexit 0\n", encoding="utf-8")
            java.chmod(0o755)
            gradle = sandbox / "gradle"
            gradle.write_text("#!/usr/bin/env bash\necho 'Gradle 8.14.3'\n", encoding="utf-8")
            gradle.chmod(0o755)
            env = os.environ.copy()
            env.update({"JAVA_HOME": str(java_home), "ANDROID_GRADLE_BIN": str(gradle)})

            result = subprocess.run(
                [str(LAUNCHER), "--version"],
                cwd=ROOT,
                env=env,
                text=True,
                capture_output=True,
                check=False,
            )
            self.assertEqual(result.returncode, 2)
            self.assertIn("expected Gradle 9.6.0", result.stderr)

    def test_invalid_java_home_fails_before_invoking_gradle(self) -> None:
        env = os.environ.copy()
        env.update({"JAVA_HOME": "/definitely/missing/jdk", "GRADLE_BIN": "gradle"})
        result = subprocess.run(
            [str(LAUNCHER), "--version"],
            cwd=ROOT,
            env=env,
            text=True,
            capture_output=True,
            check=False,
        )
        self.assertEqual(result.returncode, 2)
        self.assertIn("JAVA_HOME does not contain bin/java", result.stderr)
