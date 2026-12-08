package com.denonmusic.app.lyrics

import com.denonmusic.plex.PlexLibraryTrack
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LrcParserTest {

    @Test
    fun `parses Plex's LRC with its author and credit tags`() {
        // The head of a real Plex/LyricFind stream (2026-11-29).
        val text = "[au:John Lennon, Paul McCartney]\n[by:Lyrics © Sony/ATV Music Publishing LLC]\n\n" +
            "[00:15.85]I once had a girl\n[00:18.83]Or should I say she once had me\n[00:31.37]\n"

        val lyrics = LrcParser.parse(text, LyricsSource.Plex)!!

        assertTrue(lyrics.isSynced)
        assertEquals("Lyrics © Sony/ATV Music Publishing LLC", lyrics.credit)
        assertEquals(
            listOf(LyricLine(15_850, "I once had a girl"), LyricLine(18_830, "Or should I say she once had me"), LyricLine(31_370, "")),
            lyrics.lines,
        )
    }

    @Test
    fun `a line with several timestamps appears at each of them, in time order`() {
        val lyrics = LrcParser.parse("[00:10.00][01:10.00]Chorus\n[00:20.00]Verse", LyricsSource.Lrclib)!!

        assertEquals(listOf(10_000L, 20_000L, 70_000L), lyrics.lines.map { it.timeMillis })
        assertEquals(listOf("Chorus", "Verse", "Chorus"), lyrics.lines.map { it.text })
    }

    @Test
    fun `fractions of one, two or three digits and none at all`() {
        val lyrics = LrcParser.parse("[00:01.5]a\n[00:02.25]b\n[00:03.125]c\n[00:04]d", LyricsSource.Lrclib)!!

        assertEquals(listOf(1_500L, 2_250L, 3_125L, 4_000L), lyrics.lines.map { it.timeMillis })
    }

    @Test
    fun `a positive offset shows lines earlier, never before zero`() {
        val lyrics = LrcParser.parse("[offset:500]\n[00:00.20]a\n[00:02.00]b", LyricsSource.Lrclib)!!

        assertEquals(listOf(0L, 1_500L), lyrics.lines.map { it.timeMillis })
    }

    @Test
    fun `text without timestamps is plain lyrics, blank lines kept inside but trimmed at the ends`() {
        val lyrics = LrcParser.parse("\nHot with you\n\nI wanna get hot with you\n\n", LyricsSource.Plex)!!

        assertFalse(lyrics.isSynced)
        assertEquals(listOf("Hot with you", "", "I wanna get hot with you"), lyrics.lines.map { it.text })
        assertEquals(-1, lyrics.currentLineIndex(60_000))
    }

    @Test
    fun `nothing but tags or blank lines is no lyrics at all`() {
        assertNull(LrcParser.parse("[ar:Someone]\n[ti:Something]\n\n", LyricsSource.Lrclib))
        assertNull(LrcParser.parse("[00:01.00]\n[00:02.00]", LyricsSource.Lrclib))
    }

    @Test
    fun `the current line is the last one already reached`() {
        val lyrics = LrcParser.parse("[00:10.00]a\n[00:20.00]b\n[00:30.00]c", LyricsSource.Lrclib)!!

        assertEquals(-1, lyrics.currentLineIndex(9_999))
        assertEquals(0, lyrics.currentLineIndex(10_000))
        assertEquals(1, lyrics.currentLineIndex(29_999))
        assertEquals(2, lyrics.currentLineIndex(300_000))
    }
}

class LyricsMatchingTest {

    private fun plex(key: String, title: String, artist: String?, album: String?, ms: Long?, trackArtist: String? = null) =
        PlexLibraryTrack(ratingKey = key, title = title, artist = artist, album = album, trackArtist = trackArtist, durationMs = ms)

