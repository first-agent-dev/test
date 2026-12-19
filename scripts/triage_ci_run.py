#!/usr/bin/env python3
"""Triage a failing CI run: environment degradation vs product signal.

Codifies the evidence ladder (android-increment-workflow SKILL.md, "CI evidence
forensics"): annotations first, durable per-test bundles second, then a
signature match against scripts/triage_signatures.json. One degraded run is
never a product verdict; this tool prints the classification WITH the evidence
it matched, so any agent can repeat the reasoning instead of improvising.

Usage:
    scripts/triage_ci_run.py <run-id>                 # live via gh api + repo bundles
    scripts/triage_ci_run.py --annotations-file F     # offline (tests / replay)
    options: --bundle-dir DIR  --signatures PATH  --json

Exit codes (agent action contract):
    0  ENV-DEGRADED   platform explains the failure — do not chase product code;
                      re-run later or re-qualify the environment first
    1  PRODUCT        product assertion failure with qualified environment —
                      trace to contract and fix code
    2  INCONCLUSIVE   mixed/absent signals — gather more evidence (bundle, logs)
    3  tool error (bad arguments, gh/network failure)
"""

from __future__ import annotations

import argparse
import json
import re
import subprocess
import sys
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

EXIT_ENV = 0
EXIT_PRODUCT = 1
EXIT_INCONCLUSIVE = 2
EXIT_TOOL = 3

REPO_ROOT = Path(__file__).resolve().parent.parent
DEFAULT_SIGNATURES = Path(__file__).resolve().parent / "triage_signatures.json"

STRONG_SIGNATURES = frozenset({
    "preflight-timeout", "adb-transport", "tool-exit-127",
    "setup-environment", "system-service-crash",
})

PRODUCT_ASSERTION = re.compile(
    r"(^FAIL [\w.]+#\w+|AssertionError|junit\.framework\.AssertionFailedError)")
BUNDLE_BUDGET_BYTES = 2_000_000


@dataclass(frozen=True)
class Signature:
    id: str
    pattern: str
    note: str

    def matched(self, corpus: str) -> bool:
        return re.search(self.pattern, corpus) is not None


@dataclass
class Verdict:
    kind: str
    matched_signatures: list[str] = field(default_factory=list)
    product_assertions: list[str] = field(default_factory=list)
    reasons: list[str] = field(default_factory=list)


def load_signatures(path: Path) -> list[Signature]:
    doc = json.loads(path.read_text(encoding="utf-8"))
    if doc.get("schema") != 1:
        raise ValueError(f"{path}: unsupported schema {doc.get('schema')!r}")
    signatures = []
    for raw in doc.get("signatures", []):
        signatures.append(Signature(
            id=str(raw["id"]), pattern=str(raw["pattern"]), note=str(raw["note"])))
    if not signatures:
        raise ValueError(f"{path}: empty signature list")
    return signatures


def classify(corpus: str, signatures: list[Signature]) -> Verdict:
    """Classify one corpus (annotations + bundle text) into a verdict."""
    verdict = Verdict(kind="INCONCLUSIVE")
    for signature in signatures:
        if signature.matched(corpus):
            verdict.matched_signatures.append(signature.id)
    verdict.product_assertions = [
        line.strip()[:200]
        for line in corpus.splitlines()
        if PRODUCT_ASSERTION.search(line)
    ][:5]
    assertion_present = bool(verdict.product_assertions)
    strong = [s for s in verdict.matched_signatures if s in STRONG_SIGNATURES]
    weak = [s for s in verdict.matched_signatures if s not in STRONG_SIGNATURES]

    if strong:
        verdict.kind = "ENV-DEGRADED"
        verdict.reasons.append(
            "strong environment signature(s): " + ", ".join(strong))
    elif len(verdict.matched_signatures) >= 2:
        verdict.kind = "ENV-DEGRADED"
        verdict.reasons.append(
            "multiple environment signatures: " + ", ".join(weak))
    elif assertion_present and not verdict.matched_signatures:
        verdict.kind = "PRODUCT"
        verdict.reasons.append("product assertion present, environment clean")
    elif assertion_present and weak:
        verdict.kind = "INCONCLUSIVE"
        verdict.reasons.append(
            "product assertion present with only a weak environment hint "
            f"({', '.join(weak)}): re-qualify before blaming code")
    elif verdict.matched_signatures:
        verdict.kind = "INCONCLUSIVE"
        verdict.reasons.append(
            f"single weak environment hint ({', '.join(weak)}), no assertion")
    else:
        verdict.reasons.append("no signatures matched and no product assertion")
    return verdict


