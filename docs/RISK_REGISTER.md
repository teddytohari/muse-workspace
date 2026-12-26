# MUSE WORKSPACE — Risk Register

## Scoring and evidence rules

Severity: Critical / High / Medium / Low. Likelihood: High / Medium / Low / Unknown. Status: Open / Investigating / Mitigated / Closed.

The risks below are source-based concerns from Stage 0 unless stated otherwise. They are not claims of reproduced runtime vulnerabilities.

## Current risks

| ID | Risk | Severity | Likelihood / evidence | Status | Mitigation |
|---|---|---|---|---|---|
| R-01 | Smart Group UI permits 2–50 accounts but active member Sessions are capped at leader plus nine others. | High | Confirmed source limit | Open | Design and profile genuine concurrency for 2–50 selected accounts total, including leader. |
| R-02 | Shared page Mutex and sequential polling may prevent independent member work from overlapping. | High | Confirmed source behavior in inspected flow | Open | Instrument task intervals and design per-account Session ownership/concurrency. |
| R-03 | Removing default account invokes global CookieManager and WebStorage cleanup. | High | Runtime impact unknown | Investigating | Reproduce on supported WebView versions; verify named profiles remain intact. |
| R-04 | Group upload reader may buffer one 32 KiB chunk beyond configured 15 MiB before rejection. | Medium | Confirmed source boundary behavior | Open | Stop at exact limit plus one detection byte; reject before Base64/JSON conversion. |
| R-05 | Shared approval script uses broad affirmative labels and is copied into Android assets. | High | Confirmed source behavior | Open | Use positive safe-action allowlist; unknown/sensitive actions wait for owner; test both platforms. |
| R-06 | No Android CI job exists in inspected workflow. | High | Confirmed repository state | Open | Add JDK 17/Android SDK CI for assembleBeta and testBetaUnitTest. |
| R-07 | Existing Node tests are not invoked by inspected workflow and Node version is not pinned. | Medium | Confirmed repository state | Open | Pin Node in CI and run node --test host/tests/*.test.js. |
| R-08 | Android backup excludes login sessions and VPN configuration. | Medium | Confirmed source/model scope | Open | Decide product scope before extending archive; protect secrets and preserve migration compatibility. |
| R-09 | Android VPN uses process-wide network binding rather than per-account routing. | Medium | Confirmed source architecture | Open | Document shared routing; test route loss and fail-closed behavior. |
| R-10 | Stage 0 did not execute local build, emulator, or physical-device tests. | High | Confirmed evidence gap | Open | Run reproducible CI and device tests; do not treat NOT RUN as PASS. |
| R-11 | Branch protection and required checks were reported disabled at baseline inspection. | Medium | Confirmed at inspection time | Open | Consider enabling protections and required checks after CI is stable; owner approval required. |

## Risk handling

1. Do not label a source-based concern as a confirmed runtime vulnerability without reproduction.
2. Do not close a risk merely because code changed; require the specified test evidence.
3. Record affected commit SHA, test environment, logs, and residual risk when status changes.
4. Risks accepted without remediation need explicit owner-approved rationale and scope.
5. Reassess severity after reproducer results or architecture changes.

Review this register at the end of each implementation stage and before beta release.
