#!/usr/bin/env python3
"""Reads what the owner shares from the phone: connections.txt and, if given, feedback-history.txt.

  ./phone_log.py connections.txt [feedback-history.txt] [--hosts]

Per network, strategy and kind of server: answered/failed attempts and the median time to the answer.
  video   rrN---*.googlevideo.com      no answer here = no video
  api     youtubei.googleapis.com      no answer here = YouTube shows nothing
  finder  redirector.googlevideo.com   opens with strategies that show no video: never a proof
  others  one column per service
With both files it also puts every vote next to what the check and the live traffic say about the same line,
and lists the strategies the shade has proposed: that is how we learn whether the check can be trusted (Q50).
"lab" rows are attempts of the strategy check, all others are live traffic. Not counted: a connection the app
closed within 2 s, and failures of the network (no-tcp, dns), which are printed separately.
"""
import collections
import hashlib
import json
import re
import statistics
import sys

FAILED = {"hello-lost", "silent", "no-reply", "reset", "alert", "not-tls"}
NETWORK = {"no-tcp", "dns"}
VIDEO = re.compile(r"rr?\d+(---|\.)")
NETS = {"Wi-Fi": "wifi", "LTE": "cellular"}
PROPOSED = "предложена"


def kind(host: str, service: str) -> str:
    if host.endswith(".googlevideo.com"):
        return "video" if VIDEO.match(host) else "finder"
    return "api" if host == "youtubei.googleapis.com" else service


def result(attempt: dict) -> str:
    outcome = attempt["outcome"]
    if outcome == "ok":
        return "ok"
    if outcome in FAILED or outcome == "cancelled" and attempt.get("ms", 0) >= 2000:
        return "failed"
    return "network" if outcome in NETWORK else "skipped"


def load(path: str) -> tuple[list[dict], dict[str, str], dict, dict]:
    rows, lines, checks, live, proposal = [], {}, {}, {}, None
    with open(path, encoding="utf-8") as file:
        for number, text in enumerate(file, 1):
            try:
                row = json.loads(text)
            except ValueError:
                print(f"line {number} is not JSON: {text[:80]!r}")
                continue
            if "attempts" in row:
                rows.append(row)
            elif "strategies" in row:
                lines = row["strategies"]
            elif "checks" in row:
                checks = row
            elif "troubles" in row:
                live = row
            elif "proposal" in row:
                proposal = row["proposal"]
    return rows, lines, checks, live, proposal


def table(rows: list[dict], lines: dict[str, str], hosts: bool) -> None:
    cells = collections.defaultdict(lambda: collections.defaultdict(list))
    network = collections.Counter()
    for row in rows:
        if row["proto"] != "tcp":
            continue
        column = row["host"] if hosts else kind(row["host"], row["service"])
        origin = row.get("origin", "live")
        for attempt in row["attempts"]:
            said = result(attempt)
            if said == "network":
                network[(row["net"], origin, column, attempt["outcome"])] += 1
            elif said != "skipped":
                cells[(row["net"], origin, attempt["strategy"])][column].append((said == "ok", attempt.get("ms", 0)))
    for (net, origin, strategy), columns in sorted(cells.items()):
        print(f"\n{net} {origin} {strategy}   {lines.get(strategy, '')}")
        for column, answers in sorted(columns.items(), key=lambda item: -len(item[1])):
            good = [ms for ok, ms in answers if ok]
            median = f", {statistics.median(good):.0f} ms" if good else ""
            print(f"    {column:<28} {len(good)} of {len(answers)}{median}")
    for (net, origin, column, outcome), count in network.most_common():
        print(f"network, not the strategy: {net} {origin} {column} {outcome} x{count}")