def read_bundle_texts(bundle_dir: Path) -> str:
    chunks: list[str] = []
    budget = BUNDLE_BUDGET_BYTES
    for path in sorted(bundle_dir.rglob("*.txt")):
        if budget <= 0:
            break
        data = path.read_bytes()[:budget]
        budget -= len(data)
        chunks.append(data.decode("utf-8", errors="replace"))
    return "\n".join(chunks)


def gh_json(args: list[str]) -> Any:
    result = subprocess.run(
        ["gh", *args], capture_output=True, text=True, check=False)
    if result.returncode != 0:
        raise RuntimeError(f"gh {' '.join(args)}: {result.stderr.strip()[:300]}")
    return json.loads(result.stdout or "null")


def fetch_run_corpus(run_id: str, bundle_dir: Path | None) -> str:
    repo = gh_json(["repo", "view", "--json", "nameWithOwner"])["nameWithOwner"]
    jobs = gh_json([
        "api", "--paginate",
        f"repos/{repo}/actions/runs/{run_id}/jobs",
    ])
    parts: list[str] = []
    for job in jobs.get("jobs", []):
        parts.append(f"JOB {job.get('name')} conclusion={job.get('conclusion')}")
        for step in job.get("steps", []):
            parts.append(
                f"STEP {step.get('name')} conclusion={step.get('conclusion')}")
        if job.get("conclusion") == "failure":
            annotations = gh_json([
                "api", "--paginate",
                f"repos/{repo}/check-runs/{job['id']}/annotations",
            ])
            for annotation in annotations or []:
                parts.append(str(annotation.get("message", "")))
    if bundle_dir is None:
        candidate = REPO_ROOT / (
            "worklogs/android-dpi-tg-bypass/acceptance/run-logs")
        bundles = sorted(candidate.glob(f"ci{run_id}-attempt-*"))
        bundle_dir = bundles[-1] if bundles else None
    if bundle_dir is not None and bundle_dir.is_dir():
        parts.append(read_bundle_texts(bundle_dir))
    return "\n".join(parts)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("run_id", nargs="?", help="CI run id (live mode)")
    parser.add_argument("--annotations-file",
                        help="offline: file with annotation/log text")
    parser.add_argument("--bundle-dir", type=Path,
                        help="extra bundle directory to fold into the corpus")
    parser.add_argument("--signatures", type=Path, default=DEFAULT_SIGNATURES)
    parser.add_argument("--json", action="store_true", help="machine output")
    args = parser.parse_args(argv)

    if args.run_id is None and args.annotations_file is None:
        parser.error("pass a run id (live) or --annotations-file (offline)")
    try:
        signatures = load_signatures(args.signatures)
    except (OSError, ValueError, KeyError) as error:
        print(f"tool error: {error}", file=sys.stderr)
        return EXIT_TOOL

    try:
        if args.annotations_file is not None:
            corpus = Path(args.annotations_file).read_text(encoding="utf-8")
            if args.bundle_dir is not None:
                corpus += "\n" + read_bundle_texts(args.bundle_dir)
        else:
            corpus = fetch_run_corpus(str(args.run_id), args.bundle_dir)
    except (OSError, RuntimeError, json.JSONDecodeError, KeyError) as error:
        print(f"tool error: {error}", file=sys.stderr)
        return EXIT_TOOL

    verdict = classify(corpus, signatures)
    if args.json:
        print(json.dumps({
            "kind": verdict.kind,
            "matched_signatures": verdict.matched_signatures,
            "product_assertions": verdict.product_assertions,
            "reasons": verdict.reasons,
        }, ensure_ascii=False, indent=2))
    else:
        print(f"VERDICT: {verdict.kind}")
        for reason in verdict.reasons:
            print(f"  reason: {reason}")
        for signature_id in verdict.matched_signatures:
            print(f"  env-signature: {signature_id}")
        for assertion in verdict.product_assertions:
            print(f"  assertion: {assertion}")
    return {
        "ENV-DEGRADED": EXIT_ENV,
        "PRODUCT": EXIT_PRODUCT,
        "INCONCLUSIVE": EXIT_INCONCLUSIVE,
    }[verdict.kind]


if __name__ == "__main__":
    sys.exit(main())
