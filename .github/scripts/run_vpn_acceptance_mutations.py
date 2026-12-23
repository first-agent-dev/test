#!/usr/bin/env python3
"""Run exact API 35 VPN producer/caller-edge mutation checks before full acceptance."""
from __future__ import annotations

import argparse
import os
import re
import shutil
import signal
import subprocess
import sys
import time
import urllib.error
import urllib.request
import xml.etree.ElementTree as ET
from datetime import datetime, timezone
from pathlib import Path
from typing import BinaryIO, Sequence

sys.path.insert(0, str(Path(__file__).resolve().parent))
import android_target_state
import publish_android_test_logs

ROOT = Path(__file__).resolve().parents[2]
MANIFEST = Path("app/src/main/AndroidManifest.xml")
ACTIVITY = Path("app/src/main/kotlin/io/github/firstagentdev/byezapret/MainActivity.kt")
RESULTS_DIR = Path("app/build/outputs/androidTest-results/connected")
ARTIFACT_DIR = Path("artifacts/vpn-acceptance-mutations")
FIXTURE_SCRIPT = Path(".github/scripts/vpn_http_fixture.py")
FIXTURE_PORT = 18080
PACKAGE = "io.github.firstagentdev.byezapret"
SELECTOR_CLASS = "dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest"
SELECTOR_METHOD = "startHevVpnWithRoutedProbeStopCascadeAndSystemRevoke"
SELECTOR = f"{SELECTOR_CLASS}#{SELECTOR_METHOD}"
PREFLIGHT_METHOD = "preflightTestPackageUidReachesFixtureWithoutVpn"
PREFLIGHT_SELECTOR = f"{SELECTOR_CLASS}#{PREFLIGHT_METHOD}"
MANIFEST_SERVICE = b'''        <service
            android:name=".VpnModeService"
            android:exported="true"
            android:permission="android.permission.BIND_VPN_SERVICE"
            android:foregroundServiceType="systemExempted"
            tools:ignore="ForegroundServicePermission">
            <intent-filter>
                <action android:name="android.net.VpnService" />
            </intent-filter>
        </service>
'''
CALLER_EDGE = b"            VpnModeService.start(this, vpnCallback, replaceExistingVpn)"
CALLER_BYPASS = b"            findViewById<TextView>(R.id.vpn_status).setText(R.string.vpn_starting)"


class MutationVerificationError(RuntimeError):
    """A VPN mutation did not produce its exact collected assertion result."""


def _replace_once(path: Path, original: bytes, old: bytes, new: bytes) -> None:
    # Git for Windows may check out XML/Kotlin sources with CRLF even though
    # the Python byte literal has LF. Match either exact newline convention,
    # while leaving every unrelated byte and the file's newline style intact.
    anchors = (old, old.replace(b"\n", b"\r\n")) if b"\n" in old else (old,)
    matches = [(anchor, original.count(anchor)) for anchor in dict.fromkeys(anchors)]
    count = sum(occurrences for _, occurrences in matches)
    if count != 1:
        raise MutationVerificationError(
            f"Expected exactly one VPN mutation anchor in {path}, found {count}"
        )
    anchor = next(anchor for anchor, occurrences in matches if occurrences == 1)
    replacement = new
    if b"\r\n" in anchor:
        replacement = new.replace(b"\r\n", b"\n").replace(b"\n", b"\r\n")
    path.write_bytes(original.replace(anchor, replacement, 1))


def _clear_xml(root: Path) -> None:
    results = root / RESULTS_DIR
    if results.exists():
        for report in results.rglob("TEST-*.xml"):
            report.unlink()


def _fixture_log_offset(root: Path) -> int:
    log_path = root / ARTIFACT_DIR / "vpn-http-fixture.log"
    try:
        return log_path.stat().st_size
    except OSError as exc:
        raise MutationVerificationError(f"VPN fixture log is unavailable before Android phase: {exc}") from exc


def _assert_fixture_requests(
    root: Path,
    phase: str,
    offset: int,
    expected: Sequence[tuple[str, int]],
) -> None:
    """Require Android test-UID probe headers to reach the HTTP handler after phase start."""
    log_path = root / ARTIFACT_DIR / "vpn-http-fixture.log"
    try:
        text = log_path.read_bytes()[offset:].decode("utf-8", errors="replace")
    except OSError as exc:
        raise MutationVerificationError(f"{phase}: could not inspect fixture request evidence: {exc}") from exc
    lines = text.splitlines()
    missing = [
        f"{path} HTTP/1.1 -> {status}"
        for path, status in expected
        if not any(
            "probe=test-uid-probe" in line
            and f'"GET {path} HTTP/1.1" {status} ' in line
            for line in lines
        )
    ]
    if missing:
        raise MutationVerificationError(
            f"{phase}: Android test-UID fixture request(s) were not logged after phase start: {missing}; "
            "a host-loopback preflight alone is not route evidence"
        )


