#!/usr/bin/env python3
"""Analysis model (NOT product code) for the ByeZapret Telegram relay transport chain.

Purpose
-------
The sandbox has no JDK/Gradle/Android SDK, so the Kotlin classes cannot be executed here.
This script is a line-by-line behavioural model of the *control flow* of:

  * app/src/main/kotlin/.../TgDomainBalancer.kt          (round robin + per-domain cooldown)
  * app/src/main/kotlin/.../TgUpstreamTransport.kt       (TgTransportChain.connect ordering)
  * app/src/main/kotlin/.../TgH2MediaTransport.kt        (preflight + POST /api lifecycle)
  * okhttp3.Dispatcher / java.util.concurrent.Semaphore  (verified by reading OkHttp 4.12.0
                                                          sources at tag parent-4.12.0)

It is used to falsify or quantify the transport-improvement ideas reviewed in
`adversary-review-tg-transport-ideas-2026-12-01.md`. Everything here is a model of
published source; it is not device evidence and proves nothing about a real carrier.

Run:  python3 tg-transport-model.py
"""

from __future__ import annotations

import itertools
import threading
import time
from dataclasses import dataclass, field
from typing import Callable, Dict, List, Optional, Tuple

# --------------------------------------------------------------------------------------
# Faithful port of TgDomainBalancer.kt
# --------------------------------------------------------------------------------------


class TgDomainBalancer:
    DEFAULT_COOLDOWN_MS = 30_000

    def __init__(self, domains: List[str], cooldown_ms: int = DEFAULT_COOLDOWN_MS,
                 clock_ms: Callable[[], int] = lambda: int(time.time() * 1000)):
        seen = []
        for d in domains:
            n = d.strip().lower()
            if n and n not in seen:
                seen.append(n)
        self.domains = seen
        self.cooldown_until: Dict[str, int] = {}
        self.cursor = 0
        self.cooldown_ms = cooldown_ms
        self.clock_ms = clock_ms

    def is_empty(self) -> bool:
        return not self.domains

    def next_available(self) -> Optional[str]:
        if not self.domains:
            return None
        now = self.clock_ms()
        count = len(self.domains)
        for attempt in range(count):
            idx = (self.cursor + attempt) % count
            domain = self.domains[idx]
            if now >= self.cooldown_until.get(domain, 0):
                self.cursor = (idx + 1) % count
                return domain
        return None

    def mark_failure(self, domain: str) -> None:
        key = domain.strip().lower()
        if key in self.domains:
            self.cooldown_until[key] = self.clock_ms() + self.cooldown_ms

    def mark_success(self, domain: str) -> None:
        self.cooldown_until.pop(domain.strip().lower(), None)

    def snapshot_available_count(self) -> int:
        now = self.clock_ms()
        return sum(1 for d in self.domains if now >= self.cooldown_until.get(d, 0))


# --------------------------------------------------------------------------------------
# Faithful port of TgTransportChain.connect (TgUpstreamTransport.kt)
# --------------------------------------------------------------------------------------

H2_MEDIA, DIRECT_WS, CF_WS, DIRECT_TCP = "H2_MEDIA", "DIRECT_WS", "CF_WS", "DIRECT_TCP"
MAX_H2_ATTEMPTS = 3
DEFAULT_DIRECT_WS_COOLDOWN_MS = 60_000


class Http5xx(Exception):
    """CF /api answered 5xx (e.g. 520) - i.e. Cloudflare could not reach the Telegram origin."""


class ConnectFailure(Exception):
    """Transport-level connect/preflight failure."""


@dataclass
class ChainOptions:
    """Switches used to model the proposed ideas."""

    h2_failure_cools_domain: bool = False          # idea #1
    h2_failure_cooldown_ms: int = 30_000
    dead_session_cools_domain: bool = False        # idea #1 (down=0B sessions)
    direct_ws_short_break_cooldown: bool = False   # idea #4
    direct_ws_short_break_threshold: int = 2
    direct_ws_short_break_bytes: int = 256
    h2_before_direct_ws_for_media: bool = False    # idea #4 settings flag variant


@dataclass
class World:
    """Injected per-domain / per-DC behaviour of the network."""

    direct_ws_connect: Callable[[int], bool] = lambda dc: False
    direct_ws_breaks_early: Callable[[int], bool] = lambda dc: False
    h2_preflight: Callable[[int, str], bool] = lambda dc, dom: True
    h2_post: Callable[[int, str], str] = lambda dc, dom: "ok"   # ok | 5xx | hang
    cf_ws_connect: Callable[[int, str], bool] = lambda dc, dom: True
    tcp_connect: Callable[[int], bool] = lambda dc: False


@dataclass
class SessionResult:
    dc: int
    kind: Optional[str]
    attempts: List[str] = field(default_factory=list)
    down: int = 0
    error: Optional[str] = None
    domain: Optional[str] = None
    blocked_forever: bool = False


