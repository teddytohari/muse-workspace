#!/usr/bin/env python3
"""Unit tests for Android CI checker scripts (check_kvm.py and check_instrumentation.py)."""

from __future__ import annotations

import os
import sys
import tempfile
import unittest

SCRIPT_DIR = os.path.dirname(os.path.abspath(__file__))
if SCRIPT_DIR not in sys.path:
    sys.path.insert(0, SCRIPT_DIR)

import check_instrumentation  # noqa: E402
import check_kvm  # noqa: E402
import run_startup_recovery_check  # noqa: E402


def _write_xml(root_dir: str, rel_path: str, content: str) -> str:
    full_path = os.path.join(root_dir, rel_path)
    os.makedirs(os.path.dirname(full_path), exist_ok=True)
    with open(full_path, "w", encoding="utf-8") as fh:
        fh.write(content)
    return full_path


def _suite_xml(
    cases: list[tuple[str, str, str]],
    *,
    tests: int | None = None,
    failures: int = 0,
    errors: int = 0,
    skipped: int = 0,
    suite_name: str = "id.ncholis.muse.Stage1",
) -> str:
    count = len(cases) if tests is None else tests
    body_lines = []
    for classname, name, inner in cases:
        if inner:
            body_lines.append(f'  <testcase classname="{classname}" name="{name}">{inner}</testcase>')
        else:
            body_lines.append(f'  <testcase classname="{classname}" name="{name}" />')
    return (
        '<?xml version="1.0" encoding="UTF-8"?>\n'
        f'<testsuite name="{suite_name}" tests="{count}" failures="{failures}" errors="{errors}" skipped="{skipped}">\n'
        + "\n".join(body_lines)
        + "\n</testsuite>\n"
    )


def _required_cases() -> list[tuple[str, str, str]]:
    cases = []
    for full in check_instrumentation.REQUIRED_TESTS:
        classname, name = full.rsplit(".", 1)
        cases.append((classname, name, ""))
    return cases


class CheckKvmTests(unittest.TestCase):
    def test_missing_kvm_device_fails(self):
        ok, msgs = check_kvm.check_kvm(
            exists_fn=lambda _: False,
            stat_fn=None,
        )
        self.assertFalse(ok)
        self.assertTrue(any("unavailable" in m for m in msgs))

    def test_unwritable_kvm_device_fails(self):
        ok, msgs = check_kvm.check_kvm(
            exists_fn=lambda _: True,
            stat_fn=None,
            access_fn=lambda _, mode: mode == os.R_OK,
        )
        self.assertFalse(ok)
        self.assertTrue(any("read/write permissions" in m for m in msgs))

    def test_missing_emulator_binary_fails(self):
        ok, msgs = check_kvm.check_kvm(
            exists_fn=lambda _: True,
            stat_fn=None,
            access_fn=lambda _, __: True,
            env={},
            which_fn=lambda _: None,
            is_executable_fn=lambda _: False,
        )
        self.assertFalse(ok)
        self.assertTrue(any("emulator binary not found" in m for m in msgs))

    def test_finds_emulator_under_android_home_and_passes(self):
        seen_cmds: list[list[str]] = []

        def fake_run(cmd):
            seen_cmds.append(list(cmd))
            return 0, "accel:\n0\nKVM (version 12) is installed and usable.\naccel"

        expected = "/sdk/emulator/emulator"
        ok, msgs = check_kvm.check_kvm(
            exists_fn=lambda _: True,
            stat_fn=None,
            access_fn=lambda _, __: True,
            env={"ANDROID_HOME": "/sdk"},
            which_fn=lambda _: None,
            is_executable_fn=lambda p: p == expected,
            run_fn=fake_run,
        )
        self.assertTrue(ok, msgs)
        self.assertEqual(seen_cmds, [[expected, "-accel-check"]])

    def test_finds_emulator_under_android_sdk_root(self):
        expected = "/alt-sdk/emulator/emulator"
        found = check_kvm.find_emulator_binary(
            env={"ANDROID_SDK_ROOT": "/alt-sdk"},
            which_fn=lambda _: None,
            is_executable_fn=lambda p: p == expected,
        )
        self.assertEqual(found, expected)

    def test_accel_check_nonzero_exit_fails(self):
        ok, msgs = check_kvm.check_kvm(
            exists_fn=lambda _: True,
            stat_fn=None,
            access_fn=lambda _, __: True,
            which_fn=lambda _: "/usr/bin/emulator",
            run_fn=lambda _: (1, "KVM is required to run this AVD."),
        )
        self.assertFalse(ok)
        self.assertTrue(any("exited with code 1" in m for m in msgs))

    def test_accel_check_zero_exit_with_permission_error_text_fails(self):
        ok, msgs = check_kvm.check_kvm(
            exists_fn=lambda _: True,
            stat_fn=None,
            access_fn=lambda _, __: True,
            which_fn=lambda _: "/usr/bin/emulator",
            run_fn=lambda _: (0, "ProbeKVM: This user doesn't have permissions to use KVM (/dev/kvm)."),
        )
        self.assertFalse(ok)
        self.assertTrue(any("not usable" in m for m in msgs))

    def test_accel_check_zero_exit_without_confirmation_fails(self):
        ok, msgs = check_kvm.check_kvm(
            exists_fn=lambda _: True,
            stat_fn=None,
            access_fn=lambda _, __: True,
            which_fn=lambda _: "/usr/bin/emulator",
            run_fn=lambda _: (0, "unknown output"),
        )
        self.assertFalse(ok)
        self.assertTrue(any("did not confirm" in m for m in msgs))


