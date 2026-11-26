# DPI engine second-round candidate research (2026-11-25)

**Type:** research / decision-support. Not implementation evidence. No app code, tests, CI or
acceptance assertions were changed. Companion to `research-strategy-engines-and-technology.md`
(round 1). Answers the maintainer's reopened question: **which engine will power the DPI
contour?** (Telegram MTProto contour is unaffected and remains a separate, concurrent service.)

**Context:** two contours run concurrently and independently — (1) TG access via an Android
tg-ws-proxy–derived **MTProto** local relay (Q2/Q7/Q15), (2) DPI bypass in Android's single
VPN slot for non-TG traffic. This note covers contour (2) only.

## 0. TL;DR / recommendation

1. **The DPI contour engine should be ByeDPI** (`hufrea/byedpi`), embedded as a pinned C99
   library via the NDK, paired with `hev-socks5-tunnel` behind `VpnService`. No other
   candidate provides a working no-root, in-process SOCKS5 desync path today.
2. **For the ~2-day release, keep the audited `v0.17.3` baseline** (tag `7efde1b…`, MIT,
   Q24-pinned schema, E88 parser-seam review, preset acceptance already written against it).
   Do **not** silently swap in upstream `main`: 48 post-tag commits (16 files, ±~900 LOC)
   materially change the option grammar (`--split/…` position syntax now `offset[:repeats:skip][+flags]`,
   `--auto-mode` semantics changed to `s|o|n`, `--auto` gained `conn`, new `--tcp-timeout/--tls-timeout/
   --cache-file/--cache-merge/--rst/--comment` options, HTTP CONNECT support, Shadowsocks-plugin embed
   mode), which invalidates the v0.17.3-derived typed schema and audit. Upgrade is a separate,
   gated decision (**Q26**), a fast-follow hardening increment, not a release dependency.
3. **zapret2 is not a no-root answer.** `nfqws2` intercepts packets in kernel via NFQUEUE
   (Linux/BSD) or WinDivert (Windows). Upstream cross-compiles Android binaries, but
   interception on Android requires root/`CAP_NET_ADMIN`; ordinary `VpnService` provides a TUN
   fd, not NFQUEUE. There is no userspace SOCKS mode in zapret2. Confirmed from source
   (`.github/workflows/build.yml` `build-android` job, `nfq2/`, `docs/manual.md`).
4. **zapret v1 `tpws --socks`** is a real SOCKS4/5 userspace desync proxy with a built-in
   `--dry-run` validation seam and first-class Android build support — but it is **EOL**
   (upstream README: "zapret 1 is EOL… Current version is zapret2"), TCP-only, and has **no
   fake-packet desync** (`--dpi-desync*` exists only in nfqws/winws). Loss of fakes removes the
   primary bypass primitive for RU DPI targets, so it cannot substitute for ByeDPI. Documented
   fallback only (**Q27**-adjacent analysis).
5. **Strategy compatibility answer (detailed in §3):** ByeByeDPI community presets and zapret/
   winws/nfqws profiles are **different dialects of the same desync ideas, not interoperable
   formats**. Translating Flowseal-class profiles into ByeDPI is a lossy subset task
   (no `--dpi-desync-split-seqovl`, no binary-blob fakes in V1, no ipset/CIDR per Q9);
   zapret2 Lua profiles have no meaningful translation path short of a rooted backend.
   "ByeByeDPI strategies are compatible with upstream zapret" is **incorrect**; what is true is
   that both implement the same desync techniques.
6. **Decision needed before any JNI/engine work: Q25** (engine backend + pinned revision).
   Until decided, I02 stays blocked (parser-seam hardening continues independently).

## 1. Method and sources

All repositories were fetched 2026-11-25 via GitHub API / codeload tarballs; figures below are
from that snapshot (stars/pushes are point-in-time). No upstream code was executed or built here.

