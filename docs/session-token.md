# Vesper session startup

VesperApplication restores the Keystore-encrypted session. MainActivity.onStart
starts normal foreground verification if no fresh session is available.
A valid cached session avoids the check. Failed verification offers Retry and
Dismiss; ordinary playback is still available. Cancel stops the startup attempt.

The first-party https://vesper.st/challenge page must explicitly post
`MonoNative.postMessage("token:" + token)` (the `VesperNative` alias also works) from its own successful verification
callback. It may also send state:interactive and error messages. The app does
not intercept widget callbacks or bypass verification. Only messages from the
expected main-frame HTTPS origin are accepted.

POST https://api.vesper.st/session accepts {"token":"<challenge>"} and must
return {"session":"<credential>","expires":<unix seconds>} with a future expiry.
Responses may wrap these fields under content, data, or result. Missing/invalid
expiry is rejected. Redirects are not followed. Credentials are encrypted at
rest, never logged, and limited to their own HTTPS backend.

Debug: adb logcat -s VesperSession
Expected: startup_restore=missing_or_unreadable, startup_session=missing,
challenge_start, challenge_token_received, session_exchange_http=200,
session_acquired remaining_s=... persisted=true.
If the page or exchange fails, the log reports a redacted reason.

FLAC route is independently opt-in; see lossless-search.md.

## Offline UI preview

Use the debug session screen's "Preview verification UI (offline)" button.
The compact 300 x 65 dp preview offers a clearly labelled demo completion,
shows the exchange progress state and dismisses. It does not run Cloudflare,
perform a network request, create a token, or enable playback. The existing
Monochrome catalogue endpoints remain independent of Vesper authorization.
The first-party challenge and API constants are placeholders for Vesper's
future deployed backend. The production page must deliver its own explicit
verification callback.


## Fork protocol compatibility

On the deployed first-party challenge page, connect the normal successful
verification callback to the native bridge. The Android bridge accepts
`MonoNative` and `VesperNative` on the configured Vesper HTTPS origin only.
Messages use the provider's token/state/error wire format. The app does not
inject hooks into an external verification page. The existing POST /session
JSON request and session/expires response contract remain unchanged.
