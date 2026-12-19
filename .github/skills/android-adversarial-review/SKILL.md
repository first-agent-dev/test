---
name: android-adversarial-review
description: Standalone, project-agnostic adversarial code review for Android apps. Classify and rank production defects, keep a traceable findings ledger, make authorized fixes, and verify with the project's CI or local Android/Gradle workflow.
---

# Android Adversarial Review

Review Android code changes against production behavior. Keep a ranked findings ledger, distinguish confirmed defects from uncertain risks, and—when the task includes remediation—fix confirmed in-scope issues and verify the exact change.

This skill is standalone and project-agnostic. It does not assume a repository, planning format, app architecture, SDK level, device, CI provider, Gradle task, or test selector. Discover what the target project actually uses; preserve its settled contracts and conventions. Do not import another app's paths, features, architecture or build commands.

Stay in the current authorized work context. If working in an agent-owned feature branch, remain on it. If no work branch is established, follow the repository's contribution process and ask before creating one when that choice is not clear. Do not switch branches, discard changes, force-push, or rewrite history. Preserve pre-existing work.

## 1. Establish project context

Before reviewing or editing, inspect the repository's available Android documentation, architecture notes, product requirements, increment/issue plan, invariants, open decisions, tests and CI configuration. These artifacts may have different names or may not exist. Use them when present; otherwise derive the expected behavior from the task, code, tests, Android platform contracts and focused owner questions. This skill does not depend on any other skill being installed or named.

Identify:

- the requested feature, bug, refactor or APK/release check;
- the expected observable behavior and supported Android/device matrix;
- relevant architectural ownership and invariants;
- test layers and commands the project actually defines;
- CI provider, required jobs, selectors and artifact/report flow;
- unresolved product or technical decisions.

If a blocking question or product/architecture decision is unresolved, record the blocker and ask the owner with options. Do not invent a contract to make the code review easier.

## 2. Establish the review unit and branch state

1. Identify the requested task/feature/bug and mode: `review-only`, `review+fix`, or release-APK validation. If the user asks for review and fixes, use `review+fix`; otherwise do not silently change production code.
2. If the project is in Git, check the current branch, `git status --short`, current commit, and target/base commit. Remain in the current authorized work context. Preserve pre-existing user edits; distinguish them from this task before staging anything. If there is no Git metadata, record the reviewed tree/files and do not imply commit-level traceability.
3. Review the complete relevant diff, including tests, Gradle/build config, manifests, workflow scripts, and reporting/summarizer code. Then inspect surrounding production call paths and the active plan/invariants. A diff-only review is insufficient for state/lifecycle or security behavior.
4. Before editing, state briefly: task/contracts/invariants and test IDs if the project uses them, allowed files, current-vs-target behavior, likely failure modes, and planned test layers. Keep this small and actionable; do not invent repository-specific ceremony.
5. Store detailed findings in the repository's existing review/worklog location. If none exists, create a focused review file in a location appropriate to that repository (for example `docs/reviews/<task>-adversarial-review.md`). If the project maintains a chronological decision/test ledger, append a concise milestone/run/commit entry there; do not turn a roadmap or product spec into a failure diary.

## 3. Adversarial review procedure

Review each change as if trying to make its intended contract fail in production.

### 3.1 Trace contract to execution

For each changed contract, trace:

`real caller / Android entry point → owner/orchestrator → state/store → async/native/external effect → result observed by user or caller`.

Check the actual implementation plus tests, not comments or intended design alone. Cover normal, negative, cancellation, stale callback, process/lifecycle death, persistence failure, native/dispatch/cleanup failure, permission denial, malformed input, and recovery paths relevant to the task. When reviewing a consolidation/reduction change, verify each merged or deleted unit one by one against the semantic guarantee it carried (not just its shape): two helpers that look similar may encode different contracts (e.g. "ok to continue" vs. "feature absent"). Expect and demand an examined-and-rejected record for candidates left unmerged; "safe reserve exhausted" is a legitimate outcome of honest reduction work and must be stated as such.

