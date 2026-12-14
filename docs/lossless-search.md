# Monochrome catalog matching
Vesper keeps its YouTube search and playback. Matching is a best-effort secondary
metadata lookup against https://apiv2.monochrome.st/catalog/search (or /tracks,
/releases, /artists for category tabs). These catalogue queries are public and do
not include session or authorization tokens.
A FLAC badge on a song means a plausible catalog metadata match, not confirmed
lossless availability. Albums/artists use Match. Matched songs appear first, then
other matched records, preserving the original order within each group. Match songs by normalized title, artist and duration; ambiguous
matches and differing versions are rejected. Results are cached for five minutes.
Album and artist matches are informational. Playlist matching is not supported.

On playback of a confidently matched song, Vesper obtains a Monochrome playback
session and requests `https://apiv2.monochrome.st/listen/{catalogId}?q=lossless&s=...`,
the same authenticated route used by Monochrome mobile. Like mobile, Vesper follows
the route's redirect to the audio response; redirects are bounded and HTTPS-only.
The session is sent only to the Monochrome endpoint, never to the redirected CDN.
Credentials remain inside the FLAC data source and are never placed in a `MediaItem`
or logs. Playback is selected only after the response contains the native `fLaC`
header; if session acquisition, probing, or playback fails, Vesper falls back to its
normal YouTube audio source. This does not bypass the playback gate or infer
entitlement from a metadata match.

All catalogue search requests include limit=1 to request the top-ranked result.
Metadata validation still applies; ranking alone does not establish a recording match.
A broad query may now miss other matching rows. The server may ignore the limit.

Set `-PvesperAuthorizedFlac=false` to disable this playback route at build time.
