"""End-to-end contract checks for the Android Emulator Runner script adapter."""
from __future__ import annotations

import json
import os
from pathlib import Path
import subprocess
import tempfile
import time
import unittest

ROOT = Path(__file__).resolve().parents[4]
WORKFLOW = ROOT / ".github" / "workflows" / "android-ci.yml"
RUNNER = ROOT / ".github" / "scripts" / "run_android_acceptance.sh"
FOCUSED_SELECTORS = (
    "dev.firstagent.androidbypass.acceptance.AppLaunchAcceptanceTest#mainActivityLaunchesAndShowsProductName",
    "dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest#engineReportsReadyAfterSocksGreetingAndStopReleasesPort",
    "dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest#hevNativeBridgeLoadsPinnedRevisionAndExposesStats",
)
SELECTORS = (
    "dev.firstagent.androidbypass.acceptance.AppLaunchAcceptanceTest#mainActivityLaunchesAndShowsProductName",
    "dev.firstagent.androidbypass.acceptance.DpiProxyAcceptanceTest#startProxyAndCompleteRealSocksRequest",
    "dev.firstagent.androidbypass.acceptance.DpiProxyAcceptanceTest#startProxyWithImportedPresetAndCompleteRealSocksRequest",
    "dev.firstagent.androidbypass.acceptance.DpiConfigAcceptanceTest#rejectMalformedCliLineAndKeepLastGood",
    "dev.firstagent.androidbypass.acceptance.DpiPresetAcceptanceTest#importBoundedCommunityLineAndShowTypedGroups",
    "dev.firstagent.androidbypass.acceptance.DpiPresetAcceptanceTest#importPresetAndNativeDryValidateWithoutStartingListener",
    "dev.firstagent.androidbypass.acceptance.DpiPresetAcceptanceTest#rejectIpSetAndUnknownFlagsWithoutChangingActivePreset",
    "dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest#validateInFreshProcessWithoutBindingListener",
    "dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest#engineReportsReadyAfterSocksGreetingAndStopReleasesPort",
    "dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest#immediateRestartAfterStopWaitsForOneShotProcessExit",
    "dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest#occupiedPortAndStartupCancellationDoNotReportRunning",
    "dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest#invalidNativeArgumentsNeverReportAccepted",
    "dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest#statusQueryAfterEngineTerminalRetainsActualOutcomeAcrossActivityRecreation",
    "dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest#repeatedStopAfterTerminalGetsFreshAcknowledgement",
    "dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest#readyCallbackCannotOverwriteNewerStopState",
    "dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest#hevNativeBridgeLoadsPinnedRevisionAndExposesStats",
    "dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest#repeatedStopAfterTerminalGetsFreshAcknowledgement",
    "dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest#preflightTestPackageUidReachesFixtureWithoutVpn",
    "dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest#startHevVpnWithRoutedProbeStopCascadeAndSystemRevoke",
    "dev.firstagent.androidbypass.acceptance.DpiDataAcceptanceTest#composeDomainsAndRejectUnsupportedEntries",
    "dev.firstagent.androidbypass.acceptance.DpiDataAcceptanceTest#manualConfirmationDoesNotClaimMeasuredConnectivityOrYoutubePlayback",
    "dev.firstagent.androidbypass.acceptance.DpiRecoveryAcceptanceTest#restorePriorStateOnEveryTerminalPath",
    "dev.firstagent.androidbypass.acceptance.DpiRecoveryAcceptanceTest#prepareInterruptedCandidateForProcessDeath",
    "dev.firstagent.androidbypass.acceptance.DpiRecoveryAcceptanceTest#restoreInterruptedCandidateAfterProcessDeath",
    "dev.firstagent.androidbypass.acceptance.DpiRecoveryAcceptanceTest#blockNextCandidateUntilRecoveryCompletes",
    "dev.firstagent.androidbypass.acceptance.DpiRecoveryAcceptanceTest#endActiveCandidateImmediatelyOnTerminalEngineCallback",
    "dev.firstagent.androidbypass.acceptance.DpiRecoveryAcceptanceTest#corruptRecoveryJournalHoldsErrorWithoutMutatingState",
)
PROCESS_DEATH_SELECTORS = (
    "dev.firstagent.androidbypass.acceptance.DpiRecoveryAcceptanceTest#prepareInterruptedCandidateForProcessDeath",
    "dev.firstagent.androidbypass.acceptance.DpiRecoveryAcceptanceTest#restoreInterruptedCandidateAfterProcessDeath",
)


