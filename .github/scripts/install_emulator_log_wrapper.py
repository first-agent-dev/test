#!/usr/bin/env python3
"""Install a job-local emulator shim that preserves QEMU stdout/stderr for failure triage."""
from __future__ import annotations

import os
import shlex
import shutil
from pathlib import Path


def install_wrapper(android_home: Path, workspace: Path) -> Path:
    emulator = android_home / "emulator" / "emulator"
    original = android_home / "emulator" / "emulator.original"
    if not emulator.is_file():
        raise FileNotFoundError(f"Android emulator binary is not installed: {emulator}")
    if original.exists():
        raise FileExistsError(f"Refusing to overwrite existing emulator backup: {original}")

    shutil.copy2(emulator, original)
    emulator.chmod(0o755)
    wrapper = f"""#!/usr/bin/env bash
set -u
log_file={shlex.quote(str(workspace / 'artifacts' / 'emulator-process.log'))}
mkdir -p "$(dirname "$log_file")"
{{
  printf '\\n[emulator invocation]'
  printf ' %q' "$@"
  printf '\\n'
}} >> "$log_file"
exec -a "$ANDROID_HOME/emulator/emulator" {shlex.quote(str(original))} "$@" >> "$log_file" 2>&1
"""
    emulator.write_text(wrapper, encoding="utf-8")
    emulator.chmod(0o755)
    return emulator


def main() -> int:
    android_home = Path(os.environ.get("ANDROID_HOME", "/usr/local/lib/android/sdk"))
    workspace = Path(os.environ.get("GITHUB_WORKSPACE", Path.cwd()))
    path = install_wrapper(android_home, workspace)
    print(f"Installed QEMU output capture shim at {path}")
    print("::notice title=Emulator boot diagnostics::QEMU stdout/stderr will be retained in emulator-process.log")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
