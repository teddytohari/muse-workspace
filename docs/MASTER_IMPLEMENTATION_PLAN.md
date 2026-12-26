# MUSE WORKSPACE — Master Implementation Plan

## Status and authority

- Product target: Android-first.
- Priority: Balanced (feature completeness, reliability/security, and performance).
- Android Smart Group target: concurrent execution for 2–50 selected accounts total, including the leader.

For Smart Group capacity, 50 means 50 accounts in total: one leader plus up to 49 other accounts. This definition is part of the product acceptance criteria and must not be changed without owner approval.
- Reference test device: Android with 6 GB RAM.
- Cross-platform rule: preserve Windows behavior where applicable, but implement Android behavior with Android-native architecture.
- Current phase: Stage 0 — baseline and mapping.
- Stage 0 does not authorize production-code changes, patch application, merge, or release.

This plan follows the product directive supplied by the project owner. The product decisions above must not be weakened or replaced with serial/batch execution without explicit owner approval.

## Verified repository baseline

- Repository: teddytohari/muse-workspace
- Default branch: main
- Main HEAD inspected: 95c8c6321ac40f32a95d0f169e105ededb5fda2d
- Audit branch: audit/deep-bug-analysis
- Audit HEAD: 2cb5924b1a95e69ae3d8141ee48a37f999dfaa7c
- Audit branch parent: main HEAD above.
- Audit branch comparison: one commit ahead, zero behind; six added Markdown audit documents only.
- Android app configuration: AGP 8.9.2, Kotlin 2.1.20, Gradle wrapper 8.11.1, compileSdk 35, minSdk 28, targetSdk 35, Java 17.
- The repository has no Android CI job in the inspected main workflow.
- GitHub Actions API returned zero workflow runs at inspection time.
- No local build, test, emulator, or physical-device run was available during this remote repository inspection.

## Stage 0 — Baseline and mapping

### Scope

1. Verify main, audit branch, current commit SHAs, repository tree, and relevant source files.
2. Inventory Android, Rust/core, Windows host, shared JavaScript assets, backup, VPN/network, and tests.
3. Classify features as Implemented, Partial, Missing, Broken, or Unknown / Not tested.
4. Map audit findings to current source locations and distinguish confirmed implementation facts from unverified runtime impact.
5. Review every file in the Claude patch and classify it as adopt, adapt, defer, or reject.
6. Record build/test/device baseline and unavailable evidence.

### Outputs

- docs/MASTER_IMPLEMENTATION_PLAN.md
- docs/FEATURE_ACCEPTANCE_MATRIX.md
- docs/IMPLEMENTATION_BASELINE.md
- docs/CLAUDE_PATCH_REVIEW.md
- docs/DEPENDENCY_MAP.md
- docs/RISK_REGISTER.md
- docs/TEST_STRATEGY.md

### Acceptance criteria

- Baseline branch and commit SHAs are recorded.
- Audit branch is compared to main and its exact changed-file list is recorded.
- Every requested feature has a status and source evidence or an explicit unknown.
- No production code, dependency, schema, or release artifact is changed.
- Tests that were not executed are explicitly labelled NOT RUN.
- Local Antigravity working-tree status is not inferred from remote GitHub state.
- Stage 0 stops after documentation; owner review is required before Stage 1.

## Stage 1 — CI and audit remediation

### Work

1. Add a dedicated Android GitHub Actions workflow or job using JDK 17 and a compatible Android SDK.
2. Run Android Gradle tasks: assembleBeta and testBetaUnitTest.
3. Preserve the Windows/Rust workflow and its existing checks.
4. Add Node.js tests to CI with an explicitly pinned Node version.
5. Fix the Android group upload reader so it never buffers beyond the exact accepted size plus only the single detection byte; reject oversized data before Base64/JSON expansion.
6. Verify that removing the default account does not clear cookies/storage belonging to other profiles.
7. Add regression coverage and Session/WebView lifecycle instrumentation.
8. Add backup malformed/truncated/interrupted restore tests.

### Acceptance

- Android assembleBeta and testBetaUnitTest run on every relevant pull request.
- Rust formatting, Clippy, and tests remain active.
- Node tests run on a pinned Node version.
- Upload boundary tests cover limit - 1 byte, exact limit, limit + 1 byte, and a file larger by one read buffer.
- Removing default profile leaves other profile sessions intact on supported WebView versions.
- Every check is tied to the exact commit SHA and logs are retained.
- NOT RUN is never reported as PASS.

## Stage 2 — Android Smart Group concurrent, 2–50 members

### Product requirement

A group containing 2–50 selected accounts total, including its leader, must support genuinely overlapping work by different member accounts. At the maximum, this is one leader plus up to 49 other accounts. A group with 50 visible rows but only 10 usable member sessions does not satisfy the requirement. Silently serializing all member work or substituting batch mode is not acceptable.

### Investigation and implementation

1. Trace Groups.kt, Session.kt, WebView profile lifecycle, account selection, Muse Network dispatch, and all page-navigation operations.
2. Identify the existing 10-live-page cap and every dependent assumption.
3. Map the difference between local group members, the leader account, and remote Muse Network contacts. Do not conflate those identities.
4. Design per-account Session ownership and concurrency control. A Session must not be navigated or mutated by two unrelated operations at once.
5. Keep cookies, profiles, chat anchors, message IDs, approval state, attachments, and task results scoped to the correct account/session.
6. Prevent two groups from claiming the same account Session concurrently.
7. Define cancellation, timeout, retry, reconnect, process death, and uncertain-send behavior.
8. Profile memory, CPU, WebView renderer count, battery, ANR, and task completion at 2, 5, 10, 20, and 50 selected accounts (including leader) on the 6 GB reference device.
9. Do not select an architecture solely from source-level assumptions. Compare measured alternatives before finalizing.

