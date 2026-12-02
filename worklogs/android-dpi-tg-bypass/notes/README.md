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
| `adversarial-audit-tg-contour-2026-12-02.md` | **Independent adversarial audit of the TG contour (SLICE-I04-4), written after the handoff below.** Re-verifies handoff R1-R8 against a fresh download of `Flowseal/tg-ws-proxy` v1.12.0 and `okhttp` `parent-4.12.0`, then adds findings A-0..A-12: the `H2 media slot timeout` misclassification, the inherited 10 s H2 write timeout, the unproven idle-cut diagnosis, the corrected connect worst case (62-86 s / 16-19 dials, not 158 s / 48), the real CF_WS↔H2 scheme coupling, the false "upstream has no fake-TLS" premise, the cancellation predicate that cannot see a remote FIN, and the staleness of `tg-transport-model.py` E5/E6. Ends with 13 ROI-ranked recommendations, 10 JVM tests with their RED-on-parent reason, a field protocol, and 9 falsifiable predictions. Analysis only; no production code changed. |
| `handoff-tg-contour-state-2026-12-02.md` | **Current-state handoff for the TG contour (SLICE-I04-4).** Self-contained consolidation at `cddf5ed`: what is done and owed, the five device runs across two networks, a defect register R1-R8 whose every recommendation is cited three ways (device log, upstream v1.12.0 source, this repo's source and contract clause), a code-verified logcat error taxonomy, a re-verified upstream/okhttp reference sheet with a re-download recipe, the claims this review **withdrew** (notably Q39's in-session-recovery premise), a line-number-verified code map, executable instructions for the owed mutation check / DoD (2)-(5) / `e2e` result rows, the sandbox and git traps, and the immediate next actions. Read this before the long review. |
| `research-telegram-transport-and-blocking-2026-12-02.md` | **Вводный ресёрч (RU) по TG-транспорту, блокировкам в РФ и обходу через `tg-ws-proxy`.** Как MTProto ездит поверх TCP/HTTP/WebSocket, что такое DC и медиа-DC, как устроена обфускация и 64-байтный init, что доказуемо про блокировки из наших логов и документации апстрима (и что - внешний контекст), четыре ступени лестницы апстрима (DIRECT_WS, CF Worker, CfProxy, H2-медиа) плюс fake-TLS с защитой от активного пробирования, иерархия pool-lane-channel-request, **десять схем десяти разных типов** (луковица слоёв, матрица наблюдаемости, deployment, timeline, sequence, decision tree, дерево объектов, state machine, dataflow, component) с мета-таблицей «какой тип для чего», таблица «взяли / адаптировали / сознательно не взяли» с причинами и ссылками, простые мысленные модели и рецепт перепроверки источников. Вносит корректировку в `Q44` (fake-TLS у апстрима **есть**) и открывает `Q50` (выравнивание WS-фреймов по границам пакетов MTProto, `MsgSplitter`). |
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

- **Current TG-contour state and next actions: `handoff-tg-contour-state-2026-12-02.md`** (newest consolidation; supersedes nothing but is the entry point).
- Project objective/dependencies/status: `../roadmap.md`.
- Slice contracts and test mapping: `../increments/increment-*.md` (active increment is detailed).
- Open product choices or pending measurements: `open-questions.md`.
- Invariants: `invariants-and-contracts.md`.
- Session rules: `agent-planning-v2.md`.

- Updated Category 2/3 recommendations and LTE media-host protocol: `category-2-3-tg-plan-2026-12-02.md` (telemetry host gate pending).
