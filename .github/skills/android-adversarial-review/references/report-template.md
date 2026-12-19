# Android adversarial review handoff

## Scope and reviewed revision

- **Mode:** review-only / review+fix / release validation
- **Branch and SHA:**
- **Task/contracts/invariants:**
- **Files and production paths reviewed:**
- **Pre-existing work preserved:**

## Findings (ranked)

For each finding, use the fields in `finding-schema.md`. Separate confirmed defects from probable issues, clarification blockers, rejected leads, and hardening opportunities. State exact source locations and production reachability.

## Changes made

- Finding ID → files changed → correction/test added.
- Commit SHA, if committed; otherwise state that changes remain uncommitted.

## Verification evidence

| Layer | Exact command/run/device/API/SHA | Result | Evidence and limitations |
|---|---|---|---|
| JVM | | PASS / FAIL / ERROR / NOT RUN | |
| Android instrumentation | | PASS / FAIL / ERROR / NOT RUN | |
| Physical device | | PASS / FAIL / ERROR / NOT RUN | |
| Build/lint/release artifact | | PASS / FAIL / ERROR / NOT RUN | |
| CI | | run URL/ID and exact tested SHA | |

Do not infer that an unrun selector, test layer, or device gate passed. Distinguish product assertions from infrastructure, instrumentation, selector-collection, and artifact-transport failures.

## Open questions and next action

- Decision needed, if any:
- Exact next test or owner action:
- Remaining gates:
