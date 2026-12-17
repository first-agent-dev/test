#!/usr/bin/env bash
# Локальный прогон DpiTelemetryJournalTest (JVM, без gradle): subset-компиляция + TestRunner.
# Предусловие: scripts/setup_local_jvm_env.sh уже выполнялся (тулчейн в /tmp).
set -euo pipefail
WS="$(cd "$(dirname "$0")/.." && pwd)"
if [ ! -x /tmp/ktdl/npmkc/package/bin/kotlinc-jvm ] || [ ! -d /tmp/f4stubs/classes ]; then
  echo "TOOLCHAIN MISSING — run ./scripts/restore.sh first (it rebuilds /tmp env)."
  exit 2
fi
export JAVA_HOME=/tmp/jdkdl/jdk4py_ex/jdk4py/java-runtime
export PATH="$JAVA_HOME/bin:$PATH"
KC=/tmp/ktdl/npmkc/package/bin/kotlinc-jvm
STDLIB=/tmp/ktdl/npmkc/package/lib/kotlin-stdlib.jar
STUBS=/tmp/f4stubs/classes
OUT=/tmp/f4stubs/out
M=app/src/main/kotlin/io/github/firstagentdev/byezapret
T=app/src/test/kotlin/dev/firstagent/androidbypass/acceptance

# TelemetrySink.kt без TelemetryRuntimePort (тяжёлые типы EngineAttribution/TunnelEpoch
# не входят в subset журнала); guard: фильтр обязан сработать, иначе — ошибка.
mkdir -p "$OUT"
awk '/^internal interface TelemetryRuntimePort \{$/{skip=1;next} skip&&/^\}$/{skip=0;next} !skip' \
  "$WS/$M/TelemetrySink.kt" > "$OUT/TelemetrySink.filtered.kt"
grep -q 'TelemetryRuntimePort\|EngineAttribution' "$OUT/TelemetrySink.filtered.kt" \
  && { echo "FILTER FAILED: heavy refs survived"; exit 1; } || true

rm -rf "$OUT/classes" && mkdir -p "$OUT/classes"
"$KC" -nowarn -cp "$STUBS" -d "$OUT/classes" \
  "$WS/$M/DpiTelemetryJournal.kt" \
  "$WS/$M/TelemetryEvent.kt" \
  "$OUT/TelemetrySink.filtered.kt" \
  "$WS/$M/UserStrategyListStore.kt" \
  "$WS/$M/StrategyPool.kt" \
  "$WS/$M/RxZeroWindowDetector.kt" \
  "$WS/$M/HevTelemetrySampler.kt" \
  "$WS/$M/DiagnosticReportExporter.kt" \
  "$WS/$T/DpiTelemetryJournalTest.kt" \
  "$WS/$T/RxZeroWindowDetectorTest.kt" \
  "$WS/$T/DiagnosticReportExporterTest.kt" \
  "$WS/scripts/local_jvm/stubs/TestRunner.kt"

CLS=dev.firstagent.androidbypass.acceptance.DpiTelemetryJournalTest
RXCLS=dev.firstagent.androidbypass.acceptance.RxZeroWindowDetectorTest
EXCLS=dev.firstagent.androidbypass.acceptance.DiagnosticReportExporterTest
java -cp "$OUT/classes:$STUBS:$STDLIB" dev.firstagent.androidbypass.acceptance.TestRunnerKt \
  "$CLS#enforcesBoundedAsyncRetentionSelfContainedSummariesAndDegradedWrites" \
  "$CLS#coalescesPersistsIntoTheWindowAndFlushesTerminalRowsPromptly" \
  "$RXCLS#requiresThreeIntervalsAndSeparatesIdleSilenceFromTxWithoutRx" \
  "$EXCLS#projectsOnlyAllowlistedAliasesWithinClipboardAndFileBudgets"
