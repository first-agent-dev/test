#!/usr/bin/env python3
"""Accept only the exact real-caller assertion-red for the I02 caller-bypass mutant."""
from __future__ import annotations

import sys
import xml.etree.ElementTree as ET
from pathlib import Path

EXPECTED_CLASS = "dev.firstagent.androidbypass.acceptance.DpiProxyAcceptanceTest"
EXPECTED_METHOD = "startProxyAndCompleteRealSocksRequest"
EXPECTED_ASSERTION = "Tapping Start Proxy must create a SOCKS5 path that completes a real HTTP request"


def escape_command_data(value: str) -> str:
    return value.replace("%", "%25").replace("\r", "%0D").replace("\n", "%0A")


def main() -> int:
    report_root = Path(sys.argv[1] if len(sys.argv) > 1 else "app/build/outputs/androidTest-results/connected")
    xml_files = sorted(report_root.rglob("TEST-*.xml")) if report_root.exists() else []
    cases: list[tuple[str, str, str, str]] = []
    for xml_file in xml_files:
        try:
            root = ET.parse(xml_file).getroot()
        except (ET.ParseError, OSError) as exc:
            print(f"::error title=I02 caller-bypass witness::Could not parse {xml_file}: {exc}")
            return 1
        for case in root.findall(".//testcase"):
            failure = case.find("failure")
            error = case.find("error")
            skipped = case.find("skipped")
            if failure is not None:
                outcome = "FAIL"
                detail = f"{failure.attrib.get('message', '')}\n{failure.text or ''}"
            elif error is not None:
                outcome = "ERROR"
                detail = f"{error.attrib.get('message', '')}\n{error.text or ''}"
            elif skipped is not None:
                outcome, detail = "SKIPPED", skipped.attrib.get("message", "")
            else:
                outcome, detail = "PASS", ""
            cases.append((case.attrib.get("classname", ""), case.attrib.get("name", ""), outcome, detail))

    target = [case for case in cases if case[:2] == (EXPECTED_CLASS, EXPECTED_METHOD)]
    if len(cases) != 1 or len(target) != 1:
        message = f"Expected exactly one collected target case; collected={len(cases)}, target_matches={len(target)}."
        print(f"::error title=I02 caller-bypass witness::{escape_command_data(message)}")
        return 1

    _, _, outcome, detail = target[0]
    if outcome == "FAIL" and EXPECTED_ASSERTION in detail:
        message = f"EXPECTED ASSERTION-RED: {EXPECTED_CLASS}#{EXPECTED_METHOD}: {EXPECTED_ASSERTION}"
        print(f"::notice title=I02 caller-bypass witness::{escape_command_data(message)}")
        print(message)
        return 0

    if outcome == "PASS":
        reason = "MUTATION SURVIVED: the real Start Proxy caller still satisfied the request assertion."
    else:
        excerpt = " ".join(detail.split()) or "no diagnostic detail"
        if len(excerpt) > 1800:
            excerpt = excerpt[:1800] + "…"
        reason = f"Not the expected target assertion-red; outcome={outcome}: {excerpt}"
    print(f"::error title=I02 caller-bypass witness::{escape_command_data(reason)}")
    return 1


if __name__ == "__main__":
    raise SystemExit(main())
