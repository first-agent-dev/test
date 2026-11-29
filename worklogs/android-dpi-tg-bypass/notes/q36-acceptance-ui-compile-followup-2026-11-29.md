# Q36 follow-up: acceptance UI helper compile failure

The run `20261129T200054Z-3554a676350f` stopped before instrumentation. Its `test-uid-preflight/gradle.log` shows `:app:compileDebugAndroidTestKotlin FAILED` at `AcceptanceUi.kt:24` with `Unresolved reference 'bounds'`. The mutation verifier's “expected exactly one JUnit XML, found 0” is a downstream consequence: no test runner or JUnit report was produced. This is a test-helper compile error, not an emulator/VPN failure; the bounded live-device capture was not evidence that the device caused this failure.

The helper had no remaining call sites in the current working tree: the acceptance tests use Espresso `scrollTo(), click()`, and the target controls are inside the main `ScrollView`. Removed the unused helper rather than retain a custom UiAutomator swipe plus a guessed visibility threshold. This also removes the compile error without changing the acceptance assertions.

The gate was run against source `3554a676350f`, which still had the old helper and old test call sites. This workspace has no Java runtime, so Android test compilation and device instrumentation could not be run here. A fresh Windows gate against the current source is still required; no device verification is claimed.
