# Research: Non-root Android VPN/proxy telemetry (STEP-I05-4.1)

**Original research date:** 2026-12-15 · **Errata/amendments:** 2026-12-16 and 2026-12-17 (repository-effective), governed by [ADR-0001 v1.3 §8](adr-0001-lab-strategy-search-and-telemetry.md). The original 256-event/512-KiB report proposal below is historical and superseded by Q65 as explicitly recorded.
**Current consumers:** active `SLICE-I06-1`, `CT-I06-1.1…1.10`, INV3/INV5/INV7. I05 is a frozen closed baseline; its unfinished `CT-I05-4.1` / `STEP-I05-4.2/4.3` are TRANSFERRED / NOT RUN, not PASS.

> **Supersedes E392 only on factual reset/attribution semantics.** Source inspection at HEAD `5eae740f…` proves the four counters reset in `hev_socks5_tunnel_fini()` (`hev-socks5-tunnel.c:850,867–870`), not `init()`. An engine-only ByeDPI switch does not reset HEV statics while TUN stays alive and therefore needs a new Kotlin segment/baseline. E392 itself remains append-only history; the ledger carries a new superseding entry.
**Base:** RunJournal (STEP-I05-6.3) + DpiFeedbackStore `(strategyHash, group)` votes.

Purpose: audit the exact non-root signals available to the journal, pin the
sampling cadence, and propose the F-07 snapshot protocol — so STEP-I05-4.2
implements against this note instead of rediscovering the constraints.

---

## 1. Signal audit (what exists today, with sources)

