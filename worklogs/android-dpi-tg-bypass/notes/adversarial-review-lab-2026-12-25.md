# Adversarial review — findings ledger 2026-12-25 (lab slices D1, B2–B8/B14/B16 + related modules)

- **Mode:** `/android-adversarial-review`, **review-only** (no production changes; fixes need a separate
  authorization). Base `fae428ce` (tag `v0.6.4-rc2`) → HEAD `1c360a08` (0.6.5-rc1 bump, tag pending smoke).
  Diff: 37 files, +1567/−143 (production Kotlin 22 files, tests, layout/strings, version bump).
- **Scope:** everything the lab slices touched plus related modules — `CheckRun`, `Lab`, `LabEngine`,
  `LabService`, `LabSettings(+Store)`, `AttemptGate`, `StrategyChecks`, `LabReport`, `LabStatus`,
  `CheckTargets`, `ConnectionJournal`, `ConnectionRecord` (ENGINE_REFUSED), `DiagnosticsActivity`
  (settings block, report tail), `Relay`/`RelayTcpLink`/`RelayUdpLink` (dial limit, route snapshot),
  `EnginePorts` (pinned, startGate), `EngineRelay`, `NextShortlist.rankedFor`, `StrategySnapshot`
  (D1 fallback), `MainActivity` (D1 wiring).
- **Contracts:** INV9.11/9.12, INV10.11, INV11.5/11.15/11.18–11.23, INV13.9/13.10, INV14.1–14.3; plan I07
  CT-I07-4.1…13.2.
- **Evidence layers:** local JVM gate 204/0 + consistency 36 OK on `454640a4`; CI run `51831598184`
  success (compile/lint/APK/tests) on `1c360a08`. Device layer: **NOT RUN** (owner smoke pending) —
  findings below are source-level; nothing here is device-diagnosed.
- **Verdict on the pending tag:** no P0–P2 findings. This review does not block `v0.6.5-rc1`;
  F1's fix is one token if the owner wants it pre-tag (needs review+fix authorization).

## Findings

### F1 — [P3 · Confirmed · Open] Diagnostics settings edits are clobbered on resume (dirty check inverted)

`DiagnosticsActivity.onResume` (line 74): `if (settingsShown != settingsText()) showSettings()`.
`settingsShown` is the snapshot of field texts taken when the screen opened or last saved (line 97/122);
`showSettings()` unconditionally overwrites every field from the settings file. So the reload fires
exactly when the user **has typed something unsaved** — pause (Home, app switch) → resume → typed values
silently reset to file values. The field's own comment (line 39) states the opposite intent:
«unrelated typing is never overwritten». A failed save (validation toast) leaves `settingsShown` stale,
so the very text the owner is fixing is what gets wiped on the next resume.

- **Impact:** Low — owner loses unsaved diagnostics numbers; no data written anywhere wrong, recovery is
  retyping. Bounded to the diagnostics settings block (new in this range).
- **Reachability:** any pause/resume of DiagnosticsActivity with dirty settings fields.
  **Confidence:** High (deterministic source trace; no runtime needed).