def _start_fixture(root: Path, artifact_root: Path) -> tuple[subprocess.Popen[bytes], BinaryIO, Path]:
    """Run the same deterministic host origin used by full API acceptance during every mutation phase."""
    script = root / FIXTURE_SCRIPT
    if not script.is_file():
        raise MutationVerificationError(f"VPN HTTP fixture is missing: {FIXTURE_SCRIPT}")

    ready_file = artifact_root / "vpn-http-fixture.ready"
    ready_file.unlink(missing_ok=True)
    log_file = artifact_root / "vpn-http-fixture.log"
    log_stream = log_file.open("wb")
    try:
        process = subprocess.Popen(
            [sys.executable, str(script), "--port", str(FIXTURE_PORT), "--ready-file", str(ready_file)],
            cwd=root,
            stdout=log_stream,
            stderr=subprocess.STDOUT,
        )
    except OSError:
        log_stream.close()
        raise

    deadline = time.monotonic() + 10
    try:
        while time.monotonic() < deadline:
            if process.poll() is not None:
                raise MutationVerificationError(
                    f"VPN HTTP fixture exited before becoming ready (exit {process.returncode})"
                )
            if ready_file.is_file():
                with urllib.request.urlopen(f"http://127.0.0.1:{FIXTURE_PORT}/vpn-check", timeout=2) as response:
                    if response.status != 200 or response.read() != b"vpn-fixture-ok":
                        raise MutationVerificationError("VPN HTTP fixture failed its deterministic host preflight")
                print(f"PASS VPN HTTP fixture: host preflight on port {FIXTURE_PORT}")
                return process, log_stream, ready_file
            time.sleep(0.1)
        raise MutationVerificationError("VPN HTTP fixture did not become ready within 10 seconds")
    except BaseException:
        _stop_fixture(process, log_stream, ready_file)
        raise


def _stop_fixture(process: subprocess.Popen[bytes], log_stream: BinaryIO, ready_file: Path) -> None:
    if process.poll() is None:
        process.terminate()
        try:
            process.wait(timeout=5)
        except subprocess.TimeoutExpired:
            process.kill()
            process.wait(timeout=5)
    ready_file.unlink(missing_ok=True)
    log_stream.close()


def _adb_target(adb: Sequence[str]) -> list[str]:
    """Use the same explicit emulator serial selection as the strict Android runner."""
    return [*adb, "-s", os.environ.get("ANDROID_SERIAL", "emulator-5554")]


ADB_READY_TIMEOUT_SECONDS = 30
ADB_COMMAND_TIMEOUT_SECONDS = 10
PACKAGE_QUERY_TIMEOUT_SECONDS = 30
APP_UNINSTALL_TIMEOUT_SECONDS = 60
ADB_POLL_INTERVAL_SECONDS = 0.5
DEVICE_DIAGNOSTIC_TIMEOUT_SECONDS = 8


def default_gradle_command(root: Path, platform: str | None = None) -> list[str]:
    """Prefer the repository-pinned wrapper; fall back to system Gradle for legacy checkouts."""
    current_platform = os.name if platform is None else platform
    wrapper = root / ("gradlew.bat" if current_platform == "nt" else "gradlew")
    if wrapper.is_file():
        return [str(wrapper)]
    return ["gradle"]


def subprocess_invocation(command: Sequence[str], platform: str | None = None) -> tuple[Sequence[str], bool]:
    """Run Windows batch wrappers through cmd.exe while keeping POSIX execution shell-free."""
    current_platform = os.name if platform is None else platform
    if current_platform == "nt" and command and command[0].lower().endswith((".bat", ".cmd")):
        return [os.environ.get("COMSPEC", "cmd.exe"), "/d", "/c", "call", *command], False
    return command, False
DEVICE_DIAGNOSTIC_CHARS_PER_SECTION = 8_000


