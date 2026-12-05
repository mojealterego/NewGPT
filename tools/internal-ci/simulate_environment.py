#!/usr/bin/env python3
"""Deterministic fault simulations for environments without CI/Android tooling.

Run from any directory with:
    python3 tools/internal-ci/simulate_environment.py

This script exercises the checked-in runner against controlled local faults. It
never invokes GitHub Actions, Gradle, Android SDK, adb, or a network service.
"""
from __future__ import annotations

import contextlib
import io
import json
import math
import os
import shutil
from pathlib import Path
import sys
import tempfile
import threading
import tracemalloc
import time

import runner

ROOT = runner.ROOT


def require(condition: bool, message: str) -> None:
    if not condition:
        raise AssertionError(message)


def simulate_missing_executable(report_dir: Path) -> dict:
    action = {
        "id": "sim-missing-tool",
        "name": "Simulated unavailable executable",
        "command": ["newgpt-simulator-executable-that-does-not-exist"],
        "_resolved_cwd": ROOT,
        "timeout_seconds": 2,
    }
    result = runner.execute(action, env=os.environ.copy())
    require(result["status"] == "BLOCKED", "missing tool must classify as BLOCKED")
    require(result["classification"] == "TOOL_UNAVAILABLE", "missing tool classification mismatch")
    summary = runner.summarize([result])
    require(summary["result"] == "FAIL", "blocked required validation must fail closed")
    report = {"simulation": "missing-executable", "summary": summary, "actions": [result]}
    target = runner.persist_report(report_dir, report)
    parsed = json.loads(target.read_text(encoding="utf-8"))
    require(parsed["actions"][0]["status"] == "BLOCKED", "persisted BLOCKED result changed")
    return report


def simulate_timeout(report_dir: Path) -> dict:
    action = {
        "id": "sim-timeout",
        "name": "Simulated stalled subprocess",
        "command": [sys.executable, "-c", "import time; time.sleep(10)"],
        "_resolved_cwd": ROOT,
        "timeout_seconds": 1,
    }
    result = runner.execute(action, env={})
    require(result["status"] == "FAIL", "timed out process must fail")
    require(result["classification"] == "TIMEOUT", "timeout classification mismatch")
    require(result["exit_code"] == 124, "timeout exit contract mismatch")
    report = {"simulation": "timeout", "summary": runner.summarize([result]), "actions": [result]}
    target = runner.persist_report(report_dir, report)
    json.loads(target.read_text(encoding="utf-8"))
    return report


