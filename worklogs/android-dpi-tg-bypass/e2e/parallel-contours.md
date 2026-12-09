# E2E runbook: Telegram + YouTube concurrently

Status: PLANNED / NOT RUN — an app shell and CI runner configuration exist, but no target-device/provider result exists. Rows below are run scenarios, not executable TEST-IDs. Route decision: the official Telegram package (`org.telegram.messenger`) and ByeZap relay package are excluded from the DPI VPN; Telegram uses the local MTProto↔WS proxy with direct upstream egress, while other apps use HEV→ByeDPI through the TUN. On activation, map each required scenario to explicit CT and TEST-ID in the active increment; do not infer coverage from this runbook alone.

## Setup to record per run

- Date, tester, app build/commit and APK SHA-256
- Target acceptance device: user's Nothing Phone (3a); record exact model/OEM, build fingerprint, Android version/API and ABI at run time (do not infer API from marketing version), Telegram client/version
- Network type (Wi-Fi/mobile), carrier/region or Wi-Fi ISP, IPv4/IPv6 availability
- Private DNS / system VPN / battery saver / battery optimization state
- Selected TG and DPI contours, strategy ID, hostlist version, TG relay route mode (direct by default; do not record TG secret)
- Whether app remains foreground/background and screen-on/off duration

## Scenarios

| ID | Preconditions/action | Expected result | Evidence |
|----|---------------------|-----------------|----------|
| E2E-01 first run | Start TG + DPI; grant VPN consent; tap one-time “Apply in Telegram” | Both services report ready independently; Telegram uses generated local MTProto proxy; Telegram and ByeZap are excluded from the VPN; remaining apps use HEV→ByeDPI; no repeated config prompt | Redacted state screenshot/log |
| E2E-02 TG messages | With DPI VPN active, background our app; receive/send text and small photo | Both directions complete; TG health does not infer media health from text | TG app behavior + redacted bridge counters |
| E2E-03 TG upload | Upload a real file (record size/type, not contents) while DPI VPN remains active | Upload completes without app-settings changes or stopping either contour | Completion + transport route counters |
| E2E-04 TG download | Download a real file/photo/video while DPI VPN remains active | Download completes; media route/DC health separately recorded | Completion + transport route counters |
| E2E-05 app switch | With both services active, background our app and play a video in the official YouTube app, seek once | Human-observed official-app playback passes; record date, strategy, network, start/seek/stall outcome; TG listener and DPI tunnel stay alive outside candidate test windows | dated user playback annotation + service states; no payload capture |
| E2E-06 cross-use | Alternate Telegram send/upload and YouTube playback several times | No toggle/restart/reconfigure between apps; neither contour silently disables the other | ordered event notes + counters |
| E2E-07 network change | Start on Wi-Fi, switch to cellular (and reverse) while service active | Explicitly report reconnection; recover or remain SEARCHING without restart requirement | route-change state + recovery time |
| E2E-08 search exhaustion | Make test harness report all candidate strategies fail; leave app active | SEARCHING persists; bounded concurrency/backoff; no tight loop, no false healthy state, last-good/current policy visible | deterministic test logs + battery/activity counters |
| E2E-09 no last-good | Fresh config with no successful strategy | Keep DPI TUN in neutral/no-desync mode, show “bypass unconfirmed,” continue bounded search; TG stays independent/direct | status + DPI/TG route evidence |
| E2E-10 existing VPN | Another VPN active; request DPI start | Explicit replace / SOCKS-only / cancel choice; other VPN is not silently stopped | user-visible dialog + slot state |
| E2E-11 background/Doze | Enable both, screen off, wait 30+ minutes, then open Telegram and YouTube | Foreground service persists within Android/OEM policy; actions/reporting state truthful | notification + device battery policy notes |
| E2E-12 revoke | Revoke VPN from Android system UI while TG proxy remains active | DPI stops cleanly; TG remains independent; no restart loop; notification/state correct | system action + both state reports |
| E2E-13 serialized candidate cycle | Run candidate sweep while a real Telegram file upload/download is active; allow DPI engine stop/start between candidates | TG service/listener/WS pool/route and active relay sockets stay alive; file transfer completes; measure every DPI stop→ready interval against Q22; candidate traffic does not recurse into TUN | timestamped DPI state events + transfer completion + TG health + request/data budget |
| E2E-14 rollback faults | Inject candidate start failure, timeout, cancellation, native crash and simulated controller/process death | Last-good DPI config is restored on every recoverable path; unrecoverable restore failure is visible and never reported healthy; TG remains available | fault-injection result, restore state/error, measured outage, TG availability |
| E2E-15 provider/data safeguards | Fake provider returns 429/503 with and without `Retry-After`; run cellular search to configured round/day cap | Per-provider cooldown/jitter prevents retry amplification; cellular search stops at visible byte/request cap; no excess requests after cap | request timestamps/counts, provider bucket state, byte totals and stop reason |
| E2E-16 runtime tuning | Change probe timeout, request/byte caps and DPI outage budget in app settings; run next candidate cycle | Values persist/version without APK rebuild, apply next run, reject invalid/out-of-safety-range values, preserve Telegram | settings version/snapshot, applied values, validation errors and next-run timings |

