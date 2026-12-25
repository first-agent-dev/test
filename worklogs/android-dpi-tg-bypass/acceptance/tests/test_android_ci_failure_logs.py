"""CI artifact bundles are promoted to repository logs only after a failed run."""
from __future__ import annotations

import hashlib
import json
import os
from pathlib import Path
import re
import sys
import tempfile
import unittest
from unittest.mock import patch

SCRIPT_DIR = Path(__file__).resolve().parents[4] / ".github" / "scripts"
sys.path.insert(0, str(SCRIPT_DIR))
import publish_android_test_logs as publisher  # noqa: E402
import publish_ci_failure_logs as ci_publisher  # noqa: E402


def write_bundle(
    bundle: Path,
    *,
    result: str = "FAIL_OR_INTERRUPTED",
    exit_code: int = 1,
    output_path: str = "artifacts/jvm/console.log",
    output: bytes = b"Gradle failed\n",
    omitted: list[dict[str, str]] | None = None,
) -> Path:
    """Write a small, valid shared-publisher bundle fixture."""
    bundle.mkdir(parents=True)
    relative = Path(output_path)
    output_file = bundle / relative
    output_file.parent.mkdir(parents=True)
    output_file.write_bytes(output)
    manifest = {
        "source_commit": "a" * 40,
        "result": result,
        "test_exit_code": exit_code,
        "files": [
            {
                "path": output_path,
                "size_bytes": len(output),
                "sha256": hashlib.sha256(output).hexdigest(),
            }
        ],
        "omitted": omitted or [],
    }
    (bundle / "run-manifest.json").write_text(
        json.dumps(manifest, indent=2, sort_keys=True) + "\n",
        encoding="utf-8",
    )
    return bundle


