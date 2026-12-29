"""End-to-end contract checks for the Android Emulator Runner script adapter."""
from __future__ import annotations

import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import time
import unittest

ROOT = Path(__file__).resolve().parents[4]
WORKFLOW = ROOT / ".github" / "workflows" / "android-ci.yml"
RUNNER = ROOT / ".github" / "scripts" / "run_android_acceptance.sh"
sys.path.insert(0, str(ROOT / ".github" / "scripts"))

from android_test_manifest import load_manifest, profile_for  # noqa: E402
import publish_android_test_logs as log_publisher  # noqa: E402

_MANIFEST = load_manifest()
SELECTORS = tuple(entry.selector for entry in profile_for(_MANIFEST, "full").selectors)

DIAGNOSTIC_PROFILE = "focused-diagnostic"
DIAGNOSTIC_SELECTOR_IDS = ("A08", "A15")
FOCUSED_SELECTORS = tuple(_MANIFEST.selectors[sid].selector for sid in DIAGNOSTIC_SELECTOR_IDS)
assert len(FOCUSED_SELECTORS) == len(DIAGNOSTIC_SELECTOR_IDS)


def write_diagnostic_manifest(directory: Path) -> Path:
    """Synthetic manifest: the repo keeps only the gating `full` profile, so the
    runner's non-gating code path is exercised through ANDROID_ACCEPTANCE_MANIFEST."""
    document = json.loads((ROOT / ".github" / "android-acceptance-manifest.json").read_text(encoding="utf-8"))
    document["profiles"][DIAGNOSTIC_PROFILE] = {
        "gating": False,
        "description": "focused diagnostic; not Android acceptance",
        "selector_ids": list(DIAGNOSTIC_SELECTOR_IDS),
    }
    path = directory / "android-acceptance-manifest.json"
    path.write_text(json.dumps(document), encoding="utf-8")
    return path


