package com.denonmusic.smb

import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import kotlin.test.assertEquals

/** Headers that sit behind more data than the read limit, which has to be skipped, not read. */
class BoundedInputStreamTest {

    private fun bounded(bytes: ByteArray) = BoundedInputStream(ByteArrayInputStream(bytes), limit = 4_096)

    @Test
    fun `an MP3 with cover art larger than the read limit still parses`() {
        val art = 100_000
        val size =
            byteArrayOf((art shr 21 and 0x7F).toByte(), (art shr 14 and 0x7F).toByte(), (art shr 7 and 0x7F).toByte(), (art and 0x7F).toByte())
        val file = "ID3".toByteArray() + byteArrayOf(3, 0, 0) + size + ByteArray(art) + TestFixtures.mp3Cbr(bitrateIndex = 9)

        assertEquals(128, Mp3HeaderParser.parse(bounded(file))?.bitrateKbps)
    }

    @Test
    fun `an MP4 with its audio before its index still parses`() {
        val length = 100_000
        val mdat = byteArrayOf(0, (length shr 16).toByte(), (length shr 8).toByte(), length.toByte()) +
            "mdat".toByteArray() + ByteArray(length - 8)

        val info = Mp4HeaderParser.parse(bounded(mdat + TestFixtures.mp4("mp4a", sampleRate = 44_100, channels = 2)))

        assertEquals(44_100, info?.sampleRateHz)
    }

    @Test
    fun `reading is still limited`() {
        assertEquals(4_096, bounded(ByteArray(10_000)).readBytes().size)
    }
}
