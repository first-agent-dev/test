# Adversary review — 2026-11-26

## Scope and method

Reviewed the Android control plane and lifecycle boundaries in:

- `MainActivity.kt` — proxy/VPN start and stop, async validation generations, candidate/recovery transitions, persistence, and status-query correlation.
- `ByedpiEngineService.kt` and `ByedpiEngineClient.kt` — isolated native runner lifecycle, SOCKS readiness, stop races/fallback, status queries, and service start IDs.
- `ByedpiValidatorService.kt` and `ByedpiValidatorClient.kt` — isolated parse-only validation, bounded argv, timeout/cancellation, and callback/termination ordering.
- `VpnModeService.kt`, `HevNativeBridge.kt`, `HevVpnConfig.kt`, `EngineStopTransition.kt`, and JNI/native stop glue — TUN descriptor ownership, startup/readiness/stop transitions, fixed config, cleanup order, and synchronization.
- `AndroidManifest.xml` and target SDK configuration — service exposure/process isolation and declared permissions.

This was a source-level adversarial review. Android compile, device behavior, and the Windows acceptance gate were not run during this review.

## Confirmed findings

**No new confirmed product defect was established in the reviewed paths.** In particular, source inspection did not substantiate a lost-stop race in the engine or VPN startup paths: engine stop retries the state CAS, and VPN stop during initialization is deferred until the native initialization callback before requesting native shutdown. Readiness and terminal callbacks are checked against explicit state/generation boundaries.

No source-code fix was justified by the evidence gathered, so this review does not weaken or modify any acceptance oracle.

## Follow-up to verify (not a confirmed finding)

`ACCESS_LOCAL_NETWORK` is declared in the manifest and target SDK is 37, but this source search found no runtime permission request. The manifest comment says it is needed for app-owned egress to local IPs. Verify on an API 37 device whether this permission is runtime-gated for the actual app-owned destination flows and, if so, whether denial causes an observable/recoverable UX failure. Until that device/API behavior is demonstrated, this is recorded as a verification item, not a confirmed defect or a reason to add a permission prompt speculatively.

## Validation boundary

The prior recovery acceptance synchronization fix in commit `e026724` remains unverified by a new Android run. The last available Windows run predates it and had 17/18 selectors pass; its sole failure was the ambiguous baseline-label wait documented in `q36-fresh-log-triage.md`. No claim is made here that the recovery selector or full gate now passes.