## Acceptance coverage

- First product gate: user's Nothing Phone (3a); record actual model, build fingerprint, Android release/API and ABI at test time rather than assuming a version. Run separately on both Wi-Fi and cellular. TG text + real upload/download must pass while serial DPI candidate cycles execute; YouTube playback is checked in the official app.
- This primary-device gate does not establish broad OEM support. Before claiming broad support, test at least two OEM/device families and Android API 29+ plus a current Android release.
- Emulator is useful for app/process/lifecycle and fake-server tests, but cannot satisfy carrier/DPI or Telegram real-file acceptance by itself.
- Report failed/untested cells explicitly. Never label only emulator/CI success as “works on mobile networks.”

## Recorded Device Runs (Nothing Phone (3a), `model:A059`, `00151157P001599`)

| Date | Commit | Network | Scenarios Covered | Key Result |
|------|--------|---------|-------------------|------------|
| 2026-12-02 | `5b9fed9` | Home Wi-Fi | E2E-02, E2E-03, E2E-04 | PASS: `H2_MEDIA` download `10.1 MB` + `12.4 MB` + `4.4 MB` (2 sessions lived `128.7s` > 65s); `CF_WS` upload `18.1 MB` across 4 parallel streams, `error=null`. |
| 2026-12-09 | `648c2f5` | LTE (baseline) | E2E-02, E2E-03, E2E-04 | MIXED: Upload `12.68 MB` PASS via `dc=2` `DIRECT_WS/kws_main`; media download (`dc=-2/-4`) FAIL 14/14 stalled on `DIRECT_WS/kws_media_1` (`110–230B`). |
| 2026-12-09 | `549c98e` | LTE (`PIN_B`) | E2E-04 (experiment) | H1 DISPROVED: `kws{dc}` stalled identically to `kws{dc}-1` (`107–199B`). |
| 2026-12-09 | `86460c6` | LTE (`SKIP_DIRECT_MEDIA`) | E2E-02, E2E-04 | PASS: `H2_MEDIA/cf_plain` downloaded `2.39 MB` + `1.27 MB` (`dc=-2`), `101 KB` + `23 KB` (`dc=-4`); initial `cf_tls` timed out at `8004–8008ms`. |
| 2026-12-09 | `e5d641c` | Office Wi-Fi (default) | E2E-02, E2E-04 | PASS: `~15.9 MB` across 14 `H2_MEDIA/cf_plain` sessions (`0` `UPSTREAM_ERROR`, first `cf_tls` timeout `4005ms`, subsequent `setupMs=192..255ms`); `dc=2` `DIRECT_WS` + `MtprotoMsgSplitter` OK. |
| 2026-12-09 | `e5d641c` | LTE (default) | E2E-02, E2E-04 | PASS: `~7.9 MB` across 5 `H2_MEDIA/cf_plain` sessions (`0` `UPSTREAM_ERROR`, first `cf_tls` timeout `4003–4004ms`, subsequent `setupMs=240..377ms`); `dc=5` `CF_WS/cf_plain` fallback OK; `dc=2`/`dc=4` `DIRECT_WS` + `MtprotoMsgSplitter` OK. |

## Privacy

Redact MTProto secret, `tg://` query values, Worker domains where configured, user
hostlists, and account/chat/file details. Record only file size/type and pass/fail;
do not capture or upload user payloads.
