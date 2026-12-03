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

Latest cross-reference/revision: **`adversarial-cross-reference-research-2026-12-02.md`**, full reading of the new research plus source checks and Category 1/2/3 mapping.

| File | Role |
|---|---|
| `adversarial-audit-tg-contour-2026-12-02.md` | **Independent adversarial audit of the TG contour (SLICE-I04-4), written after the handoff below.** Re-verifies handoff R1-R8 against a fresh download of `Flowseal/tg-ws-proxy` v1.12.0 and `okhttp` `parent-4.12.0`, then adds findings A-0..A-12: the `H2 media slot timeout` misclassification, the inherited 10 s H2 write timeout, the unproven idle-cut diagnosis, the corrected connect worst case (62-86 s / 16-19 dials, not 158 s / 48), the real CF_WS↔H2 scheme coupling, the false "upstream has no fake-TLS" premise, the cancellation predicate that cannot see a remote FIN, and the staleness of `tg-transport-model.py` E5/E6. Ends with 13 ROI-ranked recommendations, 10 JVM tests with their RED-on-parent reason, a field protocol, and 9 falsifiable predictions. Analysis only; no production code changed. |
| `handoff-tg-contour-state-2026-12-02.md` | **Current-state handoff for the TG contour (SLICE-I04-4).** Self-contained consolidation at `cddf5ed`: what is done and owed, the five device runs across two networks, a defect register R1-R8 whose every recommendation is cited three ways (device log, upstream v1.12.0 source, this repo's source and contract clause), a code-verified logcat error taxonomy, a re-verified upstream/okhttp reference sheet with a re-download recipe, the claims this review **withdrew** (notably Q39's in-session-recovery premise), a line-number-verified code map, executable instructions for the owed mutation check / DoD (2)-(5) / `e2e` result rows, the sandbox and git traps, and the immediate next actions. Read this before the long review. |
| `research-telegram-transport-and-blocking-2026-12-02.md` | **Вводный ресёрч (RU) по TG-транспорту, блокировкам в РФ и обходу через `tg-ws-proxy`.** Как MTProto ездит поверх TCP/HTTP/WebSocket, что такое DC и медиа-DC, как устроена обфускация и 64-байтный init, что доказуемо про блокировки из наших логов и документации апстрима (и что - внешний контекст), четыре ступени лестницы апстрима (DIRECT_WS, CF Worker, CfProxy, H2-медиа) плюс fake-TLS с защитой от активного пробирования, иерархия pool-lane-channel-request, **пятнадцать схем разных типов** (луковица слоёв, матрица наблюдаемости, deployment, timeline, sequence, decision tree, дерево объектов, state machine, dataflow, component) с мета-таблицей «какой тип для чего», таблица «взяли / адаптировали / сознательно не взяли» с причинами и ссылками, простые мысленные модели и рецепт перепроверки источников. Вносит корректировку в `Q44` (fake-TLS у апстрима **есть**) и открывает `Q50` (выравнивание WS-фреймов по границам пакетов MTProto, `MsgSplitter`). |
| `root-cause-upstream-parity-gap-2026-12-02.md` | **Retrospective (RU): why the port looks like «half of upstream».** Evidence-based answer: the inventory existed twice (F-TG1-F-TG15 in `research-three-projects.md` §2.1-2.2 and the P0/P1/P2 divergence catalogue in `adversary-review-tg-transport-ideas-2026-12-01.md` §2/§5), «take the whole src» was examined and rejected with reasons (no Python runtime on Android; embedded Python rejected for size/battery/Play policy), and the actual break is a **seam**: items recorded as a `Take` row or as a prose divergence row but never promoted to a numbered P/Q/CT/§Deferred entry have no owner, so they are neither built nor formally dropped. Contains the F-TG tally against code at `e5ae3e5`, the corrected P2 statuses (P2.5/P2.6 implemented; compound P2.11/P2.12 split), the list of items recorded-as-fact-but-unassigned, the OkHttp substitution whose cost was never written down (ARCH-TG-3 overriding the research advice «WS framing must be raw»), and four process rules. Also records this agent's own repeat of the failure: Q51 was opened on top of an already-rejected idea, and cancellation wiring was confused with complete remote-EOF/active-dial cancellation (still PARTIAL). Analysis only; no production code changed. |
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
| FakeTLS (`fake_tls.py`, `ee` links) | F-TG8 | - | **Q52** | - | - | **OPEN Q52** category 3 feature decision; ee dead surface in normal UI, not outgoing bypass |
| Upstream test suite as oracle | F-TG15 | - | Q52 | - | CT/TEST-ID required per seam | **OPEN recommendation** category 2 independent vectors for touched mechanisms; no full-port claim |
| CF-worker rung (`/apiws?dst=&dc=`) | F-TG4 | §2 row | - | - | - | **UNASSIGNED** |
| CF-domain stickiness + shuffle (`balancer.py`) | F-TG5 | old review §6 step 4.4 | Q45 | - | no implementation CT yet | **OPEN candidate** C3-1 until measured CF setup savings; shuffle separate, CR-13 |
| Redirect following disabled on production client | - | idea 9 / P0.5 | - | - | CT-I04-4.2(a), TgTransportResources | **DONE** (both follow flags false; WS-specific 302 regression proof separate) |
| Test DC (`dc>=10000`, `/apiws_test`) | F-TG13 | - | - | - | - | **UNASSIGNED** |
| EOF marker delivery on close | - | **P2.5** | - | - | STEP-I04-4.1 | **DONE** clear-then-offer; not a proof against every concurrent queue race |
| HEAD versus POST 405 semantics | - | **P2.6** | - | - | CT-I04-4.2 / STEP-I04-4.2 | **DONE** explicit TgH2ValidationTest; HEAD acceptance is not POST success |
| MTProto packet framing on the WS legs (`MsgSplitter`) | - | P2.8/P2.9/P2.10 | **Q50** | «H2 Replay Engine + framer parity» | - | DEFERRED (I05+) + Q50 open; C3-2 experiment, not H2-body-framer reuse |
| SNI fronting (`sprinthost.ru`) | - | **idea 6** | Q51 (closed dup) | named in preamble | - | **REJECTED «Отклонить в V1»** |
| 24/7 pre-created WS pool | F-TG6 | **idea 5** | - | preamble + «Background connection prober» | - | **REJECTED**; bounded prober DEFERRED (I05+) |
| H2 timeouts (callTimeout vs read/write) | - | P0.1 (R1/A-2) | Q47 (resolved) | - | CT-I04-5.1 | DONE |
| Dial cancellation when the client left (`client_setup`) | - | P0.3 / A-9 | - | - | CT-I04-4.4(a) | **PARTIAL** callback polling wired; remote FIN detection and active dial cancellation not implemented (CR-02) |
| Interrupt-safe WS setup cleanup | - | P0.3 / A-9 extension | **Q53** | - | CT-I04-4.4(a) revision needed | **OPEN C2-3** source-confirmed gap, JVM proof pending |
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