### 3.2 Apply the project's architecture and Android checks

Use the target project's documented architecture and invariants first. The following are review heuristics—not mandatory architecture prescriptions. Apply them when they fit the app's behavior and design; do not force a service, single-owner model, run ID, or particular state library onto a project without evidence that it is appropriate:

- Is UI code mostly rendering state and forwarding actions, with long-lived work owned by an appropriate lifecycle component?
- Do UI, notifications, receivers, deep links and other entry points enforce the same validation and authorization rules?
- Are state transitions serialized where necessary, and can stale asynchronous callbacks overwrite newer state?
- Does required state survive process death using the project's intended persistence model?
- Are storage, dispatch, callback, native cleanup and recovery results handled explicitly? Logging an error is not handling it; do not report success if a required operation failed.
- Are dependencies and responsibilities clear, without unnecessary business logic or long-running work in UI callbacks?

For Android projects, also inspect relevant APK/platform boundaries: merged manifest and release flags, exported components and permissions, deep links/intents/extras, PendingIntent semantics, provider/URI handling, WebView bridges, storage/backups/logs, TLS/network config, permissions, lifecycle/background limits, native/JNI interactions, SDK/dependency risk, privacy and user-visible failure behavior. Use `references/android-review-checklist.md` as prompts, not as automatic findings.

### 3.3 Adversarially inspect the tests and gates

For each new/changed test, ask:

- Does it assert the user-visible contract, or merely mirror implementation details?
- Does it exercise a real caller/edge as well as the producer? Can the tested method pass while the real entry path is broken?
- Are both positive behavior and rejection/error behavior covered?
- Can it pass if the producer is removed, the caller bypasses it, the result is stale, an error is logged but ignored, or the expected test is never collected?
- Are selectors, expected test counts, summarizer behavior, exit status, timeout and artifact paths still strict? Did the diff weaken or skip a gate?

Where safe and practical, use a targeted JVM mutation check for new pure logic: temporarily break/remove the producer and, where useful, bypass the caller/edge; confirm the targeted test turns red; restore the exact source and verify the clean diff. If the project has a mutation-check convention, follow it. Never commit mutation artifacts. A green test that cannot detect a representative defect is weak evidence—improve the test before trusting it. Interpreting results: a mutation that SURVIVES while a second guard covers the same behavior (duplicate validation at gate + owner, layered admission checks) is evidence of layered defense, not a weak test—prove kill power with a compound mutation disabling both guards, and say so in the ledger. A kill counts only with the expected assertion witness; a compile failure proves nothing about sensitivity.

Do not modify expected outputs, selectors, assertions, timeouts, summarizers, or CI gates merely to make a failure green. Any test-contract change must be justified by the product contract, verified against existing behavior, and documented.

## 4. Decide whether a finding is a production defect

Every candidate gets an explicit status; do not report a suspicion as a confirmed bug.

- **Confirmed production defect:** the affected code/config is in the target release or intended production path; a realistic caller/state can reach it; it violates a settled contract/invariant or causes a concrete user, data, security, privacy, availability, or compatibility impact; and evidence is reproducible or otherwise direct.
- **Probable / needs validation:** strong code evidence but one material fact is missing (for example remote configuration, device/API behavior, or backend response). State exactly what test or owner answer resolves it.
- **Needs product clarification:** expected behavior, migration, API compatibility, or policy is undecided. Record options and ask; do not implement a guessed policy.
- **Not a defect / false positive:** code/test evidence shows it is unreachable, debug-only, already guarded, misread, or has no relevant impact. Keep a short rejection reason in the ledger.
- **Hardening / quality opportunity:** useful cleanup or defense-in-depth without a demonstrated production failure. Keep it separate from confirmed defects and avoid severity inflation.