class TgTransportChain:
    def __init__(self, balancer: TgDomainBalancer, world: World, opts: ChainOptions,
                 clock_ms: Callable[[], int], direct_ws_cooldown_ms: int = DEFAULT_DIRECT_WS_COOLDOWN_MS):
        self.balancer = balancer
        self.world = world
        self.opts = opts
        self.clock_ms = clock_ms
        self.direct_ws_cooldown_ms = direct_ws_cooldown_ms
        self.direct_ws_blocked_until: Dict[int, int] = {}
        self.short_breaks: Dict[int, int] = {}

    def connect(self, dc_idx: int, is_media_dc: bool, h2_enabled: bool) -> SessionResult:
        attempts: List[str] = []
        res = SessionResult(dc=dc_idx, kind=None, attempts=attempts)
        now = self.clock_ms()
        direct_ws_allowed = now >= self.direct_ws_blocked_until.get(dc_idx, 0)

        media_first = is_media_dc and h2_enabled and self.opts.h2_before_direct_ws_for_media

        def try_direct_ws() -> bool:
            if direct_ws_allowed and not media_first:
                attempts.append(DIRECT_WS)
                if self.world.direct_ws_connect(dc_idx):
                    self.direct_ws_blocked_until.pop(dc_idx, None)
                    res.kind = DIRECT_WS
                    # Post-connect behaviour: does the stream break with almost no data?
                    if self.world.direct_ws_breaks_early(dc_idx):
                        res.down = 12
                        self._note_short_break(dc_idx)
                    else:
                        res.down = 5_000_000
                    return True
                if self.direct_ws_cooldown_ms > 0:
                    self.direct_ws_blocked_until[dc_idx] = self.clock_ms() + self.direct_ws_cooldown_ms
            return False

        def try_h2() -> bool:
            if not (is_media_dc and h2_enabled and not self.balancer.is_empty()):
                return False
            tries = max(1, min(self.balancer.snapshot_available_count(), MAX_H2_ATTEMPTS))
            for _ in range(tries):
                domain = self.balancer.next_available()
                if domain is None:
                    continue
                attempts.append(H2_MEDIA)
                if not self.world.h2_preflight(dc_idx, domain):
                    # NOTE: current Kotlin code deliberately does NOT cool the domain down here.
                    if self.opts.h2_failure_cools_domain:
                        self.balancer.cooldown_until[domain] = (
                            self.clock_ms() + self.opts.h2_failure_cooldown_ms)
                    continue
                outcome = self.world.h2_post(dc_idx, domain)
                res.domain = domain
                res.kind = H2_MEDIA
                if outcome == "ok":
                    self.balancer.mark_success(domain)
                    res.down = 5_000_000
                    return True
                # connect() already returned "Connected" to the session: the failure happens
                # *after* the chain handed the connection over, exactly like the real code.
                if outcome == "5xx":
                    res.error = "CF /api HTTP 520"
                    res.down = 0
                elif outcome == "hang":
                    res.error = None       # silent: the POST never answers, no error is recorded
                    res.down = 0
                if self.opts.h2_failure_cools_domain or self.opts.dead_session_cools_domain:
                    self.balancer.cooldown_until[domain] = (
                        self.clock_ms() + self.opts.h2_failure_cooldown_ms)
                return True      # the session still ends up "connected" via H2_MEDIA
            return False

        def try_cf_ws() -> bool:
            if self.balancer.is_empty():
                return False
            tries = max(1, self.balancer.snapshot_available_count())
            for _ in range(tries):
                domain = self.balancer.next_available()
                if domain is None:
                    continue
                attempts.append(CF_WS)
                if self.world.cf_ws_connect(dc_idx, domain):
                    self.balancer.mark_success(domain)
                    res.kind = CF_WS
                    res.domain = domain
                    res.down = 5_000_000
                    return True
                self.balancer.mark_failure(domain)
            return False

        def try_tcp() -> bool:
            attempts.append(DIRECT_TCP)
            if self.world.tcp_connect(dc_idx):
                res.kind = DIRECT_TCP
                res.down = 5_000_000
                return True
            return False

        if media_first:
            if try_h2():
                return res
            attempts.append(DIRECT_WS) if direct_ws_allowed else None
            if direct_ws_allowed:
                if self.world.direct_ws_connect(dc_idx):
                    self.direct_ws_blocked_until.pop(dc_idx, None)
                    res.kind = DIRECT_WS
                    res.down = 12 if self.world.direct_ws_breaks_early(dc_idx) else 5_000_000
                    if res.down < self.opts.direct_ws_short_break_bytes:
                        self._note_short_break(dc_idx)
                    return res
                self.direct_ws_blocked_until[dc_idx] = self.clock_ms() + self.direct_ws_cooldown_ms
        else:
            if try_direct_ws():
                return res
            if try_h2():
                return res
        if try_cf_ws():
            return res
        if try_tcp():
            return res
        res.error = "no transport"
        return res

    def _note_short_break(self, dc_idx: int) -> None:
        if not self.opts.direct_ws_short_break_cooldown:
            return
        self.short_breaks[dc_idx] = self.short_breaks.get(dc_idx, 0) + 1
        if self.short_breaks[dc_idx] >= self.opts.direct_ws_short_break_threshold:
            self.direct_ws_blocked_until[dc_idx] = self.clock_ms() + self.direct_ws_cooldown_ms
            self.short_breaks[dc_idx] = 0