| Repo | Rev checked | License | Latest release | Pushed | Role in this decision |
|---|---|---|---|---|---|
| `hufrea/byedpi` | `main` @ `e268477` (+ compare vs tag `v0.17.3` = `7efde1b1296eaaa187b70e951894dde17527489c`) | MIT | v0.17.3 (2025-09-22) | 2026-11-04 | DPI engine candidate A |
| `bol-van/zapret` (v1) | `master` (tree listing; `tpws/`) | MIT (`docs/LICENSE.txt`) | EOL line | 2026-11-13 | DPI engine candidate B (rejected V1) |
| `bol-van/zapret2` | `master` (tree listing; `nfq2/`, `lua/`) | MIT (`docs/LICENSE.txt`) | v1.0.8 (2026-11-25) | 2026-11-25 | Rooted/future track (Q17), rejected V1 |
| `Flowseal/zapret-discord-youtube` | `main` (`general.bat` read) | NOASSERTION | n/a | 2026-11-21 | Windows corpus, not an engine |
| `romanvht/ByeByeDPI` | `master` @ `ee87264` (2026-11-18, strategy-list PRs merged same day) | GPL-3.0 | v.1.8.2 (2026-10-02) | 2026-11-18 | Reference integration + community corpus |
| `SagerNet/sing-box` | `testing` (default branch head) | NOASSERTION (GPL-family) | rolling | 2026-11-26 | Rejected for V1 (see A5) |
| `heiher/hev-socks5-tunnel` | `main` | MIT | 2.20.0 (2026-11-13); snapshot 2026-11-25 | 2026-11-25 | Required TUN→SOCKS companion |
| `tg-ws-proxy` (upstream of TG contour) | — | — | v1.12.0 (per round-1) | — | TG contour only; MTProto fixed (Q7) |

## 2. Candidate assessments

### A1. ByeDPI — engine candidate for V1 ✅ (with revision pinning)

**Upstream state.** MIT, `main` actively developed (48 commits after the v0.17.3 tag,
2025-09-22 → 2026-11-03; compare range `7efde1b...main`, 16 files, +~960/−~475 LOC).
Latest release remains v0.17.3 (2025-09-22) — upstream iterates on `main` without tagging;
`VERSION` inside `main.c` is still `"17.3"`, so **engine identity must pin the commit revision,
never the tag/VERSION string** (already the Q24 contract shape: `engine.revision`).

**Notable post-tag changes** (source-inspected, not benched):

- Refactor: `main()` split into `parse_args()` / `init()` / `run()`; option table grew:
  `--tcp-timeout`, `--tls-timeout`, `--cache-file`/`--cache-merge`, `--rst`, `--comment`,
  `--connect-to` (HTTP CONNECT proxying from the request line), `--protect-path`, `--wait-send`.
- Strategy grammar: positions are now `offset[:repeats[:skip]][+s|+h|+n|+e|+m]`
  (e.g. `--split=1:2:0+s`); the v1 grammar's plain `{offsetBytes:integer}` cannot express it.
- `--auto` semantics extended (`conn` trigger added); `--auto-mode` changed from `0-3` to
  `s,o,n` (swop/onreconn/noreconn); group priorities; circular desync-params iterator;
  per-group cache-ttl; TLS-freeze handling; CONNECT target handling;
  Shadowsocks-plugin embed mode (`SS_LOCAL_PORT`/`SS_PLUGIN_OPTIONS`) — a possible
  non-CLI lifecycle seam worth noting (not adopted; complicates our V1 adapter contract).
- Fixes post-tag that matter to us: EMFILE handling (2026-09-26), server-hello wait timeout
  (2026-10-29), connection error reporting (2026-03-16), split-position numeric check (2026-03-15).
- Fake-packet TTL works via plain `setsockopt(IP_TTL)` + `SO_ATTACH_FILTER`/`TCP_MD5SIG`
  (desync.c) — **no raw sockets required**, so retail no-root Android can run the desync path
  (the ByeByeDPI app is existence proof, §A6).

