# Skill Family Review — android-pocock & android-pstack vs parents & original

Scope: `android-pocock` (250 lines) and `android-pstack` (204 lines) reviewed against (a) their methodology parents — mattpocock/skills and backnotprop/pstack — and (b) the source skill `android-increment-workflow` (822 lines). Status: ✅ present · ≈ compressed but present · ⚠ was missing → fixed in this round · — intentionally dropped (see §5).

## 1. Verdict

Both skills are now content-complete against the original: every normative rule, taxonomy, protocol, and field lesson survives in at least one compact form, and this round closed the last 10 gaps (§4). Parent methodology is reflected structurally, not just stylistically: android-pocock carries Pocock's tests-as-spec / named anti-patterns / ADR-triple / deep modules; android-pstack carries pstack's rule-table-with-enforcers / fix-at-the-highest-level / encode-in-structure / reflect loop.

## 2. Coverage matrix — original → both skills

### §1 Planning (AI-NATIVE-PLAN-V2)
| Content | pocock | pstack |
|---|---|---|
| Living-spec vs append-only table (incl. `e2e/`) | ✅ §1 | ✅ §2 |
| Increment anatomy (5 steps, `CT-*` traceability, slices) | ✅ §1 | ✅ §2 |
| Stop & Escalate (`Q#`) | ✅ §1 | ✅ §1A |

### §2 Testing pyramid + test contract
| Content | pocock | pstack |
|---|---|---|
| Layer 1 red→green→mutation, CI gate | ✅ §3/§6 | ✅ §1C/§5 |
| Robolectric doctrine + trigger list + glue-tax | ✅ §3 | ✅ §5 |
| Layer 2 headless-direct, launch smokes ≤1–2 | ✅ §3 | ✅ §5 |
| Layer 3 tracer bullet, logcat `[skip ci]` | ✅ §3 | ✅ §5 |
| Test-Writing Contract rules 1–8 (contract id, behavior asserts, isolate, ghosts, sensitivity, no gate-weakening, outcome triage) | ✅ §4 | ✅ R1–R8 |
| Oracle ranking + assert vocabulary (allowed/forbidden) | ✅ §4 | ✅ §4 |
| Stateful-UI preconditions (Busy may be the contract) | ✅ §4 | ✅ R3 |
| One-shot/transient → STATE, never screen-sample | ✅ §4 | ✅ R11 |
| Storage via exported constants (`KEY_*`) | ✅ §4 | ✅ §4 |
| Walking-skeleton (spikes JVM-only; no contract → no instrumented test) | ✅ §4.9 | ✅ R9 |
| UI Journey Gate (template + 5 rules + dialog scoping + example) | ✅ §4 | ✅ §4 |
| Test harnesses are code (E461–E468; IdlingResource > sampling) | ✅ §4 | ✅ R10 |
| Complex behavior designed testable first (3 points) | ✅ §4 | ✅ §4 |
| Platform baseline | ✅ §9 | ✅ §11 |

### §3 Engineering contract + architecture
| Content | pocock | pstack |
|---|---|---|
| Senior preamble + grounding in planning docs | ✅ §5 | ✅ §6 |
| Rules 1–7 (runId/generation, explicit results, no papering over) | ✅ §5 | ✅ §6 |
| SSOT invariant: values not renderers, parity checks, fixture/docs guard | ≈ §5.7 | ✅ §6.7 |
| Producer family → layer mapping (strings.xml / consts / scripts) | ≈ | ✅ §6.7 |
| 2 design questions + 4 building blocks + unidirectional unification | ✅ §5 | ✅ §6 |
| Mechanism from behavior (Service not ViewModel, `schemaVersion`, WorkManager, `:engine` process, live-TUN restart) | ✅ §5 | ✅ §6 |
| Intentional stop ≠ crash | ✅ §5 | ✅ R17 |
| 8 code-quality guardrails (state-as-data, `repeatOnLifecycle`, DI, listeners forward, recreate) | ✅ §5 | ✅ §6 |
| Invariants grep-able / encode in structure | ✅ §5.8 | ✅ R13 |
| Test-only helpers in test source sets (B5) | ✅ §5 | ✅ §6 |
| Reference impl names (BBD `ServiceManager`, DPIMech `BypassVpnService`) | — §5 | — §5 |

