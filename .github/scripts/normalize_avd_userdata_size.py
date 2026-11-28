#!/usr/bin/env python3
"""Remove conflicting userdata-size entries and enforce the runner's 4G AVD cap."""
from __future__ import annotations

import os
from pathlib import Path
import stat
import tempfile

KEY = "disk.dataPartition.size="
SIZE = "4G"
SINGLETON_KEYS = ("hw.ramSize=",)


def normalize_config(config_path: Path, size: str = SIZE) -> tuple[list[str], list[str]]:
    original_text = config_path.read_text(encoding="utf-8")
    lines = original_text.splitlines()
    before = [line for line in lines if line.startswith(KEY)]
    retained = [line for line in lines if not line.startswith(KEY)]
    after = retained + [f"{KEY}{size}"]
    # android-emulator-runner appends the selected ram-size to the template's
    # default hw.ramSize, leaving conflicting duplicate values. Preserve the
    # action's final value and remove earlier ones so the requested profile is
    # unambiguous before QEMU reads config.ini.
    for key in SINGLETON_KEYS:
        entries = [line for line in after if line.startswith(key)]
        if len(entries) > 1:
            chosen = entries[-1]
            after = [line for line in after if not line.startswith(key)] + [chosen]
    content = "\n".join(after) + "\n"

    mode = stat.S_IMODE(config_path.stat().st_mode)
    fd, temporary_name = tempfile.mkstemp(prefix="config.ini.", dir=config_path.parent, text=True)
    try:
        with os.fdopen(fd, "w", encoding="utf-8", newline="\n") as output:
            output.write(content)
        os.chmod(temporary_name, mode)
        Path(temporary_name).replace(config_path)
    except BaseException:
        try:
            os.unlink(temporary_name)
        except OSError:
            pass
        raise

    after_entries = [line for line in config_path.read_text(encoding="utf-8").splitlines() if line.startswith(KEY)]
    if after_entries != [f"{KEY}{size}"]:
        raise RuntimeError(f"AVD userdata size normalization failed: {after_entries}")
    return before, after_entries


def main() -> int:
    avd_home = Path(os.environ.get("ANDROID_AVD_HOME", Path.home() / ".android" / "avd"))
    configs = sorted(avd_home.glob("*.avd/config.ini"))
    if len(configs) != 1:
        raise SystemExit(f"Expected exactly one AVD config under {avd_home}, found {len(configs)}")

    config_path = configs[0]
    before_ram = [line for line in config_path.read_text(encoding="utf-8").splitlines()
                  if line.startswith("hw.ramSize=")]
    before, after = normalize_config(config_path)
    lines = config_path.read_text(encoding="utf-8").splitlines()
    after_ram = [line for line in lines if line.startswith("hw.ramSize=")]
    if len(after_ram) > 1:
        raise RuntimeError(f"AVD RAM normalization failed: {after_ram}")
    report = (
        f"AVD config normalized: {config_path}\n"
        f"Before disk.dataPartition.size entries: {', '.join(before) if before else '<none>'}\n"
        f"After disk.dataPartition.size entries: {', '.join(after)}\n"
        f"Before hw.ramSize entries: {', '.join(before_ram) if before_ram else '<none>'}\n"
        f"After hw.ramSize entries: {', '.join(after_ram) if after_ram else '<none>'}\n"
    )
    output_path = Path(os.environ.get("EMULATOR_DISK_CONFIG_DIAGNOSTICS_FILE", "artifacts/avd-disk-normalization.txt"))
    output_path.parent.mkdir(parents=True, exist_ok=True)
    output_path.write_text(report, encoding="utf-8")
    print(report, end="")
    print("::notice title=AVD userdata size normalized::" + report.replace("%", "%25").replace("\r", "%0D").replace("\n", "%0A"))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
