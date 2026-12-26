
### E539 — I07-22: evidence-based production-health audit; readiness without the tautological greeting
2026-12-26 · branch arena/4c83a3ed-test · device/emulator NOT RUN

What shipped (final half of A1-2):
- Evidence first: production health was ALREADY real-flow in the shipped code — ServiceHealth judged by relay decided/ended records (no sockets), LiveTraffic persists its troubles/results. Building a second synthetic health system would have duplicated the truth with a divergent dial. (Adversarial R1.)
- The one genuine residue: awaitSocks5Readiness greeted OUR OWN relay listener after gating on isServing — the relay answers its own greeting, so the probe proved nothing beyond bound-verified copies and route (EnginePorts/nativeCopyBound + isServing) and could only kill a healthy start by 8 s timeout. Deleted (greeting, Socket/InetSocketAddress imports). Readiness loop extracted as awaitEngineServing (deadline/STARTING-guard/interrupted-sleep) with JVM tests; service delegates.
- INV11.28 records the boundary: synthetic probes exist only as lab measurements (INV11.1/22/27) and never claim production health; a python pin fails if greeting bytes or a dial return to the health paths.
- Honest non-changes: the import validator stays parse-only ("listener was not launched" is its text) — it never claimed liveness; DpiNativeLifecycleAcceptanceTest asserts readiness semantics changed only in message texts (its own greeting remains, as a test oracle, not product evidence).

Validation: EngineReadinessTest 4/0; readiness-condition mutation killed; pin mutation (greeting bytes) killed. Full local gate JVM 336/0, closure 81 files, python OK.
