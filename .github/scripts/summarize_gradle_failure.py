#!/usr/bin/env python3
"""Surface bounded Gradle diagnostics as a check annotation when action logs are unavailable."""
from __future__ import annotations

import re
import sys
from pathlib import Path

PATTERN = re.compile(
    r"FAILURE:|What went wrong:|Execution failed for task|Lint found|\berror:|\be: |"
    r"\bFAILED\b|Could not resolve|Could not find|Manifest merger failed",
    re.IGNORECASE,
)
MAX_LINES = 10
MAX_CHARS = 3_500


def sanitize(value: str) -> str:
    value = re.sub(r"(https?://)[^\s/@]+:[^\s/@]+@", r"\1[REDACTED]@", value)
    value = re.sub(r"(?i)\b(password|token|secret)=\S+", r"\1=[REDACTED]", value)
    return value


def escape_command_data(value: str) -> str:
    return value.replace("%", "%25").replace("\r", "%0D").replace("\n", "%0A")


def main() -> int:
    path = Path(sys.argv[1])
    try:
        lines = path.read_text(encoding="utf-8", errors="replace").splitlines()
    except OSError as exc:
        lines = [f"Could not read Gradle log {path}: {exc}"]

    relevant = [sanitize(line.strip()) for line in lines if PATTERN.search(line)]
    if not relevant:
        relevant = [sanitize(line.strip()) for line in lines if line.strip()][-MAX_LINES:]
    diagnostic = " | ".join(relevant[-MAX_LINES:])[:MAX_CHARS]
    if not diagnostic:
        diagnostic = "Gradle failed without producing diagnostic output."
    print(f"::error title=Gradle build diagnostics::{escape_command_data(diagnostic)}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
