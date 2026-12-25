"""A release may never reuse a versionCode that users already have installed.

Android refuses to install an upgrade whose versionCode is lower than, or equal to, the
installed one. Until now android-release.yml validated the tag format and that the tag
matched versionName, and never looked at versionCode at all - so a release could be
published that nobody running the previous build could install.

That nearly happened: v0.6.3-rc1 shipped versionCode 17 while the branch about to be
released still carried 16, and `bump_version.py` defaults to "old + 1", which would have
produced 17 again. It was caught by hand once. These tests are so it is caught by the gate
from now on: they drive `assert_release_version_code.sh` against fake published releases
and pin where the workflow calls it.
"""
from __future__ import annotations

import os
import re
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[4]
SCRIPT = ROOT / ".github" / "scripts" / "assert_release_version_code.sh"
RELEASE = ROOT / ".github" / "workflows" / "android-release.yml"

INVOCATION = "bash .github/scripts/assert_release_version_code.sh"


def build_file(version_code: int | str) -> str:
    return (
        "android {\n"
        "    defaultConfig {\n"
        f"        versionCode = {version_code}\n"
        '        versionName = "0.6.4-rc1"\n'
        "    }\n"
        "}\n"
    )


class ReleaseVersionCodeGuardTest(unittest.TestCase):
    def run_guard(
        self,
        *,
        version_code: int | str,
        published: dict[str, int | str],
        release_tag: str = "v0.6.4-rc1",
        declare_tag: bool = True,
        step_summary: bool = False,
        skip_source_for: tuple[str, ...] = (),
        without_build_file: tuple[str, ...] = (),
    ) -> tuple[subprocess.CompletedProcess[str], str]:
        """Run the guard against a fake checkout and fake published releases."""
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            (root / "app").mkdir()
            (root / "app" / "build.gradle.kts").write_text(build_file(version_code), encoding="utf-8")
            tag_sources = root / "published"
            tag_sources.mkdir()
            for tag, code in published.items():
                if tag in skip_source_for:
                    continue
                (tag_sources / f"{tag}.gradle.kts").write_text(build_file(code), encoding="utf-8")

            env = {
                **os.environ,
                "VERSION_CODE_FILE": "app/build.gradle.kts",
                "PUBLISHED_TAGS": "\n".join(published),
                "SOURCE_AT_TAG_DIR": str(tag_sources),
                "TAGS_WITHOUT_BUILD_FILE": "\n".join(without_build_file),
            }
            env.pop("GITHUB_STEP_SUMMARY", None)
            if declare_tag:
                env["RELEASE_TAG"] = release_tag
            else:
                env.pop("RELEASE_TAG", None)
            summary = root / "summary.md"
            if step_summary:
                env["GITHUB_STEP_SUMMARY"] = str(summary)

            completed = subprocess.run(
                ["bash", str(SCRIPT)],
                cwd=root,
                env=env,
                capture_output=True,
                text=True,
            )
            return completed, (summary.read_text(encoding="utf-8") if summary.exists() else "")

    def test_a_higher_version_code_than_every_published_release_passes(self):
        completed, _ = self.run_guard(version_code=18, published={"v0.6.3-rc1": 17, "v0.6.2-rc8": 16})
        self.assertEqual(completed.returncode, 0, completed.stdout + completed.stderr)
        self.assertIn("versionCode 18 exceeds 17", completed.stdout)
        self.assertIn("2 published release(s) compared", completed.stdout)

    def test_reusing_the_version_code_of_a_published_release_is_refused(self):
        """The exact near-miss: 0.6.3-rc1 already owns versionCode 17."""
        completed, _ = self.run_guard(version_code=17, published={"v0.6.3-rc1": 17})
        self.assertEqual(completed.returncode, 1, completed.stdout + completed.stderr)
        self.assertIn("::error::versionCode 17 does not exceed 17", completed.stdout)
        self.assertIn("v0.6.3-rc1", completed.stdout, "the offending release must be named")

    def test_a_lower_version_code_than_a_published_release_is_refused(self):
        completed, _ = self.run_guard(version_code=16, published={"v0.6.3-rc1": 17})
        self.assertEqual(completed.returncode, 1, completed.stdout + completed.stderr)
        self.assertIn("does not exceed 17", completed.stdout)

    def test_the_highest_published_release_decides_not_the_last_one_read(self):
        """Tags arrive newest-first from the API; a lower one read later must not win."""
        completed, _ = self.run_guard(version_code=18, published={"v0.6.3-rc1": 17, "v0.6.2-rc8": 16, "v0.6.2-rc7": 15})
        self.assertEqual(completed.returncode, 0, completed.stdout + completed.stderr)
        self.assertIn("exceeds 17 (published by v0.6.3-rc1)", completed.stdout)

    def test_the_very_first_release_passes_with_nothing_published_yet(self):
        completed, _ = self.run_guard(version_code=1, published={})
        self.assertEqual(completed.returncode, 0, completed.stdout + completed.stderr)
        self.assertIn("0 published release(s) compared", completed.stdout)

    def test_rerunning_the_workflow_for_an_already_published_tag_is_not_compared_with_itself(self):
        """android-release.yml is idempotent; a re-run must not fail against its own release."""
        completed, _ = self.run_guard(
            version_code=18,
            published={"v0.6.4-rc1": 18, "v0.6.3-rc1": 17},
            release_tag="v0.6.4-rc1",
        )
        self.assertEqual(completed.returncode, 0, completed.stdout + completed.stderr)
        self.assertIn("1 published release(s) compared", completed.stdout)

    def test_an_unreadable_published_tag_stops_the_release_instead_of_passing_quietly(self):
        """Fail closed: 'could not verify' must never be reported as 'verified'."""
        completed, _ = self.run_guard(
            version_code=18,
            published={"v0.6.3-rc1": 17},
            skip_source_for=("v0.6.3-rc1",),
        )
        self.assertEqual(completed.returncode, 1, completed.stdout + completed.stderr)
        self.assertIn("::error::Cannot read app/build.gradle.kts at published tag v0.6.3-rc1", completed.stdout)

    def test_a_release_published_before_the_build_file_existed_owns_no_version_code(self):
        """E512: v0.4.0-rc2 and v0.5 were published before app/ existed; v0.5 holds a README alone.

        Treating "this path is not in that release" as "I could not read it" blocked every release
        from 2026-12-14 onward — the guard shipped in b65c813b could never have passed a real release.
        """
        completed, _ = self.run_guard(
            version_code=19,
            published={"v0.5": 0},
            without_build_file=("v0.5",),
        )
        self.assertEqual(completed.returncode, 0, completed.stdout + completed.stderr)
        self.assertIn("v0.5", completed.stdout)
        self.assertIn("owns none", completed.stdout)
        self.assertIn("0 published release(s) compared", completed.stdout)

    def test_skipping_a_release_that_predates_the_build_file_still_compares_the_rest(self):
        """Skipping one old release must not soften the guard for the others."""
        completed, _ = self.run_guard(
            version_code=19,
            published={"v0.5": 0, "v0.6.4-rc1": 18},
            release_tag="v0.6.4-rc2",
            without_build_file=("v0.5",),
        )
        self.assertEqual(completed.returncode, 0, completed.stdout + completed.stderr)
        self.assertIn("versionCode 19 exceeds 18 (published by v0.6.4-rc1)", completed.stdout)
        self.assertIn("1 published release(s) compared", completed.stdout)

    def test_a_release_that_predates_the_build_file_does_not_excuse_a_reused_version_code(self):
        """The old release is skipped; a real collision with a real one is still refused."""
        completed, _ = self.run_guard(
            version_code=18,
            published={"v0.5": 0, "v0.6.4-rc1": 18},
            release_tag="v0.6.4-rc2",
            without_build_file=("v0.5",),
        )
        self.assertEqual(completed.returncode, 1, completed.stdout + completed.stderr)
        self.assertIn("::error::versionCode 18 does not exceed 18", completed.stdout)

    def test_a_published_tag_without_a_numeric_version_code_stops_the_release(self):
        completed, _ = self.run_guard(version_code=18, published={"v0.6.3-rc1": "not-a-number"})
        self.assertEqual(completed.returncode, 1, completed.stdout + completed.stderr)
        self.assertIn("declares no numeric versionCode", completed.stdout)

    def test_a_missing_release_tag_is_refused_rather_than_comparing_everything(self):
        completed, _ = self.run_guard(version_code=18, published={"v0.6.3-rc1": 17}, declare_tag=False)
        self.assertEqual(completed.returncode, 1, completed.stdout + completed.stderr)
        self.assertIn("RELEASE_TAG is required", completed.stdout)

    def test_an_unreadable_version_code_in_this_build_is_refused(self):
        completed, _ = self.run_guard(version_code="unset", published={"v0.6.3-rc1": 17})
        self.assertEqual(completed.returncode, 1, completed.stdout + completed.stderr)
        self.assertIn("::error::Cannot read a numeric versionCode", completed.stdout)

    def test_it_runs_outside_actions_without_a_step_summary(self):
        completed, _ = self.run_guard(version_code=18, published={"v0.6.3-rc1": 17})
        self.assertEqual(completed.returncode, 0, completed.stdout + completed.stderr)
        self.assertNotIn("### versionCode", completed.stdout)

    def test_it_appends_the_comparison_to_the_step_summary_when_actions_provides_one(self):
        completed, summary = self.run_guard(version_code=18, published={"v0.6.3-rc1": 17}, step_summary=True)
        self.assertEqual(completed.returncode, 0, completed.stdout + completed.stderr)
        self.assertIn("### versionCode", summary)
        self.assertIn("`18`", summary)
        self.assertIn("`17`", summary)
        self.assertIn("v0.6.3-rc1", summary, "the summary must name the release being overtaken")


