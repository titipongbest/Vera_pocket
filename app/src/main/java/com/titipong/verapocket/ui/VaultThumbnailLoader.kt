package com.titipong.verapocket.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.os.Build
import android.util.LruCache
import com.titipong.verapocket.crypto.SecureBytes
import com.titipong.verapocket.fs.VaultFileEntry
import com.titipong.verapocket.fs.VaultFileReader
import com.titipong.verapocket.service.VaultSessionManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import kotlin.coroutines.coroutineContext

data class VideoThumbnailBundle(
    val frames: List<Bitmap>,
    val durationMs: Long
)

/**
 * High-speed 100% RAM-only thumbnail generator and LRU cache for encrypted Photos & Videos.
 * - Image thumbnails:
 *   1. Fast-path reads ONLY the first 64 KB of JPEGs to extract the embedded EXIF thumbnail (< 2 ms).
 *   2. Falls back to downsampled full decode (hardware AES-CE + coalesced cluster reads) + EXIF rotation.
 * - Video thumbnails:
 *   1. Streams on-the-fly via `MediaMetadataRetriever` + `MediaDataSource` (zero temp files).
 *   2. Emits frame #1 immediately, then extracts up to 4 keyframe scenes across the video for animated preview!
 * - Separate image (4 permits) and video (2 permits) queues so videos never block photos.
 * - All RAM caches are evicted immediately when the vault locks.
 */
object VaultThumbnailLoader {
    private const val MAX_IMAGE_CACHE_KB = 16 * 1024 // 16 MiB
    private const val MAX_VIDEO_CACHE_KB = 16 * 1024 // 16 MiB
    private const val MAX_FULL_IMAGE_CACHE_KB = 48 * 1024 // 48 MiB RAM-only cache for instant pager swipes
    private const val TARGET_IMAGE_THUMB_PX = 192
    private const val TARGET_VIDEO_THUMB_PX = 160
    private const val MAX_FULL_IMAGE_EDGE_PX = 2048
    private const val EXIF_HEAD_PROBE_BYTES = 64 * 1024
    private const val MAX_IMAGE_BYTES_FOR_THUMB = 40L * 1024L * 1024L

    private val imageSemaphore = Semaphore(permits = 4)
    private val videoSemaphore = Semaphore(permits = 2)
    private val fullImageSemaphore = Semaphore(permits = 2)

    private val imageCache = object : LruCache<String, Bitmap>(MAX_IMAGE_CACHE_KB) {
        override fun sizeOf(key: String, value: Bitmap): Int {
            return (value.byteCount / 1024).coerceAtLeast(1)
        }
    }

    private val videoCache = object : LruCache<String, VideoThumbnailBundle>(MAX_VIDEO_CACHE_KB) {
        override fun sizeOf(key: String, value: VideoThumbnailBundle): Int {
            val bytes = value.frames.sumOf { it.byteCount }
            return (bytes / 1024).coerceAtLeast(1)
        }
    }

    private val fullImageCache = object : LruCache<String, Bitmap>(MAX_FULL_IMAGE_CACHE_KB) {
        override fun sizeOf(key: String, value: Bitmap): Int {
            return (value.byteCount / 1024).coerceAtLeast(1)
        }
    }

    fun cacheKey(sessionUnlockedAt: Long, entry: VaultFileEntry): String =
        "$sessionUnlockedAt:${entry.path}:${entry.sizeBytes}:${entry.lastModifiedEpochMs}"

    fun getCachedImage(entry: VaultFileEntry): Bitmap? {
        val session = VaultSessionManager.activeSession.value ?: return null
        return imageCache.get(cacheKey(session.unlockedAtEpochMs, entry))
    }

    fun getCachedVideo(entry: VaultFileEntry): VideoThumbnailBundle? {
        val session = VaultSessionManager.activeSession.value ?: return null
        return videoCache.get(cacheKey(session.unlockedAtEpochMs, entry))
    }

    fun getCachedFullImage(entry: VaultFileEntry): Bitmap? {
        val session = VaultSessionManager.activeSession.value ?: return null
        return fullImageCache.get(cacheKey(session.unlockedAtEpochMs, entry))
    }

