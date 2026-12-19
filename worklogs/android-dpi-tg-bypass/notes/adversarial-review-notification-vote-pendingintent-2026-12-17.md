# Android adversarial review — shade feedback PendingIntent identity

- **Date:** 2026-12-17
- **Branch / reviewed source SHA:** `arena/a2930438-test` / `93ca9f21ea10d9edc2535e5616f801db83a607d`
- **Mode:** source review plus Android-edge regression authored; Android execution is unavailable here, so the result needed to authorize a production fix is still open.
- **Contracts:** CT-I06-1.5 / INV7, TEST-I06-1.5-A; related notification run-token behavior in CT-I06-2.1.
- **Scope:** trace the unconfirmed vote-action identity lead through settings → state listener → notification renderer → service action → vote store. Recheck nearby historical leads. The existing A24 selector now includes a real notification-action witness; no production, selector, manifest, or CI behavior changed.
- **Pre-existing work preserved:** the user's modified workflow, A18 failure-only test trace, Python workflow test, deleted run-log artifacts, and the four untracked `android-adversarial-review` skill/reference files remain untouched.

## Ranked review lead — RV-PI-01 (OPEN; not a confirmed defect)

- **Title / root cause:** A stale shade feedback button may be rebound to a different group or engine run because its `PendingIntent` identity is position-based, while its run/config/group values exist only in extras.
- **Impact:** Medium if reproduced: a user tap can be persisted as feedback for a different domain group or current strategy than the label/run rendered on the stale notification surface. It can also defeat the intended stale-run/config rejection by replacing the old extras before the guard sees them.
- **Reachability:** App user enables at least two feedback groups; an existing VPN notification is visible; group selection/order or active engine run changes and the service re-renders; a retained old RemoteViews action is activated before the system UI has replaced that view. Group enablement is available through MainActivity's checkbox editor. The renderer is active only while the VPN notification is visible.
- **Confidence:** High for the source-level token collision and handler effect; medium overall because this checkout has not exercised delivery from a retained Android notification action after `NotificationManager.notify` updates it.
- **Production status:** **Probable / needs Android validation**. This is a review lead, **not yet classified as a confirmed product defect**.
- **Priority:** P2 investigation. The impact is bounded to feedback attribution, but the path uses a normal settings/run refresh and the single Android action edge is the missing evidence.
- **Disposition:** Open. The regression witness is authored but not executed. Do not patch production until an Android-edge result demonstrates the wrong-group/current-run effect.

### Exact source trace

1. `MainActivity.renderDomainGroups()` (`MainActivity.kt:779–799`) exposes enabled-group checkboxes. A change reaches `maybeAutosaveDomainSet()`; on successful validation/save, `saveDomainSet()` (`:978–1040`) stores the new selection and calls `orchestrator.setPreset(...)` (`:1035`).
2. `EngineOrchestrator.setPreset()` (`EngineOrchestrator.kt:297–305`) calls `updateUi()`. `updateUi()` (`:1704–1709`) synchronously invokes registered listeners for a changed state.
3. `VpnModeService` attaches `stateListener` (`VpnModeService.kt:85–88`). When the VPN notification is visible, `renderNotificationFromState()` (`:929–949`) calls `updateNotification()`, which builds a new shade via `renderShade()` / `shadeNotification()` (`:953–1007`). `currentFeedbackSection()` re-reads the selected groups and emits the currently visible rows (`:888–900`).
4. The renderer assigns each vote PendingIntent request code from its **visible row index** and vote kind: `2000 + index * 2 + side` (`VpnModeService.kt:953–978`). `votePendingIntent()` (`:1093–1112`) uses the same explicit `VpnModeService` component and feedback action for every row, puts run/config/group/vote only in extras, sets no data URI, and requests `FLAG_UPDATE_CURRENT | FLAG_IMMUTABLE`.
5. The adjacent Next action is explicitly run-bound with `setData("byezapret://shade/next/$runId")` (`VpnModeService.kt:916–924`); the vote action has no analogous identity field. Android PendingIntent matching does not include Intent extras, and `FLAG_UPDATE_CURRENT` updates the extras of a matching token.
6. Therefore, for example, an old row 0 for `youtube` and a newly rendered row 0 for `instagram` use the same component/action/request code. Re-rendering can update that token's group extra. `relayShadeAction()` (`VpnModeService.kt:813–838`) routes the delivered group; `ShadeActionRouter.decide()` validates run/config/gap/attribution but does not validate the group against the rows rendered by the retained button (`ShadeActionRouter.kt:32–70`). `recordShadeVote()` (`VpnModeService.kt:841–859`) then commits that group through `DpiFeedbackStore.toggleTyped()`; the store key is `(strategyHash, group)` (`DpiFeedbackStore.kt:62–80`).
7. The same identity reuse can occur when run/config extras change but row index and vote side remain the same. If the old button is still executable after the update, the guard may receive the *new* run/config extras and accept the tap rather than reject it as stale.

### Missing fact and authored Android regression (UNEXECUTED)

