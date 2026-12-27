#!/usr/bin/env python3
"""Validate connected Android instrumentation XML reports for Stage 1 CI."""

from __future__ import annotations

import argparse
from collections import Counter
import glob
import os
import sys
from typing import Optional, Sequence, Tuple
import xml.etree.ElementTree as ET

REQUIRED_TESTS: Tuple[str, ...] = (
    "id.ncholis.muse.WebViewProfileIsolationTest.clearingDefaultProfileDoesNotClearNamedProfileCookies",
    "id.ncholis.muse.WebViewProfileIsolationTest.namedProfilesKeepIndependentCookieStores",
    "id.ncholis.muse.WebViewProfileIsolationTest.destroyingAndRecreatingWebViewKeepsNamedProfileData",
    "id.ncholis.muse.WebViewProfileIsolationTest.deferredProfileDeletionQueuesAndClearsProfileData",
    "id.ncholis.muse.AccountRemovalTest.removingNamedAccountClearsAccountStateAndUpdatesGroupsAndDrafts",
    "id.ncholis.muse.AccountRemovalTest.removingNamedAccountPreservesDefaultAndOtherNamedProfileCookies",
    "id.ncholis.muse.AccountRemovalTest.removingDefaultAccountClearsDefaultProfileCookiesWithoutClearingNamedProfile",
    "id.ncholis.muse.LibraryShareExportTest.shareMarkdownWritesSafeFileProviderUriAndReadableContents",
)


def verify_instrumentation_reports(
    results_dir: str,
    required_tests: Sequence[str] = REQUIRED_TESTS,
) -> Tuple[bool, list[str]]:
    """Parse JUnit XML files under results_dir and enforce Stage 1 requirements."""
    messages: list[str] = []
    pattern = os.path.join(results_dir, "**", "*.xml")
    paths = sorted(glob.glob(pattern, recursive=True))
    if not paths:
        messages.append(f"ERROR: No connected Android test XML reports were produced under {results_dir}.")
        return False, messages

    suite_total = suite_failures = suite_errors = suite_skipped = 0
    case_failures = case_errors = case_skipped = 0
    names: list[str] = []

    for path in paths:
        try:
            root = ET.parse(path).getroot()
        except ET.ParseError as exc:
            messages.append(f"ERROR: Failed to parse XML report {path}: {exc}")
            return False, messages

        suites = [root] if root.tag == "testsuite" else list(root.iter("testsuite"))
        for suite in suites:
            try:
                suite_total += int(suite.attrib.get("tests", 0))
                suite_failures += int(suite.attrib.get("failures", 0))
                suite_errors += int(suite.attrib.get("errors", 0))
                suite_skipped += int(suite.attrib.get("skipped", 0))
            except ValueError as exc:
                messages.append(f"ERROR: Invalid integer count in {path}: {exc}")
                return False, messages

            for case in suite.findall("testcase"):
                classname = case.attrib.get("classname", "").strip()
                test_name = case.attrib.get("name", "").strip()
                full_name = f"{classname}.{test_name}" if classname else test_name
                names.append(full_name)
                if case.find("failure") is not None:
                    case_failures += 1
                if case.find("error") is not None:
                    case_errors += 1
                if case.find("skipped") is not None:
                    case_skipped += 1

    total_failures = max(suite_failures, case_failures)
    total_errors = max(suite_errors, case_errors)
    total_skipped = max(suite_skipped, case_skipped)

    messages.append(f"XML reports: {len(paths)}")
    messages.append(f"Instrumentation tests (suite total): {suite_total}")
    messages.append(f"Instrumentation tests (testcases): {len(names)}")
    messages.append(f"Failures: {total_failures}, Errors: {total_errors}, Skipped: {total_skipped}")
    for name in names:
        messages.append(f"TEST: {name}")

    errors: list[str] = []
    if suite_total != len(names):
        errors.append(
            f"ERROR: Suite test count ({suite_total}) does not match testcase count ({len(names)})."
        )

    counts = Counter(names)
    duplicates = sorted(name for name, count in counts.items() if count > 1)
    if duplicates:
        errors.append(f"ERROR: Duplicate tests found: {', '.join(duplicates)}")

    missing = [req for req in required_tests if counts[req] == 0]
    if missing:
        errors.append(f"ERROR: Required tests missing: {', '.join(missing)}")

    required_set = set(required_tests)
    unexpected = sorted(name for name in counts if name not in required_set)
    if unexpected:
        errors.append(f"ERROR: Unexpected tests found: {', '.join(unexpected)}")

    if len(names) != len(required_tests):
        errors.append(
            f"ERROR: Expected exactly {len(required_tests)} executed tests, found {len(names)}."
        )

    if total_failures or total_errors or total_skipped:
        errors.append("ERROR: All required instrumentation tests must pass with zero failures, errors, or skips.")

    if errors:
        messages.extend(errors)
        return False, messages

    messages.append(f"OK: Exactly {len(required_tests)} required instrumentation tests passed without duplicates or skips.")
    return True, messages


def main(argv: Optional[Sequence[str]] = None) -> int:
    parser = argparse.ArgumentParser(description="Verify Android instrumentation JUnit XML reports.")
    parser.add_argument(
        "--results-dir",
        default="android/build/outputs/androidTest-results/connected",
        help="Directory containing connected Android test XML reports.",
    )
    args = parser.parse_args(argv)
    ok, messages = verify_instrumentation_reports(args.results_dir)
    for line in messages:
        print(line)
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
