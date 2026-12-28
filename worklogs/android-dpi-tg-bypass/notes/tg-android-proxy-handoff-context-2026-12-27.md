# Context for the next session: Telegram Android proxy handoff and config defects

Date: 2026-12-27 (UTC)  
Branch at preparation: `arena/34618dc9-test`  
HEAD at preparation: `b44c4a2616a3c7294365a2e6d39884282252d75c`

## Purpose and evidence status

This is a self-contained research handoff for a verification session. It separates:

1. behavior established by reading the official Telegram Android source;
2. source-derived candidates in this repository that still need reproduction or a focused test;
3. historical test results that were not rerun in this research turn.

At preparation no production fix had been made. The working tree already contains modifications and untracked files; do not reset or clean it indiscriminately. The hardening addendum at the end records the subsequent fixes and their evidence status.

Standing constraints:

- application configuration contains active secrets; never copy secret values into this file, logs, URLs, or chat;
- traffic is forwarded to Telegram only with the configured key;
- key stability across updates is desirable, but stability alone is not enough: key loss/reissue must not cause a connection storm;
- the user reports that auto-switch is off and that the newest record is selected after the handoff. Treat both as user-reported behavior requiring device/version verification, not as an official-client invariant;
- the user clarified that they manually press **Connect proxy** in Telegram on each handoff. The research below therefore concerns the confirmed deep-link flow, not merely opening a URI.

## 1. Official Telegram Android research

Official repository: `TelegramMessenger/Telegram-Android`  
Inspected commit: `4a0740dc2a41e53bbb563eee9dafdcf3999bb8d7` (master at research time; commit message identifies 13.4.6).

### 1.1 Our handoff versus Telegram's handler

Our `MainActivity.connectTelegram()` (`app/src/main/kotlin/io/github/firstagentdev/byezapret/MainActivity.kt`):

- calls `loadOrCreateTgConfig()`;
- starts the relay if it is not active/starting;
- builds `tg://proxy` from `TgRelayConfig.toTelegramProxyUri()`;
- launches `Intent.ACTION_VIEW`, or copies the URI to the clipboard if no activity resolves it.

That method does not directly add, select, update, or delete Telegram's saved proxy records. `TgRelayConfig` uses loopback `127.0.0.1`, default port `1443`, and a `dd`-prefixed secret in the link.

In the inspected official source:

- `ProxySettings.fromUri()` accepts `tg://proxy` and parses server/port/secret;
- `AndroidUtilities.handleProxyIntent()` parses the URI and opens `showProxyAlert()`;
- the alert shows a **Connect proxy** button. Only that button writes active preferences, calls `SharedConfig.addProxy()`, assigns `SharedConfig.currentProxy`, and calls `ConnectionsManager.setProxySettings()`;
- therefore merely opening the deep link is not the same as confirming the connection. The user's manual confirmation is the point at which Telegram makes the record active.

Official references:

- `TMessagesProj/src/main/java/org/telegram/messenger/AndroidUtilities.java`, around lines 4702–4715 and 4751–4883 at the inspected commit;
- `TMessagesProj/src/main/java/org/telegram/utils/proxy/ProxySettings.java`, around lines 218–320;
- `TMessagesProj/src/main/java/org/telegram/ui/LaunchActivity.java`, around line 1559.

### 1.2 Record identity: same IP:port is not enough

`ProxySettings.equals()` compares all of:

`type`, `address`, `port`, `user`, `password`, and `secret`.

`SharedConfig.addProxy()` uses that equality:

- exact full-settings match: return the existing `ProxyInfo`, without inserting another record;
- no full-settings match: insert the new `ProxyInfo` at index `0` and call `saveProxyList()`;
- there is no endpoint-only update/replace operation in this deep-link path.

Consequences for the user's scenario:

| Incoming record | Saved-list behavior |
|---|---|
| Same full settings as an existing record | Reuse the existing record |
| Same local `IP:port`, different secret | Add a separate record; retain the old one |
| Same IP:port and secret, but another field differs | Add a separate record |

The MTProto list cell displays only `address:port`, so different-secret records can look like duplicate rows in the UI.

