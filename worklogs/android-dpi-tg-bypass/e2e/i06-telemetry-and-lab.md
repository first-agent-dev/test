# E2E runbook: I06 telemetry, Diagnostics export and isolated Lab

Status: PLANNED / NOT RUN — overall I06 evidence is incomplete. The Q65 budget substep has
scoped local JVM checks only; no full hosted JVM gate, Android instrumentation, Wi-Fi/LTE
device run or official-app cohort for I06 has executed. Rows below are run scenarios, not
executable TEST-IDs; active executable contracts are `CT-I06-*` / `TEST-I06-*` in
[increment-06-telemetry-lab-and-staged-apply.md](../increments/increment-06-telemetry-lab-and-staged-apply.md)
(ADR-0001 v1.4 §8, appendix v1.3). Q65–Q67 are product contracts; Q64 is historical/superseded. This file is a manual evidence plan, not runtime proof.
Transferred I05 debt (`TEL-D01…03`, E2E-13/14/15) stays **TRANSFERRED / NOT RUN**.

## Setup to record per run

Every device record includes: APK SHA-256, source commit, release/channel and kill-switch state,
plan/policy/catalog schema and revision, device build/ABI, network scenario (Wi-Fi and LTE
separately), exact actions/commands, measured duration/requests/bytes/workers/rollback gap,
PASS/FAIL/NOT RUN, limitations and named reviewer. Never record a TG secret, raw strategy line,
custom domain, URL/query, IP, SSID/cell ID or raw exception text in evidence.

## Scenarios

| ID | Test-ID / CT | Action | Expected result | Evidence |
|----|--------------|--------|-----------------|----------|
| I06-E2E-01 | TEST-I06-1.9-A / CT-I06-1.9 | Fresh Start → READY → Diagnostics screen → Copy (≤64 KiB clipboard) | Minimal tracer first: real Start/READY events reach the bounded journal and Diagnostics; stale/incomplete/memory-only/engine-layer evidence states render honestly; Copy is INV3-allowlisted | screen state + redacted clipboard payload |
| I06-E2E-02 | TEST-I06-1.5-A / CT-I06-1.5 | Retain a real notification `RemoteViews` vote action across row replacement, Activity recreation, and a new engine run/config; then activate the current row action | Old row is never reattributed to its replacement group; an old-run/config action does not mutate either run; the current row records its displayed group/current run through `DpiFeedbackStore`. This is an authored Android selector, not field/device evidence; full Feedback-grid/switch-gap and field checks remain separate | selector result + product-store readback; future device evidence still requires run metadata |
| I06-E2E-03 | TEST-I06-1.8-D / TEL-D03 / CT-I06-1.8 | Planted-secret run; Copy, Save (SAF) and Share (FileProvider) report | No planted canary domain/token/IP/exception/cert in any variant; full Save/Share JSON has ≤1000 whole rows and is strictly <256 KiB; clipboard is independently ≤64 KiB; every variant reports exact included/omitted counts; Share uses `content://` with a transient grant; joins are valid only inside one report | redacted clipboard + saved + shared payloads with UTF-8 byte/count records |
| I06-E2E-04 | TEST-I06-1.3-D / TEL-D01 / CT-I06-1.3 | Wi-Fi + LTE: VPN on, parallel traffic, repeated engine-only switch without TUN recreate | No cross-run bytes/votes; each field rebases independently; native counters reset only at `fini()`/process death | timestamped segment summaries + counter snapshots |
| I06-E2E-05 | TEST-I06-1.6-D / TEL-D02 / CT-I06-1.6 | Screen-off/idle/playback pause | Silence classes emitted (`NO_TRAFFIC`/`TX_WITHOUT_RX`/`OTHER_QUIESCENT`); no stall claim, no restart, no auto-vote | event log + battery notes |
| I06-E2E-06 | TEST-I06-1.10-D / E2E-13 / E2E-14 | Formal Wi-Fi + LTE manual ladder under TG transfer; alternate shade Next and arbitrary-row Activity selection across repeated pool wraps; burst during every in-flight phase; inject rollback faults, deliver stale terminals before/after explicit handoff, exercise Stop and process-death checkpoints while `:engine` may remain alive | INV6 holds. Q67 admits a new explicit command after matching READY by atomically snapshotting that run as the next incumbent; a terminal before handoff still rolls back to the prior incumbent. Competing in-flight commands are Busy/no-queue/no-write; stale callbacks cannot settle a newer transaction. After failure/death, Next stays NotReady until explicit Start reaches verified READY. Process-death adoption also requires matching `DispatchTicket` echo plus durable committed-execution proof; otherwise `ATTRIBUTION_UNVERIFIED`, no blind recovery. | checkpoint/request/admission and owner traces + both surface projections + ticket/commit proof outcome + transfer completion + TG health |

## Formal device rows (from I06 §9; all NOT RUN)

| ID | Scenario | Status |
|----|----------|--------|
| TEL-D01 | Wi-Fi + LTE, VPN on, parallel traffic + repeated engine-only switch: no cross-run bytes/votes | NOT RUN |
| TEL-D02 | Wi-Fi + LTE screen-off/idle/pause: silence classes, no stall claim/restart/auto-vote | NOT RUN |
| TEL-D03 | Wi-Fi + LTE planted-secret clipboard + Save/Share report | NOT RUN |
| LAB-D01…D11 | Diagnose/Search native underlay, worker non-freeze, network/TLS/redirect/privacy, Apply/Revert, official-app agreement | NOT RUN |
| R1 / R2 / R3 | Signed release profiles and cohorts | NOT RUN |

No emulator, JVM, SOCKS or static check substitutes for a Wi-Fi/LTE carrier or official-app
oracle. Any unexecuted cell stays **NOT RUN**; a threshold is never recalibrated after seeing the
final cohort without a new independent cohort.