### §4 Windows/PS workflow
| Content | pocock | pstack |
|---|---|---|
| PS quoting (`--project-prop`) + `throw` not `exit` | ✅ §9 | ✅ R19 |
| `run_usb_dogfood.ps1` semantics + `-CleanInstall` warning | ⚠ §9 | ⚠ R19/§11 |
| Full Gradle PS command blocks | ≈ §6/§9 | ≈ §7/§11 |

### §5 Git & reporting
| Content | pocock | pstack |
|---|---|---|
| Single branch, never force-push, `refs/arena/rescue/` | ✅ §8 | ✅ R21 |
| Sync-before-editing, guarded fast-path rule | ✅ §8 | ✅ §9 |
| >~10 dedup candidates → STOP (47-file incident) | ✅ §8 | ✅ R20 |
| Ref-reset incident + non-destructive recovery | ✅ §8 | ✅ §9 |
| `.zip` out of root; run-logs territory | ✅ §8 | ✅ §9 |
| Honest reporting (4-part) | ✅ §8 | ✅ §9 |
| Full 60-line fast-path bash + manual fallback steps | — §5 | — §5 |

### §6 Standard ops + §7 efficiency playbook
| Content | pocock | pstack |
|---|---|---|
| Agent verification loop (device = acceptance, never debugging) | ✅ §6 | ✅ §1D |
| Entrypoints list + underscore-helpers note | ✅ §7 | ✅ §7 |
| `restore.sh` semantics (stash ≠ tested content) | ✅ §7 | ✅ §7 |
| `test_local.sh` modes, gate vs diagnostic verdicts | ✅ §7 | ✅ §7 |
| `gradle.sh` pin/checksum guardrail | ⚠ §7 | ⚠ §7 |
| Device handshake (exit codes 0–5, paste fallback, provenance) | ✅ §8 | ✅ §9 |
| Red-gate triage (3 steps, missing-XML fallacy, hypothesis ≠ root cause) | ✅ §7 | ✅ §7 |
| Outcome taxonomy (expected/launched/reported) + write-ahead journal | ✅ §7 | ✅ §7 |
| Selector registration + @Test-count tripwire (KEEP decision) | ✅ §7 | ✅ R14/R15 |
| Capture completeness (64 KiB truncation ⇒ undetermined) | ✅ §7 | ✅ §8/R16 |
| Evidence forensics ladder + "one degraded run is noise" | ✅ §7 | ✅ R18 |
| `triage_ci_run.py` first, INCONCLUSIVE first-class, ≤2 retries | ✅ §7 | ✅ §7 |
| Mutation testing (GREEN baseline, witness, compound mutation) | ✅ §7 | ✅ §7 |
| JVM diagnostic scope + stub-mirror + javap-friendly names | ✅ §7 | ✅ §7 |
| Ops guardrails (sequential gates, cancel-in-progress, release tags, blob egress) | ✅ §7 | ⚠ R23/§9 |
| Arrival cadence + examined-and-rejected + regression corpus | ✅ §6 | ⚠ §1E/R24 |
| Process metrics with decision rules | ✅ §7 | ✅ §7 |
| Bucket triage (product / contract drift / pin-rot; 3 sources of truth = bug) | ✅ §4.8 | ✅ §7 |

## 3. Parent methodology conformance

### mattpocock/skills → android-pocock
| Element | Status |
|---|---|
| Tests as spec; contract ids in every test | ✅ §2/§4 |
| Seams designed upfront (interposition seams declared) | ✅ §4.4 |
| The four anti-patterns (implementation-coupled, tautological, mock drift, horizontal slicing) — named + mapped | ⚠ fixed §3 |
| `implement`: typecheck/single-tests often, full gate at end, compose with review skill | ✅ §6 + defer block |
| `domain-modeling`: challenge terms, canonical words, ADR triple test | ✅ §2 |
| `codebase-design`: deep modules, deletion test, accept dependencies / return results | ⚠ fixed §5 |
| `code-review` two-axis ownership | ✅ deferred to `android-adversarial-review` (explicit) |

