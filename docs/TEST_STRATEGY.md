# MUSE WORKSPACE — Test Strategy

## Purpose

Define evidence required to verify Android-first changes while preserving Windows behavior. Implementation and verification are separate states.

## Evidence levels

| Level | Purpose | PASS evidence |
|---|---|---|
| Static/source review | Inspect code paths, ownership, boundaries, and platform impact. | Reviewed commit SHA, findings, changed-file list. |
| Build | Confirm affected target compiles/packages. | Successful build log tied to commit SHA and toolchain. |
| Unit | Verify isolated logic and boundaries. | Test report tied to commit SHA. |
| Integration | Verify interactions between modules and services. | Reproducible scenario, logs, expected and actual result. |
| Instrumented/device | Verify Android framework and actual device behavior. | Device model, Android version, WebView version, app SHA, steps, logs, result. |
| Performance | Measure resource use and concurrency. | Raw measurements, repeated runs, device details, thresholds and analysis. |

## CI checks

### Android

- Use JDK 17 and Android SDK compatible with compileSdk 35.
- Run ./gradlew assembleBeta.
- Run ./gradlew testBetaUnitTest.
- Add instrumented tests when emulator/device coverage is introduced.

### Windows and shared code

- Preserve existing Rust formatting, Clippy, and cargo test checks.
- Pin Node.js and run node --test host/tests/*.test.js.
- Shared approve.js changes require coverage for both Windows and Android asset consumption.

## Required regression suites

### Account and WebView profile isolation

1. Create default and named accounts.
2. Sign in to each profile and establish distinguishable session state.
3. Remove the default account.
4. Verify named profile cookies, storage, and login state remain intact.
5. Repeat on supported WebView versions and record exact WebView package/version.
6. Verify callbacks and WebViews are disposed without affecting another account.

### Upload boundaries

For the configured 15 MiB total limit, test limit minus one byte, exact limit, limit plus one byte, limit plus one 32 KiB read buffer, multiple files crossing the combined limit, read errors, cancellation, and content-provider failure.

Verify oversized data is rejected before Base64/JSON expansion and capture peak memory where feasible.

### Smart Group concurrency

- Test 2, 5, 10, 20, and 50 selected accounts total, including leader.
- Record per-account task start/end times and prove overlapping execution intervals.
- Record active Session/WebView count, PSS/RSS, CPU, battery, renderer count, ANR/crashes, and completion/failure rates.
- Verify each task uses the correct account, profile, chat, recipient, attachment, and approval state.
- Verify two groups cannot concurrently claim the same account Session.
- Test cancellation, timeout, reconnect, process death, and uncertain send outcomes.
- Visible member count or a successful sequential run is not proof of concurrent acceptance.

### Approval and shared JavaScript

Test known-safe permission actions; send, publish, financial, destructive, external, and sharing actions; unknown/ambiguous labels; English and Indonesian labels; hidden/misleading text; malformed cards; origin mismatch; stale cards; repeated invocation; and Always allow behavior. Unknown actions must wait for owner review.

### Backup, restore, and VPN

Test valid and legacy archives, wrong passphrase, corrupted/truncated archive, interrupted write, duplicate names, restore merge, and account ID regeneration. Verify no secret leakage to logs or plaintext. Verify VPN-required accounts do not silently fall back to ordinary internet after route or restore failure.

## Test record template

For every meaningful test run, record repository, branch, commit SHA, test suite and exact command/scenario, result (PASS / FAIL / BLOCKED / NOT RUN), device model/RAM/Android version/WebView version where relevant, build variant/app version, logs/artifacts, reproduction steps, residual risk, and next action.

## Acceptance discipline

- NOT RUN is not PASS or FAIL.
- Build success does not imply unit, integration, or device success.
- Source presence does not imply a feature works.
- Do not claim Smart Group concurrency without measured overlapping execution.
- Do not claim security sign-off from static inspection alone.
- Tie every acceptance claim to the exact commit and evidence artifact.
