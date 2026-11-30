"""Small helpers for interpreting Android JUnit XML result nodes."""
from __future__ import annotations

import xml.etree.ElementTree as ET


_ASSERTION_PREFIXES = (
    "java.lang.AssertionError:",
    "junit.framework.AssertionFailedError:",
    "AssertionError:",
    "AssertionFailedError:",
)


def failure_assertion_message(node: ET.Element) -> str:
    """Return the assertion message from common Android/JUnit XML encodings.

    Gradle/JUnit reporters differ: some put the message in the XML ``message``
    attribute, while others leave that attribute empty and put a Java exception
    header in the element body. The body can also begin with blank lines and a
    stack trace. Normalize only the exception wrapper and surrounding whitespace;
    the assertion text itself is preserved for exact mutation-oracle matching.
    """
    raw = node.attrib.get("message", "").strip()
    if not raw:
        raw = next((line.strip() for line in (node.text or "").splitlines() if line.strip()), "")

    for prefix in _ASSERTION_PREFIXES:
        if raw.startswith(prefix):
            raw = raw[len(prefix):].strip()
            break
    return raw