class AndroidAcceptanceRunnerTest(unittest.TestCase):
    def test_workflow_helper_preserves_selectors_logcat_and_exit_status(self):
        workflow = WORKFLOW.read_text(encoding="utf-8")
        runner_block = workflow.split("Run exact Android acceptance selectors", 1)[1].split("- name: Capture emulator and instrumentation failure diagnostics", 1)[0]
        script_lines = [line.strip() for line in runner_block.splitlines() if line.lstrip().startswith("script:")]
        self.assertEqual(
            script_lines,
            ["script: bash .github/scripts/run_i02_hev_acceptance.sh"],
        )
        gate_wrapper = (ROOT / ".github" / "scripts" / "run_i02_hev_acceptance.sh").read_text(encoding="utf-8")
        self.assertNotIn("run_hev_smoke_mutations.py", gate_wrapper, "closed STEP-I02-2.0 must not be replayed before active VPN gate")
        self.assertIn("am wait-for-broadcast-idle", gate_wrapper)
        self.assertIn("timeout --signal=TERM --kill-after=10s 120s", gate_wrapper)
        self.assertLess(gate_wrapper.index("am wait-for-broadcast-idle"), gate_wrapper.index("run_vpn_acceptance_mutations.py"))
        self.assertLess(gate_wrapper.index("run_vpn_acceptance_mutations.py"), gate_wrapper.index("run_android_acceptance.sh"))
        self.assertIn("--no-publish-logs", gate_wrapper, "the outer full-gate publisher must publish once after all phases")
        full_gate_publisher = (ROOT / ".github" / "scripts" / "run_i02_hev_acceptance.py").read_text(encoding="utf-8")
        self.assertIn("snapshot_log_inputs", full_gate_publisher)
        self.assertIn("publish_run_logs", full_gate_publisher)
        self.assertLess(full_gate_publisher.index("snapshot_log_inputs"), full_gate_publisher.index("_stream_gate(command, env)"))
        self.assertIn("--adb", full_gate_publisher)
        self.assertIn("workflow_dispatch:", workflow)
        # One manual lane only. The separate two-selector diagnostic job always showed
        # up as a skipped line in the Actions UI and duplicated tests that the full
        # profile already runs, so the workflow must never grow it back.
        self.assertNotIn("q29", workflow.lower())
        self.assertNotIn("inputs.lane", workflow)
        self.assertIn("run-name:", workflow)
        self.assertNotIn("inputs.lane == 'q29-diagnostic'", workflow)
        self.assertIn("JVM tests, lint, debug APK", workflow)
        self.assertIn("API 35 emulator acceptance", workflow)
        emulator_job = workflow.split("  emulator-acceptance:", 1)[1].split("  publish-failed-logs:", 1)[0]
        self.assertNotIn("a24-diagnostic", emulator_job, "the A24 lane retired with SLICE-I06-5.3")
        self.assertIn("ANDROID_ACCEPTANCE_PROFILE: full", emulator_job)
        self.assertIn("bash .github/scripts/run_i02_hev_acceptance.sh", emulator_job)
        self.assertIn("if: ${{ github.event_name == 'workflow_dispatch' }}", emulator_job)
        self.assertIn("cores: 2", emulator_job)
        full_cores = workflow.split("Run exact Android acceptance selectors", 1)[1].split("pre-emulator-launch-script:", 1)[0]
        self.assertIn("cores: 2", full_cores)
        self.assertNotIn("ram-size:", full_cores,
                         "the 4096M experiment booted but did not resolve SystemUI focus; avoid an unnecessary RAM override")

        helper = RUNNER.read_text(encoding="utf-8")
        notification_setup = helper.split("prepare_app_notifications() {", 1)[1].split("\n}", 1)[0]
        self.assertLess(notification_setup.index('install -r "$apk"'), notification_setup.index("shell pm grant"))
        self.assertNotIn("|| true", notification_setup, "install/grant failures must not be swallowed")
        phase_body = helper.split("run_gradle_phase() {", 1)[1].split("\ncapture_failure_diagnostics()", 1)[0]
        selector_body = phase_body.split("for selector in", 1)[1].split("local -a reports", 1)[0]
        self.assertLess(
            selector_body.index('prepare_app_notifications "$serial"'),
            selector_body.index('"$GRADLE_EXECUTABLE" :app:connectedDebugAndroidTest'),
            "the target APK must be reinstalled and granted before every isolated Gradle selector",
        )
        self.assertLess(
            selector_body.index("selector_started"),
            selector_body.index('timeout --signal=TERM --kill-after=30s 25m "$GRADLE_EXECUTABLE"'),
            "write the launch event before invoking Gradle so interrupted runs remain distinguishable",
        )
        self.assertTrue(os.access(RUNNER, os.X_OK), "runner helper must be executable")
        self.assertIn(".github/android-acceptance-manifest.json", helper)
        # CT-I04-8.4 added A23; SLICE-I07-23 added A24/A26 — 12 -> 14.
        self.assertEqual(len(SELECTORS), 14)
        self.assertEqual(len(FOCUSED_SELECTORS), 2)
        self.assertIn("logcat -b main -b system -b crash -v brief", helper)
        self.assertIn('trap cleanup EXIT', helper)
        self.assertIn('vpn_http_fixture.py', helper)
        self.assertIn('VPN HTTP fixture did not become ready', helper)
        self.assertIn('curl --fail --silent --show-error --max-time 2', helper)
        self.assertIn('VPN HTTP fixture failed its local host-side GET preflight', helper)
        self.assertIn('http://127.0.0.1:18080/vpn-check', helper)
        self.assertIn('vpn-fixture-ok', helper)
        self.assertIn("summarize_gradle_failure.py", helper)
        self.assertIn("capture_window_focus_diagnostics", helper)
        self.assertIn("capture_emulator_fixture_network_diagnostics", helper)
        self.assertIn("toybox nc -w 3 10.0.2.2 18080", helper)
        self.assertIn('readonly GRADLE_EXECUTABLE="$REPOSITORY_ROOT/scripts/gradle.sh"', helper)
        self.assertNotIn('>> "$GITHUB_ENV"', helper, "runner-local paths must not leak from harness subprocesses to later workflow steps")
        self.assertNotIn("command -v gradle", helper)
        self.assertIn('SETUP_ERROR[python]', helper)
        self.assertIn('timeout --signal=TERM --kill-after=30s 25m "$GRADLE_EXECUTABLE"', helper)
        self.assertIn("Android instrumentation phases wall time", helper)
        self.assertIn('merge_android_test_results.py', helper)
        self.assertNotIn('FULL acceptance gate: all 18 required selectors.', helper)
        self.assertIn("GITHUB_STEP_SUMMARY", helper)
        self.assertIn("dumpsys window", helper)
        self.assertEqual(helper.count('timeout --signal=TERM --kill-after=2s 15s "$ADB_EXECUTABLE"'), 4)
        self.assertIn("capture_resource_pressure_diagnostics", helper)
        for evidence in ("dumpsys activity lastanr", "/proc/pressure/cpu", "/proc/pressure/memory", "/proc/pressure/io", "dumpsys cpuinfo"):
            self.assertIn(evidence, helper)
        self.assertIn("NON-GATING", helper)
        self.assertIn("dumpsys activity activities", helper)
        self.assertIn("dumpsys input", helper)

        summarizer = (ROOT / ".github" / "scripts" / "summarize_android_test_results.py").read_text(encoding="utf-8")
        self.assertIn("from android_test_manifest import load_manifest, profile_for, profile_summary", summarizer)
        self.assertIn("profile_for(load_manifest(), profile)", summarizer)

        with tempfile.TemporaryDirectory() as temporary:
            sandbox = Path(temporary)
            bin_dir = sandbox / "bin"
            bin_dir.mkdir()
            pid_file = sandbox / "logcat.pid"
            args_file = sandbox / "gradle-args.json"
            adb_calls_file = sandbox / "adb-calls.txt"
            adb = bin_dir / "adb"
            adb.write_text(
                "#!/usr/bin/env bash\n"
                "printf '%s\\n' \"$*\" >> \"$FAKE_ADB_CALLS_FILE\"\n"
                "if [[ \" $* \" == *\" wait-for-device \"* ]]; then exit 0; fi\n"
                "if [[ \" $* \" == *\" install -r \"* ]]; then echo Success; exit 0; fi\n"
                "if [[ \" $* \" == *\" devices -l \"* ]]; then printf 'List of devices attached\\nemulator-5554 device product:sdk\\n'; exit 0; fi\n"
                "if [[ \" $* \" == *\" shell dumpsys \"* ]]; then echo 'mCurrentFocus=Window{synthetic}'; exit 0; fi\n"
                "if [[ \" $* \" == *\" shell \"* ]]; then echo 'synthetic emulator shell diagnostic'; exit 0; fi\n"
                "printf 'I/ByedpiValidator: synthetic logcat evidence\\n'\n"
                "printf '%s\\n' \"$$\" > \"$FAKE_ADB_PID_FILE\"\n"
                "exec sleep 60\n",
                encoding="utf-8",
            )
            gradle = bin_dir / "gradle"
            gradle.write_text(
                "#!/usr/bin/env bash\n"
                "python3 -c 'import json,os,sys,xml.etree.ElementTree as ET; from pathlib import Path; "
                "args=sys.argv[1:]; p=Path(os.environ[\"FAKE_GRADLE_ARGS_FILE\"]); calls=json.loads(p.read_text()) if p.exists() else []; calls.append(args); p.write_text(json.dumps(calls)); "
                "adb_calls=Path(os.environ[\"FAKE_ADB_CALLS_FILE\"]).read_text().splitlines(); trace=Path(os.environ[\"FAKE_GRADLE_SETUP_TRACE_FILE\"]); "
                "trace.open(\"a\").write(json.dumps(adb_calls[-2:])+\"\\n\"); "
                "selectors=next(a.split(\"=\",1)[1] for a in args if a.startswith(\"-Pandroid.testInstrumentationRunnerArguments.class=\")).split(\",\"); "
                "status=int(os.environ[\"FAKE_GRADLE_STATUS\"]); root=Path(os.environ[\"FAKE_RESULTS_ROOT\"]); root.mkdir(parents=True,exist_ok=True); "
                "suite=ET.Element(\"testsuite\",tests=str(len(selectors))); "
                "[(lambda c: ET.SubElement(c,\"failure\",message=\"synthetic failure\") if status else None)(ET.SubElement(suite,\"testcase\",classname=s.rsplit(\"#\",1)[0],name=s.rsplit(\"#\",1)[1])) for s in selectors]; "
                "ET.ElementTree(suite).write(root/\"TEST-fake.xml\",encoding=\"utf-8\",xml_declaration=True)' \"$@\"\n"
                "exit \"$FAKE_GRADLE_STATUS\"\n",
                encoding="utf-8",
            )
            adb.chmod(0o755)
            gradle.chmod(0o755)
            fake_java_home = sandbox / "fake-jdk"
            java_bin = fake_java_home / "bin"
            java_bin.mkdir(parents=True)
            java = java_bin / "java"
            java.write_text(
                "#!/usr/bin/env bash\n"
                "while [[ $# -gt 0 && $1 != -jar ]]; do shift; done\n"
                "[[ $# -gt 1 ]] || exit 97\n"
                "shift 2\n"
                f"exec {gradle} \"$@\"\n",
                encoding="utf-8",
            )
            java.chmod(0o755)

            for profile, selected in (
                ("full", SELECTORS),
                (DIAGNOSTIC_PROFILE, FOCUSED_SELECTORS),
            ):
                for gradle_status in (0, 23):
                    with self.subTest(profile=profile, gradle_status=gradle_status):
                        case_name = f"{profile}-{gradle_status}"
                        work = sandbox / f"work-{case_name}"
                        work.mkdir()
                        local_pid_file = sandbox / f"logcat-{case_name}.pid"
                        local_args_file = sandbox / f"gradle-args-{case_name}.json"
                        setup_trace_file = sandbox / f"gradle-setup-trace-{case_name}.jsonl"
                        github_env_file = sandbox / f"github-env-{case_name}.txt"
                        fake_app_apk = sandbox / f"app-{case_name}.apk"
                        fake_test_apk = sandbox / f"test-{case_name}.apk"
                        fake_app_apk.write_bytes(b"synthetic debug apk")
                        fake_test_apk.write_bytes(b"synthetic androidTest apk")
                        env = os.environ.copy()
                        # CI may populate generic Gradle variables; project launcher
                        # must ignore them and stay on the pinned wrapper by default.
                        env["GRADLE_BIN"] = "gradle"
                        env["GRADLE_HOME"] = str(sandbox / "unrelated-global-gradle")
                        env["GRADLE_GITHUB_FALLBACK"] = "0"
                        env.update(
                            {
                                "PATH": f"{bin_dir}{os.pathsep}{env['PATH']}",
                                "JAVA_HOME": str(fake_java_home),
                                "GRADLE_AUTO_LOG_PUBLISH": "0",
                                "ANDROID_LOG_BUNDLE_MANAGED": "1",
                                "ANDROID_SERIAL": "emulator-5554",
                                "ANDROID_ACCEPTANCE_PROFILE": profile,
                                "ANDROID_ACCEPTANCE_MANIFEST": str(
                                    write_diagnostic_manifest(sandbox)
                                ) if profile == DIAGNOSTIC_PROFILE else str(
                                    ROOT / ".github" / "android-acceptance-manifest.json"
                                ),
                                "GITHUB_ENV": str(github_env_file),
                                "FAKE_ADB_PID_FILE": str(local_pid_file),
                                "FAKE_ADB_CALLS_FILE": str(adb_calls_file),
                                "FAKE_GRADLE_SETUP_TRACE_FILE": str(setup_trace_file),
                                "FAKE_GRADLE_ARGS_FILE": str(local_args_file),
                                "FAKE_RESULTS_ROOT": str(ROOT / "app/build/outputs/androidTest-results/connected"),
                                "FAKE_GRADLE_STATUS": str(gradle_status),
                                "ANDROID_ACCEPTANCE_APP_APK": str(fake_app_apk),
                                "ANDROID_ACCEPTANCE_TEST_APK": str(fake_test_apk),
                            }
                        )
                        standard_selectors = list(SELECTORS)
                        phase_selectors = standard_selectors if profile == "full" else list(selected)
                        is_gating = profile == "full"
                        # E487: one connectedDebugAndroidTest invocation per exact
                        # selector. AndroidJUnitRunner executes only the LAST
                        # Class#method entry of a comma-joined class= argument
                        # (GA run 50728863761: a 7-selector CSV collected 1 of 7),
                        # so the runner must never batch selectors into one CSV.
                        expected_calls = [
                            [
                                ":app:connectedDebugAndroidTest",
                                "-Pandroid.testInstrumentationRunnerArguments.class=" + selector,
                            ]
                            for selector in phase_selectors
                        ]
                        completed = subprocess.run(
                            ["bash", str(RUNNER)],
                            cwd=work,
                            env=env,
                            capture_output=True,
                            text=True,
                            timeout=10,
                            check=False,
                        )
                        expected_exit = gradle_status if gradle_status != 0 else 0
                        self.assertEqual(completed.returncode, expected_exit, completed.stdout + completed.stderr)
                        self.assertFalse(github_env_file.exists(), "runner subprocess must not leak its local paths into later workflow steps")
                        self.assertEqual(json.loads(local_args_file.read_text(encoding="utf-8")), expected_calls)
                        attempt_journal = ROOT / "artifacts" / f"android-acceptance-attempts-{profile}.jsonl"
                        self.assertTrue(log_publisher._is_test_output_file(attempt_journal, ROOT))
                        attempt_events = [
                            json.loads(line)
                            for line in attempt_journal.read_text(encoding="utf-8").splitlines()
                        ]
                        self.assertEqual(attempt_events[0]["event"], "run_started")
                        self.assertEqual(attempt_events[0]["expected_selectors"], list(phase_selectors))
                        self.assertEqual(
                            [event["selector"] for event in attempt_events if event["event"] == "selector_started"],
                            list(phase_selectors),
                        )
                        finished_events = [event for event in attempt_events if event["event"] == "selector_finished"]
                        self.assertEqual(len(finished_events), len(phase_selectors))
                        self.assertTrue(all(event["xml_files"] for event in finished_events))
                        self.assertEqual({event["exit_code"] for event in finished_events}, {gradle_status})
                        self.assertEqual(attempt_events[-1]["event"], "run_finished")
                        self.assertEqual(attempt_events[-1]["exit_code"], gradle_status)
                        setup_calls = [
                            json.loads(line)
                            for line in setup_trace_file.read_text(encoding="utf-8").splitlines()
                        ]
                        self.assertEqual(len(setup_calls), len(phase_selectors))
                        for install_and_grant in setup_calls:
                            self.assertIn("install -r", install_and_grant[0])
                            self.assertIn(
                                "shell pm grant io.github.firstagentdev.byezapret android.permission.POST_NOTIFICATIONS",
                                install_and_grant[1],
                            )
                        if profile == "full":
                            self.assertIn(f"GATING API 35 full Android acceptance: exactly {len(SELECTORS)} manifest selector(s)", completed.stdout)
                            if gradle_status == 0:
                                self.assertIn(f"Merged {len(SELECTORS)} exact Android testcase result(s)", completed.stdout)
                        if not is_gating:
                            self.assertIn("NON-GATING focused diagnostic", completed.stdout)
                            self.assertIn("exactly 2 manifest selector(s)", completed.stdout)
                            self.assertIn("not Android acceptance", completed.stdout)
                        else:
                            self.assertNotIn("NON-GATING", completed.stdout)
                        if gradle_status != 0:
                            self.assertIn("VPN HTTP fixture request log", completed.stdout)
                            self.assertIn("::notice title=VPN HTTP fixture request log::", completed.stdout)
                            self.assertIn('GET /vpn-check HTTP/1.1', completed.stdout)
                            self.assertIn("Android activity/window focus snapshot", completed.stdout)
                            self.assertIn("Emulator shell route to fixture host", completed.stdout)
                            self.assertIn("Emulator shell TCP connect to 10.0.2.2:18080", completed.stdout)
                            self.assertIn("::notice title=Emulator fixture network diagnostic::", completed.stdout)
                            self.assertIn("mCurrentFocus=Window{synthetic}", completed.stdout)
                        logcat = work / "artifacts" / "instrumentation-logcat.txt"
                        self.assertIn("synthetic logcat evidence", logcat.read_text(encoding="utf-8"))
                        fixture_log = work / "artifacts" / "vpn-http-fixture.log"
                        self.assertIn("vpn-fixture listening on 0.0.0.0:18080", fixture_log.read_text(encoding="utf-8"))
                        pressure = work / "artifacts" / "emulator-resource-pressure.txt"
                        if not is_gating or gradle_status != 0:
                            pressure_text = pressure.read_text(encoding="utf-8")
                            self.assertIn("dumpsys activity lastanr", pressure_text)
                            self.assertIn("/proc/pressure/cpu", pressure_text)
                            self.assertIn("/proc/pressure/memory", pressure_text)
                            self.assertIn("/proc/pressure/io", pressure_text)
                        else:
                            self.assertFalse(pressure.exists())
                        self.assertFalse((work / "artifacts" / "vpn-http-fixture.ready").exists())

                        pid = int(local_pid_file.read_text(encoding="utf-8").strip())
                        process_survived = True
                        for _ in range(20):
                            try:
                                os.kill(pid, 0)
                            except ProcessLookupError:
                                process_survived = False
                                break
                            time.sleep(0.05)
                        if process_survived:
                            os.kill(pid, 15)
                            self.fail(f"logcat child {pid} survived helper exit; killed leaked child")
    def test_runner_rejects_unsupported_profile_before_running_gradle(self):
        with tempfile.TemporaryDirectory() as temporary:
            env = os.environ.copy()
            env["ANDROID_ACCEPTANCE_PROFILE"] = "focused-diagnostic,full"
            # E365: this negative test intentionally fails the real gate wrapper;
            # without isolation run_test_with_logs publishes and PUSHES a failure
            # log commit mid-discover, racing subsequent developer pushes.
            env["GRADLE_AUTO_LOG_PUBLISH"] = "0"
            env["ANDROID_LOG_BUNDLE_MANAGED"] = "1"
            completed = subprocess.run(
                ["bash", str(RUNNER)],
                cwd=temporary,
                env=env,
                capture_output=True,
                text=True,
                timeout=5,
                check=False,
            )
            self.assertEqual(completed.returncode, 2)
            self.assertIn("Unsupported ANDROID_ACCEPTANCE_PROFILE", completed.stdout)
            self.assertFalse((Path(temporary) / "artifacts").exists())


if __name__ == "__main__":
    unittest.main()