# --------------------------------------------------------------------------------------
# Experiment harness
# --------------------------------------------------------------------------------------


class SimClock:
    def __init__(self, t0: int = 0):
        self.t = t0

    def __call__(self) -> int:
        return self.t

    def advance(self, ms: int) -> None:
        self.t += ms


def run_scenario(name: str, domains: List[str], world: World, opts: ChainOptions,
                 cooldown_ms: int, sessions: int, gap_ms: int, dc: int = -2) -> dict:
    clock = SimClock()
    balancer = TgDomainBalancer(domains, cooldown_ms=cooldown_ms, clock_ms=clock)
    chain = TgTransportChain(balancer, world, opts, clock_ms=clock)
    kinds: Dict[str, int] = {}
    ok = 0
    dead = 0
    first_recovery_ms = None
    for i in range(sessions):
        r = chain.connect(dc, is_media_dc=dc < 0, h2_enabled=True)
        key = r.kind or "FAILED"
        kinds[key] = kinds.get(key, 0) + 1
        if r.down > 0:
            ok += 1
            if first_recovery_ms is None and i > 0:
                first_recovery_ms = clock.t
        else:
            dead += 1
        clock.advance(gap_ms)
    return {
        "name": name,
        "kinds": kinds,
        "sessions_with_data": ok,
        "dead_sessions": dead,
        "cooldowns_active_at_end": sum(1 for d in domains if clock.t < balancer.cooldown_until.get(d, 0)),
        "first_recovery_ms": first_recovery_ms,
    }


def banner(title: str) -> None:
    print("\n" + "=" * 78)
    print(title)
    print("=" * 78)


# --------------------------------------------------------------------------------------
# E1. Does the *current* code cool a domain down when HEAD /api preflight fails?
#     (Idea #1 claims: "сейчас домен уходит в cooldown только если упал preflight")
# --------------------------------------------------------------------------------------
banner("E1  Current code: what actually puts a CF domain into cooldown?")

clock = SimClock()
domains = [f"d{i}.co.uk" for i in range(3)]
balancer = TgDomainBalancer(domains, clock_ms=clock)
world = World(
    direct_ws_connect=lambda dc: False,
    h2_preflight=lambda dc, dom: False,          # every preflight fails
    h2_post=lambda dc, dom: "ok",
    cf_ws_connect=lambda dc, dom: True,          # CF_WS works fine
)
chain = TgTransportChain(balancer, world, ChainOptions(), clock_ms=clock)
r = chain.connect(-2, True, True)
print(f"  attempts                 : {r.attempts}")
print(f"  chosen transport         : {r.kind}")
print(f"  domains in cooldown      : {balancer.cooldown_until}")
print("  => 3 failed HEAD /api preflights produced ZERO domain cooldowns.")
print("     Idea #1's premise ('cooldown happens on preflight failure') is false.")

clock2 = SimClock()
balancer2 = TgDomainBalancer(domains, clock_ms=clock2)
world2 = World(
    direct_ws_connect=lambda dc: False,
    h2_preflight=lambda dc, dom: True,
    h2_post=lambda dc, dom: "ok",
    cf_ws_connect=lambda dc, dom: False,         # every CF_WS fails
)
chain2 = TgTransportChain(balancer2, world2, ChainOptions(), clock_ms=clock2)
r2 = chain2.connect(2, False, True)
print(f"\n  CF_WS-only failures      : {balancer2.cooldown_until}")
print(f"  next_available()         : {balancer2.next_available()}")
print("  => CF_WS failures DO cool domains down (30 s), on *any* exception,")
print("     while upstream cf_websocket.py cools down only on TIMEOUT.")
print("     The real asymmetry is the opposite of the one idea #1 describes.")


# --------------------------------------------------------------------------------------
# E2. Idea #1 under a Cloudflare<->Telegram origin outage (every domain returns 520).
# --------------------------------------------------------------------------------------
banner("E2  Idea #1 vs today: CF->Telegram origin outage (all domains answer HTTP 520)")

domains20 = [f"cf{i}.co.uk" for i in range(20)]
outage = World(
    direct_ws_connect=lambda dc: False,
    h2_preflight=lambda dc, dom: True,           # HEAD passes (CF edge is alive)
    h2_post=lambda dc, dom: "5xx",               # POST /api -> 520
    cf_ws_connect=lambda dc, dom: True,          # WS via the same edge still works
    tcp_connect=lambda dc: False,
)

