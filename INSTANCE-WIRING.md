# Instance Wiring Registry

Every repo-specific literal in the harness scripts. Companion to the skills' "Instance wiring" sections (which hold doc paths, device, PowerShell notes). For a new project: run the substitutions, then verify with the grep.

## Mechanical substitutions (one pass each)

| Literal | Where | Replace with |
|---|---|---|
| `android-dpi-tg-bypass` (worklogs slug) | `git_actions_ci.sh` (×4), `run_acceptance.ps1` (×3), `await_device_evidence.sh` (×2), `triage_ci_run.py`, `test_local.sh`, `verify_i02_rc_release_readiness.py`, `run_usb_dogfood.ps1`, `publish_android_test_logs.py` | your planning-docs folder name |
| `io.github.firstagentdev.byezapret` (app id) | `run_acceptance.ps1` (`$TargetPackage`), `run_android_acceptance.sh` (`pm grant`), `run_vpn_acceptance_mutations.py`, `run_usb_dogfood.ps1` (`-Package` default), `capture_emulator_boot_failure.py` | your `applicationId` |
| `dev.firstagent.androidbypass.acceptance` (test package) | `android_test_manifest.py` (selector regex), `run_acceptance.ps1`, `run_hev_smoke_mutations.py`, `run_vpn_acceptance_mutations.py` | your androidTest package |

Verify: `grep -rn "android-dpi-tg-bypass\|byezapret\|firstagent" .github/scripts scripts` → only the instance tools below may remain.

## Instance tools (product-specific by nature — port by editing, not renaming)

- `run_vpn_acceptance_mutations.py`, `run_hev_smoke_mutations.py` — mutate this product's sources/selectors.
- `capture_emulator_boot_failure.py` — product log patterns (`byezapret|Byedpi|validator`).
- `verify_i02_rc_release_readiness.py` — release-readiness rules for this product.
- `scripts/_local_jvm_run.py` — `JOURNAL_SOURCE_FILES` / `JOURNAL_TEST_FILES` lists.
- `scripts/local_jvm/stubs/` — stubs mirror this product's API surface.

## Already-parameterized seams (pass env; do not hardcode)

`ANDROID_ACCEPTANCE_PROFILE` (a profile name from your manifest), `ANDROID_TEST_RESULTS_ROOT`, `ANDROID_ATTEMPT_JOURNAL`, `ANDROID_ACCEPTANCE_APP_APK`, `ANDROID_GRADLE_HOME` / `ANDROID_GRADLE_BIN`, `GRADLE_GITHUB_FALLBACK`.

## Stable conventions (copied with the pack, not edited per project)

Module `:app`; manifest `.github/android-acceptance-manifest.json` (owning all selector/profile literals); evidence `run-logs/<RUN_ID>/acceptance-result.json`; entrypoints `run_acceptance.ps1`, `run_usb_dogfood.ps1`, `scripts/*`. Task names (`:app:testDebugUnitTest`, …) follow the module convention.
