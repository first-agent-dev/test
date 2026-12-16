# I06 Slice 1 — Product-defect fix follow-up

**Date:** 2026-12-14 (local)  
**Repository:** `/home/user/byezapret`, branch `arena/b475b162-test`, HEAD `5eae740`  
**Scope:** implement confirmed product defects from `i06-slice1-adversarial-review.md`; no commit created. Existing staged, unstaged, and untracked I06 work was preserved; no `git add -A` was run.

## Fixes made

1. **Shade vote attribution:** `ShadeActionRouter` now always runs the shared `VoteGuard` for vote actions, including `NONE`; an active/rendered run-ID match alone can no longer admit an unattributed vote. The positive test uses a verified READY attribution/config token and the same selector also checks fail-closed `NONE`.
2. **Clear durability/order:** `DpiTelemetryJournal.clear()` serializes against the single-writer persistence lock, invalidates older snapshots, clears memory and durable storage in order, reports a Boolean outcome, and marks health degraded if persistence fails/throws. A successful Clear resets telemetry-derived health counters; Diagnostics surfaces failure using a string resource. A latch-controlled race test proves an older in-flight snapshot cannot repopulate cleared history.
3. **HEV segment metrics:** `VpnModeService` now retains the sampled delta (previously only consumed the pair's RX edge), validates that the source segment is still current, and rejects stale segment callbacks. The segment coordinator accumulates valid non-rebased 4–10 s field deltas with saturation and closes them into self-contained `txPackets/txBytes/rxPackets/rxBytes/sampleCount` payloads. Each close drains the accumulator; a changed segment rebases the sampler before further attribution.
4. **Switch transition telemetry and rollback gap:** `EngineOrchestrator` now emits typed per-transaction `STARTED`, `TARGET_SELECTED`, `GAP_OPEN`, `COMMITTED`, `ROLLBACK_STARTED`, `ROLLED_BACK`, and terminal outcomes with opaque aliases, latency, and expected-gap state. Post-READY rollback reopens the guard gap before dispatch; successful rollback closes it. Switch and accepted vote events are treated as critical journal rows.
5. **Vote mutation truth:** accepted vote telemetry is built from `FeedbackToggleOutcome`, so the persisted mutation is `SET`, `REPLACED`, or `CLEARED`; clear exports `voteKind=CLEARED`. Both Activity and shade provide the strategy alias captured by the accepted vote. Export remaps aliases per report and allowlists the new typed fields; persistence failure still emits nothing.
6. **RX-zero trigger:** streak detection is based on `rxBytes == 0` only; packet-only, zero-byte traffic remains classifiable as `OTHER_QUIESCENT`.

P3 Share/provider and UI-ownership deviations from the review were not changed; no ADR architecture decision was silently amended.

## TDD and mutation evidence

New assertions were first run against the known-bad behavior and failed:

- Shade: expected `Drop`, got `Vote(group=youtube, vote=CONFIRMED)` when attribution was `NONE`.
- Clear: `clear must fence the in-flight older snapshot` failed; the former Clear returned while the prior write was blocked.
- RX-zero: the positive packet-count/zero-byte case failed to open the expected window.
- HEV accumulator (temporary no-op): expected totals, received zero.
- Vote mapping (temporary requested-vote mapping): expected `CLEARED`, received `CONFIRMED`.
- Switch telemetry (producer absent): expected transaction phases, received an empty list.

The focused RED/GREEN transcript and restored mutation results are recorded in `run-logs/i06-runtime-fix-mutations.log`. Producer and caller-edge mutations were all killed: shade guard, writer fence, RX-byte predicate, HEV accumulator, vote mapping, switch producer, real `VpnModeService` delta caller, and accepted-vote builder caller. Every mutated source file was restored before the final verification run.

The added behavioral assertions were folded into existing plan-listed exact selectors; no selector-name drift or CI workflow edit was needed. `test_plan_consistency.py` also protects the production HEV and vote caller edges, including source-segment validation.

## Verification

- `/home/user/tools/i06_build.sh compile` — completed without compiler errors.
- All 151 exact selectors in `.github/scripts/summarize_jvm_test_results.py` — **151 passed, 0 failed** (host harness).
- Full Python acceptance suite: `python3 -m pytest -q worklogs/android-dpi-tg-bypass/acceptance/tests` — **154 passed, 18 subtests passed**.
- Focused I06 plan consistency: **34 passed, 5 subtests passed**.
- `git diff --check` and `git diff --cached --check` — clean.

**Not run / still open:** Android Gradle assemble/lint/unit-test tasks (SDK location remains absent per the recorded prior attempt), Android instrumentation, native Android build, hosted CI, USB/device Wi-Fi/LTE cohorts, and P0-TEL reviewer/device closeout. These fixes do not retroactively satisfy the pre-implementation reviewer gate. No claims are made for those layers.