### backnotprop/pstack → android-pstack
| Element | Status |
|---|---|
| `correct`: agent assumption ("shortest path that compiles") | ✅ opening |
| `correct`: fix at the highest level (architecture → types → lint → test → docs last) | ✅ §3 preamble |
| `correct`: rule table (rule → enforcer), prove on a real past mistake, drop stale rows | ✅ §3 (R1–R24) |
| `principle-encode-lessons-in-structure` ("the instruction is the symptom") | ✅ opening + R13 + §10 |
| `no-prose`: claims classified; prose = irreducible judgment only | ✅ §4 framing (blinded ablation intentionally not imported — meta-process) |
| `tdd`: failing-before/passing-after evidence; "prefer no test over a bad test"; negative proof | ⚠ fixed §1C |
| `architect`: two shapes, one owner per state, redesign instead of patching | ✅ §1B |
| `arena`: graft the strongest parts; don't average divergence | ✅ §1B (full N-candidate protocol not imported — invocation-level) |
| `reflect`: six-months bar, route findings to structure/backlog, never duplicate a check in prose | ✅ §10 |

## 4. Gaps found in this round — all fixed

1. **pstack: per-edit discipline** (before/after checklist incl. allowed files, negative proof, minimal diff) → §1C "Per edit".
2. **pstack: regression corpus** (named minimal reproduction landed with the fix) → R24.
3. **pstack: examined-and-rejected table** → §1E.
4. **pstack: release tag rules** ("tag pre-exists, never fabricate") → R23 extended.
5. **pstack: blob-egress handoff** (artifact URL to user) → §9.
6. **pstack: wrong cross-ref** "(R19/R20 apply to recovery work)" → "(R20 governs recovery dedup)".
7. **both: `gradle.sh` pin/checksum guardrail** ("never weaken the pinned version or checksum") → §7 entrypoints.
8. **both: `-CleanInstall` wipes app data** warning → wiring section.
9. **pstack: "prefer no new test over a bad test"** (parent `tdd` guardrail) → §1C.
10. **pocock: Pocock's four anti-patterns named+mapped** → §3; **deep-module vocabulary** (deletion test, accept dependencies/return results) → §5.

## 5. Intentional drops (kept out of the template — full versions live in the original)

| Dropped | Why | Where the full form lives |
|---|---|---|
| 60-line guarded fast-path bash + 5-step manual recovery | Runbook weight; rule + pointer survive | original §5 (candidate for `scripts/` if reused) |
| BBD `ServiceManager` / DPIMech `BypassVpnService` names | Project-specific; lessons extracted (single-flight queue, live-TUN restart, stop flag) | original §3 |
| gh CLI manual chain, `GITHUB_STEP_SUMMARY` note | Mechanisms behind `git_actions_ci.sh`; forensics ladder keeps the actionable part | original §6 |
| Full PowerShell Gradle blocks | Wiring-level; task names + quoting/throw rules survive | original §4 |
| `Q34` naming (pstack only) | Universal template; kept in pocock | original §2 |
| Incidental incident colors (E385a screenshot lineage etc.) | Compressed to rules; evidence-linkage rule survives | original §2/§7 |

## 6. Metrics & recommendation (for the future favourite decision)

| | android-pocock | android-pstack |
|---|---|---|
| Lines | 250 | 204 |
| Form | principle + named anti-pattern | rule → enforcer → killed mistake |
| Best for | human onboarding, narrative reasoning | agent enforcement, auditability |
| Rows/holes risk | prose can drift silently | a rule without an enforcer is visible in the table |

Both are content-complete and template-ready (§9/§11 wiring is the only project-specific part). When you decide: pstack is the stronger *operating* skill (its form makes losses visible); pocock is the stronger *teaching* skill. A reasonable endgame is one skill with the pstack rule table as its spine and pocock's judgment prose as its §4 — but that's your call later.
