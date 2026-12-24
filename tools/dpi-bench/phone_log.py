#!/usr/bin/env python3
"""Reads what the owner shares from the phone: connections.txt and, if given, feedback-history.txt.

  ./phone_log.py connections.txt [feedback-history.txt] [--hosts]

Per network, strategy and kind of server: answered/failed attempts and the median time to the answer.
  video   rrN---*.googlevideo.com      no answer here = no video
  api     youtubei.googleapis.com      no answer here = YouTube shows nothing
  finder  redirector.googlevideo.com   opens with strategies that show no video: never a proof
  others  one column per service
"lab" rows are attempts of the strategy check, all others are live traffic. Not counted: a connection the app
closed within 2 s, and failures of the network (no-tcp, dns), which are printed separately.
"""
import collections
import json
import re
import statistics
import sys

FAILED = {"hello-lost", "silent", "no-reply", "reset", "alert", "not-tls"}
NETWORK = {"no-tcp", "dns"}
VIDEO = re.compile(r"rr?\d+(---|\.)")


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


def load(path: str) -> tuple[list[dict], dict[str, str], dict]:
    rows, lines, checks = [], {}, {}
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
    return rows, lines, checks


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
    groups = collections.defaultdict(list)
    for check in report["checks"]:
        groups[(check["net"], check["service"], check["verdict"])].append((check.get("ms", 0), check["id"]))
    for (net, service, verdict), found in sorted(groups.items()):
        print(f"  {net} {service} {verdict}: " + ", ".join(f"{name} {ms} ms" if ms else name for ms, name in sorted(found)))


def votes(path: str) -> None:
    print("\nvotes, the last one for every network, group and line:")
    last = {}
    with open(path, encoding="utf-8") as file:
        for text in list(file)[1:]:
            time, net, group, strategy, line, vote = text.rstrip("\n").split("\t")
            last[(net, group, line)] = f"{vote} {net} {group} {strategy} {line} ({time})"
    print("\n".join(f"  {vote}" for vote in last.values()))


def main() -> None:
    files = [argument for argument in sys.argv[1:] if not argument.startswith("--")]
    if not files:
        raise SystemExit(__doc__)
    rows, lines, checks = load(files[0])
    if rows:
        print(f"{len(rows)} connections, {min(r['time'] for r in rows)} … {max(r['time'] for r in rows)}")
    table(rows, lines, "--hosts" in sys.argv)
    if checks:
        verdicts(checks, lines)
    if len(files) > 1:
        votes(files[1])


if __name__ == "__main__":
    main()
