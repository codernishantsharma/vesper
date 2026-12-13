# Monochrome playback session

Vesper can talk to the Monochrome API (`apiv2.monochrome.st`). Its `/listen` endpoint is behind a
short-lived session token, so this module ports the token flow from
[monochrome-music/mobile](https://github.com/monochrome-music/mobile) — `core/src/session.rs`,
`core/src/streams.rs` and the Android `ChallengeHost`.

## What happens

1. `GET https://monochrome.st/challenge` is loaded in a 300 × 65 WebView. The page renders a
   Cloudflare Turnstile widget with `appearance: 'interaction-only'`, so it usually solves itself
   without any visible UI.
2. A document-start script wraps `window.onTurnstile` / `turnstile.render` and mirrors every
   callback into the `VesperNative` bridge as `token:<…>`, `state:interactive|idle` and `error:<…>`.
   The page itself is never modified and only the `https://monochrome.st` origin can post to the
   bridge.
3. `POST https://apiv2.monochrome.st/session` with `{"token": "<turnstile>"}` returns
   `{"session": "…", "expires": <epoch seconds>}`. A rejected challenge answers
   `403 {"error":"CHALLENGE_FAILED"}` and no session is stored.
4. The token is written to `noBackupFilesDir/monochrome-session.bin`, sealed with an AES-256-GCM
   key from the AndroidKeyStore (same approach as Monochrome's `SecureStore`).
5. Requests to gated hosts (`apiv2.monochrome.st`, `apiv2n2.monochrome.st`, `senl.monochrome.st`)
   get the token appended as the `s` query parameter.

## Renewal

`MonochromeSession` renews **lazily, before expiry**:

- A token with more than **30 minutes** left is returned immediately — no network, no challenge.
- With 30 minutes or less left, `ensure()` re-runs the challenge and exchanges a new token *before*
  the old one expires, so a request never races the deadline.
- Renewals are serialised: eight concurrent callers produce exactly one challenge.
- A failure is remembered for 15 seconds, so a broken challenge cannot spin in a loop.
- `MainActivity.onStart()` calls `renewIfStale()`, which renews a stored session in the background
  and does nothing at all when no session exists.
- A `401` from the gate should be reported with `MonochromeRequests.rejectIfUnauthorized(...)`, which
  clears the token so the next call re-challenges.

## Usage

```kotlin
val session = MonochromeSessions.of(context)

// Suspend: renews first when needed.
val url = session.attach("https://apiv2.monochrome.st/listen/$videoId?q=lossless")

// Or with a ready-made HttpURLConnection:
val connection = MonochromeRequests.open(session, url, mapOf("Range" to "bytes=0-0"))
if (MonochromeRequests.rejectIfUnauthorized(session, connection.responseCode)) { /* retried next call */ }
```

`MonochromeChallengeHost(session, modifier)` is mounted once near the root of the UI
(`RecordRoom` in `MainActivity.kt`). It draws nothing while the state is `IDLE`, stays off-screen
while Turnstile solves itself, and slides in a card with a **Try again** button when the challenge
needs a tap or fails.

## Files

| File | Purpose |
| --- | --- |
| `data/monochrome/MonochromeProtocol.kt` | Pure rules: endpoints, freshness, `/session` parsing, `s` parameter, bridge messages |
| `data/monochrome/MonochromeSession.kt` | Session state machine, lazy renewal, `MonochromeSessions`, `MonochromeRequests` |
| `data/monochrome/MonochromeSessionStore.kt` | Keystore-sealed persistence |
| `ui/components/MonochromeChallengeHost.kt` | Inline Turnstile WebView and its bridge |
| `data/monochrome/MonochromeSessionTest.kt` | Unit tests for the pure rules |

## Notes

- `androidx.webkit` was added for `WEB_MESSAGE_LISTENER` and `DOCUMENT_START_SCRIPT`. On WebView
  builds without them the host falls back to a `@JavascriptInterface` bridge. If release builds are
  ever minified, keep `MonochromeBridge.postMessage`.
- Persistence is best-effort: if the Keystore is unavailable the token simply is not stored and the
  next launch re-runs the (invisible) challenge. It is never written in plaintext.
