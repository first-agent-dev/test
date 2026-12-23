#!/usr/bin/env bash
# The app's own code on Linux: app -> HEV -> EngineRelay (relay, journal, TCP_INFO reader) -> ByeDPI copies -> DPI model -> server.
# Checks what the journal says about every kind of blocking, which sites get the bypass, and switching without a restart. Usage: sudo ./product_check.sh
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
stop() {
  [ -z "$ENGINE" ] || { echo stop > "$WORK/switch"; wait "$ENGINE" || true; }
  ENGINE=""
}
engine() { # strategy line, selected domain
  stop
  ip netns exec c "$JAVA" --enable-native-access=ALL-UNNAMED -Xmx64m -Djava.library.path="$WORK/jni" -cp "$WORK/product:$STDLIB" \
    ProductRelayKt "$JOURNAL" "$1" "${2-googlevideo.com}" <> "$WORK/switch" >> "$WORK/product.log" 2>&1 &
  ENGINE=$!
  for _ in $(seq 60); do ip netns exec c python3 -c 'import socket; s = socket.create_connection(("127.0.0.1", 1080), 1); s.sendall(b"\5\1\0"); s.settimeout(1); assert s.recv(2) == b"\5\0"' 2>/dev/null && break; sleep 0.1; done
}
switch() { # strategy id and line; waits for the answer
  local before; before=$(grep -c '^SWITCH' "$WORK/product.log" || true)
  echo "$1" > "$WORK/switch"
  for _ in $(seq 40); do [ "$(grep -c '^SWITCH' "$WORK/product.log")" -gt "$before" ] && return; sleep 0.05; done
  echo "FAILED: no answer to the switch"; exit 1
}
expect() { # pattern, text
  sed 's/^/  /' <<< "$2"
  grep -qE "$1" <<< "$2" || { echo "FAILED: expected $1"; exit 1; }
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

rm -rf "$JOURNAL" "$WORK/product.log" "$WORK/switch"
mkfifo "$WORK/switch"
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
echo "== QUIC of a chosen service is closed, of another site it passes"
UDP=$(app udp udp.googlevideo.com voice.example.com); expect 'udp.googlevideo.com: 0/50' "$UDP"; expect 'voice.example.com: 50/50' "$UDP"
dpi freeze; scenario "stream freezes after 25 packets: ok, record" '"outcome":"ok".*"stall":"record"' get rr14.googlevideo.com
dpi reply; scenario "server replies are dropped: silent" '"outcome":"silent"' get rr15.googlevideo.com
dpi ipdrop; scenario "address blocked: no-tcp" '"outcome":"no-tcp"' get rr16.googlevideo.com
engine "-s1000"
dpi arrival strip; scenario "strategy does not work: hello-lost" '"outcome":"hello-lost"' get rr13.googlevideo.com

echo "== a hung connection is freed by the switch, the next one works"
app get rr20.googlevideo.com > "$WORK/hung" & HUNG=$!
sleep 2.5
switch "good $GOOD"
wait "$HUNG"; expect '0 bytes [2-3]\.' "$(cat "$WORK/hung")"
scenario "after the switch: ok" '"strategy":"good".*"outcome":"ok"' get rr20.googlevideo.com
check '"strategy":"bench".*"outcome":"hello-lost".*"end":"stopped"' "$(grep rr20 "$JOURNAL/connections.jsonl" | head -1)"

echo "== only the selected site gets the bypass"
expect ' OK ' "$(app get rr21.googlevideo.com)"
expect '0 bytes' "$(app get www.youtube.com)" # blocked, and not selected here
scenario "only the address is known, the site is in the ClientHello: ok" '"host":"rr22.googlevideo.com".*"strategy":"good".*"outcome":"ok"' ip rr22.googlevideo.com

echo "== 40 switches do not disturb a download from another site"
app hold example.com > "$WORK/hold" & HOLD=$!
sleep 1
for i in $(seq 40); do switch "s$i $GOOD -a$((i % 9 + 1))"; done
wait "$HOLD"; expect ' OK ' "$(cat "$WORK/hold")"
expect '^SWITCH s40 true .* [0-9]{1,2} descriptors' "$(tail -1 "$WORK/product.log")"
echo "== a strategy that does not start changes nothing"
switch "broken --no-such-option"
expect '^SWITCH broken false' "$(tail -1 "$WORK/product.log")"
scenario "the previous strategy goes on: ok" '"strategy":"s40".*"outcome":"ok"' get rr19.googlevideo.com

engine "$GOOD" ""
echo "== nothing is selected: every site gets the bypass"
expect ' OK ' "$(app get www.youtube.com)"
engine "$GOOD"
app udp udp.googlevideo.com voice.example.com
stop
echo "== records written when the relay closed"
grep -h '"other"' "$JOURNAL/connections.jsonl" | sed 's/^/  JOURNAL /'
check '"connections":1,.*"up":60000,.*"quic_closed":1' "$(grep '"other"' "$JOURNAL/connections.jsonl" | tail -1)"
if grep -q '"proto":"udp"' "$JOURNAL/connections.jsonl"; then echo "FAILED: closed QUIC has a record of its own"; exit 1; fi
if grep -q voice.example.com "$JOURNAL/connections.jsonl"; then echo "FAILED: the name of another site is in the journal"; exit 1; fi
echo "== engine log"; cat "$WORK/product.log"
grep -q "^EXIT java" "$WORK/product.log" && { echo "FAILED: an engine ended by itself"; exit 1; }
echo "PRODUCT CHECK OK"
