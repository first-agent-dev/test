# I02 — DPI engine and community strategy compatibility E2E (planned; feature acceptance BLOCKED by Q24/Q25/Q28 runtime gates)

## Status and purpose

**Status: NOT EXECUTABLE until Q24/Q25 resolve selected-SHA validation/lifecycle and Q28 resolves the VPN adapter for VPN testing.** The engine is selected as ByeDPI `e2684772fbda45f2ff4fc220922a010370534216` (Q26). This runbook specifies evidence boundaries only; it does not claim profile compatibility or bypass efficacy.

The goal is to prove that a real community-sourced strategy, if admitted by the selected typed app schema, survives import, validation, explicit start, real traffic and stop through the actual app caller. It also proves unsupported syntax cannot silently fall back to defaults or replace the last-good preset. A parser-only pass, summary label, or successful HTTP probe is not bypass/device certification.

## Preconditions to make this executable

Record and resolve all before adding exact TEST-ID selectors:

1. Use the Q26-selected ByeDPI commit and document the exact no-root Android traffic-ingress contract; verify that commit is the source built into the artifact.
2. For ByeDPI-native V1 profiles, record the pinned source revision, typed representation and applicable license. If a Zapret→ByeDPI conversion is later justified by a reproducible capability gap, select and record one named source strategy, URL/revision, file hash, license and conversion rationale. Existing Flowseal/Zapret examples are research cases, not selected V1 inputs. Do not put private channel credentials or secrets in the repository.
3. Classify every construct in the selected source as: supported with an audited typed mapping; explicitly unsupported and rejected; or requiring a new product decision. No implicit shell parsing or engine-default fallback. Explicitly classify ByeByeDPI `-j` CIDR/IPSet against Q9 (currently unsupported) and exercise unknown/unsupported compound flags while verifying last-good preservation.
4. Establish a safe engine-specific validate/start/stop/readiness API and platform build for the agreed ABI. The dry-validation path must not start a listener or connect to a destination.
5. Version the updated I02 CT/TEST mappings and exact selectors if the current ByeDPI-specific tests change. Confirm exact collection and both producer-removal and real-caller/EDGE sensitivity before production implementation.

## Planned deterministic composition checks

### Q25 validator service gate (TEST-I02-1.14)

Run the exact `DpiNativeLifecycleAcceptanceTest` selectors on the API 37 emulator after the pinned NDK library is built:

- `validateInFreshProcessWithoutBindingListener`: hold a dynamically reserved IPv4 loopback port open, pass supported CLI lines through the app-owned Q24 importer and assert pinned native parse success while the reserved port remains owned by the test. Repeat validation and require distinct process-instance identity; unsupported CLI syntax must reject before launching a native process.
- The former `invalidNativeArgumentsNeverReportAccepted` selector was retired in SLICE-I06-5.4 as a JVM duplicate: malformed-input rejection is covered by `ByedpiCliImporterTest.rejectsInvalidRepeatAndStepInsteadOfClampingLowerBounds` (and `rejectsShellSyntaxInvalidValuesAndHostlistForms`), and the "never accepted" terminal family by `EngineStopTransitionTest.readinessTimeoutRemainsFailureButOnlyAsTerminalOutcome` on the JVM layer.
- Mutation kill target: change the JNI bridge to return success without `parse_args()` during validation; the `validateInFreshProcessWithoutBindingListener` parse-success assertions must fail. A second side-effect mutation invokes `main()`/`run()` during validation; the occupied-port acceptance test (`occupiedPortAndStartupCancellationDoNotReportRunning`) must fail rather than claim a clean dry parse. Restore both mutations and rerun the exact selectors.
- This gate verifies parser-only validation in the isolated service process. It does not prove engine start/readiness/stop, SOCKS forwarding, proxy traffic, or VPN/TUN behavior; those remain distinct tests below.

### A. Import supported profile through the actual UI

Use one representative profile from the user-selected ecosystem, not a hand-authored trivial profile. The current source audit identifies structural cases to consider: ByeByeDPI ordered/compound flags plus `-j` CIDR; Flowseal per-protocol rules, hostlist/IP-set includes/excludes and fake payload assets; Zapret v1 `--dpi-desync` rules; Zapret2 payload/L7 selection and Lua actions. These are distinct grammars, not one combined fixture. Select only cases belonging to the chosen engine/source.

- Import one source-controlled representative profile through the same UI/storage path used by a user; do not inject a pre-parsed object directly into the engine.
- Assert selected engine identity/revision, profile identity and a concise ordered-operation summary match the declared typed model.
- Assert validation succeeds while the app-owned engine listener is closed and no target connection is made.
- Verify unknown fields, forbidden engine options, malformed types, unsupported constructs and out-of-range values are visibly rejected; the previously imported last-good profile remains unchanged, and native start is not called.

### B. Explicit caller, request path and stop

- Tap the real app Start action for Proxy mode; assert the selected engine reaches its observable READY state, not merely that a thread/service was created.
- Send SOCKS5 CONNECT and a complete request to a deterministic local fixture through the engine listener; verify the fixture observed the request and the client read the complete expected response.
- Assert the engine identity/profile is the selected one. A direct-forwarding stub or unrelated process on the expected port must not satisfy this check.
- Tap Stop; await engine shutdown and assert the listener is unavailable. Occupied-port/start failure must return a visible failure rather than stale RUNNING.
- Keep VPN/TUN consent, routed traffic and revoke in its separate `TEST-I02-2.1` gate; a Proxy E2E cannot stand in for VPN evidence.

### C. Mutation and bypass edges

Run each mutation separately against the exact relevant selector, restore it before the baseline run, and record expected vs observed:

