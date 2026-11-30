"""Host tests for Android/JUnit failure-message extraction across reporter formats."""
from __future__ import annotations

import importlib.util
from pathlib import Path
import sys
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[4]
SCRIPT = ROOT / ".github" / "scripts" / "android_test_results.py"
spec = importlib.util.spec_from_file_location("android_test_results", SCRIPT)
assert spec and spec.loader
results = importlib.util.module_from_spec(spec)
sys.modules[spec.name] = results
spec.loader.exec_module(results)


class AndroidTestResultMessageTest(unittest.TestCase):
    def test_message_attribute_is_used(self):
        node = ET.fromstring('<failure message="expected assertion"/>')
        self.assertEqual(results.failure_assertion_message(node), "expected assertion")

    def test_exception_header_in_body_is_unwrapped(self):
        expected = "Hostlist validation must reject unsupported entry: example.com/24"
        node = ET.fromstring(
            "<failure>\n"
            f"java.lang.AssertionError: {expected}\n"
            "    at dev.example.Test.method(Test.kt:42)\n"
            "</failure>"
        )
        self.assertEqual(results.failure_assertion_message(node), expected)

    def test_empty_attribute_and_leading_blank_lines_use_body(self):
        node = ET.fromstring(
            '<failure message="">\n\nAssertionError: expected outcome\n'
            "    at dev.example.Test.method(Test.kt:42)\n</failure>"
        )
        self.assertEqual(results.failure_assertion_message(node), "expected outcome")

    def test_unrelated_failure_is_not_rewritten_to_expected_message(self):
        node = ET.fromstring(
            '<failure message="unrelated assertion">java.lang.AssertionError: other failure</failure>'
        )
        self.assertEqual(results.failure_assertion_message(node), "unrelated assertion")


if __name__ == "__main__":
    unittest.main()
