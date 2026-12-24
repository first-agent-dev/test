#!/usr/bin/env bash
# Builds the vendored, unpatched engine and HEV for Linux, plus the relay prototype. Output: $DPI_BENCH_DIR.
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
WORK="${DPI_BENCH_DIR:-/tmp/dpi-bench}"
ENGINE="$ROOT/app/src/main/cpp/byedpi"
HEV="$ROOT/app/src/main/cpp/hev"
mkdir -p "$WORK/hev"

FLAGS="-O2 -w -std=gnu11 -D_DEFAULT_SOURCE -DFAKE_SUPPORT -I$ENGINE"
gcc $FLAGS "$ENGINE"/*.c -o "$WORK/ciadpi"
# One library copy = one engine with its own global state, as planned for Android.
for i in 0 1 2 3; do
  gcc $FLAGS -DANDROID_APP -I"$HERE/native/stub" -shared -fPIC "$ENGINE"/*.c -o "$WORK/libbyedpi$i.so"
done
gcc -O2 -Wall -Wextra "$HERE/native/host.c" -o "$WORK/engine-host" -ldl -lpthread
echo "ENGINE OK"

INC=""
for d in src src/misc src/core/include src/core/src third-part/yaml/include third-part/yaml/src \
  third-part/lwip/src/include third-part/lwip/src/ports/include third-part/hev-task-system/include \
  third-part/hev-task-system/src; do INC="$INC -I$HEV/$d"; done
# Stack overflow detection is left out: it does not compile with glibc.
DEFS="-DENABLE_LIBRARY -DENABLE_IO_SPLICE_SYSCALL -DCONFIG_STACK_BACKEND=STACK_MMAP -DCONFIG_MEMALLOC_SLICE_ALIGN=16
 -DCONFIG_MEMALLOC_SLICE_MAX_SIZE=4096 -DCONFIG_MEMALLOC_SLICE_MAX_COUNT=1000 -DCONFIG_SCHED_CLOCK=CLOCK_NONE
 -DCONFIG_SCHED_IO_POLL_INTERVAL=50000 -DFD_SET_DEFINED -DSOCKLEN_T_DEFINED -DYAML_VERSION_MAJOR=0
 -DYAML_VERSION_MINOR=2 -DYAML_VERSION_PATCH=5 -DYAML_VERSION_STRING=\"0.2.5\" -DCOMMIT_ID=\"bench\""
export HEV_CC="gcc -O2 -w -D_GNU_SOURCE $DEFS $INC" HEV_OUT="$WORK/hev"
rm -f "$WORK/hev"/*.o
find "$HEV/src" "$HEV/third-part" \( -name '*.c' -o -name '*.S' \) ! -name hev-jni.c ! -name hev-task-stack-detector.c |
  xargs -P8 -I{} sh -c 'f="{}"; $HEV_CC -c "$f" -o "$HEV_OUT/$(echo "$f" | tr / _).o"'
gcc -O2 -w -I"$HEV/src" "$HERE/native/hev_main.c" "$WORK/hev"/*.o -Wl,--allow-multiple-definition -lpthread -o "$WORK/hevrun"
echo "HEV OK"

bash "$ROOT/scripts/_setup_local_jvm_env.sh" >/dev/null
export JAVA_HOME=/tmp/jdkdl/jdk4py_ex/jdk4py/java-runtime
/tmp/ktdl/npmkc/package/bin/kotlinc-jvm -nowarn -d "$WORK/relay" "$HERE/relay/Relay.kt"
echo "RELAY OK"

# The app's own relay, journal and JNI wrapper. jni.h comes from OpenJDK and is not committed.
JNI="$WORK/jni"
mkdir -p "$JNI"
for f in share/native/include/jni.h unix/native/include/jni_md.h; do
  [ -s "$JNI/${f##*/}" ] || curl -fsSL "https://api.github.com/repos/openjdk/jdk21u/contents/src/java.base/$f" \
    -H "Accept: application/vnd.github.raw" -o "$JNI/${f##*/}"
done
gcc $FLAGS -DANDROID_APP -I"$HERE/native/stub" -I"$JNI" -shared -fPIC \
  "$ENGINE"/*.c "$ENGINE/../byedpi_jni.c" "$ENGINE/../engine_copies.c" "$ENGINE/../tcp_sockets.c" \
  -o "$JNI/libbyedpi.so" -Wl,-rpath,'$ORIGIN' -ldl -lpthread
for i in 0 1 2 3 4 5; do
  gcc $FLAGS -DANDROID_APP -I"$HERE/native/stub" -shared -fPIC -Wl,-Bsymbolic -Wl,-soname,"libbyedpi_c$i.so" \
    "$ENGINE"/*.c -o "$JNI/libbyedpi_c$i.so"
done
APP="$ROOT/app/src/main/kotlin/io/github/firstagentdev/byezapret"
/tmp/ktdl/npmkc/package/bin/kotlinc-jvm -nowarn -d "$WORK/product" "$HERE"/product/*.kt \
  "$APP"/{Lab,LabEngine,LabHello,CheckRun,CheckTargets,StrategyChecks,StrategyPool,EngineRelay,EnginePorts,NativeEngineCopy,Relay,RelayWire,RelayTcpLink,RelayUdpLink,ConnectionRecord,ConnectionJournal,StallDetector,TcpState,ServiceHealth,ServiceHosts,ByedpiNativeBridge,EngineDefaults,DomainSetStore,ByedpiHostlist,ByedpiCliImporter}.kt \
  "$ROOT/scripts/local_jvm/stubs/org/json/JSON.kt"
echo "PRODUCT RELAY OK"