for label, opts, cooldown in [
    ("today (no H2 feedback)", ChainOptions(), 30_000),
    ("idea #1, 30 s cooldown", ChainOptions(dead_session_cools_domain=True,
                                            h2_failure_cooldown_ms=30_000), 30_000),
    ("idea #1, 2 min cooldown", ChainOptions(dead_session_cools_domain=True,
                                             h2_failure_cooldown_ms=120_000), 30_000),
    ("idea #1, 5 min cooldown", ChainOptions(dead_session_cools_domain=True,
                                             h2_failure_cooldown_ms=300_000), 30_000),
]:
    out = run_scenario("520 outage", domains20, outage, opts, cooldown,
                       sessions=60, gap_ms=5_000, dc=-2)
    print(f"  {label:28s} kinds={out['kinds']} data={out['sessions_with_data']}/60 "
          f"dead={out['dead_sessions']} cooled_at_end={out['cooldowns_active_at_end']}")

print("\n  Reading: when POST /api 520s but CF_WS still works, cooling the *shared*")
print("  balancer domain converts a working media route (CF_WS) into a dead one.")
print("  With 20 domains and 3 H2 tries/session the whole pool is cooled after ~7")
print("  sessions; next_available() then returns None and BOTH H2_MEDIA and CF_WS are")
print("  skipped, leaving only DIRECT_TCP (blocked in RU) -> total TG outage.")

# Quantify the total-outage window precisely.
banner("E2b  Exact total-outage window for idea #1 during a 520 storm")
for cooldown_min in (0.5, 2, 5):
    clock = SimClock()
    balancer = TgDomainBalancer(domains20, clock_ms=clock)
    opts = ChainOptions(dead_session_cools_domain=True,
                        h2_failure_cooldown_ms=int(cooldown_min * 60_000))
    chain = TgTransportChain(balancer, outage, opts, clock_ms=clock)
    total_dead_window = 0
    first_total = None
    for i in range(400):
        avail = balancer.snapshot_available_count()
        r = chain.connect(-2, True, True)
        if r.kind is None or r.kind == DIRECT_TCP:
            total_dead_window += 5_000
            if first_total is None:
                first_total = clock.t
        clock.advance(5_000)
    print(f"  cooldown={cooldown_min:>4} min -> first session with NO CF route at t="
          f"{(first_total or -1)/1000:7.1f}s, cumulative CF-route-less time="
          f"{total_dead_window/1000:7.1f}s over 2000s")


# --------------------------------------------------------------------------------------
# E3. Idea #4: is "down < 256 B" a safe failure signal for DIRECT_WS?
# --------------------------------------------------------------------------------------
banner("E3  Idea #4: short-break cooldown on DIRECT_WS (down < 256 B)")

# Case A: DIRECT_WS genuinely half-broken (handshake OK, stream dies after 12 B).
half_broken = World(
    direct_ws_connect=lambda dc: True,
    direct_ws_breaks_early=lambda dc: True,
    h2_preflight=lambda dc, dom: True,
    h2_post=lambda dc, dom: "ok",
    cf_ws_connect=lambda dc, dom: True,
)
# Case B: DIRECT_WS healthy, but Telegram legitimately closes a tiny session
# (DC probe / small ack).  Same observable: down < 256 B, clean close, no error.
healthy_but_tiny = World(
    direct_ws_connect=lambda dc: True,
    direct_ws_breaks_early=lambda dc: True,   # indistinguishable in the log line
    h2_preflight=lambda dc, dom: True,
    h2_post=lambda dc, dom: "ok",
    cf_ws_connect=lambda dc, dom: True,
)

for label, w in [("half-broken DIRECT_WS", half_broken), ("healthy-but-tiny DIRECT_WS", healthy_but_tiny)]:
    for opts_label, opts in [("today", ChainOptions()),
                             ("idea #4 (2 short breaks -> 60 s cooldown)",
                              ChainOptions(direct_ws_short_break_cooldown=True))]:
        clock = SimClock()
        balancer = TgDomainBalancer(["cf0.co.uk"], clock_ms=clock)
        chain = TgTransportChain(balancer, w, opts, clock_ms=clock)
        kinds: Dict[str, int] = {}
        for _ in range(30):
            r = chain.connect(-4, True, True)
            kinds[r.kind] = kinds.get(r.kind, 0) + 1
            clock.advance(4_000)
        print(f"  {label:28s} {opts_label:44s} -> {kinds}")

print("\n  Both cases produce byte-identical log lines, so a byte-count heuristic cannot")
print("  separate them. Today the session summary for stream transports hardcodes")
print("  error=null (TgRelaySession.kt swallows IOException in both pumps), so the log")
print("  cannot even distinguish 'peer closed cleanly' from 'WebSocket onFailure'.")


