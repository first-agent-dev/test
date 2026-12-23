#!/usr/bin/env bash
# App -> HEV -> relay -> three unpatched engine copies -> DPI model -> server. Usage: sudo ./relay_check.sh
# "RELAY" lines are what the relay journal sees, "ENGINE" lines are kernel TCP state read inside the engine process.
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
WORK="${DPI_BENCH_DIR:-/tmp/dpi-bench}"
JAVA="${DPI_BENCH_JAVA:-/tmp/jdkdl/jdk4py_ex/jdk4py/java-runtime/bin/java}"
STDLIB="${DPI_BENCH_KOTLIN_STDLIB:-/tmp/ktdl/npmkc/package/lib/kotlin-stdlib.jar}"
BOX=""

dpi() {
  [ -z "$BOX" ] || { kill -9 "$BOX"; wait "$BOX" 2>/dev/null || true; }
  ip netns exec d python3 "$HERE/dpi.py" "$@" >/dev/null &
  BOX=$!
  sleep 0.6
}
app() { ip netns exec c setpriv --reuid 2000 --clear-groups python3 - "$@" < "$HERE/app.py"; } # stdin: uid 2000 may not read the repo
scenario() {
  local title="$1"; shift
  echo "== $title"
  local r e
  r=$(wc -l < "$WORK/relay.log"); e=$(wc -l < "$WORK/host.log")
  app "$@"
  sleep 0.5
  tail -n +$((r + 1)) "$WORK/relay.log" | tr -d '\0' | sed 's/^/  RELAY /'
  # last known state of every outgoing socket (sampled every 200 ms, short flows are missed)
  tail -n +$((e + 1)) "$WORK/host.log" | awk '/^TCP/ {last[$2 $3] = $0} END {for (k in last) print "  ENGINE " last[k]}' | sort
}

"$HERE/net.sh" up
trap 'kill -9 $(jobs -p) 2>/dev/null || true; wait 2>/dev/null || true; "$HERE/net.sh" down' EXIT
ip netns exec s python3 "$HERE/server.py" &
ip netns exec c "$WORK/engine-host" serve "$WORK" 1090 "" "-s1+s" "-d1" "-o1 -r-6+se -s3+s" > "$WORK/host.log" 2>&1 &
ip netns exec c "$JAVA" -Xmx64m -cp "$WORK/relay:$STDLIB" RelayKt 1080 1090 3 > "$WORK/relay.log" 2>&1 &

# The HEV config is taken from the app source, so the bench runs what the phone runs.
python3 - "$HERE/../../app/src/main/kotlin/io/github/firstagentdev/byezapret/HevVpnConfig.kt" > "$WORK/hev.yml" <<'P'
import re, sys, textwrap
source = open(sys.argv[1], encoding="utf-8").read()
values = dict(re.findall(r'const val (\w+) = "?([^"\n]+)"?', source))
text = source[source.index('"""') + 3:source.rindex('"""')]
text = textwrap.dedent(re.sub(r"\$(\w+)", lambda m: values[m.group(1)], text))
print(text.replace("tunnel:\n", "tunnel:\n  name: tun0\n", 1))
P
ip netns exec c "$WORK/hevrun" "$WORK/hev.yml" > "$WORK/hev.log" 2>&1 &
for _ in $(seq 60); do grep -q READY "$WORK/relay.log" && grep -q READY "$WORK/host.log" && break; sleep 0.1; done
sleep 0.5
ip -n c link set tun0 up
ip -n c route add default dev tun0 table 200
ip -n c rule add uidrange 2000-2000 lookup 200

dpi arrival strip; scenario "DPI by server name, first contact" get rr11.googlevideo.com rr12.googlevideo.com
scenario "winner is remembered" get rr13.googlevideo.com
scenario "healthy connection stays idle for 6 s" idle rr17.googlevideo.com
dpi freeze; scenario "stream freezes after 25 packets" get rr14.googlevideo.com
dpi reply; scenario "server replies are dropped" get rr15.googlevideo.com
dpi ipdrop; scenario "address blocked" get rr16.googlevideo.com
dpi arrival strip; scenario "QUIC for a chosen service, UDP for another" udp udp.googlevideo.com voice.example.com