**Fit.** Userspace SOCKS5 server, domain-resolves synchronously (optional), UDP
association + built-in UDP fakes for QUIC (`--udp-fake`), TLS record splitting (`--tlsrec`),
HTTP host manipulation (`--mod-http`), fakes with TTL/offset — exactly the no-root desync
arsenal. Android: upstream ships no NDK build (plain C99 Makefile, `ciadpi`), but embedding
via CMake/NDK is straightforward and is what ByeByeDPI does (§A6).

**Weaknesses.** Tag is stale; grammar/allowlist churn (Q24 schema must track the pinned
revision); `parse_offset()` historically permissive (position with no numeric prefix) —
V1 requires app-side strict canonical grammar + native validator, never trust CLI parsing;
`--md5sig`/`--drop-sack` are Linux/Android-kernel-sensitive and stay excluded from V1;
UDP fakes are QUIC-ClientHello fakes, not full QUIC manipulation; large RU community corpus
is of variable quality (upstream fixes landed via ByeByeDPI PRs #41/#42, 2026-11).

**Verdict.** Adopt, with revision pinned by commit and a re-review gate to upgrade (Q26).

### A2. zapret v1 `tpws --socks` — documented fallback, rejected for V1 ❌

Findings (source `master`, files read): `--socks` implements SOCKS4/5 instead of transparent
mode; `--no-resolve` disables SOCKS5 remote DNS; `--resolver-threads`, `--ipcache-*`;
first-class Android support (`#if defined(__ANDROID__)` log target, `tpws/andr/`
getifaddrs/netlink polyfills + musl license note); **`--dry-run` — verify parameters and exit
0 — a clean built-in validate-without-listener seam** (better than ByeDPI's `--version`
candidate; would simplify Q24's engine-validity contract); TCP-only tampering:
split/disorder(`--disorder`)/oob/tlsrec/host-case/host-tab/method-case/padding/MSS/tamper-windows.

Blocking gaps: **no fake packets at all** (`--dpi-desync*`/`--dpi-desync-fake-*` live in
`nfqws`/`winws`, not `tpws`), so no TTL-limited fakes, badseq/badsum fooling, fake QUIC —
the primitives RU DPI strategies rely on most; EOL upstream; weakest RU community tooling
(tpws is the path for routers, not for these preset ecosystems); still needs its own
typed-schema + acceptance from scratch. It would not move the 2-day release; it only
re-scopes it downward.

**Verdict.** Do not use for V1. If ByeDPI integration fails acceptance (e.g. NDK/build or
runtime blockers), tpws `--socks` is the honest fallback to re-evaluate — accepting the loss
of fake-packet coverage and recording the win/loss explicitly.

### A3. zapret2 `nfqws2` — rooted/advanced track only (Q17), rejected for V1 ❌

Findings: MIT; created 2025-11-17; very active (v1.0.8 cut 2026-11-25, ~6.5k stars). Architecture:
packet engine; ingress via iptables/nftables NFQUEUE (Linux), ipfw/pf (BSD), WinDivert (Windows
`winws2`). Strategy programs are **Lua** over packet dissect trees (`lua/zapret-antidpi.lua`,
`zapret-auto.lua`, …) with C helpers — maximal flexibility, minimal builtin opinions.
Upstream cross-compiles Android binaries (`.github/workflows/build.yml` job `build-android`,
NDK + LuaJIT + Android-patched libnetfilter_queue, artifacts for armv7/arm64/x86/x86_64) —
**compile-time support only**: runtime interception still needs NFQUEUE, i.e. root or an
equivalent privileged hook on Android; `VpnService` gives a TUN fd, which `nfqws2` cannot consume.
`docs/manual.md` even notes Android-version limitations (e.g. `@config_file` unsupported).
There is no userspace SOCKS/CONNECT mode (no `tpws2` in tree) — the v1 `tpws --socks` escape
hatch does not exist in v2. Flowseal's `winws→winws2` migration (PR #18202) is Windows-only,
unmerged, AI-assisted, and itself describes the strategy rewrite as unfinished.

**Verdict.** Not viable no-root, at any effort that keeps the 2-day release. Keeps a real
seat in the Q17/Q24 future: a rooted/advanced edition where zapret2's Lua strategy ecosystem
is the actual point. Do not port, vendor or "temporarily try" nfqws2 in the no-root app.

### A4. Flowseal/zapret-discord-youtube — strategy corpus, not an engine

Windows bundle: `winws.exe` (+ WinDivert) driven by `.bat` profiles. Example read (`general.bat`):
`--wf-tcp=… --wf-udp=…`, then `--filter-udp=443 --hostlist=… --dpi-desync=fake
--dpi-desync-repeats=6 --dpi-desync-fake-quic=…bin --new --filter-tcp=443 … --dpi-desync=multisplit
--dpi-desync-split-seqovl=681 --dpi-desync-split-pos=1 --dpi-desync-split-seqovl-pattern=tls_clienthello_…bin`.
Mechanics that matter for translatability: binary fake payloads (`*.bin`), `split-seqovl`
(requires TCP sequence-number overlap at packet level — architecture-infeasible for any
userspace socket engine), `--dpi-desync-fooling=badseq|badsum|md5sig|ts` (kernel/WinDivert
dependent), `--wf-*` raw kernel filters, multi-strategy `--new` chains with per-protocol
filters and hostlist/ipset files. None of these has a ByeDPI V1 counterpart; `seqovl` has no
userspace counterpart anywhere. License NOASSERTION. **Use:** as a corpus for *lossy translation
analysis* and on-device probing heuristics only (I04), never runtime import (Q10).

### A5. sing-box — not a DPI desync engine ❌ (V1)

Universal proxy platform (v2ray-class core) with TUN inbound and `direct` outbound TLS
fragment / record-fragment (uTLS ecosystem), rule routing, large Android footprint and
community. It bypasses SNI-class filtering only — no host-header splitting, no fake/TTL
desync, no OOB, no QUIC fakes, no hostlist-driven multi-strategy chains. Adding it would mean
a second core, a second config schema and a second maintenance track with no coverage gain for
RU-class DPI targets. License is GPL-family (GitHub NOASSERTION). **Verdict:** out of V1;
if a "TLS-fragment fast path" is ever wanted for the TG contour it should be evaluated there,
not here. Not now.

### A6. ByeByeDPI (`romanvht/ByeByeDPI`) — reference, not dependency ✅(reference)

GPL-3.0 Android app (7.4k★; push 2026-11-18; releases through v.1.8.2). Proven pattern:
`.gitmodules` embeds `hufrea/byedpi` (`app/src/main/cpp/byedpi`) + `heiher/hev-socks5-tunnel`
(`app/src/main/jni/hev-socks5-tunnel`), built via CMake/NDK; local SOCKS proxy + HEV TUN;
"proxy test" strategy bank (`assets/proxytest_strategies.list`) updated continuously
(2026-11-18). Community size + iteration speed make its strategy bank the best seed corpus
for the DPI contour — subject to our typed-schema + engine-validator admission, never raw
import. It also demonstrates (PR #41 merged; #42 open) that community banks drift into invalid
positions/dead flags — validate every imported preset bytes-level, keep `Q24` admission.
GPL-3.0: **do not copy its code**; reuse the architecture and data lessons only (matches E15
upstream-license policy).

### A7. hev-socks5-tunnel — required companion ✅

MIT, `main` @ snapshot 2026-11-25 (2.20.0 on 2026-11-13). TUN↔SOCKS5 bridge with
kernel-tun/tun device handling on Android; the standard half of the no-root recipe.
Not negotiable; absence would sink the contour regardless of engine choice.

### A8. `tpws2`-class / other greps

No `tpws2` exists in zapret2 (tree verified). No credible alternative Android no-root DPI
engine was surfaced by this round (candidates considered: AdGuard — different problem domain;
proxy cores — §A5; netfilter-class engines — root-only). Anything discovered later enters the
register with evidence before this decision is revisited.

## 3. Strategy compatibility — the precise answer

**Question from the maintainer: "Are ByeByeDPI strategies compatible with upstream zapret? Or
did I confuse everything?"**

Short answer: **you conflated two dialects of one idea.** They are not interoperable; both are
legitimate; ByeDPI's dialect is the only one that runs unaided on retail Android.

| Aspect | ByeDPI / ByeByeDPI community presets | zapret v1 (winws/nfqws/tpws) | zapret2 (nfqws2) |
|---|---|---|---|
| Grammar | `ciadpi [opts]`, e.g. `--split 1+s --fake -1 --ttl 3 --auto=torst`; positions `offset[:repeats:skip][+flags]` on main | `--dpi-desync=multisplit --dpi-desync-split-pos=1 --dpi-desync-split-seqovl=… --new` filter-chains | Lua programs; helpers in C |
| Groups/strategies | Single group in v0.17.3; group priorities + per-group cache on main | `--new` separators, per-chain `--filter-*` + hostlist/ipset | arbitrary, scripted |
| Fakes | built-in fake TLS/HTTP/UDP templates; `--fake-data` overrides; `--ttl`, `--fake-offset`, `--md5sig`(excluded V1) | `*.bin` payload blobs; `--dpi-desync-fooling=…` | scripted fakes |
| Host scope | `--hosts <file\|:str>` (v1+main) | `--hostlist*`, `--ipset*` files, gzip | hostlist Lua lib |
| Domain-only? | Yes (with `--hosts`; we additionally gate in app per Q9) | CIDR/ipset native (out of scope V1, Q9) | CIDR native (Q9) |
| Transport games | fake UDP/QUIC (`--udp-fake`) | fake-QUIC blobs; UDP oob
| seqovl | — impossible (userspace) | `--dpi-desync-split-seqovl` (NFQUEUE/WinDivert only) | scripted packet-level |
| Runs no-root on retail Android | **Yes** | TCP tamper only (`tpws`), no fakes; nfqws/winws need NFQUEUE/WinDivert | **No** |
| Community corpus (RU) | ByeByeDPI `proxytest_strategies.list` (active) | Flowseal lists (stable, winws-targeted) | Flowseal#18202 (unmerged) |

Mapping that survives translation (for I04 analysis and on-device probing):
`multisplit→--split`, `multidisorder→--disorder` (partial: send-order only), `fake+ttl→--fake --ttl`,
`hostlist→--hosts`/app-side gate, `tlsrec→--tlsrec`, `fake-quic→--udp-fake` (approximation),
`md5sig fooling→(excluded)`, `seqovl→⊘ none`, `ipset→⊘ out of scope (Q9)`,
`--wf-* filters→⊘ (app owns packet path)`. Everything crossing into "binary blob" or
"packet-level" territory does not translate; ~60–70% of a Flowseal profile typically
degrades to a different-strategy hint, never a mechanical conversion.

**Consequences:**

1. V1 preset bank: seed from the **ByeByeDPI community corpus**, re-expressed in our typed
   JSON (Q24), each entry admitted by engine validator + on-device probe evidence (I04).
   Do not import upstream lists verbatim (PR #41/#42 quality track record).
2. A "zapret profile import" feature is a *translation wizard* at best, and only for the
   lossless subset; it is not promised for V1 and never as silent runtime import (Q10).
3. zapret2 compatibility is explicitly out of scope until Q17 (rooted edition) is taken up.
4. If exact zapret-profile fidelity becomes a hard requirement, the honest options are
   (a) rooted edition, or (b) a re-planned release with nfqws2-class integration — either is a
   product decision, not an engineering detail, and it moves the timeline.

## 4. Two-contour architecture check (unchanged)

Engine choice does not touch the TG contour: TG stays an explicit local **MTProto** relay
(Kotlin), direct egress by default (Q15), its own service lifecycle, its own QuickTile (Q5),
`tg://proxy` handoff (Q8), H2-media parity (Q7) — all recorded and unaffected by A1–A8.
Android's single VPN slot remains owned by the DPI contour in VPN mode; Proxy-only mode does
not claim it (INV1/INV7). Contours stay independently stoppable/reportable
(`e2e/parallel-contours.md`). This note changes nothing about those decisions; it only closes
"who powers contour 2".

## 5. Two-day release feasibility (engine scope only)

| Option | What ships | Effort to acceptance | Decision |
|---|---|---|---|
| **A. ByeDPI v0.17.3 (pin 7efde1b…)** | V1 typed presets (Q24) + engine validator + Proxy/Stop + listener truthfulness | Contracts exist (Q24, DpiPreset acceptance, Socks5 acceptance green); residual: native validator wiring, lifecycle (Q25), device E2E | **Recommended** |
| B. ByeDPI `main` @ `e268477` | Same + fresh fixes (EMFILE, server-hello timeout) and richer grammar | +0.5–1.5d re-audit: params/globals reset, grammar re-derivation for schema CRUD, validator seam re-verify, DpiPreset fixtures/allowlist churn | Fast-follow after release (Q26) |
| C. tpws `--socks` | Same UX, different engine | Rebuild typed schema, acceptance, oracle from zero; fakes lost | Fallback only if A collapses |
| D. zapret2 | Rooted edition | Weeks + root + NFQUEUE glue; breaks V1 scope (Q9/Q17) | No |

Release-risk honesty: option A carries upstream-staleness risk (no upstream release process),
mitigated by **vendoring the pinned tarball + license into-repo or submodule-at-commit**, a
changelog, and QK26 upgrade gate. This is the same trade already accepted in the plan.

## 6. Risks and follow-ups

- **RK8 sharpened:** record `engine.revision` in presets and diagnostics; never float to
  `main`; bump only via Q26 gate (full re-audit + acceptance re-run).
- **New risk (record as RK14):** strategy-corpus churn — community presets go stale/invalid
  (upstream behavior drift; upstream itself patched invalid bank entries in PR #41/#42);
  mitigation: typed-schema admission, engine-side validation, periodic corpus re-validation,
  last-good retention (Q3/Q18), no auto-import (Q10).
- **New risk (record as RK15):** scope creep into rooted engines/Lua — mitigation: Q17 stays
  future-only; any nfqws2 proposal must arrive as its own increment with device evidence.
- Validation of the "two contours concurrently" promise stays with
  `e2e/parallel-contours.md` (TG text+files during DPI activity, both tiles, background).

## 7. Open decision (blocks I02 native work)

**Q25 — DPI engine backend & pinned revision.** Options:
(A) ByeDPI `v0.17.3` pin `7efde1b…` — recommended for the 2-day release;
(B) ByeDPI `main` pin `e268477` — better upstream state, costs re-audit time;
(C) tpws `--socks` — fallback only; (D) zapret2 — rejected for V1.
Supporting inputs: **Q26** (upgrade gate v0.17.3→main), **Q27** (preset corpus sourcing
and translation policy; RK14/RK15). Evidence class: this note; upstream sources at the
revisions above; no runtime validation has been performed yet — acceptance runs and device
E2E are still pending and gate any "works" claim.

## 8. Limitations

- All findings from source inspection at the pinned revisions on 2026-11-25; **no builds,
  no benchmarks, no network probes were run**; engine efficacy claims are explicitly excluded.
- Upstream "activity" = push/release timestamps; maintenance *capacity* is not guaranteed.
- `seqovl` non-translatability is by architecture (userspace sockets cannot overlap TCP
  segments); not bench-verified.
- Flowseal PR #18202 status as of 2026-11-25 (open, unmerged); zapret2 v1.0.8 published
  2026-11-25 08:32Z — re-check before any future Q25 re-open.
- sing-box licensing reported as NOASSERTION by GitHub at snapshot; treat as GPL-family;
  irrelevant given the rejection rationale.
- Attempt to resolve `dpi-engine-compatibility.md`/`Q25–Q27` from the planning dialog found
  no committed files; IDs are (re)introduced here against this tree's register, next free
  numbers Q25–Q27.
