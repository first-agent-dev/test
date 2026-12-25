#!/usr/bin/env python3
"""Load and validate the strict Android instrumentation selector profiles."""
from __future__ import annotations

import argparse
import json
import re
import sys
from dataclasses import dataclass
import os
from pathlib import Path
from typing import Any

DEFAULT_MANIFEST = Path(__file__).resolve().parents[1] / "android-acceptance-manifest.json"
MANIFEST_ENV = "ANDROID_ACCEPTANCE_MANIFEST"
GATING_PROFILE = "full"
SELECTOR_ID_PATTERN = re.compile(r"^[A-Z][A-Z0-9_-]*$")
TEST_ID_PATTERN = re.compile(r"^TEST-[A-Z0-9]+(?:-[A-Z0-9]+)*\.[0-9]+(?:\.[0-9]+)*(?:-[A-Z0-9]+)?$")
SELECTOR_PATTERN = re.compile(
    r"^dev\.firstagent\.androidbypass\.acceptance\.[A-Za-z_][A-Za-z0-9_]*#[A-Za-z_][A-Za-z0-9_]*$"
)


@dataclass(frozen=True)
class SelectorEntry:
    selector_id: str
    selector: str
    test_ids: tuple[str, ...]


@dataclass(frozen=True)
class TestProfile:
    name: str
    gating: bool
    description: str
    selectors: tuple[SelectorEntry, ...]


@dataclass(frozen=True)
class AndroidAcceptanceManifest:
    schema_version: int
    selectors: dict[str, SelectorEntry]
    profiles: dict[str, TestProfile]


def _as_object(value: Any, label: str) -> dict[str, Any]:
    if not isinstance(value, dict):
        raise ValueError(f"{label} must be a JSON object")
    if not all(isinstance(key, str) for key in value):
        raise ValueError(f"{label} keys must be strings")
    return value


def _require_keys(value: dict[str, Any], expected: set[str], label: str) -> None:
    actual = set(value)
    if actual != expected:
        missing = sorted(expected - actual)
        extra = sorted(actual - expected)
        raise ValueError(f"{label} keys mismatch: missing={missing}, unexpected={extra}")


def _require_string(value: Any, label: str) -> str:
    if not isinstance(value, str) or not value.strip() or value != value.strip():
        raise ValueError(f"{label} must be a trimmed non-empty string")
    return value


def parse_manifest(raw: Any, source: str = "<memory>") -> AndroidAcceptanceManifest:
    """Validate the manifest and materialize profile entries; reject ambiguous sets."""
    document = _as_object(raw, f"manifest {source}")
    _require_keys(document, {"schema_version", "selectors", "profiles"}, f"manifest {source}")

    version = document["schema_version"]
    if type(version) is not int or version != 1:
        raise ValueError(f"manifest {source} has unsupported schema_version={version!r}")

    raw_selectors = document["selectors"]
    if not isinstance(raw_selectors, list) or not raw_selectors:
        raise ValueError(f"manifest {source} selectors must be a non-empty array")
    selectors: dict[str, SelectorEntry] = {}
    seen_selectors: set[str] = set()
    seen_test_ids: set[str] = set()
    for index, raw_entry in enumerate(raw_selectors):
        label = f"manifest {source} selectors[{index}]"
        entry_object = _as_object(raw_entry, label)
        _require_keys(entry_object, {"id", "selector", "test_ids"}, label)
        selector_id = _require_string(entry_object["id"], f"selectors[{index}].id")
        selector = _require_string(entry_object["selector"], f"selectors[{index}].selector")
        raw_test_ids = entry_object["test_ids"]
        if SELECTOR_ID_PATTERN.fullmatch(selector_id) is None:
            raise ValueError(f"selectors[{index}] has malformed selector ID: {selector_id!r}")
        if SELECTOR_PATTERN.fullmatch(selector) is None:
            raise ValueError(f"selectors[{index}] has malformed acceptance selector: {selector!r}")
        if selector_id in selectors:
            raise ValueError(f"duplicate selector ID in Android manifest: {selector_id}")
        if selector in seen_selectors:
            raise ValueError(f"duplicate Android selector in manifest: {selector}")
        if not isinstance(raw_test_ids, list) or not raw_test_ids:
            raise ValueError(f"selectors[{index}].test_ids must be a non-empty array")

        test_ids: list[str] = []
        for test_id_index, raw_test_id in enumerate(raw_test_ids):
            test_id = _require_string(raw_test_id, f"selectors[{index}].test_ids[{test_id_index}]")
            if TEST_ID_PATTERN.fullmatch(test_id) is None:
                raise ValueError(f"selectors[{index}] has malformed TEST-ID: {test_id!r}")
            if test_id in seen_test_ids:
                raise ValueError(f"duplicate TEST-ID in Android manifest: {test_id}")
            seen_test_ids.add(test_id)
            test_ids.append(test_id)

        selectors[selector_id] = SelectorEntry(
            selector_id=selector_id,
            selector=selector,
            test_ids=tuple(test_ids),
        )
        seen_selectors.add(selector)

    raw_profiles = _as_object(document["profiles"], f"manifest {source} profiles")
    if GATING_PROFILE not in raw_profiles:
        raise ValueError(
            f"manifest must declare the {GATING_PROFILE!r} gating profile; got {sorted(raw_profiles)}"
        )

    profiles: dict[str, TestProfile] = {}
    for profile_name in sorted(raw_profiles):
        profile_object = _as_object(raw_profiles[profile_name], f"profiles.{profile_name}")
        _require_keys(
            profile_object,
            {"gating", "description", "selector_ids"},
            f"profiles.{profile_name}",
        )
        gating = profile_object["gating"]
        if not isinstance(gating, bool):
            raise ValueError(f"profiles.{profile_name}.gating must be boolean")
        description = _require_string(
            profile_object["description"], f"profiles.{profile_name}.description"
        )
        raw_selector_ids = profile_object["selector_ids"]
        if not isinstance(raw_selector_ids, list) or not raw_selector_ids:
            raise ValueError(f"profiles.{profile_name}.selector_ids must be a non-empty array")
        selector_ids: list[str] = []
        for index, raw_selector_id in enumerate(raw_selector_ids):
            selector_id = _require_string(
                raw_selector_id, f"profiles.{profile_name}.selector_ids[{index}]"
            )
            if selector_id not in selectors:
                raise ValueError(f"profiles.{profile_name} references unknown selector ID {selector_id}")
            selector_ids.append(selector_id)
        if len(selector_ids) != len(set(selector_ids)):
            raise ValueError(f"profiles.{profile_name} contains duplicate selector IDs")
        profiles[profile_name] = TestProfile(
            name=profile_name,
            gating=gating,
            description=description,
            selectors=tuple(selectors[selector_id] for selector_id in selector_ids),
        )

    if profiles["full"].gating is not True:
        raise ValueError("full profile must gate")
    full_ids = {entry.selector_id for entry in profiles["full"].selectors}
    if full_ids != set(selectors):
        raise ValueError("full profile must include every manifest selector")
    # Any profile other than `full` is an optional focused diagnostic: it never
    # gates, and its selectors must be drawn from the full profile. The mechanism is
    # generic so a diagnostic profile can be added without touching the loader.
    for profile_name, profile in sorted(profiles.items()):
        if profile_name == GATING_PROFILE:
            continue
        if profile.gating is not False:
            raise ValueError(f"{profile_name} must be non-gating")
        diagnostic_ids = {entry.selector_id for entry in profile.selectors}
        if not diagnostic_ids.issubset(full_ids):
            raise ValueError(f"{profile_name} selectors must be drawn from the full profile")

    return AndroidAcceptanceManifest(schema_version=version, selectors=selectors, profiles=profiles)


