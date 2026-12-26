# Root Cause Analysis

This document records evidence-based root-cause hypotheses. Items remain provisional until reproduced.

## RCA-MW-001 — Group member WebView ceiling
- Evidence: `Groups.kt` builds `others` using `members.filter { it.id != leader.id }.take(9)`.
- Direct cause: hard cap on instantiated non-leader Sessions.
- Why: source comment says it is a memory safeguard.
- Classification: intentional architecture constraint unless expected behavior promises every member's live page.
- Validation: create 50-member group, inspect member actions and live WebView count.

## RCA-MW-002 — Default profile cleanup uses global WebView storage API
- Evidence: `Accounts.kt` calls `CookieManager.getInstance().removeAllCookies` and `WebStorage.getInstance().deleteAllData` only for id `default`.
- Direct cause: default profile cleanup differs from named ProfileStore cleanup.
- Unknown: whether named profiles are fully isolated on every supported Android System WebView version.
- Validation: multi-profile auth test on supported API/WebView matrix.

## RCA-MW-003 — Upload buffer threshold check
- Evidence: `readUpload` loop condition checks current output size before reading a fixed 32 KiB buffer.
- Direct cause: read size is not clamped to remaining allowed bytes.
- Impact: one final read may overshoot the intended 15 MiB bound.
- Validation: boundary test and heap measurement.

## RCA-MW-004 — Missing Android CI gate
- Evidence: checked-in workflow contains Windows Rust jobs only; Android Gradle project/test source exists separately.
- Direct cause: no Android job in workflow.
- Impact: Android regressions can merge without this repository workflow executing Android compile/unit tests.
- Validation: add Android job and inspect PR check run.

## Non-findings
No root cause is assigned for VPN race conditions, duplicate sends, XSS, CSRF, SSRF, path traversal, or backup corruption because this review did not reproduce such behavior.
