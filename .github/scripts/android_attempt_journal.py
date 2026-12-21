#!/usr/bin/env python3
"""Append and interpret Android selector-attempt events for acceptance runs."""
from __future__ import annotations

import argparse
from datetime import datetime, timezone
import json
import os
from pathlib import Path
import sys
from typing import Any

SCHEMA_VERSION = 1
EVENT_TYPES = {
    "run_started",
    "selector_setup_failed",
    "selector_started",
    "selector_finished",
    "run_finished",
}


class AttemptJournalError(ValueError):
    """The attempt journal is missing, malformed, or internally inconsistent."""


def append_event(
    path: Path,
    event_type: str,
    *,
    profile: str,
    phase: str,
    selector: str | None = None,
    selector_index: int | None = None,
    exit_code: int | None = None,
    expected_selectors: list[str] | None = None,
    xml_files: list[str] | None = None,
    detail: str | None = None,
) -> None:
    if event_type not in EVENT_TYPES:
        raise AttemptJournalError(f"unsupported event type: {event_type}")
    if event_type.startswith("selector_") and (not selector or selector_index is None):
        raise AttemptJournalError(f"{event_type} requires selector and selector_index")
    if event_type in {"selector_finished", "run_finished"} and exit_code is None:
        raise AttemptJournalError(f"{event_type} requires exit_code")

    event: dict[str, Any] = {
        "schema_version": SCHEMA_VERSION,
        "event": event_type,
        "timestamp_utc": datetime.now(timezone.utc).isoformat(),
        "profile": profile,
        "phase": phase,
    }
    if selector is not None:
        event["selector"] = selector
    if selector_index is not None:
        event["selector_index"] = selector_index
    if exit_code is not None:
        event["exit_code"] = exit_code
    if expected_selectors is not None:
        event["expected_selectors"] = expected_selectors
    if xml_files is not None:
        event["xml_files"] = xml_files
    if detail is not None:
        event["detail"] = detail

    path.parent.mkdir(parents=True, exist_ok=True)
    payload = (json.dumps(event, sort_keys=True, separators=(",", ":")) + "\n").encode("utf-8")
    descriptor = os.open(path, os.O_CREAT | os.O_APPEND | os.O_WRONLY, 0o600)
    try:
        written = os.write(descriptor, payload)
        if written != len(payload):
            raise OSError(f"short append to attempt journal: {written}/{len(payload)} bytes")
        os.fsync(descriptor)
    finally:
        os.close(descriptor)


def load_events(path: Path) -> list[dict[str, Any]]:
    try:
        lines = path.read_text(encoding="utf-8").splitlines()
    except OSError as exc:
        raise AttemptJournalError(f"cannot read attempt journal `{path}`: {exc}") from exc
    if not lines:
        raise AttemptJournalError(f"attempt journal `{path}` is empty")

    events: list[dict[str, Any]] = []
    for number, line in enumerate(lines, start=1):
        try:
            event = json.loads(line)
        except json.JSONDecodeError as exc:
            raise AttemptJournalError(f"invalid JSON on attempt journal line {number}: {exc}") from exc
        if not isinstance(event, dict) or event.get("schema_version") != SCHEMA_VERSION:
            raise AttemptJournalError(f"unsupported attempt journal record on line {number}")
        if event.get("event") not in EVENT_TYPES:
            raise AttemptJournalError(f"unknown attempt journal event on line {number}")
        events.append(event)
    if events[0]["event"] != "run_started":
        raise AttemptJournalError("attempt journal must start with run_started")
    if any(event["event"] == "run_started" for event in events[1:]):
        raise AttemptJournalError("attempt journal contains multiple run_started events")
    if sum(event["event"] == "run_finished" for event in events) > 1:
        raise AttemptJournalError("attempt journal contains multiple run_finished events")
    finish_positions = [index for index, event in enumerate(events) if event["event"] == "run_finished"]
    if finish_positions and finish_positions[0] != len(events) - 1:
        raise AttemptJournalError("run_finished must be the final attempt journal event")

    run_identity = (events[0].get("profile"), events[0].get("phase"))
    for number, event in enumerate(events, start=1):
        if (event.get("profile"), event.get("phase")) != run_identity:
            raise AttemptJournalError(f"attempt journal run identity changed on line {number}")
    return events