def simulate_secret_redaction() -> dict:
    secret = "simulated-secret-value-928174"
    env = {"SIMULATION_API_TOKEN": secret, "PATH": os.environ.get("PATH", "")}
    source = json.dumps({
        "authorization": "Bearer " + secret,
        "client_secret": secret,
        "ordinary": "preserved",
    })
    cleaned = runner.redact(source, env)
    parsed = json.loads(cleaned)
    require(secret not in cleaned, "secret value survived redaction")
    require(parsed["ordinary"] == "preserved", "redaction damaged ordinary JSON")
    require("[REDACTED]" in parsed["authorization"], "authorization was not redacted")
    require("[REDACTED]" in parsed["client_secret"], "client secret was not redacted")

    escaped_secret = 'quoted"' + chr(10) + " unicode ☃"
    escaped_source = json.dumps({"unlabelled": escaped_secret}, ensure_ascii=True)
    escaped_clean = runner.redact(escaped_source, {"SIMULATION_SECRET": escaped_secret})
    require(json.loads(escaped_clean)["unlabelled"] == "[REDACTED]",
            "JSON-escaped environment secret was not redacted")

    boundary_secret = "BOUNDARY_" + "q" * 96
    boundary_code = (
        "import os,sys; sys.stdout.write('P'*"
        + str(runner.MAX_LOG_CHARS - 10)
        + "+os.environ['CI_SECRET']+'S'*"
        + str(runner.MAX_LOG_CHARS - 20)
        + ")"
    )
    boundary_env = os.environ.copy()
    boundary_env["CI_SECRET"] = boundary_secret
    boundary = runner.execute({
        "id": "sim-secret-boundary",
        "command": [sys.executable, "-c", boundary_code],
        "_resolved_cwd": ROOT,
        "timeout_seconds": 5,
    }, env=boundary_env)
    require(boundary["status"] == "PASS", "boundary-output subprocess failed")
    require(boundary_secret[20:] not in boundary["output"],
            "environment secret leaked across log-tail boundary")

    bearer = "b" * 70 + "_" + "c" * 70 + ".signature"
    bearer_code = (
        "import sys; sys.stdout.write('P'*"
        + str(runner.MAX_LOG_CHARS - 10)
        + "+'Bearer " + bearer + "'+'S'*"
        + str(runner.MAX_LOG_CHARS - 20)
        + ")"
    )
    bearer_result = runner.execute({
        "id": "sim-bearer-boundary",
        "command": [sys.executable, "-c", bearer_code],
        "_resolved_cwd": ROOT,
        "timeout_seconds": 5,
    }, env=os.environ.copy())
    require(bearer_result["status"] == "PASS", "boundary-Bearer subprocess failed")
    require(bearer[60:] not in bearer_result["output"],
            "Bearer token leaked across log-tail boundary")
    return {
        "simulation": "secret-redaction",
        "result": "PASS",
        "json_parseable": True,
        "escaped_environment_secret_checked": True,
        "env_secret_tail_boundary_checked": True,
        "bearer_tail_boundary_checked": True,
    }


def simulate_pipeline_exit_and_report() -> dict:
    """Exercise main() end-to-end with a blocked mandatory tool."""
    with tempfile.TemporaryDirectory(prefix=".newgpt-main-sim-", dir=ROOT) as temp:
        base = Path(temp)
        config = base / "actions.json"
        report_dir = base / "report"
        config.write_text(json.dumps({"actions": [{
            "id": "sim-main-blocked",
            "command": ["newgpt-main-simulation-tool-missing"],
            "timeout_seconds": 2,
        }]}), encoding="utf-8")
        stdout = io.StringIO()
        stderr = io.StringIO()
        with contextlib.redirect_stdout(stdout), contextlib.redirect_stderr(stderr):
            # argv is restored even if main raises unexpectedly.
            old_argv = sys.argv
            try:
                sys.argv = [
                    "runner.py",
                    "--config", str(config.relative_to(ROOT)),
                    "--report-dir", str(report_dir.relative_to(ROOT)),
                ]
                exit_code = runner.main()
            finally:
                sys.argv = old_argv
        report = json.loads((report_dir / "latest.json").read_text(encoding="utf-8"))
        resolved_safe = runner.resolve_report_directory(base / "new-nested-report")
        require(resolved_safe == base / "new-nested-report",
                "safe missing report directory did not resolve within repository")
        for unsafe_path, label in (
            (ROOT / "../../outside-report", "lexical traversal"),
            (ROOT / ("nul-report-" + chr(0)), "NUL path"),
        ):
            try:
                runner.resolve_report_directory(unsafe_path)
            except ValueError:
                pass
            else:
                raise AssertionError(f"{label} report path was accepted")
        with tempfile.TemporaryDirectory() as outside:
            symlink = base / "report-outside"
            try:
                symlink.symlink_to(Path(outside), target_is_directory=True)
            except (OSError, NotImplementedError):
                symlink_supported = False
            else:
                symlink_supported = True
                try:
                    runner.resolve_report_directory(symlink)
                except (OSError, RuntimeError, ValueError):
                    pass
                else:
                    raise AssertionError("report symlink escape was accepted")
        loop = base / "report-loop"
        try:
            loop.symlink_to(loop, target_is_directory=True)
        except (OSError, NotImplementedError):
            loop_supported = False
        else:
            loop_supported = True
            try:
                runner.resolve_report_directory(loop)
            except (OSError, RuntimeError, ValueError):
                pass
            else:
                raise AssertionError("report symlink loop was accepted")
        require(exit_code == 1, "main() must return nonzero for a blocked mandatory action")
        require(report["summary"]["result"] == "FAIL", "persisted summary must fail closed")
        require(report["actions"][0]["status"] == "BLOCKED", "persisted action must retain BLOCKED")
        require("Report:" in stdout.getvalue(), "main() did not confirm report persistence")
    return {
        "simulation": "pipeline-exit-report-integrity",
        "result": "PASS",
        "report_path_containment_checked": True,
        "symlink_escape_checked": symlink_supported,
        "symlink_loop_checked": loop_supported,
    }