class AndroidCiFailureLogsTest(unittest.TestCase):
    def test_all_log_bundle_uploads_preserve_manifested_hidden_outputs(self):
        workflow_path = Path(__file__).resolve().parents[4] / ".github" / "workflows" / "android-ci.yml"
        workflow = workflow_path.read_text(encoding="utf-8")
        upload_steps = (
            "Upload JVM log bundle and debug APK",
            "Upload sanitized Android acceptance bundle",
        )
        for step_name in upload_steps:
            with self.subTest(step=step_name):
                marker = f"      - name: {step_name}"
                start = workflow.index(marker)
                next_step = workflow.find("\n      - name:", start + len(marker))
                block = workflow[start:] if next_step < 0 else workflow[start:next_step]
                self.assertIn("uses: actions/upload-artifact@", block)
                self.assertRegex(
                    block,
                    r"(?m)^\s+include-hidden-files:\s*true\s*$",
                    "the sanitized run manifest may list hidden build logs such as app/.cxx/**; "
                    "upload-artifact excludes them by default, making the promotion bundle incomplete",
                )

    def test_downloaded_failed_bundles_are_published_and_pass_bundle_is_skipped(self):
        with tempfile.TemporaryDirectory() as temporary:
            temp = Path(temporary)
            repository = temp / "checkout"
            repository.mkdir()
            artifacts = temp / "downloaded"
            failure_jvm = write_bundle(
                artifacts / "android-jvm-and-debug-12345" / "run-logs" / "jvm",
                output=publisher._sanitize_bytes(
                    Path("console.log"), b"api_key=fixture-secret\nCompilation failed\n"
                ),
            )
            failure_emulator = write_bundle(
                artifacts / "android-emulator-reports-12345" / "run-logs" / "emulator",
                exit_code=1,
                output_path="artifacts/emulator/console.log",
                output=b"instrumentation assertion failed\n",
            )
            success = write_bundle(
                artifacts / "android-emulator-reports-12345b" / "run-logs" / "passing",
                result="PASS",
                exit_code=0,
                output=b"all selected tests passed\n",
            )
            unlisted_apk = artifacts / "android-jvm-and-debug-12345" / "app-debug.apk"
            unlisted_apk.parent.mkdir(parents=True, exist_ok=True)
            unlisted_apk.write_bytes(b"APK is not a diagnostic log")
            expected_sources = [failure_jvm, failure_emulator, success]
            discovered = ci_publisher._discover_bundles(artifacts)
            self.assertEqual(discovered, sorted(expected_sources, key=lambda path: path.as_posix().lower()))
            summary_path = temp / "job-summary.md"

            with patch.dict(os.environ, {"GITHUB_STEP_SUMMARY": str(summary_path)}):
                with patch.object(
                    publisher,
                    "publish_existing_bundle",
                    side_effect=lambda root, bundle: bundle,
                ) as publish_existing:
                    published = ci_publisher.publish_failure_bundles(
                        root=repository,
                        source_bundles=discovered,
                        run_id="12345",
                        attempt="2",
                    )

            self.assertEqual(len(published), 2)
            self.assertEqual(publish_existing.call_count, 2)
            self.assertTrue(all(path.name.startswith("ci12345-attempt-2-") for path in published))
            self.assertTrue(
                all(path.as_posix().startswith(publisher.BUNDLE_ROOT.as_posix() + "/") for path in published)
            )
            self.assertFalse(
                any("passing" in path.as_posix() for path in published),
                "a bundle whose run passed must never be published as a failure",
            )
            summary = summary_path.read_text(encoding="utf-8")
            self.assertIn("run `12345` (attempt `2`)", summary)
            self.assertTrue(all(path.as_posix() in summary for path in published))

            copied_log = next(
                repository / path / "artifacts/jvm/console.log"
                for path in published
                if (repository / path / "artifacts/jvm/console.log").is_file()
            )
            self.assertIn(b"api_key=[REDACTED]", copied_log.read_bytes())
            self.assertNotIn(b"fixture-secret", copied_log.read_bytes())
            source_manifest = (failure_jvm / "run-manifest.json").read_bytes()
            self.assertEqual((copied_log.parent.parent.parent / "run-manifest.json").read_bytes(), source_manifest)
            repository_bundles = repository / publisher.BUNDLE_ROOT
            self.assertEqual(len(list(repository_bundles.iterdir())), 2)
            self.assertFalse(any(repository_bundles.rglob("app-debug.apk")))

    def test_cli_discovers_artifacts_and_empty_artifact_directory_is_nonfatal(self):
        with tempfile.TemporaryDirectory() as temporary:
            temp = Path(temporary)
            repository = temp / "checkout"
            repository.mkdir()
            artifacts = temp / "downloaded"
            artifacts.mkdir()
            write_bundle(artifacts / "android-jvm-and-debug-98765" / "bundle")

            with patch.object(
                publisher,
                "publish_existing_bundle",
                side_effect=lambda root, bundle: bundle,
            ) as publish_existing:
                status = ci_publisher.main(
                    [
                        "--artifact-root", str(artifacts),
                        "--run-id", "98765",
                        "--attempt", "1",
                        "--root", str(repository),
                    ]
                )
            self.assertEqual(status, 0)
            publish_existing.assert_called_once()

            empty_artifacts = temp / "empty-artifacts"
            empty_artifacts.mkdir()
            with patch.object(publisher, "publish_existing_bundle") as publish_existing:
                empty_status = ci_publisher.main(
                    [
                        "--artifact-root", str(empty_artifacts),
                        "--run-id", "98765",
                        "--attempt", "1",
                        "--root", str(repository),
                    ]
                )
            self.assertEqual(empty_status, 0)
            publish_existing.assert_not_called()

    def test_rejects_unsafe_paths_corrupt_files_and_incomplete_bundles(self):
        with tempfile.TemporaryDirectory() as temporary:
            temp = Path(temporary)
            repository = temp / "checkout"
            repository.mkdir()

            unsafe = temp / "unsafe"
            unsafe.mkdir()
            (unsafe / "run-manifest.json").write_text(
                json.dumps(
                    {
                        "result": "FAIL_OR_INTERRUPTED",
                        "test_exit_code": 1,
                        "source_commit": "a" * 40,
                        "files": [{"path": "../escape.log", "size_bytes": 0, "sha256": "0" * 64}],
                        "omitted": [],
                    }
                ),
                encoding="utf-8",
            )
            with self.assertRaisesRegex(publisher.LogPublicationError, "Unsafe file path"):
                ci_publisher.publish_failure_bundles(
                    root=repository, source_bundles=[unsafe], run_id="11", attempt="1"
                )

            corrupt = write_bundle(temp / "corrupt", output=b"actual bytes\n")
            manifest_path = corrupt / "run-manifest.json"
            manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
            manifest["files"][0]["sha256"] = "0" * 64
            manifest_path.write_text(json.dumps(manifest), encoding="utf-8")
            with self.assertRaisesRegex(publisher.LogPublicationError, "does not match its manifest"):
                ci_publisher.publish_failure_bundles(
                    root=repository, source_bundles=[corrupt], run_id="12", attempt="1"
                )

            incomplete = write_bundle(
                temp / "incomplete",
                omitted=[{"path": "artifacts/jvm/extra.log", "reason": "fixture omission"}],
            )
            with self.assertRaisesRegex(publisher.LogPublicationError, "incomplete CI bundle"):
                ci_publisher.publish_failure_bundles(
                    root=repository, source_bundles=[incomplete], run_id="13", attempt="1"
                )

    def test_failure_manifest_must_have_nonzero_exit_code_and_numeric_run_identity(self):
        with tempfile.TemporaryDirectory() as temporary:
            temp = Path(temporary)
            repository = temp / "checkout"
            repository.mkdir()
            invalid_failure = write_bundle(temp / "bad-exit", exit_code=0)
            with self.assertRaisesRegex(publisher.LogPublicationError, "invalid test_exit_code"):
                ci_publisher.publish_failure_bundles(
                    root=repository, source_bundles=[invalid_failure], run_id="21", attempt="1"
                )

            valid_failure = write_bundle(temp / "valid")
            with self.assertRaisesRegex(publisher.LogPublicationError, "decimal numbers"):
                ci_publisher.publish_failure_bundles(
                    root=repository, source_bundles=[valid_failure], run_id="not-a-run", attempt="1"
                )


if __name__ == "__main__":
    unittest.main()
