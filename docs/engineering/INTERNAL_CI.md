# NewGPT Internal CI/CD

Internal CI is repository-native and does not depend on a GitHub Actions runner. It is
a deterministic action list executed locally with Python 3's standard library.

## Run

```bash
python3 tools/internal-ci/runner.py
# Or invoke the Gradle entrypoint:
gradle internalCi
```

The pipeline executes:
1. Internal runner contract tests (offline, no third-party Python packages).
2. Android JVM/domain/contract tests via Gradle.
3. Debug APK build via Gradle.

A JSON report is atomically written to `.internal-ci/reports/latest.json`.
Generated reports are ignored by Git. Each action has a bounded timeout, argv-only
execution (no shell), repository-contained working directory, and safe output
redaction. Missing tools are reported as `BLOCKED/TOOL_UNAVAILABLE`, not silently
passed. The runner continues to later actions so one unavailable SDK does not hide
other test results.

## Status semantics

- `PASS`: command completed with exit code 0.
- `FAIL`: test/build failure, timeout, or execution error.
- `BLOCKED`: required executable is absent from the local environment.

This is a local validation path, not a substitute for release signing, device E2E,
or an external runner. It never deploys or publishes an APK automatically.