# --------------------------------------------------------------------------------------
# E4. Dispatcher accounting: Semaphore(8) per channel vs maxRequestsPerHost(5) per host.
#
# CORRECTED after cross-checking a parallel review which claimed "WebSockets do not count
# against the per-host limit at all". Both extremes are wrong. Verified in okhttp
# tag parent-4.12.0:
#   Dispatcher.kt:114-125  enqueue(): a NON-WebSocket AsyncCall adopts the AtomicInteger of
#                          the FIRST call already known for the same host (runningAsyncCalls
#                          is scanned before readyAsyncCalls). A WebSocket call never adopts
#                          (the `if (!call.call.forWebSocket)` guard), so every WS keeps its
#                          own private counter.
#   Dispatcher.kt:168-175  promoteAndExecute(): tests `callsPerHost.get() >= maxRequestsPerHost`
#                          against the call's OWN counter, then increments it.
#   Dispatcher.kt:199-202  finished(): decrements only when the call ends - for a WS that is
#                          when the socket closes, i.e. possibly hours later.
#   => N live WebSockets on one host consume exactly ONE per-host accounting slot (the first
#      enqueued call's shared counter), NOT N. A WS call is itself never rejected by the
#      per-host check (its private counter starts at 0).
#   Dispatcher.kt:172      `if (runningAsyncCalls.size >= maxRequests) break` - WS calls ARE
#                          in runningAsyncCalls, so they DO consume the global 64 budget.
#   RealWebSocket.kt:164-196  onResponse() -> loopReader(): a live WS pins one dispatcher
#                          thread for its whole lifetime; the pool is unbounded
#                          (Dispatcher.kt:95-97, SynchronousQueue + Int.MAX_VALUE).
#   RealCall.kt:147-158 + Dispatcher.kt:191-193: synchronous execute() bypasses BOTH caps
#                          (that is the HEAD /api preflight path - never queued, never bounded).
# --------------------------------------------------------------------------------------
banner("E4  OkHttp dispatcher accounting: 8-permit semaphore vs 5 calls/host (WS shares ONE slot)")

GLOBAL_MAX_REQUESTS = 64          # Dispatcher.kt:46
MAX_IN_FLIGHT_PER_CHANNEL = 8     # TgH2MediaTransport.kt:45
MAX_H2_CHANNELS = 1


class HostBudget:
    """Faithful model of okhttp3.Dispatcher per-host + global accounting for ONE host."""

    def __init__(self, cap_per_host: int = 5, global_cap: int = GLOBAL_MAX_REQUESTS):
        self.cap = cap_per_host
        self.global_cap = global_cap
        self.running = []            # insertion order of running calls: (kind, counter_id)
        self.counters = {}           # counter_id -> in-flight count
        self._next_id = 0
        self.queued_host = 0
        self.queued_global = 0
        self.threads = 0

    def _new_counter(self) -> int:
        self._next_id += 1
        self.counters[self._next_id] = 0
        return self._next_id

    def _shared_counter(self) -> int:
        # findExistingCallWithHost(): first running call for this host wins the sharing.
        if self.running:
            return self.running[0][1]
        return self._new_counter()

    def enqueue_ws(self) -> str:
        cid = self._new_counter()                     # forWebSocket -> never adopts
        if len(self.running) >= self.global_cap:
            self.queued_global += 1
            return "queued_global"
        if self.counters[cid] >= self.cap:            # own counter is 0 -> never true
            self.queued_host += 1
            return "queued_host"
        self.counters[cid] += 1
        self.running.append(("ws", cid))
        self.threads += 1                             # loopReader() pins the thread
        return "running"

    def enqueue_post(self) -> str:
        cid = self._shared_counter()                  # adopts the first call's counter
        if len(self.running) >= self.global_cap:
            self.queued_global += 1
            return "queued_global"
        if self.counters[cid] >= self.cap:
            self.queued_host += 1
            return "queued_host"
        self.counters[cid] += 1
        self.running.append(("post", cid))
        self.threads += 1
        return "running"


def channel_scenario(cap: int, live_ws: int, channels: int, hung: int) -> str:
    """`channels` H2 media channels on one host, each posting up to 8 packets;
    the first `hung` POSTs of channel 0 never answer (readTimeout=0, callTimeout=0)."""
    hb = HostBudget(cap_per_host=cap)
    for _ in range(live_ws):
        hb.enqueue_ws()
    permits_used = 0
    running_posts = 0
    queued = 0
    for ch in range(channels):
        for i in range(MAX_IN_FLIGHT_PER_CHANNEL):
            permits_used += 1                         # acquire() happens before enqueue()
            state = hb.enqueue_post()
            if state == "running":
                running_posts += 1
                if ch == 0 and i < hung:
                    pass                              # never finishes -> slot never freed
            else:
                queued += 1
    return (f"cap={cap:>2} live_ws={live_ws} channels={channels} hung={hung} -> "
            f"posts_running={running_posts:>2} posts_queued_forever={queued:>2} "
            f"semaphore_permits={permits_used}/{MAX_IN_FLIGHT_PER_CHANNEL * channels} "
            f"global64_used={len(hb.running)}/{GLOBAL_MAX_REQUESTS} threads={hb.threads}"
            + ("   => send() BLOCKS forever in inFlightSlots.acquire()"
               if queued and permits_used >= MAX_IN_FLIGHT_PER_CHANNEL * channels else ""))


print("  One media channel, 8 POSTs, all of them hung by a dead edge:")
for live_ws in (0, 1, 3, 5):
    print("  " + channel_scenario(cap=5, live_ws=live_ws, channels=1, hung=8))
