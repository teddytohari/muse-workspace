# Remediation Plan

All changes below are proposals. This audit branch contains documentation only; production code and schema are unchanged.

## P0 — Immediate
- No P0 issue confirmed.

## P1 — High
- No P1 issue confirmed from current evidence.

## P2 — Next engineering cycle
1. Add Android CI: JDK 17 + Android SDK, Gradle cache, `./gradlew assembleBeta testBetaUnitTest`.
2. Fix upload reader to enforce exact 15 MiB boundary before buffering/Base64 conversion.
3. Add automated profile-isolation test around removal of `default`.
4. Confirm product semantics for groups >10. If all 50 members need active operations, design bounded scheduler/lazy sessions and test it on 6 GB hardware.
5. Add send idempotency/uncertain-outcome tests; do not blindly retry after timeout without checking message transcript.

## P3 — Hardening and observability
- Add lifecycle instrumentation for Session creation/destruction and WebView count.
- Add VPN transition tests for rapid onAvailable/onLost sequences.
- Add backup restore interruption and corrupted-file test matrix.
- Add media redirect and cookie-boundary tests.
- Add dependency update review using release notes/advisories; do not update versions without compatibility evidence.

## Acceptance criteria
- Every finding has a regression test or a documented reason why only device/integration testing can validate it.
- Android and Rust checks run on the exact PR commit.
- No production feature is removed.
- Backup format remains backward-compatible.
- No schema change without migration.
- No code fix is merged to main without review.