    fun putFullImage(entry: VaultFileEntry, bitmap: Bitmap) {
        val session = VaultSessionManager.activeSession.value ?: return
        fullImageCache.put(cacheKey(session.unlockedAtEpochMs, entry), bitmap)
    }

    fun clearAll() {
        imageCache.evictAll()
        videoCache.evictAll()
        fullImageCache.evictAll()
    }

    /**
     * Decrypts, downsamples (max 2048px edge for fast 60/120fps GPU texture upload), EXIF-rotates,
     * and caches a full-screen image in RAM only (zero temp files; wiped on vault lock).
     */
    suspend fun loadFullImage(entry: VaultFileEntry): Bitmap? {
        if (entry.isDirectory || entry.sizeBytes <= 0L) return null
        if (!MediaFileClassifier.isImage(entry.name)) return null

        val session = VaultSessionManager.activeSession.value ?: return null
        val key = cacheKey(session.unlockedAtEpochMs, entry)
        fullImageCache.get(key)?.let { return it }

        return fullImageSemaphore.withPermit {
            fullImageCache.get(key)?.let { return@withPermit it }
            withContext(Dispatchers.IO) {
                val active = VaultSessionManager.activeSession.value ?: return@withContext null
                if (active.unlockedAtEpochMs != session.unlockedAtEpochMs || active.volume.isClosed) {
                    return@withContext null
                }
                val bytes = runCatching { active.fileSystem.readFile(entry.path) }.getOrNull()
                    ?: return@withContext null
                try {
                    val ext = MediaFileClassifier.extensionOf(entry.name)
                    val preferRgb565 = ext == "jpg" || ext == "jpeg"
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null

                    var sampleSize = 1
                    while (bounds.outWidth / sampleSize > MAX_FULL_IMAGE_EDGE_PX ||
                        bounds.outHeight / sampleSize > MAX_FULL_IMAGE_EDGE_PX
                    ) {
                        sampleSize *= 2
                    }

                    val opts = BitmapFactory.Options().apply {
                        inSampleSize = sampleSize
                        if (preferRgb565) {
                            inPreferredConfig = Bitmap.Config.RGB_565
                        }
                    }
                    val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                        ?: return@withContext null
                    val orientation = runCatching {
                        ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(
                            ExifInterface.TAG_ORIENTATION,
                            ExifInterface.ORIENTATION_NORMAL
                        )
                    }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
                    val rotated = rotateBitmapIfNeeded(decoded, orientation)

                    if (VaultSessionManager.activeSession.value?.unlockedAtEpochMs == session.unlockedAtEpochMs) {
                        fullImageCache.put(key, rotated)
                    }
                    rotated
                } finally {
                    SecureBytes.wipe(bytes)
                }
            }
        }
    }