Official references:

- `TMessagesProj/src/main/java/org/telegram/utils/proxy/ProxySettings.java`, lines 138–158;
- `TMessagesProj/src/main/java/org/telegram/messenger/SharedConfig.java`, lines 1499–1510;
- `TMessagesProj/src/main/java/org/telegram/ui/ProxyListActivity.java`, lines 195–199.

### 1.3 Selection and persistence

On confirmation, the official handler:

1. writes `proxy_enabled=true` and the incoming settings to the active `mainconfig` preferences with `commit()`;
2. constructs a new `ProxyInfo` and assigns `SharedConfig.currentProxy = SharedConfig.addProxy(info)`;
3. calls `ConnectionsManager.setProxySettings(true, settings)`.

Thus a newly imported record is explicitly selected after confirmation, independently of auto-switch. This is not a timestamp-based “newest wins” rule. `ProxyInfo` has settings, ping/check/availability fields, but no creation timestamp.

`SharedConfig.loadProxyList()` restores the list and tries to match the active preferences by full `ProxySettings` equality. If no matching record exists and the active settings are valid, it creates a `ProxyInfo` from those active settings and puts it at index `0`.

There is a source-level cold-start persistence edge worth verifying:

- active preferences are written before `addProxy()`;
- on a cold `loadProxyList()`, the just-written active settings can be synthesized as `currentProxy`;
- `addProxy()` can then find that equal in-memory record and return early without calling `saveProxyList()`;
- `saveProxyList()` itself uses `apply()`, whereas the active-preference write uses `commit()`.

This does **not** prove that a key was lost. It means durable membership in the serialized `proxy_list` must be tested across a process restart rather than inferred from the button handler alone.

Official references:

- `AndroidUtilities.java`, lines 4849–4861;
- `SharedConfig.java`, lines 1420–1497;
- `ProxySettings.java`, lines 165–216.

### 1.4 Auto-switch, native reconnect, and probes

`ProxyRotationController.switchToAvailable()` returns immediately when `SharedConfig.proxyRotationEnabled` is false. Therefore auto-switch off blocks that rotation path; it does not block the explicit deep-link confirmation path above.

The Java `ConnectionsManager.setProxySettings()` sends the active address/port/credentials/secret to native code for accounts. Native `ConnectionsManager::setProxySettings()` computes:

- `secretChanged` from the decoded secret;
- `reconnect` from address, port, username, password, or secret changes.

A changed secret on the **same** `IP:port` still sets `secretChanged=true` and enters the reconnect path. In the non-engine branch it suspends datacenter connections and starts handshake/request processing; the engine branch applies the proxy and processes the queue. If the active native tuple is unchanged, the `reconnect` flag is false.

This means:

- repeated confirmed handoff with the same active tuple should not, by itself, force a native reconnect;
- reissuing the secret can cause a reconnect even when the endpoint and port are unchanged;
- repeated changed-secret handoffs can repeat that reconnect behavior;
- auto-switch off is not a guarantee against all reconnects or all probe traffic.

There are also separate probe paths:

- `ProxyListActivity.checkProxyList()` initiates `checkProxy()` for records that are not already checking and were not checked within the two-minute cache window;
- `ProxyRotationController` has a connection-state scheduling condition that can schedule checks when proxy is enabled, rotation is off, and the list has more than one record. Its final `switchToAvailable()` still returns when rotation is off.

These are source-derived possibilities, not proof of an observed storm. Device logs and the installed Telegram version are required to determine actual retry counts and probe behavior.

Official references:

- `TMessagesProj/src/main/java/org/telegram/messenger/ProxyRotationController.java`, lines 22–52 and 59–118;
- `TMessagesProj/src/main/java/org/telegram/tgnet/ConnectionsManager.java`, lines 994–1031;
- `TMessagesProj/jni/tgnet/ConnectionsManager.cpp`, lines 3919–3958 and 4108–4172;
- `TMessagesProj/jni/tgnet/Connection.cpp`, lines 663–725;
- `TMessagesProj/src/main/java/org/telegram/ui/ProxyListActivity.java`, lines 689–708.