class AndroidAcceptanceRunnerTest(unittest.TestCase):
    def test_workflow_helper_preserves_selectors_logcat_and_exit_status(self):
        workflow = WORKFLOW.read_text(encoding="utf-8")
        runner_block = workflow.split("Run exact Android acceptance selectors", 1)[1].split("- name: Capture emulator and instrumentation failure diagnostics", 1)[0]
        script_lines = [line.strip() for line in runner_block.splitlines() if line.lstrip().startswith("script:")]
        self.assertEqual(script_lines, ["script: bash .github/scripts/run_i02_hev_acceptance.sh"])
        gate_wrapper = (ROOT / ".github" / "scripts" / "run_i02_hev_acceptance.sh").read_text(encoding="utf-8")
        self.assertNotIn("run_hev_smoke_mutations.py", gate_wrapper, "closed STEP-I02-2.0 must not be replayed before active VPN gate")
        self.assertIn("am wait-for-broadcast-idle", gate_wrapper)
        self.assertIn("timeout --signal=TERM --kill-after=10s 120s", gate_wrapper)
        self.assertLess(gate_wrapper.index("am wait-for-broadcast-idle"), gate_wrapper.index("run_vpn_acceptance_mutations.py"))
        self.assertLess(gate_wrapper.index("run_vpn_acceptance_mutations.py"), gate_wrapper.index("run_candidate_data_mutations.py"))
        self.assertLess(gate_wrapper.index("run_candidate_data_mutations.py"), gate_wrapper.index("run_candidate_recovery_mutations.py"))
        self.assertLess(gate_wrapper.index("run_candidate_recovery_mutations.py"), gate_wrapper.index("run_android_acceptance.sh"))
        self.assertIn("--no-publish-logs", gate_wrapper, "the outer full-gate publisher must publish once after all phases")
        full_gate_publisher = (ROOT / ".github" / "scripts" / "run_i02_hev_acceptance.py").read_text(encoding="utf-8")
        self.assertIn("snapshot_log_inputs", full_gate_publisher)
        self.assertIn("publish_run_logs", full_gate_publisher)
        self.assertLess(full_gate_publisher.index("snapshot_log_inputs"), full_gate_publisher.index("_stream_gate(command, env)"))
        self.assertIn("--adb", full_gate_publisher)
        self.assertIn("workflow_dispatch:", workflow)
        self.assertIn("- q29-diagnostic", workflow)
        self.assertIn("android-q29-diagnostic-{0}", workflow)
        self.assertIn("inputs.lane != 'q29-diagnostic'", workflow)
        self.assertIn("JVM gate not selected (Q29 diagnostic)", workflow)
        self.assertIn("Full Android gate not selected (Q29 diagnostic)", workflow)
        self.assertIn("JVM tests, lint, debug APK", workflow)
        self.assertIn("API 35 emulator acceptance", workflow)
        diagnostic_job = workflow.split("  q29-diagnostic:", 1)[1]
        self.assertIn("github.event_name == 'workflow_dispatch' && inputs.lane == 'q29-diagnostic'", diagnostic_job)
        self.assertIn("ANDROID_ACCEPTANCE_PROFILE: q29-diagnostic", diagnostic_job)
        self.assertIn("cores: 2", diagnostic_job)
        full_cores = workflow.split("Run exact Android acceptance selectors", 1)[1].split("pre-emulator-launch-script:", 1)[0]
        self.assertIn("cores: 2", full_cores)
        self.assertNotIn("ram-size:", full_cores,
                         "the 4096M experiment booted but did not resolve SystemUI focus; avoid an unnecessary RAM override")

        helper = RUNNER.read_text(encoding="utf-8")
        self.assertTrue(os.access(RUNNER, os.X_OK), "runner helper must be executable")
        for selector in SELECTORS:
            self.assertIn(selector, helper)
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
        self.assertIn('readonly GRADLE_EXECUTABLE="$REPOSITORY_ROOT/gradlew"', helper)
        self.assertNotIn("command -v gradle", helper)
        self.assertIn('SETUP_ERROR[python]', helper)
        self.assertIn('timeout --signal=TERM --kill-after=30s 25m "$GRADLE_EXECUTABLE"', helper)
        self.assertIn("Android instrumentation phases wall time", helper)
        self.assertIn("host-orchestrated process-recovery selectors", helper)
        self.assertIn('am force-stop io.github.firstagentdev.byezapret', helper)
        self.assertIn('merge_android_test_results.py', helper)
        self.assertNotIn('FULL acceptance gate: all 18 required selectors.', helper)
        self.assertIn("GITHUB_STEP_SUMMARY", helper)
        self.assertIn("dumpsys window", helper)
        self.assertEqual(helper.count('timeout --signal=TERM --kill-after=2s 15s "$ADB_EXECUTABLE"'), 4)
        self.assertIn("capture_resource_pressure_diagnostics", helper)
        for evidence in ("dumpsys activity lastanr", "/proc/pressure/cpu", "/proc/pressure/memory", "/proc/pressure/io", "dumpsys cpuinfo"):
            self.assertIn(evidence, helper)
        for selector in FOCUSED_SELECTORS:
            self.assertIn(selector, helper)
        self.assertIn("NON-GATING", helper)
        self.assertIn("dumpsys activity activities", helper)
        self.assertIn("dumpsys input", helper)

        summarizer = (ROOT / ".github" / "scripts" / "summarize_android_test_results.py").read_text(encoding="utf-8")
        for selector in SELECTORS:
            class_name, method = selector.rsplit("#", 1)
            self.assertIn(f'("{class_name}", "{method}")', summarizer)

        with tempfile.TemporaryDirectory() as temporary:
            sandbox = Path(temporary)
            bin_dir = sandbox / "bin"
            bin_dir.mkdir()
            pid_file = sandbox / "logcat.pid"
            args_file = sandbox / "gradle-args.json"
            adb = bin_dir / "adb"
            adb.write_text(
                "#!/usr/bin/env bash\n"
                "if [[ \" $* \" == *\" wait-for-device \"* ]]; then exit 0; fi\n"
                "if [[ \" $* \" == *\" install -r \"* ]]; then echo Success; exit 0; fi\n"
                "if [[ \" $* \" == *\" shell am instrument \"* ]]; then if [[ \" $* \" == *\"restoreInterruptedCandidateAfterProcessDeath\"* ]]; then test=restoreInterruptedCandidateAfterProcessDeath; else test=prepareInterruptedCandidateForProcessDeath; fi; printf '%s\\n' 'INSTRUMENTATION_STATUS: class=dev.firstagent.androidbypass.acceptance.DpiRecoveryAcceptanceTest' \"INSTRUMENTATION_STATUS: test=$test\" 'INSTRUMENTATION_STATUS_CODE: 1' 'INSTRUMENTATION_STATUS: class=dev.firstagent.androidbypass.acceptance.DpiRecoveryAcceptanceTest' \"INSTRUMENTATION_STATUS: test=$test\" 'INSTRUMENTATION_STATUS_CODE: 0' 'INSTRUMENTATION_CODE: -1'; exit 0; fi\n"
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

            for profile, selected in (("full", SELECTORS), ("q29-diagnostic", FOCUSED_SELECTORS)):
                for gradle_status in (0, 23):
                    with self.subTest(profile=profile, gradle_status=gradle_status):
                        case_name = f"{profile}-{gradle_status}"
                        work = sandbox / f"work-{case_name}"
                        work.mkdir()
                        local_pid_file = sandbox / f"logcat-{case_name}.pid"
                        local_args_file = sandbox / f"gradle-args-{case_name}.json"
                        fake_app_apk = sandbox / f"app-{case_name}.apk"
                        fake_test_apk = sandbox / f"test-{case_name}.apk"
                        fake_app_apk.write_bytes(b"synthetic debug apk")
                        fake_test_apk.write_bytes(b"synthetic androidTest apk")
                        env = os.environ.copy()
                        env.update(
                            {
                                "PATH": f"{bin_dir}{os.pathsep}{env['PATH']}",
                                "JAVA_HOME": str(fake_java_home),
                                "GRADLE_AUTO_LOG_PUBLISH": "0",
                                "ANDROID_LOG_BUNDLE_MANAGED": "1",
                                "ANDROID_SERIAL": "emulator-5554",
                                "ANDROID_ACCEPTANCE_PROFILE": profile,
                                "FAKE_ADB_PID_FILE": str(local_pid_file),
                                "FAKE_GRADLE_ARGS_FILE": str(local_args_file),
                                "FAKE_RESULTS_ROOT": str(ROOT / "app/build/outputs/androidTest-results/connected"),
                                "FAKE_GRADLE_STATUS": str(gradle_status),
                                "ANDROID_ACCEPTANCE_APP_APK": str(fake_app_apk),
                                "ANDROID_ACCEPTANCE_TEST_APK": str(fake_test_apk),
                            }
                        )
                        standard_selectors = [selector for selector in SELECTORS if selector not in PROCESS_DEATH_SELECTORS]
                        phase_selectors = standard_selectors if profile == "full" else list(selected)
                        expected_arguments = [
                            "--no-daemon",
                            ":app:connectedDebugAndroidTest",
                            "-Pandroid.testInstrumentationRunnerArguments.class=" + ",".join(phase_selectors),
                        ]
                        expected_calls = [expected_arguments]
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
                        self.assertEqual(json.loads(local_args_file.read_text(encoding="utf-8")), expected_calls)
                        if profile == "full" and gradle_status == 0:
                            self.assertIn("host force-stopped the target app", completed.stdout)
                            self.assertIn("Merged 27 exact Android testcase result(s)", completed.stdout)
                        if profile == "q29-diagnostic":
                            self.assertIn("NON-GATING", completed.stdout)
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
                        if profile == "q29-diagnostic" or gradle_status != 0:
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
            env["ANDROID_ACCEPTANCE_PROFILE"] = "q29-diagnostic,full"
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
