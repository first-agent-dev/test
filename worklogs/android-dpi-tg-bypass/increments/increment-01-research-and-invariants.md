---
Plan-Format: AI-NATIVE-PLAN-V2
Increment-ID: RM-android-bypass-I01
Roadmap-ID: RM-android-bypass
status: COMPLETE
dependencies: []
---

# I01 — Research and invariant baseline (historical)

## Goal and scope

Create the documented research baseline for the three upstream projects, capture V1 constraints and decisions, and establish the project invariant and question records. This is a completed documentation increment only; it does not claim an Android app exists or that any Android behavior passed.

## Non-goals

Application code, device proof, app integration, or acceptance of runtime claims.

## Invariants

### INV-I01-1
TEXT: The planning baseline has linked source-grounded research, a stable invariant registry, decision/question tracker and append-only evidence record.
EVIDENCE: TEST_REQUIRED (documentation structure only)

## Scenario

### SCN-I01-1
PATH: Reviewer follows roadmap links to research, invariants, tracker and evidence.
TRIGGER: Review of the project plan.
OUTCOME: Referenced planning artifacts and initial research evidence exist; no code-completion claim is made.
CT-ID[]: [CT-I01-1.1]

## SLICE-I01-1: Record research and planning baseline

INTENT: Preserve completed docs-only research and decisions as historical context for I02.
DEPENDENCIES: None.
PRODUCTION PRODUCER: Planning artifacts in this project directory.
REAL CALLER / EDGE: A reader navigates from the roadmap to the referenced source-grounded documents and ledger.

CONTRACTS:
- CT-I01-1.1 [FUNCTIONAL] INV: INV-I01-1 — Roadmap links resolve to research, invariant, open-question and ledger artifacts; the ledger contains the initial research record E1–E15.

ACCEPTANCE:
- TEST-ID: TEST-I01-1.1 | CT: CT-I01-1.1 | SELECTOR: `python3 worklogs/android-dpi-tg-bypass/acceptance/tests/test_plan_consistency.py PlanConsistency.test_historical_research_artifacts_present`

KILL-TARGETS:
- CT-I01-1.1 | TEST-I01-1.1 | SITE: remove one linked baseline artifact or initial ledger evidence; test must fail.

STEP-EXIT-CHECKS:
- CHECK-I01-1.1 | STEP: STEP-I01-1.1 | TEST-ID[]: [TEST-I01-1.1]

- [x] STEP-I01-1.1: Record research and decisions. EXIT-CHECK: CHECK-I01-1.1; historical evidence E1–E15 is retained. The V2 consistency test is a current docs-structure check, not retroactive evidence that upstream behavior or Android runtime was tested.

## Evidence and limitation

The historical docs-only deliverable is recorded in `../ledger.md` E1–E15. I01 completion is not a product, app, device, integration or deployment PASS. No app code/test repository was present in the checked-out workspace during this replanning.
