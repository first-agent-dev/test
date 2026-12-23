#!/usr/bin/env bash
# The app's own code on Linux: app -> HEV -> EngineRelay (relay, journal, TCP_INFO reader) -> ByeDPI -> DPI model -> server.
# Checks what the journal says about every kind of blocking. Usage: sudo ./product_check.sh
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
WORK="${DPI_BENCH_DIR:-/tmp/dpi-bench}"
JAVA="${DPI_BENCH_JAVA:-/tmp/jdkdl/jdk4py_ex/jdk4py/java-runtime/bin/java}"
STDLIB="${DPI_BENCH_KOTLIN_STDLIB:-/tmp/ktdl/npmkc/package/lib/kotlin-stdlib.jar}"
JOURNAL="$WORK/journal"
GOOD="-o1 -r-6+se -s3+s"
BOX="" ENGINE=""

dpi() {
  [ -z "$BOX" ] || { kill -9 "$BOX"; wait "$BOX" 2>/dev/null || true; }
  ip netns exec d python3 "$HERE/dpi.py" "$@" >/dev/null &
  BOX=$!
  sleep 0.6
}
engine() { # strategy line
  if [ -n "$ENGINE" ]; then kill "$ENGINE"; wait "$ENGINE" 2>/dev/null || true; fi
  ip netns exec c "$JAVA" --enable-native-access=ALL-UNNAMED -Xmx64m -Djava.library.path="$WORK/jni" -cp "$WORK/product:$STDLIB" \
    ProductRelayKt "$JOURNAL" "$1" >> "$WORK/product.log" 2>&1 &
  ENGINE=$!
  for _ in $(seq 60); do ip netns exec c python3 -c 'import socket; s = socket.create_connection(("127.0.0.1", 1080), 1); s.sendall(b"\5\1\0"); s.settimeout(1); assert s.recv(2) == b"\5\0"' 2>/dev/null && break; sleep 0.1; done
}
app() { ip netns exec c setpriv --reuid 2000 --clear-groups python3 - "$@" < "$HERE/app.py"; } # stdin: uid 2000 may not read the repo
scenario() { # title, pattern every new journal line must match ("" - only show them), app command
  local title="$1" expected="$2" before records; shift 2
  echo "== $title"
  before=$(wc -l < "$JOURNAL/connections.jsonl")
  app "$@"
  sleep 0.7
  records=$(tail -n +$((before + 1)) "$JOURNAL/connections.jsonl" | grep -v '"other"' || true)
  [ -z "$records" ] || sed 's/^/  JOURNAL /' <<< "$records"
  [ -z "$expected" ] || check "$expected" "$records"
}
check() { # pattern, journal lines
  if [ -z "$2" ] || grep -qvE "$1" <<< "$2"; then echo "FAILED: expected $1"; exit 1; fi
}

rm -rf "$JOURNAL" "$WORK/product.log"
mkdir -p "$JOURNAL"
touch "$JOURNAL/connections.jsonl"
"$HERE/net.sh" up
trap 'kill -9 $(jobs -p) 2>/dev/null || true; wait 2>/dev/null || true; "$HERE/net.sh" down' EXIT
ip netns exec s python3 "$HERE/server.py" &
engine "$GOOD"
"$HERE/hev_config.py" > "$WORK/hev.yml"
ip netns exec c "$WORK/hevrun" "$WORK/hev.yml" > "$WORK/hev.log" 2>&1 &
sleep 0.5
ip -n c link set tun0 up
ip -n c route add default dev tun0 table 200
ip -n c rule add uidrange 2000-2000 lookup 200

dpi arrival strip; scenario "strategy works: ok" '"outcome":"ok"' get rr11.googlevideo.com rr12.googlevideo.com
scenario "healthy connection is silent for 6 s: ok, idle" '"outcome":"ok".*"stall":"idle"' idle rr17.googlevideo.com
scenario "UDP of a chosen service and of another one: unknown, counted" '' udp udp.googlevideo.com voice.example.com
dpi freeze; scenario "stream freezes after 25 packets: ok, record" '"outcome":"ok".*"stall":"record"' get rr14.googlevideo.com
dpi reply; scenario "server replies are dropped: silent" '"outcome":"silent"' get rr15.googlevideo.com
dpi ipdrop; scenario "address blocked: no-tcp" '"outcome":"no-tcp"' get rr16.googlevideo.com
engine "-s1000"
dpi arrival strip; scenario "strategy does not work: hello-lost" '"outcome":"hello-lost"' get rr13.googlevideo.com
engine "$GOOD -H :googlevideo.com"
dpi arrival strip; scenario "strategy with a domain list: ok" '"outcome":"ok"' get rr18.googlevideo.com
dpi ipdrop; scenario "domain list, address blocked: no-tcp" '"outcome":"no-tcp"' get rr19.googlevideo.com
kill "$ENGINE"; wait "$ENGINE" 2>/dev/null || true; ENGINE=""
echo "== records written when the relay closed"
grep -hE '"other"|"proto":"udp"' "$JOURNAL/connections.jsonl" | sed 's/^/  JOURNAL /'
check '"service":"youtube".*"outcome":"unknown"' "$(grep '"proto":"udp"' "$JOURNAL/connections.jsonl")"
check '"connections":1,' "$(grep '"other"' "$JOURNAL/connections.jsonl")"
if grep -q voice.example.com "$JOURNAL/connections.jsonl"; then echo "FAILED: the name of another site is in the journal"; exit 1; fi
echo "== engine log"; cat "$WORK/product.log"
echo "PRODUCT CHECK OK"
