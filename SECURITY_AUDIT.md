# Security Audit

- Target commit: `95c8c6321ac40f32a95d0f169e105ededb5fda2d`
- Scope: static inspection, not penetration testing.
- Verdict: no exploitable vulnerability confirmed in this pass; several security controls are visible and require adversarial/device validation.

## Controls observed
- Rust pairing code generates an 8-character code, expires after 10 minutes, and allows at most five attempts (`core/src/auth.rs`).
- Device token is returned at issuance while only its SHA-256 hash is persisted in the device model.
- Pairing redemption compares values using constant-time equality.
- API tests cover unauthorized access, foreign Origin rejection, local-only pairing/backup/restore and WebSocket origin behavior (`host/src/api_tests.rs`).
- Media URL allowlist requires HTTPS, no userinfo, standard port, and approved host/domain suffix; redirects are revalidated (`MediaDownload.kt`).
- Android manifest disables cleartext traffic and backup.
- Rust backup uses Argon2id + AES-256-GCM; Android archive uses PBKDF2-HMAC-SHA256 + AES-GCM.

## Areas requiring validation
1. WebView profile isolation: verify default and named profiles remain isolated after account removal.
2. WebView navigation: test redirects, popup/new-window handling, custom schemes and external intents.
3. Origin/Host controls: test malformed Host, absent Origin, IPv6 loopback, DNS rebinding and forwarded headers in real deployment topology.
4. Pairing: test concurrent redemption, rate limiting across process restart, and code replacement behavior.
5. Local server exposure: verify listener binds only intended interfaces and remote Tailscale access cannot reach local-only endpoints.
6. Media downloader: test redirect chains to every allowed CDN domain and ensure cookies are never sent to CDN origins.
7. Backup restore: test oversized payloads, malformed JSON, truncated ciphertext and interrupted restore; verify atomicity.
8. Secrets: scan release artifacts, repository history and logs for API keys, tokens and cookie values.
9. File handling: test content URI read failures, output stream failures, temp-file cleanup and path traversal.
10. JavaScript injection: review all script interpolation sites and ensure values use JSON encoding rather than raw string concatenation.

## Severity
No P0/P1 security issue can be responsibly assigned from static evidence alone. Track the validation items as security test cases until reproduced.