print("\n  Same with maxRequestsPerHost raised to 12 (idea #8):")
for live_ws in (0, 1, 5):
    print("  " + channel_scenario(cap=12, live_ws=live_ws, channels=1, hung=8))
print("\n  Two concurrent media channels on the SAME domain (album burst / retry overlap):")
for cap in (5, 8, 12):
    print("  " + channel_scenario(cap=cap, live_ws=1, channels=2, hung=8))
print("\n  Global budget: long-lived main-DC CF_WS sessions are counted too")
hb = HostBudget(cap_per_host=12)
for _ in range(60):
    hb.enqueue_ws()
posts = sum(1 for _ in range(20) if hb.enqueue_post() == "running")
print(f"    60 live WS + 20 POSTs at cap=12 -> posts_running={posts}, "
      f"queued_global={hb.queued_global}, threads_pinned={hb.threads}")
print("    => raising maxRequestsPerHost moves the wall to maxRequests=64, which is shared")
print("       with every WebSocket that stays open for hours.")
print("\n  Why this is routine, not exotic: host kws{N}.{domain} is used by BOTH")
print("    dc=+N (text, CF_WS, long-lived)  -> TgWsTransport.kt:247-249 (isDirectTelegram=false)")
print("    dc=-N (media, H2 POST /api)      -> TgH2MediaTransport.kt:184-187")
print("  so a healthy text session on domain X permanently spends one of X's per-host slots")
print("  and one global slot, and shares its counter with every media POST to X.")
print("\n  Precision notes:")
print("   * RealCall.execute() -> dispatcher.executed() -> runningSyncCalls: SYNCHRONOUS calls")
print("     are NOT subject to maxRequests/maxRequestsPerHost. So the HEAD /api preflight is")
print("     never queued, but it is also never bounded: readTimeout(0) sets rawSocket.soTimeout")
print("     (RealConnection.kt:293) BEFORE connectTls(), so startHandshake() (RealConnection.kt:379)")
print("     has no timeout either - connectTimeout(8 s) bounds the TCP connect only.")
print("   * TgTransportResources creates ONE OkHttpClient shared by TgWsTransport and")
print("     TgH2MediaTransport, and OkHttpClient.Builder(other) copies the SAME Dispatcher and")
print("     ConnectionPool instances (OkHttpClient.kt:502-503). RealWebSocket.connect() derives")
print("     its own client with newBuilder().protocols(ONLY_HTTP1), so the sharing survives.")
print("   * Raising the cap does not remove the deadlock, it relocates it: with readTimeout=0 and")
print("     no callTimeout a POST that never answers holds its slot forever, the 8-permit semaphore")
print("     drains, send() blocks the session thread, handle() never returns, and the client socket")
print("     is never removed from activeClientSockets (TgRelayService.kt:161-184).")
print("  Upstream avoids all of this with REQUEST_TIMEOUT=65 s plus a 1-3 s replay engine.")


# --------------------------------------------------------------------------------------
# E5. How long does one media session cost today when everything CF is degraded?
# --------------------------------------------------------------------------------------
banner("E5  Worst-case wall-clock cost of one media session (connect budget)")

CONNECT_TIMEOUT_S = 8       # TgTransportResources: connectTimeout(8, SECONDS)
WS_OPEN_TIMEOUT_S = 2.5     # TgWsTransport: connectTimeoutMs = 2500
TCP_TIMEOUT_S = 8           # TgDirectTcpTransport: connectTimeoutMs = 8000

N_DOMAINS = 20
cf_ws_fanout = N_DOMAINS * 2 * WS_OPEN_TIMEOUT_S     # wss:// then ws:// per domain
cases = [
    ("DIRECT_WS fails (ws open timeout)", WS_OPEN_TIMEOUT_S),
    ("H2 x3 domains, each https+http preflight (MAX_H2_ATTEMPTS=3)", 3 * 2 * CONNECT_TIMEOUT_S),
    (f"CF_WS fan-out over all {N_DOMAINS} available domains (wss+ws each)", cf_ws_fanout),
    ("DIRECT_TCP to a blackholed Telegram IP", TCP_TIMEOUT_S),
]
total = 0.0
for label, cost in cases:
    total += cost
    print(f"  {label:64s} : {cost:6.1f}s")
print(f"  {'WORST-CASE WALL CLOCK FOR ONE MEDIA SESSION':64s} : {total:6.1f}s")
print("  ...and that 158 s figure is only reached if every TCP connect *fails* promptly.")
print("  TgTransportResources sets readTimeout(0) = INFINITE for the whole shared client, so")
print("  a HEAD /api preflight (TgH2MediaTransport.preflight uses a synchronous execute())")
print("  that completes TCP+TLS and then stalls blocks the session thread FOREVER. There is no")
print("  callTimeout either (OkHttp default 0). Upstream gives the H2 lane its own client with")
print("  httpx.Timeout(REQUEST_TIMEOUT=65, connect=8).")
print("\n  maxCfTries = balancer.snapshotAvailableCount() (TgUpstreamTransport.kt), i.e. the")
print("  CF_WS branch walks the ENTIRE domain pool in a single connect() call. With the 20")
print("  built-in upstream domains that is 40 WebSocket handshakes before giving up.")
print("\n  Upstream bounds the same search: CF_CONNECT_TIMEOUTS=(3,3,5,5,10) with a hard")
print("  break after 5 timeouts (max ~26 s), an 8 s SETUP_TIMEOUT around the whole H2 open,")
print("  and a 30 s per-DC 'use WS instead' penalty after one failed H2 setup. The Kotlin")
print("  port has none of these three budgets, so every session re-pays the full search.")


