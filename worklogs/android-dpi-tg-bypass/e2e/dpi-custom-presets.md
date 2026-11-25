# I02 custom typed ByeDPI presets — acceptance procedure

## Purpose and limits

This procedure covers the real app import path for a versioned, typed custom preset, engine-side argument validation without starting a listener, and a user-started Proxy request through the pinned ByeDPI engine. It does not certify bypass efficacy, a physical device, Telegram, YouTube playback, or release readiness.

## Contract fixture

Use `DpiPresetFixtures.ORDERED` from the Android acceptance source. It declares schema v1, ByeDPI `0.17.3` at revision `7efde1b1296eaaa187b70e951894dde17527489c`, and two ordered operations: `--split 3`, then `--split 8`. Values are typed JSON objects; the fixture contains no shell command or command-line string.

## Exact emulator selectors

The PR workflow must collect these exact class/method selectors and the summarizer must reject missing, duplicate, skipped, errored or unexpected cases:

- `dev.firstagent.androidbypass.acceptance.DpiPresetAcceptanceTest#rejectWrongRevisionAndForbiddenFlagsWithoutReplacingLastGood`
- `dev.firstagent.androidbypass.acceptance.DpiPresetAcceptanceTest#importOrderedTypedPresetAndKeepListenerStopped`
- `dev.firstagent.androidbypass.acceptance.DpiProxyAcceptanceTest#startProxyWithImportedPresetAndCompleteRealSocksRequest`

The same workflow retains the existing AppLaunch, shell SOCKS and malformed-JSON selectors. Command: `gradle --no-daemon :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class='<comma-separated exact selectors>'`.

## Required outcomes

1. Wrong engine version/revision, excluded `--port`, wrong JSON value type, offset outside `[1,16384]`, and descending repeated split/TLS-record offsets are visibly rejected; the last-good label is unchanged. None may reach native start.
2. The valid ordered fixture is imported through the actual UI. The visible active-preset summary includes the preset name, pinned engine version and ordered operations (`split(3)` before `split(8)`). The engine validator accepts it and port 1080 remains closed until the user explicitly starts Proxy.
3. Starting Proxy with that active preset reports ByeDPI `0.17.3`, completes a SOCKS5 CONNECT and HTTP request to the local fixture, then Stop releases the listener.
4. A real test run records exact collected XML, annotations, commit, emulator/API/ABI, command and verdict in the append-only ledger. Assertion-red against the current shell is expected during test-first; compilation, collection, runner, timeout, skip or summarizer errors are ERROR/BLOCKED.

## Mutation/sensitivity gates (must be executed before admission)

- Remove the native engine-start producer: case 3 must fail on the engine identity or request assertion.
- Bypass the real import/Start caller: case 3 must fail; do not substitute the current direct TCP forwarder as evidence.
- Make validation unconditional success or reorder/drop a typed operation: case 1 or 2 must fail.
- Cause validation to bind/start the listener: case 2 must fail.

No mutation result is claimed by this procedure. Restore each mutation before a product implementation run and record exact expected-vs-observed outcomes.
