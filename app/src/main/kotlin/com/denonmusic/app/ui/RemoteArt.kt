package com.denonmusic.app.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URL

/**
 * Album art by URL, for the screens and the notification alike. Bounded by size: a cover can be
 * several megabytes once decoded, and a long listening session shows a lot of them.
 */
object RemoteArt {
    private const val MAX_BYTES = 24 * 1024 * 1024

    /** Longest side kept. Nothing here shows a cover larger, and a session's metadata is copied across processes. */
    private const val MAX_SIDE = 1024
    private const val TIMEOUT_MILLIS = 10_000

    private val cache = object : LruCache<String, Bitmap>(MAX_BYTES) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }

    fun cached(url: String): Bitmap? = cache.get(url)

    /** Null when there is no image to be had, whatever the reason. */
    suspend fun load(url: String): Bitmap? = cached(url) ?: withContext(Dispatchers.IO) {
        runCatching {
            val connection = URL(url).openConnection().apply {
                connectTimeout = TIMEOUT_MILLIS
                readTimeout = TIMEOUT_MILLIS
            }
            decode(connection.getInputStream().use { it.readBytes() })
        }.getOrNull()?.also { cache.put(url, it) }
    }

    private fun decode(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > MAX_SIDE) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }
}