def _bounded_device_excerpt(
    label: str,
    output: str,
    limit: int = DEVICE_DIAGNOSTIC_CHARS_PER_SECTION,
) -> str:
    """Keep focus/ANR evidence while bounding files and Actions output."""
    lines = output.splitlines()
    marker_by_label = {
        "logcat": re.compile(
            r"ANR|am_anr|not responding|InputDispatcher|WindowManager|ActivityManager|"
            r"ActivityTaskManager|systemui|MainActivity|RootView|Watchdog|VpnTrafficProbe|"
            r"VpnModeService|HevNativeBridge|SOCKS5|VpnService|ConnectivityService|NetworkAgent|"
            r"ACCESS_LOCAL_NETWORK|ECONNRESET|Connection reset|10\.0\.2\.2|18080",
            re.IGNORECASE,
        ),
        "window focus": re.compile(
            r"mCurrentFocus|mFocusedApp|focusedWindow|focus.*window|window.*focus|"
            r"isInteractive|screenState|Application Not Responding",
            re.IGNORECASE,
        ),
        "activity state": re.compile(
            r"mResumedActivity|topResumedActivity|ResumedActivity|Resumed:", re.IGNORECASE
        ),
        "input focus": re.compile(
            r"FocusedWindow|focused window|focusedApplication|mFocused", re.IGNORECASE
        ),
        "connectivity": re.compile(
            r"VPN|TRANSPORT_VPN|NetworkAgent|NetworkCapabilities|LinkProperties|"
            r"NetworkMonitor|10\.0\.2\.2|18080|DnsAddresses|Routes",
            re.IGNORECASE,
        ),
    }
    marker = marker_by_label.get(label)
    if marker is not None:
        selected: set[int] = set()
        for index, line in enumerate(lines):
            if marker.search(line):
                selected.update(range(max(0, index - 2), min(len(lines), index + 3)))
        if selected:
            output = "\n".join(lines[index] for index in sorted(selected)[-120:])
        elif label == "logcat":
            output = "<no ANR/window/activity markers in the bounded logcat capture>"
    if len(output) > limit:
        omitted = len(output) - limit
        output = f"<diagnostic excerpt truncated; {omitted} characters omitted>\n" + output[-(limit - 80):]
    return output or "<no output>"


def _capture_live_device_diagnostics(root: Path, adb: Sequence[str], phase_dir: Path) -> None:
    """Snapshot emulator ANR/focus state before the emulator action tears it down.

    This is best-effort only: diagnostics must never mask the primary JUnit/Gradle
    failure or prevent the mutation runner's source/app/fixture cleanup.
    """
    target_adb = _adb_target(adb)
    commands = [
        (
            "logcat",
            ["logcat", "-b", "main", "-b", "system", "-b", "crash", "-b", "events", "-d", "-t", "2000", "-v", "threadtime"],
        ),
        (
            # E381: engine service transitions (start accepted/rejected, readiness
            # deadline, terminal outcomes) routinely get cut by the bounded full
            # logcat excerpt above; keep a targeted, self-contained section.
            "engine lifecycle logcat",
            ["logcat", "-d", "-v", "brief", "-s", "ByedpiEngine:*"],
        ),
        (
            # Android drops updates of a shown notification above about 5 per second and says so
            # only in the system buffer, which the per-test logcat does not contain.
            "notification service logcat",
            ["logcat", "-b", "system", "-d", "-v", "threadtime", "-s", "NotificationService:*"],
        ),
        ("last ANR", ["shell", "dumpsys", "activity", "lastanr"]),
        ("window focus", ["shell", "dumpsys", "window"]),
        ("activity state", ["shell", "dumpsys", "activity", "activities"]),
        ("input focus", ["shell", "dumpsys", "input"]),
        ("connectivity", ["shell", "dumpsys", "connectivity"]),
        ("routes", ["shell", "ip", "route", "show", "table", "all"]),
        ("CPU pressure", ["shell", "cat", "/proc/pressure/cpu"]),
        ("memory pressure", ["shell", "cat", "/proc/pressure/memory"]),
        ("I/O pressure", ["shell", "cat", "/proc/pressure/io"]),
    ]
    sections = [f"Live Android device diagnostics captured after unexpected {phase_dir.name} failure"]
    for label, command in commands:
        rendered_command = [*target_adb, *command]
        try:
            result = subprocess.run(
                rendered_command,
                cwd=root,
                capture_output=True,
                text=True,
                errors="replace",
                check=False,
                timeout=DEVICE_DIAGNOSTIC_TIMEOUT_SECONDS,
            )
            raw_output = result.stdout + result.stderr
            output = (
                _bounded_device_excerpt(label, raw_output)
                if result.returncode == 0
                else _bounded_device_excerpt("command error", raw_output)
            )
            sections.append(
                f"$ {' '.join(rendered_command)} (exit {result.returncode})\n{output}"
            )
        except (OSError, subprocess.TimeoutExpired) as exc:
            sections.append(f"$ {' '.join(rendered_command)} (<unavailable: {exc}>)")

    report_text = "\n\n".join(sections) + "\n"
    report_path = phase_dir / "live-device-failure-diagnostics.txt"
    report_saved = False
    try:
        report_path.write_text(report_text, encoding="utf-8")
        report_saved = True
        print(
            f"::notice title=VPN {phase_dir.name} live diagnostics::"
            f"Captured bounded ANR/window/pressure state to {report_path.relative_to(root)}"
        )
    except OSError as exc:
        print(
            f"::warning title=VPN {phase_dir.name} live diagnostics::"
            f"Could not persist artifact diagnostics: {exc}",
            file=sys.stderr,
        )

    summary_path = os.environ.get("GITHUB_STEP_SUMMARY")
    if summary_path:
        try:
            with Path(summary_path).open("a", encoding="utf-8") as summary:
                summary.write(f"\n## VPN {phase_dir.name} live device diagnostics\n\n")
                summary.write("Best-effort, bounded snapshot; not a product verdict.\n\n")
                summary.write(report_text)
            if not report_saved:
                print(
                    f"::notice title=VPN {phase_dir.name} live diagnostics::"
                    "Appended bounded diagnostics to the job summary"
                )
        except OSError as exc:
            print(
                f"::warning title=VPN {phase_dir.name} live diagnostics::"
                f"Could not append best-effort diagnostics to job summary: {exc}",
                file=sys.stderr,
            )


