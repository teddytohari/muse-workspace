#!/usr/bin/env python3
"""Verify KVM hardware acceleration is available and usable for Android emulator."""

from __future__ import annotations

import os
import shutil
import stat
import subprocess
import sys
from typing import Callable, Mapping, Optional, Sequence, Tuple

FAILURE_MARKERS = (
    "doesn't have permissions",
    "permission denied",
    "not installed",
    "cannot be used",
    "is not usable",
    "disabled in bios",
    "kvm device is not found",
    "no such file or directory",
    "accel:\n1",
    "accel:\r\n1",
)

SUCCESS_MARKERS = (
    "kvm (version",
    "is installed and usable",
)


def find_emulator_binary(
    env: Optional[Mapping[str, str]] = None,
    which_fn: Callable[[str], Optional[str]] = shutil.which,
    is_executable_fn: Callable[[str], bool] = lambda p: os.path.isfile(p) and os.access(p, os.X_OK),
) -> Optional[str]:
    """Locate the Android emulator binary on PATH or under ANDROID_HOME / ANDROID_SDK_ROOT."""
    env_map = os.environ if env is None else env
    on_path = which_fn("emulator")
    if on_path:
        return on_path
    for var in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        root = env_map.get(var, "").strip()
        if not root:
            continue
        candidate = os.path.join(root, "emulator", "emulator")
        if is_executable_fn(candidate):
            return candidate
    return None


def _default_run(cmd: Sequence[str]) -> Tuple[int, str]:
    proc = subprocess.run(cmd, capture_output=True, text=True, timeout=30, check=False)
    output = ((proc.stdout or "") + "\n" + (proc.stderr or "")).strip()
    return proc.returncode, output


def check_kvm(
    kvm_path: str = "/dev/kvm",
    access_fn: Callable[[str, int], bool] = os.access,
    exists_fn: Callable[[str], bool] = os.path.exists,
    stat_fn: Optional[Callable[[str], os.stat_result]] = os.stat,
    env: Optional[Mapping[str, str]] = None,
    which_fn: Callable[[str], Optional[str]] = shutil.which,
    is_executable_fn: Callable[[str], bool] = lambda p: os.path.isfile(p) and os.access(p, os.X_OK),
    run_fn: Callable[[Sequence[str]], Tuple[int, str]] = _default_run,
) -> Tuple[bool, list[str]]:
    """Validate /dev/kvm existence, RW permissions, and `emulator -accel-check`."""
    messages: list[str] = []

    if not exists_fn(kvm_path):
        messages.append(
            f"ERROR: {kvm_path} is unavailable on this runner; Android x86_64 emulator cannot use hardware acceleration."
        )
        return False, messages

    if stat_fn is not None:
        try:
            st = stat_fn(kvm_path)
            messages.append(f"KVM device: {kvm_path} mode={stat.filemode(st.st_mode)} uid={st.st_uid} gid={st.st_gid}")
        except OSError as exc:
            messages.append(f"WARNING: Could not stat {kvm_path}: {exc}")

    readable = access_fn(kvm_path, os.R_OK)
    writable = access_fn(kvm_path, os.W_OK)
    if not (readable and writable):
        messages.append(
            f"ERROR: Current user lacks read/write permissions for {kvm_path} (readable={readable}, writable={writable})."
        )
        return False, messages

    emulator_bin = find_emulator_binary(env=env, which_fn=which_fn, is_executable_fn=is_executable_fn)
    if not emulator_bin:
        messages.append(
            "ERROR: Android emulator binary not found on PATH or in ANDROID_HOME/ANDROID_SDK_ROOT."
        )
        return False, messages

    messages.append(f"Emulator binary: {emulator_bin}")
    try:
        rc, output = run_fn([emulator_bin, "-accel-check"])
    except (OSError, subprocess.TimeoutExpired) as exc:
        messages.append(f"ERROR: Failed to run `{emulator_bin} -accel-check`: {exc}")
        return False, messages

    if output:
        messages.append(output)

    lowered = output.lower()
    if rc != 0:
        messages.append(f"ERROR: `emulator -accel-check` exited with code {rc}.")
        return False, messages

    if any(marker in lowered for marker in FAILURE_MARKERS):
        messages.append("ERROR: `emulator -accel-check` reported that KVM acceleration is not usable.")
        return False, messages

    if not any(marker in lowered for marker in SUCCESS_MARKERS):
        messages.append("ERROR: `emulator -accel-check` did not confirm usable KVM acceleration.")
        return False, messages

    messages.append("OK: KVM hardware acceleration is available and usable.")
    return True, messages


def main(argv: Optional[Sequence[str]] = None) -> int:
    _ = argv
    ok, messages = check_kvm()
    for line in messages:
        print(line)
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
