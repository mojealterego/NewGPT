#!/usr/bin/env python3
"""Explicit opt-in device deployment; never trusts simulated validation as a build."""
from __future__ import annotations

import json
import os
from pathlib import Path
import shutil
import sys
import time
import zipfile

import runner
from android_validation import sdk_environment, sdk_location


APK = runner.ROOT / "app" / "build" / "outputs" / "apk" / "debug" / "app-debug.apk"
GRADLE_TASK = ["--no-daemon", "--offline", "--stacktrace", "assembleDebug"]
TIMEOUT_SECONDS = 2400
MAX_APK_BYTES = 512 * 1024 * 1024
MAX_APK_ENTRIES = 100_000
MAX_UNCOMPRESSED_BYTES = 1536 * 1024 * 1024
MAX_MANIFEST_BYTES = 2 * 1024 * 1024


def is_fresh_valid_apk(path: Path, build_started_ns: int) -> bool:
    try:
        if (
            path.is_symlink()
            or path.absolute() != path.resolve()
            or not path.is_file()
            or path.stat().st_mtime_ns < build_started_ns
            or path.stat().st_size <= 0
            or path.stat().st_size > MAX_APK_BYTES
        ):
            return False
        with zipfile.ZipFile(path) as archive:
            entries = archive.infolist()
            if len(entries) > MAX_APK_ENTRIES:
                return False
            total_uncompressed = sum(item.file_size for item in entries)
            if total_uncompressed > MAX_UNCOMPRESSED_BYTES:
                return False
            if sum(item.filename == "AndroidManifest.xml" for item in entries) != 1:
                return False
            manifest = archive.getinfo("AndroidManifest.xml")
            if manifest.file_size <= 0 or manifest.file_size > MAX_MANIFEST_BYTES:
                return False
            with archive.open(manifest) as stream:
                content = stream.read(MAX_MANIFEST_BYTES + 1)
                return 0 < len(content) <= MAX_MANIFEST_BYTES and stream.read(1) == b""
    except Exception:
        # ZIP metadata and decompression are untrusted; any parser/runtime
        # failure rejects the artifact rather than allowing installation.
        return False


def main() -> int:
    gradle = shutil.which("gradle")
    sdk = sdk_location()
    if not gradle or not sdk:
        print(json.dumps({
            "deployment": "BLOCKED",
            "reason": "real Gradle and Android SDK are both required",
            "gradle_available": bool(gradle),
            "android_sdk_available": bool(sdk),
            "apk_installed": False,
        }))
        return 2

    adb = shutil.which("adb")
    if not adb:
        print(json.dumps({
            "deployment": "BLOCKED",
            "reason": "adb executable unavailable",
            "apk_installed": False,
        }))
        return 2

    started_ns = time.time_ns()
    build = runner.execute({
        "id": "deploy-real-assemble-debug",
        "name": "Fresh real Gradle assembleDebug before device install",
        "command": [gradle, *GRADLE_TASK],
        "_resolved_cwd": runner.ROOT,
        "timeout_seconds": TIMEOUT_SECONDS,
    }, env=sdk_environment(sdk))
    if build["status"] != "PASS":
        print(json.dumps({
            "deployment": "FAIL",
            "stage": "real_gradle_build",
            "status": build["status"],
            "classification": build["classification"],
            "exit_code": build["exit_code"],
            "output": build["output"],
            "apk_installed": False,
        }, ensure_ascii=False))
        return 1

    if not is_fresh_valid_apk(APK, started_ns):
        print(json.dumps({
            "deployment": "FAIL",
            "stage": "artifact_verification",
            "reason": "successful build did not produce a fresh, structurally valid debug APK",
            "apk_installed": False,
        }))
        return 1

    install = runner.execute({
        "id": "deploy-adb-install-debug",
        "name": "Install freshly built debug APK on explicitly opted-in device",
        "command": [adb, "install", "-r", str(APK)],
        "_resolved_cwd": runner.ROOT,
        "timeout_seconds": 180,
    })
    print(json.dumps({
        "deployment": "PASS" if install["status"] == "PASS" else "FAIL",
        "stage": "adb_install",
        "status": install["status"],
        "classification": install["classification"],
        "exit_code": install["exit_code"],
        "output": install["output"],
        "apk_installed": install["status"] == "PASS",
        "apk": str(APK.relative_to(runner.ROOT)),
    }, ensure_ascii=False))
    return 0 if install["status"] == "PASS" else 1


if __name__ == "__main__":
    raise SystemExit(main())