def _capture_live_device_diagnostics_safely(
    root: Path, adb: Sequence[str], phase_dir: Path
) -> None:
    """Keep unexpected collector bugs from replacing the acceptance failure."""
    try:
        _capture_live_device_diagnostics(root, adb, phase_dir)
    except Exception as exc:
        print(
            f"::warning title=VPN {phase_dir.name} live diagnostics::"
            f"Unexpected best-effort diagnostic failure: {type(exc).__name__}: {exc}",
            file=sys.stderr,
        )


def _adb_diagnostic(root: Path, target_adb: Sequence[str]) -> str:
    try:
        devices = subprocess.run(
            [*target_adb, "devices", "-l"],
            cwd=root,
            capture_output=True,
            text=True,
            check=False,
            timeout=15,
        )
        output = " ".join(part.strip() for part in (devices.stdout, devices.stderr) if part.strip())
        return f"adb devices -l exit={devices.returncode}: {output or '<empty>'}"
    except (OSError, subprocess.TimeoutExpired) as exc:
        return f"adb devices -l diagnostic failed: {exc}"


def _ensure_adb_ready(root: Path, target_adb: Sequence[str]) -> None:
    """Wait briefly for the selected transport and Android package manager to be usable."""
    deadline = time.monotonic() + ADB_READY_TIMEOUT_SECONDS
    last_state = "no ADB state response"
    while True:
        try:
            state = subprocess.run(
                [*target_adb, "get-state"],
                cwd=root,
                capture_output=True,
                text=True,
                check=False,
                timeout=ADB_COMMAND_TIMEOUT_SECONDS,
            )
            if state.returncode == 0 and state.stdout.strip() == "device":
                boot = subprocess.run(
                    [*target_adb, "shell", "getprop", "sys.boot_completed"],
                    cwd=root,
                    capture_output=True,
                    text=True,
                    check=False,
                    timeout=ADB_COMMAND_TIMEOUT_SECONDS,
                )
                if boot.returncode == 0 and boot.stdout.strip() == "1":
                    return
                last_state = (
                    f"ADB state=device but boot_completed query returned exit={boot.returncode}, "
                    f"stdout={boot.stdout.strip()!r}, stderr={boot.stderr.strip()!r}"
                )
            else:
                last_state = (
                    f"adb get-state exit={state.returncode}, stdout={state.stdout.strip()!r}, "
                    f"stderr={state.stderr.strip()!r}"
                )
        except (OSError, subprocess.TimeoutExpired) as exc:
            last_state = f"ADB readiness command failed: {exc}"

        remaining = deadline - time.monotonic()
        if remaining <= 0:
            raise MutationVerificationError(
                f"ADB target did not become ready within {ADB_READY_TIMEOUT_SECONDS}s; "
                f"last state: {last_state}; {_adb_diagnostic(root, target_adb)}"
            )
        time.sleep(min(ADB_POLL_INTERVAL_SECONDS, remaining))


def _uninstall_app(root: Path, adb: Sequence[str]) -> None:
    """Reset prior app/consent state; an absent package is a valid fresh-install state."""
    target_adb = _adb_target(adb)
    _ensure_adb_ready(root, target_adb)
    try:
        installed = android_target_state.query_installed_package(
            adb, os.environ.get("ANDROID_SERIAL", "emulator-5554"), PACKAGE,
            timeout=PACKAGE_QUERY_TIMEOUT_SECONDS,
            cwd=root,
        )
    except android_target_state.TargetStateError as exc:
        query_prefix = (
            "Package Manager package-list command failed"
            if "timed out after" in str(exc)
            else "Could not query installed target package with pm list packages"
        )
        raise MutationVerificationError(
            f"{query_prefix}: {exc}; {_adb_diagnostic(root, target_adb)}"
        ) from exc
    if not installed:
        return

    try:
        uninstall = subprocess.run(
            [*target_adb, "uninstall", PACKAGE],
            cwd=root,
            capture_output=True,
            text=True,
            check=False,
            timeout=APP_UNINSTALL_TIMEOUT_SECONDS,
        )
    except (OSError, subprocess.TimeoutExpired) as exc:
        raise MutationVerificationError(
            f"App uninstall command failed: {exc}; {_adb_diagnostic(root, target_adb)}"
        ) from exc
    if uninstall.returncode != 0 or "success" not in uninstall.stdout.lower():
        raise MutationVerificationError(
            f"Could not reset installed app/VPN consent before phase: "
            f"exit={uninstall.returncode}, output={uninstall.stdout.strip()} {uninstall.stderr.strip()}; "
            f"{_adb_diagnostic(root, target_adb)}"
        )


