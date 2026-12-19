from __future__ import annotations

import importlib.util
import os
import re
import shutil
import tempfile
import unittest
from unittest.mock import patch
import urllib.error
import urllib.request
from pathlib import Path
import sys

ROOT = Path(__file__).resolve().parents[4]
SCRIPT = ROOT / ".github" / "scripts" / "run_vpn_acceptance_mutations.py"
spec = importlib.util.spec_from_file_location("run_vpn_acceptance_mutations", SCRIPT)
assert spec and spec.loader
runner = importlib.util.module_from_spec(spec)
sys.modules[spec.name] = runner
spec.loader.exec_module(runner)


def _matching_kotlin_brace(source: str, opening: int) -> int:
    """Find a Kotlin block close while ignoring braces in comments and literals."""
    depth = 0
    index = opening
    state = "code"
    while index < len(source):
        char = source[index]
        following = source[index : index + 2]
        if state == "line-comment":
            if char == "\n":
                state = "code"
        elif state == "block-comment":
            if following == "*/":
                state = "code"
                index += 1
        elif state in ("string", "char"):
            if char == "\\":
                index += 1
            elif (state == "string" and char == '"') or (state == "char" and char == "'"):
                state = "code"
        elif following == "//":
            state = "line-comment"
            index += 1
        elif following == "/*":
            state = "block-comment"
            index += 1
        elif char == '"':
            state = "string"
        elif char == "'":
            state = "char"
        elif char == "{":
            depth += 1
        elif char == "}":
            depth -= 1
            if depth == 0:
                return index
        index += 1
    raise AssertionError("Unclosed Kotlin block in VPN acceptance source")


# Structural pin for the foreground handoff call. Matches the call shape only —
# never its argument values — so the producer-side form (resource reference vs
# literal) may evolve without duplicating the contract text here (SSOT producer).
_HANDOFF_CALL = re.compile(r"launchMainActivity\(device, [^\n]*\)")


def _vpn_scenario_covers_full_interactive_flow(source: str) -> bool:
    method_start = source.find("fun startHevVpnWithRoutedProbeStopCascadeAndSystemRevoke()")
    method_end = source.find("private fun approveSystemVpnConsent(", method_start)
    if method_start < 0 or method_end < 0:
        return False
    method = source[method_start:method_end]
    launch = method.find("ActivityScenario.launch(MainActivity::class.java).use { scenario ->")
    if launch < 0:
        return False
    opening = method.find("{", launch)
    closing = _matching_kotlin_brace(method, opening)
    interactive = []
    for marker in ("onView(", "awaitActivityTextContains(scenario", "scenario"):
        position = method.find(marker)
        while position >= 0:
            interactive.append(position)
            position = method.find(marker, position + len(marker))
    if not interactive or not all(launch < position < closing for position in interactive):
        return False
    last_probe = method.rfind("runTestUidHttpProbe(")
    handoff_match = _HANDOFF_CALL.search(method)
    foreground_handoff = handoff_match.start() if handoff_match else -1
    post_probe_ui = [position for position in interactive if position > last_probe]
    return (
        last_probe >= 0
        and foreground_handoff > last_probe
        and foreground_handoff < closing
        and all(foreground_handoff < position < closing for position in post_probe_ui)
    )


