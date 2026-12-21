"""Integrity and path-safety checks for the opt-in Gradle GitHub fallback."""
from __future__ import annotations
import importlib.util
from pathlib import Path
import tempfile
import unittest
import zipfile

ROOT = Path(__file__).resolve().parents[4]
MODULE_PATH = ROOT / "scripts" / "gradle_github_fallback.py"
spec = importlib.util.spec_from_file_location("gradle_github_fallback", MODULE_PATH)
assert spec is not None and spec.loader is not None
fallback = importlib.util.module_from_spec(spec)
spec.loader.exec_module(fallback)


class GradleGithubFallbackTest(unittest.TestCase):
    def test_wrapper_pin_maps_to_the_matching_github_release_and_checksum(self) -> None:
        version, checksum, url = fallback.wrapper_distribution(ROOT / "gradle/wrapper/gradle-wrapper.properties")
        self.assertEqual(version, "9.6.0")
        self.assertEqual(checksum, "bbaeb2fef8710818cf0e261201dab964c572f92b942812df0c3620d62a529a01")
        self.assertEqual(
            url,
            "https://github.com/gradle/gradle-distributions/releases/download/v9.6.0/gradle-9.6.0-bin.zip",
        )

    def test_fallback_uses_a_matching_cached_distribution_without_network(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            cache = Path(temporary)
            executable = cache / "gradle-9.6.0" / "bin" / "gradle"
            executable.parent.mkdir(parents=True)
            executable.write_text("#!/bin/sh\nexit 0\n", encoding="utf-8")
            executable.chmod(0o755)
            self.assertEqual(
                fallback.provision(ROOT / "gradle/wrapper/gradle-wrapper.properties", cache),
                executable,
            )

    def test_verified_archive_extraction_rejects_traversal(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            archive = root / "bad.zip"
            with zipfile.ZipFile(archive, "w") as bundle:
                bundle.writestr("../escape", "not executable")
            with self.assertRaisesRegex(ValueError, "unsafe path"):
                fallback._extract_verified(archive, root / "unpacked", "9.6.0")


if __name__ == "__main__":
    unittest.main()
