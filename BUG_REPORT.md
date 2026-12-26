# Bug Report — Deep Audit

- Target: `main`
- Audited commit: `95c8c6321ac40f32a95d0f169e105ededb5fda2d` (2026-12-23)
- Audit branch: `audit/deep-bug-analysis`
- Method: static source inspection of repository tree and selected Kotlin/Rust/JS/build files. No runtime/device execution was available in this audit session.
- Status: **No runtime bug is confirmed by reproduction.** Items below are code-level findings requiring validation; do not treat them as reproduced defects.

## Findings

### MW-AUD-001 — Smart Group has a deliberate 10-WebView ceiling
- Severity: P2 (functional limitation; confirm product requirement)
- Status: Confirmed implementation behavior; not necessarily a defect.
- Location: `android/src/main/java/id/ncholis/muse/Groups.kt`, around lines 235–239.
- Trigger: Open a group with more than 10 members.
- Reproduction: Create a group with 11–50 accounts and open its group chat.
- Observation: leader plus at most nine other member Sessions are instantiated for the group UI. The source comment explicitly describes this as a memory safeguard; additional members do not get a live page/button in that view.
- Impact: Features that depend on an active member WebView may not be available for all 11–50 members at once.
- Root cause: fixed `take(9)` cap in the active Session list.
- Recommendation: keep the safeguard unless product requirements demand full 50-member live sessions. If full coverage is required, use bounded/concurrent scheduling and lazy activation rather than 50 simultaneous WebViews.
- Regression test: instrument Session creation and assert max live member WebViews <= 10; verify all 50 members remain visible and operations can be scheduled for members outside the active window.

### MW-AUD-002 — Default-account removal clears the default WebView cookie and WebStorage stores
- Severity: P2 (data/session impact; scope must be confirmed)
- Status: Confirmed code path; cross-account impact is not confirmed.
- Location: `android/src/main/java/id/ncholis/muse/Accounts.kt`, around lines 43–48.
- Trigger: Remove account whose id is `default`.
- Reproduction: Sign into default profile, add another profile, remove default, then inspect remaining profile authentication.
- Observation: calls global `CookieManager.removeAllCookies` and `WebStorage.deleteAllData`; non-default IDs instead use ProfileStore profile deletion/cleanup.
- Impact: Clears data held in the default WebView storage context. Whether this affects other profiles depends on WebView profile isolation and must be verified on supported WebView versions.
- Root cause: separate cleanup path for the default profile uses global WebView storage APIs.
- Recommendation: document expected default-profile scope and verify profile isolation; do not replace with speculative API changes before device reproduction.
- Regression test: authenticate default and non-default profiles, remove default, assert non-default cookies/storage remain valid.

### MW-AUD-003 — Upload reader can read past the configured limit by one buffer
- Severity: P2 (resource bound; validate caller behavior)
- Status: Static code observation; exploitability/impact not reproduced.
- Location: `android/src/main/java/id/ncholis/muse/Groups.kt`, `readUpload`, around lines 50–65.
- Trigger: Select a file whose size is just above 15 MiB.
- Reproduction: Test file sizes at 15 MiB - 1, 15 MiB, 15 MiB + 1, and 15 MiB + 32 KiB.
- Observation: loop condition checks `out.size() <= uploadLimit` before reading a 32 KiB buffer, then writes the entire returned buffer. The in-memory byte array can therefore exceed the threshold by up to one read buffer.
- Impact: temporary memory usage can exceed the declared upload limit; verify downstream validation prevents oversized payload submission.
- Root cause: threshold is checked before, not against, the next read length.
- Recommendation: read at most `uploadLimit + 1 - out.size()` bytes and reject immediately when the extra byte is observed.
- Regression test: assert files >15 MiB are rejected and peak buffered bytes never exceed limit + 1.

### MW-AUD-004 — Android has no repository CI workflow for build/unit-test tasks
- Severity: P2 (quality gate gap)
- Status: Confirmed repository configuration observation.
- Location: `.github/workflows/windows.yml`; Android Gradle project.
- Trigger: Push/PR changes affecting Android source or Gradle configuration.
- Reproduction: Inspect workflow triggers and jobs.
- Observation: current workflow runs Rust fmt, Clippy and tests on Windows. Android Gradle tasks are not present in the workflow. Android unit test source exists (`PolicyTest.kt`).
- Impact: Android compile/unit-test regressions are not automatically gated by the checked-in workflow.
- Root cause: no Android job configured in GitHub Actions.
- Recommendation: add a separate Android CI job with JDK/SDK setup, Gradle cache, `assembleBeta` and `testBetaUnitTest`; retain Windows job.
- Regression test: verify PR workflow executes both Android tasks and fails on a deliberate test failure.

## Not classified as bugs
- The 10-WebView cap is explicitly documented as a memory safeguard.
- Backup encryption uses AES-GCM with Argon2id in Rust core and AES-GCM/PBKDF2 in Android archive code; this static review alone does not establish a cryptographic defect.
- Rust store writes a temp file, syncs it, then renames it; platform-specific replacement semantics still deserve tests.
- No unsupported claim is made about runtime crashes, data loss, vulnerabilities, or dependency obsolescence.