A missing preferred pattern is not automatically a bug. Conversely, a non-reproduced crash/race is not automatically false: explain the source-level proof, confidence and missing runtime evidence. For APK-only analysis, state binary/decompiler limits; client evidence alone cannot prove server authorization.

For each finding, write: exact behavior and root cause; source location and changed commit; affected caller/entry point; preconditions; concrete impact; evidence/reproduction; confidence; production status; proposed correction; and the exact test that should guard against regression.

### Suspicion lifecycle (label, validate, close)

During review, uncertain concerns are **suspicions**, tracked as `S1…Sn` in the ledger; they are not findings until validated. Every suspicion must reach an explicit end state—confirmed (becomes a finding), rejected (one line of evidence why not), or deferred (named missing evidence + owner question). A suspicion never silently becomes a fix, and never silently disappears. Validation means one of: a targeted test/mutation that demonstrates the behavior, a trace through actual callers that shows unreachability, runtime evidence, or a product decision from the owner. This discipline keeps fix queues evidence-backed and prevents "review atmosphere" from masquerading as defects.

## 5. Rank and group the findings

Track independent dimensions:

- **Impact:** Critical / High / Medium / Low / Informational, with app-specific rationale.
- **Reachability:** caller, required state/privilege, device/API/config, user interaction, affected population.
- **Confidence:** High / Medium / Low, based on direct code/tests/runtime evidence.
- **Production status:** Confirmed / Probable / Needs clarification / Not a defect / Hardening.
- **Priority:** P0–P4, based on impact, realistic reachability, breadth, confidence, urgency and fix cost. Explain the ranking; do not calculate it as `severity × confidence`.

Suggested priorities: **P0** immediate systemic/severe compromise or critical production outage; **P1** high-impact reachable defect or release-blocking failure; **P2** significant but bounded behavior/security/reliability issue; **P3** limited edge case or moderate hardening; **P4** informational/low-impact opportunity. Adapt to project policy. Keep impact severity and delivery priority distinct; a high-impact but unverified issue may be urgent to investigate without being called confirmed.

Group by shared root cause only when the same coherent change resolves the cases. List each affected caller/location and preserve per-path evidence/status. Keep independently fixable defects separate even in one file. Sort by priority and production confirmation, not by file order or scanner score.

### Clarifications

Ask focused, evidence-backed questions, not broad “what should happen?” questions. Say what the code currently does, which invariant/contract is implicated, the plausible impact, and the exact decision required. Examples: should stop win over a delayed start callback? Is this persisted value authoritative after process death? Is retry safe after dispatch reports failure? Is this permission/device/API in the supported matrix? Keep the finding provisional while waiting; do not quietly close or downgrade it.

## 6. Fix findings from the evidence

In `review+fix` mode, fix confirmed, in-scope defects with settled expected behavior. Ask before changes that alter product policy/API compatibility, data migration, security trade-offs, or broad architecture. Do not “fix” hardening suggestions by widening scope without user approval.

For each accepted fix:

1. Reconfirm against current source and exact commit; verify no concurrent change already addressed it.
2. Add or strengthen the contract test first (RED) at the right layer. If the project uses contract/test IDs or a traceability table, update it so the behavior maps to the relevant test(s) and JVM, instrumentation, or device layer.
3. Make the smallest coherent change at the correct owner/trust boundary. Preserve one-way dependencies, lifecycle ownership, serialized state transitions and explicit error handling. Avoid speculative frameworks and unrelated refactors.
4. Ensure the test would fail against the original defect (targeted mutation/negative case when practical). Do not write brittle assertions that lock private implementation details.
5. Run the narrow test immediately, then relevant required gates. Inspect the full diff, confirm only allowed files changed, remove temporary mutations, and run `git diff --check`.
6. Update the finding with the fix commit and test evidence. “Code changed” is not “verified fixed.” Land a named minimal reproduction (regression-corpus entry) with the fix at the lowest layer that can see the defect; the name carries the defect story.