class ReleaseVersionCodeWiringTest(unittest.TestCase):
    def setUp(self) -> None:
        self.text = RELEASE.read_text(encoding="utf-8")

    def test_the_release_workflow_calls_the_one_script_exactly_once(self):
        self.assertEqual(self.text.count(INVOCATION), 1)
        self.assertIn("assert_release_version_code.sh", self.text)

    def test_the_guard_runs_after_the_tag_is_resolved_and_before_anything_is_published(self):
        """Ordering is the whole point: a check that runs after publication protects nobody."""
        order = [
            "Resolve release tag and verify app version",
            "Refuse a versionCode that a published release already owns",
            "Check existing release state",
            "Create draft release and upload APK/checksum",
            "Verify staged assets, publish release, and check downloaded checksum",
        ]
        positions = []
        for name in order:
            match = re.search(rf"- name: {re.escape(name)}\b", self.text)
            self.assertIsNotNone(match, f"step missing from android-release.yml: {name}")
            positions.append(match.start())
        self.assertEqual(positions, sorted(positions), "release steps are out of order")

    def test_the_guard_is_given_the_resolved_tag_and_a_token(self):
        lines = self.text.splitlines(keepends=True)
        start = next(
            (i for i, line in enumerate(lines)
             if line.strip() == "- name: Refuse a versionCode that a published release already owns"),
            None,
        )
        self.assertIsNotNone(start, "the versionCode guard step is missing")
        body_lines = [lines[start]]
        for line in lines[start + 1:]:
            if line.strip() and not line.startswith("          ") and not line.startswith("        "):
                break
            if line.strip().startswith("- name:"):
                break
            body_lines.append(line)
        body = "".join(body_lines)
        self.assertIn("GH_TOKEN:", body)
        self.assertIn("RELEASE_TAG: ${{ steps.release.outputs.tag }}", body)
        self.assertIn(INVOCATION, body)

    def test_the_workflow_keeps_no_inline_version_code_logic(self):
        """Logic in a YAML block cannot be unit tested - that is why this script exists."""
        # The step's own name says "versionCode"; everything else mentioning it would be logic.
        without_step_name = self.text.replace("Refuse a versionCode that a published release already owns", "")
        for fragment in ("versionCode", "read_version_code", "highest_tag"):
            self.assertEqual(
                without_step_name.count(fragment),
                0,
                f"{fragment} is back inline in android-release.yml; it belongs in the script",
            )
        self.assertEqual(
            self.text.count('gh api "repos/${GITHUB_REPOSITORY}/releases'),
            1,
            "only the pre-existing release-state check may list releases from the workflow",
        )

    def test_the_guard_script_is_executable(self):
        self.assertTrue(os.access(SCRIPT, os.X_OK), "the guard must be executable (100755)")


if __name__ == "__main__":
    unittest.main()
