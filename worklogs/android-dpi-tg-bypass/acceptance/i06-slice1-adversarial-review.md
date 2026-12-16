# I06 Slice 1 — adversarial code review

**Mode:** review-only; no production source was changed during this review.
**Review date:** 2026-12-14 (local).
**Repository context:** branch `arena/b475b162-test`, base `HEAD 5eae740`; review unit is the staged + unstaged + untracked I06 delta against that HEAD (run-log artifacts excluded). Work is intentionally uncommitted and the index/worktree were preserved.
**Authority:** active I06 increment §§4, 6, CT-I06-1.1…1.10; ADR-0001 v1.2 decisions D-14…D-24 and §§8.2–8.8, 9.1, 13; `.github/skills/android-increment-workflow/SKILL.md`; attached `android-adversarial-review.md`.

## Executive disposition

**Not approved for Slice-1 closeout yet.** I found four confirmed defects affecting the core attribution, Clear, measurement, and vote-history contracts; one confirmed edge-case mismatch in RX-zero detection; and a documented Share/UI architecture deviation. The source compiles and the targeted JVM tests pass, but several current tests encode or miss the defects. P0-TEL cannot be marked complete; the required pre-implementation reviewer gate and producer/caller mutation evidence were not recorded, and Android/native/device gates remain open.

## Ranked findings

### I06-AR-01 — Shade vote bypasses attribution guard when attribution is NONE

- **Impact / priority:** Medium; **P2**.
- **Reachability:** A shade action rendered for run R can be delivered after the matching engine STOPPED/FAILED path clears stable attribution while `activeRunId` remains R; notification feedback rows are built from the current selection and only require a positive run ID. A selection can also change while the old PendingIntent remains outstanding.
- **Confidence / status:** High; **confirmed production defect** by direct caller and state-transition trace.
- **Evidence:** `EngineOrchestrator.kt:590–599` clears `stableRunId`/`stableConfigToken` and sets `AttributionStatus.NONE` without clearing the positive `activeRunId`. `VpnModeService.kt:701–715` forwards that state to `ShadeActionRouter`; `ShadeActionRouter.kt:41–42` only calls `VoteGuard` when attribution is non-NONE or a gap/transition is set. With NONE/false/false, it skips the guard and accepts matching `renderedRunId == activeRunId`; `VpnModeService.kt:731–741` then constructs a fresh snapshot from `activeStrategy` and persists the vote. `currentFeedbackSection()`/`shadeNotification()` gate controls on positive run ID, not verified attribution. `ShadeActionRouterTest#freshVoteIsRoutedWithGroupAndKind` currently expects an un-attributed vote to be accepted, so it masks this case.
- **Impact:** A stale notification action can persist feedback against the newly selected config or a run with no verified stable attribution, contaminating durable vote evidence used by later strategy decisions.
- **Correction direction:** Always run the canonical guard for every vote; null stable attribution must reject (`NO_STABLE_ATTRIBUTION`) regardless of status defaults. Keep Next Strategy’s separate behavior. Ensure the service edge revalidates the original rendered run/config rather than rebuilding provenance from current selection.
- **Regression oracle:** Extend `ShadeActionRouterTest` with matching positive active/rendered run + `AttributionStatus.NONE` + null stable attribution → Drop; add caller-level test for a delayed shade vote after STOPPED and after `setPreset`. Update the existing fresh-vote test to pass a verified attribution. Preserve exact selector/EXPECTED/CI parity.

### I06-AR-02 — Clear reports success without checking durable deletion and races the async writer

- **Impact / priority:** High (explicit deletion/privacy expectation); **P1**, release blocker for the Clear action.
- **Reachability:** User confirms Clear while SharedPreferences persistence fails, or Clear races an already-running async writer.
- **Confidence / status:** High; **confirmed production defect** from the storage path.
- **Evidence:** `DpiTelemetryJournal.kt:127–136` empties memory and calls `persistence.write(emptyPayload)` but discards its Boolean result. `DiagnosticsActivity.kt:71–75` unconditionally clears the report cache, closes preview, and renders the empty in-memory journal as if Clear completed. Separately, `offer()` schedules `drain()+persistSnapshot()` on the executor (`:99–102`), while `clear()` writes persistence directly on the caller thread. If an older snapshot write is in progress and commits after Clear’s empty write, it restores the pre-clear events on disk. The current Android acceptance test checks only `journal.events().isEmpty()` and does not reopen persistence after Clear.
- **Impact:** The user can be told history was erased while it remains on disk or reappears after process restart, contrary to the explicit diagnostics-only Clear contract.
- **Correction direction:** Serialize Clear with the same writer/fence as offer/flush, return a checked result, and only present a successful-clear state after the persisted empty snapshot is confirmed. On failure, retain honest degraded state and tell the user; do not imply deletion.
- **Regression oracle:** Extend `DpiTelemetryJournalTest` with deterministic blocking persistence proving a queued stale write cannot win after Clear and a failing persistence returns failure. Android journey must reconstruct/reopen the journal after Clear and verify the telemetry payload is still empty, while unrelated prefs remain unchanged.