def _pregrant_notification_permission(root: Path, adb: Sequence[str]) -> None:
    """Install the prebuilt debug APK and pre-grant POST_NOTIFICATIONS (E373).

    MainActivity.onCreate requests POST_NOTIFICATIONS on API 33+ (I05-3.3); the
    resulting GrantPermissionsActivity stays resumed on top, MainActivity sits
    in STARTED, and every Espresso check fails with NoActivityResumedException.
    The suite uninstalls before each phase (wiping runtime grants), so re-install
    and re-grant here, right after _uninstall_app. Best effort only: a missing
    prebuilt APK or a failed grant must never mask the phase's own result —
    Gradle installs the APK itself and a real permission problem then surfaces
    as the test failure.
    """
    target_adb = _adb_target(adb)
    apk = root / "app" / "build" / "outputs" / "apk" / "debug" / "app-debug.apk"
    if not apk.is_file():
        print(
            f"::notice title=notification pre-grant::"
            f"prebuilt APK missing at {apk.relative_to(root)}; skipping POST_NOTIFICATIONS pre-grant"
        )
        return
    try:
        install = subprocess.run(
            [*target_adb, "install", "-r", str(apk)],
            cwd=root,
            capture_output=True,
            text=True,
            errors="replace",
            check=False,
            timeout=APP_UNINSTALL_TIMEOUT_SECONDS,
        )
        grant = subprocess.run(
            [*target_adb, "shell", "pm", "grant", PACKAGE, "android.permission.POST_NOTIFICATIONS"],
            cwd=root,
            capture_output=True,
            text=True,
            errors="replace",
            check=False,
            timeout=APP_UNINSTALL_TIMEOUT_SECONDS,
        )
    except (OSError, subprocess.TimeoutExpired) as exc:
        print(f"::warning title=notification pre-grant::best-effort install/grant failed: {exc}")
        return
    print(
        f"::notice title=notification pre-grant::"
        f"install exit={install.returncode} grant exit={grant.returncode} "
        f"out={(grant.stdout + grant.stderr).strip()[:200]}"
    )


def _run_command(
    root: Path,
    command: Sequence[str],
    log_path: Path,
    timeout_seconds: int,
) -> int:
    log_path.parent.mkdir(parents=True, exist_ok=True)
    with log_path.open("w", encoding="utf-8") as log:
        log.write("$ " + " ".join(command) + "\n")
        log.flush()
        invocation, use_shell = subprocess_invocation(command)
        try:
            completed = subprocess.run(
                invocation,
                cwd=root,
                stdout=log,
                stderr=subprocess.STDOUT,
                check=False,
                timeout=timeout_seconds,
                shell=use_shell,
            )
        except subprocess.TimeoutExpired as exc:
            raise MutationVerificationError(
                f"VPN Android phase timed out after {timeout_seconds}s: {' '.join(command)}"
            ) from exc
    return completed.returncode


