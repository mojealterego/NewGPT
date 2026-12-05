#!/usr/bin/env python3
"""Offline-first repository CI orchestrator; standard-library only."""
from __future__ import annotations

import argparse
import datetime as dt
import json
import os
from pathlib import Path
import platform
import re
import signal
import subprocess
import sys
import tempfile
import threading
import time
from typing import Any

ROOT = Path(__file__).resolve().parents[2]
REPORT_DIR = ROOT / ".internal-ci" / "reports"
MAX_LOG_CHARS = 12_000
MAX_REDACTION_OVERLAP = 64 * 1024
MAX_ENV_SECRET_CHARS = 64 * 1024
MAX_CONFIG_BYTES = 1024 * 1024
MAX_ACTIONS = 64
MAX_ARGV_ITEMS = 64
MAX_ARG_CHARS = 4096
MAX_COMMAND_CHARS = 32 * 1024
MAX_CWD_CHARS = 1024
VALID_STATUSES = frozenset({"PASS", "FAIL", "BLOCKED", "SKIPPED"})


def redact(text: str, env: dict[str, str] | None = None) -> str:
    sensitive_key = re.compile(
        r"(?:TOKEN|PASSWORD|SECRET|CREDENTIAL|API[_-]?KEY|ACCESS[_-]?KEY|PRIVATE[_-]?KEY|AUTH|COOKIE|SESSION|CSRF)",
        re.IGNORECASE,
    )
    values_set: set[str] = set()
    oversized_secret = False
    for key, value in (env if env is not None else os.environ).items():
        if sensitive_key.search(key) and isinstance(value, str) and value:
            if len(value) > MAX_ENV_SECRET_CHARS:
                oversized_secret = True
                continue
            values_set.add(value)
            # JSON's ASCII-safe encoding escapes quotes, backslashes, controls,
            # and non-ASCII characters without introducing surrogate output.
            values_set.add(json.dumps(value, ensure_ascii=True)[1:-1])
    values = sorted(values_set, key=len, reverse=True)
    if oversized_secret or any(len(value) > MAX_ENV_SECRET_CHARS for value in values):
        return "[REDACTED: output suppressed because an oversized secret is configured]"
    for value in values:
        text = text.replace(value, "[REDACTED]")
    # Redact PEM private-key blocks even when the log omits a credential label.
    text = re.sub(
        r"-----BEGIN (?:[A-Z0-9]+ )*PRIVATE KEY-----.*?-----END (?:[A-Z0-9]+ )*PRIVATE KEY-----",
        "[REDACTED PRIVATE KEY]",
        text,
        flags=re.IGNORECASE | re.DOTALL,
    )
    # Authorization headers often contain a scheme plus a second token
    # (for example Basic base64); redact the complete unquoted header value.
    text = re.sub(
        r"(?i)((?:[\\\"']?authorization[\\\"']?\\s*[=:]\\s*))(?![\\\"'])[^\\r\\n,;}\\]]+",
        r"\\1[REDACTED]",
        text,
    )
    credential_pattern = re.compile(
        r"""(?i)((?:["']?(?:[a-z0-9]+[_-])*(?:authorization|api[_-]?key|access[_-]?key|private[_-]?key|credential|token|password|secret|auth|cookie|session|csrf)["']?\s*[=:]\s*))(?:(["'])(?:(Bearer\s+))?(.*?)\2|((?:Bearer\s+)?)([^\s,;}\]]+))"""
    )

    def redact_credential(match: re.Match[str]) -> str:
        prefix = match.group(1)
        if match.group(2):
            # Quoted values may contain whitespace; preserve both JSON quotes and Bearer.
            return prefix + match.group(2) + (match.group(3) or "") + "[REDACTED]" + match.group(2)
        return prefix + (match.group(5) or "") + "[REDACTED]"

    text = credential_pattern.sub(redact_credential, text)
    # Also redact bearer credentials emitted without an Authorization label.
    text = re.sub(
        r"(?i)\bBearer\s+[A-Za-z0-9._~+/_-]+=*",
        "Bearer [REDACTED]",
        text,
    )
    return text[-MAX_LOG_CHARS:]


def is_utf8_encodable(value: str) -> bool:
    try:
        value.encode("utf-8")
        return True
    except UnicodeEncodeError:
        return False