## 2. Candidate defects in this repository

The following are candidates from source review and earlier isolated probes. They are not all device-proven, and their current state should be rechecked because the working tree contains other changes.

### P0 — directly relevant to key churn and connection storms

#### D1. Read failure is collapsed into absence

- `TgConfigFileStorage.read()` catches failures and returns `null`.
- `TgConfigStore.load()` computes `hadBytes` from `raw`; a failed read can therefore take the `CREATED` path and call `createFresh()`.
- A prior isolated probe reported `failed-read state=CREATED port=1443 persisted=true writtenRev=1` despite a prior disk revision `9`.

Why it matters: a transient/unmount/read error can mint and hand off a new secret instead of preserving the last good configuration.

Verification: inject a storage whose `read()` throws after a valid revision; assert no generation, no write, no handoff, and no legacy deletion.

#### D2. Rotation/revision is derived from incomplete state

- `TgConfigStore.createFresh()` derives a rotated port from `knownRev + 1`.
- `knownRev` is updated on valid loads/saves, while failed reads and failed save-reads can leave it at `0` or use revision `0` for the on-disk value.
- A prior probe reported damaged rotation with old port `1445`, new port `1445`, changed secret, revision `2`, and `persisted=true`.

Why it matters: the port/revision pair can be wrong, and repeated failed persistence can produce different secrets on repeated loads.

Verification: damaged envelope with a known revision, failed write, repeated load, and old/new port plus revision assertions.

#### D3. `persisted=false` can still reach activity handoff/start paths

- `TgConfigLoad` returns a config even when `persisted=false`.
- `MainActivity.loadOrCreateTgConfig()` logs the failure but returns `loaded.config`.
- `connectTelegram()`, start, and restore callers can consequently use a config that was not durably written.
- Service authorization separately uses `TgConfigHolder.of(context).peek()`, so activity and service decisions can disagree.

Why it matters: Telegram can receive an ephemeral/new secret that the next load will not reproduce, causing a new record and native reconnect.

Verification: failed first-run save and failed corruption rewrite; assert the handoff is refused while the last good stored value remains untouched.

#### D4. Migration can make decisions from unreadable or unusable state

- `TgConfigHolder.build()` runs migrations when `TgConfigHolder.of(context)` is first obtained, including callers that only want `peek()`.
- The anchor is preferred when available; there is no revision comparison between anchor and local values.
- `TgConfigText.isConfigValue()` counts `OldSchema` as usable. A schema-99 target can therefore produce `SINGLE_ALREADY`, clear legacy owners, and then be refused by `TgConfigStore.load()` as `OLD_SCHEMA`.
- Clear/delete failures are ignored with `runCatching`.
- A prior isolated probe reported `anchor-migration outcome=SINGLE_ALREADY selectedRev=2 selectedPort=1444 localCleared=true legacyRevWas=8`.

Why it matters: migration can select/delete the wrong generation before the store gets a chance to preserve it.

Verification: unreadable target versus confirmed absent target; newest local versus older anchor; `OldSchema`; clear/delete failure; and proof that `peek()` does not trigger migration side effects.

### P1 — related persistence/authorization candidates

#### D5. Envelope decoding accepts/defaults questionable shapes

- `TgConfigEnvelope.decode()` ignores the envelope `v` field.
- Missing revision defaults to `1` for an enveloped value; legacy bare JSON gets revision `0`.
- A prior codec probe reported `future-v state=LOADED rev=7 port=1445`, `missing-rev state=LOADED rev=1 port=1445`, and `wrong-fields state=LOADED ...`.

Why it matters: a future or malformed envelope can be interpreted with defaults that change routes or revision behavior.

Verification: future `v`, missing `rev`, malformed inner fields, and explicit route/port assertions.

#### D6. Intent carries encoded config, including secret material

- `TgRelayService.start()` places `TgRelayConfigCodec.encode(config)` in `EXTRA_CONFIG_JSON`; that encoding contains `secretHex`.
- A malformed hint can refuse a start despite a valid stored config.
- The manifest's `exported=false` means this is not evidence of an external leak by itself.