def simulate_atomic_concurrent_report_writers(report_dir: Path) -> dict:
    """Race independent report writers and validate the final atomic document."""
    report_dir.mkdir(parents=True, exist_ok=True)
    target = report_dir / "latest.json"
    failures: list[str] = []
    barrier = threading.Barrier(8)

    def writer(index: int) -> None:
        payload = {
            "writer": index,
            "marker": "W" * 2048,
            "nested": {"sequence": list(range(32))},
        }
        try:
            barrier.wait(timeout=3)
            runner.persist_report(report_dir, payload)
        except Exception as exc:
            failures.append(type(exc).__name__)

    threads = [threading.Thread(target=writer, args=(index,)) for index in range(8)]
    for thread in threads:
        thread.start()
    for thread in threads:
        thread.join(timeout=8)
    require(not any(thread.is_alive() for thread in threads), "report writer deadlocked")
    require(not failures, "atomic writer raised during contention")
    final = json.loads(target.read_text(encoding="utf-8"))
    require(0 <= final["writer"] < 8, "final report is not one complete writer payload")
    require(len(final["marker"]) == 2048, "atomic report content was torn")
    require(not list(report_dir.glob(".latest-*.json.tmp")), "atomic report left temporary files")
    return {"simulation": "atomic-concurrent-report-writers", "result": "PASS", "writers": 8}


def simulate_unavailable_android_toolchain() -> dict:
    """Verify deterministic Gradle task execution through a fake tool adapter.

    This proves runner argv/timeout/report behavior when Gradle/SDK are absent;
    it explicitly does not claim that Kotlin or Android sources were compiled.
    """
    actual_gradle = shutil.which("gradle")
    sdk_root = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    with tempfile.TemporaryDirectory(prefix=".newgpt-gradle-adapter-", dir=ROOT) as temp:
        sandbox = Path(temp)
        argv_log = sandbox / "gradle-argv.json"
        fake_gradle_code = (
            "import json, os, sys; "
            "open(os.environ['SIM_GRADLE_ARGV_LOG'], 'w', encoding='utf-8').write("
            "json.dumps(sys.argv[1:])); "
            "print('SIMULATED_GRADLE_TASK_OK')"
        )
        for task in ("testDebugUnitTest", "assembleDebug"):
            expected = ["--no-daemon", "--offline", task]
            action = {
                "id": "sim-gradle-" + task,
                "command": [sys.executable, "-c", fake_gradle_code, *expected],
                "_resolved_cwd": ROOT,
                "timeout_seconds": 5,
            }
            env = dict(os.environ)
            env["SIM_GRADLE_ARGV_LOG"] = str(argv_log)
            result = runner.execute(action, env=env)
            require(result["status"] == "PASS", f"fake Gradle adapter failed for {task}")
            require("SIMULATED_GRADLE_TASK_OK" in result["output"], "simulation marker missing")
            recorded = json.loads(argv_log.read_text(encoding="utf-8"))
            require(recorded == ["--no-daemon", "--offline", task], "runner argv was altered")
    return {
        "simulation": "unavailable-gradle-android-sdk-adapter",
        "result": "PASS",
        "actual_gradle_available": actual_gradle is not None,
        "android_sdk_configured": bool(sdk_root),
        "actual_android_compile_performed": False,
        "tasks_contract_checked": ["testDebugUnitTest", "assembleDebug"],
    }


