"""The local Android run publisher snapshots only fresh logs and pushes a log-only commit."""
from __future__ import annotations

import hashlib
import json
import os
from datetime import datetime, timezone
from pathlib import Path
import subprocess
import sys
import tempfile
import time
import unittest
import socket
import urllib.request
from unittest.mock import patch

SCRIPT_DIR = Path(__file__).resolve().parents[4] / ".github" / "scripts"
sys.path.insert(0, str(SCRIPT_DIR))
import publish_android_test_logs as publisher  # noqa: E402


def git(cwd: Path, *args: str) -> str:
    completed = subprocess.run(
        ["git", *args], cwd=cwd, capture_output=True, text=True, check=False
    )
    if completed.returncode != 0:
        raise AssertionError(completed.stderr or completed.stdout)
    return completed.stdout.strip()


class AndroidLogPublisherTest(unittest.TestCase):
    def setUp(self):
        # The push-behaviour tests exercise the publisher's local mode and use
        # fixture remotes; ambient CI/GITHUB_ACTIONS (always set on hosted
        # runners) would make the publisher skip branch pushes and fail them.
        self._ambient_ci = {key: os.environ.pop(key, None) for key in ("CI", "GITHUB_ACTIONS")}

    def tearDown(self):
        for key, value in self._ambient_ci.items():
            if value is None:
                os.environ.pop(key, None)
            else:
                os.environ[key] = value

    def test_auto_publish_is_local_platform_agnostic_and_nested_or_ci_is_suppressed(self):
        original_ci = os.environ.pop("CI", None)
        original_actions = os.environ.pop("GITHUB_ACTIONS", None)
        original_managed = os.environ.pop("ANDROID_LOG_BUNDLE_MANAGED", None)
        original_auto_publish = os.environ.pop("GRADLE_AUTO_LOG_PUBLISH", None)
        try:
            self.assertTrue(publisher.should_publish_local_logs(platform_name="nt"))
            self.assertTrue(publisher.should_publish_local_logs(platform_name="posix"))
            self.assertFalse(publisher.should_publish_local_logs(platform_name="nt", disabled=True))
            os.environ["CI"] = "true"
            self.assertFalse(publisher.should_publish_local_logs(platform_name="nt"))
            os.environ.pop("CI", None)
            os.environ["ANDROID_LOG_BUNDLE_MANAGED"] = "1"
            self.assertFalse(publisher.should_publish_local_logs(platform_name="nt"))
            os.environ.pop("ANDROID_LOG_BUNDLE_MANAGED", None)
            os.environ["GRADLE_AUTO_LOG_PUBLISH"] = "0"
            self.assertFalse(publisher.should_publish_local_logs(platform_name="nt"))
        finally:
            if original_ci is not None:
                os.environ["CI"] = original_ci
            else:
                os.environ.pop("CI", None)
            if original_actions is not None:
                os.environ["GITHUB_ACTIONS"] = original_actions
            else:
                os.environ.pop("GITHUB_ACTIONS", None)
            if original_managed is not None:
                os.environ["ANDROID_LOG_BUNDLE_MANAGED"] = original_managed
            else:
                os.environ.pop("ANDROID_LOG_BUNDLE_MANAGED", None)
            if original_auto_publish is not None:
                os.environ["GRADLE_AUTO_LOG_PUBLISH"] = original_auto_publish
            else:
                os.environ.pop("GRADLE_AUTO_LOG_PUBLISH", None)

    def test_fixture_marks_test_uid_probe_without_logging_probe_id(self):
        fixture_script = SCRIPT_DIR / "vpn_http_fixture.py"
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            ready_file = root / "fixture.ready"
            log_file = root / "fixture.log"
            with socket.socket() as listener:
                listener.bind(("127.0.0.1", 0))
                port = listener.getsockname()[1]
            with log_file.open("wb") as output:
                process = subprocess.Popen(
                    [sys.executable, str(fixture_script), "--port", str(port), "--ready-file", str(ready_file)],
                    stdout=output,
                    stderr=subprocess.STDOUT,
                )
                try:
                    deadline = time.monotonic() + 5
                    while time.monotonic() < deadline and not ready_file.exists():
                        if process.poll() is not None:
                            self.fail(f"fixture exited before readiness: {process.returncode}")
                        time.sleep(0.02)
                    self.assertTrue(ready_file.exists(), "fixture did not become ready")
                    with urllib.request.urlopen(f"http://127.0.0.1:{port}/vpn-check", timeout=2) as response:
                        self.assertEqual(response.read(), b"vpn-fixture-ok")
                    request = urllib.request.Request(
                        f"http://127.0.0.1:{port}/vpn-check",
                        headers={"X-Arena-Probe-Id": "private-test-request-id"},
                    )
                    with urllib.request.urlopen(request, timeout=2) as response:
                        self.assertEqual(response.read(), b"vpn-fixture-ok")
                finally:
                    process.terminate()
                    process.wait(timeout=5)
            log = log_file.read_text(encoding="utf-8")
            self.assertIn("source=host-loopback", log)
            self.assertIn("probe=no-probe-id", log)
            self.assertIn("probe=test-uid-probe", log)
            self.assertIn('GET /vpn-check HTTP/1.1', log)
            self.assertNotIn("private-test-request-id", log)

    def _repo_pair(self, root: Path) -> tuple[Path, Path, str]:
        remote = root / "remote.git"
        git(root, "init", "--bare", str(remote))
        seed = root / "seed"
        seed.mkdir()
        git(seed, "init", "-b", "arena/test-log-publish")
        git(seed, "config", "user.name", "Test Author")
        git(seed, "config", "user.email", "test@example.invalid")
        (seed / "README.md").write_text("source baseline\n", encoding="utf-8")
        (seed / "docs.md").write_text("baseline documentation\n", encoding="utf-8")
        attributes = Path(__file__).resolve().parents[4] / ".gitattributes"
        (seed / ".gitattributes").write_bytes(attributes.read_bytes())
        git(seed, "add", "README.md", "docs.md", ".gitattributes")
        git(seed, "commit", "-m", "source baseline")
        git(seed, "remote", "add", "origin", str(remote))
        git(seed, "push", "-u", "origin", "HEAD:refs/heads/arena/test-log-publish")
        checkout = root / "checkout"
        git(root, "clone", "--branch", "arena/test-log-publish", str(remote), str(checkout))
        git(checkout, "config", "user.name", "Test Author")
        git(checkout, "config", "user.email", "test@example.invalid")
        return checkout, remote, "arena/test-log-publish"

    def test_pushes_changed_logs_only_and_redacts_secrets(self):
        with tempfile.TemporaryDirectory() as temporary:
            temp = Path(temporary)
            checkout, remote, branch = self._repo_pair(temp)
            fixture = checkout / "artifacts" / "vpn-acceptance-mutations" / "vpn-http-fixture.log"
            fixture.parent.mkdir(parents=True)
            fixture.write_text("old run should not be copied\n", encoding="utf-8")
            before = publisher.snapshot_log_inputs(checkout)

            fixture.write_text(
                'GET https://fixture.invalid/vpn-check?token=private HTTP/1.1\n'
                'Authorization: Bearer very-secret\n'
                'api_key=top-secret\n'
                'GITHUB_TOKEN=ghp-private-token\n'
                'ANDROID_RELEASE_KEY_PASSWORD="signing-password"\n'
                'refresh_token: refresh-private\n'
                'json credentials: {"github_token": "json-private", "password":"json-password"}\n',
                encoding="utf-8",
            )
            staged = checkout / "unrelated-source.txt"
            staged.write_text("must stay staged and uncommitted\n", encoding="utf-8")
            git(checkout, "add", "unrelated-source.txt")

            bundle_rel = publisher.publish_run_logs(
                root=checkout,
                before=before,
                started_at=datetime.now(timezone.utc),
                test_exit_code=1,
                command=["python", "run_vpn_acceptance_mutations.py", "--password", "manifest-private"],
            )

            self.assertEqual(git(checkout, "rev-parse", "--abbrev-ref", "HEAD"), branch)
            pushed = git(remote, "rev-parse", f"refs/heads/{branch}")
            self.assertNotEqual(pushed, git(checkout, "rev-parse", "HEAD"))
            self.assertEqual(git(checkout, "status", "--short").splitlines()[0][:2], "A ")
            pushed_tree = git(remote, "ls-tree", "-r", "--name-only", f"refs/heads/{branch}").splitlines()
            self.assertNotIn("unrelated-source.txt", pushed_tree)
            changed_paths = git(remote, "diff-tree", "--no-commit-id", "--name-only", "-r", pushed).splitlines()
            self.assertIn(f"{bundle_rel.as_posix()}/run-manifest.json", changed_paths)
            self.assertTrue(all(path.startswith(bundle_rel.as_posix() + "/") for path in changed_paths))
            self.assertNotIn("unrelated-source.txt", changed_paths)
            self.assertIn("unrelated-source.txt", git(checkout, "diff", "--cached", "--name-only").splitlines())

            copied = checkout / bundle_rel / fixture.relative_to(checkout)
            text = copied.read_text(encoding="utf-8")
            self.assertIn("https://fixture.invalid/vpn-check?[REDACTED]", text)
            self.assertNotIn("private", text)
            self.assertNotIn("very-secret", text)
            self.assertNotIn("top-secret", text)
            self.assertNotIn("ghp-private-token", text)
            self.assertNotIn("signing-password", text)
            self.assertNotIn("refresh-private", text)
            self.assertNotIn("json-private", text)
            self.assertNotIn("json-password", text)
            self.assertIn('"github_token": "[REDACTED]"', text)
            self.assertIn('"password":"[REDACTED]"', text)
            self.assertGreaterEqual(text.count("[REDACTED]"), 7)
            manifest = (checkout / bundle_rel / "run-manifest.json").read_text(encoding="utf-8")
            self.assertIn('"result": "FAIL_OR_INTERRUPTED"', manifest)
            self.assertIn('"test_exit_code": 1', manifest)
            self.assertNotIn("manifest-private", manifest)
            self.assertIn('"--password",\n    "[REDACTED]"', manifest)

    def _advance_remote_source(self, temporary: Path, remote: Path, branch: str) -> str:
        writer = temporary / "remote-writer"
        git(temporary, "clone", "--branch", branch, str(remote), str(writer))
        git(writer, "config", "user.name", "Remote Author")
        git(writer, "config", "user.email", "remote@example.invalid")
        (writer / "README.md").write_text("remote source update\n", encoding="utf-8")
        git(writer, "add", "README.md")
        git(writer, "commit", "-m", "advance source on remote")
        git(writer, "push", "origin", f"HEAD:refs/heads/{branch}")
        return git(writer, "rev-parse", "HEAD")

    def test_pushes_logs_after_remote_source_update_and_tracks_bundle_locally(self):
        with tempfile.TemporaryDirectory() as temporary:
            temp = Path(temporary)
            checkout, remote, branch = self._repo_pair(temp)
            tested_commit = git(checkout, "rev-parse", "HEAD")
            remote_source_commit = self._advance_remote_source(temp, remote, branch)
            before = publisher.snapshot_log_inputs(checkout)
            output = checkout / "artifacts" / "suite" / "result.xml"
            output.parent.mkdir(parents=True)
            output.write_text("<testsuite tests=\"1\" failures=\"0\"/>\n", encoding="utf-8")

            bundle_rel = publisher.publish_run_logs(
                root=checkout,
                before=before,
                started_at=datetime.now(timezone.utc),
                test_exit_code=1,
                command=["gradlew", ":app:testDebugUnitTest"],
            )

            manifest = json.loads((checkout / bundle_rel / "run-manifest.json").read_text(encoding="utf-8"))
            self.assertEqual(manifest["source_commit"], tested_commit[:12])
            remote_head = git(remote, "rev-parse", f"refs/heads/{branch}")
            self.assertEqual(git(checkout, "rev-parse", "HEAD"), remote_head)
            self.assertEqual(git(remote, "show", "-s", "--format=%P", remote_head), remote_source_commit)
            self.assertEqual((checkout / "README.md").read_text(encoding="utf-8"), "remote source update\n")
            committed_bundle = git(remote, "diff-tree", "--no-commit-id", "--name-only", "-r", remote_head).splitlines()
            self.assertTrue(committed_bundle)
            self.assertTrue(all(path.startswith(bundle_rel.as_posix() + "/") for path in committed_bundle))
            manifest_path = f"{bundle_rel.as_posix()}/run-manifest.json"
            self.assertIn(manifest_path, git(checkout, "ls-files", "--cached").splitlines())
            self.assertNotIn(f"?? {manifest_path}", git(checkout, "status", "--short", "--untracked-files=all"))

    def test_remote_push_race_rebuilds_log_commit_on_new_remote_head(self):
        with tempfile.TemporaryDirectory() as temporary:
            temp = Path(temporary)
            checkout, remote, branch = self._repo_pair(temp)
            writer = temp / "racing-writer"
            git(temp, "clone", "--branch", branch, str(remote), str(writer))
            git(writer, "config", "user.name", "Race Author")
            git(writer, "config", "user.email", "race@example.invalid")
            original_head = git(checkout, "rev-parse", "HEAD")
            before = publisher.snapshot_log_inputs(checkout)
            output = checkout / "artifacts" / "suite" / "result.xml"
            output.parent.mkdir(parents=True)
            output.write_text("<testsuite tests=\"1\" failures=\"0\"/>\n", encoding="utf-8")
            real_git = publisher._git
            race_commit: str | None = None

            def race_before_first_push(root: Path, *args: str, check: bool = True):
                nonlocal race_commit
                if args and args[0] == "push" and race_commit is None:
                    (writer / "docs.md").write_text("concurrent remote documentation\n", encoding="utf-8")
                    git(writer, "add", "docs.md")
                    git(writer, "commit", "-m", "concurrent documentation update")
                    git(writer, "push", "origin", f"HEAD:refs/heads/{branch}")
                    race_commit = git(writer, "rev-parse", "HEAD")
                return real_git(root, *args, check=check)

            with patch.object(publisher, "_git", side_effect=race_before_first_push):
                bundle_rel = publisher.publish_run_logs(
                    root=checkout,
                    before=before,
                    started_at=datetime.now(timezone.utc),
                    test_exit_code=1,
                )

            self.assertIsNotNone(race_commit)
            remote_head = git(remote, "rev-parse", f"refs/heads/{branch}")
            self.assertEqual(git(checkout, "rev-parse", "HEAD"), remote_head)
            self.assertEqual(git(remote, "show", "-s", "--format=%P", remote_head), race_commit)
            changes = git(remote, "diff-tree", "--no-commit-id", "--name-only", "-r", remote_head).splitlines()
            self.assertTrue(changes)
            self.assertTrue(all(path.startswith(bundle_rel.as_posix() + "/") for path in changes))

    def test_remote_advance_and_tracked_local_edits_do_not_block_log_only_push(self):
        with tempfile.TemporaryDirectory() as temporary:
            temp = Path(temporary)
            checkout, remote, branch = self._repo_pair(temp)
            remote_source_commit = self._advance_remote_source(temp, remote, branch)
            original_head = git(checkout, "rev-parse", "HEAD")
            (checkout / "README.md").write_text("local uncommitted documentation edit\n", encoding="utf-8")
            (checkout / "docs.md").write_text("staged documentation edit\n", encoding="utf-8")
            git(checkout, "add", "docs.md")
            before = publisher.snapshot_log_inputs(checkout)
            source_provenance = publisher.snapshot_source_provenance(checkout)
            output = checkout / "artifacts" / "suite" / "result.xml"
            output.parent.mkdir(parents=True)
            output.write_text("<testsuite tests=\"1\" failures=\"0\"/>\n", encoding="utf-8")

            bundle_rel = publisher.publish_run_logs(
                root=checkout,
                before=before,
                started_at=datetime.now(timezone.utc),
                test_exit_code=1,
                command=["gradlew", ":app:testDebugUnitTest"],
                source_provenance=source_provenance,
            )

            manifest = json.loads((checkout / bundle_rel / "run-manifest.json").read_text(encoding="utf-8"))
            provenance = manifest["source_provenance"]
            self.assertEqual(provenance["source_commit"], original_head)
            self.assertEqual(provenance["source_branch"], branch)
            self.assertFalse(provenance["source_tree_clean"])
            self.assertRegex(provenance["tracked_diff_sha256"], r"^[0-9a-f]{64}$")
            self.assertRegex(provenance["source_tree_fingerprint_sha256"], r"^[0-9a-f]{64}$")

            self.assertEqual(git(checkout, "rev-parse", "HEAD"), original_head)
            self.assertEqual((checkout / "README.md").read_text(encoding="utf-8"), "local uncommitted documentation edit\n")
            self.assertEqual((checkout / "docs.md").read_text(encoding="utf-8"), "staged documentation edit\n")
            status = git(checkout, "status", "--short", "--untracked-files=all")
            self.assertIn("M README.md", status)
            self.assertIn("M  docs.md", status)
            self.assertIn(f"?? {bundle_rel.as_posix()}/run-manifest.json", status)
            remote_head = git(remote, "rev-parse", f"refs/heads/{branch}")
            self.assertEqual(git(remote, "show", "-s", "--format=%P", remote_head), remote_source_commit)
            changed = git(remote, "diff-tree", "--no-commit-id", "--name-only", "-r", remote_head).splitlines()
            self.assertTrue(changed)
            self.assertTrue(all(path.startswith(bundle_rel.as_posix() + "/") for path in changed))
            self.assertEqual(git(remote, "show", f"{remote_head}:docs.md"), "baseline documentation")
            self.assertEqual(git(remote, "show", f"{remote_head}:README.md"), "remote source update")

    def test_remote_log_commit_does_not_replay_local_commits_or_source_changes(self):
        with tempfile.TemporaryDirectory() as temporary:
            temp = Path(temporary)
            checkout, remote, branch = self._repo_pair(temp)
            previous_bundle = checkout / publisher.BUNDLE_ROOT / "20261129T000000Z-previous"
            previous_bundle.mkdir(parents=True)
            (previous_bundle / "run-manifest.json").write_text("{}\n", encoding="utf-8")
            git(checkout, "add", previous_bundle.relative_to(checkout).as_posix())
            git(checkout, "commit", "-m", "manually saved test bundle")
            previous_log_commit = git(checkout, "rev-parse", "HEAD")
            remote_source_commit = self._advance_remote_source(temp, remote, branch)

            before = publisher.snapshot_log_inputs(checkout)
            output = checkout / "artifacts" / "suite" / "result.xml"
            output.parent.mkdir(parents=True)
            output.write_text("<testsuite tests=\"1\" failures=\"0\"/>\n", encoding="utf-8")
            bundle_rel = publisher.publish_run_logs(
                root=checkout,
                before=before,
                started_at=datetime.now(timezone.utc),
                test_exit_code=1,
                command=["gradlew", ":app:testDebugUnitTest"],
            )

            remote_head = git(remote, "rev-parse", f"refs/heads/{branch}")
            self.assertEqual(git(remote, "show", "-s", "--format=%P", remote_head), remote_source_commit)
            self.assertIn("manually saved test bundle", git(checkout, "log", "--format=%s", "--all"))
            remote_changes = git(remote, "diff-tree", "--no-commit-id", "--name-only", "-r", remote_head).splitlines()
            self.assertTrue(remote_changes)
            self.assertTrue(all(path.startswith(bundle_rel.as_posix() + "/") for path in remote_changes))
            self.assertNotIn(previous_bundle.relative_to(checkout).as_posix() + "/run-manifest.json", git(remote, "ls-tree", "-r", "--name-only", remote_head).splitlines())
            self.assertTrue((checkout / bundle_rel / "run-manifest.json").is_file())

    def test_private_index_force_adds_ignored_windows_long_paths_and_manifest_inventory(self):
        with tempfile.TemporaryDirectory() as temporary:
            temp = Path(temporary)
            checkout, remote, branch = self._repo_pair(temp)
            (checkout / ".gitignore").write_text("**/build/\n", encoding="utf-8")
            fixture = checkout / "artifacts" / "vpn-acceptance-mutations" / "vpn-http-fixture.log"
            raw_log = (
                checkout / "app" / "build" / "outputs" / "androidTest-results" / "connected"
                / "debug" / "i02-api37(AVD) - 17"
                / "logcat-dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest-"
                "startHevVpnExcludeTelegramAndRelayAndRevoke.txt"
            )
            fixture.parent.mkdir(parents=True)
            raw_log.parent.mkdir(parents=True)
            before = publisher.snapshot_log_inputs(checkout)
            fixture.write_text("probe=test-uid-probe GET /vpn-check 200\n", encoding="utf-8")
            raw_log.write_text("raw Android probe socket diagnostics\n", encoding="utf-8")

            real_index_git = publisher._git_with_index
            longpaths_add_seen = False

            def require_longpaths_for_bundle_add(root: Path, index_path: Path, *args: str):
                nonlocal longpaths_add_seen
                if "add" in args:
                    add_index = args.index("add")
                    self.assertIn("core.longpaths=true", args[:add_index])
                    longpaths_add_seen = True
                return real_index_git(root, index_path, *args)

            with patch.object(publisher, "_git_with_index", side_effect=require_longpaths_for_bundle_add):
                bundle_rel = publisher.publish_run_logs(
                    root=checkout,
                    before=before,
                    started_at=datetime.now(timezone.utc),
                    test_exit_code=1,
                )
            self.assertTrue(longpaths_add_seen, "long-path staging mode was not applied")
            manifest = json.loads((checkout / bundle_rel / "run-manifest.json").read_text(encoding="utf-8"))
            expected = {
                f"{bundle_rel.as_posix()}/run-manifest.json",
                *(f"{bundle_rel.as_posix()}/{entry['path']}" for entry in manifest["files"]),
            }
            committed = set(git(remote, "ls-tree", "-r", "--name-only", f"refs/heads/{branch}").splitlines())
            self.assertTrue(expected.issubset(committed))
            self.assertIn(f"{bundle_rel.as_posix()}/{raw_log.relative_to(checkout).as_posix()}", committed)
            self.assertEqual(len(manifest["files"]), 2)

    def test_existing_bundle_hash_mismatch_fails_closed_before_git_operations(self):
        with tempfile.TemporaryDirectory() as temporary:
            temp = Path(temporary)
            checkout, _remote, _branch = self._repo_pair(temp)
            fixture = checkout / "artifacts" / "vpn-acceptance-mutations" / "vpn-http-fixture.log"
            fixture.parent.mkdir(parents=True)
            before = publisher.snapshot_log_inputs(checkout)
            fixture.write_text("original fixture output\n", encoding="utf-8")
            bundle_rel = publisher.publish_run_logs(
                root=checkout,
                before=before,
                started_at=datetime.now(timezone.utc),
                test_exit_code=1,
                push=False,
            )
            bundled = checkout / bundle_rel / fixture.relative_to(checkout)
            bundled.write_text("tampered after manifest creation\n", encoding="utf-8")

            with self.assertRaisesRegex(publisher.LogPublicationError, "size/hash mismatch"):
                publisher.publish_existing_bundle(checkout, checkout / bundle_rel)
            self.assertEqual(git(checkout, "rev-parse", "HEAD"), git(checkout, "rev-parse", "origin/arena/test-log-publish"))

    def test_existing_bundle_repairs_legacy_ignored_files_without_new_run(self):
        with tempfile.TemporaryDirectory() as temporary:
            temp = Path(temporary)
            checkout, remote, branch = self._repo_pair(temp)
            (checkout / ".gitignore").write_text("**/build/\n", encoding="utf-8")
            fixture = checkout / "artifacts" / "vpn-acceptance-mutations" / "vpn-http-fixture.log"
            raw_log = checkout / "app" / "build" / "outputs" / "androidTest-results" / "connected" / "probe-log.txt"
            fixture.parent.mkdir(parents=True)
            raw_log.parent.mkdir(parents=True)
            before = publisher.snapshot_log_inputs(checkout)
            fixture.write_text("fixture marker\n", encoding="utf-8")
            raw_log.write_text("retained ignored diagnostic\n", encoding="utf-8")
            bundle_rel = publisher.publish_run_logs(
                root=checkout,
                before=before,
                started_at=datetime.now(timezone.utc),
                test_exit_code=1,
                push=False,
            )
            bundle_arg = bundle_rel.as_posix()
            git(checkout, "add", "--", bundle_arg)
            git(
                checkout,
                "-c", "user.name=Test Author",
                "-c", "user.email=test@example.invalid",
                "commit", "--only", "-m", "test logs: legacy incomplete bundle [skip ci]", "--", bundle_arg,
            )
            git(checkout, "push", "origin", f"HEAD:refs/heads/{branch}")
            self.assertNotIn(
                f"{bundle_arg}/{raw_log.relative_to(checkout).as_posix()}",
                git(remote, "ls-tree", "-r", "--name-only", f"refs/heads/{branch}").splitlines(),
            )

            local_head = git(checkout, "rev-parse", "HEAD")
            publisher.publish_existing_bundle(checkout, checkout / bundle_rel)
            committed = set(git(remote, "ls-tree", "-r", "--name-only", f"refs/heads/{branch}").splitlines())
            self.assertIn(f"{bundle_arg}/{raw_log.relative_to(checkout).as_posix()}", committed)
            remote_head = git(remote, "rev-parse", f"refs/heads/{branch}")
            self.assertEqual(git(checkout, "rev-parse", "HEAD"), remote_head)
            self.assertNotEqual(local_head, remote_head)
            self.assertIn(
                f"{bundle_arg}/run-manifest.json",
                git(checkout, "ls-files", "--cached").splitlines(),
            )

    def test_existing_bundle_retries_push_after_network_failure_without_new_run(self):
        with tempfile.TemporaryDirectory() as temporary:
            temp = Path(temporary)
            checkout, remote, branch = self._repo_pair(temp)
            fixture = checkout / "artifacts" / "vpn-acceptance-mutations" / "vpn-http-fixture.log"
            fixture.parent.mkdir(parents=True)
            before = publisher.snapshot_log_inputs(checkout)
            fixture.write_text("fixture from this failed run\n", encoding="utf-8")
            real_git = publisher._git
            push_failed = False

            def fail_first_push(root: Path, *args: str, check: bool = True):
                nonlocal push_failed
                if args and args[0] == "push" and not push_failed:
                    push_failed = True
                    raise publisher.LogPublicationError("synthetic offline push")
                return real_git(root, *args, check=check)

            with patch.object(publisher, "_git", side_effect=fail_first_push):
                with self.assertRaisesRegex(publisher.LogPublicationError, "could not be pushed"):
                    publisher.publish_run_logs(
                        root=checkout,
                        before=before,
                        started_at=datetime.now(timezone.utc),
                        test_exit_code=1,
                    )

            bundle = next((checkout / publisher.BUNDLE_ROOT).iterdir())
            local_head = git(checkout, "rev-parse", "HEAD")
            self.assertEqual(git(remote, "rev-parse", f"refs/heads/{branch}"), local_head)
            publisher.publish_existing_bundle(checkout, bundle)
            remote_head = git(remote, "rev-parse", f"refs/heads/{branch}")
            self.assertEqual(git(checkout, "rev-parse", "HEAD"), remote_head)
            self.assertNotEqual(local_head, remote_head)
            self.assertIn(
                f"{bundle.relative_to(checkout).as_posix()}/run-manifest.json",
                git(remote, "ls-tree", "-r", "--name-only", remote_head).splitlines(),
            )

    def test_discovers_and_pushes_outputs_for_new_suites_modules_and_unknown_formats(self):
        with tempfile.TemporaryDirectory() as temporary:
            temp = Path(temporary)
            checkout, remote, branch = self._repo_pair(temp)
            source_fixture = checkout / "new-module" / "src" / "test" / "fixtures.json"
            source_fixture.parent.mkdir(parents=True)
            source_fixture.write_text('{"fixture": true}\n', encoding="utf-8")
            before = publisher.snapshot_log_inputs(checkout)
            self.assertNotIn(source_fixture.relative_to(checkout).as_posix(), before)

            outputs = {
                checkout / "artifacts" / "new-suite" / "console.custom": "api_key=artifact-secret\n",
                checkout / "custom-module" / "build" / "test-results" / "newTestSuite" / "results.weird": "password=report-secret\n",
                checkout / "custom-runner" / "logs" / "trace.unknown": "Authorization: Bearer trace-secret\n",
                checkout / "another-suite" / "run.log": "suite log\n",
            }
            for path, content in outputs.items():
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text(content, encoding="utf-8")

            with patch.object(publisher, "_is_ci", return_value=False):
                bundle_rel = publisher.publish_run_logs(
                    root=checkout,
                    before=before,
                    started_at=datetime.now(timezone.utc),
                    test_exit_code=1,
                )
            manifest = json.loads((checkout / bundle_rel / "run-manifest.json").read_text(encoding="utf-8"))
            copied = {entry["path"] for entry in manifest["files"]}
            expected = {path.relative_to(checkout).as_posix() for path in outputs}
            self.assertEqual(copied, expected)
            self.assertNotIn(source_fixture.relative_to(checkout).as_posix(), copied)
            remote_paths = set(git(remote, "ls-tree", "-r", "--name-only", f"refs/heads/{branch}").splitlines())
            pushed_bundle_files = {f"{bundle_rel.as_posix()}/run-manifest.json"}
            pushed_bundle_files.update(f"{bundle_rel.as_posix()}/{path}" for path in expected)
            self.assertTrue(pushed_bundle_files.issubset(remote_paths))
            self.assertNotIn(source_fixture.relative_to(checkout).as_posix(), remote_paths)
            first_output = next(iter(outputs))
            self.assertIn("[REDACTED]", (checkout / bundle_rel / first_output.relative_to(checkout)).read_text(encoding="utf-8"))
            for path in outputs:
                text = (checkout / bundle_rel / path.relative_to(checkout)).read_text(encoding="utf-8")
                self.assertNotRegex(text, r"artifact-secret|report-secret|trace-secret")

    def test_windows_autocrlf_preserves_committed_bundle_hashes(self):
        with tempfile.TemporaryDirectory() as temporary:
            temp = Path(temporary)
            checkout, remote, branch = self._repo_pair(temp)
            git(checkout, "config", "core.autocrlf", "true")
            before = publisher.snapshot_log_inputs(checkout)
            output = checkout / "artifacts" / "new-suite" / "windows-output.log"
            output.parent.mkdir(parents=True)
            output.write_bytes(b"first line\r\napi_key=private-value\r\n")

            with patch.object(publisher, "_is_ci", return_value=False):
                bundle_rel = publisher.publish_run_logs(
                    root=checkout,
                    before=before,
                    started_at=datetime.now(timezone.utc),
                    test_exit_code=1,
                )

            bundle_arg = bundle_rel.as_posix()
            relative = output.relative_to(checkout).as_posix()
            remote_ref = f"refs/remotes/origin/{branch}"
            committed = subprocess.run(
                ["git", "show", f"{remote_ref}:{bundle_arg}/{relative}"],
                cwd=checkout,
                capture_output=True,
                check=True,
            ).stdout
            self.assertEqual(committed, b"first line\r\napi_key=[REDACTED]\r\n")
            manifest = json.loads((checkout / bundle_rel / "run-manifest.json").read_text(encoding="utf-8"))
            entry = next(item for item in manifest["files"] if item["path"] == relative)
            self.assertEqual(entry["size_bytes"], len(committed))
            self.assertEqual(entry["sha256"], hashlib.sha256(committed).hexdigest())

    def test_commit_with_eol_conversion_is_rejected_before_push(self):
        with tempfile.TemporaryDirectory() as temporary:
            temp = Path(temporary)
            checkout, remote, branch = self._repo_pair(temp)
            git(checkout, "config", "core.autocrlf", "true")
            (checkout / ".gitattributes").write_text("", encoding="utf-8")
            before = publisher.snapshot_log_inputs(checkout)
            output = checkout / "artifacts" / "new-suite" / "windows-output.log"
            output.parent.mkdir(parents=True)
            output.write_bytes(b"first line\r\nsecond line\r\n")
            remote_head_before = git(remote, "rev-parse", f"refs/heads/{branch}")

            with patch.object(publisher, "_is_ci", return_value=False):
                with self.assertRaisesRegex(publisher.LogPublicationError, "EOL/filter conversion"):
                    publisher.publish_run_logs(
                        root=checkout,
                        before=before,
                        started_at=datetime.now(timezone.utc),
                        test_exit_code=1,
                    )

            self.assertEqual(git(remote, "rev-parse", f"refs/heads/{branch}"), remote_head_before)

    def test_unreadable_candidate_is_carried_into_fail_closed_collection(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            checkout, _remote, _branch = self._repo_pair(root)
            before = publisher.snapshot_log_inputs(checkout)
            output = checkout / "custom-suite" / "logs" / "unreadable.trace"
            output.parent.mkdir(parents=True)
            output.write_text("candidate output", encoding="utf-8")

            with patch.object(publisher, "_sha256", side_effect=OSError("synthetic read error")):
                changed = publisher._changed_log_inputs(checkout, before)
            self.assertEqual(changed, [output])

    def test_incomplete_log_bundle_is_not_pushed_or_republished(self):
        with tempfile.TemporaryDirectory() as temporary:
            temp = Path(temporary)
            checkout, remote, branch = self._repo_pair(temp)
            output = checkout / "artifacts" / "new-suite" / "large.log"
            output.parent.mkdir(parents=True)
            before = publisher.snapshot_log_inputs(checkout)
            output.write_text("complete log must not be silently truncated\n", encoding="utf-8")
            remote_head_before = git(remote, "rev-parse", f"refs/heads/{branch}")

            with patch.object(publisher, "MAX_FILE_BYTES", 4):
                with self.assertRaisesRegex(publisher.LogPublicationError, "Refusing to publish incomplete"):
                    publisher.publish_run_logs(
                        root=checkout,
                        before=before,
                        started_at=datetime.now(timezone.utc),
                        test_exit_code=1,
                    )

            bundle = next((checkout / publisher.BUNDLE_ROOT).iterdir())
            manifest = json.loads((bundle / "run-manifest.json").read_text(encoding="utf-8"))
            self.assertTrue(manifest["omitted"])
            self.assertEqual(git(remote, "rev-parse", f"refs/heads/{branch}"), remote_head_before)
            with self.assertRaisesRegex(publisher.LogPublicationError, "incomplete run bundle"):
                publisher.publish_existing_bundle(checkout, bundle)

    def test_dry_bundle_excludes_unchanged_old_outputs(self):
        with tempfile.TemporaryDirectory() as temporary:
            temp = Path(temporary)
            checkout, _remote, _branch = self._repo_pair(temp)
            stale = checkout / "artifacts" / "vpn-acceptance-mutations" / "baseline" / "gradle.log"
            stale.parent.mkdir(parents=True)
            stale.write_text("stale failure\n", encoding="utf-8")
            before = publisher.snapshot_log_inputs(checkout)
            started = datetime.now(timezone.utc)

            new_log = checkout / "artifacts" / "vpn-acceptance-mutations" / "baseline" / "TEST-case.xml"
            new_log.write_text("<testsuite tests='1' failures='0'/>\n", encoding="utf-8")
            bundle_rel = publisher.publish_run_logs(
                root=checkout,
                before=before,
                started_at=started,
                test_exit_code=0,
                push=False,
            )

            self.assertFalse((checkout / bundle_rel / stale.relative_to(checkout)).exists())
            self.assertTrue((checkout / bundle_rel / new_log.relative_to(checkout)).is_file())
            self.assertTrue((checkout / bundle_rel / "run-manifest.json").is_file())
            self.assertEqual(git(checkout, "rev-parse", "--abbrev-ref", "HEAD"), "arena/test-log-publish")
            self.assertEqual(git(checkout, "status", "--short").splitlines()[0][0], "?")


    def test_green_run_writes_bundle_but_never_pushes(self):
        with tempfile.TemporaryDirectory() as temporary:
            temp = Path(temporary)
            checkout, remote, branch = self._repo_pair(temp)
            before = publisher.snapshot_log_inputs(checkout)
            output = checkout / "artifacts" / "green-suite" / "ok.log"
            output.parent.mkdir(parents=True)
            output.write_text("all good\n", encoding="utf-8")
            remote_head_before = git(remote, "rev-parse", f"refs/heads/{branch}")

            with patch.object(publisher, "_is_ci", return_value=False):
                bundle_rel = publisher.publish_run_logs(
                    root=checkout,
                    before=before,
                    started_at=datetime.now(timezone.utc),
                    test_exit_code=0,
                )

            self.assertTrue((checkout / bundle_rel / "run-manifest.json").is_file())
            manifest = json.loads((checkout / bundle_rel / "run-manifest.json").read_text(encoding="utf-8"))
            self.assertEqual(manifest["result"], "PASS")
            self.assertEqual(git(remote, "rev-parse", f"refs/heads/{branch}"), remote_head_before)

    def test_publish_existing_skips_pass_bundle_but_keeps_fail_push(self):
        with tempfile.TemporaryDirectory() as temporary:
            temp = Path(temporary)
            checkout, remote, branch = self._repo_pair(temp)
            before = publisher.snapshot_log_inputs(checkout)
            output = checkout / "artifacts" / "suite" / "result.log"
            output.parent.mkdir(parents=True)
            output.write_text("ok\n", encoding="utf-8")
            remote_head_before = git(remote, "rev-parse", f"refs/heads/{branch}")

            pass_bundle = publisher.publish_run_logs(
                root=checkout,
                before=before,
                started_at=datetime.now(timezone.utc),
                test_exit_code=0,
                push=False,
            )
            publisher.publish_existing_bundle(checkout, checkout / pass_bundle)
            self.assertEqual(git(remote, "rev-parse", f"refs/heads/{branch}"), remote_head_before)

            output.write_text("failed run output\n", encoding="utf-8")
            fail_bundle = publisher.publish_run_logs(
                root=checkout,
                before=before,
                started_at=datetime.now(timezone.utc),
                test_exit_code=1,
                push=False,
            )
            publisher.publish_existing_bundle(checkout, checkout / fail_bundle)
            remote_head_after = git(remote, "rev-parse", f"refs/heads/{branch}")
            self.assertNotEqual(remote_head_before, remote_head_after)
            self.assertIn(
                f"{fail_bundle.as_posix()}/run-manifest.json",
                git(remote, "ls-tree", "-r", "--name-only", remote_head_after).splitlines(),
            )


if __name__ == "__main__":
    unittest.main()