def load_config(path: Path) -> list[dict[str, Any]]:
    if path.stat().st_size > MAX_CONFIG_BYTES:
        raise ValueError("config file exceeds size limit")
    data = json.loads(path.read_text(encoding="utf-8"))
    if not isinstance(data, dict):
        raise ValueError("config root must be a JSON object")
    actions = data.get("actions")
    if not isinstance(actions, list) or not actions:
        raise ValueError("config must contain a non-empty actions array")
    if len(actions) > MAX_ACTIONS:
        raise ValueError("config contains too many actions")
    ids: set[str] = set()
    for action in actions:
        if not isinstance(action, dict):
            raise ValueError("each action must be an object")
        action_id = action.get("id")
        command = action.get("command")
        timeout = action.get("timeout_seconds", 900)
        if not isinstance(action_id, str) or not re.fullmatch(r"[a-z0-9][a-z0-9-]{0,63}", action_id):
            raise ValueError("invalid action id")
        if action_id in ids:
            raise ValueError(f"duplicate action id: {action_id}")
        ids.add(action_id)
        action_name = action.get("name", action_id)
        if (
            not isinstance(action_name, str)
            or not action_name.strip()
            or len(action_name) > 160
            or not is_utf8_encodable(action_name)
            or any(ord(char) < 32 or ord(char) == 127 for char in action_name)
        ):
            raise ValueError(f"{action_id}: invalid action name")
        action["name"] = redact(action_name)
        if (
            not isinstance(command, list)
            or not command
            or len(command) > MAX_ARGV_ITEMS
            or not all(isinstance(x, str) and x for x in command)
            or any(not is_utf8_encodable(item) for item in command)
            or any(chr(0) in item or len(item) > MAX_ARG_CHARS for item in command)
            or sum(len(item) for item in command) > MAX_COMMAND_CHARS
        ):
            raise ValueError(f"{action_id}: command argv is invalid or exceeds limits")
        if not isinstance(timeout, int) or isinstance(timeout, bool) or not 1 <= timeout <= 7200:
            raise ValueError(f"{action_id}: timeout_seconds must be 1..7200")
        gate = action.get("opt_in_flag")
        if gate not in (None, "deploy-device"):
            raise ValueError(f"{action_id}: unsupported opt_in_flag")
        if "requires_success" in action and not isinstance(action["requires_success"], bool):
            raise ValueError(f"{action_id}: requires_success must be boolean")
        cwd = action.get("cwd", ".")
        if (
            not isinstance(cwd, str)
            or not is_utf8_encodable(cwd)
            or len(cwd) > MAX_CWD_CHARS
            or chr(0) in cwd
            or any(ord(char) < 32 or ord(char) == 127 for char in cwd)
        ):
            raise ValueError(f"{action_id}: cwd is invalid or exceeds limits")
        try:
            resolved = (ROOT / cwd).resolve(strict=True)
        except (OSError, RuntimeError, ValueError):
            raise ValueError(f"{action_id}: cwd could not be resolved safely") from None
        if resolved != ROOT and ROOT not in resolved.parents:
            raise ValueError(f"{action_id}: cwd escapes repository")
        action["_resolved_cwd"] = resolved
    return actions


def skip_reason(action: dict[str, Any], deploy_device: bool, results: list[dict[str, Any]]) -> str | None:
    if action.get("opt_in_flag") == "deploy-device" and not deploy_device:
        return "OPT_IN_REQUIRED"
    if action.get("requires_success") and any(item["status"] != "PASS" for item in results):
        return "UPSTREAM_ACTION_FAILED"
    return None