- Remove the selected engine request-path producer: the fixture request or engine-identity assertion must fail.
- Bypass the actual import/Start UI caller: the imported-profile request must fail; no test-only direct engine start is accepted as the caller witness.
- Make native validation unconditional-success, drop/reorder an operation, or map unsupported input to defaults: the import/order/last-good assertion must fail.
- Make dry validation bind/start the listener or connect to a destination: the no-side-effect assertion must fail.
- Bypass Stop/readiness reporting: the stop/release or truthful-state assertion must fail.

Infrastructure, build, collection, timeout, skip, selector mismatch or a missing test artifact is ERROR/BLOCKED, not an assertion-red mutation kill and not PASS.

## Q28 native smoke and ledger-append E2E plan

For each TEST-I02-2.2 hosted run, use this evidence-to-ledger procedure before changing a step checkbox:

1. Resolve the exact commit SHA and run ID from the Actions run page; inspect every job/step and the strict Android instrumentation summary/per-selector Check annotations. Do not infer the test outcome from a green JVM job or uploaded artifact.
2. Require exact selector collection with no missing, duplicate, unexpected or skipped cases. Record the exact `hevNativeBridgeLoadsPinnedRevisionAndExposesStats` verdict independently from the whole-run conclusion; a red unrelated selector/error does not erase this smoke result, and the smoke result does not erase those failures.
3. Record the JVM/lint/debug build outcome and the configured native ABIs separately from the API 37 x86_64 runtime. The smoke oracle is exact pinned revision equality plus a four-element upstream stats call while HEV has not been started. It proves library packaging/JNI/API linkage only.
4. Append one immutable E# entry to `../ledger.md` with commit, plan/test IDs, run/job IDs, exact counts and selector outcomes, environment/ABI, strict-run conclusion, static/runtime mutation scope, artifact metadata, any log transport failure, reviewer and explicit evidence limits. Never rewrite a prior run's result.
5. Keep `STEP-I02-2.0` open until its planned producer-removal and JNI caller/API-edge negative checks have been demonstrated against the exact Android smoke selector after successful collection. Static consistency-test mutations are useful but are not substitutes for those native runtime mutations. Keep `STEP-I02-2.1` open until app-owned VPN consent, truthful readiness, routed traffic and revoke pass independently.
6. Run `test_plan_consistency` and the full acceptance tooling suite after the append. A successful ledger schema/consistency test checks documentation structure only; it cannot upgrade emulator evidence to VPN/device acceptance.

Current hosted evidence for this boundary is appended as E188. Its exact smoke selector passed, but the full API run had eight focus ERRORs and the separate expected missing-VpnService FAIL; neither the Android producer/caller runtime mutations nor the VPN data path are proven.

### Required Android runtime mutation sequence for TEST-I02-2.2

The full API 37 job now runs `.github/scripts/run_hev_smoke_mutations.py` before the unchanged 14-selector suite. Its exact selector is `DpiVpnAcceptanceTest#hevNativeBridgeLoadsPinnedRevisionAndExposesStats`.

1. Run a clean, unmutated baseline and require exactly that one JUnit testcase to pass.
2. Remove only `add_subdirectory(hev)` from the app CMake root. A clean native/app build must complete and the exact selector must be collected as one test failure containing `UnsatisfiedLinkError`. A build/runner error or absent/duplicate XML is not a producer kill.
3. Restore CMake, then replace only the `hev_socks5_tunnel_stats(...)` call in `hev_jni.c`. The exact selector must be collected as one assertion failure containing the sentinel-output diagnostic. The JNI bridge initializes the four output slots to `SIZE_MAX`; the upstream API must overwrite each one with zero while the tunnel is uninitialized. This makes bypassing the actual native caller edge observably different from a valid zero-counter result.
4. Restore both original source files byte-for-byte in a `finally` path, require the exact selector to pass again, and remove its temporary XML from the normal acceptance result directory while retaining phase XML/logs under `artifacts/hev-smoke-mutations/`.
5. Only then run the existing full acceptance runner and strict summarizer over the same 14 expected selectors. Any wrong failure reason, compile failure, selector mismatch, timeout, skip, restoration failure, or unexpected pass fails the job. The Q29 lane is unchanged and never runs this mutation sequence.

The host-side `test_hev_smoke_mutations` tests exercise the automation and fail-closed classification with a fake Gradle process; they do not count as Android mutation evidence. Only successful execution of all four Android phases (baseline, producer removed, JNI edge bypassed, restored) on the hosted API 37 emulator closes the runtime sensitivity requirement.

## Device evidence and limits

On the selected physical target, repeat the explicit Proxy path with the same engine/profile hash and record device model/build, ABI, Android API, network route/provider, app revision, engine revision, exact actions/commands and observer. A local fixture proves composition and request traversal through the selected local engine; it does **not** prove that DPI was bypassed on the Internet. Record real target-site/capability observations separately, and do not claim YouTube playback without the official YouTube app manual oracle. VPN and Telegram network acceptance remain separate gates.

## Ledger append checklist

For each run append an E# entry with:

- code commit and plan/test version;
- selected backend source commit/release, build ABI and license/notice provenance;
- profile source URL/revision/hash, normalized typed representation and unsupported-field outcomes;
- exact selectors/commands, test collection XML and annotations;
- device/emulator, Android API, network route/provider and reviewer;
- PASS / FAIL / NOT RUN / ERROR at the evidence level actually exercised;
- mutation name, expected assertion, observed result and restoration confirmation;
- explicit limitations (especially no bypass-efficacy or YouTube claim from a fixture request).

No selector or test result is claimed by this planned procedure. Q26 engine selection is complete; Q24/Q25/Q28 and exact TEST-ID mapping remain before executable acceptance.
