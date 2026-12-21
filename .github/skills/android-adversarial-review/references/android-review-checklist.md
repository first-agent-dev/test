# Android review checklist

Use these as **prompts**, not automatic findings. Apply only to production paths and supported platform versions that are relevant to the review. Confirm reachability and impact before classifying a defect.

## Build, manifest, and platform boundary

- Do not rely on `requireNotNull`/`!!` smart-casts to survive code motion: the contract covers only the enclosing scope. Bind an explicit non-null `val` when later calls need the non-null type (compile trap: androidTest only fails on device/CI lanes).

- What are the actual min/target/compile SDKs and supported Android/API/device matrix?
- Does the merged manifest match source intent for each build variant? Check debuggable/release flags, backup settings, exported components, intent filters, permissions, foreground-service types, and provider authorities/grants.
- Can another app or shell reach an exported Activity, Service, Receiver, Provider, deep link, or intent action? Is the caller authorized at the owner boundary?
- Are runtime permissions, special permissions, and app-ops requested and handled with least privilege? What is the user-visible denial/revocation behavior?

## Intents and notification actions

- Are implicit intents constrained to the intended package/component? Are external extras, URIs, action names, and identifiers validated before state mutation?
- Do UI, notification, receiver, and deep-link entry points converge on the same owner and validation rules?
- Do `PendingIntent` identity, mutability, flags, request codes, and data URIs match the intended freshness/replay contract? Can an old token be reused or updated in place?
- Can notification actions overwrite a lifecycle callback/receiver or target the wrong run/operation? What happens when the owner/service is stopped, recreated, or process-restarted?

## Lifecycle, concurrency, and background work

- Which component owns long-lived work and the user-visible truth? Can Activity destruction, service recreation, process death, task removal, device reboot, or system revoke interrupt it?
- Are foreground services started promptly and with the correct declared type? Are notification permission denial, channel changes, and foreground-stop semantics handled?
- Are asynchronous callbacks fenced by the correct run/generation/operation identity? Can callback order, duplicate callbacks, status snapshots, cancellation, executor rejection, or late cleanup overwrite newer state?
- Are broadcasts ordered/permission-scoped as required? Are dynamically registered receivers unregistered on every relevant lifecycle path?
- Are locks, executors, timers, sockets, file descriptors, VPN descriptors, native workers, and coroutines released exactly once on success, failure, cancellation, and process exit?

## Persistence, storage, and privacy

- Is durable state authoritative and versioned where required? Are write, fsync/replace, corruption, partial-write, recovery, and migration failures handled explicitly?
- Can backups, logs, notifications, crash reports, diagnostic exports, clipboard content, or temporary files reveal secrets or sensitive user data?
- Are file paths, content URIs, URI grants, and provider path rules constrained against traversal or unintended sharing?
- Can stale persisted state be mistaken for a live owner, accepted operation, or successful cleanup?

## Networking and WebView, when present

- Are TLS trust settings, cleartext allowances, hostname verification, redirects, proxy configuration, and endpoint authorization explicit?
- Are network timeouts, partial responses, DNS/network changes, cancellation, retries, and error classification safe and bounded?
- For WebView, are JavaScript bridges narrowly scoped, origins and navigation constrained, file/content access minimized, and SSL errors handled fail-closed?
- Does client validation merely improve UX, or is server-side authorization the actual security boundary? Do not infer backend behavior from client code alone.

## Native/JNI and dependencies

- Are ABI coverage, pinned native revision, argument validation, JNI error propagation, thread attachment, signal/stop behavior, and resource ownership explicit?
- Can native initialization or cleanup fail after the app has persisted an accepted/ready state? Is the observed state truthful after a crash or process death?
- Are dependency versions and build inputs reproducible and appropriately pinned? Is a claimed vulnerability or compatibility issue actually reachable in the shipped variant?

## Tests, CI, and evidence

- Does each test exercise the real caller/Android edge as well as the producer where the contract requires it?
- Before each stateful UI action, does the test establish the contract-specific state required for that path (not merely that a control appeared)? Is an in-flight/Busy precondition intentional when that is the contract?
- Are positive, rejection, stale, cancellation, process-death, and persistence-failure paths covered at the correct layer?
- Can a test pass if its selector is missing, skipped, duplicated, or not collected? Are summaries and exits strict? Does the report distinguish not-launched from attempted-without-result without guessing the cause from missing XML alone?
- Do artifact paths preserve the diagnostics named by their manifests, and are bundles bounded/sanitized without relaxing completeness checks?
- Is each claim tied to the exact branch/SHA, run, selector, device/API, and artifact? Separate code evidence, JVM evidence, instrumentation evidence, and physical-device evidence.
- SSOT producer: are any contract values (texts, ids, timeouts, exit codes, schemas) duplicated in consumer layers instead of referenced from the producer? Is each cross-language contract pair pinned by a parity check?
- Layer placement: is every piece of contract policy (timing, queuing, coalescing, composition, ownership, admission) covered by a JVM pin? Does any device test contain harness machinery (sampling, windows, multi-surface witnesses) that should be a pure, JVM-tested core?
