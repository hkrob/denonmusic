package com.denonmusic.app.lyrics

/** One line of lyrics. [timeMillis] is null for plain (unsynced) lyrics. */
data class LyricLine(val timeMillis: Long?, val text: String)

enum class LyricsSource(val label: String) {
    Plex("Plex"),
    Lrclib("LRCLIB"),
}

/** Lyrics for one track. [credit] is the publisher line LyricFind supplies through Plex, if any. */
data class Lyrics(val lines: List<LyricLine>, val source: LyricsSource, val credit: String? = null) {
    val isSynced: Boolean get() = lines.any { it.timeMillis != null }

    /**
     * Index of the line being sung at [positionMillis], or -1 before the first one. Unsynced lyrics
     * have no current line at all.
     */
    fun currentLineIndex(positionMillis: Long): Int {
        if (!isSynced) return -1
        return lines.indexOfLast { it.timeMillis != null && it.timeMillis <= positionMillis }
    }
}

/**
 * Parses LRC, the format both Plex's timed streams and LRCLIB's `syncedLyrics` use, and falls back
 * to plain lines for text with no timestamps at all (Plex's `txt` streams, LRCLIB's `plainLyrics`).
 *
 * Handles what real files carry: several timestamps on one line (a repeated chorus written once),
 * 2- or 3-digit fractions, `[offset:]`, and metadata tags (`[ar:]`, `[au:]`, `[by:]`...), which are
 * dropped except `by`, kept as [Lyrics.credit] since LyricFind's licence wants it shown.
 */
object LrcParser {

    private val timeTag = Regex("""\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?]""")
    private val metaTag = Regex("""^\[([a-zA-Z#]+):(.*)]\s*$""")

    fun parse(text: String, source: LyricsSource): Lyrics? {
        var offsetMillis = 0L
        var credit: String? = null
        val timed = mutableListOf<LyricLine>()
        val plain = mutableListOf<String>()
        var sawTimestamp = false

        for (raw in text.lineSequence()) {
            val line = raw.trimEnd('\r')
            val meta = metaTag.matchEntire(line.trim())
            if (meta != null && !timeTag.containsMatchIn(line)) {
                val (tag, value) = meta.destructured
                when (tag.lowercase()) {
                    "offset" -> offsetMillis = value.trim().toLongOrNull() ?: 0L
                    "by" -> credit = value.trim().ifEmpty { null }
                }
                continue
            }
            var rest = line
            val times = mutableListOf<Long>()
            while (true) {
                val match = timeTag.find(rest) ?: break
                if (match.range.first != 0) break
                times += match.toMillis()
                rest = rest.substring(match.range.last + 1)
            }
            if (times.isEmpty()) {
                plain += line.trim()
            } else {
                sawTimestamp = true
                // A positive LRC offset means the lyrics should show *earlier*.
                times.forEach { timed += LyricLine((it - offsetMillis).coerceAtLeast(0), rest.trim()) }
            }
        }

        val lines = if (sawTimestamp) {
            timed.sortedBy { it.timeMillis }
        } else {
            plain.dropWhile { it.isEmpty() }.dropLastWhile { it.isEmpty() }.map { LyricLine(null, it) }
        }
        if (lines.none { it.text.isNotEmpty() }) return null
        return Lyrics(lines, source, credit)
    }

    private fun MatchResult.toMillis(): Long {
        val (minutes, seconds, fraction) = destructured
        val fractionMillis = when (fraction.length) {
            0 -> 0L
            1 -> fraction.toLong() * 100
            2 -> fraction.toLong() * 10
            else -> fraction.toLong()
        }
        return minutes.toLong() * 60_000 + seconds.toLong() * 1_000 + fractionMillis
    }
}
