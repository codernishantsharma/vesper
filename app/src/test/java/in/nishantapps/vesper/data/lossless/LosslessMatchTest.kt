package `in`.nishantapps.vesper.data.lossless

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The cross-match is the part that can silently go wrong: a bad score either badges the
 * wrong song or hides a real lossless copy. These cases cover the shapes YouTube Music
 * and the catalog actually disagree on (editions, features, accents, durations).
 */
class LosslessMatchTest {

    private fun score(title: String, artist: String?, seconds: Int, catalogTitle: String, catalogArtists: List<String>, catalogSeconds: Int?) =
        LosslessCatalog.score(
            title, artist, seconds,
            LosslessCatalog.Candidate(
                id = "x", title = catalogTitle, artists = catalogArtists,
                seconds = catalogSeconds, codec = null, bitrateKbps = null, lossless = null,
            ),
        )

    private fun matches(title: String, artist: String?, seconds: Int, catalogTitle: String, catalogArtists: List<String>, catalogSeconds: Int? = null) =
        score(title, artist, seconds, catalogTitle, catalogArtists, catalogSeconds) >= 1.2

    @Test
    fun normalizesEditionsAndAccents() {
        assertEquals("bohemian rhapsody", LosslessCatalog.normalize("Bohemian Rhapsody - Remastered 2011"))
        assertEquals("kesariya", LosslessCatalog.normalize("Kesariya (From \"Brahmastra\")"))
        assertEquals("levitating", LosslessCatalog.normalize("Levitating (feat. DaBaby)"))
        assertEquals("cafe del mar", LosslessCatalog.normalize("Café del Mar"))
        assertEquals("sicko mode", LosslessCatalog.normalize("SICKO MODE (ft. Drake)"))
    }

    @Test
    fun matchesSameRecording() {
        assertTrue(matches("Blinding Lights", "The Weeknd", 200, "Blinding Lights", listOf("The Weeknd"), 200))
        assertTrue(matches("Bohemian Rhapsody - Remastered 2011", "Queen", 354, "Bohemian Rhapsody", listOf("Queen"), 355))
        assertTrue(matches("Sicko Mode (feat. Drake)", "Travis Scott", 312, "SICKO MODE", listOf("Travis Scott", "Drake"), 312))
        assertTrue(matches("Levitating", "Dua Lipa", 203, "Levitating (feat. DaBaby)", listOf("Dua Lipa"), 203))
        assertTrue(matches("Despacito", "Luis Fonsi", 228, "Despacito (feat. Daddy Yankee)", listOf("Luis Fonsi"), 228))
        assertTrue(matches("Kesariya", "Arijit Singh", 268, "Kesariya (From \"Brahmastra\")", listOf("Arijit Singh", "Pritam"), 268))
    }

    @Test
    fun rejectsWrongArtistEvenWithRightTitle() {
        assertFalse(matches("Blinding Lights", "The Weeknd", 200, "Blinding Lights", listOf("Karaoke Hits"), 200))
        assertFalse(matches("Shape of You", "Ed Sheeran", 200, "Shape of You (Live)", listOf("Cover Nation"), 200))
        assertFalse(matches("Tum Hi Ho", "Arijit Singh", 262, "Tum Hi Ho", listOf("Unknown Artist"), 262))
    }

    @Test
    fun rejectsDistantDuration() {
        assertFalse(matches("Bad Guy", "Billie Eilish", 194, "Bad Guy", listOf("Billie Eilish"), 260))
    }

    @Test
    fun unknownDurationDoesNotBlockMatch() {
        assertTrue(matches("Café del Mar", "Energy 52", 430, "Cafe Del Mar", listOf("Energy 52"), null))
    }

    @Test
    fun parsesCatalogAndBuildsSessionFreeUrls() {
        val json = org.json.JSONObject("""{"tracks":[{"trackId":123,"title":"Song","artistNames":["Artist"],"duration":215000},{"id":"unsafe?x=1","title":"Bad"}],"releases":[{"releaseId":"r1","title":"Album","artistNames":["Artist"]}],"artists":[{"artistId":"a1","displayName":"Artist"}]}""")
        val items = LosslessCatalog.parseSearch(json)
        assertEquals(listOf("123","r1","a1"),items.map { it.id })
        assertEquals(215,items.first().seconds)
        assertEquals(listOf("Artist"),items.first().artists)
        assertEquals("https://apiv2.monochrome.st/catalog/search/tracks?q=The+Weeknd&limit=1", LosslessCatalog.searchUrl("The Weeknd",`in`.nishantapps.vesper.data.catalog.YouTubeKind.SONG))
        assertEquals("https://apiv2.monochrome.st/catalog/search?q=The+Weeknd&limit=1", LosslessCatalog.searchUrl("The Weeknd",null))
        assertEquals("https://apiv2.monochrome.st/listen/123?q=lossless",LosslessCatalog.streamEndpoint("123"))
        assertEquals(null,LosslessCatalog.streamEndpoint("123?s=secret"))
        assertEquals("https://apiv2.monochrome.st/listen/123?q=lossless&s=<redacted>",LosslessCatalog.diagnosticListenUrl("123"))
        assertEquals(null,LosslessCatalog.diagnosticListenUrl("123?s=secret"))
    }