# --------------------------------------------------------------------------------------
# E6. Abandoned-session storm: the client socket is not watched during connect()
# --------------------------------------------------------------------------------------
banner("E6  One abandoned Telegram media connection = how many upstream connections?")

attempts = 1 + (3 * 2) + (N_DOMAINS * 2) + 1        # DIRECT_WS + H2 preflights + CF_WS + TCP
print(f"  upstream connection attempts triggered by ONE client connect : {attempts}")
print(f"  wall clock they can take                                    : {total:.0f}s")
print("  TgRelaySession.handle() reads the 64-byte init, then calls transportChain.connect()")
print("  and only afterwards starts pumping. Nothing observes clientSocket during the search,")
print("  so when Telegram gives up (its own timeout is far below 158 s) the relay keeps")
print("  opening WebSocket handshakes to 20 Cloudflare domains for a dead client.")
print("  Telegram retries, so N abandoned clients multiply this. This is exactly the pattern")
print("  upstream issue #1695 reported ('up to 141 connections') and issue #802 flagged as a")
print("  detection risk; the repo's own research note says 'cap attempts and concurrency'.")
print("  None of the nine ideas addresses it; a client-liveness check + attempt budget does.")

# --------------------------------------------------------------------------------------
# E2c. Cross-contamination: does an H2/media penalty reach the MAIN DC (text messages)?
# --------------------------------------------------------------------------------------
banner("E2c  Idea #1 cross-contamination: media 520 storm vs main-DC text messages")

for label, opts in [("today", ChainOptions()),
                    ("idea #1 (5 min, shared balancer)",
                     ChainOptions(dead_session_cools_domain=True, h2_failure_cooldown_ms=300_000))]:
    clock = SimClock()
    balancer = TgDomainBalancer(domains20, clock_ms=clock)
    chain = TgTransportChain(balancer, outage, opts, clock_ms=clock)
    main_ok = main_fail = media_ok = media_fail = 0
    for i in range(60):
        rm = chain.connect(-2, True, True)          # media session (520s)
        rr = chain.connect(2, False, True)           # main-DC session (text)
        media_ok += rm.down > 0
        media_fail += rm.down == 0
        main_ok += rr.kind in (CF_WS, DIRECT_WS, DIRECT_TCP, H2_MEDIA) and rr.down > 0
        main_fail += not (rr.kind in (CF_WS, DIRECT_WS, DIRECT_TCP, H2_MEDIA) and rr.down > 0)
        clock.advance(5_000)
    print(f"  {label:36s} media ok/fail = {media_ok}/{media_fail}   "
          f"MAIN-DC text ok/fail = {main_ok}/{main_fail}")
print("\n  The single TgDomainBalancer is shared by H2_MEDIA (media DC) and CF_WS (main DC).")
print("  Cooling it from a media-side 520 storm also removes every CF route for dc=2 text")
print("  traffic. Upstream never mixes these: cf_h2.py keeps failed_until[host] keyed by the")
print("  full 'kws{dc}.{domain}' host, cf_websocket.py keeps _cf_timeout_until[(domain, tls)],")
print("  and balancer.py itself holds no health state at all.")


# --------------------------------------------------------------------------------------
# E7. Model of the upstream-shaped alternative: split health stores + bounded fan-out
# --------------------------------------------------------------------------------------
banner("E7  Counter-proposal model: upstream-shaped health state (split stores, 30 s, bounded)")


