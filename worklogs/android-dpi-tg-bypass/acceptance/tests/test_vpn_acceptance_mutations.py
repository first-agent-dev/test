from __future__ import annotations

import importlib.util
import os
import shutil
import tempfile
import unittest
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


class VpnAcceptanceMutationRunnerTest(unittest.TestCase):
    def setUp(self) -> None:
        self.temp_dir = tempfile.TemporaryDirectory()
        self.root = Path(self.temp_dir.name)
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

    def _write_fake_gradle(self) -> None:
        script = f'''#!/usr/bin/env python3
import os
import sys
from pathlib import Path
root = Path.cwd()
if ":app:clean" in sys.argv:
    raise SystemExit(0)
from urllib.request import urlopen
try:
    with urlopen("http://127.0.0.1:{runner.FIXTURE_PORT}/vpn-check", timeout=2) as response:
        if response.status != 200 or response.read() != b"vpn-fixture-ok":
            raise SystemExit("VPN fixture returned the wrong preflight response")
except Exception as failure:
    raise SystemExit("VPN HTTP fixture was not active during Android phase: " + str(failure))
manifest = (root / {str(runner.MANIFEST)!r}).read_bytes()
activity = (root / {str(runner.ACTIVITY)!r}).read_bytes()
if {runner.MANIFEST_SERVICE!r} not in manifest:
    reason = "VPN mode must be produced by an app-owned Android VpnService"
elif {runner.CALLER_EDGE!r} not in activity:
    reason = "User consent must establish an Android VPN network"
else:
    reason = ""
if reason and os.environ.get("VPN_MUTATION_WRONG_REASON") == "1":
    reason = "unrelated failure"
results = root / {str(runner.RESULTS_DIR)!r} / "debug"
results.mkdir(parents=True, exist_ok=True)
xml = results / "TEST-fake.xml"
if reason:
    xml.write_text("<testsuite tests=\\\"1\\\" failures=\\\"1\\\"><testcase classname=\\\"{runner.SELECTOR_CLASS}\\\" name=\\\"{runner.SELECTOR_METHOD}\\\"><failure message=\\\"assertion\\\">" + reason + "</failure></testcase></testsuite>", encoding="utf-8")
    (root / ".vpn-app-installed").write_text("yes", encoding="utf-8")
    raise SystemExit(1)
xml.write_text("<testsuite tests=\\\"1\\\" failures=\\\"0\\\"><testcase classname=\\\"{runner.SELECTOR_CLASS}\\\" name=\\\"{runner.SELECTOR_METHOD}\\\" /></testsuite>", encoding="utf-8")
(root / ".vpn-app-installed").write_text("yes", encoding="utf-8")
raise SystemExit(0)
'''
        self.gradle.write_text(script, encoding="utf-8")
        self.gradle.chmod(0o755)

    def _write_fake_adb(self) -> None:
        script = '''#!/usr/bin/env python3
import sys
from pathlib import Path
marker = Path.cwd() / ".vpn-app-installed"
if sys.argv[1:4] == ["shell", "pm", "path"]:
    if marker.exists():
        print("package:/data/app/fake/base.apk")
    raise SystemExit(0)
if sys.argv[1:2] == ["uninstall"]:
    marker.unlink(missing_ok=True)
    print("Success")
    raise SystemExit(0)
raise SystemExit("unexpected fake adb command: " + " ".join(sys.argv[1:]))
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
        self.assertTrue((phases / "baseline" / "TEST-fake.xml").exists())
        self.assertTrue((phases / "vpn-producer-removed" / "TEST-fake.xml").exists())
        self.assertTrue((phases / "vpn-start-caller-bypassed" / "TEST-fake.xml").exists())
        self.assertTrue((phases / "restored" / "TEST-fake.xml").exists())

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

    def test_missing_or_wrong_collected_case_fails_closed_and_restores_sources(self) -> None:
        self.gradle.write_text(
            self.gradle.read_text(encoding="utf-8").replace(
                f'name=\\\"{runner.SELECTOR_METHOD}\\\"',
                'name=\\\"wrongTest\\\"',
            ),
            encoding="utf-8",
        )
        with self.assertRaises(runner.MutationVerificationError):
            self._run()
        self.assertEqual(self.originals, {self.manifest: self.manifest.read_bytes(), self.activity: self.activity.read_bytes()})
        self._assert_fixture_stopped()


if __name__ == "__main__":
    unittest.main()