- **Correction:** reload only when fields are untouched since the snapshot:
  `if (settingsShown == settingsText()) showSettings()` — external file changes (another screen/process
  can't write the file, but a fresh load is then a no-op) still refresh, typing never clobbers.
  Join fields with a separator in `settingsText()` (today separator-less concatenation can collide:
  ("1","23") vs ("12","3")).
- **Regression test:** Activity logic is outside the JVM gate — manual device step (type a value, Home,
  return: value intact), or extract the dirty decision into a tiny pure function and pin it on JVM.
  Suggested smoke checklist addition regardless of fix timing.

### F2 — [P4 · Probable · Open] «Вывод»/headline contradiction under unreliable terminal states

`LabReport.of` renders the conclusion block and the results of already-finished services under **every**
terminal headline, including `NO_CONTROL` and the new `GOOGLE_SILENT` (`LabReport.kt:116`,
`conclusion(...)` at :68 — added by slice 5, no state guard). Reachable interleaving: start ONLINE →
first service (YouTube-first ordering) measured for real and kept → Google goes silent → two
GOOGLE_SILENT probes → run aborts as `GOOGLE_SILENT`, later services discarded. The report then shows
«Итог: проверить не удалось: сеть есть, но Google не отвечает» directly above
«Вывод / Универсальная стратегия: #N» built from the kept service. Same shape on the diagnostics screen
(`LabReport.conclusion` reused there). The kept verdicts themselves are honestly measured — only the
framing contradicts them.

- **Impact:** Low — user confusion in a rare timing window; no wrong routing (shortlist consumes check
  data, not headlines).
- **Confidence:** Medium — interleaving is source-proven (`CheckRun.controlPoint` :167 keeps earlier
  services, post-probe abort discards only the current one); observing it needs a TSPU fine beginning
  mid-run, i.e. device/field timing.
- **Correction (direction):** suppress `conclusion(...)` under unreliable states
  (`NO_CONTROL`, `GOOGLE_SILENT`, `OTHER_VPN` — the three whose headlines already say «результаты
  недостоверны»); whether the headline should acknowledge partial results is the owner's wording call.
- **Regression test:** `LabReportTest` — a `GOOGLE_SILENT` report with a kept WORKS service must not
  contain «Универсальная стратегия» (fails today by construction above).

## Suspicions examined and rejected (each traced to an end state)

- **Service attribution uses the then-current route table, not the captured one**
  (`RelayTcpLink.kt:27` comment; `attempted()`/`finish()` use `relay.snapshot()`). The B-lite skeleton
  documents this as deliberate («exactly as before»): routing freezes at first decision, attribution
  stays current — semantics vs base unchanged. **Not a defect** in this range; hardening note for
  B-full: freeze attribution with the table (F2-adjacent journal fidelity).
- **FINDER dispatches are not reported to `AttemptGate.completed`** (`CheckRun.found()` → `send` only).
  Window accounting covers them via `tryAcquire`; only the fast-streak cooldown never learns from
  finder successes — negligible (finder asks are ≤1 per found() walk, at run start/refresh).
  **Not a defect.**
- **`send()` reserves gate dispatch before the request; a network-change throw after dispatch wastes
  one window slot.** Conservative direction of the reservation contract (INV11.5 is an upper bound).
  **Not a defect.**
- **`readTail` can cut lines inside the run's own window.** Within `MAX_RUN_MS` (20 min) the gate
  bounds lab-journal volume far below the 2 MiB tail (≤10 dispatches/5 s/host, attempts ≥ ~0.4 s apart
  end-to-end); degradation, if ever reached, is the documented INV14.3 one. **Not a defect.**
- **Finder fetch timeout dropped 4000 → owner-set 1900 ms** (`LabEngine` fetch shares `soTimeout =
  answerMs`). Owner's accepted numbers govern the lab; empty finder degrades to the honest
  `NO_ADDRESS` state, never to invented verdicts. **Not a defect** (accepted-numbers decision, E520).
- **Throttle stamps persist across runs inside one process** (`StrategyChecks`). Only the cosmetic
  progress repeats are delayed; `trying` changes and terminal writes bypass by construction (INV14.1
  as amended after the gate caught the recovery-data case). **Not a defect.**
- **`pickAddresses(limit ≤ 0)` returns empty → connections fail as DNS.** All production paths feed it
  from `LabSettings.valid()`-checked 1..3 or the constant default 2. **Not a defect** (guarded);
  a `require()` would be hardening theatre.
- **`EnginePorts` lock ordering** (`synchronized(this)` → `synchronized(startGate)` at :83): the inner
  gate is acquired at exactly one site; no inverse acquisition exists. **Not a defect.**
- **`LabEngine.attempt` exception propagation out of `CheckRun.ask`:** the path is unchanged across
  this range except the timeout value; an unexpected throw kills the run thread and the next run's
  skipped-strategy recovery (existing mechanism) absorbs it. Examined, out-of-diff-scope.

## Hardening opportunities (separate from defects)

- **H1 — probe total bound.** `LabService.probe()` worst case is 3× `opens()` (5 s connect + 5 s read
  timeouts each, DNS unbounded by our timeouts) per control point. Unchanged timeout values from base;
  consider a total probe budget if field logs ever show control points eating minutes.
- **H2 — attribution freeze at B-full** (see rejected suspicion above).

## Tests and gates inspection (§3.3)

- Selectors are exact (`Class#method`), counts are CI-inventoried (the slice-12 failure surfaced as
  inventory mismatch + compile error, not a silent skip — the gate works as designed).
- New tests assert contracts, not implementation echoes; every slice carried a killed mutation
  (re-verified in-session). Known weak-by-design witness: the B13 foreign-report fixture was green on
  arrival (regression corpus for slices 5/8 mechanics — recorded at the time, acceptable).
- The one structural blind spot remains Android-only UI/service code (`DiagnosticsActivity`,
  `LabService.probe/leave`): local closure does not compile them; CI Gradle compile is the only
  witness (it caught `REPORT_TAIL_BYTES` scope on slice 12 — evidence the layer works, and the reason
  F1 has no JVM test).
- No expected outputs, selectors, timeouts or summarizers were weakened in this range; conscious pin
  changes (Probe migration, prune-at-close, pair-default ask arithmetic) are recorded in ledger
  E516/E518/E521/E522/E523 at their slices.