The source establishes that old and new operations can resolve to the same PendingIntent token. The required Android delivery/store result is still **unknown** because the instrumentation witness has not compiled or run in this sandbox.

The existing `TEST-I06-1.5-A` selector (`DpiTelemetryAcceptanceTest#recreatedShadeAndActivityRejectStaleRunAndGapVotes`) retains its pure `VoteGuard` assertions and now also:

1. Starts a verified real engine run with a committed test strategy/domain selection, starts the actual VPN notification renderer, reads its active `Notification` via `NotificationManager`, applies the notification's expanded `RemoteViews`, and retains row zero's real PendingIntent-backed button. It recreates `MainActivity` and rechecks the active run/notification.
2. Saves a replacement group set (`YouTube + Instagram` → `Instagram + Discord`) through `DomainSetStore`, publishes the product `setPreset` state edge, waits until the real notification RemoteViews show `Instagram` in row zero, then clicks the retained old YouTube button. It reads `DpiFeedbackStore` normally and records whether any mutation was misattributed to `Instagram`; a vote remaining under its originally rendered YouTube identity is allowed by the current contract.
3. Stops the real owners, starts a different strategy/config and group set (`Discord + Cloudflare`), waits for the second verified run and refreshed notification, then clicks the retained Instagram action from run/config A. It snapshots any store mutation, clears that isolated observation, clicks the current Discord action, and verifies the resulting product-store record is `group=discord`, `sessionRunId=currentRunId`, and `strategyHash=currentLineHash`. Both stale-action results are asserted after the current-action positive control so one failure does not skip the other edge.
4. Uses bounded condition polling and cleanup/restoration of preferences, selected groups, dispatch/lifecycle files, notification permission (if the test granted it), engine/VPN services, and the telemetry journal. The Android action is invoked by applying the system-returned old `RemoteViews` in the test process and performing its actual button click; it does not keep SystemUI's rendered shade view physically open across `notify()`. Android execution is still needed to establish whether this retained token is delivered as expected on supported images.

If Android execution confirms reattribution, the smallest candidate correction is to give vote actions a stable identity derived from rendered run/config/group/vote (for example, a versioned data URI) rather than relying on row index. Preserve the existing owner-side `VoteGuard`. Do not add group-policy rejection unless its product behavior is explicitly selected.

### Existing test coverage and adjacent leads

- `DpiTelemetryAcceptanceTest#recreatedShadeAndActivityRejectStaleRunAndGapVotes` (A24) currently calls `VoteGuard.decide()` directly. Its body does not recreate an Activity, build/click a notification PendingIntent, or reach `VpnModeService`; it is an evidence gap, not an independent product defect.
- `DpiVpnAcceptanceTest#startHevVpnWithRoutedProbeStopCascadeAndSystemRevoke` exercises real Next PendingIntent identity/stale-run behavior, but not feedback-row PendingIntents.
- Historical shade Busy lead is no longer present as described: the current service calls `requestNextFromShade()` and publishes the typed admission via `reportShadeNextAdmission()`; no longer a confirmed ignored-result path.
- Historical ResultReceiver clobber lead is not present in current `onStartCommand()`: only lifecycle START/STOP paths replace the lifecycle receiver; status is separate and shade actions do not assign it.
- These observations do not establish the cause of A18. The available A18 notification symptom still lacks a correlated runtime handoff trace.

## Verification / limits

| Layer | Result | Evidence / limit |
|---|---|---|
| Source path review | PASS (source trace only) | Current code at the SHA above; no Android delivery claim. |
| Diff check | PASS | `git diff --check` after authoring the A24 Android-edge witness and preserving pre-existing edits. |
| Local Python acceptance tests | PASS | `python3 -m unittest test_plan_consistency` (35 tests) and `python3 -m unittest discover` in `acceptance/tests` (208 tests). |
| JVM, lint, debug build | PASS | Hosted Android CI run `50476094491`: the full JVM/lint/build step and strict JVM result summarizer passed. |
| Instrumentation APK compile | FAILED twice; follow-up pending | Run `50476094491` found `Sequence.takeLast` in `DpiVpnAcceptanceTest#shadeHandoffTrace`; fixed by materializing with `toList()`. Run `50476564258` then surfaced a deprecation warning for `ConnectivityManager.allNetworks` in the new VPN-network poller under warnings-as-errors; the helper now has a narrow `@Suppress("DEPRECATION")`. Neither run executed the selector; another CI compile is pending. |
| Android selector execution | NOT RUN | Push workflow skips the emulator gate; run the exact selector below on an Android-capable device/AVD. No runtime result or defect confirmation yet. |
| Physical device | NOT RUN | No physical Android device attached. |

Exact selector command for an Android-capable Windows checkout:

```powershell
.\gradlew.bat --no-daemon :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=dev.firstagent.androidbypass.acceptance.DpiTelemetryAcceptanceTest#recreatedShadeAndActivityRejectStaleRunAndGapVotes
```

No production fix, selector change, manifest change, field/device PASS, or claim about A18 was made. The existing Android test selector was extended but remains unverified until it runs on an Android-capable checkout.