def classify_selectors(
    expected_selectors: set[str],
    collected_selectors: set[str],
    events: list[dict[str, Any]],
) -> dict[str, str]:
    """Classify evidence, never infer a failure cause from missing XML alone."""
    run_started = events[0]
    journal_expected = run_started.get("expected_selectors")
    if (
        not isinstance(journal_expected, list)
        or len(journal_expected) != len(set(journal_expected))
        or set(journal_expected) != expected_selectors
    ):
        raise AttemptJournalError("journal selector inventory does not match the selected manifest profile")

    run_finished = any(event["event"] == "run_finished" for event in events)
    statuses: dict[str, str] = {}
    for index, selector in enumerate(journal_expected, start=1):
        selector_events = [event for event in events if event.get("selector") == selector]
        setups = [event for event in selector_events if event["event"] == "selector_setup_failed"]
        starts = [event for event in selector_events if event["event"] == "selector_started"]
        finishes = [event for event in selector_events if event["event"] == "selector_finished"]
        collected = selector in collected_selectors

        if len(setups) > 1 or len(starts) > 1 or len(finishes) > 1:
            raise AttemptJournalError(f"duplicate attempt event for selector {selector}")
        if any(event.get("selector_index") != index for event in selector_events):
            raise AttemptJournalError(f"selector index mismatch for {selector}")
        if starts and finishes:
            start_position = events.index(starts[0])
            finish_position = events.index(finishes[0])
            if finish_position < start_position:
                raise AttemptJournalError(f"selector {selector} finished before it started")
        if setups and starts:
            raise AttemptJournalError(f"selector {selector} has both setup failure and launch events")
        if finishes and not starts:
            raise AttemptJournalError(f"selector {selector} finished without a started event")
        if collected and not finishes:
            statuses[selector] = "UNACCOUNTED_REPORT"
        elif setups:
            statuses[selector] = "NOT_LAUNCHED_SETUP_FAILED"
        elif starts and not finishes:
            statuses[selector] = "ATTEMPT_INCOMPLETE"
        elif finishes:
            xml_files = finishes[0].get("xml_files")
            if not isinstance(xml_files, list):
                raise AttemptJournalError(f"selector {selector} finished without an XML inventory")
            if collected and not xml_files:
                statuses[selector] = "JOURNAL_XML_MISMATCH"
            elif collected:
                statuses[selector] = "REPORTED"
            elif xml_files:
                statuses[selector] = "REPORT_NOT_COLLECTED"
            else:
                statuses[selector] = "ATTEMPTED_NO_REPORT"
        elif run_finished:
            statuses[selector] = "NOT_LAUNCHED"
        else:
            statuses[selector] = "RUN_INCOMPLETE_UNKNOWN"

    unexpected = collected_selectors - expected_selectors
    if unexpected:
        for selector in sorted(unexpected):
            statuses[selector] = "UNEXPECTED_REPORT"
    return statuses


def _main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("journal", type=Path)
    parser.add_argument("event", choices=sorted(EVENT_TYPES))
    parser.add_argument("--profile", required=True)
    parser.add_argument("--phase", required=True)
    parser.add_argument("--selector")
    parser.add_argument("--selector-index", type=int)
    parser.add_argument("--exit-code", type=int)
    parser.add_argument("--expected-selector", action="append", default=None)
    parser.add_argument("--xml-file", action="append", default=None)
    parser.add_argument("--detail")
    args = parser.parse_args()
    try:
        append_event(
            args.journal,
            args.event,
            profile=args.profile,
            phase=args.phase,
            selector=args.selector,
            selector_index=args.selector_index,
            exit_code=args.exit_code,
            expected_selectors=args.expected_selector,
            xml_files=args.xml_file,
            detail=args.detail,
        )
    except (AttemptJournalError, OSError) as exc:
        print(f"Android attempt journal error: {exc}", file=sys.stderr)
        return 2
    return 0


if __name__ == "__main__":
    raise SystemExit(_main())
