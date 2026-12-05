# NewGPT Internal CI/CD

Internal CI is repository-native and does not depend on a GitHub Actions runner. It is
a deterministic action list executed locally with Python 3's standard library.

## Run

```bash
python3 tools/internal-ci/runner.py
# Or invoke the Gradle entrypoint:
gradle internalCi
# Explicit opt-in: rerun CI, then install the debug APK on a connected device/emulator
gradle internalCiDeploy
# Or run the runner directly with deployment consent:
python3 tools/internal-ci/runner.py --deploy-device
```

The Android build uses SDK platform 36/build-tools 36.0.0, NDK `29.0.13113456`, CMake `3.31.6`, Gradle 8.13, and cached dependencies because Gradle tasks run with `--offline`.

The pipeline executes:
1. Internal runner contract tests (offline, no third-party Python packages).
2. Android JVM/domain/contract tests via Gradle.
3. Debug APK build via Gradle.
4. Optional, explicit device deployment through `deploy_debug.py`; skipped by default, and only runs after every validation action passes. The deployment adapter independently requires real Gradle + Android SDK, rebuilds with offline `assembleDebug`, verifies a fresh, resource-bounded APK ZIP (512 MiB archive, 100k entries, 1.5 GiB expanded data) with exactly one bounded `AndroidManifest.xml`, and only then calls `adb install -r` (never trusting simulated Android adapter PASS).

A JSON report is atomically written to `.internal-ci/reports/latest.json` using a same-directory temporary file, file fsync, atomic replace, and POSIX parent-directory fsync; its `summary.result` field is `PASS` only when at least one action actually passed, no action failed/blocked/has an unknown status, and every skipped action is solely an explicit `OPT_IN_REQUIRED`; a required upstream skip is a failure.
Generated reports are ignored by Git. Each action has a bounded timeout, argv-only
execution (no shell), repository-contained working directory, and safe output
redaction, including env-secret raw/JSON escapes, PEM private-key blocks, full Basic authorization values, and cookie/session/CSRF fields. Action names are validated (≤160 chars, no control characters) and environment-secret values are redacted before console output or report persistence. Missing tools are reported as `BLOCKED/TOOL_UNAVAILABLE`, not silently
passed. The runner continues to later actions so one unavailable SDK does not hide
other test results.

## Status semantics

- `PASS`: command completed with exit code 0.
- `FAIL`: test/build failure, timeout, or execution error.
- `BLOCKED`: required executable is absent from the local environment.
- `SKIPPED`: opt-in was not given or a prerequisite failed; this is never reported as a pass.

This is a local validation path, not a substitute for release signing, device E2E,
or an external runner. It never deploys or publishes an APK automatically.
