---
Plan-Format: AI-NATIVE-PLAN-V2
Roadmap-ID: RM-android-bypass
document-role: PLAN-SCHEMA
status: NORMATIVE
---

# Planning Artifact Schema & Grammar (Hybrid Android Workflow)

This schema defines the structure and ownership of planning artifacts in `worklogs/android-dpi-tg-bypass/`. For the full agent execution guide, engineering contract, and Windows/USB testing workflow, see `.github/skills/android-increment-workflow/SKILL.md`.

## 1. Artifact Ownership

```text
worklogs/android-dpi-tg-bypass/
  roadmap.md                     High-level product goal, constraints, increment order, and active increment
  increments/increment-NN-*.md   One self-contained feature plan per major feature/refactor
  notes/
    invariants-and-contracts.md  Cross-cutting product invariants (INV1..INV8)
    open-questions.md            Decision log & open blockers (Q# / RK#) — grows over time by design
    artifact-schema-and-grammar.md  This schema
  acceptance/                    Test index, run-log manifests, and acceptance records
  e2e/                           Real-device (Nothing Phone 3a) verification checklists and records
  ledger.md                      Append-only chronological log of decisions, runs, and milestones — grows by design
```

### Separation of concerns (keep increments clean!)
- **`roadmap.md`** stays short (~1–2 pages): product goal, settled constraints, increment table, and a brief summary of the active increment. Never paste multi-paragraph CI failure diaries here.
- **`increments/increment-NN-*.md`** is a **feature specification and execution plan** (1 major feature = 1 increment). It owns the feature's contracts, invariants, architectural rules, TDD test plan, and ordered slices/steps.
- **`ledger.md`** and **`open-questions.md`** are append-only/growing records for run history, decisions, and blockers. Put detailed run diagnostics and CI failure analysis in `ledger.md` or `acceptance/run-logs/`, not inside the increment spec.

## 2. Roadmap Metadata

```yaml
Plan-Format: AI-NATIVE-PLAN-V2
Roadmap-ID: RM-android-bypass
slug: android-dpi-tg-bypass
date: YYYY-MM-DD
status: PLANNING | IN_PROGRESS | BLOCKED | COMPLETE
active-increment: RM-android-bypass-I<nn>
```

## 3. Increment Metadata & Required Sections

```yaml
Plan-Format: AI-NATIVE-PLAN-V2
Increment-ID: RM-android-bypass-I<nn>
Roadmap-ID: RM-android-bypass
status: OUTLINED | IN_PROGRESS | BLOCKED | COMPLETE
dependencies: [RM-android-bypass-I<nn>]
```

Every active increment MUST contain:
1. **Goal and completion conditions** — concrete, observable exit criteria.
2. **Scope & Non-goals** — explicit boundaries to prevent scope creep.
3. **Architectural & Product Invariants** — links to `INV#` plus increment-specific architectural rules (e.g., thin Activity, typed persistence, background survival).
4. **Traceability & TDD Contracts table** — maps `TEST-ID` → `CT-ID` → `Layer` (`JVM TDD` / `Headless Instrumentation` / `Device USB`) → exact selector or checklist.
5. **Ordered Slices (`SLICE-I<nn>-*`)** — each slice lists:
   - `INTENT`, `PRODUCTION PRODUCER`, `REAL CALLER / EDGE`
   - Typed `CONTRACTS` (`FUNCTIONAL`, `CONSTRAINT`, or `PRESERVATION`, each linked to one `INV:`)
   - Ordered `STEPS` (`- [ ] STEP-...`) with clear verification.

## 4. Hybrid Testing Pyramid & Evidence Levels

| Layer | Where it runs | What it proves | Gate |
|---|---|---|---|
| **1. JVM Unit & Contract TDD** | Local + Push/PR CI (`:app:testDebugUnitTest`) | Parsers, config/schema serialization, state machines, controllers, error/recovery logic. **Mutation testing runs here.** | Mandatory on every push/PR |
| **2. Headless Instrumentation** | Local API 35 emulator or USB device (`:app:connectedDebugAndroidTest`) | JNI `.so` loading, `:engine` start/stop, SOCKS5 handshake, HEV config, `VpnService` lifecycle (without fragile Espresso UI loops). | Local / manual `workflow_dispatch` |
| **3. Real Device USB Dogfooding** | Nothing Phone (3a) via `adb install -r` | Real Wi-Fi & cellular networks, Nothing OS behavior, Recents swipe, VPN consent/revoke, real Telegram & YouTube. | Required to close an increment |

### Status & Evidence Rules
- Keep `PASS`, `FAIL`, `NOT RUN`, `BLOCKED`, and `ERROR` distinct.
- Skipped tests, zero collected tests, or setup/runner failures are `ERROR`, never `PASS`.
- Never claim real-device, carrier, Telegram, or YouTube behavior from JVM or emulator tests.
- If a test contract is found defective, record a `TEST-DEFECT` in `ledger.md` and update the increment cleanly without erasing historical evidence.