### 1.1 HEV JNI — tunnel byte/packet counters
- `HevNativeBridge.nativeStats(): LongArray` → **наш JNI** `app/src/main/cpp/hev_jni.c:28–37` packs
  `[tx_packets, tx_bytes, rx_packets, rx_bytes]` from
  `hev_socks5_tunnel_stats()` (`hev-main.h:83`). Upstream HEV `hev-jni.c:194–210`/`native_get_stats` — не наш файл; эта нумерация к нашему tree не применима (исправлено pass #3, P3-04).
- Backing storage: **four plain `static size_t`** (`hev-socks5-tunnel.c:67-70`),
  incremented in the data path — rx at `:106-107`, tx at `:440-441`.
- **No lock anywhere on the copy path** (F-07): the reader gets whatever four
  words happen to be there; fields are written by the tunnel thread(s).
- **Reset semantics (ERRATUM):** all four are zeroed in
  `hev_socks5_tunnel_fini()` (`hev-socks5-tunnel.c:850,867–870`), **not** in
  `init()`. Every confirmed tunnel establish starts a new baseline because the
  preceding fini/process death reset the statics. An engine-only switch with the
  same live TUN does **not** reset them and must open a new attributed segment
  and baseline explicitly (ADR §8.3). Any observed field decrease is
  `COUNTER_RESET` → rebase, never a negative rate.
- Only caller today: `DpiVpnAcceptanceTest:79` — there is **no production
  sampler yet**.

### 1.2 VpnService — lifecycle, health, timing
- `VpnLifecyclePhase` (STARTING/READY/STOPPING/terminal) — the authoritative
  "is the tunnel up" state; samples must be gated on `READY`.
- **Upstream monitor tick = 5 000 ms** (`UPSTREAM_MONITOR_INTERVAL_MS`,
  `VpnModeService.kt:897`, scheduled at `:471-472` while READY): probes local
  ByeDPI SOCKS5 reachability, feeds `VpnUpstreamHealthTracker` (epoch-based),
  can terminal-fail the tunnel (`UPSTREAM_LOST` → `stopTunnel(RESULT_FAILED)`).
- Terminal failure reason (`pendingFailureReason`/`terminalFailure`),
  `startupGeneration` (VPN-start generation — pairs samples with one TUN
  lifetime), `onRevoke`.

### 1.3 ConnectivityManager — network context
- `currentNetworkType(context)` (`ByeZapretApplication.kt:295–307`) →
  `NetworkType.classify(transports)` (`NetworkType.kt:9`) — WIFI / CELLULAR /
  OTHER, sampled on demand via a synchronous `allNetworks` scan (no persistent default-network callback today); it is **not** a default-network proof and is used by `profileKeyProvider`/`PoolLadderPort`.
- The journal samples it at entry/vote time (as `DpiFeedbackStore` already
  does with `networkType`); a continuous network-change generation is NOT
  available without adding a callback — SLICE-I06-1 adds BASIC_V1 `NetworkSessionTracker` (`registerDefaultNetworkCallback` for own UID; AOSP `Vpn.addUserToRanges` excludes disallowed apps and `getDefaultNetworkForUid` returns the physical default; see ADR §8.5).

### 1.4 ByeDPI engine — runs, switching, outcomes
- **RunJournal** (`RunJournal.kt:20-28`, STEP-I05-6.3): `runId, strategyId,
  hash, line, profileKey, startedAt, endedAt, result` — the correlation spine
  of CT-I05-4.1 (one `sessionRunId` = engine `runId`, no second identifier).
- `LifecycleOutcomeStore` stays a separate write-ahead crash-safety record
  (explicitly NOT absorbed by RunJournal).
- For a `READY` RunJournal row, `endedAt` is the accepted `RESULT_READY` instant,
  not the end of the user session. Dispatch→READY/switch latency and session
  duration therefore come from immutable `EngineRunContext` + typed telemetry
  events, not from treating `endedAt` as session end.
- `engineRevision` available from `ByedpiEngineClient.REVISION`.

### 1.5 Votes — user judgment
- `DpiFeedbackStore` records: `sessionRunId, timestamp, strategyHash, group,
  vote, networkType, engineRevision, activeDomainSetHash` — **time-to-vote**
  = `vote.timestamp − run.startedAt`; per-group 👍/👎 joins on
  `(strategyHash, group)` (CT-I05-3.3).

### 1.6 Derived signals (journal-computed, no new OS access)
- **rx-zero / silence windows (not proven stalls):** after baseline, three
  consecutive valid intervals with `Δrx_bytes == 0`, classified as
  `NO_TRAFFIC | TX_WITHOUT_RX | OTHER_QUIESCENT` (ADR §8.4).
- Byte/packet **deltas** per sample window; cumulative counters per run.
- Correlation row per run: report-local network/config aliases, engine revision, votes,
  switch latency, rx-zero windows by activity class — the degradation fingerprint slice4 exists to
  collect (shadow mode: never triggers restarts).

## 2. Sampling cadence (PINNED for STEP-I05-4.2)

1. **Reader = the existing 5 s upstream-monitor tick.** No new timer: while
   `lifecyclePhase == READY`, after each upstream probe, take one
   `nativeStats()` sample. When the VPN is down there is no sampler at all.
   - JNI cost: one `LongArray` alloc + 4 word reads per 5 s — negligible.
   - The READY gating is free and satisfies F-07's "read only while the
     tunnel is up".
2. **The journal does NOT append per tick.** The sampler keeps the last sample
   in memory and appends a journal entry only on: run start/terminal (merged
   with RunJournal), a vote, an **rx-zero transition** (after baseline, Δrx == 0 for 3 consecutive
   valid intervals — normally 4 samples / ~15 s, using actual elapsed time →
   one start/end transition, never a claim of proven DPI stall), or a
   switch completion.
3. **Bounds (Q65, 2026-12-17; replaces the original proposal):** in-memory sample = O(1); retain ≤1000 events, ≤2 MiB serialized ring rows and ≤30 days, with each event ≤2 KiB and persisted JSON/read capped at ≤2 MiB including envelope. Save/Share JSON contains ≤1000 whole rows and is strictly <262,144 UTF-8 bytes; clipboard is independently ≤65,536 bytes. Each export variant reports exact included/omitted counts. A bounded 64+8-slot async writer queue remains required; export is on demand (1-tap), never periodic upload. Battery budget: ≤12 JNI calls/minute while VPN is up, 0 otherwise. The former ≤256 events/≤256 KiB ring and ≤512 KiB file proposal is historical, not an active bound.

## 3. F-07 snapshot protocol (PROPOSAL — implemented in STEP-I05-4.2)

F-07: counters are plain `static size_t`, copied without a lock
(`hev-socks5-tunnel.c:67-70`, copy `hev_jni.c:37` — наш JNI; upstream `hev-jni.c:201` — не наш файл); a concurrent increment
can tear a 64-bit read on 32-bit ABI and can always produce a mid-update
mixed view across the four fields.

1. **Make the four counters `_Atomic size_t`
   (`memory_order_relaxed`).** Field-level atomicity removes torn reads;
   relaxed ordering is sufficient (we need per-field totals, not
   cross-field consistency); increments in the data path stay lock-free —
   the tunnel thread is never blocked (hard constraint).
2. **Cross-field consistency is explicitly NOT promised.** Samples are
   approximate cumulative counters; all derived signals use per-field deltas
   only (stall = Δrx, throughput = Δbytes), which are robust to a mixed
   view.
3. **Rebase on every clean attribution boundary.** Counters zero at
   `hev_socks5_tunnel_fini()` and on process death; they do not zero on an
   engine-only switch with live TUN. The sampler starts a new
   `TunnelSegmentKey`/baseline on confirmed tunnel-up, engine switch, network or
   scheduling gap. Each field rebases independently on decrease; a negative
   delta is never published.
4. **READY + owner token before and after read.** Sampling is requested only
   for a stable READY `(TunnelEpoch, gapEpoch, runId)` and accepted only if the
   same owner is still READY after the JNI call. Atomics make an unavoidable
   terminal-reset race memory-safe; READY pre-gating alone does not eliminate
   that race.
5. **INV3 holds at the export boundary:** internal typed journals still exclude
   URLs, payloads, credentials, SSID, IMEI, cell IDs and raw exception text.
   Export is a manual allowlist projection with fresh per-report aliases —
   internal `strategyHash`/`activeDomainSetHash` and small-set unsalted hashes do
   not leave the sandbox. Q65 caps each clipboard projection at ≤65,536 UTF-8
   bytes and each full Save/Share JSON at ≤1000 whole events and strictly
   <262,144 UTF-8 bytes. File and clipboard have independent exact included /
   omitted counts; final encoded JSON is measured, rows are never split, and an
   empty export-omissions list does not prove complete source history.

## 4. Implementation handoff to SLICE-I06-1

This research does not authorize implementation by itself. Active executable
contracts, Allowed Files, exact JVM/Android selectors and mutation targets are
`CT-I06-1.1…1.10` in `../increments/increment-06-telemetry-lab-and-staged-apply.md`.
They include BASIC_V1 continuous `NetworkSessionTracker`, immutable
`EngineRunContext`/stable attribution and vote guards, canonical `TunnelEpoch`
vs in-memory `gapEpoch`, per-field rebase, 3-interval rx-zero silence classes,
bounded async persistence/degraded-state reporting and pseudonymous export.

**Transferred device gate:** `TEL-D01…03` + formal E2E-13/14/15 on Nothing Phone
(3a), Wi-Fi and LTE separately. Until those runs and the new I06 RED→GREEN /
mutation records exist, their state is **NOT RUN**.
