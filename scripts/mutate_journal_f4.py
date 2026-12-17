#!/usr/bin/env python3
"""F4 (CT-I06-1.7) mutation presets → generic engine scripts/mutate.py.

M1 no-delay / M2 window>2s / M3 terminal-no-prompt: each must be RED, restore GREEN.
"""
import pathlib
import subprocess
import sys

WS = pathlib.Path(__file__).resolve().parent.parent
JOURNAL = "app/src/main/kotlin/io/github/firstagentdev/byezapret/DpiTelemetryJournal.kt"

MUTS = [
    f"{JOURNAL}|||Lane.COALESCED -> scheduler.scheduleCoalesced(PERSIST_COALESCE_WINDOW_MS, persistTask)|||Lane.COALESCED -> scheduler.executePromptly(persistTask)",
    f"{JOURNAL}|||const val PERSIST_COALESCE_WINDOW_MS = 1_000L|||const val PERSIST_COALESCE_WINDOW_MS = 5_000L",
    f"{JOURNAL}|||event.type == TelemetryEventType.ENGINE_RUN_TERMINAL -> {{\n                    persistScheduled = true\n                    Lane.PROMPT\n                }}|||event.type == TelemetryEventType.ENGINE_RUN_TERMINAL -> {{\n                    persistScheduled = true\n                    Lane.COALESCED\n                }}",
]

args = [sys.executable, str(WS / "scripts/mutate.py"), "--cmd", "./scripts/run_local_journal_tests.sh"]
for m in MUTS:
    args += ["--mut", m]
sys.exit(subprocess.call(args, cwd=WS))
