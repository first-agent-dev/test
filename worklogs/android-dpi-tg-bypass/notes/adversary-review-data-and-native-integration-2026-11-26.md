# Adversary review — data, native integration, and acceptance seams (2026-11-26)

## Scope

Reviewed modules not covered by the first lifecycle-focused pass: `ByedpiCliImporter.kt` typed parsing and argv lowering, `ByedpiHostlist.kt` and configuration composition, `Socks5ProxyServer.kt` usage, app-owned ByeDPI JNI/native stop/readiness changes, HEV CMake source integration, and the selected data/config/preset/VPN acceptance seams. Vendored upstream HEV/ByeDPI implementation internals were treated as pinned third-party code; this pass focused on app-owned adapters and modifications.

## Confirmed finding and change

**Runtime argv was left stale after a candidate was tested while Proxy had initially been stopped.** Candidate start persists the temporary candidate argv. Recovery correctly stopped the candidate, but `finishRecovery()` only restored runtime argv when `recoveryWasRunning` was true; with no prior engine, it retired the recovery journal without removing the candidate's runtime marker. A later Activity/process recreation could therefore observe arguments for an engine that was already stopped.

`MainActivity.finishRecovery()` now reconciles persisted runtime argv to the recovered state before clearing the journal: prior argv when the Proxy had been running, otherwise an empty list. If persistence fails, recovery remains in the explicit failed/retry state and the journal is retained.

Added a regression path to the already-selected `DpiDataAcceptanceTest#manualConfirmationDoesNotClaimMeasuredConnectivityOrYoutubePlayback`: after stopping the baseline, run and cancel a candidate, then assert the listener stays closed and `runtime_arguments_json` is removed. Existing manual-report and last-good assertions remain unchanged.

## Other review conclusions

- The typed CLI importer bounds input, rejects unsupported/shell syntax, validates typed values, and lowers from the typed model rather than executing provenance text. The deliberate `{sni}` placeholder cannot be lowered without a separately validated hostname; callers reject that case rather than silently substituting it.
- Hostlist parsing canonicalizes IDNs, rejects URL/IP/CIDR/path-like entries, bounds entry and aggregate argv sizes, and exposes an immutable parsed domain list.
- `Socks5ProxyServer.kt` has no production call sites found in this repository; the active Proxy path uses the isolated ByeDPI engine, so the dormant class was not changed.
- The app-owned ByeDPI C changes provide stop/readiness seams around the pinned parser/runner; no additional deterministic issue was established in the source-level race review. The HEV build integration excludes the unrelated upstream JNI wrapper as documented.

## Verification boundary

The user has started the Android gate. No second/full gate was launched from this sandbox. Kotlin compilation and instrumentation for the new regression path remain pending in that gate; source review and `git diff --check` are not substitutes for that result.
