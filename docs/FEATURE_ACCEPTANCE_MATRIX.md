# MUSE WORKSPACE — Feature Acceptance Matrix

## Product decisions

- Primary platform: Android.
- Priority: Balanced.
- Android Smart Group: concurrent execution, target 2–50 selected accounts total, including the leader.
- Reference device: Android with 6 GB RAM.
- Windows functionality must not be broken by Android-first work.

## Status definitions

- Implemented: source/UI behavior exists; this does not imply device verification.
- Partial: some behavior exists but a documented limit or missing subfeature prevents full requirement.
- Missing: the inspected Android product does not currently provide the capability.
- Broken: a defect has been reproduced. No runtime-reproduced Android defect is assigned in this baseline.
- Unknown / Not tested: source or runtime evidence is insufficient.
- Platform-only: documented as available on another platform, not Android.

## Matrix

| Area | Current Android baseline | Status | Evidence / acceptance needed |
|---|---|---|---|
| Multiple accounts | Separate WebView profiles are used when WebView MULTI_PROFILE is supported; non-default Session calls WebViewCompat.setProfile. | Partial | Verify supported WebView versions, fallback behavior, profile isolation, login persistence, and account removal. |
| Default account cleanup | Removing default calls global CookieManager.removeAllCookies and WebStorage.deleteAllData; named profiles use ProfileStore cleanup. | Partial / risk | Test whether any non-default profile data is affected on each supported WebView version. |
| Account/chat Session retention | MainActivity retains the three most recently opened account chats; disposed sessions stop loading, detach and destroy WebView. | Implemented with lifecycle limits | Verify memory behavior, restoration, and no stale callbacks after destruction. |
| Smart Group creation | UI accepts 2–50 account IDs and allows selecting a leader and optional roles. Product capacity means 2–50 accounts total, with the leader included. | Implemented | Verify persistence, edit/delete, account removal, and 50-member UI. |
| Smart Group active member pages | GroupChat creates one leader Session plus at most nine other Sessions. Members after the tenth have no Muse page/button in that group view. | Partial | Remove the functional ceiling without compromising 6 GB stability; instrument active Session count. |
| Smart Group concurrency | Group operations use a shared page Mutex; peer reading/polling and member action collection are sequential in the inspected flow. | Partial / requirement not met | Prove overlapping independent work for 2, 5, 10, 20, and 50 selected accounts including leader; do not mark concurrent based on visible membership. |
| Smart Group relay | Leader Session reads Muse Network contacts and sends through the leader's Muse account. | Implemented basic flow | Verify contact mapping, recipients, message delivery, duplicate behavior, failure recovery, and account identity. |
| Advanced orchestration modes | README lists Simultaneous/Parallel, Review, Relay, Team Leader, Hybrid and related AI/agent modes as Windows-only or not available in Android APK. | Missing on Android | Define which modes are in Android MVP and implement only with explicit acceptance tests. |
| Group chat transcript | Peer logs are merged by timestamp and own repeated messages are deduplicated within a 60-second window. | Implemented | Test ordering, collisions, duplicate semantics, stale logs, and process recreation. |
| Group attachments | Up to four files and 15 MiB total are advertised. readUpload reads in 32 KiB chunks and may buffer up to one chunk beyond the limit before caller rejection. | Partial / boundary risk | Enforce exact size before Base64/JSON conversion; test boundary sizes and memory peak. |
| Single-chat attachments | WebChromeClient file chooser validates content URIs and page generation; Session attach path injects file selection. | Implemented | Test content providers, MIME filters, cancellation, rotation, navigation races, and upload completion. |
| Message sending | Session.send checks page generation/thread and waits for the new user message rather than blindly retrying. | Implemented | Test timeout after successful click, uncertain outcome, navigation, and duplicate prevention. |
| Automatic approval | Preference is opt-in/off by default. Shared approve.js currently treats Allow, Approve, Accept, Confirm, Send, and Indonesian equivalents as affirmative labels. | Partial / safety concern | Replace denylist-only approach with positive safe-action allowlist; unknown or sensitive cards must wait. |
| Skills | Android Skills.kt and shared local entries support skill storage/import. | Implemented baseline | Test file size, parsing errors, editing, deletion, and invocation. |
| Prompts | Quick prompts support Markdown/text import and local storage. | Implemented baseline | Test Unicode, empty/large files, collisions, and scope. |
| Scheduled tasks | Session reads task schedule data and Android UI presents task information. | Implemented read flow | Verify refresh, login states, stale data, and empty/error handling. |
| Muse Network | Android Sessions read peers, peer chat, connection state, and support connect/confirm flows. | Implemented basic flow | Test invitations, already-pending invites, duplicate contacts, disconnected peers, and multi-account ownership. |
| VPN WireGuard | Experimental Muse-only WireGuard; process is bound to a VPN network and all app Sessions share this route. Config must be selected again after a full app close. | Partial | Test lifecycle, route loss, default network changes, failure recovery, and fail-closed behavior. |
| VPN per account | README says not available on Android. | Missing | Requires separate per-account network architecture; do not port Windows DPAPI implementation. |
| Proxy per account | README says not available on Android. | Missing | Define supported proxy protocols, credential storage, DNS behavior, and routing isolation. |
| Android backup | Local encrypted archive stores account names/tags/pins, groups, Skills, and Prompts. | Implemented baseline | Verify format/version migration, interrupted write, large archive, and restore merge. |
| Android session backup | Android archive does not include login cookies/session; restored accounts require sign-in again. | Missing | Decide secure session export/import requirements and reauthentication fallback. |
| Android VPN backup | Current Archive data model does not include VPN configuration. | Missing | Decide whether to include it and how to protect secrets with Android-specific key management. |
| Backup encryption | Android Archive uses PBKDF2-HMAC-SHA256 (600,000 iterations) and AES-GCM; archive size is capped at 8 MiB. | Implemented baseline | Security review, KDF calibration on low-end devices, integrity and compatibility tests. |
| Security navigation | HTTPS allowlist; scripts restricted to muse.ai; cleartext and file/content access are disabled in WebView configuration/manifest. | Implemented baseline | Adversarial navigation, redirect, intent, origin, and device testing. |
| Media download | Dedicated media downloader and URL policy exist; download is constrained to allowed HTTPS destinations. | Implemented baseline | Test redirects, cookies, oversized content, cancellation, and network changes. |
| Android CI | Main workflow is Windows/Rust only; no Android Gradle CI job exists. | Missing | Add JDK 17/Android SDK job for assembleBeta and testBetaUnitTest. |
| Android unit tests | PolicyTest.kt exists and covers policy, archive, drafts, parsing, transcript, and utility behavior. | Partial | Expand tests for Session lifecycle, profile isolation, group concurrency, uploads, VPN and restore. |
| Android instrumented tests | No Android instrumented test source is present in the inspected tree. | Missing | Add device/emulator tests for WebView, profile isolation, lifecycle, and VPN. |
| Node tests | Two existing JS test files under host/tests; no package.json in repository tree. | Partial | Pin Node version in CI and run node --test host/tests/*.test.js. |
| Windows parity | Windows has advanced modes, per-account VPN/proxy, and encrypted session backup not currently present in Android. | Platform-only | Maintain existing Windows behavior while adding Android-native equivalents only where required. |
| Android 6 GB performance | No profiler/device measurements were available in baseline inspection. | Unknown / Not tested | Establish 2/5/10/20/50 member PSS/RSS, CPU, battery, ANR, renderer and completion metrics. |

## Acceptance rules for the concurrent Smart Group target

A PASS requires all of the following:

1. A group can contain 2–50 selected accounts total, including the leader (50 means one leader plus up to 49 other accounts).
2. Every member is actionable, not merely visible.
3. Work initiated for different members has overlapping execution intervals.
4. Per-member Session/profile/chat identity is preserved.
5. Two groups cannot mutate the same account Session concurrently.
6. No duplicate send, wrong recipient, cross-account data leak, or lost task state.
7. Cancellation, timeout, reconnect, and process death are recoverable.
8. Measurements are collected at 2, 5, 10, 20, and 50 members on the 6 GB reference device.

A bounded resource policy may exist only if it still satisfies actual overlapping execution for the 50-member acceptance scenario. A serial queue or batch-only substitute is not a PASS.

## Evidence policy

The matrix describes source/documentation observations, not successful runtime tests. Every feature remains unverified at build, integration, or device level until corresponding test evidence is attached to a commit.
