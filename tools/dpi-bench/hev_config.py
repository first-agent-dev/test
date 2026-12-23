#!/usr/bin/env python3
"""Prints the app's HEV config from HevVpnConfig.kt, so the bench runs what the phone runs."""
import re
import textwrap
from pathlib import Path

SOURCE = Path(__file__).resolve().parents[2] / "app/src/main/kotlin/io/github/firstagentdev/byezapret/HevVpnConfig.kt"

source = SOURCE.read_text(encoding="utf-8")
values = dict(re.findall(r'const val (\w+) = "?([^"\n]+)"?', source))
text = source[source.index('"""') + 3:source.rindex('"""')]
text = textwrap.dedent(re.sub(r"\$(\w+)", lambda match: values[match.group(1)], text))
print(text.replace("tunnel:\n", "tunnel:\n  name: tun0\n", 1))