def simulate_report_performance(report_dir: Path) -> dict:
    """Measure report serialization/write latency and Python allocation peak."""
    report_dir.mkdir(parents=True, exist_ok=True)
    samples_ms: list[float] = []
    tracemalloc.start()
    try:
        for index in range(32):
            started = time.perf_counter_ns()
            target = runner.persist_report(report_dir, {
                "benchmark_iteration": index,
                "payload": "P" * 4096,
                "numbers": list(range(128)),
            })
            parsed = json.loads(target.read_text(encoding="utf-8"))
            require(parsed["benchmark_iteration"] == index, "benchmark report integrity failure")
            samples_ms.append((time.perf_counter_ns() - started) / 1_000_000)
        _, peak_bytes = tracemalloc.get_traced_memory()
    finally:
        tracemalloc.stop()
    ordered = sorted(samples_ms)

    def percentile(p: float) -> float:
        position = max(0, min(len(ordered) - 1, math.ceil(p * len(ordered)) - 1))
        return round(ordered[position], 4)

    return {
        "simulation": "atomic-report-performance",
        "result": "PASS",
        "iterations": len(samples_ms),
        "latency_ms": {"p50": percentile(0.50), "p95": percentile(0.95), "p99": percentile(0.99)},
        "python_allocation_peak_bytes": peak_bytes,
        "scope": "report JSON serialization, fsync, atomic replace, and readback",
    }


def simulate_fail_closed() -> dict:
    cases = {
        "empty": [],
        "unknown-status": [{"status": "SUCCEEDED"}],
        "blocked": [{"status": "BLOCKED"}],
        "required-skip": [{"status": "SKIPPED", "classification": "UPSTREAM_ACTION_FAILED"}],
        "no-real-pass": [{"status": "SKIPPED", "classification": "OPT_IN_REQUIRED"}],
        "null-status": [{"status": None}],
        "unhashable-list-status": [{"status": []}],
        "unhashable-map-status": [{"status": {}}],
    }
    for name, results in cases.items():
        summary = runner.summarize(results)
        require(summary["result"] == "FAIL", f"{name} must fail closed")
        if name.endswith("-status"):
            require(summary["invalid"] == 1, f"{name} must be counted as invalid")
    allowed = [
        {"status": "PASS"},
        {"status": "SKIPPED", "classification": "OPT_IN_REQUIRED"},
    ]
    require(runner.summarize(allowed)["result"] == "PASS", "valid explicit opt-in skip rejected")
    return {"simulation": "fail-closed-contract", "result": "PASS", "cases": len(cases) + 1}


def main() -> int:
    started = time.monotonic()
    with tempfile.TemporaryDirectory(prefix=".newgpt-simulation-", dir=ROOT) as temp:
        reports = Path(temp) / "reports"
        results = [
            simulate_missing_executable(reports),
            simulate_timeout(reports),
            simulate_secret_redaction(),
            simulate_pipeline_exit_and_report(),
            simulate_atomic_concurrent_report_writers(reports),
            simulate_unavailable_android_toolchain(),
            simulate_report_performance(reports),
            simulate_fail_closed(),
        ]
    elapsed = round(time.monotonic() - started, 3)
    expected_scenarios = {
        "missing-executable",
        "timeout",
        "secret-redaction",
        "pipeline-exit-report-integrity",
        "atomic-concurrent-report-writers",
        "unavailable-gradle-android-sdk-adapter",
        "atomic-report-performance",
        "fail-closed-contract",
    }
    observed_scenarios = {item.get("simulation") for item in results}
    require(
        len(results) == len(expected_scenarios)
        and observed_scenarios == expected_scenarios,
        "simulation inventory is incomplete, duplicated, or unexpected",
    )
    print(json.dumps({
        "schema_version": 1,
        "suite": "NewGPT internal CI environment simulations",
        "result": "PASS",
        "simulations": results,
        "elapsed_seconds": elapsed,
        "external_services_used": False,
        "github_actions_used": False,
        "android_build_claimed": False,
    }, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
