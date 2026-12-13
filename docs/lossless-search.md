# Monochrome catalog matching
Vesper keeps its YouTube search and playback. Matching is a best-effort secondary
metadata lookup against https://apiv2.monochrome.st/catalog/search (or /tracks,
/releases, /artists for category tabs). Queries are sent to Monochrome; no session
or authorization tokens are sent. There are no audio probes or stream requests.
A FLAC badge on a song means a plausible catalog metadata match, not confirmed
lossless availability. Albums/artists use Match. Matched songs appear first, then
other matched records, preserving the original order within each group. Match songs by normalized title, artist and duration; ambiguous
matches and differing versions are rejected. Results are cached for five minutes.
Album and artist matches are informational. Playlist matching is not supported.
On actual playback of a matched track, debug builds write a redacted endpoint
template with &s=<redacted> and Vesper session status to logcat (tag VesperMonochrome). This is diagnostic only, not a playable
URL guarantee. The current provider still plays the music. No session exchange,
third-party access-control bypass or audio download is performed by this module.

All catalogue search requests include limit=1 to request the top-ranked result.
Metadata validation still applies; ranking alone does not establish a recording match.
A broad query may now miss other matching rows. The server may ignore the limit.

Vesper sessions are issued by api.vesper.st/session, not Monochrome. The existing
VesperSession.protect host allowlist remains unchanged. No token is appended to
a Monochrome request or written to the diagnostic log.

Debug playback diagnostics include session_present, token_length, expires_epoch_s,
remaining_s, and a 12-hex-character SHA-256 prefix of the locally cached Vesper token.
These identify local session state; they do not verify third-party acceptance.

## Optional authorized first-party FLAC playback
Disabled by default. Build with -PvesperAuthorizedFlac=true only after your
backend provides an authorized HTTPS /listen/{catalogId}?q=lossless&s=...
route at api.vesper.st. The backend must validate the session AND entitlement
to the requested recording. Existing catalogue matches are identifiers only;
they are not authorization. The player probes for fLaC, uses a credential-free
MediaItem and a private signed HTTP request, rejects redirects, and falls back
to YouTube when the probe or playback fails. No Vesper session is sent to
Monochrome. Logcat shows the first-party endpoint with s redacted.
