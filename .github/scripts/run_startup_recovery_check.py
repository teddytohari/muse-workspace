#!/usr/bin/env python3
"""Run two-phase process-restart recovery check for MainActivity.onCreate()."""

from __future__ import annotations

import re
import subprocess
import sys
import time
from typing import Callable, Optional, Sequence, Tuple

APP_PACKAGE = "id.ncholis.muse"
TEST_RUNNER = "id.ncholis.muse.test/androidx.test.runner.AndroidJUnitRunner"
TEST_CLASS = "id.ncholis.muse.StartupProfileRecoveryTest"
MAIN_ACTIVITY = f"{APP_PACKAGE}/.MainActivity"
PROBE_ARG = "allowStartupRecoveryProbe"


def _default_run(cmd: Sequence[str]) -> Tuple[int, str]:
    proc = subprocess.run(cmd, capture_output=True, text=True, timeout=120, check=False)
    output = ((proc.stdout or "") + "\n" + (proc.stderr or "")).strip()
    return proc.returncode, output


def _instrument_passed(output: str) -> bool:
    if "FAILURES!!!" in output or "INSTRUMENTATION_FAILED" in output:
        return False
    if "AssumptionViolatedException" in output or "OK (0 tests)" in output:
        return False
    return bool(re.search(r"\bOK \(1 test\)", output))


def run_startup_recovery_check(
    run_fn: Callable[[Sequence[str]], Tuple[int, str]] = _default_run,
    sleep_fn: Callable[[float], None] = time.sleep,
) -> Tuple[bool, list[str]]:
    """Verify real MainActivity startup recovers a deferred profile after process restart."""
    messages: list[str] = []
    steps: list[Tuple[str, list[str], bool]] = [
        (
            "Phase 1: seed in-use deferred profile",
            [
                "adb",
                "shell",
                "am",
                "instrument",
                "-w",
                "-e",
                PROBE_ARG,
                "true",
                "-e",
                "class",
                f"{TEST_CLASS}#seedInUseDeferredProfile",
                TEST_RUNNER,
            ],
            True,
        ),
        (
            "Phase 2a: force-stop app process",
            ["adb", "shell", "am", "force-stop", APP_PACKAGE],
            False,
        ),
        (
            "Phase 2b: cold-start production MainActivity",
            ["adb", "shell", "am", "start", "-W", "-n", MAIN_ACTIVITY],
            False,
        ),
        (
            "Phase 3: verify profile deleted after restart (without calling helper)",
            [
                "adb",
                "shell",
                "am",
                "instrument",
                "-w",
                "-e",
                PROBE_ARG,
                "true",
                "-e",
                "class",
                f"{TEST_CLASS}#verifyRecoveredAfterMainActivityRestart",
                TEST_RUNNER,
            ],
            True,
        ),
    ]

    for label, cmd, is_instrument in steps:
        messages.append(f"=== {label} ===")
        try:
            rc, output = run_fn(cmd)
        except (OSError, subprocess.TimeoutExpired) as exc:
            messages.append(f"ERROR: {label} raised exception: {exc}")
            return False, messages

        if output:
            messages.append(output)

        if rc != 0:
            messages.append(f"ERROR: {label} exited with code {rc}.")
            return False, messages

        if is_instrument and not _instrument_passed(output):
            messages.append(f"ERROR: {label} did not report a passing single test (OK (1 test)).")
            return False, messages

        if "Phase 2b" in label:
            if "Status: ok" not in output and "LaunchState:" not in output and "Error" in output:
                messages.append(f"ERROR: {label} failed to launch MainActivity.")
                return False, messages
            sleep_fn(2.0)

    messages.append("OK: Startup recovery after MainActivity process restart verified.")
    return True, messages


def main(argv: Optional[Sequence[str]] = None) -> int:
    _ = argv
    ok, messages = run_startup_recovery_check()
    for line in messages:
        print(line)
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