class CheckInstrumentationTests(unittest.TestCase):
    def test_requires_at_least_one_xml(self):
        with tempfile.TemporaryDirectory() as tmp:
            ok, msgs = check_instrumentation.verify_instrumentation_reports(tmp)
            self.assertFalse(ok)
            self.assertTrue(any("No connected Android test XML reports" in m for m in msgs))

    def test_malformed_xml_fails(self):
        with tempfile.TemporaryDirectory() as tmp:
            _write_xml(tmp, "TEST-bad.xml", "<testsuite><broken")
            ok, msgs = check_instrumentation.verify_instrumentation_reports(tmp)
            self.assertFalse(ok)
            self.assertTrue(any("Failed to parse XML" in m for m in msgs))

    def test_all_eight_required_tests_pass_single_file(self):
        with tempfile.TemporaryDirectory() as tmp:
            _write_xml(tmp, "flavors/beta/TEST-all.xml", _suite_xml(_required_cases()))
            ok, msgs = check_instrumentation.verify_instrumentation_reports(tmp)
            self.assertTrue(ok, msgs)
            self.assertEqual(len(check_instrumentation.REQUIRED_TESTS), 8)

    def test_all_eight_required_tests_pass_multiple_files(self):
        cases = _required_cases()
        with tempfile.TemporaryDirectory() as tmp:
            _write_xml(tmp, "TEST-part1.xml", _suite_xml(cases[:4], suite_name="WebViewProfileIsolationTest"))
            _write_xml(tmp, "TEST-part2.xml", _suite_xml(cases[4:7], suite_name="AccountRemovalTest"))
            _write_xml(tmp, "TEST-part3.xml", _suite_xml(cases[7:], suite_name="LibraryShareExportTest"))
            ok, msgs = check_instrumentation.verify_instrumentation_reports(tmp)
            self.assertTrue(ok, msgs)

    def test_missing_required_test_fails(self):
        cases = _required_cases()[:-1]
        with tempfile.TemporaryDirectory() as tmp:
            _write_xml(tmp, "TEST-missing.xml", _suite_xml(cases))
            ok, msgs = check_instrumentation.verify_instrumentation_reports(tmp)
            self.assertFalse(ok)
            self.assertTrue(any("Required tests missing" in m for m in msgs))

    def test_wrong_classname_does_not_satisfy_required_test(self):
        cases = _required_cases()
        _, method = cases[0][0], cases[0][1]
        cases[0] = ("com.example.FakeTest", method, "")
        with tempfile.TemporaryDirectory() as tmp:
            _write_xml(tmp, "TEST-wrong-class.xml", _suite_xml(cases))
            ok, msgs = check_instrumentation.verify_instrumentation_reports(tmp)
            self.assertFalse(ok)
            self.assertTrue(any("Required tests missing" in m for m in msgs))

    def test_duplicate_test_same_file_fails(self):
        cases = _required_cases()
        cases.append(cases[0])
        with tempfile.TemporaryDirectory() as tmp:
            _write_xml(tmp, "TEST-dup.xml", _suite_xml(cases))
            ok, msgs = check_instrumentation.verify_instrumentation_reports(tmp)
            self.assertFalse(ok)
            self.assertTrue(any("Duplicate tests found" in m for m in msgs))

    def test_duplicate_test_across_files_fails(self):
        cases = _required_cases()
        with tempfile.TemporaryDirectory() as tmp:
            _write_xml(tmp, "TEST-a.xml", _suite_xml(cases[:4]))
            _write_xml(tmp, "TEST-b.xml", _suite_xml(cases[3:]))
            ok, msgs = check_instrumentation.verify_instrumentation_reports(tmp)
            self.assertFalse(ok)
            self.assertTrue(any("Duplicate tests found" in m for m in msgs))

    def test_failure_in_suite_attribute_fails(self):
        with tempfile.TemporaryDirectory() as tmp:
            _write_xml(tmp, "TEST-fail.xml", _suite_xml(_required_cases(), failures=1))
            ok, msgs = check_instrumentation.verify_instrumentation_reports(tmp)
            self.assertFalse(ok)
            self.assertTrue(any("zero failures, errors, or skips" in m for m in msgs))

    def test_failure_in_testcase_element_fails_even_if_suite_attr_zero(self):
        cases = _required_cases()
        c, n, _ = cases[0]
        cases[0] = (c, n, '<failure message="boom">stack</failure>')
        with tempfile.TemporaryDirectory() as tmp:
            _write_xml(tmp, "TEST-fail-el.xml", _suite_xml(cases, failures=0))
            ok, msgs = check_instrumentation.verify_instrumentation_reports(tmp)
            self.assertFalse(ok)
            self.assertTrue(any("Failures: 1" in m for m in msgs))

    def test_error_in_testcase_element_fails(self):
        cases = _required_cases()
        c, n, _ = cases[1]
        cases[1] = (c, n, '<error message="crash">trace</error>')
        with tempfile.TemporaryDirectory() as tmp:
            _write_xml(tmp, "TEST-err.xml", _suite_xml(cases, errors=0))
            ok, msgs = check_instrumentation.verify_instrumentation_reports(tmp)
            self.assertFalse(ok)
            self.assertTrue(any("Errors: 1" in m for m in msgs))

    def test_skipped_in_testcase_element_fails(self):
        cases = _required_cases()
        c, n, _ = cases[-1]
        cases[-1] = (c, n, '<skipped message="opted out" />')
        with tempfile.TemporaryDirectory() as tmp:
            _write_xml(tmp, "TEST-skip.xml", _suite_xml(cases, skipped=0))
            ok, msgs = check_instrumentation.verify_instrumentation_reports(tmp)
            self.assertFalse(ok)
            self.assertTrue(any("Skipped: 1" in m for m in msgs))

    def test_mismatched_suite_count_fails(self):
        with tempfile.TemporaryDirectory() as tmp:
            _write_xml(tmp, "TEST-mismatch.xml", _suite_xml(_required_cases(), tests=7))
            ok, msgs = check_instrumentation.verify_instrumentation_reports(tmp)
            self.assertFalse(ok)
            self.assertTrue(any("does not match testcase count" in m for m in msgs))

    def test_nine_testcases_fails(self):
        cases = _required_cases() + [("id.ncholis.muse.ExtraTest", "unexpectedExtraCase", "")]
        with tempfile.TemporaryDirectory() as tmp:
            _write_xml(tmp, "TEST-nine.xml", _suite_xml(cases))
            ok, msgs = check_instrumentation.verify_instrumentation_reports(tmp)
            self.assertFalse(ok)
            self.assertTrue(any("Expected exactly 8 executed tests, found 9." in m for m in msgs))
            self.assertTrue(any("Unexpected tests found" in m for m in msgs))

    def test_seven_testcases_fails(self):
        cases = _required_cases()[:7]
        with tempfile.TemporaryDirectory() as tmp:
            _write_xml(tmp, "TEST-seven.xml", _suite_xml(cases))
            ok, msgs = check_instrumentation.verify_instrumentation_reports(tmp)
            self.assertFalse(ok)
            self.assertTrue(any("Expected exactly 8 executed tests, found 7." in m for m in msgs))
            self.assertTrue(any("Required tests missing" in m for m in msgs))


