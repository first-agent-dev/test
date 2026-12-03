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
| `root-cause-upstream-parity-gap-2026-12-02.md` | **Retrospective (RU): why the port looks like «half of upstream».** Evidence-based answer: the inventory existed twice (F-TG1-F-TG15 in `research-three-projects.md` §2.1-2.2 and the P0/P1/P2 divergence catalogue in `adversary-review-tg-transport-ideas-2026-12-01.md` §2/§5), «take the whole src» was examined and rejected with reasons (no Python runtime on Android; embedded Python rejected for size/battery/Play policy), and the actual break is a **seam**: items recorded as a `Take` row or as a prose divergence row but never promoted to a numbered P/Q/CT/§Deferred entry have no owner, so they are neither built nor formally dropped. Contains the F-TG tally against code at `e5ae3e5`, the P2 status tally (4 closed / 5 deferred / 1 as Q49 / **2 without status**), the list of items recorded-as-fact-but-unassigned, the OkHttp substitution whose cost was never written down (ARCH-TG-3 overriding the research advice «WS framing must be raw»), and four process rules. Also records this agent's own repeat of the failure: Q51 was opened on top of an already-rejected idea, and a `client_setup` equivalent was wrongly reported missing despite CT-I04-4.4(a). Analysis only; no production code changed. |
| `research-three-projects.md` | Source-based feature inventory of ByeByeDPI, tg-ws-proxy and zapret-discord-youtube. **§2.2 holds the F-TG1-F-TG15 `Take/Adapt/Reject` inventory of upstream tg-ws-proxy - see the cross-index below before treating any upstream mechanism as unknown.** |
| `research-android-forks-and-community.md` | Android fork/community evidence and architecture trade-offs. |
| `research-strategy-engines-and-technology.md` | Runtime/technology research and upstream integration choices. |
| `research-automated-strategy-search.md` | Search methodology, evidence limits, YouTube oracle and on-device experiment context. |
| `adversary-review-tg-transport-ideas-2026-12-01.md` | Adversarial review of nine proposed I04 TG-transport improvements against repo source, `Flowseal/tg-ws-proxy@3fc8b9e` and `okhttp@parent-4.12.0`; lists the P0/P1/P2 defects found instead. Section 10 cross-checks a second agent's parallel review of the same nine ideas: what it confirmed (integrated), what it got wrong (refuted with citations), what it missed, and the E4 model error it exposed in this report. Analysis only, no production code changed. |
| `implementation-review-slice-i04-4-2026-12-01.md` | Adversarial implementation review of `SLICE-I04-4` at `868620b` (branch `arena/7f2363ac-test`): what holds up in source, nine defects with upstream/OkHttp citations and fixes, a test-sensitivity audit (including a fixture edit that silenced a real product race), an evidence audit of the committed run-logs, and two self-reported plan defects. Escalations: `Q39`, `Q40`, `Q41`. All code fixes are UNVERIFIED - no JVM in the review sandbox. |
| `tg-transport-model.py` | Companion analysis model (not product code) for the review above: Python port of `TgDomainBalancer`/`TgTransportChain` control flow plus dispatcher-starvation arithmetic; experiments E1–E7. Run `python3 tg-transport-model.py`. |
| `../ledger.md` | Append-only decisions, source claims, commands and results. |
| `../acceptance/tests/README.md` | Test inventory and execution/admission policy; currently no product test runner in this checkout. |
| `../e2e/parallel-contours.md` | Target-device and provider E2E procedure; planned and not run unless dated evidence says otherwise. |

## Cross-index of registers (READ THIS BEFORE OPENING A QUESTION)

