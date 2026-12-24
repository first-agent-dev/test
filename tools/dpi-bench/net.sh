#!/usr/bin/env bash
# Bench network in namespaces. Client - r1 - r2 - [DPI box d] - r3 - r4 - r5 - r6 - server (7 hops).
# Usage: sudo ./net.sh up | down
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
WORK="${DPI_BENCH_DIR:-/tmp/dpi-bench}"
NODES="c r1 r2 d r3 r4 r5 r6 s"

down() {
  for n in $NODES; do
    for p in $(ip netns pids "$n" 2>/dev/null || true); do kill -9 "$p" 2>/dev/null || true; done
    ip netns del "$n" 2>/dev/null || true
  done
  rm -rf /etc/netns/c
}

link() { # ns1 dev1 ns2 dev2
  ip link add "$2" netns "$1" type veth peer name "$4" netns "$3"
  ip -n "$1" link set "$2" up
  ip -n "$3" link set "$4" up
}

up() {
  down
  for n in $NODES; do ip netns add "$n"; ip -n "$n" link set lo up; done
  link c e0 r1 w; link r1 e r2 w; link r2 e d da; link d db r3 w
  link r3 e r4 w; link r4 e r5 w; link r5 e r6 w; link r6 e s w

  ip -n c addr add 10.0.1.2/24 dev e0
  ip -n r1 addr add 10.0.1.1/24 dev w
  for i in 1 2 3 4 5; do # the DPI box is a bridge, so r2-r3 is one subnet
    ip -n "r$i" addr add "10.0.$((i + 1)).1/24" dev e
    ip -n "r$((i + 1))" addr add "10.0.$((i + 1)).2/24" dev w
  done
  ip -n r6 addr add 10.0.7.1/24 dev e
  # .2 = default server, .11-.22 = "googlevideo caches", .53 = DNS
  for a in 2 11 12 13 14 15 16 17 18 19 20 21 22 53; do ip -n s addr add "10.0.7.$a/24" dev w; done

  for i in 1 2 3 4 5 6; do ip netns exec "r$i" sysctl -qw net.ipv4.ip_forward=1; done
  ip -n c route add default via 10.0.1.1
  ip -n s route add default via 10.0.7.1
  for i in 1 2 3 4 5; do ip -n "r$i" route add default via "10.0.$((i + 1)).2"; done
  for i in 2 3 4 5 6; do
    for net in $(seq 1 $((i - 1))); do ip -n "r$i" route add "10.0.$net.0/24" via "10.0.$i.1"; done
  done
  # Without this the kernel hands over merged 64 KB segments and the DPI model sees unreal packets.
  for n in $NODES; do
    for dev in $(ip -n "$n" -o link | awk -F': ' '{print $2}' | cut -d@ -f1 | grep -v '^lo$'); do
      ip netns exec "$n" python3 "$HERE/offload_off.py" "$dev"
    done
  done

  mkdir -p /etc/netns/c "$WORK"
  echo "nameserver 10.0.7.53" > /etc/netns/c/resolv.conf
  # Test key: made here and never committed.
  openssl x509 -in "$WORK/cert.pem" -noout -checkhost redirector.googlevideo.com 2>/dev/null | grep -q "does match" || openssl req -x509 -newkey rsa:2048 -nodes -days 30 -subj /CN=bench \
    -addext subjectAltName=DNS:redirector.googlevideo.com \
    -keyout "$WORK/key.pem" -out "$WORK/cert.pem" 2>/dev/null
}

case "${1:-}" in
  up) up; echo "NET UP" ;;
  down) down; echo "NET DOWN" ;;
  *) echo "usage: $0 up|down" >&2; exit 2 ;;
esac
