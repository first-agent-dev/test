# Research: Non-root Android VPN/proxy telemetry (STEP-I05-4.1)

**Date:** 2026-12-15 · **Slice:** SLICE-I05-4 (Shadow-Mode Non-Root Telemetry & 1-Tap Clipboard Export)
**Consumers:** STEP-I05-4.2 (journal + sampler + F-07 implementation), CT-I05-4.1, INV3.
**Base:** RunJournal (STEP-I05-6.3) + DpiFeedbackStore `(strategyHash, group)` votes.

Purpose: audit the exact non-root signals available to the journal, pin the
sampling cadence, and propose the F-07 snapshot protocol — so STEP-I05-4.2
implements against this note instead of rediscovering the constraints.

---

## 1. Signal audit (what exists today, with sources)

### 1.1 HEV JNI — tunnel byte/packet counters
- `HevNativeBridge.nativeStats(): LongArray` → `hev-jni.c:194-210` packs
  `[tx_packets, tx_bytes, rx_packets, rx_bytes]` from
  `hev_socks5_tunnel_stats()` (`hev-main.h:83`).
- Backing storage: **four plain `static size_t`** (`hev-socks5-tunnel.c:67-70`),
  incremented in the data path — rx at `:106-107`, tx at `:440-441`.
- **No lock anywhere on the copy path** (F-07): the reader gets whatever four
  words happen to be there; fields are written by the tunnel thread(s).
- **Reset semantics:** all four are zeroed in `hev_socks5_tunnel_init`
  (`:867-870`) — every TUN start restarts the counters from 0; a process death
  also resets them (statics). Reader-side deltas across either event go
  negative and must rebase (§3).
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
- `currentNetworkType(context)` (`ByeZapretApplication.kt:295-305`) →
  `NetworkType.classify(transports)` (`NetworkType.kt:9`) — WIFI / CELLULAR /
  OTHER, sampled on demand (no persistent default-network callback today).
- The journal samples it at entry/vote time (as `DpiFeedbackStore` already
  does with `networkType`); a continuous network-change generation is NOT
  available without adding a callback — out of scope unless 4.2 needs it.

### 1.4 ByeDPI engine — runs, switching, outcomes
- **RunJournal** (`RunJournal.kt:20-28`, STEP-I05-6.3): `runId, strategyId,
  hash, line, profileKey, startedAt, endedAt, result` — the correlation spine
  of CT-I05-4.1 (one `sessionRunId` = engine `runId`, no second identifier).
- `LifecycleOutcomeStore` stays a separate write-ahead crash-safety record
  (explicitly NOT absorbed by RunJournal).
- Engine switch latency ≈ `startedAt → endedAt` for switch runs (plus READY
  observed by the orchestrator); exit/result = `RunResult` + lifecycle phase.
- `engineRevision` available from `ByedpiEngineClient.REVISION`.

### 1.5 Votes — user judgment
- `DpiFeedbackStore` records: `sessionRunId, timestamp, strategyHash, group,
  vote, networkType, engineRevision, activeDomainSetHash` — **time-to-vote**
  = `vote.timestamp − run.startedAt`; per-group 👍/👎 joins on
  `(strategyHash, group)` (CT-I05-3.3).

### 1.6 Derived signals (journal-computed, no new OS access)
- **rx==0 stall windows:** consecutive READY samples with `Δrx_bytes == 0`
  while the tunnel is up (approximation-tolerant, §3).
- Byte/packet **deltas** per sample window; cumulative counters per run.
- Correlation row per run: network type, scope hash, engine revision, votes,
  switch latency, stall count — the degradation fingerprint slice4 exists to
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
   with RunJournal), a vote, a **stall transition** (Δrx == 0 for ≥ 3
   consecutive ticks = a 15 s window → one entry, not one per tick), or a
   switch completion.
3. **Bounds:** in-memory sample = O(1); journal ring **≤ 256 entries** with
   oldest-eviction (asserted by `DpiTelemetryJournalTest`); export reads the
   ring only. Battery budget: ≤ 12 JNI calls/minute while VPN is up, 0
   otherwise, export on demand (1-tap), never periodic upload.

## 3. F-07 snapshot protocol (PROPOSAL — implemented in STEP-I05-4.2)

F-07: counters are plain `static size_t`, copied without a lock
(`hev-socks5-tunnel.c:67-70`, copy `hev-jni.c:201`); a concurrent increment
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
3. **Rebase on tunnel-up.** Counters zero at `hev_socks5_tunnel_init` and on
   process death: the Kotlin sampler rebases its baseline on every
   tunnel-up/first-sample — a negative delta means "counter reset", never a
   reported value.
4. **Read only while READY** (§2.1) — no reads during STARTING/STOPPING, so
   init/fini races are out of the sampling window.
5. **INV3 holds at the export boundary:** the journal stores numbers only
   (ids, hashes, counts, timestamps) — no URLs, payloads, credentials,
   SSID, IMEI, or cell IDs ever enter the ring; the clipboard export runs
   the same censors as the store.

## 4. What STEP-I05-4.2 must build against this note

- `DpiTelemetryJournal.kt` (pure Kotlin): bounded ring (≤256), stall
  transition detector (3-tick rule), rebase rule, join with RunJournal +
  votes on `sessionRunId`/`(strategyHash, group)`.
- `DpiTelemetryJournalTest` (RED first): INV3 censorship, ring eviction,
  stall transition (incl. rebase-after-restart producing no false stall),
  vote/time-to-vote correlation, write-failure fail-closed.
- Native: apply the §3.1 atomic change to the four counters (same commit as
  enabling the sampler), document it back into this note.
- Wiring: sample on the upstream-monitor tick; 1-tap «Скопировать лог»
  (`Copied to clipboard`) exporting the censored ring.

**Open for device (STEP-I05-4.3):** E2E-13/14/15 on Wi-Fi + LTE; battery and
ring-size sanity on Nothing Phone (3a); measured evidence appended to
`ledger.md`.