### I06-AR-03 — HEV deltas are sampled and then discarded; no segment totals reach the journal

- **Impact / priority:** High for the primary Slice-1 outcome; **P1**, blocks telemetry acceptance.
- **Reachability:** Every normal READY VPN monitor interval.
- **Confidence / status:** High; **confirmed production defect**.
- **Evidence:** `VpnModeService.kt:492–510` samples `HevNativeBridge.nativeStats()` and creates `(delta, edge)`, but the posted owner callback only reads `telemetryDeltaAndEdge?.second` (`:532`) and emits only an RX-zero edge. There is no read/use of `.first` anywhere else in the file. `DpiTelemetry.kt:145–156` writes `TUNNEL_SEGMENT_CLOSED` with only `runId`, `segmentId`, and a close reason; no per-field byte/packet totals, coverage, reset/discard counts, or elapsed duration are accumulated. There is no runtime producer for `SWITCH_TRANSITION` (`TelemetryEventType` exists, but a repository search finds no offer site); `recordAcceptedVote` likewise omits config provenance. Thus the pure sampler test proves delta arithmetic, not the real producer-to-journal contract.
- **Impact:** The delivered diagnostics cannot show the central per-run/segment HEV traffic measurements or self-contained summaries promised by ADR §§8.4/8.6/8.8. A fresh journal can look healthy while carrying no actual byte deltas or switch outcome history.
- **Correction direction:** Add a bounded O(1) segment accumulator owned by the runtime telemetry owner; admit only matching `(runId, TunnelEpoch, networkEpoch, segmentId)` deltas; close/emit a self-contained summary on tunnel/network/switch/scheduling boundaries. Emit explicit switch lifecycle edges and ensure metadata remains censored/allowlisted. Keep disk writes off the 5-second sampling tick.
- **Regression oracle:** Add a producer/caller integration selector that drives several real monitor samples through the segment owner, then closes the segment and asserts exported/persisted totals, reset/gap counts, attribution and switch outcome. Existing `HevTelemetryDeltaTest` is insufficient because it tests only the pure sampler. Include producer-removal and caller-bypass mutation checks required by the plan.

### I06-AR-04 — Accepted vote telemetry records the requested vote, not the committed toggle result

- **Impact / priority:** Medium; **P2**.
- **Reachability:** Any successful Feedback grid or shade toggle, especially toggling the same vote off or replacing the opposite vote.
- **Confidence / status:** High; **confirmed contract defect**.
- **Evidence:** `DpiFeedbackStore.toggleTyped()` returns `SET`, `REPLACED`, or `CLEARED` (`DpiFeedbackStore.kt:62–81`). Callers pass that `FeedbackToggleOutcome` to `DpiTelemetry.recordAcceptedVote`, but `DpiTelemetry.kt:179–188` checks only `.persisted` and records `vote.name` in phase `VOTE`; it never reads `outcome.kind`. It also carries no config/action alias. ADR §8.6 requires the typed mutation result and vote/config provenance. When a user clears an existing vote, diagnostics therefore reports the requested CONFIRMED/REJECTED value as if it remained active.
- **Impact:** Vote timelines and derived summaries disagree with the actual feedback store, making telemetry analysis unreliable.
- **Correction direction:** Emit the persisted mutation kind (`SET|REPLACED|CLEARED`) and only include the resulting vote for SET/REPLACED; attach the run/config alias captured by the guard, not current selection. Keep persistence failure non-emitting.
- **Regression oracle:** Exercise all three outcomes through the caller and exporter; same-vote toggle must export CLEARED, opposite-vote toggle REPLACED, and persistence failure must emit nothing.

### I06-AR-05 — RX-zero detector requires zero RX packets, not the specified zero RX bytes

- **Impact / priority:** Low/Medium; **P2** (bounded measurement false negative).
- **Reachability:** An interval contains one or more zero-payload/ack-only RX packets while `Δrx_bytes == 0`; counters are independent per ADR D-15.
- **Confidence / status:** High; **confirmed contract mismatch**.
- **Evidence:** ADR §8.4 defines the trigger as three valid intervals with `Δrx_bytes == 0` and distinguishes `OTHER_QUIESCENT`. `RxZeroWindowDetector.kt:53–54` instead requires both `rxBytes == 0` **and** `rxPackets == 0`. The test’s OTHER_QUIESCENT example (`RxZeroWindowDetectorTest.kt`) uses TX packets with zero bytes and still has `rxPackets == 0`; it never covers RX packets with zero bytes, so it passes despite the mismatch.
- **Impact:** A valid zero-byte RX window can be missed and its activity class not recorded.
- **Correction direction:** Drive the zero-RX streak from `rxBytes == 0`; use packet/byte counters only to classify the interval as `NO_TRAFFIC`, `TX_WITHOUT_RX`, or `OTHER_QUIESCENT`.
- **Regression oracle:** Add a case with `rxPackets > 0`, `rxBytes == 0` for three intervals; expect STARTED/OTHER_QUIESCENT and a single ENDED edge when bytes resume.

