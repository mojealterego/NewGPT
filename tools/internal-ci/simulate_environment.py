#!/usr/bin/env python3
"""Deterministic fault simulations for environments without CI/Android tooling.

Run from any directory with:
    python3 tools/internal-ci/simulate_environment.py

This script exercises the checked-in runner against controlled local faults. It
never invokes GitHub Actions, Gradle, Android SDK, adb, or a network service.
"""
from __future__ import annotations

import json
import os
from pathlib import Path
import sys
import tempfile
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