def resolve_manifest_path(path: Path | None = None) -> Path:
    """Explicit path, else the ANDROID_ACCEPTANCE_MANIFEST override, else the repo manifest.

    The override lets the gate tests exercise diagnostic-profile behaviour against a
    synthetic manifest instead of requiring a permanent diagnostic profile in the repo.
    """
    if path is not None:
        return path
    override = os.environ.get(MANIFEST_ENV)
    return Path(override) if override else DEFAULT_MANIFEST


def load_manifest(path: Path | None = None) -> AndroidAcceptanceManifest:
    manifest_path = resolve_manifest_path(path)
    try:
        raw = json.loads(manifest_path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as exc:
        raise ValueError(f"cannot read Android acceptance manifest `{manifest_path}`: {exc}") from exc
    return parse_manifest(raw, str(manifest_path))


def profile_for(manifest: AndroidAcceptanceManifest, profile_name: str) -> TestProfile:
    try:
        return manifest.profiles[profile_name]
    except KeyError as exc:
        allowed = ", ".join(sorted(manifest.profiles))
        raise ValueError(f"unsupported Android acceptance profile {profile_name!r}; allowed: {allowed}") from exc


def profile_summary(profile: TestProfile) -> str:
    selector_count = len(profile.selectors)
    if profile.gating:
        return f"GATING {profile.description}: exactly {selector_count} manifest selector(s)."
    return (
        f"NON-GATING {profile.description}: exactly {selector_count} manifest selector(s); "
        "not Android acceptance, VPN/data-path/device acceptance, or release evidence."
    )


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    # None, not DEFAULT_MANIFEST: an explicit default here would always win and make
    # the ANDROID_ACCEPTANCE_MANIFEST override unreachable from the CLI.
    parser.add_argument("--manifest", type=Path, default=None)
    parser.add_argument("--profile", required=True)
    output = parser.add_mutually_exclusive_group()
    output.add_argument("--format", choices=("selectors", "tsv"), default="selectors")
    output.add_argument("--description", action="store_true")
    output.add_argument("--gating", action="store_true")
    arguments = parser.parse_args(argv)

    try:
        profile = profile_for(load_manifest(arguments.manifest), arguments.profile)
    except ValueError as exc:
        print(f"android_test_manifest: {exc}", file=sys.stderr)
        return 2

    if arguments.gating:
        print("true" if profile.gating else "false")
    elif arguments.description:
        print(profile_summary(profile))
    elif arguments.format == "tsv":
        for entry in profile.selectors:
            print(f"{entry.selector_id}\t{','.join(entry.test_ids)}\t{entry.selector}")
    else:
        for entry in profile.selectors:
            print(entry.selector)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
