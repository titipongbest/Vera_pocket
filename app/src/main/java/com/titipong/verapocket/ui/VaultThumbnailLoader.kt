package com.titipong.verapocket.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.os.Build
import android.util.LruCache
import com.titipong.verapocket.fs.VaultFileEntry
import com.titipong.verapocket.fs.VaultFileReader
import com.titipong.verapocket.service.VaultSessionManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * 100% RAM-only thumbnail generator and LRU cache for encrypted Photos & Videos.
 * - Image thumbnails: downsampled directly from decrypted memory bytes.
 * - Video thumbnails: extracted on-the-fly via `MediaMetadataRetriever.setDataSource(MediaDataSource)`
 *   directly from VeraCrypt XTS sectors without writing any temp files to disk!
 * - Entire cache is evicted immediately when the vault locks.
 */
object VaultThumbnailLoader {
    private const val MAX_CACHE_KB = 24 * 1024 // 24 MiB RAM budget
    private const val TARGET_THUMB_PX = 192
    private const val MAX_IMAGE_BYTES_FOR_THUMB = 40L * 1024L * 1024L

    private val decodeSemaphore = Semaphore(permits = 2)

    private val cache = object : LruCache<String, Bitmap>(MAX_CACHE_KB) {
        override fun sizeOf(key: String, value: Bitmap): Int {
            return (value.byteCount / 1024).coerceAtLeast(1)
        }
    }

    fun cacheKey(sessionUnlockedAt: Long, entry: VaultFileEntry): String =
        "$sessionUnlockedAt:${entry.path}:${entry.sizeBytes}:${entry.lastModifiedEpochMs}"

    fun getCached(entry: VaultFileEntry): Bitmap? {
        val session = VaultSessionManager.activeSession.value ?: return null
        return cache.get(cacheKey(session.unlockedAtEpochMs, entry))
    }

    fun clearAll() {
        cache.evictAll()
    }

    suspend fun loadThumbnail(entry: VaultFileEntry): Bitmap? {
        if (entry.isDirectory || entry.sizeBytes <= 0L) return null
        val isImg = MediaFileClassifier.isImage(entry.name)
        val isVid = MediaFileClassifier.isVideo(entry.name)
        if (!isImg && !isVid) return null

        val session = VaultSessionManager.activeSession.value ?: return null
        val key = cacheKey(session.unlockedAtEpochMs, entry)
        cache.get(key)?.let { return it }

        return decodeSemaphore.withPermit {
            cache.get(key)?.let { return@withPermit it }
            withContext(Dispatchers.IO) {
                val active = VaultSessionManager.activeSession.value ?: return@withContext null
                if (active.unlockedAtEpochMs != session.unlockedAtEpochMs || active.volume.isClosed) {
                    return@withContext null
                }

                val bmp = runCatching {
                    when {
                        isImg && entry.sizeBytes <= MAX_IMAGE_BYTES_FOR_THUMB -> {
                            val bytes = active.fileSystem.readFile(entry.path)
                            decodeImageThumbnail(bytes)
                        }
                        isVid -> {
                            active.fileSystem.openFileReader(entry.path).use { reader ->
                                extractVideoThumbnail(reader)
                            }
                        }
                        else -> null
                    }
                }.getOrNull()

                if (bmp != null && VaultSessionManager.activeSession.value?.unlockedAtEpochMs == session.unlockedAtEpochMs) {
                    cache.put(key, bmp)
                }
                bmp
            }
        }
    }

    private fun decodeImageThumbnail(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sample = 1
        while (bounds.outWidth / (sample * 2) >= TARGET_THUMB_PX &&
            bounds.outHeight / (sample * 2) >= TARGET_THUMB_PX
        ) {
            sample *= 2
        }

        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }

    private fun extractVideoThumbnail(reader: VaultFileReader): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            val dataSource = object : MediaDataSource() {
                override fun getSize(): Long = reader.sizeBytes
                override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int =
                    reader.readAt(position, buffer, offset, size)
                override fun close() = Unit // Reader closed by caller .use {}
            }
            retriever.setDataSource(dataSource)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                retriever.getScaledFrameAtTime(
                    1_000_000L,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    TARGET_THUMB_PX,
                    TARGET_THUMB_PX
                ) ?: retriever.getScaledFrameAtTime(
                    0L,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    TARGET_THUMB_PX,
                    TARGET_THUMB_PX
                )
            } else {
                val raw = retriever.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: return null
                val scale = TARGET_THUMB_PX.toFloat() / maxOf(raw.width, raw.height).coerceAtLeast(1)
                if (scale < 1f) {
                    val scaled = Bitmap.createScaledBitmap(
                        raw,
                        (raw.width * scale).toInt().coerceAtLeast(1),
                        (raw.height * scale).toInt().coerceAtLeast(1),
                        true
                    )
                    if (scaled != raw) raw.recycle()
                    scaled
                } else {
                    raw
                }
            }
        } finally {
            runCatching { retriever.release() }
        }
    }
}
