# MUSE WORKSPACE — Implementation Baseline

## Inspection record

- Repository: teddytohari/muse-workspace
- Default branch: main
- Main HEAD: 95c8c6321ac40f32a95d0f169e105ededb5fda2d
- Main commit message: fix: tampilkan nama kontak utuh di chat grup Android (beta11)
- Main commit date: 2026-12-23T07:20:03Z
- Audit branch: audit/deep-bug-analysis
- Audit HEAD: 2cb5924b1a95e69ae3d8141ee48a37f999dfaa7c
- Audit commit date: 2026-12-26T10:34:40Z
- Audit parent: 95c8c6321ac40f32a95d0f169e105ededb5fda2d
- Audit compare: main...audit/deep-bug-analysis = 1 commit ahead, 0 behind, six added Markdown files, no production-code changes.
- Main tree inspected: 169 entries.
- Repository visibility: public.
- Default branch protection reported disabled; required status checks are off.
- GitHub Actions runs endpoint returned total_count 0 at inspection time.
- Repository releases endpoint returned an empty list; README download links point to upstream ncholis/muse-workspace releases, not a release asset in this repository.

## Evidence interpretation

- Source observation means a behavior or configuration was found in the inspected repository; it does not prove runtime success or failure.
- Runtime finding requires an executed test on a named environment. No Android runtime defect is classified as reproduced in this remote-only baseline.
- Risk is a plausible adverse outcome inferred from source and requires targeted testing to establish impact.
- NOT RUN is neither PASS nor FAIL.
- For device tests, record Android OS, device model/RAM, Android System WebView package/version, app commit SHA, steps, logs, and result.

## Source inventory

### Android
- Build: android/build.gradle; android/settings.gradle; android/gradle/wrapper/gradle-wrapper.properties.
- Main Kotlin package: android/src/main/java/id/ncholis/muse/
- Main modules include Accounts, Alerts, Archive, Attachment, Backup, Dashboard, Drafts, Groups, Library, MainActivity, MediaDownload, MuseVpn, Peers, Policy, Session, Skills, Tasks, Updates, and VpnSettings.
- Android manifest: android/src/main/AndroidManifest.xml.
- Shared JS assets are copied from host/src/scripts by the Gradle copyScripts task.
- Android unit test source: android/src/test/java/id/ncholis/muse/PolicyTest.kt.
- No Android instrumented-test source was present in the inspected tree.

### Rust / shared core / Windows host
- Workspace root Cargo.toml; core crate in core/; Windows/Tauri host crate in host/.
- Core data models include accounts, groups, group messages, skills, prompts, devices, global network settings, and per-account network settings.
- Windows host contains API, MuseEngine, WebView2 window/session management, DPAPI protection, networking, and API tests.
- host/tests currently contains empty_chat.test.js and network_activity.test.js.
- No package.json was present in the inspected repository tree.

### CI
- .github/workflows/windows.yml runs on Windows and performs Rust fmt, Clippy, and cargo test.
- It also has a manual/tag installer job.
- There is no Android Gradle job in the inspected workflow.
- The current workflow does not invoke the Node test runner.
- No Actions workflow runs were returned by the repository Actions runs API at inspection time.

## Android build configuration

| Setting | Current value |
|---|---|
| Android Gradle Plugin | 8.9.2 |
| Kotlin Android plugin | 2.1.20 |
| Kotlin Compose plugin | 2.1.20 |
| Gradle wrapper | 8.11.1 |
| compileSdk | 35 |
| minSdk | 28 |
| targetSdk | 35 |
| Java source/target | 17 |
| Kotlin JVM target | 17 |
| Application ID | id.ncholis.muse |
| Version | 0.1.0-beta11, versionCode 17 |
| Build type | beta, initialized from release |
| WireGuard tunnel dependency | 1.0.20260102 |
| AndroidX WebKit | 1.13.0 |
| JUnit | 4.13.2 |

The repository contains a Gradle wrapper, but this remote inspection did not execute it.

## Verified source observations

### Smart Group — Groups.kt

- Group editor accepts 2–50 member accounts (members.size in 2..50).
- GroupChat creates one leader Session and only the first nine other member Sessions using take(9).
- Source comment says the limit keeps only 10 pages alive to avoid exhausting phone memory; members after the tenth have no Muse button in the group view.
- Group page operations share a Kotlin Mutex named page.
- Group polling loops every four seconds and rotates action collection across member Sessions.
- Group send uses the leader Session and Muse Network contacts; local group member IDs, leader identity, and remote contact names must be mapped distinctly in the Stage 2 design.
- readUpload uses a 32 KiB buffer and checks out.size() <= uploadLimit before reading/writing the next full buffer. A final read may exceed the configured 15 MiB threshold by up to one buffer; the caller later rejects a combined payload above the limit, but the extra bytes have already been buffered and Base64-encoded.

