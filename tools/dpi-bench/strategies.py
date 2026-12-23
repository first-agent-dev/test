#!/usr/bin/env python3
"""Runs ByeDPI strategies through the bench and says which DPI models each of them passes.

  sudo ./strategies.py                      every line of StrategyPool.kt
  sudo ./strategies.py '-o1 -s1+s' '-d1'    the given lines

server: does the real server still accept the connection (OK / BROKEN)
models: 1 = passed, 0 = blocked, in the order arrival/stream/stream8, each with OOB byte kept, removed
cancel: operations the engine dropped because positions were not in ascending order (0 is what we want)
whole:  names whose marker word still travels in one piece. On the owner's LTE an early OOB byte plus a cut
        inside BOTH `googlevideo` and `youtubei` was needed (E497, E498)
Passing a model is a reason to try the line on a phone, never proof that it works against real DPI.
"""
import json
import os
import re
import socket
import subprocess
import sys
import time
from pathlib import Path

from dpi import MODELS, Inspector

HERE = Path(__file__).resolve().parent
WORK = Path(os.environ.get("DPI_BENCH_DIR", "/tmp/dpi-bench"))
POOL = HERE.parents[1] / "app/src/main/kotlin/io/github/firstagentdev/byezapret/StrategyPool.kt"
TARGET = "10.0.7.2"
PORT = 1080
# Names from the phone journals: video servers with two name lengths, then the API the app cannot start without.
WORDS = {"rr3---sn-8ph2xajvh-304l.googlevideo.com": b"googlevideo", "rr12---sn-gvnuxaxjvh-bvw6.googlevideo.com": b"googlevideo",
         "redirector.googlevideo.com": b"googlevideo", "youtubei.googleapis.com": b"youtubei", "www.youtube.com": b"youtube"}
REPEATS = int(os.environ.get("DPI_BENCH_REPEATS", "3"))


def pool_lines() -> list[tuple[str, str]]:
    source = POOL.read_text(encoding="utf-8")
    cut = re.search(r'const val CUT = "([^"]+)"', source).group(1)
    found = re.findall(r'id = "(pool-\d+)".*?sourceLine = "([^"]+)"|own\("(pool-\d+)", "[^"]+", "([^"]+)"', source, re.S)
    lines = [(a or c, (b or d).replace("$CUT", cut)) for a, b, c, d in found]
    ids = re.findall(r'"(pool-\d+)"', source)
    if [name for name, _ in lines] != ids:
        raise SystemExit(f"cannot read every strategy in {POOL.name}: {sorted(set(ids) - {name for name, _ in lines})}")
    return lines


def attempt(line: str, hello: bytes, trace) -> tuple[bool, list, int, str]:
    """One TLS ClientHello through a fresh engine: (server answered, sent segments, cancelled ops, engine log)."""
    trace.seek(0, os.SEEK_END)
    with open(WORK / "engine.log", "wb") as log:
        engine = subprocess.Popen([str(WORK / "ciadpi"), "-i", "127.0.0.1", "-p", str(PORT), "-x", "1", *line.split()],
                                  stdout=log, stderr=subprocess.STDOUT)
    client = None
    try:
        for _ in range(100):
            try:
                client = socket.create_connection(("127.0.0.1", PORT), 1)
                break
            except OSError:
                if engine.poll() is not None:
                    break
                time.sleep(0.01)
        if client is None:
            return False, [], 0, (WORK / "engine.log").read_text(errors="replace")[-200:]
        client.settimeout(2)
        client.sendall(b"\x05\x01\x00")
        client.recv(2)
        client.sendall(b"\x05\x01\x00\x01" + socket.inet_aton(TARGET) + (443).to_bytes(2, "big"))
        client.recv(64)
        client.sendall(hello)
        try:
            answered = client.recv(1) == b"\x16"
        except OSError:
            answered = False
    finally:
        if client is not None:
            client.close()
        engine.kill()
        engine.wait()
    time.sleep(0.1)
    sent = []
    for row in trace.read().splitlines():
        up, seq, urgent, ttl, data = json.loads(row)
        if not up:
            break
        sent.append((seq, bytes.fromhex(data), urgent))
    log_text = (WORK / "engine.log").read_text(errors="replace")
    return answered, sent, log_text.count("split cancel"), log_text[-200:]


def passes(sent: list, model: str, strip: bool) -> bool:
    look = Inspector(model, strip, min(seq for seq, _, _ in sent))
    return not any(look.feed(*segment) is True for segment in sent)


def client_hello(name: str, size: str) -> bytes:
    return bytes.fromhex(subprocess.check_output(["node", str(HERE / "hello.js"), name, size], text=True))


def whole_words(line: str, words: dict[str, tuple[bytes, bytes]], trace) -> list[str]:
    """Names whose marker word leaves the phone in one piece: no segment and no TLS record ends inside it."""
    return [name for name, (word, hello) in words.items()
            if any(word in data for _, data, _ in attempt(line, hello, trace)[1])]


def check(line: str, hellos: dict[str, bytes], trace) -> tuple[bool, str]:
    cells, good = [], True
    for size, hello in hellos.items():
        runs = [attempt(line, hello, trace) for _ in range(REPEATS)]
        if not all(sent for _, sent, _, _ in runs):
            return False, f"{size}: NO TRAFFIC {runs[0][3]!r}"
        ok = sum(answered for answered, _, _, _ in runs)
        marks = ["".join("1" if all(passes(sent, m, s) for _, sent, _, _ in runs) else "0")
                 for m, s in MODELS]
        cancelled = max(c for _, _, c, _ in runs)
        good = good and ok == REPEATS and "0" not in marks
        cells.append(f"{size}: server {ok}/{REPEATS} models {''.join(marks)} cancel {cancelled}")
    return good, " | ".join(cells)


def inside(lines: list[tuple[str, str]]) -> None:
    hellos = {size: client_hello("rr1.googlevideo.com", size) for size in ("small", "big")}
    words = {name: (word, client_hello(name, "big")) for name, word in WORDS.items()}
    good = 0
    with open(WORK / "trace.log", encoding="ascii") as trace:
        for name, line in lines:
            ok, text = check(line, hellos, trace)
            good += ok
            print(f"{'PASS' if ok else 'fail'} {name:<8} {line}\n       {text}\n"
                  f"       whole: {', '.join(whole_words(line, words, trace)) or 'none'}", flush=True)
    print(f"TOTAL {good}/{len(lines)} pass every model with both ClientHello sizes")


def main() -> None:
    if sys.argv[1:2] == ["--inside"]:
        return inside(json.loads(sys.argv[2]))
    lines = [(f"line-{i + 1}", line) for i, line in enumerate(sys.argv[1:])] or pool_lines()
    me = str(Path(__file__).resolve())
    with open(WORK / "trace.log", "wb") as trace:
        box = subprocess.Popen(["ip", "netns", "exec", "d", "python3", str(HERE / "dpi.py"), "trace"], stdout=trace)
    server = subprocess.Popen(["ip", "netns", "exec", "s", "python3", str(HERE / "server.py")])
    try:
        time.sleep(0.8)
        subprocess.run(["ip", "netns", "exec", "c", "python3", me, "--inside", json.dumps(lines)], check=True)
    finally:
        box.kill()
        server.kill()


if __name__ == "__main__":
    main()