### Acceptance

- All 2–50 selected accounts, including the leader, remain represented and actionable.
- At 50 members, independent member tasks have overlapping execution intervals; the implementation is not secretly serial.
- No task, message, approval, attachment, or result crosses account/session boundaries.
- No duplicate send occurs due to timeout/retry.
- One account Session cannot be claimed by two groups at once.
- Cancellation and process interruption leave recoverable, clearly reported task states.
- No crash, ANR, or unrecovered data loss occurs in the agreed device test suite.
- Performance results include raw measurements and device/WebView version.
- If the 6 GB device cannot meet the 50-member target, report the exact bottleneck and evidence; do not mark the requirement PASS.

## Stage 3 — Multi-account, chat, and attachments

### Work

- Validate account creation, login, logout, profile availability, account removal, and profile cleanup.
- Verify switching accounts without moving another account's chat or session.
- Test new chat, history, search, message send/read, stop, drafts, and context transfer.
- Test single-account attachments and Smart Group attachments, including file chooser callbacks, content URIs, MIME types, size limits, and storage failures.
- Test Wi-Fi/mobile transitions, offline, reconnect, background/foreground, rotation, and process death.
- Add send idempotency and uncertain-outcome checks. Never blindly resend after a timeout.

### Acceptance

- Profile/session isolation holds on supported WebView versions.
- Message status distinguishes sent, failed, pending, and uncertain.
- No duplicate send or wrong-account send occurs.
- Attachment size/type limits are exact and enforced before expensive encoding.
- Drafts and chat anchors remain scoped to the right account and thread.
- All required integration tests pass.

## Stage 4 — Approval, Skills, Prompts, and orchestration

### Work

- Use fail-closed approval: only a positively identified safe permission action may be auto-approved.
- Unknown, ambiguous, external, destructive, financial, publication, send, or sharing actions wait for the owner.
- Keep automatic approval off by default and preserve explicit opt-in.
- Test Skills and Prompts import, editing, deletion, selection, execution, and account/workspace scope.
- Inventory actual Android orchestration modes. README currently marks advanced modes as Windows-only; do not claim Android support until implemented and tested.
- Validate any Android implementation of Parallel, Review, Relay, Team Leader, Network, or Hybrid against explicit behavior definitions.

### Acceptance

- Sensitive actions are never auto-approved by a denylist-only text heuristic.
- Unknown cards are held for owner review.
- “Always allow” is not silently selected.
- Approval tests cover English, Indonesian, unknown labels, misleading text, stale cards, origin checks, and repeated invocation.
- Skills/Prompts preserve content and scope.
- Every advertised Android orchestration mode has a working integration test.

## Stage 5 — Android backup, restore, VPN, and security

### Work

- Preserve the Android archive format and explicitly document its differences from the Windows backup format.
- Decide and specify whether Android backup should include VPN configuration; do not silently store private keys or credentials.
- If VPN configuration is backed up, use Android-appropriate keystore/key handling and a clear user-consent model. Do not port Windows DPAPI code.
- Decide whether session cookies are in scope. If they are, design secure export/import, key handling, and reauthentication fallback; do not assume the current archive includes them.
- Apply the required network policy before restoring or opening authenticated sessions.
- If a required VPN cannot be restored, fail closed and explain the account's blocked state; never silently fall back to ordinary internet.
- Test corrupt archives, wrong passphrases, truncated files, decryption failures, interrupted writes, duplicate names, and migration compatibility.
- Test pairing, local server exposure, Origin/Host controls, media redirect validation, and secret/log hygiene.

### Acceptance

- Legacy Android archive remains readable or fails with an explicit version/format message.
- Secrets are not written to logs or plaintext backup.
- Restore is atomic or safely recoverable.
- VPN-required accounts do not silently use a different route after restore failure.
- No session is installed before the intended network policy is active.
- Security tests pass on actual supported Android versions.

## Stage 6 — Integration, device verification, and beta release

### Work

- Run full Android, Rust, Node, and relevant integration suites.
- Run device tests on the 6 GB reference Android device.
- Test 2–50 Smart Group concurrency and collect resource metrics.
- Test network changes, VPN transitions, background/foreground, rotation, process death, cold start, and upgrade/restore.
- Review security findings and all open P0/P1/P2 risks.
- Prepare release notes only for verified features.

### Acceptance

- No open P0/P1 issue.
- Every P2 affecting core use is fixed or has an explicit owner-approved mitigation.
- CI is green on the exact release commit.
- Device evidence, performance limits, and unsupported features are documented.
- APK installs, upgrades, runs, and recovers data without unintended loss.
- Release claims match verified behavior.

## Definition of Done

Each feature has five independent evidence states:

1. Implemented.
2. Build verified.
3. Unit tested.
4. Integration tested.
5. Device verified.

A feature is not complete merely because code exists or the APK compiles. Platform-dependent behavior requires platform/device evidence.

## Change control

- Work on a new branch from the latest main.
- Never commit implementation changes directly to main.
- Keep each stage reviewable and focused.
- No feature removal without explicit owner approval.
- No schema change without migration and backward-compatibility tests.
- No large refactor without a measured reason and regression tests.
- Every report includes branch, commit SHA, files changed, root cause, tests run/not run, CI status, acceptance PASS/FAIL/BLOCKED, residual risks, and next step.
- Do not begin the next stage until the current stage is reviewed and approved.
