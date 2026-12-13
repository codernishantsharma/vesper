# Vesper session startup

VesperApplication restores the Keystore-encrypted session. MainActivity.onStart
starts normal foreground verification if no fresh session is available.
A valid cached session avoids the check. Failed verification offers Retry and
Dismiss; ordinary playback is still available. Cancel stops the startup attempt.

The first-party https://vesper.st/challenge page must explicitly post
`VesperNative.postMessage("token:" + token)` from its own successful verification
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
