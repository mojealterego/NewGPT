#!/usr/bin/env python3
"""Android validation adapter: real Gradle when available, explicit simulation otherwise.

The fallback tests the runner's command/timeout/argv contract. It never claims to
compile Kotlin or build an APK when Gradle or the Android SDK is unavailable.
"""
from __future__ import annotations

import argparse
import json
import os
from pathlib import Path
import shutil
import sys
import tempfile

import runner


ALLOWED_TASKS = {"testDebugUnitTest", "assembleDebug"}
FORCE_SIMULATION_ENV = "NEWGPT_FORCE_ANDROID_SIMULATION"


def sdk_location() -> Path | None:
    configured = [
        os.environ.get("ANDROID_HOME"),
        os.environ.get("ANDROID_SDK_ROOT"),
    ]
    candidates = [Path(value) for value in configured if value]
    candidates.extend([
        Path.home() / "Android" / "Sdk",
        Path("/opt/android-sdk"),
        Path("/usr/lib/android-sdk"),
    ])
    return next((candidate.resolve() for candidate in candidates if candidate.is_dir()), None)


def sdk_environment(sdk: Path) -> dict[str, str]:
    """Pass the selected, validated SDK path consistently to Gradle."""
    env = os.environ.copy()
    env["ANDROID_HOME"] = str(sdk)
    env["ANDROID_SDK_ROOT"] = str(sdk)
    return env


def run_real_gradle(task: str, gradle: str, sdk: Path) -> int:
    result = runner.execute({
        "id": "android-real-" + task,
        "name": "Actual Gradle " + task,
        "command": [gradle, "--no-daemon", "--offline", "--stacktrace", task],
        "_resolved_cwd": runner.ROOT,
        "timeout_seconds": 2400,
    }, env=sdk_environment(sdk))
    payload = {
        "validation": "REAL_GRADLE",
        "task": task,
        "actual_execution_status": result["status"],
        "classification": result["classification"],
        "exit_code": result["exit_code"],
        "duration_seconds": result["duration_seconds"],
        "output": result["output"],
        "android_compile_performed": task == "assembleDebug" and result["status"] == "PASS",
    }
    print(json.dumps(payload, ensure_ascii=False))
    return 0 if result["status"] == "PASS" else 1


def run_contract_simulation(task: str, reason: str, gradle_status: dict) -> int:
    with tempfile.TemporaryDirectory(prefix=".newgpt-android-adapter-", dir=runner.ROOT) as temp:
        sandbox = Path(temp)
        argv_record = sandbox / "argv.json"
        fake_gradle_code = (
            "import json, os, sys; "
            "open(os.environ['NEWGPT_SIMULATED_GRADLE_ARGV'], 'w', encoding='utf-8').write("
            "json.dumps(sys.argv[1:])); "
            "print('NEWGPT_ANDROID_TASK_CONTRACT_SIMULATION_PASS')"
        )
        expected = ["--no-daemon", "--offline", "--stacktrace", task]
        env = os.environ.copy()
        env["NEWGPT_SIMULATED_GRADLE_ARGV"] = str(argv_record)
        action = {
            "id": "android-simulated-" + task,
            "name": "Simulated unavailable-tool Gradle contract " + task,
            "command": [sys.executable, "-c", fake_gradle_code, *expected],
            "_resolved_cwd": runner.ROOT,
            "timeout_seconds": 8,
        }
        result = runner.execute(action, env=env)
        recorded = json.loads(argv_record.read_text(encoding="utf-8")) if argv_record.exists() else None
        success = (
            result["status"] == "PASS"
            and "NEWGPT_ANDROID_TASK_CONTRACT_SIMULATION_PASS" in result["output"]
            and recorded == expected
        )
        payload = {
            "validation": "ENGINEERING_SIMULATION",
            "task": task,
            "result": "PASS" if success else "FAIL",
            "actual_execution_status": "BLOCKED",
            "actual_execution_reason": reason,
            "actual_gradle_status": gradle_status,
            "simulated_argv_exact_match": recorded == expected,
            "actual_android_compile_performed": False,
            "apk_generated": False,
            "simulation_output": result["output"],
        }
        print(json.dumps(payload, ensure_ascii=False))
        return 0 if success else 1


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("task", choices=sorted(ALLOWED_TASKS))
    args = parser.parse_args()
    task = args.task
    gradle = shutil.which("gradle")
    sdk = sdk_location()
    forced = os.environ.get(FORCE_SIMULATION_ENV) == "1"

    if gradle and sdk and not forced:
        return run_real_gradle(task, gradle, sdk)

    reason_parts = []
    if not gradle:
        reason_parts.append("Gradle executable unavailable")
        gradle_status = {"status": "BLOCKED", "classification": "TOOL_UNAVAILABLE"}
    else:
        gradle_status = {"status": "AVAILABLE", "path": Path(gradle).name}
    if not sdk:
        reason_parts.append("Android SDK not configured or not found")
    if forced:
        reason_parts.append("simulation forced by test harness")
    reason = "; ".join(reason_parts) or "real toolchain not selected"
    return run_contract_simulation(task, reason, gradle_status)


if __name__ == "__main__":
    raise SystemExit(main())