def _read_case(
    root: Path,
    phase_dir: Path,
    selector: str = SELECTOR,
) -> tuple[ET.Element, ET.Element]:
    expected_class, expected_method = selector.split("#", 1)
    reports = sorted((root / RESULTS_DIR).rglob("TEST-*.xml"))
    if not reports:
        gradle_log = phase_dir / "gradle.log"
        output = gradle_log.read_text(encoding="utf-8", errors="replace") if gradle_log.is_file() else ""
        if ":app:compileDebugAndroidTestKotlin FAILED" in output:
            diagnostics = [
                line.strip()
                for line in output.splitlines()
                if "Unresolved reference" in line or "e: file:" in line
            ]
            detail = "; ".join(diagnostics[-8:]) or "see gradle.log for compiler diagnostics"
            raise MutationVerificationError(
                f"{phase_dir.name}: androidTest Kotlin compilation failed before JUnit collection; {detail}"
            )
        excerpt = "\n".join(output.splitlines()[-12:]).strip()
        detail = f" Gradle output tail: {excerpt}" if excerpt else " No Gradle log was produced."
        raise MutationVerificationError(
            f"{phase_dir.name}: no JUnit XML; selector collection was not proven.{detail}"
        )
    if len(reports) != 1:
        raise MutationVerificationError(
            f"{phase_dir.name}: expected exactly one JUnit XML for {selector}, found {len(reports)}"
        )
    destination = phase_dir / reports[0].name
    shutil.copy2(reports[0], destination)
    try:
        suite = ET.parse(reports[0]).getroot()
    except (ET.ParseError, OSError) as exc:
        raise MutationVerificationError(f"{phase_dir.name}: invalid JUnit XML: {exc}") from exc

    cases = suite.findall(".//testcase")
    if len(cases) != 1:
        raise MutationVerificationError(
            f"{phase_dir.name}: expected exactly one collected testcase, found {len(cases)}"
        )
    case = cases[0]
    if (case.get("classname"), case.get("name")) != (expected_class, expected_method):
        raise MutationVerificationError(
            f"{phase_dir.name}: unexpected testcase "
            f"{case.get('classname')}#{case.get('name')} (expected {selector})"
        )
    if case.find("skipped") is not None:
        raise MutationVerificationError(f"{phase_dir.name}: VPN selector was skipped")
    if case.find("error") is not None:
        raise MutationVerificationError(f"{phase_dir.name}: selector errored instead of asserting")
    return suite, case


def _run_phase(
    root: Path,
    gradle: Sequence[str],
    adb: Sequence[str],
    phase: str,
    expected: str,
    failure_marker: str | None = None,
) -> None:
    phase_dir = root / ARTIFACT_DIR / phase
    phase_dir.mkdir(parents=True, exist_ok=True)
    _uninstall_app(root, adb)
    # E373: the uninstall above wiped runtime grants; pre-grant POST_NOTIFICATIONS
    # so MainActivity's onCreate prompt never raises GrantPermissionsActivity
    # over the Espresso-resumed activity during this phase.
    _pregrant_notification_permission(root, adb)
    _clear_xml(root)
    fixture_offset = _fixture_log_offset(root) if expected == "pass" else None

    # Keep Gradle's tracked outputs between phases. The API job prebuilds the baseline
    # APKs before booting the emulator; each source mutation is an input change that
    # invalidates the corresponding compile/package tasks. Re-cleaning here needlessly
    # rebuilds pinned native HEV for every phase while the AVD is serving UI tests.
    selector_arg = f"-Pandroid.testInstrumentationRunnerArguments.class={SELECTOR}"
    try:
        gradle_status = _run_command(
            root,
            [*gradle, "--no-daemon", ":app:connectedDebugAndroidTest", selector_arg],
            phase_dir / "gradle.log",
            1_500,
        )
    except MutationVerificationError:
        if expected == "pass":
            _capture_live_device_diagnostics_safely(root, adb, phase_dir)
        raise
    try:
        _, case = _read_case(root, phase_dir)
    except MutationVerificationError:
        if expected == "pass":
            _capture_live_device_diagnostics_safely(root, adb, phase_dir)
        raise
    failure = case.find("failure")

    if expected == "pass":
        if gradle_status != 0 or failure is not None:
            _capture_live_device_diagnostics_safely(root, adb, phase_dir)
            raise MutationVerificationError(
                f"{phase}: restored VPN selector must pass; Gradle exit={gradle_status}, "
                f"failure={failure is not None}"
            )
        try:
            _assert_fixture_requests(
                root,
                phase,
                fixture_offset if fixture_offset is not None else 0,
                (("/vpn-check", 200), ("/not-vpn-check", 404)),
            )
        except MutationVerificationError:
            _capture_live_device_diagnostics_safely(root, adb, phase_dir)
            raise
        print(f"PASS {phase}: exact {SELECTOR} collected and passed with test-UID fixture evidence")
        return

    if failure is None or gradle_status == 0:
        raise MutationVerificationError(
            f"{phase}: expected a collected assertion kill; Gradle exit={gradle_status}, "
            f"failure={failure is not None}"
        )
    failure_text = " ".join((failure.text or "", *[str(value) for value in failure.attrib.values()]))
    if failure_marker is None or failure_marker.lower() not in failure_text.lower():
        raise MutationVerificationError(
            f"{phase}: assertion did not contain expected marker {failure_marker!r}: "
            f"{failure_text[:800]}"
        )
    print(f"KILLED {phase}: exact selector failed for the targeted VPN edge")


