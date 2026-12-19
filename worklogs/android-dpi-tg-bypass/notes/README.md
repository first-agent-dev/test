# `notes/` — index

Read `../roadmap.md`, then the active increment, `../acceptance/tests/README.md`, and this index. The V2 workflow memo is mandatory for future sessions.

## Normative

| File | Role |
|---|---|
| `agent-planning-v2.md` | Future-session working memo applying the user's AI-NATIVE-PLAN-V2 rules to this Android project; explicitly notes docs-only checkout limits. |
| `../../../.github/skills/github-actions-runners/SKILL.md` | Imperative procedure for triggering this repo's GitHub-hosted Android workflows, reading failures, downloading reports and changing runner configuration. |
| `artifact-schema-and-grammar.md` | Planning artifact layout, metadata, traceability and Android selector rules. |
| `invariants-and-contracts.md` | Stable INV registry. Increment files own CTs and exact TEST-ID mapping. |
| `open-questions.md` | Q#/RK# decisions and remaining measurement/evidence gates. |
| `adr-0001-lab-strategy-search-and-telemetry.md` | **Canonical ADR v1.4** for active I06: telemetry attribution/HEV rebase, Q65–Q67 rollback-handoff/request/report contracts (Q64 superseded), isolated Lab, curated Search, Plan v2, explicit Apply, privacy and staged P0/R1/R2/R3 gates. |
| `lab-architecture-walking-skeleton-mvp.md` | Subordinate Design appendix v1.3 with detailed schedules, AST/argv examples and calculations; ADR wins on conflict. |

## Research and records

| File | Role |
|---|---|
| `adversarial-review-switch-telemetry-2026-12-17.md` | Historical source-grounded adversarial review of Next/switch concurrency, status-query interleavings, notification/PendingIntent delivery, process-death recovery and a proposed 1000-event report. Review snapshot only; Q64–Q66 are subsequently decided in open-questions/ADR and adopted in active I06. Its source findings are not incident causality, and no code or I06 contract had changed at the time of the review. |
| `engine-start-refusal-architecture-2026-12-17.md` | Source-based senior design review of early `ACTION_START` refusal in `:engine`. Recommends a request-scoped typed rejection separate from accepted-run lifecycle events, preserving the live owner and using existing `ResultReceiver`/dispatch identity; also distinguishes the user's strategy/DomainSet inputs from the Lab's built-in probe catalog and records the incomplete shade Next path. Recommendation only; no new product contract or device proof. |
| `adversarial-audit-tg-contour-2026-12-02.md` | **Independent adversarial audit of the TG contour (SLICE-I04-4), written after the handoff below.** Re-verifies handoff R1-R8 against a fresh download of `Flowseal/tg-ws-proxy` v1.12.0 and `okhttp` `parent-4.12.0`, then adds findings A-0..A-12: the `H2 media slot timeout` misclassification, the inherited 10 s H2 write timeout, the unproven idle-cut diagnosis, the corrected connect worst case (62-86 s / 16-19 dials, not 158 s / 48), the real CF_WS↔H2 scheme coupling, the false "upstream has no fake-TLS" premise, the cancellation predicate that cannot see a remote FIN, and the staleness of `tg-transport-model.py` E5/E6. Ends with 13 ROI-ranked recommendations, 10 JVM tests with their RED-on-parent reason, a field protocol, and 9 falsifiable predictions. Analysis only; no production code changed. |
| `handoff-tg-contour-state-2026-12-02.md` | **Current-state handoff for the TG contour (SLICE-I04-4).** Self-contained consolidation at `cddf5ed`: what is done and owed, the five device runs across two networks, a defect register R1-R8 whose every recommendation is cited three ways (device log, upstream v1.12.0 source, this repo's source and contract clause), a code-verified logcat error taxonomy, a re-verified upstream/okhttp reference sheet with a re-download recipe, the claims this review **withdrew** (notably Q39's in-session-recovery premise), a line-number-verified code map, executable instructions for the owed mutation check / DoD (2)-(5) / `e2e` result rows, the sandbox and git traps, and the immediate next actions. Read this before the long review. |
| `research-three-projects.md` | Source-based feature inventory of ByeByeDPI, tg-ws-proxy and zapret-discord-youtube. |
| `research-android-forks-and-community.md` | Android fork/community evidence and architecture trade-offs. |
| `research-strategy-engines-and-technology.md` | Runtime/technology research and upstream integration choices. |
| `research-automated-strategy-search.md` | Search methodology, evidence limits, YouTube oracle and on-device experiment context. |
| `adversary-review-tg-transport-ideas-2026-12-01.md` | Adversarial review of nine proposed I04 TG-transport improvements against repo source, `Flowseal/tg-ws-proxy@3fc8b9e` and `okhttp@parent-4.12.0`; lists the P0/P1/P2 defects found instead. Section 10 cross-checks a second agent's parallel review of the same nine ideas: what it confirmed (integrated), what it got wrong (refuted with citations), what it missed, and the E4 model error it exposed in this report. Analysis only, no production code changed. |
| `implementation-review-slice-i04-4-2026-12-01.md` | Adversarial implementation review of `SLICE-I04-4` at `868620b` (branch `arena/7f2363ac-test`): what holds up in source, nine defects with upstream/OkHttp citations and fixes, a test-sensitivity audit (including a fixture edit that silenced a real product race), an evidence audit of the committed run-logs, and two self-reported plan defects. Escalations: `Q39`, `Q40`, `Q41`. All code fixes are UNVERIFIED - no JVM in the review sandbox. |
| `tg-transport-model.py` | Companion analysis model (not product code) for the review above: Python port of `TgDomainBalancer`/`TgTransportChain` control flow plus dispatcher-starvation arithmetic; experiments E1–E7. Run `python3 tg-transport-model.py`. |
| `../ledger.md` | Append-only decisions, source claims, commands and results. |
| `../acceptance/tests/README.md` | Test inventory and execution/admission policy; currently no product test runner in this checkout. |
| `../e2e/parallel-contours.md` | Target-device and provider E2E procedure; planned and not run unless dated evidence says otherwise. |

## Where to look

- **Active I06 architecture and execution:** `adr-0001-lab-strategy-search-and-telemetry.md` → `../increments/increment-06-telemetry-lab-and-staged-apply.md`.
- **Current TG-contour state and next actions: `handoff-tg-contour-state-2026-12-02.md`** (newest consolidation; supersedes nothing but is the entry point).
- Project objective/dependencies/status: `../roadmap.md`.
- Slice contracts and test mapping: `../increments/increment-*.md` (active increment is detailed).
- Open product choices or pending measurements: `open-questions.md`.
- Invariants: `invariants-and-contracts.md`.
- Session rules: `agent-planning-v2.md`.

- Updated Category 2/3 recommendations and LTE media-host protocol: `category-2-3-tg-plan-2026-12-02.md` (telemetry host gate pending).
