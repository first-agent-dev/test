# Adversarial finding schema

Use one stable finding ID per independent root cause. Keep separate defects separate even when they share a file. Group findings only when one coherent correction resolves the same cause.

## Required fields

- **ID and title:** stable ID, concise observable behavior, and short root-cause label.
- **Impact:** Critical / High / Medium / Low / Informational, with app-specific user, data, security, privacy, availability, or compatibility rationale.
- **Reachability:** real caller/Android entry point, required state or privilege, supported device/API/config, user action, and affected population.
- **Confidence:** High / Medium / Low, justified by direct source, reproducible test, runtime evidence, and any missing evidence.
- **Production status:** Confirmed / Probable / Needs clarification / Not a defect / Hardening.
- **Priority:** P0–P4, with a brief rationale combining impact, reachability, confidence, urgency, breadth, and fix cost. Do not derive priority mechanically from impact alone.
- **Exact behavior and root cause:** actual current behavior, not intent inferred from comments.
- **Source location and revision:** file/line or symbol and the reviewed commit/SHA; distinguish current code from historical snapshots.
- **Affected path and preconditions:** caller → owner/state → async or external effect → user/caller observation, including the state needed to reach it.
- **Concrete impact:** what a user, stored state, service, network path, or security boundary experiences.
- **Evidence/reproduction:** test/selector/run/artifact or source-level interleaving; label absent runtime evidence explicitly.
- **Proposed correction:** smallest coherent owner-boundary change that preserves settled contracts.
- **Regression test:** exact existing/new test ID and layer, with the behavior that should fail before the correction. Include producer/caller mutations when safe and useful.
- **Disposition/status:** Open, fixed-unverified, verified-fixed, rejected, or blocked; include the next action and date when the project uses a chronological ledger.

## Status rules

- `Confirmed` requires a production-reachable path, settled contract/invariant violation or concrete impact, and direct/reproducible evidence.
- `Probable` means strong evidence exists but one material runtime/platform/config fact remains unverified; name the fact and test that resolves it.
- `Needs clarification` means behavior or policy is not settled; record the focused owner decision and options, and do not implement a guessed policy.
- `Not a defect` records why the path is unreachable, guarded, out of production scope, or has no relevant impact.
- `Hardening` is defense-in-depth or cleanup without a demonstrated production failure; keep severity and scope modest.

A missing preferred pattern is not itself a defect. A non-reproduced race can still be probable when a concrete interleaving is proven, but runtime evidence and confidence must be stated accurately.
