"""F2 (rc2..rc10 review): the proxy secret must not leave the phone in a backup or a D2D transfer.

`allowBackup=false` stops cloud backup, but since API 31 a *device-to-device* transfer is governed by
`android:dataExtractionRules`, and without that attribute the platform's default is "transfer
everything" - which includes the preferences holding the secret and the config's backup copy. The copy
itself used to live in `filesDir`; it now lives in `noBackupFilesDir`.
"""
from __future__ import annotations

import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[4]
MAIN = ROOT / "app" / "src" / "main"
MANIFEST = MAIN / "AndroidManifest.xml"
ANDROID = "{http://schemas.android.com/apk/res/android}"

# Every place the platform copies data from. An exclusion for one of them is not an exclusion.
DOMAINS = ("root", "file", "database", "sharedpref", "external")


def _manifest_application() -> ET.Element:
    tree = ET.parse(MANIFEST)
    application = tree.getroot().find("application")
    assert application is not None, "the manifest has an <application> element"
    return application


class SecretContainerRulesTest(unittest.TestCase):
    def test_cloud_and_d2d_rules_are_declared(self) -> None:
        application = _manifest_application()
        self.assertEqual("false", application.get(ANDROID + "allowBackup"))
        self.assertEqual("@xml/data_extraction_rules", application.get(ANDROID + "dataExtractionRules"))
        self.assertEqual("@xml/backup_rules", application.get(ANDROID + "fullBackupContent"))

    def test_the_referenced_rule_files_exist(self) -> None:
        for name in ("data_extraction_rules.xml", "backup_rules.xml"):
            self.assertTrue((MAIN / "res" / "xml" / name).is_file(), f"{name} is missing")

    def test_device_transfer_excludes_every_domain(self) -> None:
        rules = ET.parse(MAIN / "res" / "xml" / "data_extraction_rules.xml").getroot()
        self.assertEqual("data-extraction-rules", rules.tag)
        transfer = rules.find("device-transfer")
        self.assertIsNotNone(transfer, "a D2D section is the whole point: API 31+ ignores allowBackup for it")
        assert transfer is not None
        excluded = {element.get("domain") for element in transfer.findall("exclude") if element.get("path") == "."}
        for domain in DOMAINS:
            self.assertIn(domain, excluded, f"device transfer would still carry domain={domain}")

    def test_cloud_backup_and_legacy_backup_exclude_every_domain(self) -> None:
        cloud = ET.parse(MAIN / "res" / "xml" / "data_extraction_rules.xml").getroot().find("cloud-backup")
        self.assertIsNotNone(cloud)
        assert cloud is not None
        for domain in DOMAINS:
            self.assertIn(
                domain,
                {element.get("domain") for element in cloud.findall("exclude")},
                f"cloud backup would still carry domain={domain}",
            )

        legacy = ET.parse(MAIN / "res" / "xml" / "backup_rules.xml").getroot()
        self.assertEqual("full-backup-content", legacy.tag)
        for domain in DOMAINS:
            self.assertIn(
                domain,
                {element.get("domain") for element in legacy.findall("exclude")},
                f"a backup on API 29-30 would still carry domain={domain}",
            )

    def test_the_config_lives_in_one_no_backup_container(self) -> None:
        """rc13 (SSOT): the secret has one container, and it is not a backup-covered directory.

        rc12 kept the secret in prefs plus a copy in `noBackupFilesDir`. The copy was a second owner
        and is gone; the rule it protected - never in `filesDir`, never in prefs, never in a copy -
        is what keeps being witnessed, now against the single storage.
        """
        storage = (MAIN / "kotlin" / "io" / "github" / "firstagentdev" / "byezapret" / "TgConfigStorage.kt").read_text()
        self.assertIn("noBackupFilesDir", storage)
        self.assertNotIn("filesDir", storage.replace("noBackupFilesDir", ""))

        store = (MAIN / "kotlin" / "io" / "github" / "firstagentdev" / "byezapret" / "TgConfigStore.kt").read_text()
        self.assertNotIn("writeBackup", store, "a second copy is a second owner")
        self.assertNotIn("restoreFromBackup", store, "restoring a copy can resurrect an old secret")

        activity = (MAIN / "kotlin" / "io" / "github" / "firstagentdev" / "byezapret" / "MainActivity.kt").read_text()
        self.assertNotIn("TgConfigStore(", activity, "the activity must ask the one owner, not build its own")
        self.assertNotIn("TG_CONFIG_JSON_KEY", activity, "no reader may bypass the store")


class NetCheckNamesNoDomainTest(unittest.TestCase):
    """F1: the `/api` probe line travels with the journal, so it must not carry the front domain."""

    def test_the_netcheck_line_has_no_domain_field(self) -> None:
        source = (
            MAIN / "kotlin" / "io" / "github" / "firstagentdev" / "byezapret" / "TgJournal.kt"
        ).read_text()
        start = source.index("fun recordNetCheck(")
        end = source.index("internal fun fingerprint(", start)
        body = source[start:end]
        self.assertNotIn('put("domain"', body)
        self.assertIn('put("fp"', body, "the fingerprint is what lets two runs be compared")
        self.assertIn("TgLogCensor.censor", body, "a DNS failure quotes the host, so the probe text is censored")


if __name__ == "__main__":
    unittest.main()