Why it matters: unnecessary secret-bearing intent data and hint/store disagreement increase the chance of inconsistent runs.

Verification: malformed hint with valid store, process death, and intent extra inspection without printing the secret.

#### D7. Notice priority can hide a persistence failure

`MainActivity.tgConfigNotice()` selects one notice in priority order. A list containing `SECRET_REGENERATED` can hide `PERSIST_FAILED`; a list containing `FAKE_TLS_DROPPED` can likewise hide `PERSIST_FAILED`.

Why it matters: the owner may see “secret regenerated” or “legacy field dropped” without seeing that the write did not land.

Verification: combined-notice cases and the rendered UI/journal output.

### Secondary historical candidates — recheck before acting

These were noted in the earlier audit but are not necessary to solve the Telegram storm by themselves:

- early no-service/no-pending `Stop` can return `STOPPED` without `markStopped`; intent-flag writes use `apply()`;
- `TgRelayService` KDoc says `START_NOT_STICKY` while the implementation normally returns `START_STICKY`;
- legacy config filenames differ from INV16 names (`tg-config.backup.json[.corrupt]` versus `tg_config.json.bak`);
- uninstall/backup/device-to-device/MediaStore visibility and atomic-rename power-loss durability are not device-proven;
- file storage fsyncs the temporary file but not the parent directory after rename;
- `TgConfigLoadTest` historically lacked old/new-port distinction and newest-anchor assertions;
- non-TG persistence stores retain their own typed/defaulting/best-effort semantics; TG/main and `:engine`, `:lab`, and `:validator` are separate processes.

Do not treat these secondary items as proven platform behavior without a device test.

## 3. Historical checks and their limits

These results belong to the earlier research session and were **not rerun** while preparing this file:

- targeted JVM diagnostics: `65/65` tests passed (`TgConfigLoadTest`, `TgRunLifecycleTest`, `TgObservabilityTest`, `TgAdmissionTest`);
- earlier refusal/config/mutation checks and a historical full local gate are recorded in the prior session, but are not a current full-gate result;
- AndroidTest Gradle compilation previously failed before compilation because Gradle distribution download TLS failed; this was not a source failure;
- JVM/stub probes and XML/source inspection do not prove Android uninstall, backup, D2D, MediaStore, service restart, or device reconnect behavior.

## 4. Recommended verification/fix order

1. **P0 root fix:** make storage reads explicitly fail closed instead of converting errors to absence; preserve the last good bytes and do not mint on `UNREADABLE`.
2. **P0 handoff guard:** do not launch `tg://proxy` for an uncertain or non-durable config. A simple `persisted` check is insufficient until D1 is fixed.
3. **Controlled rotation:** if confirmed corruption requires a new key, generate once, persist before handoff, derive revision/port from actual disk state, and do not repeat generation after a failed save.
4. **Migration guards:** no legacy deletion on uncertain reads or `OldSchema`; make pure reads side-effect free.
5. **Focused tests:** read exception, failed write, repeated load/click, migration ordering, envelope future/missing revision, notice combinations, and restart persistence.
6. **Device matrix:** installed Telegram version, auto-switch off, manual Connect proxy each time, same/different secret on the same `IP:port`, repeated handoffs, and process restart. Count saved records and native reconnect/probe events without logging secrets.

Do not “fix” the storm by relying only on a stable key, by deduplicating solely on `IP:port`, or by assuming that auto-switch off disables every reconnect/probe path.

## 5. Hardening addendum — current worktree, 2026-12-27 UTC

The candidates above were rechecked and the following changes are now present. This addendum,
rather than the historical candidate list, describes the current implementation.

- **Fail-closed reads:** `TgConfigFileStorage.read()` distinguishes confirmed absence from I/O
  failure. `TgConfigStore.load()` returns `UNREADABLE` with no config, no secret generation and no
  write; `save()` also refuses to write after an uncertain pre-write read.
- **Honest persistence:** `save()` reads back the revision and decoded config after writing. A
  normal return from a broken/no-op writer is therefore `PersistFailed`, not `Saved`. Migration
  adoption requires the re-read to be the exact legacy value before any owner cleanup.
