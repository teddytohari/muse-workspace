# MUSE WORKSPACE — Dependency Map

## Purpose

Map the main repository areas that may be affected by Android-first implementation. This is a source-navigation aid, not proof that runtime dependencies have been tested.

## High-level dependency view

- Android UI and Compose depend on Kotlin modules under android/src/main/java/id/ncholis/muse/.
- Groups.kt coordinates Smart Group work and depends on Session.kt, account identity/profile lifecycle, peer messaging, and attachment handling.
- MainActivity.kt manages chat/session retention and lifecycle.
- Accounts.kt and Session.kt interact with Android System WebView profiles and account identity.
- Attachment.kt handles content URIs and WebChromeClient file chooser callbacks; Groups.kt has its own group upload path.
- Archive.kt and Backup.kt implement Android backup and restore.
- MuseVpn.kt and VpnSettings.kt implement Android process-level VPN routing.
- Android Gradle copies shared scripts from host/src/scripts into Android assets.
- host/src/scripts/approve.js is shared: changes can affect both Windows and Android.
- core/ and host/ contain Rust shared models and Windows/Tauri/WebView2 implementation, including DPAPI-based Windows protection.

## Dependency and change-impact table

| Area | Main dependencies | Change-impact notes |
|---|---|---|
| Smart Group | Groups.kt, Session.kt, Accounts.kt, MainActivity.kt, Peers.kt, Attachment.kt | Session creation, ownership, navigation, or disposal can affect account isolation and group execution. |
| Account isolation | Accounts.kt, Session.kt, WebView MULTI_PROFILE, MainActivity.kt | Default-profile cleanup and WebView profile availability require version-specific tests. |
| Shared approval | host/src/scripts/approve.js, Android Gradle copyScripts, Windows script loader | A change can affect both Android and Windows; run both relevant test suites. |
| Attachments | Attachment.kt, Session.kt, Groups.kt, Android content providers | Enforce limits before memory expansion and test chooser lifecycle/cancellation. |
| Android backup | Backup.kt, Archive.kt, Android account/group/Skills/Prompts models | Android MUSE-ANDROID-1 is distinct from Windows/Rust MWB1. |
| Android VPN | MuseVpn.kt, VpnSettings.kt, ConnectivityManager process binding | Process-level routing affects all app Sessions; per-account routing is not currently present. |
| Windows backup/VPN | core/src/backup.rs, host/src/api.rs, DPAPI | Windows-specific implementation; do not port DPAPI directly to Android. |
| CI | .github/workflows/windows.yml, Gradle wrapper, Android SDK, Node runner | Add Android CI independently while preserving Windows/Rust checks. |

## Critical cross-platform boundaries

1. Android uses Android WebView and Kotlin lifecycle management; Windows uses Tauri/WebView2 and Rust host code.
2. Shared JavaScript is a direct cross-platform asset; approval changes require Android and Windows regression coverage.
3. Android and Windows backup formats are separate. Design migration and compatibility independently.
4. Windows DPAPI is not an Android key-management mechanism.
5. Android VPN currently binds the process to a network, not each account independently.

## Change review checklist

Before modifying a module, identify direct callers, shared/copied assets, persistent formats and migrations, account/session ownership boundaries, platform-specific implementations, and required unit/integration/device tests. Update this map when implementation materially changes module ownership or data flow.