**Adversarial corrections to the research/retrospective:** read `adversarial-cross-reference-research-2026-12-02.md` (CR-01–CR-15) before treating their summaries as facts. In particular cancellation is PARTIAL, P2.5/P2.6 and redirects have plan entries, H2 body framer is not a lossless WS splitter, and idle pool rotation is not an active-session timeout. The two research documents are now corrected in place; ledger retains history. Category confidence is in the current C2/C3 tables, not inferred from parity.

## Reading list for a new session that ADDS a deferred or lost mechanism

Code, `../roadmap.md` and `../increments/increment-*.md` are assumed to be in the list already. Everything below is what
has to be added for this specific kind of task, in reading order.

**Must read (in this order):**

| # | File | Why it cannot be skipped |
|---|---|---|
| 1 | `README.md` (this file) — the cross-index above | The map of the four registers. Without it the agent re-opens decided questions (this already happened: Q51 duplicated idea 6) and re-reports implemented mechanisms as missing (`client_setup` vs CT-I04-4.4(a)). |
| 2 | `root-cause-upstream-parity-gap-2026-12-02.md` | Why items get lost (the seam: a record without a number has no owner), the LOST/UNASSIGNED/NO-STATUS lists, and the four process rules the new work must obey. §2 has the F-TG tally against code; §5 the P2 tally. |
| 3 | `adversary-review-tg-transport-ideas-2026-12-01.md` §0, §2, §5 | The mechanism-level source of truth: verdicts for the nine ideas (§0), the row-by-row port-vs-upstream divergence table (§2), and the numbered P0/P1/**P2 "parity и гигиена"** catalogue (§5) with upstream line citations. Most "new" parity ideas are already rows here. |
| 4 | `research-three-projects.md` §2.1-2.3 | The F-TG1-F-TG15 `Take/Adapt/Reject` inventory of upstream and the Android-portability verdict (why there is no Python runtime, and why raw WS framing was recommended but ARCH-TG-3 chose OkHttp). Needed to know whether the mechanism you want even has a hook point on Android. |
| 5 | `open-questions.md` | Q39-Q52. Several deferred items are gated on a Q (framer parity on Q50 + the §Deferred row; keep-alive on Q43; scheme preference on Q49; FakeTLS on Q52; re-probe tax on Q45). |
| 6 | `../roadmap.md` §Deferred Items | The authoritative backlog: target increment, ROI and **entry conditions**. An item whose entry conditions are not met must not be implemented yet - that is a plan violation, not initiative. |
| 7 | `invariants-and-contracts.md` + the active increment's CT/TEST-ID table | Any new mechanism needs a CT and a TEST-ID with a binary DoD and mutation kills before code (the repo's standing rule: no production code without plan/contract backing). |
| 8 | `handoff-tg-contour-state-2026-12-02.md` | Device evidence and the R1-R8 defect register: what was measured on which network, and which fixes are already in. **Warning:** its §8 line numbers are as of `cddf5ed` and have drifted. |
| 9 | `../ledger.md` — the **tail** (E295 onward), not all 1100+ lines | Append-only record of decisions, retractions and corrections, including the two false claims that were published and withdrawn (Q44 fake-TLS; the `client_setup` claim). Reading the tail prevents repeating them. |

**On demand (per mechanism you intend to add):**

| If you are adding | Also read |
|---|---|
| MTProto packet framing on the WS legs / replay engine | review §5 `P2.8`/`P2.9`/`P2.10`; §Deferred «H2 Replay Engine + framer parity»; Q50; upstream `bridge.py:46-76`, `:294-345`, `tg_ws_proxy.py:331,:349`, `cf_h2.py:536-575`; our `MtprotoPacketFramer.kt` (already used on the H2 leg at `TgRelaySession.kt:321,:350`) |
| FakeTLS (`ee` secrets) | Q52; review §5 and the increment's Non-goals (PROXY protocol is a Non-goal, and upstream FakeTLS pairs with nginx `ssl_preread` + `--proxy-protocol`); upstream `fake_tls.py` (504 lines) and `docs/RU/FakeTlsNginx.md`; F-TG15 (port the HMAC vectors as the oracle) |
| CF-domain stickiness / shuffle | research §4.11; upstream `balancer.py`, `bridge.py:231,:240`, `cf_h2.py:890,:922`; our `TgDomainBalancer.kt`; R3/Q45 (re-probe tax: 88.1 s per 3.5 min) |
| CF-worker rung | review §2 row «CF Worker»; upstream `docs/RU/CfWorker.md`, `docs/RU/CfProxy.md`, `pool.py:234-240`, `bridge.py:188-219`; note it requires the user to deploy a Worker |
| Bounded background prober / warm pool | idea 5 in the review (§0 verdict «Отклонить для цели РФ», §3 detail) **and** the §Deferred row with its four entry conditions; research §4.12 for `WS_POOL_MAX_AGE`/`REFILL_BACKOFF_*` |
| Gap telemetry (`max_rx_gap`) for Q43/Q45 | research §4.12; upstream `network_debug.py:8-25`; our M4 `TgAttemptTelemetry.kt` (attempts and outcomes, not intra-session gaps) |
| Redirects on the WS handshake | review §2 row «Редиректы» and idea 9; upstream `raw_websocket.py:166-175` (keeps `Location`, never follows); OkHttp follows redirects by default |

**Rules to paste into the agent's task text (they are the fix, not decoration):**

1. Before writing «mechanism X is missing / undecided / newly found», grep all four registers (F-TG#, P#.#/idea#,
   §Deferred rows, Q#) and cite what you find. A claim of absence without that grep is not acceptable.
2. Every upstream mechanism you touch must end the session with a status in the cross-index: DONE, DEFERRED (with entry
   conditions), REJECTED (with reason), or a new Q. No prose-only divergence rows.
3. No production code without a CT contract + TEST-ID + binary DoD + named mutation kills.
4. Re-grep line numbers before citing them; they drift after every merge. Never carry an upstream citation from memory.
5. Do not claim tests are green unless something was actually executed; the planning sandbox has no JVM, kotlinc,
   PowerShell or device.
6. Upstream reference: `Flowseal/tg-ws-proxy` **v1.12.0 = commit `3fc8b9ee984fc36f52d59b2323735dc8d681864d`** (verified via
   the GitHub API; still the latest release). Re-download recipe, because `/tmp` is wiped on every sandbox re-clone:
   `curl -sL https://codeload.github.com/Flowseal/tg-ws-proxy/tar.gz/refs/tags/v1.12.0` (the org is `Flowseal`, not
   `ProximaSky`, which 404s).

**Known-stale or corrected content — read with care:** `handoff-…` §8 line numbers (as of `cddf5ed`); Q44 as originally
stated (retracted: upstream **has** FakeTLS); Q51 (closed as a duplicate of idea 6); `tg-transport-model.py` experiments
E5/E6 (stale per the adversarial audit); ledger E301 (append-only, contains four `cf_websocket.py` citations corrected by
E307); the first iteration of `research-telegram-transport-and-blocking-2026-12-02.md` (corrected in place on 2026-12-02 -
its §6.4 amendment and §9 verdict are the current statements).

**Explanatory, not decisional:** `research-telegram-transport-and-blocking-2026-12-02.md` (1015 lines, 15 diagrams of 15
types) is the best onboarding text on how Telegram traffic, RF blocking and the upstream bypass work - but for decisions
use the registers above, because that document describes mechanisms and only §5 states their status.

## Where to look

- **Current TG-contour state and next actions: `handoff-tg-contour-state-2026-12-02.md`** (newest consolidation; supersedes nothing but is the entry point).
- **Why the port covers only part of upstream, and which items are lost/unassigned: `root-cause-upstream-parity-gap-2026-12-02.md`** plus the cross-index above.
- Project objective/dependencies/status: `../roadmap.md` (its §Deferred Items is one of the four registers - check it before opening a Q).
- Slice contracts and test mapping: `../increments/increment-*.md` (active increment is detailed).
- Open product choices or pending measurements: `open-questions.md`.
- Invariants: `invariants-and-contracts.md`.
- Session rules: `agent-planning-v2.md`.

- Updated Category 2/3 recommendations and LTE media-host protocol: `category-2-3-tg-plan-2026-12-02.md` (updated after research; pinning-tip host gate and device ABBA pending).

Current confidence-ranked recommendations: `category-2-3-tg-plan-2026-12-02.md` (C2-1–6, C3-1–14). New candidate hardening (WS byte budgets; concurrent TCP probe admission/monotonic cooldown) is category 3 until pressure/burst evidence, not an automatic upstream-parity fix.
