#!/usr/bin/env bash
# The strategy check of the app on Linux: Lab -> LabEngine (relay, ByeDPI copies) -> DPI model -> server.
# Without arguments: four checks with a known answer. With arguments: one check of the given strategy lines
# ("all": the standard list, about 5 minutes) through the DPI model $DPI (default "arrival strip").
# Usage: sudo -E ./lab_check.sh [all | '<strategy line>' ...]
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
WORK="${DPI_BENCH_DIR:-/tmp/dpi-bench}"
JAVA="${DPI_BENCH_JAVA:-/tmp/jdkdl/jdk4py_ex/jdk4py/java-runtime/bin/java}"
STDLIB="${DPI_BENCH_KOTLIN_STDLIB:-/tmp/ktdl/npmkc/package/lib/kotlin-stdlib.jar}"
OUT="$WORK/lab"
BOX=""

dpi() {
  [ -z "$BOX" ] || { kill -9 "$BOX"; wait "$BOX" 2>/dev/null || true; }
  ip netns exec d python3 "$HERE/dpi.py" "$@" >/dev/null &
  BOX=$!
  sleep 0.6
}
lab() { # strategy lines; none: the standard list
  RESULT=$(ip netns exec c "$JAVA" --enable-native-access=ALL-UNNAMED -Xmx96m -Djava.library.path="$WORK/jni" -cp "$WORK/product:$STDLIB" \
    ProductLabKt "$OUT" "$WORK/cert.pem" "$@" 2> "$WORK/lab.log") || { cat "$WORK/lab.log"; exit 1; }
  sed 's/^/  /' <<< "$RESULT"
}
expect() { # pattern
  grep -qE "$1" <<< "$RESULT" || { echo "FAILED: expected $1"; exit 1; }
}

rm -rf "$OUT"
mkdir -p "$OUT"
"$HERE/net.sh" up
trap 'kill -9 $(jobs -p) 2>/dev/null || true; wait 2>/dev/null || true; "$HERE/net.sh" down' EXIT
ip netns exec s python3 "$HERE/server.py" &
sleep 0.5

if [ $# -gt 0 ]; then
  read -ra model <<< "${DPI:-arrival strip}"
  dpi "${model[@]}"
  [ "$1" = all ] && lab || lab "$@"
  echo "journal: $OUT/connections.jsonl, results: $OUT/strategy-checks.json"
  exit 0
fi

echo "== the video is blocked: the check finds the video servers through a strategy that works, and the strategies that open them"
dpi arrival strip
lab "-s1000" "-o1 -r-6+se -s3+s" "-s1" "-r3+s -r-6+se"
expect '^fails .*-s1000'; expect '^works .*-o1 -r-6\+se'; expect '^fails .*-s1$'; expect '^works .*-r3\+s -r-6'; expect 'STATE done'
grep -q '"host":"rr1---bench.googlevideo.com".*"origin":"lab"' "$OUT/connections.jsonl" || { echo "FAILED: no video server in the journal"; exit 1; }
echo "== nobody can reach the service: nothing is said about the strategies"
rm -rf "$OUT"; mkdir -p "$OUT"
dpi reply
lab "-s1000" "-o1 -r-6+se -s3+s"
grep -qE '^(works|passed|fails)' <<< "$RESULT" && { echo "FAILED: a verdict without proof"; exit 1; }
echo "== and what was known before stays"
dpi arrival strip; lab "-s1000" "-o1 -r-6+se -s3+s"; expect '^works .*-o1'
dpi reply; lab "-s1000" "-o1 -r-6+se -s3+s"; expect '^works .*-o1'
echo "== no internet at all"
dpi ipdrop
lab "-o1 -r-6+se -s3+s"; expect 'STATE no-control'; expect '^works .*-o1'
echo "LAB CHECK OK"
