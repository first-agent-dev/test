# Pinned ByeDPI source

This directory contains the upstream C source required by the Android shared library, derived from `hufrea/byedpi` commit `e2684772fbda45f2ff4fc220922a010370534216` (2026-11-04). Trailing whitespace and excess blank lines at EOF were normalized for repository hygiene; no source logic was changed.

Upstream: https://github.com/hufrea/byedpi/tree/e2684772fbda45f2ff4fc220922a010370534216
License: `LICENSE` (MIT, copyright hufrea).
Downloaded codeload archive SHA-256: `4e0821f55cb7c8010fd7021589764c3935550e7467c80ae94243728566e7eb19`.

The Android JNI adapter is maintained separately in the parent directory. The validation entry point must call only upstream `parse_args()`; it must not call upstream `main()`, `init()`, or `run()`.