def _run_preflight_phase(root: Path, gradle: Sequence[str], adb: Sequence[str]) -> None:
    """Prove the distinct test APK UID reaches the local HTTP origin without any VPN active."""
    phase_dir = root / ARTIFACT_DIR / "test-uid-preflight"
    phase_dir.mkdir(parents=True, exist_ok=True)
    _uninstall_app(root, adb)
    _clear_xml(root)
    fixture_offset = _fixture_log_offset(root)
    selector_arg = f"-Pandroid.testInstrumentationRunnerArguments.class={PREFLIGHT_SELECTOR}"
    try:
        gradle_status = _run_command(
            root,
            [*gradle, "--no-daemon", ":app:connectedDebugAndroidTest", selector_arg],
            phase_dir / "gradle.log",
            1_500,
        )
    except MutationVerificationError:
        _capture_live_device_diagnostics_safely(root, adb, phase_dir)
        raise
    try:
        _, case = _read_case(root, phase_dir, PREFLIGHT_SELECTOR)
    except MutationVerificationError:
        _capture_live_device_diagnostics_safely(root, adb, phase_dir)
        raise
    failure = case.find("failure")
    if gradle_status != 0 or failure is not None:
        _capture_live_device_diagnostics_safely(root, adb, phase_dir)
        raise MutationVerificationError(
            f"test-UID no-VPN preflight must pass before VPN routing is tested; "
            f"Gradle exit={gradle_status}, failure={failure is not None}"
        )
    try:
        _assert_fixture_requests(
            root,
            "test-uid-preflight",
            fixture_offset,
            (("/vpn-check", 200), ("/not-vpn-check", 404)),
        )
    except MutationVerificationError:
        _capture_live_device_diagnostics_safely(root, adb, phase_dir)
        raise
    print(
        "PASS test-UID no-VPN preflight: exact "
        f"{PREFLIGHT_SELECTOR} collected and fixture logged both test-UID requests"
    )


def run_test_uid_preflight(root: Path, gradle: Sequence[str], adb: Sequence[str]) -> None:
    """Run the isolated test-UID fixture preflight with safe fixture/app cleanup."""
    artifact_root = root / ARTIFACT_DIR
    artifact_root.mkdir(parents=True, exist_ok=True)
    fixture_process: subprocess.Popen[bytes] | None = None
    fixture_log: BinaryIO | None = None
    fixture_ready: Path | None = None
    primary_failure: BaseException | None = None
    try:
        fixture_process, fixture_log, fixture_ready = _start_fixture(root, artifact_root)
        _run_preflight_phase(root, gradle, adb)
    except BaseException as exc:
        primary_failure = exc
        raise
    finally:
        cleanup_errors: list[str] = []
        if fixture_process is not None and fixture_log is not None and fixture_ready is not None:
            try:
                _stop_fixture(fixture_process, fixture_log, fixture_ready)
            except (OSError, subprocess.TimeoutExpired) as exc:
                cleanup_errors.append(f"could not stop VPN HTTP fixture: {exc}")
        try:
            _clear_xml(root)
            _uninstall_app(root, adb)
        except (OSError, MutationVerificationError) as exc:
            cleanup_errors.append(f"could not clear test-UID preflight state: {exc}")
        if cleanup_errors:
            cleanup_message = "; ".join(cleanup_errors)
            if primary_failure is not None:
                raise MutationVerificationError(
                    f"primary failure: {primary_failure}; cleanup failure: {cleanup_message}"
                ) from primary_failure
            raise MutationVerificationError(cleanup_message)