- **Migration uncertainty:** local and anchor `CLEANUP_FAILED` outcomes select a non-authorizing
  unreadable store for that process. They do not start another migration or permit a handoff; the
  target and remaining owners stay available for diagnosis/retry. Read-only crash/diagnostics
  lookup uses `TgConfigHolder.peek(context)` and does not run either migration or create a media
  directory. Explicit service authorization still uses the store `peek`, never `load`.
- **Handoff and notices:** `TgConfigLoad.canHandoff` requires both a config and confirmed durable
  bytes. Telegram handoff and activity-driven restore use that gate. Notices are aggregated rather
  than priority-selected, so `PERSIST_FAILED` remains visible beside regeneration/legacy notices.
  Old-schema and restore messages now describe refusal/request rather than promising a new secret
  or an already-completed restart.
- **Relay fencing:** request generations are monotonic, stale starts/stops are refused with the
  surviving run snapshot, and publication is token/stop gated. Generation `0` remains valid for a
  genuinely recreated Android service restoration; it is not rejected merely because it is zero.
  The instrumentation source now uses monotonic test generations and includes stale-Stop and
  immediate-Stop witnesses, but those Android tests have not been compiled or executed here.

### Current evidence

- `./scripts/test_local.sh` — **PASS**: Python discovery **307/307**, mypy **31 source files**,
  JVM gate subset **482/482**, closure **95 test files / 0 broken**.
- `./scripts/test_local.sh --jvm-class TgConfigLoadTest` — **PASS: 44/44** after the final
  migration/read-back witnesses. Targeted mutation run killed all **3/3** guards (save read-back,
  exact migration adoption, cleanup fail-closed), then reported `RESTORE GREEN`.
- Android Gradle compilation, instrumentation compilation and device/emulator execution —
  **NOT RUN**. The sandbox has no usable Gradle distribution, Android SDK or `adb`; the permitted
  egress cannot reach the Gradle release redirect (`objects.githubusercontent.com`) or Google SDK
  host. Earlier TLS download failures were provisioning failures before Kotlin compilation, not
  source test results.

No uninstall/backup/D2D/MediaStore durability, Telegram record selection, native reconnect, or
real-device relay behavior is claimed by these JVM/source checks.

## 6. Official source URLs for re-verification

All links are pinned to the inspected commit:

- [AndroidUtilities.java](https://github.com/TelegramMessenger/Telegram-Android/blob/4a0740dc2a41e53bbb563eee9dafdcf3999bb8d7/TMessagesProj/src/main/java/org/telegram/messenger/AndroidUtilities.java)
- [ProxySettings.java](https://github.com/TelegramMessenger/Telegram-Android/blob/4a0740dc2a41e53bbb563eee9dafdcf3999bb8d7/TMessagesProj/src/main/java/org/telegram/utils/proxy/ProxySettings.java)
- [SharedConfig.java](https://github.com/TelegramMessenger/Telegram-Android/blob/4a0740dc2a41e53bbb563eee9dafdcf3999bb8d7/TMessagesProj/src/main/java/org/telegram/messenger/SharedConfig.java)
- [ProxyRotationController.java](https://github.com/TelegramMessenger/Telegram-Android/blob/4a0740dc2a41e53bbb563eee9dafdcf3999bb8d7/TMessagesProj/src/main/java/org/telegram/messenger/ProxyRotationController.java)
- [ProxyListActivity.java](https://github.com/TelegramMessenger/Telegram-Android/blob/4a0740dc2a41e53bbb563eee9dafdcf3999bb8d7/TMessagesProj/src/main/java/org/telegram/ui/ProxyListActivity.java)
- [ConnectionsManager.cpp](https://github.com/TelegramMessenger/Telegram-Android/blob/4a0740dc2a41e53bbb563eee9dafdcf3999bb8d7/TMessagesProj/jni/tgnet/ConnectionsManager.cpp)
- [Connection.cpp](https://github.com/TelegramMessenger/Telegram-Android/blob/4a0740dc2a41e53bbb563eee9dafdcf3999bb8d7/TMessagesProj/jni/tgnet/Connection.cpp)