### I06-AR-06 — Share and diagnostics UI diverge from the settled ADR/Views contract

- **Impact / priority:** Low; **P3**, confirmed plan/architecture deviation (no direct security exploit demonstrated).
- **Reachability:** The user opens Diagnostics or taps Share.
- **Confidence / status:** High; **confirmed contract deviation / hardening**.
- **Evidence:** ADR D-24 and §9.1 require a pinned AndroidX `FileProvider` with constrained XML paths. The implementation adds a bespoke `DiagnosticsShareProvider` and no `androidx.core` dependency or `res/xml/diagnostics_share_paths.xml`. The custom provider is currently `exported=false`, read-only, canonical-path checked and grant-based, so I did **not** find a direct disclosure defect; it is nevertheless an unapproved substitution of a normative architecture contract. Also, `DiagnosticsActivity.kt:30–70` hardcodes user-facing text instead of using `R.string`, and the Activity itself generates reports, writes cache files and clears persistence despite the plan’s thin-View/no-persistence rule.
- **Impact:** Provider behavior is custom security-sensitive code without the planned library/path policy; hardcoded copy breaks localization/resource-based test policy and Activity ownership is broader than specified.
- **Correction direction:** Use the specified pinned FileProvider and XML path allowlist, or obtain an explicit ADR amendment before keeping the custom provider. Move report/cache/clear operations behind a headless owner and move all copy into resources.
- **Regression oracle:** Instrumented end-to-end Share opens a `content://` URI with transient read grant, rejects traversal/unrelated paths, and verifies Clear cleanup. Tests should reference product resources/semantic IDs, not copied literals.

## Plan/gate disposition

1. **P0-TEL / STEP-I06-0.2 — OPEN / not approved.** The plan requires named reviewer confirmation *before* Slice-1 RED for the canonical context/ticket/gap/vote/network/TG/Share boundaries. This review is post-implementation and found open defects; it cannot retrospectively prove the required order. Do not mark the gate closed until the findings above are fixed and the prescribed evidence is produced.
2. **RED/mutation evidence — NOT PROVEN.** The available ledger records GREEN host tests and a prior compile-red loop, but not contract-test RED for these exact new selectors nor producer + caller mutation kill/restore evidence. Green tests are not mutation evidence.
3. **Android/native/device/CI — NOT RUN/BLOCKED.** The previously attempted Gradle gates stopped at configuration because no Android SDK location was available; no Android instrumentation, native Android build, hosted CI for this uncommitted delta, or Nothing Phone Wi-Fi/LTE cohort is evidenced.
4. **Test quality gaps:** `DpiDiagnosticsAcceptanceTest` checks that the Copy control exists/clicks but never reads clipboard contents; Share is only checked for display, Save is not exercised, and the test verifies only the in-memory empty ring after Clear. Its sentinel preference cleanup is not in `finally`, so an assertion failure can leave shared state. This is a test-evidence weakness, not proof of a production failure.
5. **Other contract deviation:** `DpiTelemetryJournal` stores through a key in `CONFIG_PREFS` (`SharedPreferences`) rather than the ADR’s explicitly named `noBackupFilesDir` bounded telemetry store. `allowBackup=false` reduces backup exposure, but the location/adapter choice was not amended. Confirm whether this is accepted or align the implementation before closeout.

## Verification performed for this review

- **PASS:** targeted host JVM selectors: `ShadeActionRouterTest` 5/5, `DpiTelemetryJournalTest` 1/1, `RxZeroWindowDetectorTest` 1/1, `DiagnosticsUiReducerTest` 1/1, `DiagnosticReportExporterTest` 1/1 (9 tests total). These green results do not cover the confirmed defects described above.
- **PASS (earlier exact batch, before review):** host compile `ERROR_COUNT=0`; 151 exact JVM selectors emitted PASS; Python acceptance discovery 153 tests; `test_plan_consistency.py` 33 tests + 5 subtests.
- **PASS (earlier):** `git diff --check`; patch clean-base apply check for the previous `/home/user/I06-Slice1.patch`.
- **BLOCKED (prior exact attempt):** `./gradlew :app:assembleDebug :app:lintDebug :app:testDebugUnitTest --no-daemon` stopped before tasks because SDK location was absent (`ANDROID_HOME`/`local.properties`).

## Recommended next order

1. Fix I06-AR-01 and I06-AR-02 first (vote trust and deletion semantics); add the red contract tests before changing producers.
2. Implement the actual bounded segment accumulator and typed vote telemetry (I06-AR-03/04); correct RX-zero semantics (I06-AR-05).
3. Resolve the explicit FileProvider/storage/UI architecture deviations (I06-AR-06 and the storage note) without changing the ADR silently.
4. Re-run exact JVM selectors, targeted producer/caller mutations with restore, all plan-consistency tests, and `git diff --check`; then run Android/native/device gates in an SDK/device environment and record each layer separately. Do not claim Slice-1 closeout until P0-TEL and device obligations are signed off.