def execute(action: dict[str, Any], env: dict[str, str] | None = None) -> dict[str, Any]:
    started = time.monotonic()
    base = env if env is not None else os.environ.copy()
    command = list(action["command"])
    if command[0] in ("python", "python3"):
        command[0] = sys.executable
    try:
        process_options: dict[str, Any] = {}
        if os.name == "posix":
            # Kill the complete child process group on timeout, not only the
            # direct command (which may leave grandchildren holding output pipes).
            process_options["start_new_session"] = True
        elif os.name == "nt":
            process_options["creationflags"] = getattr(
                subprocess, "CREATE_NEW_PROCESS_GROUP", 0
            )
        proc = subprocess.Popen(
            command, cwd=action["_resolved_cwd"], env=base,
            stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
            text=True, encoding="utf-8", errors="replace", shell=False,
            **process_options,
        )
        # Drain stdout continuously but retain only a bounded tail. communicate()
        # buffers the entire child output in RAM and can OOM the host on noisy tools.
        captured: list[str] = []
        captured_length = 0
        # Keep enough context before the visible tail for env secrets and
        # credential/Bearer patterns that cross the truncation boundary.
        capture_limit = MAX_LOG_CHARS + MAX_REDACTION_OVERLAP

        def drain_output() -> None:
            nonlocal captured_length
            assert proc.stdout is not None
            while True:
                chunk = proc.stdout.read(4096)
                if not chunk:
                    break
                captured.append(chunk)
                captured_length += len(chunk)
                while captured_length > capture_limit:
                    excess = captured_length - capture_limit
                    first = captured[0]
                    if len(first) <= excess:
                        captured.pop(0)
                        captured_length -= len(first)
                    else:
                        captured[0] = first[excess:]
                        captured_length -= excess

        reader = threading.Thread(target=drain_output, daemon=True)
        reader.start()
        timeout_seconds = action.get("timeout_seconds", 900)
        deadline = time.monotonic() + timeout_seconds
        timed_out = False
        try:
            proc.wait(timeout=max(0.0, deadline - time.monotonic()))
        except subprocess.TimeoutExpired:
            timed_out = True

        # The direct child may exit while a descendant keeps the inherited pipe
        # open. Bound the drain join too, and kill the process group in that case.
        reader.join(timeout=max(0.0, deadline - time.monotonic()))
        if reader.is_alive():
            timed_out = True
        if timed_out:
            if os.name == "posix":
                try:
                    os.killpg(proc.pid, signal.SIGKILL)
                except ProcessLookupError:
                    pass
            else:
                if proc.poll() is None:
                    proc.kill()
            if proc.poll() is None:
                proc.wait()
            reader.join(timeout=2.0)
            code, status, classification = 124, "FAIL", "TIMEOUT"
        else:
            code = proc.returncode
            status = "PASS" if code == 0 else "FAIL"
            classification = None if code == 0 else "COMMAND_FAILURE"
        # Closing a TextIOWrapper from another thread can wait on its read lock.
        # If a deliberately escaped descendant still owns the pipe, leave the
        # daemon reader to finish rather than violating the action deadline.
        if proc.stdout is not None and not reader.is_alive():
            proc.stdout.close()
        stdout = "".join(captured)
        output = redact(
            stdout + ("\nAction exceeded its timeout." if classification == "TIMEOUT" else ""),
            base,
        )
    except FileNotFoundError as exc:
        code, status, classification = 127, "BLOCKED", "TOOL_UNAVAILABLE"
        output = redact(f"Executable unavailable: {Path(str(exc.filename)).name}", base)
    except (OSError, ValueError) as exc:
        code, status, classification = 126, "FAIL", "EXECUTION_ERROR"
        output = redact(f"Execution error: {type(exc).__name__}", base)
    return {
        "id": action["id"], "name": action.get("name", action["id"]),
        "status": status, "classification": classification, "exit_code": code,
        "duration_seconds": round(time.monotonic() - started, 3), "output": output,
    }


def persist_report(report_dir: Path, report: dict[str, Any]) -> Path:
    """Atomically publish a JSON report, safe for concurrent runner processes."""
    report_dir.mkdir(parents=True, exist_ok=True)
    target = report_dir / "latest.json"
    payload = json.dumps(report, indent=2, ensure_ascii=False) + "\n"
    temporary: Path | None = None
    try:
        with tempfile.NamedTemporaryFile(
            mode="w", encoding="utf-8", dir=report_dir,
            prefix=".latest-", suffix=".json.tmp", delete=False,
        ) as stream:
            temporary = Path(stream.name)
            stream.write(payload)
            stream.flush()
            os.fsync(stream.fileno())
        os.replace(temporary, target)
        if os.name == "posix":
            directory_fd = os.open(
                report_dir, os.O_RDONLY | getattr(os, "O_DIRECTORY", 0)
            )
            try:
                os.fsync(directory_fd)
            finally:
                os.close(directory_fd)
        return target
    finally:
        if temporary is not None:
            temporary.unlink(missing_ok=True)


def summarize(results: list[dict[str, Any]]) -> dict[str, int | str]:
    statuses = [item.get("status") for item in results]
    is_valid = lambda status: isinstance(status, str) and status in VALID_STATUSES
    invalid = sum(not is_valid(status) for status in statuses)
    empty_pipeline = not statuses
    required_skips = sum(
        item.get("status") == "SKIPPED"
        and item.get("classification") != "OPT_IN_REQUIRED"
        for item in results
    )
    no_successful_check = not any(status == "PASS" for status in statuses)
    failed = empty_pipeline or no_successful_check or required_skips > 0 or any(
        not is_valid(status) or status in ("FAIL", "BLOCKED")
        for status in statuses
    )
    return {
        "result": "FAIL" if failed else "PASS",
        "total": len(results),
        "passed": sum(status == "PASS" for status in statuses),
        "failed": sum(status == "FAIL" or not is_valid(status) for status in statuses) + required_skips,
        "blocked": sum(status == "BLOCKED" for status in statuses),
        "skipped": sum(status == "SKIPPED" for status in statuses),
        "invalid": invalid,
    }