    suspend fun loadImageThumbnail(entry: VaultFileEntry): Bitmap? {
        if (entry.isDirectory || entry.sizeBytes <= 0L) return null
        if (!MediaFileClassifier.isImage(entry.name)) return null
        if (entry.sizeBytes > MAX_IMAGE_BYTES_FOR_THUMB) return null

        val session = VaultSessionManager.activeSession.value ?: return null
        val key = cacheKey(session.unlockedAtEpochMs, entry)
        imageCache.get(key)?.let { return it }

        return imageSemaphore.withPermit {
            imageCache.get(key)?.let { return@withPermit it }
            withContext(Dispatchers.IO) {
                val active = VaultSessionManager.activeSession.value ?: return@withContext null
                if (active.unlockedAtEpochMs != session.unlockedAtEpochMs || active.volume.isClosed) {
                    return@withContext null
                }

                val ext = MediaFileClassifier.extensionOf(entry.name)
                val isJpeg = ext == "jpg" || ext == "jpeg"
                var orientation = ExifInterface.ORIENTATION_NORMAL

                // Fast-path: read ONLY first 64 KB of JPEG to grab embedded EXIF thumbnail!
                if (isJpeg && entry.sizeBytes > EXIF_HEAD_PROBE_BYTES) {
                    val fastBmp = runCatching {
                        val headLen = minOf(EXIF_HEAD_PROBE_BYTES.toLong(), entry.sizeBytes).toInt()
                        val headBuf = ByteArray(headLen)
                        try {
                            active.fileSystem.openFileReader(entry.path).use { reader ->
                                var got = 0
                                while (got < headLen) {
                                    val n = reader.readAt(got.toLong(), headBuf, got, headLen - got)
                                    if (n <= 0) break
                                    got += n
                                }
                            }
                            val exif = ExifInterface(ByteArrayInputStream(headBuf))
                            orientation = exif.getAttributeInt(
                                ExifInterface.TAG_ORIENTATION,
                                ExifInterface.ORIENTATION_NORMAL
                            )
                            val thumbBytes = exif.thumbnailBytes
                            if (thumbBytes != null && thumbBytes.isNotEmpty()) {
                                decodeImageThumbnail(thumbBytes)?.let { raw ->
                                    rotateBitmapIfNeeded(raw, orientation)
                                }
                            } else {
                                null
                            }
                        } finally {
                            SecureBytes.wipe(headBuf)
                        }
                    }.getOrNull()

                    if (fastBmp != null) {
                        if (VaultSessionManager.activeSession.value?.unlockedAtEpochMs == session.unlockedAtEpochMs) {
                            imageCache.put(key, fastBmp)
                        }
                        return@withContext fastBmp
                    }
                }

                // Fallback: full file decode (hardware AES-CE + coalesced cluster reads)
                val bmp = runCatching {
                    val bytes = active.fileSystem.readFile(entry.path)
                    try {
                        if (isJpeg && orientation == ExifInterface.ORIENTATION_NORMAL) {
                            orientation = runCatching {
                                ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(
                                    ExifInterface.TAG_ORIENTATION,
                                    ExifInterface.ORIENTATION_NORMAL
                                )
                            }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
                        }
                        decodeImageThumbnail(bytes)?.let { raw ->
                            rotateBitmapIfNeeded(raw, orientation)
                        }
                    } finally {
                        SecureBytes.wipe(bytes)
                    }
                }.getOrNull()

                if (bmp != null && VaultSessionManager.activeSession.value?.unlockedAtEpochMs == session.unlockedAtEpochMs) {
                    imageCache.put(key, bmp)
                }
                bmp
            }
        }
    }