    @Test
    fun `every copy of a duplicated track is kept, the playing album's first, then by closeness of length`() {
        val track = LyricsTrack("Condition of the Heart", "Prince", "Around the World in a Day")
        val candidates = listOf(
            plex("1", "Condition of the Heart", "Prince", "Hits", 300_000),
            plex("2", "condition of the heart", "Prince", "Around the World in a Day", 408_000),
            plex("3", "Condition of the Heart", "Prince", "Live", 410_000),
            plex("4", "Condition of the Heart (2025 Remaster)", "Prince", "Around the World in a Day", 408_000),
            plex("5", "Condition of the Heart", "Someone Else", "Around the World in a Day", 408_000),
        )

        assertEquals(listOf("2", "3", "1"), LyricsRepository.rankPlexCandidates(candidates, track).map { it.ratingKey })
    }

    @Test
    fun `a compilation track matches on its own artist, not Various Artists`() {
        val track = LyricsTrack("Missing You", "Ronnie Richards", "Atlantic Jaxx Recordings: A Compilation")
        val candidates = listOf(
            plex(
                "7", "Missing You", "Various Artists", "Atlantic Jaxx Recordings: A Compilation", 380_656,
                trackArtist = "Ronnie Richards",
            ),
            plex("8", "Missing You", "Diana Ross", "Swept Away", 250_000),
        )

        assertEquals(listOf("7"), LyricsRepository.rankPlexCandidates(candidates, track).map { it.ratingKey })
    }

    @Test
    fun `an LRCLIB search result counts only with the same title and a length within tolerance`() {
        val results = listOf(
            LrclibRecord(trackName = "Missing You", duration = 250.0, plainLyrics = "other song"),
            LrclibRecord(trackName = "Missing You (Remix)", duration = 381.0, plainLyrics = "remix"),
            LrclibRecord(trackName = "missing you", duration = 382.0, plainLyrics = "plain"),
            LrclibRecord(trackName = "Missing You", duration = 379.0, syncedLyrics = "[00:01.00]synced"),
        )

        val picked = LrclibClient.pickSearchResult(results, "Missing You", durationSeconds = 381)

        assertEquals("[00:01.00]synced", picked?.syncedLyrics)
        assertNull(LrclibClient.pickSearchResult(results, "Missing You", durationSeconds = null))
        assertNull(LrclibClient.pickSearchResult(results, "Missing You", durationSeconds = 300))
    }
}

class LyricsPrecedenceTest {

    private val plexSynced = LrcParser.parse("[00:01.00]plex synced", LyricsSource.Plex)!!
    private val plexPlain = LrcParser.parse("plex plain", LyricsSource.Plex)!!
    private val lrclibSynced = LrclibRecord(syncedLyrics = "[00:01.00]lrclib synced", plainLyrics = "lrclib plain")
    private val lrclibPlain = LrclibRecord(plainLyrics = "lrclib plain")

    private fun text(outcome: LyricsOutcome) = (outcome as LyricsOutcome.Found).lyrics.lines.first().text

    @Test
    fun `synced from either source beats plain, Plex winning a tie`() {
        assertEquals("plex synced", text(LyricsRepository.choose(plexSynced, lrclibSynced, triedLrclib = true)))
        assertEquals("lrclib synced", text(LyricsRepository.choose(plexPlain, lrclibSynced, triedLrclib = true)))
    }

    @Test
    fun `Plex's plain text beats LRCLIB's`() {
        assertEquals("plex plain", text(LyricsRepository.choose(plexPlain, lrclibPlain, triedLrclib = true)))
        assertEquals("lrclib plain", text(LyricsRepository.choose(null, lrclibPlain, triedLrclib = true)))
    }

    @Test
    fun `instrumental only when there are no words from anywhere`() {
        assertIs<LyricsOutcome.Instrumental>(LyricsRepository.choose(null, LrclibRecord(instrumental = true), triedLrclib = true))
        assertEquals("plex plain", text(LyricsRepository.choose(plexPlain, LrclibRecord(instrumental = true), triedLrclib = true)))
    }

    @Test
    fun `nothing found says whether LRCLIB was asked`() {
        assertEquals(LyricsOutcome.None(triedLrclib = false), LyricsRepository.choose(null, null, triedLrclib = false))
        assertEquals(LyricsOutcome.None(triedLrclib = true), LyricsRepository.choose(null, null, triedLrclib = true))
    }
}