The project numbers the same upstream mechanisms four different ways, in four files, and nothing used to link them. That
seam is where features were lost (`root-cause-upstream-parity-gap-2026-12-02.md` §3.1, §3.5). **Rule: before writing
«mechanism X is missing / undecided / newly found», grep all four registers** - `research-three-projects.md` §2.2 (F-TG#),
`adversary-review-tg-transport-ideas-2026-12-01.md` §0/§2/§5 (idea #, P0/P1/P2.#), `../roadmap.md` §Deferred Items, and
`open-questions.md` (Q#) - and cite what you find. A new document must either reference an existing ID or add a row here.

| Topic (upstream mechanism) | F-TG | P#.# / idea | Q# | §Deferred row | CT / step | Status |
|---|---|---|---|---|---|---|
| FakeTLS (`fake_tls.py`, `ee` links) | F-TG8 | - | **Q52** | - | - | **LOST - no record; `ee` links still emitted** |
| Upstream test suite as oracle | F-TG15 | - | Q52 | - | - | **LOST - no record** |
| CF-worker rung (`/apiws?dst=&dc=`) | F-TG4 | §2 row | - | - | - | **UNASSIGNED** |
| CF-domain stickiness + shuffle (`balancer.py`) | F-TG5 | §2.1 | - | - | - | **UNASSIGNED** |
| OkHttp follows redirects, upstream does not | - | §2 row, idea 9 | - | - | - | **UNASSIGNED** (idea 9 covered `http://`->`https://` only) |
| Test DC (`dc>=10000`, `/apiws_test`) | F-TG13 | - | - | - | - | **UNASSIGNED** |
| `close()` ignores `offer(EOF_MARKER)` | - | **P2.5** | - | - | - | **NO STATUS** |
| preflight accepts 405/501, POST treats 405 as fatal | - | **P2.6** | - | - | - | **NO STATUS** (maybe closed by CT-I04-4.2 - verify) |
| MTProto packet framing on the WS legs (`MsgSplitter`) | - | P2.8/P2.9/P2.10 | **Q50** | «H2 Replay Engine + framer parity» | - | DEFERRED (I05+) + Q50 open |
| SNI fronting (`sprinthost.ru`) | - | **idea 6** | Q51 (closed dup) | named in preamble | - | **REJECTED «Отклонить в V1»** |
| 24/7 pre-created WS pool | F-TG6 | **idea 5** | - | preamble + «Background connection prober» | - | **REJECTED**; bounded prober DEFERRED (I05+) |
| H2 timeouts (callTimeout vs read/write) | - | P0.1 (R1/A-2) | Q47 (resolved) | - | CT-I04-5.1 | DONE |
| Dial cancellation when the client left (`client_setup`) | - | P0.3 | - | - | CT-I04-4.4(a) | DONE (`isCancelled`) |
| DC IP table + dc203 | F-TG11 | P2.3 | - | - | CT-I04-4.4(e) | DONE |
| Second direct media host (`kws{dc}-1`) | - | P2.1 | - | - | CT-I04-4.4(f) | DONE |
| `/api` reply validation (HTML, length, alignment) | - | **P2.7** | - | - | CT-I04-4.2 | DONE |
| Two independent TLS-preference flags | - | P2.2 | **Q49** | - | CT-I04-4.3c | OPEN as Q49 |
| Reply-queue overflow policy | - | P2.4 | - | «H2 reply-queue overflow policy» | - | DEFERRED (I05+) |
| WS keep-alive / dead-peer detection | - | P2.11/P2.12 | **Q43** | «WS keep-alive and dead-peer detection» | - | DEFERRED; ping removed for parity |
| CF-domain list refresh | F-TG5 | §2 row | Q6 | «Manual CF-Domain List Refresh» | - | DEFERRED (I06, manual only) |
| Log domain masking granularity | - | P1.4 | - | «Domain-masking granularity» | needs CT-I04-1.2 revision | DEFERRED (I05+) |

Legend: **LOST** = a `Take` decision with no record anywhere downstream; **UNASSIGNED** = recorded as a fact/divergence but
never given a number, owner or entry condition; **NO STATUS** = has a number but no plan/deferred/question entry;
DONE / DEFERRED / REJECTED / OPEN as named.

## Where to look

- **Current TG-contour state and next actions: `handoff-tg-contour-state-2026-12-02.md`** (newest consolidation; supersedes nothing but is the entry point).
- **Why the port covers only part of upstream, and which items are lost/unassigned: `root-cause-upstream-parity-gap-2026-12-02.md`** plus the cross-index above.
- Project objective/dependencies/status: `../roadmap.md` (its §Deferred Items is one of the four registers - check it before opening a Q).
- Slice contracts and test mapping: `../increments/increment-*.md` (active increment is detailed).
- Open product choices or pending measurements: `open-questions.md`.
- Invariants: `invariants-and-contracts.md`.
- Session rules: `agent-planning-v2.md`.

- Updated Category 2/3 recommendations and LTE media-host protocol: `category-2-3-tg-plan-2026-12-02.md` (telemetry host gate pending).