def verdicts(report: dict, lines: dict[str, str]) -> None:
    status = report.get("status", {})
    print(f"\nlast check: {status.get('state')} on {status.get('net')}"
          + (f", left out: {status['skipped']}" if status.get("skipped") else ""))
    # A run that ended without a single verdict is not a defect of the app, and the owner has to read it here.
    start = report.get("starts", {}).get(status.get("net", ""))
    if start is not None and not start.get("useful", True):
        print("  this run found out NOTHING: no strategy reached the service (the network did not answer)."
              " It is not a broken check and it earns no long pause.")
    groups = collections.defaultdict(list)
    for check in report["checks"]:
        groups[(check["net"], check["service"], check["verdict"])].append((check.get("ms", 0), check["id"]))
    for (net, service, verdict), found in sorted(groups.items()):
        print(f"  {net} {service} {verdict}: " + ", ".join(f"{name} {ms} ms" if ms else name for ms, name in sorted(found)))


def troubles(live: dict) -> None:
    for bad in live["troubles"]:
        print(f"\nworks badly at the moment of sharing: {bad['net']} {bad['service']}, no answer {bad['failed']} of {bad['tried']}")


def proposal_said(proposal: dict) -> None:
    """What the shade was told and why: the answer to "why did I see no notification"."""
    print(f"\nproposal in the shade: shown={proposal.get('shown')}, {proposal.get('why')}")
    print(f"  network {proposal.get('net')}, active line {(proposal.get('activeLine') or '')[:12] or 'unknown'},"
          f" troubles {proposal.get('troubles')} here {proposal.get('troublesHere')},"
          f" service {proposal.get('service')}, proposed {proposal.get('proposed')}, checked {proposal.get('checked')}")
    if proposal.get("troubleLines") and proposal.get("activeLine") not in proposal.get("troubleLines", []):
        print(f"  the trouble is about line {', '.join(x[:12] for x in proposal['troubleLines'])},"
              f" the app believes it runs {(proposal.get('activeLine') or 'nothing')[:12]}")


def votes(path: str, rows: list[dict], checks: dict, live: dict) -> None:
    last, proposed = {}, []
    with open(path, encoding="utf-8") as file:
        for text in list(file)[1:]:
            time, net, group, strategy, line, mark = text.rstrip("\n").split("\t")
            if mark == PROPOSED:
                proposed.append(f"  {time} {net} {group} {strategy} {line}")
            else:
                last[(NETS.get(net, "other"), group, line)] = (mark, strategy, time)
    print("\nvotes, the last one for every network, group and line, and what we measured ourselves:")
    seen = collections.defaultdict(list)
    for row in rows:
        if row["proto"] == "tcp" and row.get("origin", "live") == "live":
            for attempt in row["attempts"]:
                if result(attempt) in ("ok", "failed"):
                    seen[(row["net"], row["service"], attempt["strategy"], kind(row["host"], row["service"]))].append(result(attempt) == "ok")
    said = {(c["net"], c["service"], c["line"]): c["verdict"] for c in checks.get("checks", [])}
    now = {(r["net"], r["service"], r["line"]): "works" if r["works"] else "bad" for r in live.get("results", [])}
    for (net, group, line), (mark, strategy, time) in last.items():
        key = (net, group, hashlib.sha256(line.encode()).hexdigest())
        parts = {name: answers for (n, g, s, name), answers in seen.items() if (n, g, s) == (net, group, strategy)}
        share = ", ".join(f"{name} {sum(answers)}/{len(answers)}" for name, answers in sorted(parts.items()))
        print(f"  {mark} {net} {group} {strategy} {line} ({time}): check {said.get(key, '-')}, live {now.get(key, '-')} [{share}]")
    if proposed:
        print("\nproposed in the shade:\n" + "\n".join(proposed))


def main() -> None:
    files = [argument for argument in sys.argv[1:] if not argument.startswith("--")]
    if not files:
        raise SystemExit(__doc__)
    rows, lines, checks, live, proposal = load(files[0])
    if rows:
        print(f"{len(rows)} connections, {min(r['time'] for r in rows)} … {max(r['time'] for r in rows)}")
    table(rows, lines, "--hosts" in sys.argv)
    if checks:
        verdicts(checks, lines)
    if live:
        troubles(live)
    if proposal:
        proposal_said(proposal)
    if len(files) > 1:
        votes(files[1], rows, checks, live)


if __name__ == "__main__":
    main()
