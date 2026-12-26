#!/usr/bin/env python3
"""Validate device acceptance evidence (acceptance-result.json) — schema v1.

Canonical schema of the device evidence handshake (see
.github/skills/android-increment-workflow/SKILL.md, "Device evidence handshake"):

    {
      "schema": 1,
      "run_id": "<device-YYYYMMDDTHHMMSSZ>",
      "commit": "<full 40-char SHA the APK was built from>",
      "apk_sha256": "<64 hex chars>",
      "device": {"model": "...", "android": "..."},
      "mode": "instrumented" | "manual" | "mixed",
      "started": "<ISO-8601>", "finished": "<ISO-8601>",
      "script_version": "<producer script version>",
      "forced": false,
      "items": [{"id": "...", "result": "PASS|FAIL|SKIP|ERROR", "evidence": "..."}],
      "overall": "PASS" | "FAIL" | "INCONCLUSIVE"
    }

Exit codes (the handshake verdict contract, consumed by any agent):
    0  PASS           valid evidence, overall PASS
    1  FAIL           valid evidence, overall FAIL (product signal)
    2  STALE          valid shape but provenance mismatch (wrong commit / run id)
    3  TIMEOUT        (watcher only, never emitted here)
    4  SCHEMA-ERROR   missing/inconsistent fields; evidence is not usable
    5  INCONCLUSIVE   valid evidence but nothing proven (no items / all SKIP)
"""

from __future__ import annotations

import argparse
import json
import re
import sys
from typing import Any

SCHEMA_VERSION = 1
RESULTS = {"PASS", "FAIL", "SKIP", "ERROR"}
MODES = {"instrumented", "manual", "mixed", "full"}
OVERALLS = {"PASS", "FAIL", "INCONCLUSIVE"}
_SHA40 = re.compile(r"^[0-9a-f]{40}$")
_SHA256 = re.compile(r"^[0-9a-f]{64}$")

EXIT_PASS = 0
EXIT_FAIL = 1
EXIT_STALE = 2
EXIT_TIMEOUT = 3
EXIT_SCHEMA = 4
EXIT_INCONCLUSIVE = 5


class SchemaError(ValueError):
    """Evidence document is unusable (exit 4)."""


class StaleError(ValueError):
    """Evidence is well-formed but proves a different commit/run (exit 2)."""


def _require(cond: bool, message: str) -> None:
    if not cond:
        raise SchemaError(message)


def _check_item(raw: Any, index: int) -> dict[str, str]:
    _require(isinstance(raw, dict), f"items[{index}] must be an object")
    _require(isinstance(raw.get("id"), str) and raw["id"].strip() != "",
             f"items[{index}].id must be a non-empty string")
    _require(raw.get("result") in RESULTS,
             f"items[{index}].result must be one of {sorted(RESULTS)}")
    evidence = raw.get("evidence", "")
    _require(isinstance(evidence, str), f"items[{index}].evidence must be a string")
    return {"id": raw["id"], "result": raw["result"], "evidence": evidence}


def _derive_overall(items: list[dict[str, str]]) -> str:
    results = [item["result"] for item in items]
    if any(r in {"FAIL", "ERROR"} for r in results):
        return "FAIL"
    if not items or all(r == "SKIP" for r in results):
        return "INCONCLUSIVE"
    return "PASS"


def validate_document(
    doc: Any,
    expect_sha: str | None = None,
    run_id: str | None = None,
) -> tuple[str, list[dict[str, str]]]:
    """Validate one evidence document. Returns (overall, items).

    Raises StaleError for provenance mismatch and SchemaError for bad shape.
    """
    _require(isinstance(doc, dict), "document must be a JSON object")
    _require(doc.get("schema") == SCHEMA_VERSION,
             f"schema must be {SCHEMA_VERSION}, got {doc.get('schema')!r}")

    doc_run_id = doc.get("run_id")
    _require(isinstance(doc_run_id, str) and doc_run_id.strip() != "",
             "run_id must be a non-empty string")
    commit = doc.get("commit")
    _require(isinstance(commit, str) and _SHA40.match(commit) is not None,
             "commit must be a full 40-char lowercase hex SHA")
    _require(isinstance(doc.get("apk_sha256"), str)
             and _SHA256.match(doc["apk_sha256"]) is not None,
             "apk_sha256 must be 64 hex chars")

    device = doc.get("device")
    _require(isinstance(device, dict), "device must be an object")
    for key in ("model", "android"):
        _require(isinstance(device.get(key), str) and device[key].strip() != "",
                 f"device.{key} must be a non-empty string")

    _require(doc.get("mode") in MODES, f"mode must be one of {sorted(MODES)}")
    for key in ("started", "finished", "script_version"):
        _require(isinstance(doc.get(key), str) and doc[key].strip() != "",
                 f"{key} must be a non-empty string")
    forced = doc.get("forced", False)
    _require(isinstance(forced, bool), "forced must be a boolean")

    raw_items = doc.get("items")
    _require(isinstance(raw_items, list), "items must be a list")
    items = [_check_item(raw, index) for index, raw in enumerate(raw_items)]

    overall = doc.get("overall")
    _require(overall in OVERALLS, f"overall must be one of {sorted(OVERALLS)}")
    derived = _derive_overall(items)
    _require(overall == derived,
             f"overall {overall!r} contradicts items (derived {derived!r})")

    if run_id is not None and doc_run_id != run_id:
        raise StaleError(f"run_id {doc_run_id!r} does not match requested {run_id!r}")
    if expect_sha is not None and commit != expect_sha.lower():
        raise StaleError(
            f"evidence proves commit {commit}, requested {expect_sha.lower()} "
            "(stale or wrong checkout)")
    return str(overall), items


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("path", help="path to acceptance-result.json")
    parser.add_argument("--expect-sha", default=None,
                        help="full SHA the evidence must prove")
    parser.add_argument("--run-id", default=None,
                        help="run id the evidence must carry")
    args = parser.parse_args(argv)

    try:
        with open(args.path, encoding="utf-8") as handle:
            doc = json.load(handle)
    except (OSError, json.JSONDecodeError) as error:
        print(f"VERDICT: SCHEMA-ERROR (cannot read document: {error})")
        return EXIT_SCHEMA

    try:
        overall, items = validate_document(
            doc, expect_sha=args.expect_sha, run_id=args.run_id)
    except StaleError as error:
        print(f"VERDICT: STALE ({error})")
        return EXIT_STALE
    except SchemaError as error:
        print(f"VERDICT: SCHEMA-ERROR ({error})")
        return EXIT_SCHEMA

    print(f"EVIDENCE OK: run_id={doc['run_id']} commit={doc['commit'][:12]} "
          f"device={doc['device']['model']} items={len(items)}")
    for item in items:
        marker = "ok  " if item["result"] == "PASS" else item["result"].lower()
        print(f"  [{marker}] {item['id']}: {item['evidence'][:120]}")
    print(f"VERDICT: {overall}")
    return {
        "PASS": EXIT_PASS,
        "FAIL": EXIT_FAIL,
        "INCONCLUSIVE": EXIT_INCONCLUSIVE,
    }[overall]


if __name__ == "__main__":
    sys.exit(main())