    /**
     * Progressively extracts video thumbnails directly from XTS sectors:
     * 1. Emits the first keyframe immediately for instant UI display.
     * 2. Extracts up to 4 keyframes spread across the video (10%, 35%, 60%, 85%) for animated preview.
     */
    suspend fun loadVideoPreview(
        entry: VaultFileEntry,
        onUpdate: (VideoThumbnailBundle) -> Unit
    ) {
        if (entry.isDirectory || entry.sizeBytes <= 0L) return
        if (!MediaFileClassifier.isVideo(entry.name)) return

        val session = VaultSessionManager.activeSession.value ?: return
        val key = cacheKey(session.unlockedAtEpochMs, entry)
        val cached = videoCache.get(key)
        if (cached != null) {
            onUpdate(cached)
            if (cached.frames.size > 1 || cached.durationMs in 1L..1499L) {
                return
            }
        }

        videoSemaphore.withPermit {
            val recheck = videoCache.get(key)
            if (recheck != null && (recheck.frames.size > 1 || recheck.durationMs in 1L..1499L)) {
                onUpdate(recheck)
                return@withPermit
            }

            withContext(Dispatchers.IO) {
                val active = VaultSessionManager.activeSession.value ?: return@withContext
                if (active.unlockedAtEpochMs != session.unlockedAtEpochMs || active.volume.isClosed) {
                    return@withContext
                }

                runCatching {
                    active.fileSystem.openFileReader(entry.path).use { reader ->
                        val retriever = MediaMetadataRetriever()
                        try {
                            val dataSource = object : MediaDataSource() {
                                override fun getSize(): Long = reader.sizeBytes
                                override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int =
                                    reader.readAt(position, buffer, offset, size)
                                override fun close() = Unit
                            }
                            retriever.setDataSource(dataSource)

                            val durationMs = retriever.extractMetadata(
                                MediaMetadataRetriever.METADATA_KEY_DURATION
                            )?.toLongOrNull() ?: 0L

                            val sceneTimestampsUs = when {
                                durationMs >= 4000L -> listOf(
                                    (durationMs * 100L), // 10%
                                    (durationMs * 350L), // 35%
                                    (durationMs * 600L), // 60%
                                    (durationMs * 850L)  // 85%
                                )
                                durationMs >= 1500L -> listOf(
                                    (durationMs * 150L),
                                    (durationMs * 500L),
                                    (durationMs * 850L)
                                )
                                else -> listOf(0L)
                            }

                            val collected = ArrayList<Bitmap>(sceneTimestampsUs.size)

                            // Stage 1: Grab first frame immediately so thumbnail appears fast
                            val firstFrame = extractScaledVideoFrame(retriever, sceneTimestampsUs[0])
                                ?: extractScaledVideoFrame(retriever, 0L)
                            if (firstFrame != null) {
                                collected.add(firstFrame)
                                val firstBundle = VideoThumbnailBundle(collected.toList(), durationMs)
                                if (VaultSessionManager.activeSession.value?.unlockedAtEpochMs == session.unlockedAtEpochMs) {
                                    videoCache.put(key, firstBundle)
                                    withContext(Dispatchers.Main) {
                                        onUpdate(firstBundle)
                                    }
                                }
                            }

                            // Stage 2: Extract additional scene frames across the clip
                            for (i in 1 until sceneTimestampsUs.size) {
                                coroutineContext.ensureActive()
                                val stillActive = VaultSessionManager.activeSession.value
                                if (stillActive == null ||
                                    stillActive.unlockedAtEpochMs != session.unlockedAtEpochMs ||
                                    stillActive.volume.isClosed
                                ) {
                                    break
                                }
                                val frame = extractScaledVideoFrame(retriever, sceneTimestampsUs[i])
                                if (frame != null) {
                                    collected.add(frame)
                                }
                            }

                            if (collected.size > 1 &&
                                VaultSessionManager.activeSession.value?.unlockedAtEpochMs == session.unlockedAtEpochMs
                            ) {
                                val fullBundle = VideoThumbnailBundle(collected.toList(), durationMs)
                                videoCache.put(key, fullBundle)
                                withContext(Dispatchers.Main) {
                                    onUpdate(fullBundle)
                                }
                            }
                        } finally {
                            runCatching { retriever.release() }
                        }
                    }
                }
            }
        }
    }

    private fun decodeImageThumbnail(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sample = 1
        while (bounds.outWidth / (sample * 2) >= TARGET_IMAGE_THUMB_PX &&
            bounds.outHeight / (sample * 2) >= TARGET_IMAGE_THUMB_PX
        ) {
            sample *= 2
        }

        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }

    private fun rotateBitmapIfNeeded(src: Bitmap, orientation: Int): Bitmap {
        val degrees = when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> return src
        }
        val matrix = Matrix().apply { postRotate(degrees) }
        val rotated = Bitmap.createBitmap(src, 0, 0, src.width, src.height, matrix, true)
        if (rotated != src) src.recycle()
        return rotated
    }

    private fun extractScaledVideoFrame(retriever: MediaMetadataRetriever, timeUs: Long): Bitmap? {
        val raw = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            retriever.getScaledFrameAtTime(
                timeUs,
                MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                TARGET_VIDEO_THUMB_PX,
                TARGET_VIDEO_THUMB_PX
            )
        } else {
            val full = retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: return null
            val scale = TARGET_VIDEO_THUMB_PX.toFloat() / maxOf(full.width, full.height).coerceAtLeast(1)
            if (scale < 1f) {
                val scaled = Bitmap.createScaledBitmap(
                    full,
                    (full.width * scale).toInt().coerceAtLeast(1),
                    (full.height * scale).toInt().coerceAtLeast(1),
                    true
                )
                if (scaled != full) full.recycle()
                scaled
            } else {
                full
            }
        } ?: return null

        // Convert to compact RGB_565 (half RAM compared to ARGB_8888) for smooth multi-scene caching
        return if (raw.config != Bitmap.Config.RGB_565) {
            val compact = raw.copy(Bitmap.Config.RGB_565, false)
            if (compact != null && compact != raw) {
                raw.recycle()
                compact
            } else {
                raw
            }
        } else {
            raw
        }
    }
}