### Account and WebView profiles

- Accounts.kt removes the default account with global CookieManager.removeAllCookies and WebStorage.deleteAllData.
- Named accounts are cleaned through androidx.webkit ProfileStore and a removed-profiles preference.
- Session.kt calls WebViewCompat.setProfile for non-default profiles.
- profilesAvailable() checks WebViewFeature.MULTI_PROFILE.
- MainActivity keeps the three most recently opened account chat objects and destroys the WebView when a chat leaves that cache.
- The actual cross-profile effect of global default cleanup must be reproduced on supported WebView versions before assigning data-loss severity.

### Chat and attachments

- Session uses a WebView per Session object, restricts script execution to muse.ai origin, and tracks page generation/thread identity.
- Session.send waits for a newly appearing user message matching the submitted text rather than retrying blindly.
- Attachment.kt validates content URI and page generation for WebChromeClient file chooser callbacks.
- Group attachment path reads selected content into memory and Base64-encodes it before sending.

### Approval

- Android Gradle copyScripts task copies host/src/scripts/approve.js into Android assets.
- Session auto approval is controlled by the local auto-approve preference, which is off unless enabled by the owner.
- Current approve.js affirmative-label regex includes allow, approve, accept, confirm, send, and Indonesian equivalents such as terima/kirim.
- Claude patch changes the shared script, so it affects both Windows host and Android copied asset. Its new denylist is an improvement but does not fully establish fail-closed behavior for unknown action descriptions.

### Android backup

- Android Backup.kt snapshots account names, tags, pins, groups, and entries (Skills/Prompts).
- Archive.kt uses its own MUSE-ANDROID-1 format, separate from the Rust/Windows MWB1 format.
- Android archive encryption uses PBKDF2WithHmacSHA256 with 600,000 iterations and AES/GCM/NoPadding.
- Android archive size limit is 8 MiB.
- Restore creates new account IDs and does not restore login cookies/sessions; the UI says users must sign in again.
- Android archive model does not include VPN configuration.

### Android VPN

- MuseVpn.kt implements experimental Muse-only WireGuard.
- The process is bound to a VPN Network using ConnectivityManager.bindProcessToNetwork.
- All Android account Sessions share the process route; per-account VPN/proxy routing is not present in the Android feature comparison.
- VPN-required state is persisted, but the selected WireGuard configuration must be selected again after a full app close according to the UI copy.
- VPN behavior, callback races, route-loss behavior, and fail-closed behavior were not device-tested in this baseline.

### Security controls visible in source

- Manifest sets allowBackup=false and usesCleartextTraffic=false.
- WebView settings disable allowFileAccess and allowContentAccess.
- Navigation policy allows selected HTTPS domains and restricts injected scripts to muse.ai.
- Media download URL policy and tests exist.
- These controls are source observations only; they do not constitute a penetration test or device security sign-off.

## Test/build baseline

| Check | Baseline result |
|---|---|
| Android assembleBeta | NOT RUN — no Android SDK/Gradle execution in this inspection environment |
| Android testBetaUnitTest | NOT RUN |
| Rust cargo fmt | NOT RUN |
| Rust Clippy | NOT RUN |
| Rust cargo test | NOT RUN |
| Node node --test host/tests/*.test.js | NOT RUN |
| Android emulator/instrumented tests | NOT RUN |
| Android 6 GB physical-device tests | NOT RUN |
| Smart Group 2/5/10/20/50 profiling | NOT RUN |
| APK install/upgrade/restore validation | NOT RUN |

NOT RUN is neither PASS nor FAIL.

## Environment and evidence limitations

- This inspection used the GitHub repository connector to inspect remote repository content and metadata.
- It did not have access to the user's local Antigravity working tree, uncommitted local changes, Android SDK state, attached Android device, adb session, or local build cache.
- Therefore local working-tree cleanliness, local APK contents, and device behavior remain UNKNOWN.
- No binary APK was present in the inspected repository tree. The README points to upstream release download URLs; this repository's releases API returned no releases.
- Do not infer that an APK is absent from the user's device; only repository evidence was inspected.