If asked for review-only, do not implement a production change; provide the ranked ledger, suggested patch direction and exact test plan. Documentation/ledger updates are okay if they follow repository conventions.

## 7. Test through the right layer

Use the project's documented Android testing pyramid; do not invent a local command or claim a test layer ran when it did not.

1. **JVM unit/contract tests first** for pure Kotlin parsers, stores, state machines, orchestration, classifiers and deterministic behavior. This is the fast, repeatable default gate for most code.
2. **Headless instrumentation** only for Android framework, JNI/native loading, process/service boundaries, TUN/VPN, real platform APIs or other behavior that cannot be proven on JVM. Test services/bridges directly where the project requires; do not add fragile UI/Espresso tests unless the user-visible UI path itself is the contract.
3. **Physical device/manual dogfooding** for OEM lifecycle/background behavior, actual network/carrier behavior, VPN consent, hardware-specific issues, or real third-party app flows. Emulator/CI evidence does not prove these. Ask the user to run the exact manual checklist on their configured PC/device and return results when the agent lacks that environment. When the project defines a device evidence handshake (a user-run producer script publishing a signed-off result document with commit provenance), use it: request exactly one run with the expected SHA, wait for the evidence commit, and validate provenance before accepting the result—stale evidence proves nothing, and the agent never executes anything on the user's machine.
4. **Build/lint/release checks** as specified in the repository. For release claims, validate the release variant/artifact; debug build success is not release evidence.

Classify test outcomes accurately:

- **Product assertion failure**: possible defect; trace to exact contract and code path.
- **Infrastructure/setup error** (SDK/AVD boot, shell helper, emulator unavailable): not a product PASS or FAIL; fix runner or request local execution.
- **Instrumentation error** (focus/window/runner exception): not a product assertion failure unless evidence ties it to app behavior.
- **Skipped, missing, duplicated, or unexpected selector**: gate/evidence failure, never PASS.
- **Artifact/log transport failure**: separate from test outcome; use available summaries/annotations or ask for the exact missing evidence.
- **Not run**: say not run. Never infer success from a build step or a green unrelated job.

## 8. Choose the project's CI or local Gradle workflow

### CI (GitHub Actions or another configured provider)

Before launching CI, inspect the repository's workflow/configuration and any local CI runbook. Perform and record an adversarial diff review of production code, tests, workflow, selectors, result summarizer, helper scripts and artifact paths. Do not assume CI tested uncommitted changes.

1. Check workflow triggers/path filters and required jobs/selectors. Commit and push only when the user's branch workflow calls for it and the current work context authorizes it; never switch branches, force-push, or reset away work.
2. Use the repository's documented CI command/provider. If the agent has no CI credentials or the workflow cannot be triggered safely, give the owner the exact next step.
3. Identify the run and verify its tested commit SHA equals the intended commit. Wait for completion and inspect every required job and exact test summary/annotations. Follow artifacts only when they answer a specific unresolved question; confirm each artifact belongs to the same run/SHA.
4. Report exact run URL/ID, branch, SHA, job conclusions, selector/test counts and artifacts. Separate app failures from infrastructure and transport errors.

When a repository has a detailed CI runbook, follow its tested procedures rather than guessing commands. Do not copy exceptional Git recovery snippets unless their preconditions are verified; when remote history diverges, preserve work and use a verified non-destructive recovery or ask.

### Reading a failing CI run (app defect vs. platform degradation)

A single failing device/emulator run is not a regression verdict. When the project provides a triage tool (e.g. `scripts/triage_ci_run.py <run-id>`), run it FIRST and treat its `VERDICT` as the structured starting point—the tool prints the matched environment signatures and quoted product assertions. Then verify by hand, gathering evidence in order: (1) the job annotations for the exact assertion and test ID; (2) per-test logs or durable evidence bundles the project publishes for failed runs; (3) the product's own decision logs on the exercised path—did the code log the correct decision? Check platform-degradation signatures: the failing step or selector moves between identical runs; system services are themselves failing in the logs (crashed dumps, notification-manager list errors); tooling transport errors (adb timeouts, nonzero helper exits); UI "device busy" warnings; or setup fixtures timing out before product code runs. Compare against a historical pass at a known SHA on the same infrastructure. A correct product decision in the logs plus a failing await points at the observation layer or environment; only a wrong product decision (or the same assertion failing twice with healthy logs) is code signal. Never weaken a gate, retry until green, or declare a regression from one degraded run.

