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

## Research and records

| File | Role |
|---|---|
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

- Project objective/dependencies/status: `../roadmap.md`.
- Slice contracts and test mapping: `../increments/increment-*.md` (active increment is detailed).
- Open product choices or pending measurements: `open-questions.md`.
- Invariants: `invariants-and-contracts.md`.
- Session rules: `agent-planning-v2.md`.