class StartupRecoveryCheckTests(unittest.TestCase):
    def test_happy_path_runs_all_phases_in_order(self):
        calls: list[list[str]] = []
        sleeps: list[float] = []

        def fake_run(cmd):
            calls.append(list(cmd))
            if "instrument" in cmd:
                return 0, "OK (1 test)"
            if "start" in cmd:
                return 0, "Status: ok\nLaunchState: COLD"
            return 0, ""

        ok, msgs = run_startup_recovery_check.run_startup_recovery_check(
            run_fn=fake_run,
            sleep_fn=sleeps.append,
        )
        self.assertTrue(ok, msgs)
        self.assertEqual(len(calls), 4)
        self.assertIn("force-stop", calls[1])
        self.assertIn("start", calls[2])
        self.assertEqual(sleeps, [2.0])

    def test_instrument_failure_text_fails_even_with_zero_exit_code(self):
        def fake_run(cmd):
            if "instrument" in cmd:
                return 0, "FAILURES!!!\nTests run: 1,  Failures: 1"
            return 0, ""

        ok, msgs = run_startup_recovery_check.run_startup_recovery_check(
            run_fn=fake_run,
            sleep_fn=lambda _: None,
        )
        self.assertFalse(ok)
        self.assertTrue(any("did not report a passing single test" in m for m in msgs))

    def test_skipped_assumption_probe_is_rejected(self):
        def fake_run(cmd):
            if "instrument" in cmd:
                return 0, "AssumptionViolatedException\nOK (0 tests)"
            return 0, ""

        ok, msgs = run_startup_recovery_check.run_startup_recovery_check(
            run_fn=fake_run,
            sleep_fn=lambda _: None,
        )
        self.assertFalse(ok)
        self.assertTrue(any("did not report a passing single test" in m for m in msgs))

    def test_phase3_nonzero_exit_fails(self):
        call_count = 0

        def fake_run(cmd):
            nonlocal call_count
            call_count += 1
            if call_count == 4:
                return 1, "Process crashed"
            if "instrument" in cmd:
                return 0, "OK (1 test)"
            return 0, "Status: ok"

        ok, msgs = run_startup_recovery_check.run_startup_recovery_check(
            run_fn=fake_run,
            sleep_fn=lambda _: None,
        )
        self.assertFalse(ok)
        self.assertTrue(any("Phase 3" in m and "exited with code 1" in m for m in msgs))


if __name__ == "__main__":
    unittest.main()
