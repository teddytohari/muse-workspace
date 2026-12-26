# Test Coverage Report

## Repository evidence
- Existing Windows workflow: `.github/workflows/windows.yml`
  - `cargo fmt --all --check`
  - `cargo clippy --workspace --all-targets --locked -- -D warnings`
  - `cargo test --workspace --locked`
- Android unit-test source exists at `android/src/test/java/id/ncholis/muse/PolicyTest.kt`.
- Android build config uses AGP 8.9.2, Kotlin 2.1.20, Gradle wrapper 8.11.1, compileSdk 35, minSdk 28, Java 17.
- Workflow inventory at audit time: no runs returned by GitHub Actions API (`total_count: 0`).
- No Android Gradle task was executed by this audit.

## Requested command status
| Command | Result |
|---|---|
| cargo fmt --all --check | NOT RUN — no local Rust toolchain execution |
| cargo clippy --workspace --all-targets --locked -- -D warnings | NOT RUN |
| cargo test --workspace --locked | NOT RUN |
| Android assembleBeta | NOT RUN — no Android SDK/Gradle execution |
| Android testBetaUnitTest | NOT RUN |

Do not interpret NOT RUN as PASS or FAIL.

## Coverage gaps to close
- Add Android CI for `assembleBeta` and `testBetaUnitTest`.
- Add tests for profile deletion isolation, group membership above 10, upload size boundaries, send timeout/duplicate semantics, VPN callback ordering, restore interruption and media redirect validation.
- Add instrumented tests for WebView and VPN; JVM unit tests cannot validate Android framework lifecycle/network behavior.
- Publish test logs and exact commit SHA for each run.