class UpstreamShapedChain:
    """Model of what the Kotlin chain would look like with upstream's health semantics:

    * H2 lane health keyed by (dc, domain)          -> 30 s  (cf_h2.DOMAIN_COOLDOWN)
    * H2 per-DC setup penalty                        -> 30 s  (setup_retry_after)
    * CF WS health keyed by (domain, tls) and only on TIMEOUT -> 30 s (CF_TIMEOUT_COOLDOWN)
    * CF WS fan-out bounded by CF_CONNECT_TIMEOUTS = (3,3,5,5,10) -> max 5 timeouts
    * the base-domain balancer keeps NO health state (upstream balancer.py has none)
    """

    H2_COOLDOWN = 30_000
    WS_TIMEOUT_COOLDOWN = 30_000
    CF_TIMEOUT_BUDGET = 5

    def __init__(self, domains: List[str], world: World, clock_ms: Callable[[], int],
                 in_session_fallthrough: bool = True):
        self.domains = [d.lower() for d in domains]
        self.world = world
        self.clock = clock_ms
        self.cursor = 0
        self.h2_failed_until: Dict[Tuple[int, str], int] = {}
        self.h2_dc_penalty_until: Dict[int, int] = {}
        self.ws_timeout_until: Dict[Tuple[str, bool], int] = {}
        # Faithful upstream: do_fallback() only falls through to CF_WS when
        # h2_pool.open() returns None (every lane cooled or SETUP_TIMEOUT hit). A POST
        # that 5xx's *after* the channel opened ends the session; Telegram reconnects and
        # the next session skips the cooled lane. `in_session_fallthrough=True` models the
        # strictly stronger variant proposed in the review.
        self.in_session_fallthrough = in_session_fallthrough

    def _next_domain(self, dc: int) -> Optional[str]:
        for i in range(len(self.domains)):
            d = self.domains[(self.cursor + i) % len(self.domains)]
            if self.clock() >= self.h2_failed_until.get((dc, d), 0):
                self.cursor = (self.cursor + i + 1) % len(self.domains)
                return d
        return None

    def connect(self, dc_idx: int, is_media: bool) -> SessionResult:
        dc = abs(dc_idx)
        res = SessionResult(dc=dc_idx, kind=None)
        if is_media and self.clock() >= self.h2_dc_penalty_until.get(dc, 0):
            for _ in range(MAX_H2_ATTEMPTS):
                d = self._next_domain(dc)
                if d is None:
                    break
                res.attempts.append(H2_MEDIA)
                if not self.world.h2_preflight(dc_idx, d):
                    self.h2_failed_until[(dc, d)] = self.clock() + self.H2_COOLDOWN
                    continue
                outcome = self.world.h2_post(dc_idx, d)
                if outcome == "ok":
                    res.kind, res.domain, res.down = H2_MEDIA, d, 5_000_000
                    return res
                # 5xx / hang: penalise the *lane* (dc+host) and the DC setup, never the
                # shared base-domain pool, and fall through to CF_WS in the same session.
                self.h2_failed_until[(dc, d)] = self.clock() + self.H2_COOLDOWN
                self.h2_dc_penalty_until[dc] = self.clock() + self.H2_COOLDOWN
                res.error = "CF /api HTTP 520" if outcome == "5xx" else None
                if not self.in_session_fallthrough:
                    return res          # faithful upstream: session dies, Telegram retries
                break
        timeouts = 0
        for _ in range(len(self.domains)):
            if timeouts >= self.CF_TIMEOUT_BUDGET:
                break
            idx = self.cursor % len(self.domains)
            self.cursor = idx + 1
            d = self.domains[idx]
            for tls in (True, False):
                if self.clock() < self.ws_timeout_until.get((d, tls), 0):
                    continue
                res.attempts.append(CF_WS)
                if self.world.cf_ws_connect(dc_idx, d):
                    res.kind, res.domain, res.down = CF_WS, d, 5_000_000
                    return res
                self.ws_timeout_until[(d, tls)] = self.clock() + self.WS_TIMEOUT_COOLDOWN
                timeouts += 1
                if timeouts >= self.CF_TIMEOUT_BUDGET:
                    break
        res.attempts.append(DIRECT_TCP)
        if self.world.tcp_connect(dc_idx):
            res.kind, res.down = DIRECT_TCP, 5_000_000
            return res
        res.error = res.error or "no transport"
        return res


for label, w in [("520 storm, CF_WS healthy", outage),
                 ("520 storm AND CF_WS down",
                  World(direct_ws_connect=lambda dc: False,
                        h2_preflight=lambda dc, dom: True,
                        h2_post=lambda dc, dom: "5xx",
                        cf_ws_connect=lambda dc, dom: False,
                        tcp_connect=lambda dc: False))]:
    for variant, fallthrough in [("faithful upstream", False), ("proposed (fallthrough)", True)]:
        clock = SimClock()
        chain = UpstreamShapedChain(domains20, w, clock_ms=clock,
                                    in_session_fallthrough=fallthrough)
        stats = {"media_ok": 0, "media_dead": 0, "main_ok": 0, "main_dead": 0, "attempts": 0}
        for i in range(60):
            rm = chain.connect(-2, True)
            rr = chain.connect(2, False)
            stats["attempts"] += len(rm.attempts) + len(rr.attempts)
            stats["media_ok"] += rm.down > 0
            stats["media_dead"] += rm.down == 0
            stats["main_ok"] += rr.down > 0
            stats["main_dead"] += rr.down == 0
            clock.advance(5_000)
        print(f"  {label:26s} {variant:24s} media ok/dead = {stats['media_ok']:2d}/{stats['media_dead']:2d}  "
              f"main ok/dead = {stats['main_ok']:2d}/{stats['main_dead']:2d}  "
              f"upstream attempts in 300 s = {stats['attempts']}")
print("\n  Split health stores keep the media-side 520 penalty local: the main DC keeps its")
print("  CF_WS route, and when CF_WS also dies the search stops after 5 timeouts instead of")
print("  walking all 20 domains. That is the behaviour the nine ideas were reaching for.")
print("\nAll experiments finished.")
