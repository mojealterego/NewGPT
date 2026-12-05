import os
import subprocess
import tempfile
import threading
import json
import unittest
import zipfile
from unittest.mock import patch
from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import runner
import deploy_debug
import android_validation


class RunnerContractTests(unittest.TestCase):
    def action(self, command, **extra):
        return {"id": "test-action", "command": command, "_resolved_cwd": runner.ROOT,
                "timeout_seconds": 3, **extra}

    def test_environment_fault_simulator_reports_pass(self):
        simulator = runner.ROOT / "tools" / "internal-ci" / "simulate_environment.py"
        self.assertTrue(simulator.is_file(), "environment simulator must be checked in")
        proc = subprocess.run(
            [sys.executable, str(simulator)],
            cwd=runner.ROOT,
            stdin=subprocess.DEVNULL,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            text=True,
            encoding="utf-8",
            errors="replace",
            timeout=45,
            check=False,
            shell=False,
        )
        self.assertEqual(proc.returncode, 0, proc.stderr[-4000:])
        result = json.loads(proc.stdout)
        self.assertEqual(result["result"], "PASS")
        self.assertFalse(result["github_actions_used"])
        self.assertFalse(result["external_services_used"])
        scenario_names = {
            item.get("simulation") for item in result["simulations"]
        }
        self.assertEqual(scenario_names, {
            "missing-executable",
            "timeout",
            "secret-redaction",
            "pipeline-exit-report-integrity",
            "atomic-concurrent-report-writers",
            "unavailable-gradle-android-sdk-adapter",
            "atomic-report-performance",
            "fail-closed-contract",
        })
        self.assertEqual(len(result["simulations"]), len(scenario_names))
        report_sim = next(
            item for item in result["simulations"]
            if item.get("simulation") == "pipeline-exit-report-integrity"
        )
        self.assertTrue(report_sim["report_path_containment_checked"])
        gradle_sim = next(
            item for item in result["simulations"]
            if item.get("simulation") == "unavailable-gradle-android-sdk-adapter"
        )
        self.assertFalse(gradle_sim["actual_android_compile_performed"])
        self.assertEqual(gradle_sim["tasks_contract_checked"], ["testDebugUnitTest", "assembleDebug"])

    def test_sdk_root_is_used_when_android_home_is_invalid(self):
        with tempfile.TemporaryDirectory() as temp:
            sdk = Path(temp) / "sdk-root"
            sdk.mkdir()
            invalid_home = Path(temp) / "missing-home"
            with patch.dict(os.environ, {
                "ANDROID_HOME": str(invalid_home),
                "ANDROID_SDK_ROOT": str(sdk),
            }):
                self.assertEqual(android_validation.sdk_location(), sdk.resolve())

    def test_real_gradle_receives_resolved_sdk_environment(self):
        with tempfile.TemporaryDirectory() as temp:
            sdk = Path(temp).resolve()
            result = {
                "id": "android-real-assembleDebug", "name": "Actual Gradle assembleDebug",
                "status": "PASS", "classification": None, "exit_code": 0,
                "duration_seconds": 0.1, "output": "",
            }
            with patch.object(android_validation.runner, "execute", return_value=result) as execute, \
                 patch("builtins.print"):
                self.assertEqual(android_validation.run_real_gradle("assembleDebug", "gradle", sdk), 0)
            env = execute.call_args.kwargs["env"]
            self.assertEqual(env["ANDROID_HOME"], str(sdk))
            self.assertEqual(env["ANDROID_SDK_ROOT"], str(sdk))
            self.assertEqual(execute.call_args.args[0]["command"][-1], "assembleDebug")

    def test_android_validation_adapter_simulates_missing_toolchain_honestly(self):
        adapter = runner.ROOT / "tools" / "internal-ci" / "android_validation.py"
        self.assertTrue(adapter.is_file(), "Android validation adapter must exist")
        env = os.environ.copy()
        env["NEWGPT_FORCE_ANDROID_SIMULATION"] = "1"
        for task in ("testDebugUnitTest", "assembleDebug"):
            proc = subprocess.run(
                [sys.executable, str(adapter), task],
                cwd=runner.ROOT,
                env=env,
                stdin=subprocess.DEVNULL,
                stdout=subprocess.PIPE,
                stderr=subprocess.PIPE,
                text=True,
                encoding="utf-8",
                errors="replace",
                timeout=20,
                check=False,
                shell=False,
            )
            self.assertEqual(proc.returncode, 0, proc.stderr[-3000:])
            payload = json.loads(proc.stdout)
            self.assertEqual(payload["validation"], "ENGINEERING_SIMULATION")
            self.assertEqual(payload["result"], "PASS")
            self.assertEqual(payload["actual_execution_status"], "BLOCKED")
            self.assertFalse(payload["actual_android_compile_performed"])
            self.assertFalse(payload["apk_generated"])
            self.assertTrue(payload["simulated_argv_exact_match"])

    def test_summary_has_machine_readable_overall_result(self):
        passed = runner.summarize([
            {"status": "PASS"},
            {"status": "SKIPPED", "classification": "OPT_IN_REQUIRED"},
        ])
        self.assertEqual(passed, {
            "result": "PASS", "total": 2, "passed": 1,
            "failed": 0, "blocked": 0, "skipped": 1, "invalid": 0,
        })
        required_skip = runner.summarize([
            {"status": "PASS"},
            {"status": "SKIPPED", "classification": "UPSTREAM_ACTION_FAILED"},
        ])
        self.assertEqual(required_skip["result"], "FAIL")
        self.assertEqual(required_skip["failed"], 1)
        opt_in_only = runner.summarize([
            {"status": "SKIPPED", "classification": "OPT_IN_REQUIRED"},
        ])
        self.assertEqual(opt_in_only["result"], "FAIL")
        failed = runner.summarize([{"status": "PASS"}, {"status": "BLOCKED"}])
        self.assertEqual(failed["result"], "FAIL")
        self.assertEqual(failed["blocked"], 1)

    def test_empty_pipeline_fails_closed(self):
        summary = runner.summarize([])
        self.assertEqual(summary["result"], "FAIL")
        self.assertEqual(summary["total"], 0)

    def test_unknown_action_status_fails_closed(self):
        summary = runner.summarize([{"status": "PASS"}, {"status": "SUCCEEDED"}])
        self.assertEqual(summary["result"], "FAIL")
        self.assertEqual(summary["failed"], 1)
        self.assertEqual(summary["invalid"], 1)

    def test_summary_rejects_non_string_and_unhashable_statuses(self):
        for malformed in (None, 7, [], {}, ["PASS"]):
            with self.subTest(status=malformed):
                summary = runner.summarize([
                    {"status": "PASS"},
                    {"status": malformed},
                ])
                self.assertEqual(summary["result"], "FAIL")
                self.assertEqual(summary["invalid"], 1)
                self.assertEqual(summary["failed"], 1)

    def test_atomic_report_persistence_is_safe_for_concurrent_writers(self):
        with tempfile.TemporaryDirectory(dir=runner.ROOT) as temp:
            report_dir = Path(temp)
            failures = []

            def write_report(index):
                try:
                    runner.persist_report(report_dir, {"writer": index, "payload": "complete"})
                except Exception as exc:
                    failures.append(exc)

            threads = [threading.Thread(target=write_report, args=(i,)) for i in range(12)]
            for thread in threads:
                thread.start()
            for thread in threads:
                thread.join()

            self.assertEqual(failures, [])
            report = json.loads((report_dir / "latest.json").read_text(encoding="utf-8"))
            self.assertIn(report["writer"], range(12))
            self.assertEqual(report["payload"], "complete")
            self.assertEqual(list(report_dir.glob(".latest-*.json.tmp")), [])

    @unittest.skipUnless(os.name == "posix", "directory fsync is POSIX-specific")
    def test_atomic_report_fsyncs_parent_directory_after_replace(self):
        with tempfile.TemporaryDirectory(dir=runner.ROOT) as temp:
            report_dir = Path(temp)
            with patch.object(runner.os, "fsync", wraps=os.fsync) as fsync:
                runner.persist_report(report_dir, {"durable": True})
            self.assertEqual(fsync.call_count, 2)
            self.assertTrue(json.loads((report_dir / "latest.json").read_text())["durable"])

    def test_report_replace_failure_preserves_previous_report_and_cleans_temp(self):
        with tempfile.TemporaryDirectory(dir=runner.ROOT) as temp:
            report_dir = Path(temp)
            target = report_dir / "latest.json"
            target.write_text('{"previous": true}\\n', encoding="utf-8")

            with patch.object(runner.os, "replace", side_effect=OSError("simulated filesystem failure")):
                with self.assertRaises(OSError):
                    runner.persist_report(report_dir, {"new": True})

            self.assertEqual(target.read_text(encoding="utf-8"), '{"previous": true}\\n')
            self.assertEqual(list(report_dir.glob(".latest-*.json.tmp")), [])

    def test_git_metadata_is_safe_when_git_is_unavailable(self):
        with patch.object(runner.subprocess, "run", side_effect=FileNotFoundError):
            metadata = runner.git_metadata()
        self.assertEqual(metadata, {"revision": None, "branch": None, "working_tree_dirty": None})

    def test_repository_pipeline_configuration_is_valid_and_fail_closed(self):
        actions = runner.load_config(runner.ROOT / "tools/internal-ci/actions.json")
        action_ids = [action["id"] for action in actions]
        self.assertEqual(action_ids[:5], ["runner-source-syntax", "runner-contract-tests", "runner-environment-simulations", "android-jvm-tests", "debug-build"])
        deployment = actions[-1]
        self.assertEqual(deployment["opt_in_flag"], "deploy-device")
        self.assertTrue(deployment["requires_success"])
        self.assertEqual(deployment["command"], [
            "python3", "tools/internal-ci/deploy_debug.py"
        ])
        self.assertEqual(deployment["timeout_seconds"], 2700)

    def test_deploy_adapter_blocks_without_real_toolchain(self):
        with patch.object(deploy_debug.shutil, "which", return_value=None), \
             patch.object(deploy_debug, "sdk_location", return_value=None), \
             patch.object(deploy_debug.runner, "execute") as execute:
            self.assertEqual(deploy_debug.main(), 2)
        execute.assert_not_called()

    def test_deploy_adapter_never_installs_stale_apk_after_build(self):
        with tempfile.TemporaryDirectory() as temp:
            apk = Path(temp) / "app-debug.apk"
            apk.write_bytes(b"stale artifact")
            os.utime(apk, ns=(1, 1))
            passed = {
                "status": "PASS", "classification": None, "exit_code": 0,
                "output": "BUILD SUCCESSFUL",
            }
            with patch.object(deploy_debug, "APK", apk), \
                 patch.object(deploy_debug.shutil, "which", side_effect=["gradle", "adb"]), \
                 patch.object(deploy_debug, "sdk_location", return_value=Path(temp)), \
                 patch.object(deploy_debug.time, "time_ns", return_value=100), \
                 patch.object(deploy_debug.runner, "execute", return_value=passed) as execute:
                self.assertEqual(deploy_debug.main(), 1)
            execute.assert_called_once()
            self.assertEqual(execute.call_args.args[0]["command"][0], "gradle")

    def test_deploy_adapter_installs_only_after_fresh_real_build(self):
        with tempfile.TemporaryDirectory() as temp:
            apk = Path(temp) / "app-debug.apk"
            with zipfile.ZipFile(apk, "w") as archive:
                archive.writestr("AndroidManifest.xml", b"manifest fixture")
                archive.writestr("classes.dex", b"dex fixture")
            build = {
                "status": "PASS", "classification": None, "exit_code": 0,
                "output": "BUILD SUCCESSFUL",
            }
            install = {
                "status": "PASS", "classification": None, "exit_code": 0,
                "output": "Success",
            }
            with patch.object(deploy_debug, "APK", apk), \
                 patch.object(deploy_debug.shutil, "which", side_effect=["gradle", "adb"]), \
                 patch.object(deploy_debug, "sdk_location", return_value=Path(temp)), \
                 patch.object(deploy_debug.time, "time_ns", return_value=0), \
                 patch.object(deploy_debug.runner, "execute", side_effect=[build, install]) as execute:
                self.assertEqual(deploy_debug.main(), 0)
            self.assertEqual(execute.call_count, 2)
            gradle_action = execute.call_args_list[0].args[0]
            gradle_env = execute.call_args_list[0].kwargs["env"]
            self.assertEqual(gradle_env["ANDROID_HOME"], str(Path(temp).resolve()))
            self.assertEqual(gradle_env["ANDROID_SDK_ROOT"], str(Path(temp).resolve()))
            self.assertEqual(gradle_action["command"][0], "gradle")
            install_action = execute.call_args_list[1].args[0]
            self.assertEqual(install_action["command"], ["adb", "install", "-r", str(apk)])

    def test_deploy_adapter_rejects_fresh_corrupt_apk(self):
        with tempfile.TemporaryDirectory() as temp:
            apk = Path(temp) / "app-debug.apk"
            apk.write_bytes(b"not a zip")
            passed = {
                "status": "PASS", "classification": None, "exit_code": 0,
                "output": "BUILD SUCCESSFUL",
            }
            with patch.object(deploy_debug, "APK", apk), \
                 patch.object(deploy_debug.shutil, "which", side_effect=["gradle", "adb"]), \
                 patch.object(deploy_debug, "sdk_location", return_value=Path(temp)), \
                 patch.object(deploy_debug.time, "time_ns", return_value=0), \
                 patch.object(deploy_debug.runner, "execute", return_value=passed) as execute:
                self.assertEqual(deploy_debug.main(), 1)
            execute.assert_called_once()

    def test_deploy_adapter_does_not_install_when_gradle_fails(self):
        with tempfile.TemporaryDirectory() as temp:
            apk = Path(temp) / "app-debug.apk"
            apk.write_bytes(b"stale artifact")
            failed = {
                "status": "FAIL", "classification": "COMMAND_FAILURE", "exit_code": 1,
                "output": "BUILD FAILED",
            }
            with patch.object(deploy_debug, "APK", apk), \
                 patch.object(deploy_debug.shutil, "which", side_effect=["gradle", "adb"]), \
                 patch.object(deploy_debug, "sdk_location", return_value=Path(temp)), \
                 patch.object(deploy_debug.time, "time_ns", return_value=0), \
                 patch.object(deploy_debug.runner, "execute", return_value=failed) as execute:
                self.assertEqual(deploy_debug.main(), 1)
            execute.assert_called_once()

    def test_apk_validation_rejects_symlinked_artifact(self):
        with tempfile.TemporaryDirectory() as temp:
            target = Path(temp) / "real.apk"
            with zipfile.ZipFile(target, "w") as archive:
                archive.writestr("AndroidManifest.xml", b"manifest")
            link = Path(temp) / "app-debug.apk"
            try:
                link.symlink_to(target)
            except (OSError, NotImplementedError):
                self.skipTest("symlinks are unavailable on this platform")
            self.assertFalse(deploy_debug.is_fresh_valid_apk(link, 0))

    def test_apk_validation_rejects_duplicate_manifest_and_oversize(self):
        with tempfile.TemporaryDirectory() as temp:
            duplicate = Path(temp) / "duplicate.apk"
            with zipfile.ZipFile(duplicate, "w") as archive:
                archive.writestr("AndroidManifest.xml", b"one")
                archive.writestr("AndroidManifest.xml", b"two")
            self.assertFalse(deploy_debug.is_fresh_valid_apk(duplicate, 0))

            oversized = Path(temp) / "oversized.apk"
            with oversized.open("wb") as stream:
                stream.seek(deploy_debug.MAX_APK_BYTES)
                stream.write(b"x")
            self.assertFalse(deploy_debug.is_fresh_valid_apk(oversized, 0))

    def test_apk_validation_rejects_unsupported_compression(self):
        with tempfile.TemporaryDirectory() as temp:
            apk = Path(temp) / "unsupported.apk"
            with zipfile.ZipFile(apk, "w", compression=zipfile.ZIP_STORED) as archive:
                archive.writestr("AndroidManifest.xml", b"manifest")
            raw = bytearray(apk.read_bytes())
            local_header = raw.find(bytes.fromhex("504b0304"))
            central_header = raw.find(bytes.fromhex("504b0102"))
            self.assertGreaterEqual(local_header, 0)
            self.assertGreaterEqual(central_header, 0)
            raw[local_header + 8:local_header + 10] = (99).to_bytes(2, "little")
            raw[central_header + 10:central_header + 12] = (99).to_bytes(2, "little")
            apk.write_bytes(raw)
            self.assertFalse(deploy_debug.is_fresh_valid_apk(apk, 0))

    def test_deploy_adapter_rejects_fresh_corrupt_apk(self):
        with tempfile.TemporaryDirectory() as temp:
            apk = Path(temp) / "app-debug.apk"
            apk.write_bytes(b"not a zip")
            passed = {
                "status": "PASS", "classification": None, "exit_code": 0,
                "output": "BUILD SUCCESSFUL",
            }
            with patch.object(deploy_debug, "APK", apk), \
                 patch.object(deploy_debug.shutil, "which", side_effect=["gradle", "adb"]), \
                 patch.object(deploy_debug, "sdk_location", return_value=Path(temp)), \
                 patch.object(deploy_debug.time, "time_ns", return_value=0), \
                 patch.object(deploy_debug.runner, "execute", return_value=passed) as execute:
                self.assertEqual(deploy_debug.main(), 1)
            execute.assert_called_once()

    def test_deploy_adapter_does_not_install_when_gradle_fails(self):
        with tempfile.TemporaryDirectory() as temp:
            apk = Path(temp) / "app-debug.apk"
            apk.write_bytes(b"stale artifact")
            failure = {
                "status": "FAIL", "classification": "COMMAND_FAILURE", "exit_code": 1,
                "output": "BUILD FAILED",
            }
            with patch.object(deploy_debug, "APK", apk), \
                 patch.object(deploy_debug.shutil, "which", side_effect=["gradle", "adb"]), \
                 patch.object(deploy_debug, "sdk_location", return_value=Path(temp)), \
                 patch.object(deploy_debug.time, "time_ns", return_value=0), \
                 patch.object(deploy_debug.runner, "execute", return_value=failure) as execute:
                self.assertEqual(deploy_debug.main(), 1)
            execute.assert_called_once()

    def test_device_deployment_requires_opt_in_and_all_checks_pass(self):
        action = {"id": "device", "opt_in_flag": "deploy-device", "requires_success": True}
        passed = [{"status": "PASS"}]
        failed = [{"status": "FAIL"}]
        self.assertEqual(runner.skip_reason(action, False, passed), "OPT_IN_REQUIRED")
        self.assertEqual(runner.skip_reason(action, True, failed), "UPSTREAM_ACTION_FAILED")
        self.assertIsNone(runner.skip_reason(action, True, passed))

    def test_main_exit_code_fails_closed_for_unknown_status(self):
        with patch.object(runner, "execute", return_value={
            "id": "injected", "name": "injected", "status": "SUCCEEDED",
            "classification": None, "exit_code": 0, "duration_seconds": 0.0,
            "output": "",
        }), patch.object(runner, "persist_report", return_value=runner.ROOT / "report.json"), \
             patch.object(sys, "argv", ["runner.py"]):
            self.assertEqual(runner.main(), 1)

    def test_command_success_and_failure_are_reported(self):
        success = runner.execute(self.action(["python3", "-c", "print('ok')"]))
        failure = runner.execute(self.action(["python3", "-c", "raise SystemExit(7)"]))
        self.assertEqual(success["status"], "PASS")
        self.assertEqual(success["output"].strip(), "ok")
        self.assertEqual(failure["status"], "FAIL")
        self.assertEqual(failure["exit_code"], 7)

    def test_invalid_argv_is_reported_instead_of_crashing_runner(self):
        result = runner.execute(self.action(["python3", "\x00"]))
        self.assertEqual(result["status"], "FAIL")
        self.assertEqual(result["classification"], "EXECUTION_ERROR")

    def test_missing_executable_is_blocked_not_crashed(self):
        result = runner.execute(self.action(["newgpt-command-that-does-not-exist"]))
        self.assertEqual(result["status"], "BLOCKED")
        self.assertEqual(result["classification"], "TOOL_UNAVAILABLE")

    @unittest.skipUnless(os.name == "posix", "process-group behavior is POSIX-specific")
    def test_timeout_kills_descendants_holding_output_pipe(self):
        with tempfile.TemporaryDirectory() as temp:
            child_pid_file = Path(temp) / "child.pid"
            child_code = "import time; time.sleep(20)"
            parent_code = (
                "import subprocess,sys,time; "
                "child=subprocess.Popen([sys.executable,'-c'," + repr(child_code) + "]); "
                "open(" + repr(str(child_pid_file)) + ",'w').write(str(child.pid)); "
                "time.sleep(20)"
            )
            started = runner.time.monotonic()
            result = runner.execute(self.action(
                ["python3", "-c", parent_code], timeout_seconds=3.0
            ))
            elapsed = runner.time.monotonic() - started
            self.assertEqual(result["classification"], "TIMEOUT")
            self.assertLess(elapsed, 6.0)
            self.assertTrue(child_pid_file.is_file())

    def test_timeout_is_terminal_and_reportable(self):
        result = runner.execute(self.action(["python3", "-c", "import time; time.sleep(5)"]))
        self.assertEqual(result["status"], "FAIL")
        self.assertEqual(result["classification"], "TIMEOUT")
        self.assertEqual(result["exit_code"], 124)

    def test_subprocess_output_is_bounded_to_log_tail(self):
        result = runner.execute(self.action([
            "python3", "-c",
            "import sys; sys.stdout.write('A' * 2000000); sys.stdout.flush()"
        ]))
        self.assertEqual(result["status"], "PASS")
        self.assertLessEqual(len(result["output"]), runner.MAX_LOG_CHARS)
        self.assertEqual(result["output"], "A" * runner.MAX_LOG_CHARS)

    @unittest.skipUnless(os.name == "posix", "process-group behavior is POSIX-specific")
    def test_timeout_covers_descendant_pipe_after_parent_exits(self):
        with tempfile.TemporaryDirectory() as temp:
            child_pid_file = Path(temp) / "child.pid"
            child_code = "import time; time.sleep(20)"
            parent_code = (
                "import subprocess,sys; "
                "child=subprocess.Popen([sys.executable,'-c'," + repr(child_code) + "]); "
                "open(" + repr(str(child_pid_file)) + ",'w').write(str(child.pid))"
            )
            started = runner.time.monotonic()
            result = runner.execute(self.action(
                ["python3", "-c", parent_code], timeout_seconds=2.0
            ))
            self.assertEqual(result["classification"], "TIMEOUT")
            self.assertLess(runner.time.monotonic() - started, 5.0)
            self.assertTrue(child_pid_file.is_file())


    def test_sensitive_environment_values_are_redacted(self):
        secret = "CI_SECRET_VALUE_93"
        output = runner.redact("credential=" + secret, {"MY_SECRET": secret})
        self.assertNotIn(secret, output)
        self.assertIn("[REDACTED]", output)

    def test_config_rejects_shell_string_and_path_escape(self):
        with tempfile.TemporaryDirectory(dir=runner.ROOT) as temp:
            config = Path(temp) / "actions.json"
            config.write_text("[]", encoding="utf-8")
            with self.assertRaises(ValueError):
                runner.load_config(config)
            config.write_text('{"actions":[{"id":"unsafe","command":"echo unsafe"}]}', encoding="utf-8")
            with self.assertRaises(ValueError):
                runner.load_config(config)
            config.write_text('{"actions":[{"id":"escape","command":["python3"],"cwd":"../../"}]}', encoding="utf-8")
            with self.assertRaises(ValueError):
                runner.load_config(config)

    def test_config_rejects_working_directory_symlink_escape(self):
        with tempfile.TemporaryDirectory(dir=runner.ROOT) as temp, \
             tempfile.TemporaryDirectory() as outside:
            root = Path(temp)
            config = root / "actions.json"
            link = root / "outside"
            try:
                link.symlink_to(Path(outside), target_is_directory=True)
            except (OSError, NotImplementedError):
                self.skipTest("directory symlinks are unavailable")
            config.write_text(json.dumps({"actions": [{
                "id": "cwd-link-escape", "command": ["python3"], "cwd": str(link)
            }]}), encoding="utf-8")
            with self.assertRaises(ValueError):
                runner.load_config(config)

    def test_config_rejects_symlink_loop_in_action_working_directory(self):
        with tempfile.TemporaryDirectory(dir=runner.ROOT) as temp:
            root = Path(temp)
            config = root / "actions.json"
            loop = root / "loop"
            try:
                loop.symlink_to(loop, target_is_directory=True)
            except (OSError, NotImplementedError):
                self.skipTest("directory symlinks are unavailable")
            config.write_text(json.dumps({"actions": [{
                "id": "cwd-loop", "command": ["python3"], "cwd": str(loop)
            }]}), encoding="utf-8")
            with self.assertRaises(ValueError):
                runner.load_config(config)

    def test_config_action_names_are_bounded_and_secret_redacted(self):
        with tempfile.TemporaryDirectory(dir=runner.ROOT) as temp:
            config = Path(temp) / "actions.json"
            config.write_text(json.dumps({"actions": [{
                "id": "safe-name", "name": "build credential-value-xyz",
                "command": ["python3"],
            }]}), encoding="utf-8")
            with patch.dict(os.environ, {"BUILD_SECRET": "credential-value-xyz"}):
                actions = runner.load_config(config)
            self.assertNotIn("credential-value-xyz", actions[0]["name"])
            self.assertIn("[REDACTED]", actions[0]["name"])

    def test_config_rejects_control_or_unbounded_action_names(self):
        with tempfile.TemporaryDirectory(dir=runner.ROOT) as temp:
            config = Path(temp) / "actions.json"
            for name in ("bad" + chr(10) + "name", "x" * 161, 17, "bad" + chr(0xD800)):
                config.write_text(json.dumps({"actions": [{
                    "id": "invalid-name", "name": name, "command": ["python3"],
                }]}), encoding="utf-8")
                with self.assertRaises(ValueError):
                    runner.load_config(config)

    def test_config_bounds_file_actions_argv_and_cwd_inputs(self):
        with tempfile.TemporaryDirectory(dir=runner.ROOT) as temp:
            config = Path(temp) / "actions.json"
            config.write_text(json.dumps({"actions": [
                {"id": f"action-{i}", "command": ["python3"]}
                for i in range(runner.MAX_ACTIONS + 1)
            ]}), encoding="utf-8")
            with self.assertRaises(ValueError):
                runner.load_config(config)

            invalid_commands = (
                ["python3", "x" * (runner.MAX_ARG_CHARS + 1)],
                ["python3", chr(0) + "bad"],
                ["python3", "bad" + chr(0xD800)],
                ["python3"] * (runner.MAX_ARGV_ITEMS + 1),
                ["python3"] + ["a" * runner.MAX_ARG_CHARS] * 8,
            )
            for index, command in enumerate(invalid_commands):
                config.write_text(json.dumps({"actions": [{
                    "id": f"argv-{index}", "command": command
                }]}), encoding="utf-8")
                with self.assertRaises(ValueError):
                    runner.load_config(config)

            for index, cwd in enumerate(("x" * (runner.MAX_CWD_CHARS + 1), "bad" + chr(10), "bad" + chr(0xD800))):
                config.write_text(json.dumps({"actions": [{
                    "id": f"cwd-{index}", "command": ["python3"], "cwd": cwd
                }]}), encoding="utf-8")
                with self.assertRaises(ValueError):
                    runner.load_config(config)

            config.write_text(" " * (runner.MAX_CONFIG_BYTES + 1), encoding="utf-8")
            with self.assertRaises(ValueError):
                runner.load_config(config)

    def test_duplicate_ids_and_invalid_timeout_are_rejected(self):
        with tempfile.TemporaryDirectory(dir=runner.ROOT) as temp:
            config = Path(temp) / "actions.json"
            config.write_text('{"actions":[{"id":"same","command":["python3"]},{"id":"same","command":["python3"]}]}', encoding="utf-8")
            with self.assertRaises(ValueError):
                runner.load_config(config)
            config.write_text('{"actions":[{"id":"too-long","command":["python3"],"timeout_seconds":99999}]}', encoding="utf-8")
            with self.assertRaises(ValueError):
                runner.load_config(config)


    def test_redaction_handles_bearer_without_authorization_label(self):
        token = "bare-bearer-secret_123.abc"
        output = runner.redact("provider emitted Bearer " + token, {})
        self.assertNotIn(token, output)
        self.assertEqual(output, "provider emitted Bearer [REDACTED]")

    def test_redaction_handles_bearer_and_inline_credentials(self):
        output = runner.redact(
            "Authorization: Bearer bearer-secret-777 api_key=inline-secret-888",
            {"UNRELATED_VALUE": "not-a-secret"},
        )
        self.assertNotIn("bearer-secret-777", output)
        self.assertNotIn("inline-secret-888", output)
        self.assertIn("[REDACTED]", output)

    def test_secret_split_at_log_tail_boundary_is_redacted(self):
        secret = "BOUNDARY_SECRET_" + "q" * 96
        code = (
            "import os,sys; sys.stdout.write('P'*"
            + str(runner.MAX_LOG_CHARS - 10)
            + "+os.environ['CI_SECRET']+'S'*"
            + str(runner.MAX_LOG_CHARS - 20)
            + ")"
        )
        boundary_env = os.environ.copy()
        boundary_env["CI_SECRET"] = secret
        result = runner.execute(
            self.action([sys.executable, "-c", code]),
            env=boundary_env,
        )
        self.assertEqual(result["status"], "PASS")
        self.assertNotIn(secret, result["output"])
        self.assertNotIn(secret[20:], result["output"])
        self.assertLessEqual(len(result["output"]), runner.MAX_LOG_CHARS)

    def test_bearer_prefix_survives_log_tail_boundary(self):
        token = "b" * 70 + "_" + "c" * 70 + ".signature"
        code = (
            "import sys; sys.stdout.write('P'*"
            + str(runner.MAX_LOG_CHARS - 10)
            + "+'Bearer " + token + "'+'S'*"
            + str(runner.MAX_LOG_CHARS - 20)
            + ")"
        )
        result = runner.execute(self.action([sys.executable, "-c", code]), env=os.environ.copy())
        self.assertEqual(result["status"], "PASS")
        self.assertNotIn(token, result["output"])
        self.assertNotIn(token[60:], result["output"])

    def test_redaction_suppresses_logs_when_environment_secret_exceeds_bound(self):
        output = runner.redact("possibly partial token output", {
            "DEPLOY_SECRET": "z" * (runner.MAX_ENV_SECRET_CHARS + 1)
        })
        self.assertNotIn("possibly partial token output", output)
        self.assertIn("output suppressed", output)

    def test_redaction_caps_output_without_exposing_tail_secrets(self):
        secret = "TAIL_SECRET_991"
        output = runner.redact("x" * (runner.MAX_LOG_CHARS + 10) + secret,
                               {"BUILD_SECRET": secret})
        self.assertLessEqual(len(output), runner.MAX_LOG_CHARS)
        self.assertNotIn(secret, output)

    def test_timeout_boolean_is_rejected_as_non_integer_duration(self):
        with tempfile.TemporaryDirectory(dir=runner.ROOT) as temp:
            config = Path(temp) / "actions.json"
            config.write_text(
                '{"actions":[{"id":"bool-timeout","command":["python3"],"timeout_seconds":true}]}',
                encoding="utf-8",
            )
            with self.assertRaises(ValueError):
                runner.load_config(config)


    def test_redaction_covers_short_secrets_and_access_credentials(self):
        output = runner.redact(
            "access_key=access-secret credential=credential-secret",
            {"AWS_ACCESS_KEY_ID": "abc", "SERVICE_CREDENTIAL": "credential-secret"},
        )
        self.assertNotIn("abc", output)
        self.assertNotIn("access-secret", output)
        self.assertNotIn("credential-secret", output)
        self.assertIn("[REDACTED]", output)


    def test_environment_secret_redaction_handles_json_escaped_values(self):
        secret = 'quote" slash\\ newline' + chr(10) + " snowman ☃"
        raw = json.dumps({"unlabelled_value": secret}, ensure_ascii=True)
        cleaned = runner.redact(raw, {"SERVICE_TOKEN": secret})
        self.assertNotIn(secret, cleaned)
        self.assertNotIn(json.dumps(secret, ensure_ascii=True)[1:-1], cleaned)
        self.assertEqual(json.loads(cleaned), {"unlabelled_value": "[REDACTED]"})

    def test_redaction_handles_surrogate_secret_via_ascii_json_escape(self):
        secret = "unpaired" + chr(0xD800) + "surrogate"
        raw = json.dumps({"unlabelled": secret}, ensure_ascii=True)
        cleaned = runner.redact(raw, {"SERVICE_TOKEN": secret})
        self.assertEqual(json.loads(cleaned), {"unlabelled": "[REDACTED]"})

    def test_redaction_handles_quoted_json_credentials_and_bearer_tokens(self):
        output = runner.redact(
            '{"authorization":"Bearer json-bearer-secret",'
            '"api_key":"json-api-secret","password":"json-password-secret"}',
            {},
        )
        self.assertNotIn("json-bearer-secret", output)
        self.assertNotIn("json-api-secret", output)
        self.assertNotIn("json-password-secret", output)
        self.assertEqual(output.count("[REDACTED]"), 3)
        parsed = json.loads(output)
        self.assertEqual(parsed["authorization"], "Bearer [REDACTED]")
        self.assertEqual(parsed["api_key"], "[REDACTED]")
        self.assertEqual(parsed["password"], "[REDACTED]")


    def test_outside_report_path_is_rejected_before_actions_execute(self):
        with patch.object(runner, "execute") as execute, \
             patch.object(sys, "argv", ["runner.py", "--report-dir", "../../outside"]):
            self.assertEqual(runner.main(), 2)
        execute.assert_not_called()


    def test_report_directory_symlink_escape_is_rejected_before_actions(self):
        with tempfile.TemporaryDirectory(dir=runner.ROOT) as temp, \
             tempfile.TemporaryDirectory() as outside:
            link = Path(temp) / "report-outside"
            try:
                link.symlink_to(Path(outside), target_is_directory=True)
            except (OSError, NotImplementedError):
                self.skipTest("directory symlinks are unavailable")
            with patch.object(runner, "execute") as execute, \
                 patch.object(sys, "argv", ["runner.py", "--report-dir", str(link)]):
                self.assertEqual(runner.main(), 2)
            execute.assert_not_called()

    def test_report_directory_nul_is_rejected_before_actions(self):
        with patch.object(runner, "execute") as execute, \
             patch.object(sys, "argv", ["runner.py", "--report-dir", chr(0)]):
            self.assertEqual(runner.main(), 2)
        execute.assert_not_called()

    def test_report_directory_symlink_loop_is_rejected_before_actions(self):
        with tempfile.TemporaryDirectory(dir=runner.ROOT) as temp:
            loop = Path(temp) / "report-loop"
            try:
                loop.symlink_to(loop, target_is_directory=True)
            except (OSError, NotImplementedError):
                self.skipTest("directory symlinks are unavailable")
            with patch.object(runner, "execute") as execute, \
                 patch.object(sys, "argv", ["runner.py", "--report-dir", str(loop)]):
                self.assertEqual(runner.main(), 2)
            execute.assert_not_called()

    def test_report_persistence_failure_forces_nonzero_pipeline_exit(self):
        passing = {
            "id": "injected", "name": "injected", "status": "PASS",
            "classification": None, "exit_code": 0, "duration_seconds": 0.0,
            "output": "",
        }
        with patch.object(runner, "execute", return_value=passing), \
             patch.object(runner, "persist_report", side_effect=OSError("disk unavailable")), \
             patch.object(sys, "argv", ["runner.py"]):
            self.assertEqual(runner.main(), 1)


    def test_redaction_handles_prefixed_oauth_and_client_credentials(self):
        raw = (
            '{"client_secret":"client-secret-value",'
            '"refresh_token":"refresh-token-value",'
            '"id_token":"identity-token-value"}'
        )
        output = runner.redact(raw, {})
        self.assertNotIn("client-secret-value", output)
        self.assertNotIn("refresh-token-value", output)
        self.assertNotIn("identity-token-value", output)
        self.assertEqual(json.loads(output), {
            "client_secret": "[REDACTED]",
            "refresh_token": "[REDACTED]",
            "id_token": "[REDACTED]",
        })



    def test_redaction_handles_quoted_secret_values_with_whitespace(self):
        raw = '{"password":"phrase with embedded spaces","authorization":"Bearer token with spaces"}'
        output = runner.redact(raw, {})
        self.assertNotIn("phrase with embedded spaces", output)
        self.assertNotIn("token with spaces", output)
        self.assertEqual(json.loads(output), {
            "password": "[REDACTED]",
            "authorization": "Bearer [REDACTED]",
        })



if __name__ == "__main__":
    unittest.main()