### User-run local Gradle / device tests

If the agent lacks the project's JDK/Gradle/Android SDK/emulator, do not repeatedly retry unavailable local builds. Give the user exact **copy/paste-ready commands for their operating system**, derived from the actual wrapper, modules, selectors and test docs. Use Windows PowerShell when the user's machine is Windows. For example, only if these tasks exist:

```powershell
.\gradlew.bat :app:testDebugUnitTest
.\gradlew.bat :app:lintDebug :app:assembleDebug
```

Include the exact commit SHA, targeted test command, required broader gates and optional instrumentation/device command. In PowerShell scripts, check `$LASTEXITCODE` after native commands; avoid closing an interactive terminal with `exit` if the local workflow warns against it. Ask the user to return full failing test/Gradle output, command, device/API and SHA—not only “it failed.” Record user-run evidence with who/where/when and distinguish it from agent-run evidence.

Do not block the rest of a review on unavailable device evidence: mark that gate open and give a precise manual checklist. Do not state physical-device or real-network acceptance until that layer actually passes.

## 9. Branch, commits, ledger, and final handoff

- Make changes only in the authorized working branch/context. If it is an agent-owned feature branch, keep using it; otherwise follow the repository's contribution process. Never switch/rename branches, force-push, `reset --hard`, or discard unstaged user changes.
- Keep commits small and tied to a finding/task slice. Push only when the user or the repository's documented process authorizes it. Before commit/push, inspect `git status`, `git diff --check`, full diff, tests and CI changes. If remote history advanced unexpectedly or status contains unrelated work, stop and preserve everything; diagnose before integrating.
- Keep the detailed findings ledger in the project's existing worklog/review structure. Use stable IDs and append dated status/decision changes; do not rewrite historical test results. Log CI run URL/ID, exact SHA, selector summary, artifact names, local/device evidence and open gates in the project's chronological ledger.
- Use `references/finding-schema.md` for ledger fields and `references/report-template.md` for final summary. Separate confirmed defects from likely issues, clarification blockers, rejected leads and hardening.
- Handoff must state: changed files and commit SHA; finding IDs fixed/open; exact PASS/FAIL/ERROR/NOT RUN by JVM/instrumentation/device/release layer; CI URL or exact user PowerShell commands; remaining gates and the next required action. Do not claim tests or layers that did not run.

## 10. APK artifact notes

When an APK is available, treat it as corroborating release evidence: record SHA-256, package/version, build variant, merged manifest, SDK levels and signing details using locally available Android tools such as APK Analyzer/`apkanalyzer` and `apksigner`. For split APKs, obtain the complete set. Compare the APK to the branch commit/build variant before claiming a fix shipped. APK-only decompilation is approximate and cannot establish backend behavior; request source/mapping for maintainable fixes. Never re-sign or upload an artifact unless explicitly authorized.

## Reference material

- Repository's primary Android workflow and test conventions are normative for commands, architecture, planning, and test layers.
- OWASP MASVS/MASTG are coverage prompts, not a compliance certificate: <https://mas.owasp.org/MASVS/> and <https://mas.owasp.org/MASTG/>.
- Android platform and artifact behavior should be checked against current official docs: <https://developer.android.com/privacy-and-security/security-best-practices>, <https://developer.android.com/guide/components/intents-filters>, <https://developer.android.com/studio/debug/apk-analyzer>, <https://developer.android.com/tools/apksigner>.