class VpnAcceptanceMutationRunnerTest(unittest.TestCase):
    def setUp(self) -> None:
        self.temp_dir = tempfile.TemporaryDirectory()
        self.root = Path(self.temp_dir.name)
        self.previous_step_summary = os.environ.pop("GITHUB_STEP_SUMMARY", None)
        fixture_script = self.root / runner.FIXTURE_SCRIPT
        fixture_script.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(runner.ROOT / runner.FIXTURE_SCRIPT, fixture_script)
        self.manifest = self.root / runner.MANIFEST
        self.activity = self.root / runner.ACTIVITY
        self.manifest.parent.mkdir(parents=True)
        self.activity.parent.mkdir(parents=True)
        self.manifest.write_bytes(
            b'<manifest>\n'
            + runner.MANIFEST_SERVICE
            + b'</manifest>\n'
        )
        self.activity.write_bytes(
            b'fun startVpnService() {\n'
            + runner.CALLER_EDGE
            + b'\n}\n'
        )
        self.originals = {self.manifest: self.manifest.read_bytes(), self.activity: self.activity.read_bytes()}
        self.bin_dir = self.root / "bin"
        self.bin_dir.mkdir()
        self.gradle = self.bin_dir / "gradle"
        self.adb = self.bin_dir / "adb"
        self._write_fake_gradle()
        self._write_fake_adb()

    def tearDown(self) -> None:
        self.temp_dir.cleanup()
        if self.previous_step_summary is not None:
            os.environ["GITHUB_STEP_SUMMARY"] = self.previous_step_summary

    def test_vpn_ui_and_scenario_assertions_remain_inside_live_activity_scope(self) -> None:
        source = (
            runner.ROOT
            / "app/src/androidTest/java/dev/firstagent/androidbypass/acceptance/DpiVpnAcceptanceTest.kt"
        ).read_text(encoding="utf-8")
        self.assertTrue(_vpn_scenario_covers_full_interactive_flow(source))

    def test_vpn_activity_scope_guard_kills_a_close_before_post_probe_ui_actions(self) -> None:
        source = (
            runner.ROOT
            / "app/src/androidTest/java/dev/firstagent/androidbypass/acceptance/DpiVpnAcceptanceTest.kt"
        ).read_text(encoding="utf-8")
        early_close = "            // The system may background or destroy MainActivity after VPN consent."
        self.assertIn(early_close, source)
        mutant = source.replace(early_close, "        }\n" + early_close, 1)
        self.assertFalse(_vpn_scenario_covers_full_interactive_flow(mutant))

    def test_vpn_foreground_handoff_guard_kills_missing_main_activity_relaunch(self) -> None:
        source = (
            runner.ROOT
            / "app/src/androidTest/java/dev/firstagent/androidbypass/acceptance/DpiVpnAcceptanceTest.kt"
        ).read_text(encoding="utf-8")
        handoff = _HANDOFF_CALL.search(source)
        self.assertIsNotNone(handoff, "the interactive flow must contain the explicit foreground handoff call")
        mutant = source[: handoff.start()] + "// mutation: omit explicit foreground handoff" + source[handoff.end() :]
        self.assertFalse(_vpn_scenario_covers_full_interactive_flow(mutant))

    def test_missing_junit_xml_classifies_android_test_compile_failure_explicitly(self) -> None:
        phase = self.root / "artifacts" / "baseline"
        phase.mkdir(parents=True)
        (phase / "gradle.log").write_text(
            "> Task :app:compileDebugAndroidTestKotlin FAILED\n"
            "e: file:///repo/DpiVpnAcceptanceTest.kt:225: Unresolved reference 'scenario'\n",
            encoding="utf-8",
        )
        with self.assertRaisesRegex(
            runner.MutationVerificationError,
            "androidTest Kotlin compilation failed before JUnit collection.*Unresolved reference",
        ):
            runner._read_case(self.root, phase)

    def test_missing_junit_xml_without_compile_signature_is_not_misclassified(self) -> None:
        phase = self.root / "artifacts" / "baseline"
        phase.mkdir(parents=True)
        (phase / "gradle.log").write_text("Emulator disconnected before tests started\n", encoding="utf-8")
        with self.assertRaisesRegex(
            runner.MutationVerificationError,
            "no JUnit XML; selector collection was not proven.*Emulator disconnected",
        ):
            runner._read_case(self.root, phase)

    def test_vpn_producer_mutation_anchor_matches_repository_manifest_exactly(self) -> None:
        manifest = (runner.ROOT / runner.MANIFEST).read_bytes().replace(b"\r\n", b"\n")
        self.assertEqual(manifest.count(runner.MANIFEST_SERVICE), 1)

    def test_manifest_mutation_anchor_and_replacement_support_windows_crlf(self) -> None:
        original = runner.MANIFEST_SERVICE.replace(b"\n", b"\r\n")
        replacement = b"        <!-- mutation: service removed -->\n"
        self.manifest.write_bytes(original)

        runner._replace_once(self.manifest, original, runner.MANIFEST_SERVICE, replacement)

        expected = original.replace(
            runner.MANIFEST_SERVICE.replace(b"\n", b"\r\n"),
            replacement.replace(b"\n", b"\r\n"),
            1,
        )
        self.assertEqual(self.manifest.read_bytes(), expected)

    def test_default_gradle_command_selects_repo_wrapper_for_each_platform(self) -> None:
        windows_wrapper = self.root / "gradlew.bat"
        windows_wrapper.write_text("@echo off\n", encoding="utf-8")
        self.assertEqual(runner.default_gradle_command(self.root, "nt"), [str(windows_wrapper)])
        windows_wrapper.unlink()

        posix_wrapper = self.root / "gradlew"
        posix_wrapper.write_text("#!/bin/sh\n", encoding="utf-8")
        self.assertEqual(runner.default_gradle_command(self.root, "posix"), [str(posix_wrapper)])
        posix_wrapper.unlink()
        self.assertEqual(runner.default_gradle_command(self.root, "nt"), ["gradle"])

    def test_windows_batch_wrapper_uses_cmd_shell_but_posix_stays_shell_free(self) -> None:
        batch_path = r"C:\repo with spaces\gradlew.bat"
        invocation, use_shell = runner.subprocess_invocation(
            [batch_path, "--no-daemon", ":app:assembleDebug"], "nt"
        )
        self.assertFalse(use_shell)
        self.assertEqual(invocation[:4], ["cmd.exe", "/d", "/c", "call"])
        self.assertEqual(invocation[4], batch_path)

        invocation, use_shell = runner.subprocess_invocation(["./gradlew", ":app:assembleDebug"], "posix")
        self.assertFalse(use_shell)
        self.assertEqual(invocation, ["./gradlew", ":app:assembleDebug"])

    def _write_fake_gradle(self) -> None:
        script = f'''#!/usr/bin/env python3
import os
import sys
from pathlib import Path
root = Path.cwd()
if ":app:clean" in sys.argv:
    raise SystemExit("per-phase Gradle clean defeats the API job prebuild and is forbidden")
from urllib.request import urlopen
try:
    with urlopen("http://127.0.0.1:{runner.FIXTURE_PORT}/vpn-check", timeout=2) as response:
        if response.status != 200 or response.read() != b"vpn-fixture-ok":
            raise SystemExit("VPN fixture returned the wrong preflight response")
except Exception as failure:
    raise SystemExit("VPN HTTP fixture was not active during Android phase: " + str(failure))
selector = next((arg.split("=", 1)[1] for arg in sys.argv if arg.startswith("-Pandroid.testInstrumentationRunnerArguments.class=")), {runner.SELECTOR!r})
class_name, method_name = selector.split("#", 1)
if os.environ.get("VPN_MUTATION_WRONG_SELECTOR") == "1":
    method_name = "wrongTest"
manifest = (root / {str(runner.MANIFEST)!r}).read_bytes()
activity = (root / {str(runner.ACTIVITY)!r}).read_bytes()
if selector == {runner.PREFLIGHT_SELECTOR!r}:
    reason = "test UID fixture preflight failed" if os.environ.get("VPN_MUTATION_PREFLIGHT_FAIL") == "1" else ""
elif {runner.MANIFEST_SERVICE!r} not in manifest:
    reason = "VPN mode must be produced by an app-owned Android VpnService"
elif {runner.CALLER_EDGE!r} not in activity:
    reason = "User consent must establish an Android VPN network"
else:
    reason = ""
if not reason and selector == {runner.SELECTOR!r} and os.environ.get("VPN_MUTATION_BASELINE_FAIL") == "1":
    reason = "RootViewWithoutFocusException: test activity lost window focus"
if not reason and os.environ.get("VPN_MUTATION_SUPPRESS_PROBE_MARKERS") != "1":
    from urllib.error import HTTPError
    from urllib.request import Request, urlopen
    paths = [("/not-vpn-check", 404), ("/vpn-check", 200)]
    for path, expected_status in paths:
        request = Request(f"http://127.0.0.1:{runner.FIXTURE_PORT}{{path}}", headers={{"X-Arena-Probe-Id": "synthetic-probe-id"}})
        try:
            with urlopen(request, timeout=2) as response:
                actual_status, body = response.status, response.read()
        except HTTPError as response:
            actual_status, body = response.code, response.read()
        if actual_status != expected_status or (expected_status == 200 and body != b"vpn-fixture-ok"):
            reason = f"synthetic test UID fixture mismatch: {{path}} status={{actual_status}}"
            break
if reason and os.environ.get("VPN_MUTATION_WRONG_REASON") == "1":
    reason = "unrelated failure"
results = root / {str(runner.RESULTS_DIR)!r} / "debug"
results.mkdir(parents=True, exist_ok=True)
xml = results / "TEST-fake.xml"
if reason:
    xml.write_text(f"<testsuite tests=\\\"1\\\" failures=\\\"1\\\"><testcase classname=\\\"{{class_name}}\\\" name=\\\"{{method_name}}\\\"><failure message=\\\"assertion\\\">" + reason + "</failure></testcase></testsuite>", encoding="utf-8")
    (root / ".vpn-app-installed").write_text("yes", encoding="utf-8")
    raise SystemExit(1)
xml.write_text(f"<testsuite tests=\\\"1\\\" failures=\\\"0\\\"><testcase classname=\\\"{{class_name}}\\\" name=\\\"{{method_name}}\\\" /></testsuite>", encoding="utf-8")
(root / ".vpn-app-installed").write_text("yes", encoding="utf-8")
raise SystemExit(0)
'''
        self.gradle.write_text(script, encoding="utf-8")
        self.gradle.chmod(0o755)

    def _write_fake_adb(self) -> None:
        script = '''#!/usr/bin/env python3
import os
import sys
from pathlib import Path
args = sys.argv[1:]
serial = os.environ.get("ANDROID_SERIAL", "emulator-5554")
if args[:2] != ["-s", serial]:
    raise SystemExit("expected explicit Android serial, got: " + " ".join(args[:2]))
args = args[2:]
marker = Path.cwd() / ".vpn-app-installed"
command_log = Path.cwd() / ".adb-command-log"
with command_log.open("a", encoding="utf-8") as log:
    log.write(" ".join(args) + "\\n")
if args == ["devices", "-l"]:
    print("List of devices attached")
    raise SystemExit(0)
if args == ["get-state"]:
    if os.environ.get("VPN_MUTATION_ADB_UNAVAILABLE") == "1":
        print("fake emulator is unavailable", file=sys.stderr)
        raise SystemExit(1)
    transient = os.environ.get("VPN_MUTATION_ADB_TRANSIENT_OFFLINE") == "1"
    state_marker = Path.cwd() / ".adb-transient-offline-seen"
    if transient and not state_marker.exists():
        state_marker.write_text("seen", encoding="utf-8")
        print("offline")
        raise SystemExit(1)
    print("device")
    raise SystemExit(0)
if args == ["shell", "getprop", "sys.boot_completed"]:
    print("1")
    raise SystemExit(0)
if args and args[0] == "logcat":
    if os.environ.get("VPN_MUTATION_DIAGNOSTICS_FAIL") == "1":
        print("fake logcat unavailable", file=sys.stderr)
        raise SystemExit(1)
    print("11-28 13:48:40.000 ActivityTaskManager: Displayed MainActivity")
    print("11-28 13:48:58.000 ActivityManager: ANR in com.android.systemui")
    print("11-28 13:48:59.000 E VpnTrafficProbe: Fixture probe failed at phase=http-read target=10.0.2.2:18080")
    raise SystemExit(0)
if args[:3] == ["shell", "dumpsys", "activity"] and args[3:] == ["lastanr"]:
    if os.environ.get("VPN_MUTATION_DIAGNOSTICS_FAIL") == "1":
        print("fake lastanr unavailable", file=sys.stderr)
        raise SystemExit(1)
    print("Last ANR: com.android.systemui")
    raise SystemExit(0)
if args[:3] == ["shell", "dumpsys", "window"]:
    if os.environ.get("VPN_MUTATION_DIAGNOSTICS_FAIL") == "1":
        print("fake window dump unavailable", file=sys.stderr)
        raise SystemExit(1)
    print("mCurrentFocus=Window{synthetic SystemUI Application Not Responding}")
    raise SystemExit(0)
if args[:4] == ["shell", "dumpsys", "activity", "activities"]:
    print("mResumedActivity: MainActivity")
    raise SystemExit(0)
if args[:3] == ["shell", "dumpsys", "input"]:
    print("FocusedWindow: SystemUI ANR dialog")
    raise SystemExit(0)
if args[:3] == ["shell", "dumpsys", "connectivity"]:
    print("NetworkAgentInfo{VPN TRANSPORT_VPN routes=0.0.0.0/0, ::/0}")
    raise SystemExit(0)
if args[:2] == ["shell", "ip"] and args[2:] == ["route", "show", "table", "all"]:
    print("default dev tun0 table 100")
    raise SystemExit(0)
if args[:3] == ["shell", "cat", "/proc/pressure/cpu"]:
    print("some avg10=12.00 avg60=8.00 avg300=4.00 total=123")
    raise SystemExit(0)
if args[:3] == ["shell", "cat", "/proc/pressure/memory"]:
    print("some avg10=1.00 avg60=0.50 avg300=0.20 total=456")
    raise SystemExit(0)
if args[:3] == ["shell", "cat", "/proc/pressure/io"]:
    print("some avg10=0.20 avg60=0.10 avg300=0.05 total=789")
    raise SystemExit(0)
if args[:4] == ["shell", "pm", "list", "packages"]:
    if os.environ.get("VPN_MUTATION_PACKAGE_QUERY_TIMEOUT") == "1":
        import time
        time.sleep(2)
    if os.environ.get("VPN_MUTATION_PACKAGE_QUERY_FAILURE") == "1":
        print("fake package manager query failed", file=sys.stderr)
        raise SystemExit(1)
    if marker.exists():
        print("package:io.github.firstagentdev.byezapret")
    if os.environ.get("VPN_MUTATION_PACKAGE_PREFIX_COLLISION") == "1":
        print("package:io.github.firstagentdev.byezapret.debug")
    raise SystemExit(0)
if args[:1] == ["install"]:
    if "-r" not in args:
        raise SystemExit("unexpected fake adb install form: " + " ".join(args))
    marker.write_text("yes", encoding="utf-8")
    print("Success")
    raise SystemExit(0)
if args[:3] == ["shell", "pm", "grant"]:
    if args[3:5] != ["io.github.firstagentdev.byezapret", "android.permission.POST_NOTIFICATIONS"]:
        raise SystemExit("unexpected fake pm grant: " + " ".join(args))
    if not marker.exists():
        print("Unknown package: " + args[3], file=sys.stderr)
        raise SystemExit(1)
    raise SystemExit(0)
if args[:1] == ["uninstall"]:
    marker.unlink(missing_ok=True)
    print("Success")
    raise SystemExit(0)
raise SystemExit("unexpected fake adb command: " + " ".join(args))
'''
        self.adb.write_text(script, encoding="utf-8")
        self.adb.chmod(0o755)

    def _run(self) -> None:
        runner.run_mutation_suite(self.root, [str(self.gradle)], [str(self.adb)])

    def _assert_fixture_stopped(self) -> None:
        with self.assertRaises(urllib.error.URLError):
            urllib.request.urlopen(f"http://127.0.0.1:{runner.FIXTURE_PORT}/vpn-check", timeout=0.5)

    def test_both_vpn_mutations_are_killed_and_sources_restored(self) -> None:
        self._run()

        self.assertEqual(self.originals, {self.manifest: self.manifest.read_bytes(), self.activity: self.activity.read_bytes()})
        self.assertFalse((self.root / ".vpn-app-installed").exists())
        self._assert_fixture_stopped()
        phases = self.root / runner.ARTIFACT_DIR
        self.assertTrue((phases / "test-uid-preflight" / "TEST-fake.xml").exists())
        self.assertTrue((phases / "baseline" / "TEST-fake.xml").exists())
        self.assertTrue((phases / "vpn-producer-removed" / "TEST-fake.xml").exists())
        self.assertTrue((phases / "vpn-start-caller-bypassed" / "TEST-fake.xml").exists())
        self.assertTrue((phases / "restored" / "TEST-fake.xml").exists())
        preflight_gradle = (phases / "test-uid-preflight" / "gradle.log").read_text(encoding="utf-8")
        self.assertIn(runner.PREFLIGHT_SELECTOR, preflight_gradle)
        fixture_log = (phases / "vpn-http-fixture.log").read_text(encoding="utf-8")
        self.assertIn("probe=test-uid-probe", fixture_log)
        self.assertIn('GET /not-vpn-check HTTP/1.1" 404', fixture_log)
        self.assertIn('GET /vpn-check HTTP/1.1" 200', fixture_log)
        for phase in ("baseline", "vpn-producer-removed", "vpn-start-caller-bypassed", "restored"):
            self.assertFalse((phases / phase / "clean.log").exists(), "phase must reuse build outputs after prebuild")

    def test_test_uid_preflight_fails_closed_before_vpn_mutation_oracle(self) -> None:
        previous = os.environ.get("VPN_MUTATION_PREFLIGHT_FAIL")
        os.environ["VPN_MUTATION_PREFLIGHT_FAIL"] = "1"
        try:
            with self.assertRaisesRegex(
                runner.MutationVerificationError,
                "test-UID no-VPN preflight must pass before VPN routing is tested",
            ):
                self._run()
        finally:
            if previous is None:
                os.environ.pop("VPN_MUTATION_PREFLIGHT_FAIL", None)
            else:
                os.environ["VPN_MUTATION_PREFLIGHT_FAIL"] = previous

        phases = self.root / runner.ARTIFACT_DIR
        self.assertTrue((phases / "test-uid-preflight" / "TEST-fake.xml").exists())
        self.assertFalse((phases / "baseline" / "gradle.log").exists())
        self.assertFalse((phases / "vpn-producer-removed").exists())
        self.assertEqual(self.originals, {self.manifest: self.manifest.read_bytes(), self.activity: self.activity.read_bytes()})
        self.assertFalse((self.root / ".vpn-app-installed").exists())
        self._assert_fixture_stopped()

    def test_preflight_requires_android_marker_even_if_junit_passes(self) -> None:
        previous = os.environ.get("VPN_MUTATION_SUPPRESS_PROBE_MARKERS")
        os.environ["VPN_MUTATION_SUPPRESS_PROBE_MARKERS"] = "1"
        try:
            with self.assertRaisesRegex(
                runner.MutationVerificationError,
                "Android test-UID fixture request\\(s\\) were not logged",
            ):
                self._run()
        finally:
            if previous is None:
                os.environ.pop("VPN_MUTATION_SUPPRESS_PROBE_MARKERS", None)
            else:
                os.environ["VPN_MUTATION_SUPPRESS_PROBE_MARKERS"] = previous
        phases = self.root / runner.ARTIFACT_DIR
        self.assertTrue((phases / "test-uid-preflight" / "live-device-failure-diagnostics.txt").is_file())
        self.assertFalse((phases / "baseline" / "gradle.log").exists())
        self.assertEqual(self.originals, {self.manifest: self.manifest.read_bytes(), self.activity: self.activity.read_bytes()})
        self._assert_fixture_stopped()

    def test_unexpected_baseline_failure_captures_live_device_diagnostics(self) -> None:
        previous = os.environ.get("VPN_MUTATION_BASELINE_FAIL")
        os.environ["VPN_MUTATION_BASELINE_FAIL"] = "1"
        try:
            with self.assertRaisesRegex(
                runner.MutationVerificationError,
                "baseline: restored VPN selector must pass; Gradle exit=1, failure=True",
            ):
                self._run()
        finally:
            if previous is None:
                os.environ.pop("VPN_MUTATION_BASELINE_FAIL", None)
            else:
                os.environ["VPN_MUTATION_BASELINE_FAIL"] = previous

        diagnostic = self.root / runner.ARTIFACT_DIR / "baseline" / "live-device-failure-diagnostics.txt"
        text = diagnostic.read_text(encoding="utf-8")
        self.assertIn("ANR in com.android.systemui", text)
        self.assertIn("VpnTrafficProbe", text)
        self.assertIn("phase=http-read", text)
        self.assertIn("Last ANR: com.android.systemui", text)
        self.assertIn("mCurrentFocus=Window{synthetic SystemUI Application Not Responding}", text)
        self.assertIn("FocusedWindow: SystemUI ANR dialog", text)
        self.assertIn("/proc/pressure/cpu", text)
        self.assertIn("/proc/pressure/memory", text)
        self.assertIn("/proc/pressure/io", text)
        commands = (self.root / ".adb-command-log").read_text(encoding="utf-8")
        self.assertIn("dumpsys window", commands)
        self.assertIn("dumpsys activity lastanr", commands)
        self.assertIn("dumpsys connectivity", commands)
        self.assertIn("ip route show table all", commands)
        self.assertIn("TRANSPORT_VPN", text)
        self.assertIn("default dev tun0", text)
        self.assertEqual(self.originals, {self.manifest: self.manifest.read_bytes(), self.activity: self.activity.read_bytes()})
        self.assertFalse((self.root / ".vpn-app-installed").exists())
        self._assert_fixture_stopped()

    def test_live_diagnostics_are_visible_in_job_summary(self) -> None:
        previous_summary = os.environ.get("GITHUB_STEP_SUMMARY")
        previous_baseline = os.environ.get("VPN_MUTATION_BASELINE_FAIL")
        summary_path = self.root / "job-summary.md"
        os.environ["GITHUB_STEP_SUMMARY"] = str(summary_path)
        os.environ["VPN_MUTATION_BASELINE_FAIL"] = "1"
        try:
            with self.assertRaisesRegex(
                runner.MutationVerificationError,
                "baseline: restored VPN selector must pass; Gradle exit=1, failure=True",
            ):
                self._run()
        finally:
            if previous_summary is None:
                os.environ.pop("GITHUB_STEP_SUMMARY", None)
            else:
                os.environ["GITHUB_STEP_SUMMARY"] = previous_summary
            if previous_baseline is None:
                os.environ.pop("VPN_MUTATION_BASELINE_FAIL", None)
            else:
                os.environ["VPN_MUTATION_BASELINE_FAIL"] = previous_baseline

        summary = summary_path.read_text(encoding="utf-8")
        self.assertIn("## VPN baseline live device diagnostics", summary)
        self.assertIn("ANR in com.android.systemui", summary)
        self.assertIn("mCurrentFocus=Window{synthetic SystemUI Application Not Responding}", summary)
        self.assertIn("/proc/pressure/cpu", summary)
        self.assertEqual(self.originals, {self.manifest: self.manifest.read_bytes(), self.activity: self.activity.read_bytes()})
        self.assertFalse((self.root / ".vpn-app-installed").exists())
        self._assert_fixture_stopped()

    def test_job_summary_write_failure_does_not_mask_baseline_failure(self) -> None:
        previous_summary = os.environ.get("GITHUB_STEP_SUMMARY")
        previous_baseline = os.environ.get("VPN_MUTATION_BASELINE_FAIL")
        os.environ["GITHUB_STEP_SUMMARY"] = str(self.root / "missing-parent" / "summary.md")
        os.environ["VPN_MUTATION_BASELINE_FAIL"] = "1"
        try:
            with self.assertRaisesRegex(
                runner.MutationVerificationError,
                "baseline: restored VPN selector must pass; Gradle exit=1, failure=True",
            ):
                self._run()
        finally:
            if previous_summary is None:
                os.environ.pop("GITHUB_STEP_SUMMARY", None)
            else:
                os.environ["GITHUB_STEP_SUMMARY"] = previous_summary
            if previous_baseline is None:
                os.environ.pop("VPN_MUTATION_BASELINE_FAIL", None)
            else:
                os.environ["VPN_MUTATION_BASELINE_FAIL"] = previous_baseline

        diagnostic = self.root / runner.ARTIFACT_DIR / "baseline" / "live-device-failure-diagnostics.txt"
        self.assertTrue(diagnostic.is_file(), "artifact copy should remain even when job summary is unavailable")
        self.assertEqual(self.originals, {self.manifest: self.manifest.read_bytes(), self.activity: self.activity.read_bytes()})
        self.assertFalse((self.root / ".vpn-app-installed").exists())
        self._assert_fixture_stopped()

    def test_unexpected_diagnostic_collector_exception_does_not_mask_baseline_failure(self) -> None:
        previous = os.environ.get("VPN_MUTATION_BASELINE_FAIL")
        os.environ["VPN_MUTATION_BASELINE_FAIL"] = "1"
        try:
            with patch.object(
                runner,
                "_capture_live_device_diagnostics",
                side_effect=RuntimeError("synthetic collector bug"),
            ):
                with self.assertRaisesRegex(
                    runner.MutationVerificationError,
                    "baseline: restored VPN selector must pass; Gradle exit=1, failure=True",
                ):
                    self._run()
        finally:
            if previous is None:
                os.environ.pop("VPN_MUTATION_BASELINE_FAIL", None)
            else:
                os.environ["VPN_MUTATION_BASELINE_FAIL"] = previous

        self.assertEqual(self.originals, {self.manifest: self.manifest.read_bytes(), self.activity: self.activity.read_bytes()})
        self.assertFalse((self.root / ".vpn-app-installed").exists())
        self._assert_fixture_stopped()

    def test_diagnostic_excerpts_are_bounded(self) -> None:
        excerpt = runner._bounded_device_excerpt("command error", "x" * 10_000, limit=100)
        self.assertIn("diagnostic excerpt truncated", excerpt)
        self.assertLessEqual(len(excerpt), 100)

    def test_device_diagnostic_command_failure_does_not_mask_baseline_failure(self) -> None:
        previous_baseline = os.environ.get("VPN_MUTATION_BASELINE_FAIL")
        previous_diagnostics = os.environ.get("VPN_MUTATION_DIAGNOSTICS_FAIL")
        os.environ["VPN_MUTATION_BASELINE_FAIL"] = "1"
        os.environ["VPN_MUTATION_DIAGNOSTICS_FAIL"] = "1"
        try:
            with self.assertRaisesRegex(
                runner.MutationVerificationError,
                "baseline: restored VPN selector must pass; Gradle exit=1, failure=True",
            ):
                self._run()
        finally:
            if previous_baseline is None:
                os.environ.pop("VPN_MUTATION_BASELINE_FAIL", None)
            else:
                os.environ["VPN_MUTATION_BASELINE_FAIL"] = previous_baseline
            if previous_diagnostics is None:
                os.environ.pop("VPN_MUTATION_DIAGNOSTICS_FAIL", None)
            else:
                os.environ["VPN_MUTATION_DIAGNOSTICS_FAIL"] = previous_diagnostics

        diagnostic = self.root / runner.ARTIFACT_DIR / "baseline" / "live-device-failure-diagnostics.txt"
        text = diagnostic.read_text(encoding="utf-8")
        self.assertIn("fake logcat unavailable", text)
        self.assertIn("exit 1", text)
        self.assertEqual(self.originals, {self.manifest: self.manifest.read_bytes(), self.activity: self.activity.read_bytes()})
        self.assertFalse((self.root / ".vpn-app-installed").exists())
        self._assert_fixture_stopped()

    def test_unrelated_failure_does_not_count_as_vpn_edge_kill(self) -> None:
        before_path = os.environ.get("VPN_MUTATION_WRONG_REASON")
        os.environ["VPN_MUTATION_WRONG_REASON"] = "1"
        try:
            with self.assertRaises(runner.MutationVerificationError):
                self._run()
        finally:
            if before_path is None:
                os.environ.pop("VPN_MUTATION_WRONG_REASON", None)
            else:
                os.environ["VPN_MUTATION_WRONG_REASON"] = before_path

        self.assertEqual(self.originals, {self.manifest: self.manifest.read_bytes(), self.activity: self.activity.read_bytes()})
        self.assertFalse((self.root / ".vpn-app-installed").exists())
        self._assert_fixture_stopped()

    def test_fresh_avd_without_target_package_is_a_valid_noop(self) -> None:
        runner._uninstall_app(self.root, [str(self.adb)])

        commands = (self.root / ".adb-command-log").read_text(encoding="utf-8")
        self.assertIn("shell pm list packages io.github.firstagentdev.byezapret", commands)
        self.assertNotIn("uninstall io.github.firstagentdev.byezapret", commands)
        self.assertFalse((self.root / ".vpn-app-installed").exists())

    def test_notification_pregrant_installs_prebuilt_apk_and_grants(self) -> None:
        apk = self.root / "app" / "build" / "outputs" / "apk" / "debug" / "app-debug.apk"
        apk.parent.mkdir(parents=True, exist_ok=True)
        apk.write_bytes(b"fake apk")
        runner._pregrant_notification_permission(self.root, [str(self.adb)])

        commands = (self.root / ".adb-command-log").read_text(encoding="utf-8")
        self.assertIn("install -r", commands)
        self.assertIn(
            "shell pm grant io.github.firstagentdev.byezapret android.permission.POST_NOTIFICATIONS",
            commands,
        )
        self.assertTrue((self.root / ".vpn-app-installed").exists())

    def test_notification_pregrant_is_skipped_without_prebuilt_apk(self) -> None:
        runner._pregrant_notification_permission(self.root, [str(self.adb)])

        log_path = self.root / ".adb-command-log"
        commands = log_path.read_text(encoding="utf-8") if log_path.exists() else ""
        self.assertNotIn("install -r", commands)
        self.assertNotIn("pm grant", commands)

    def test_only_exact_package_match_is_uninstalled(self) -> None:
        previous = os.environ.get("VPN_MUTATION_PACKAGE_PREFIX_COLLISION")
        os.environ["VPN_MUTATION_PACKAGE_PREFIX_COLLISION"] = "1"
        try:
            runner._uninstall_app(self.root, [str(self.adb)])
        finally:
            if previous is None:
                os.environ.pop("VPN_MUTATION_PACKAGE_PREFIX_COLLISION", None)
            else:
                os.environ["VPN_MUTATION_PACKAGE_PREFIX_COLLISION"] = previous

        commands = (self.root / ".adb-command-log").read_text(encoding="utf-8")
        self.assertNotIn("uninstall io.github.firstagentdev.byezapret", commands)

    def test_package_manager_query_failure_is_not_treated_as_absent(self) -> None:
        previous = os.environ.get("VPN_MUTATION_PACKAGE_QUERY_FAILURE")
        os.environ["VPN_MUTATION_PACKAGE_QUERY_FAILURE"] = "1"
        try:
            with self.assertRaisesRegex(runner.MutationVerificationError, "Could not query installed target package"):
                runner._uninstall_app(self.root, [str(self.adb)])
        finally:
            if previous is None:
                os.environ.pop("VPN_MUTATION_PACKAGE_QUERY_FAILURE", None)
            else:
                os.environ["VPN_MUTATION_PACKAGE_QUERY_FAILURE"] = previous

        commands = (self.root / ".adb-command-log").read_text(encoding="utf-8")
        self.assertNotIn("uninstall io.github.firstagentdev.byezapret", commands)

    def test_package_manager_query_timeout_fails_closed(self) -> None:
        previous = os.environ.get("VPN_MUTATION_PACKAGE_QUERY_TIMEOUT")
        os.environ["VPN_MUTATION_PACKAGE_QUERY_TIMEOUT"] = "1"
        try:
            with patch.object(runner, "PACKAGE_QUERY_TIMEOUT_SECONDS", 0.01):
                with self.assertRaisesRegex(runner.MutationVerificationError, "Package Manager package-list command failed"):
                    runner._uninstall_app(self.root, [str(self.adb)])
        finally:
            if previous is None:
                os.environ.pop("VPN_MUTATION_PACKAGE_QUERY_TIMEOUT", None)
            else:
                os.environ["VPN_MUTATION_PACKAGE_QUERY_TIMEOUT"] = previous

        commands = (self.root / ".adb-command-log").read_text(encoding="utf-8")
        self.assertIn("devices -l", commands)

    def test_transient_adb_offline_state_is_bounded_and_recovers(self) -> None:
        previous = os.environ.get("VPN_MUTATION_ADB_TRANSIENT_OFFLINE")
        os.environ["VPN_MUTATION_ADB_TRANSIENT_OFFLINE"] = "1"
        try:
            self._run()
        finally:
            if previous is None:
                os.environ.pop("VPN_MUTATION_ADB_TRANSIENT_OFFLINE", None)
            else:
                os.environ["VPN_MUTATION_ADB_TRANSIENT_OFFLINE"] = previous

        commands = (self.root / ".adb-command-log").read_text(encoding="utf-8")
        self.assertTrue((self.root / ".adb-transient-offline-seen").exists())
        self.assertIn("get-state", commands)
        self.assertEqual(self.originals, {self.manifest: self.manifest.read_bytes(), self.activity: self.activity.read_bytes()})
        self.assertFalse((self.root / ".vpn-app-installed").exists())
        self._assert_fixture_stopped()

    def test_adb_setup_failure_is_preserved_alongside_cleanup_diagnostic(self) -> None:
        previous = os.environ.get("VPN_MUTATION_ADB_UNAVAILABLE")
        os.environ["VPN_MUTATION_ADB_UNAVAILABLE"] = "1"
        try:
            with patch.object(runner, "ADB_READY_TIMEOUT_SECONDS", 0.01):
                with self.assertRaises(runner.MutationVerificationError) as raised:
                    self._run()
        finally:
            if previous is None:
                os.environ.pop("VPN_MUTATION_ADB_UNAVAILABLE", None)
            else:
                os.environ["VPN_MUTATION_ADB_UNAVAILABLE"] = previous

        message = str(raised.exception)
        self.assertIn("primary failure: ADB target did not become ready", message)
        self.assertIn("fake emulator is unavailable", message)
        self.assertIn("adb devices -l exit=0: List of devices attached", message)
        self.assertIn("cleanup/restoration failure", message)
        self.assertEqual(self.originals, {self.manifest: self.manifest.read_bytes(), self.activity: self.activity.read_bytes()})
        self._assert_fixture_stopped()

    def test_missing_or_wrong_collected_case_fails_closed_and_restores_sources(self) -> None:
        previous = os.environ.get("VPN_MUTATION_WRONG_SELECTOR")
        os.environ["VPN_MUTATION_WRONG_SELECTOR"] = "1"
        try:
            with self.assertRaises(runner.MutationVerificationError):
                self._run()
        finally:
            if previous is None:
                os.environ.pop("VPN_MUTATION_WRONG_SELECTOR", None)
            else:
                os.environ["VPN_MUTATION_WRONG_SELECTOR"] = previous
        self.assertEqual(self.originals, {self.manifest: self.manifest.read_bytes(), self.activity: self.activity.read_bytes()})
        self._assert_fixture_stopped()


if __name__ == "__main__":
    unittest.main()