    @Test
    fun rejectsDifferentVersionsEvenWithMatchingArtists() {
        assertFalse(matches("Song","Artist",200,"Song (Live)",listOf("Artist"),200))
        assertFalse(matches("Song","Artist",200,"Song - Remix",listOf("Artist"),200))
    }

    @Test
    fun groupsSameIsrcAndRejectsDistinctAmbiguousRecordings() {
        val kind = `in`.nishantapps.vesper.data.catalog.YouTubeKind.SONG
        val first = LosslessCatalog.Candidate("1","Song",listOf("Artist"),200,isrc="USUG11904206")
        val duplicate = first.copy(id="2")
        assertEquals(first,LosslessCatalog.bestMatch(kind,"Song","Artist",200,listOf(first,duplicate)))
        assertEquals(null,LosslessCatalog.bestMatch(kind,"Song","Artist",200,listOf(first,duplicate.copy(isrc="USUG12004507"))))
        assertEquals("https://apiv2.monochrome.st/listen/x%3Aabc?q=lossless",LosslessCatalog.streamEndpoint("x:abc"))
    }

    @Test
    fun ignoresPresentationLabelsAndTopicSuffix() {
        assertTrue(matches("Song (Official Music Video)","Artist - Topic",200,"Song",listOf("Artist"),200))
        assertTrue(matches("Song – From \"Movie\"","Artist",200,"Song",listOf("Artist"),200))
        assertFalse(matches("Song (Acoustic)","Artist",200,"Song",listOf("Artist"),200))
        assertFalse(matches("Song","Wrong Artist",200,"Song",listOf("Artist"),200))
    }

    @Test
    fun preservesIndicVowelSigns() {
        assertFalse(LosslessCatalog.normalize("दिल") == LosslessCatalog.normalize("दल"))
    }

    @Test
    fun prefersExplicitFeaturedCreditsEvenWithoutDuration() {
        val kind = `in`.nishantapps.vesper.data.catalog.YouTubeKind.SONG
        val exact = LosslessCatalog.Candidate("1","SHADOWBORN (feat. Benjamin & mpi)",listOf("Hiroyuki Sawano"),191)
        val bare = exact.copy(id="2",title="SHADOWBORN")
        val alternate = bare.copy(id="3",artists=listOf("Hiroyuki Sawano","SennaRin"),seconds=202)
        val reversed = bare.copy(id="4",artists=listOf("Sawano Hiroyuki","Benjamin","mpi"))
        assertEquals(exact,LosslessCatalog.bestMatch(kind,exact.title,"Hiroyuki Sawano",0,listOf(bare,alternate,exact,reversed)))
        assertEquals("featured_artist_mismatch",LosslessCatalog.rejectionReason(exact.title,"Hiroyuki Sawano",0,alternate))
        assertTrue(matches("HOWL","Hiroyuki Sawano",168,"H∅WL",listOf("Sawano Hiroyuki"),167))
    }

    @Test
    fun prioritizesMatchesWithoutReorderingUnmatchedRows() {
        val song = `in`.nishantapps.vesper.data.catalog.YouTubeKind.SONG
        val album = `in`.nishantapps.vesper.data.catalog.YouTubeKind.ALBUM
        fun row(id:String,kind:`in`.nishantapps.vesper.data.catalog.YouTubeKind) =
            `in`.nishantapps.vesper.core.model.Record(id,id,"Artist",`in`.nishantapps.vesper.core.model.Source.YOUTUBE,"",tracks=emptyList(),remoteKind=kind)
        val rows = listOf(row("a",song),row("b",album),row("c",song),row("d",song),row("e",song))
        val tags = mapOf("b" to LosslessTag("1",album),"d" to LosslessTag("2",song),"e" to LosslessTag("3",song))
        assertEquals(listOf("d","e","b","a","c"),prioritizeCatalogMatches(rows,tags).map { it.id })
        assertEquals("FLAC",tags.getValue("d").label)
        assertEquals("Match",tags.getValue("b").label)
    }

    @Test
    fun sessionDiagnosticsAreRedactedAndStable() {
        val first = LosslessCatalog.sessionDiagnostics("abc",5000L,1000L)
        assertTrue(first.contains("vesper_session=cached"))
        assertTrue(first.contains("session_present=true"))
        assertTrue(first.contains("token_length=3"))
        assertTrue(first.contains("expires_epoch_s=5000"))
        assertTrue(first.contains("remaining_s=4000"))
        assertTrue(first.contains("sha256_prefix=ba7816bf8f01"))
        val token = "test-only-secret"
        val summary = LosslessCatalog.sessionDiagnostics(token,1100L,1000L)
        assertFalse(summary.contains(token))
        assertTrue(summary.contains("vesper_session=renewal_due"))
        assertTrue(LosslessCatalog.sessionDiagnostics(token,900L,1000L).contains("vesper_session=expired"))
        val missing = LosslessCatalog.sessionDiagnostics("",0L,1000L)
        assertTrue(missing.contains("vesper_session=missing"))
        assertTrue(missing.contains("sha256_prefix=none"))
    }
}
