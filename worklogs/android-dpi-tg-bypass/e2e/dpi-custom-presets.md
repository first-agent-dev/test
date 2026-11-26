# I02 ByeDPI strategy import and typed preset acceptance (planned; BLOCKED by Q24/Q25)

## Purpose and evidence boundary

The user selected ByeDPI `e2684772fbda45f2ff4fc220922a010370534216` and requested low-friction use of existing ByeDPI CLI strategies. Q24 now calls for a safe line importer that converts ByeDPI CLI tokens into app-owned typed/versioned JSON/AST. The old `DpiPresetFixtures.ORDERED` and selectors were based on v0.17.3 and are historical; revise them before implementation. No engine dependency, Android NDK build, or product-runtime acceptance is present.

The upstream engine source provides a CLI grammar, not a canonical strategy bank. Reference compatibility fixtures may be sourced from public downstream lists only after recording exact URL, commit, file hash and license. Do not copy a complete list into the APK without license review. Parser acceptance is not bypass-efficacy evidence.

## Planned importer contract

- Accept one CLI-argument strategy line per profile. Tokenize deterministically; never invoke a shell, expand variables or execute imported data.
- Convert to typed fields while preserving source provenance, operation order, repeats/steps and `-A` group boundaries. Store only typed AST/JSON as executable configuration.
- Preserve signed offsets. Model offset, anchor/region modifiers, repeat count and nonnegative skip/step separately. Bounds: offset −16384…16384, repeat 1…16, skip/step 0…16384. Clamp only otherwise-valid values above an upper cap, preserving offset sign, and visibly report original/effective values. Negative repeat/step and repeat zero are invalid under the pinned parser and reject. Keep original input as inert provenance; never silently clamp. Normalize only to semantics confirmed against the pinned parser; show ignored suffixes (for example trailing `h` in `+nmh`) as warnings, and reject ambiguous/unknown syntax if effective meaning is not established.
- Resolve only exact `{sni}` placeholders using a separately validated test target. Reject other placeholders and unbound use.
- Treat `-S/--md5sig` as platform-conditional until an Android capability check passes. Never silently remove it.
- Reject `-j/--ipset`, CIDR, arbitrary paths/files, listener or daemon options, raw cache state, unrecognized flags and out-of-range values. Preserve last-good on any failure.
- Include Q24's exact pinned engine identity/revision in the canonical model. Do not rely on upstream `--version`, which reports `17.3` without the commit.

## Corpus and boundary tests to define

Use the pinned 60-line reference lists from `romanvht/ByeByeDPI` (`ee87264e…`) and `EwenLoy/ByeByeDPI-x-tg` (`d89df181…`) as external audit inputs, not bundled assets. Static host CLI smoke accepted 120/120 at the parser boundary, but some syntax contains ignored suffixes and downstream `{sni}` substitution. Create owned fixtures for representative cases without republishing the full lists:

1. Ordered operations with signed offset (`-f-1`), repeated operation, colon repeat/step, TLS record, fake-TLS mode, HTTP modifier, UDP fake and TTL.
2. `-A` groups with each admitted trigger; verify group boundaries and order survive conversion.
3. Exact `{sni}` binding to a valid target host; reject missing/invalid target and every other placeholder.
4. `+nmh` normalization warning: prove the parsed AST matches the pinned engine's effective interpretation; reject if a corpus dialect documents a different intended meaning.
5. `-S` capability gate; upper-bound numeric overages clamp with accurate UI warnings and validate only the effective AST; negative repeat/step, repeat zero, unknown flag, CIDR/IPSet, listener/file/cache option, malformed tokenization, revision mismatch and failed native validation reject without changing last-good.
6. Atomic import: every rejection leaves the previous last-good selection untouched and never calls engine start.
7. Native dry-validation has no listener, outbound connection or arbitrary file access. Confirm repeated validate→start→stop can reset parser state.
8. Real UI start with the selected imported profile; assert engine identity, a complete deterministic fixture request through the engine, visible readiness/failure, Stop and listener release.

Define exact TEST-ID selectors only after Q24's typed grammar and Q25's dry-validation/lifecycle API are implemented. Preserve producer and caller/EDGE mutations; zero collection, skip, unsupported profile hidden as success, or fixture-only traffic is not PASS.

## Historical tests

The old six Q24 selectors were tied to v0.17.3 and the 12-option JSON-only contract. Their run E87 is valid evidence that those selectors collected, not evidence for this importer or the selected SHA. Replan/version them through TEST-DEFECT before using them for I02 admission.
