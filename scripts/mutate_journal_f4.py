#!/usr/bin/env python3
"""F4 mutation checks (CT-I06-1.7): каждая мутация обязана дать RED, откат → GREEN.

M1 нет coalesce-задержки   -> executePromptly в coalesced-ветке
M2 окно > 2s              -> PERSIST_COALESCE_WINDOW_MS = 5000
M3 терминал без flush     -> ветка ENGINE_RUN_TERMINAL убрана
"""
import pathlib, re, subprocess, sys

WS = pathlib.Path(__file__).resolve().parent.parent
JOURNAL = WS / "app/src/main/kotlin/io/github/firstagentdev/byezapret/DpiTelemetryJournal.kt"
RUN = [str(WS / "scripts/run_local_journal_tests.sh")]

MUTATIONS = [
    ("M1 no-delay", 
     "Lane.COALESCED -> scheduler.scheduleCoalesced(PERSIST_COALESCE_WINDOW_MS, persistTask)",
     "Lane.COALESCED -> scheduler.executePromptly(persistTask)"),
    ("M2 window>2s",
     "const val PERSIST_COALESCE_WINDOW_MS = 1_000L",
     "const val PERSIST_COALESCE_WINDOW_MS = 5_000L"),
    ("M3 terminal-no-prompt",
     "event.type == TelemetryEventType.ENGINE_RUN_TERMINAL -> {\n                    persistScheduled = true\n                    Lane.PROMPT\n                }",
     "event.type == TelemetryEventType.ENGINE_RUN_TERMINAL -> {\n                    persistScheduled = true\n                    Lane.COALESCED\n                }"),
]

def run_tests() -> bool:
    r = subprocess.run(RUN, cwd=WS, capture_output=True, text=True)
    return r.returncode == 0

original = JOURNAL.read_text()
failed = []
try:
    for name, old, new in MUTATIONS:
        assert old in original, f"anchor lost: {name}"
        assert original.count(old) == 1, f"anchor ambiguous: {name}"
        JOURNAL.write_text(original.replace(old, new, 1))
        green = run_tests()
        JOURNAL.write_text(original)
        if green:
            failed.append(name)
            print(f"{name}: MUTATION SURVIVED (tests stayed green) — RED required")
        else:
            print(f"{name}: RED as required")
finally:
    JOURNAL.write_text(original)

if not run_tests():
    print("RESTORE FAILED: tests red after restore")
    sys.exit(1)
print("RESTORE GREEN")
sys.exit(1 if failed else 0)
