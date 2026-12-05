# NewGPT internal CI runner

The internal pipeline is a repository-local, standard-library Python runner. It does not depend on GitHub Actions and writes its machine-readable result atomically to `.internal-ci/reports/latest.json`. The summary is fail-closed: PASS requires at least one executed PASS, no FAIL/BLOCKED/unknown status, and skips limited to explicit `OPT_IN_REQUIRED`; a required upstream skip fails.

Configuration is bounded to 1 MiB and 64 actions; action names, argv count/per-argument/aggregate size, and working-directory inputs are validated before execution. Environment-secret values are redacted before console output or report persistence.

## Requirements

- Python 3.10 or newer
- JDK 17
- Android SDK platform 36, build-tools 36.0.0, NDK `29.0.13113456`, and CMake `3.31.6`; the SDK root is discoverable through `ANDROID_HOME` or `ANDROID_SDK_ROOT` (the adapter validates both and exports the selected existing path to Gradle)
- Gradle 8.13 available on `PATH`
- `adb` and a connected device/emulator only for the opt-in deployment action

## Run

From the repository root:

```sh
python3 tools/internal-ci/runner.py
```

Run only the runner's unit tests:

```sh
python3 -m unittest discover -s tools/internal-ci/tests -v
```

Run deterministic local infrastructure simulations when hosted CI, Gradle, or Android SDK are unavailable:

```sh
python3 tools/internal-ci/simulate_environment.py
```

The pipeline routes `testDebugUnitTest` and `assembleDebug` through `android_validation.py`: it executes real Gradle only when both Gradle and Android SDK are detected; otherwise it runs a deterministic fake-tool adapter and reports actual execution as `BLOCKED` while the adapter contract can PASS. The simulator uses the actual checked-in runner and locally induces a missing executable, subprocess timeout, raw and JSON-escaped secret redaction (including env-secret/Bearer tokens crossing the bounded log-tail boundary), malformed fail-closed summary statuses, end-to-end `main()` exit/report consistency with lexical traversal/NUL/symlink path containment, eight concurrent atomic-report writers, a fake Gradle adapter that checks exact argv for `testDebugUnitTest`/`assembleDebug` when Android tooling is unavailable, and a 32-sample atomic-report benchmark recording p50/p95/p99 latency plus Python allocation peak. It does not access GitHub Actions, a network service, Gradle, Android SDK, or a device. A simulation PASS validates runner/tool-invocation contracts only; it is not an Android build or JVM-suite PASS. The adapter report explicitly sets `actual_android_compile_performed: false`.

To explicitly opt in to installing a debug APK on a connected device:

```sh
python3 tools/internal-ci/runner.py --deploy-device
```

Device deployment is skipped by default and only reaches its deployment adapter if all earlier pipeline actions pass. Because Android contract simulations can PASS without compiling Android, the deployment adapter independently requires the real Gradle executable and Android SDK, runs a fresh offline `assembleDebug` through the runner's process-group timeout, bounded output capture and secret redaction; the subsequent `adb install` uses the same runner boundary. It verifies that the APK was produced or updated during that build and is a bounded ZIP (≤512 MiB, ≤100k entries, ≤1.5 GiB expanded data) with exactly one bounded `AndroidManifest.xml`, and only then invokes `adb install -r`. A stale APK cannot be installed merely because the simulated validation passed.

## Result contract

- `PASS`: action completed successfully
- `FAIL`: action ran and failed, timed out, or produced an invalid status
- `BLOCKED`: required executable or environment capability is unavailable
- `SKIPPED`: action was deliberately gated or an upstream action failed

The pipeline fails closed for an empty action list, unknown statuses, blocked required checks, required actions skipped after an upstream failure, and report persistence errors. At least one validation action must actually return `PASS`; `SKIPPED` is never counted as a passing action. The sole non-failing skip is the explicitly gated device install (`OPT_IN_REQUIRED`) after validations pass. Reports contain bounded, redacted output; do not put credentials in command arguments or test fixtures.

## Execution boundaries

Commands are argv arrays and execute with `shell=False`, closed stdin, captured output, and a per-action timeout. Configuration and report paths are constrained to the repository. Reports use a same-directory temporary file and atomic replacement, with temporary-file cleanup on failure.

The runner does not claim that a real test/build passed unless it actually ran and returned exit code zero. If Gradle/Android SDK are missing, `android_validation.py` records the real execution as `BLOCKED`; its pipeline action can return `PASS` only for the separately labeled fake-tool contract simulation. No simulation is represented as Kotlin test execution or APK generation.
