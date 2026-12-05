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
import os
from pathlib import Path
import sys
import tempfile
import threading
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
    result = runner.execute(action, env={})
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
    return {"simulation": "secret-redaction", "result": "PASS", "json_parseable": True}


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
        require(exit_code == 1, "main() must return nonzero for a blocked mandatory action")
        require(report["summary"]["result"] == "FAIL", "persisted summary must fail closed")
        require(report["actions"][0]["status"] == "BLOCKED", "persisted action must retain BLOCKED")
        require("Report:" in stdout.getvalue(), "main() did not confirm report persistence")
    return {"simulation": "pipeline-exit-report-integrity", "result": "PASS"}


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
    require(not list(report_dir.glob(".latest-*.tmp")), "atomic report left temporary files")
    return {"simulation": "atomic-concurrent-report-writers", "result": "PASS", "writers": 8}


def simulate_fail_closed() -> dict:
    cases = {
        "empty": [],
        "unknown-status": [{"status": "SUCCEEDED"}],
        "blocked": [{"status": "BLOCKED"}],
        "required-skip": [{"status": "SKIPPED", "classification": "UPSTREAM_ACTION_FAILED"}],
        "no-real-pass": [{"status": "SKIPPED", "classification": "OPT_IN_REQUIRED"}],
    }
    for name, results in cases.items():
        require(runner.summarize(results)["result"] == "FAIL", f"{name} must fail closed")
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
            simulate_fail_closed(),
        ]
    elapsed = round(time.monotonic() - started, 3)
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