def run_mutation_suite(root: Path, gradle: Sequence[str], adb: Sequence[str]) -> None:
    manifest_path = root / MANIFEST
    activity_path = root / ACTIVITY
    if not manifest_path.is_file() or not activity_path.is_file():
        raise MutationVerificationError("VPN mutation source files are missing")
    originals = {manifest_path: manifest_path.read_bytes(), activity_path: activity_path.read_bytes()}
    artifact_root = root / ARTIFACT_DIR
    artifact_root.mkdir(parents=True, exist_ok=True)
    _clear_xml(root)
    fixture_process: subprocess.Popen[bytes] | None = None
    fixture_log: BinaryIO | None = None
    fixture_ready: Path | None = None
    primary_failure: BaseException | None = None
    try:
        fixture_process, fixture_log, fixture_ready = _start_fixture(root, artifact_root)
        # First prove the distinct androidTest UID can reach the host fixture on the
        # ordinary network. If this fails, do not diagnose the VPN datapath from it.
        _run_preflight_phase(root, gradle, adb)
        _run_phase(root, gradle, adb, "baseline", "pass")

        _replace_once(
            manifest_path,
            originals[manifest_path],
            MANIFEST_SERVICE,
            b"        <!-- mutation: app-owned VpnService intentionally removed -->\n",
        )
        _run_phase(
            root,
            gradle,
            adb,
            "vpn-producer-removed",
            "assertion-fail",
            "VPN mode must be produced by an app-owned Android VpnService",
        )
        manifest_path.write_bytes(originals[manifest_path])

        _replace_once(
            activity_path,
            originals[activity_path],
            CALLER_EDGE,
            CALLER_BYPASS,
        )
        _run_phase(
            root,
            gradle,
            adb,
            "vpn-start-caller-bypassed",
            "assertion-fail",
            "User consent must establish an Android VPN network",
        )
        activity_path.write_bytes(originals[activity_path])

        _run_phase(root, gradle, adb, "restored", "pass")
    except BaseException as exc:
        primary_failure = exc
        raise
    finally:
        restore_errors: list[str] = []
        for path, contents in originals.items():
            try:
                path.write_bytes(contents)
                if path.read_bytes() != contents:
                    restore_errors.append(f"restored bytes do not match for {path.relative_to(root)}")
            except OSError as exc:
                restore_errors.append(f"could not restore {path.relative_to(root)}: {exc}")
        if fixture_process is not None and fixture_log is not None and fixture_ready is not None:
            try:
                _stop_fixture(fixture_process, fixture_log, fixture_ready)
            except (OSError, subprocess.TimeoutExpired) as exc:
                restore_errors.append(f"could not stop VPN HTTP fixture: {exc}")
        try:
            # E368: on failure the job never reaches the strict post-suite
            # runner, so keep the failing XMLs — they are the authoritative
            # source for the check-run/annotation diagnostics path.
            if primary_failure is None:
                _clear_xml(root)
            _uninstall_app(root, adb)
        except (OSError, MutationVerificationError) as exc:
            restore_errors.append(f"could not clear VPN mutation state: {exc}")
        if restore_errors:
            cleanup_message = "; ".join(restore_errors)
            if primary_failure is not None:
                raise MutationVerificationError(
                    f"primary failure: {primary_failure}; cleanup/restoration failure: {cleanup_message}"
                ) from primary_failure
            raise MutationVerificationError(cleanup_message)


def _raise_on_termination(signum: int, _frame: object) -> None:
    # Let run_mutation_suite's finally block restore both sources and app state.
    raise KeyboardInterrupt(f"received signal {signum}")


def main(argv: Sequence[str] | None = None) -> int:
    signal.signal(signal.SIGINT, _raise_on_termination)
    signal.signal(signal.SIGTERM, _raise_on_termination)
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--gradle", default=None, help="Gradle executable (default: repository wrapper, else system Gradle)")
    parser.add_argument("--adb", default="adb", help="Android Debug Bridge executable")
    parser.add_argument(
        "--preflight-only",
        action="store_true",
        help="Only run the test-UID HTTP fixture preflight without an active VPN",
    )
    parser.add_argument(
        "--no-publish-logs",
        action="store_true",
        help="Do not create and push a sanitized run-log commit on local non-CI runs",
    )
    invocation_args = list(sys.argv[1:] if argv is None else argv)
    args = parser.parse_args(invocation_args)
    gradle_command = [args.gradle] if args.gradle else default_gradle_command(ROOT)
    started_at = datetime.now(timezone.utc)
    should_publish = publish_android_test_logs.should_publish_local_logs(disabled=args.no_publish_logs)
    before = publish_android_test_logs.snapshot_log_inputs(ROOT) if should_publish else {}
    source_provenance = publish_android_test_logs.snapshot_source_provenance(ROOT) if should_publish else None
    test_exit_code = 0
    try:
        if args.preflight_only:
            run_test_uid_preflight(ROOT, gradle_command, [args.adb])
            print("test-UID no-VPN HTTP preflight passed; app state and fixture cleaned up")
        else:
            run_mutation_suite(ROOT, gradle_command, [args.adb])
            print("VPN acceptance mutation gate passed; app state and source mutations restored")
    except KeyboardInterrupt as exc:
        print(f"::error title=VPN acceptance mutation verification::Interrupted after cleanup: {exc}", file=sys.stderr)
        test_exit_code = 130
    except (MutationVerificationError, OSError) as exc:
        print(f"::error title=VPN acceptance mutation verification::{exc}", file=sys.stderr)
        test_exit_code = 1
    finally:
        if should_publish:
            try:
                publish_android_test_logs.publish_run_logs(
                    root=ROOT,
                    before=before,
                    started_at=started_at,
                    test_exit_code=test_exit_code,
                    command=[sys.executable, Path(__file__).name, *invocation_args],
                    source_provenance=source_provenance,
                )
            except (publish_android_test_logs.LogPublicationError, OSError, ValueError) as exc:
                print(f"::error title=VPN test log publication::{exc}", file=sys.stderr)
                if test_exit_code == 0:
                    test_exit_code = 1
    return test_exit_code


if __name__ == "__main__":
    raise SystemExit(main())
