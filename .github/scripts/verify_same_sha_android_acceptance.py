#!/usr/bin/env python3
"""Require a successful full API 35 Android CI lane on the exact release source SHA."""
from __future__ import annotations

import argparse
import json
import re
import subprocess
import sys
from collections.abc import Mapping, Sequence
from typing import Any
from urllib.parse import quote

WORKFLOW_FILE = "android-ci.yml"
WORKFLOW_PATH = f".github/workflows/{WORKFLOW_FILE}"
REQUIRED_JOB_NAMES = (
    "JVM tests, lint, debug APK",
    "API 35 emulator acceptance (manual)",
)
SHA_PATTERN = re.compile(r"^[0-9a-fA-F]{40}$")


Run = Mapping[str, Any]
Job = Mapping[str, Any]


def _run_matches_full_lane(run: Run, source_sha: str) -> bool:
    return (
        run.get("head_sha") == source_sha
        and run.get("path") == WORKFLOW_PATH
        and run.get("event") == "workflow_dispatch"
        and run.get("status") == "completed"
        and run.get("conclusion") == "success"
    )


def validate_android_acceptance_evidence(
    source_sha: str,
    workflow_runs: Sequence[Run],
    jobs_by_run: Mapping[int, Sequence[Job]],
) -> tuple[dict[str, Any] | None, list[str]]:
    """Return the newest qualifying full run or actionable errors.

    Only a manual full-lane run counts: a push or PR run has the emulator job
    skipped, and a non-gating diagnostic profile is explicitly not acceptance.
    """
    if SHA_PATTERN.fullmatch(source_sha) is None:
        return None, [f"Release source SHA must be a full 40-character commit hash, got {source_sha!r}."]

    candidates = [run for run in workflow_runs if _run_matches_full_lane(run, source_sha)]
    if not candidates:
        return None, [
            "No successful full API 35 workflow_dispatch run for source SHA "
            f"{source_sha}. A push/PR run with a skipped emulator job, or a non-gating "
            "diagnostic profile, is not release evidence; dispatch android-ci.yml for this exact SHA."
        ]

    accepted: list[dict[str, Any]] = []
    candidate_errors: list[str] = []
    for candidate in candidates:
        raw_run_id = candidate.get("id")
        if type(raw_run_id) is not int:
            candidate_errors.append("Full-lane candidate has no integer workflow run ID.")
            continue
        jobs = jobs_by_run.get(raw_run_id)
        if jobs is None:
            candidate_errors.append(f"Run {raw_run_id}: required job results were not retrieved.")
            continue

        run_errors: list[str] = []
        for required_name in REQUIRED_JOB_NAMES:
            matches = [job for job in jobs if job.get("name") == required_name]
            if len(matches) != 1:
                run_errors.append(
                    f"Run {raw_run_id}: expected exactly one required job {required_name!r}, "
                    f"found {len(matches)}."
                )
                continue
            job = matches[0]
            if job.get("status") != "completed" or job.get("conclusion") != "success":
                run_errors.append(
                    f"Run {raw_run_id}: required job {required_name!r} must be completed/success; "
                    f"got status={job.get('status')!r}, conclusion={job.get('conclusion')!r}."
                )
        if run_errors:
            candidate_errors.extend(run_errors)
            continue
        accepted.append(dict(candidate))

    if accepted:
        latest = max(
            accepted,
            key=lambda run: (str(run.get("created_at", "")), int(run.get("id", 0))),
        )
        return latest, []
    return None, candidate_errors or [
        f"No candidate run for source SHA {source_sha} passed the required full-lane job checks."
    ]


def _gh_api(endpoint: str) -> Any:
    """Fetch all pages and retain JSON structure for a public GitHub REST collection."""
    completed = subprocess.run(
        ["gh", "api", "--paginate", "--slurp", endpoint],
        capture_output=True,
        check=False,
        text=True,
    )
    if completed.returncode != 0:
        detail = completed.stderr.strip() or completed.stdout.strip() or f"exit {completed.returncode}"
        raise RuntimeError(f"gh api failed for `{endpoint}`: {detail}")
    try:
        return json.loads(completed.stdout)
    except json.JSONDecodeError as exc:
        raise RuntimeError(f"gh api returned invalid JSON for `{endpoint}`: {exc}") from exc


def _flatten_collection(payload: Any, collection_key: str) -> list[dict[str, Any]]:
    pages = payload if isinstance(payload, list) else [payload]
    items: list[dict[str, Any]] = []
    for page_index, page in enumerate(pages):
        if not isinstance(page, dict):
            raise RuntimeError(f"GitHub API page {page_index} is not an object")
        collection = page.get(collection_key)
        if not isinstance(collection, list):
            raise RuntimeError(f"GitHub API page {page_index} has no `{collection_key}` array")
        for item_index, item in enumerate(collection):
            if not isinstance(item, dict):
                raise RuntimeError(
                    f"GitHub API `{collection_key}[{item_index}]` on page {page_index} is not an object"
                )
            items.append(item)
    return items


def _workflow_runs_endpoint(repository: str, source_sha: str) -> str:
    encoded_sha = quote(source_sha, safe="")
    return (
        f"repos/{repository}/actions/workflows/{WORKFLOW_FILE}/runs"
        f"?head_sha={encoded_sha}&per_page=100"
    )


def _jobs_endpoint(repository: str, run_id: int) -> str:
    return f"repos/{repository}/actions/runs/{run_id}/jobs?per_page=100"


def _is_full_candidate(run: Run, source_sha: str) -> bool:
    return _run_matches_full_lane(run, source_sha) and type(run.get("id")) is int


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repository", required=True, help="GitHub owner/name from GITHUB_REPOSITORY")
    parser.add_argument("--sha", required=True, help="Full 40-character checked-out source commit SHA")
    arguments = parser.parse_args(argv)

    if not arguments.repository or "/" not in arguments.repository:
        print("same-SHA Android gate: --repository must be owner/name", file=sys.stderr)
        return 2
    if SHA_PATTERN.fullmatch(arguments.sha) is None:
        print("same-SHA Android gate: --sha must be a full 40-character commit hash", file=sys.stderr)
        return 2

    try:
        raw_runs = _gh_api(_workflow_runs_endpoint(arguments.repository, arguments.sha))
        workflow_runs = _flatten_collection(raw_runs, "workflow_runs")
        jobs_by_run: dict[int, list[dict[str, Any]]] = {}
        for run in workflow_runs:
            if not _is_full_candidate(run, arguments.sha):
                continue
            run_id = run["id"]
            raw_jobs = _gh_api(_jobs_endpoint(arguments.repository, run_id))
            jobs_by_run[run_id] = _flatten_collection(raw_jobs, "jobs")
    except (OSError, RuntimeError) as exc:
        print(f"same-SHA Android gate: {exc}", file=sys.stderr)
        return 2

    passing_run, errors = validate_android_acceptance_evidence(
        arguments.sha,
        workflow_runs,
        jobs_by_run,
    )
    if passing_run is None:
        for error in errors:
            print(f"::error title=Same-SHA Android acceptance prerequisite::{error}", file=sys.stderr)
        return 1

    run_id = passing_run["id"]
    attempt = passing_run.get("run_attempt", "unknown")
    print(
        "PASS: full API 35 Android acceptance prerequisite "
        f"run {run_id} (attempt {attempt}) succeeded on source SHA {arguments.sha}."
    )
    for job_name in REQUIRED_JOB_NAMES:
        print(f"  - completed/success: {job_name}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
