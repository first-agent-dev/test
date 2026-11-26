# I02 — DPI engine and community strategy compatibility E2E (planned; BLOCKED by Q24/Q25/Q28)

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

## Q29 selected external fixture

- [ByeByeDPI corpus](https://github.com/romanvht/ByeByeDPI/blob/ee87264e3bab779d3c23e41e11c45d5f8189faec/app/src/main/assets/proxytest_strategies.list), revision `ee87264e3bab779d3c23e41e11c45d5f8189faec`, line **15** (1-based). Upstream repository [LICENSE](https://github.com/romanvht/ByeByeDPI/blob/ee87264e3bab779d3c23e41e11c45d5f8189faec/LICENSE) is GPL v3; the source bytes are not vendored or packaged.
- SHA-256 of the complete raw asset: `380f4554e4f781ea1c2e70b14586919a20b5be7bc4c196bb991b2b169a7bb365`. SHA-256 of line 15 including its LF: `bc6a2e272bde05d5f2430a7b6118235973746583341201c3c65c0c26b03310f0`. Retrieve raw bytes via the GitHub contents API at the pinned revision; verify both hashes before stripping the terminal LF for UI input. Fetch/hash failure is an acceptance setup error, not permission to substitute a fixture.
- Source mapping at selected engine SHA: `-d` yields ordered disorder operations (absolute and `+s` SNI-relative offsets); `-a` sets the primary group's UDP fake count; `-t` sets that group's TTL; `-A` appends a group with TCP reset, HTTP redirect, TLS error and connect triggers; `-r` adds the fallback group's TLS record operation. No path, CIDR, placeholder, MD5SIG or over-cap value is required. This is source-level classification, not validation by the Android binary. Check group and operation order separately from the SOCKS traversal oracle.

## Planned deterministic composition checks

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