def git_metadata() -> dict[str, str | bool | None]:
    def git_value(*args: str) -> str | None:
        try:
            proc = subprocess.run(
                ["git", *args], cwd=ROOT, stdin=subprocess.DEVNULL,
                stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
                text=True, encoding="utf-8", errors="replace", timeout=3,
                check=False, shell=False,
            )
            return proc.stdout.strip() if proc.returncode == 0 else None
        except (OSError, subprocess.TimeoutExpired):
            return None

    revision = git_value("rev-parse", "HEAD")
    branch = git_value("branch", "--show-current")
    dirty = git_value("status", "--porcelain")
    return {"revision": revision, "branch": branch, "working_tree_dirty": bool(dirty) if dirty is not None else None}


def resolve_report_directory(candidate: Path) -> Path:
    """Resolve existing symlink parents and safely append a missing report path."""
    if chr(0) in os.fspath(candidate):
        raise ValueError("report directory contains a NUL byte")
    lexical = Path(os.path.abspath(candidate))
    if lexical == ROOT or ROOT not in lexical.parents:
        raise ValueError("report directory escapes repository")
    cursor = lexical
    while not cursor.exists():
        if cursor.is_symlink():
            cursor.resolve(strict=True)  # raises for dangling links and loops
        if cursor == ROOT:
            break
        cursor = cursor.parent
    resolved_parent = cursor.resolve(strict=True)
    resolved = resolved_parent.joinpath(*lexical.relative_to(cursor).parts)
    if resolved == ROOT or ROOT not in resolved.parents:
        raise ValueError("report directory escapes repository")
    return resolved


def main() -> int:
    parser = argparse.ArgumentParser(description="NewGPT internal CI/CD action runner")
    parser.add_argument("--config", default="tools/internal-ci/actions.json")
    parser.add_argument("--report-dir", default=".internal-ci/reports")
    parser.add_argument("--deploy-device", action="store_true", help="opt in to installing the verified debug APK on a connected Android device")
    args = parser.parse_args()
    try:
        config_path = (ROOT / args.config).resolve(strict=True)
    except (OSError, RuntimeError, ValueError):
        print("CI configuration path could not be resolved safely", file=sys.stderr)
        return 2
    if ROOT not in config_path.parents:
        parser.error("--config must remain inside repository")
    try:
        actions = load_config(config_path)
    except (OSError, RuntimeError, ValueError, json.JSONDecodeError) as exc:
        print(f"CI configuration error: {type(exc).__name__}: {exc}", file=sys.stderr)
        return 2

    try:
        report_dir = resolve_report_directory(ROOT / args.report_dir)
    except (OSError, RuntimeError, ValueError):
        print("CI report directory could not be resolved safely or escapes repository", file=sys.stderr)
        return 2

    pipeline_started_at = dt.datetime.now(dt.timezone.utc).isoformat()
    results = []
    failed = False
    for action in actions:
        reason = skip_reason(action, args.deploy_device, results)
        if reason:
            explanation = "Not run; pass --deploy-device to opt in." if reason == "OPT_IN_REQUIRED" else "Not run because an earlier validation action did not pass."
            result = {"id": action["id"], "name": action.get("name", action["id"]), "status": "SKIPPED", "classification": reason, "exit_code": None, "duration_seconds": 0.0, "output": explanation}
        else:
            result = execute(action)
        results.append(result)
        print(f"[{result['status']}] {result['id']} ({result['duration_seconds']}s)")
        if result["output"]:
            print(result["output"])

    report = {
        "schema_version": 1,
        "pipeline": "NewGPT Internal CI",
        "started_at_utc": pipeline_started_at,
        "host": {"os": platform.system(), "python": platform.python_version()},
        "git": git_metadata(),
        "summary": summarize(results),
        "actions": results,
    }
    failed = report["summary"]["result"] != "PASS"
    try:
        target = persist_report(report_dir, report)
        print(f"Report: {target.relative_to(ROOT)}")
    except OSError as exc:
        print(f"Report persistence failed: {type(exc).__name__}", file=sys.stderr)
        failed = True
    return 1 if failed else 0


if __name__ == "__main__":
    raise SystemExit(main())
