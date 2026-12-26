# Performance Audit

- Target: Android-first, including 6 GB RAM device profile.
- Method: source inspection only; no Android device, profiler, emulator or battery test attached.

## Observations
- Smart Group creates one leader Session plus up to nine other member Sessions (`Groups.kt`). This bounds simultaneous WebViews but limits live-page coverage for groups >10.
- Group member glance polling loops with a 4-second delay; measure aggregate WebView JS work and battery drain at 2/5/10 active sessions.
- Upload selection buffers file bytes in memory and Base64-encodes them into JSON. The configured 15 MiB upload limit can temporarily require substantially more than 15 MiB due to byte array + Base64 + JSON copies.
- Media download streams network responses to an output stream with a 128 MiB limit, while local blob/data downloads are transferred through chunked JS messaging.
- Android uses WebView; actual memory cost depends on Android System WebView version, page complexity and GPU/process behavior.

## Required device matrix
| Scenario | Device/profile | Measurements |
|---|---|---|
| 2 member group | Android 6 GB | PSS/RSS, frame time, battery |
| 5 member group | Android 6 GB | PSS/RSS, ANR, GC |
| 10 member group | Android 6 GB | PSS/RSS, thermal/battery |
| 50 member group | Android 6 GB | UI responsiveness, live Session count, task completion |
| Background/foreground | Android 6 GB | WebView reloads, session retention |
| Rotation | Android 6 GB | duplicate Session/leaks |
| Process death | Android 6 GB | restore behavior and drafts |
| Wi-Fi/mobile/VPN switch | Android 6 GB | reconnect latency, stalled tasks |
| 15 MiB upload boundary | Android 6 GB | peak heap and rejection |
| 128 MiB download boundary | Android 6 GB | peak heap, temp storage and cleanup |

## Recommendations
- Capture baseline before changing WebView lifecycle.
- Add bounded upload streaming or enforce exact limit before Base64 conversion.
- Profile WebView count and JS polling before changing the documented 10-session cap.
- Record cold start, warm start, memory peak, ANR count and battery drain over fixed 10-minute runs.
- Do not infer performance from source-level object counts alone.
