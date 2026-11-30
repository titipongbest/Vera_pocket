package com.titipong.verapocket.ui

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.media.AudioAttributes
import android.media.MediaDataSource
import android.media.MediaPlayer
import android.view.Surface
import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PermMedia
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.titipong.verapocket.fs.VaultFileEntry
import com.titipong.verapocket.fs.VaultFileReader
import kotlinx.coroutines.delay
import java.util.Locale

enum class MediaFilter(val label: String) {
    ALL("ทั้งหมด"),
    IMAGES("รูปภาพ"),
    VIDEOS("วิดีโอ"),
    OTHER("ไฟล์อื่นๆ")
}

object MediaFileClassifier {
    private val imageExtensions = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif")
    private val videoExtensions = setOf("mp4", "m4v", "mkv", "webm", "mov", "3gp", "avi", "ts")

    fun extensionOf(fileName: String): String =
        fileName.substringAfterLast('.', "").lowercase(Locale.US)

    fun isImage(fileName: String): Boolean = extensionOf(fileName) in imageExtensions

    fun isVideo(fileName: String): Boolean = extensionOf(fileName) in videoExtensions

    fun matchesFilter(entry: VaultFileEntry, filter: MediaFilter): Boolean {
        if (entry.isDirectory) return true
        return when (filter) {
            MediaFilter.ALL -> true
            MediaFilter.IMAGES -> isImage(entry.name)
            MediaFilter.VIDEOS -> isVideo(entry.name)
            MediaFilter.OTHER -> !isImage(entry.name) && !isVideo(entry.name)
        }
    }
}

/**
 * In-App Import Media Filter chooser: lets the user pick strictly Photos Only,
 * Videos Only, or Photos & Videos (multi-select).
 */
@Composable
fun InAppMediaImportDialog(
    onDismiss: () -> Unit,
    onPickImagesOnly: () -> Unit,
    onPickVideosOnly: () -> Unit,
    onPickImagesAndVideos: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "นำเข้ารูปภาพ / วิดีโอ",
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "เลือกประเภทสื่อที่ต้องการกรองเพื่อนำเข้าคอนเทนเนอร์ (เลือกได้หลายไฟล์พร้อมกัน):",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                MediaImportOptionCard(
                    icon = Icons.Default.Image,
                    title = "เฉพาะรูปภาพ (Photos Only)",
                    subtitle = "กรองแสดงเฉพาะไฟล์รูป JPG, PNG, WebP, HEIC",
                    onClick = onPickImagesOnly
                )
                MediaImportOptionCard(
                    icon = Icons.Default.VideoLibrary,
                    title = "เฉพาะวิดีโอ (Videos Only)",
                    subtitle = "กรองแสดงเฉพาะไฟล์วิดีโอ MP4, MOV, MKV, WebM",
                    onClick = onPickVideosOnly
                )
                MediaImportOptionCard(
                    icon = Icons.Default.PermMedia,
                    title = "รูปภาพและวิดีโอ (Photos & Videos)",
                    subtitle = "กรองแสดงเฉพาะสื่อรูปภาพและวิดีโอทั้งหมด",
                    onClick = onPickImagesAndVideos
                )
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("ยกเลิก")
            }
        }
    )
}

@Composable
private fun MediaImportOptionCard(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit
) {
    ElevatedCard(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(28.dp)
            )
            Spacer(Modifier.width(12.dp))
            Column {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/**
 * Full-Screen In-App Photo Viewer with pinch-to-zoom, pan, double-tap zoom, and prev/next navigation.
 * Decrypted strictly in RAM — zero plaintext temp files written to disk.
 */
@Composable
fun InAppImageViewerOverlay(
    entry: VaultFileEntry,
    bitmap: Bitmap,
    siblingMedia: List<VaultFileEntry>,
    onNavigateTo: (VaultFileEntry) -> Unit,
    onOpenExternal: () -> Unit,
    onExport: () -> Unit,
    onClose: () -> Unit
) {
    BackHandler(onBack = onClose)

    var scale by remember(entry.path) { mutableFloatStateOf(1f) }
    var offset by remember(entry.path) { mutableStateOf(Offset.Zero) }

    val currentIndex = siblingMedia.indexOfFirst { it.path == entry.path }
    val prevItem = if (currentIndex > 0) siblingMedia[currentIndex - 1] else null
    val nextItem = if (currentIndex in 0 until siblingMedia.lastIndex) siblingMedia[currentIndex + 1] else null

    Surface(
        color = Color.Black,
        modifier = Modifier.fillMaxSize()
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
        ) {
            // Zoomable & pannable image canvas
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(entry.path) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            val nextScale = (scale * zoom).coerceIn(1f, 5f)
                            scale = nextScale
                            offset = if (nextScale > 1f) {
                                Offset(offset.x + pan.x, offset.y + pan.y)
                            } else {
                                Offset.Zero
                            }
                        }
                    }
                    .pointerInput(entry.path) {
                        detectTapGestures(
                            onDoubleTap = {
                                if (scale > 1.2f) {
                                    scale = 1f
                                    offset = Offset.Zero
                                } else {
                                    scale = 2.5f
                                }
                            }
                        )
                    },
                contentAlignment = Alignment.Center
            ) {
                Image(
                    bitmap = bitmap.asImageBitmap(),
                    contentDescription = entry.name,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                            translationX = offset.x
                            translationY = offset.y
                        }
                )
            }

            // Top overlay bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.65f))
                    .padding(horizontal = 8.dp, vertical = 8.dp)
                    .align(Alignment.TopCenter),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onClose) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "ปิด",
                        tint = Color.White
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = entry.name,
                        color = Color.White,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val idxLabel = if (currentIndex >= 0 && siblingMedia.size > 1) {
                        "รูปที่ ${currentIndex + 1}/${siblingMedia.size} • "
                    } else {
                        ""
                    }
                    Text(
                        text = "${idxLabel}In-App RAM Viewer (ไม่สร้างไฟล์ชั่วคราว)",
                        color = Color(0xFF34D399),
                        style = MaterialTheme.typography.labelSmall
                    )
                }
                IconButton(onClick = onOpenExternal) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                        contentDescription = "เปิดด้วยแอปภายนอก",
                        tint = Color.White
                    )
                }
                IconButton(onClick = onExport) {
                    Icon(
                        imageVector = Icons.Default.Download,
                        contentDescription = "ส่งออกไฟล์",
                        tint = Color.White
                    )
                }
            }

            // Prev / Next navigation bar
            if (prevItem != null || nextItem != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color.Black.copy(alpha = 0.55f))
                        .padding(horizontal = 16.dp, vertical = 10.dp)
                        .align(Alignment.BottomCenter),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(
                        onClick = { prevItem?.let(onNavigateTo) },
                        enabled = prevItem != null
                    ) {
                        Icon(Icons.Default.ChevronLeft, contentDescription = null, tint = Color.White)
                        Text("ก่อนหน้า", color = if (prevItem != null) Color.White else Color.Gray)
                    }
                    Text(
                        text = "แตะสองครั้งเพื่อซูม",
                        color = Color.LightGray,
                        style = MaterialTheme.typography.labelSmall
                    )
                    TextButton(
                        onClick = { nextItem?.let(onNavigateTo) },
                        enabled = nextItem != null
                    ) {
                        Text("ถัดไป", color = if (nextItem != null) Color.White else Color.Gray)
                        Icon(Icons.Default.ChevronRight, contentDescription = null, tint = Color.White)
                    }
                }
            }
        }
    }
}

/**
 * Streams encrypted video on-the-fly from [VaultFileReader] directly into Android [MediaPlayer]
 * without writing a single plaintext byte to disk!
 */
private class VaultStreamMediaDataSource(
    private val reader: VaultFileReader
) : MediaDataSource() {
    override fun getSize(): Long = reader.sizeBytes

    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        return reader.readAt(position, buffer, offset, size)
    }

    override fun close() {
        reader.close()
    }
}

/**
 * Full-Screen In-App Video Player streaming directly from VeraCrypt XTS sectors in RAM.
 */
@Composable
fun InAppVideoPlayerOverlay(
    entry: VaultFileEntry,
    reader: VaultFileReader,
    siblingVideos: List<VaultFileEntry>,
    onNavigateTo: (VaultFileEntry) -> Unit,
    onOpenExternal: () -> Unit,
    onExport: () -> Unit,
    onClose: () -> Unit
) {
    BackHandler(onBack = onClose)

    val currentIndex = siblingVideos.indexOfFirst { it.path == entry.path }
    val prevVideo = if (currentIndex > 0) siblingVideos[currentIndex - 1] else null
    val nextVideo = if (currentIndex in 0 until siblingVideos.lastIndex) siblingVideos[currentIndex + 1] else null

    var mediaPlayer by remember(entry.path) { mutableStateOf<MediaPlayer?>(null) }
    var isPrepared by remember(entry.path) { mutableStateOf(false) }
    var isPlaying by remember(entry.path) { mutableStateOf(false) }
    var isMuted by remember(entry.path) { mutableStateOf(false) }
    var durationMs by remember(entry.path) { mutableIntStateOf(0) }
    var positionMs by remember(entry.path) { mutableIntStateOf(0) }
    var videoAspectRatio by remember(entry.path) { mutableFloatStateOf(16f / 9f) }
    var playerError by remember(entry.path) { mutableStateOf<String?>(null) }

    // Poll playback position while playing
    LaunchedEffect(mediaPlayer, isPrepared, isPlaying) {
        while (isPrepared && mediaPlayer != null) {
            runCatching {
                val mp = mediaPlayer ?: return@runCatching
                positionMs = mp.currentPosition.coerceAtLeast(0)
                if (durationMs <= 0 && mp.duration > 0) {
                    durationMs = mp.duration
                }
            }
            delay(250L)
        }
    }

    DisposableEffect(entry.path) {
        onDispose {
            runCatching {
                mediaPlayer?.stop()
                mediaPlayer?.release()
            }
            mediaPlayer = null
            runCatching { reader.close() }
        }
    }

    Surface(
        color = Color.Black,
        modifier = Modifier.fillMaxSize()
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
        ) {
            // Video rendering surface
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                AndroidView(
                    factory = { ctx ->
                        TextureView(ctx).apply {
                            surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                                override fun onSurfaceTextureAvailable(
                                    surfaceTexture: SurfaceTexture,
                                    width: Int,
                                    height: Int
                                ) {
                                    val surface = Surface(surfaceTexture)
                                    val dataSource = VaultStreamMediaDataSource(reader)
                                    val mp = MediaPlayer()
                                    mediaPlayer = mp
                                    runCatching {
                                        mp.setAudioAttributes(
                                            AudioAttributes.Builder()
                                                .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                                .build()
                                        )
                                        mp.setSurface(surface)
                                        mp.setDataSource(dataSource)
                                        mp.setOnVideoSizeChangedListener { _, w, h ->
                                            if (w > 0 && h > 0) {
                                                videoAspectRatio = w.toFloat() / h.toFloat()
                                            }
                                        }
                                        mp.setOnPreparedListener { ready ->
                                            isPrepared = true
                                            durationMs = ready.duration.coerceAtLeast(0)
                                            ready.start()
                                            isPlaying = true
                                        }
                                        mp.setOnCompletionListener {
                                            isPlaying = false
                                            positionMs = durationMs
                                        }
                                        mp.setOnErrorListener { _, what, extra ->
                                            playerError = "ไม่สามารถเล่นวิดีโอนี้ได้ในตัวเล่นพื้นฐาน (Codec $what/$extra)"
                                            isPrepared = false
                                            isPlaying = false
                                            true
                                        }
                                        mp.prepareAsync()
                                    }.onFailure { err ->
                                        playerError = "เปิดสตรีมวิดีโอไม่สำเร็จ: ${err.message}"
                                    }
                                }

                                override fun onSurfaceTextureSizeChanged(
                                    surfaceTexture: SurfaceTexture,
                                    width: Int,
                                    height: Int
                                ) = Unit

                                override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                                    runCatching {
                                        mediaPlayer?.stop()
                                        mediaPlayer?.release()
                                    }
                                    mediaPlayer = null
                                    return true
                                }

                                override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
                            }
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(videoAspectRatio.coerceIn(0.4f, 2.5f))
                )

                if (!isPrepared && playerError == null) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(color = Color(0xFF34D399))
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = "กำลังถอดรหัสสตรีมวิดีโอ On-the-fly...",
                            color = Color.White,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }

                if (playerError != null) {
                    ElevatedCard(modifier = Modifier.padding(24.dp)) {
                        Column(
                            modifier = Modifier.padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = playerError ?: "",
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Spacer(Modifier.height(10.dp))
                            TextButton(onClick = onOpenExternal) {
                                Text("เปิดด้วยแอปวิดีโอภายนอก (เช่น VLC / MX Player)")
                            }
                            TextButton(onClick = onExport) {
                                Text("ส่งออกไฟล์วิดีโอ")
                            }
                        }
                    }
                }
            }

            // Top overlay bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.7f))
                    .padding(horizontal = 8.dp, vertical = 8.dp)
                    .align(Alignment.TopCenter),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onClose) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "ปิด",
                        tint = Color.White
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = entry.name,
                        color = Color.White,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "In-App Video Player • On-the-fly XTS (ไม่สร้างไฟล์ชั่วคราว)",
                        color = Color(0xFF34D399),
                        style = MaterialTheme.typography.labelSmall
                    )
                }
                IconButton(
                    onClick = {
                        isMuted = !isMuted
                        val vol = if (isMuted) 0f else 1f
                        runCatching { mediaPlayer?.setVolume(vol, vol) }
                    }
                ) {
                    Icon(
                        imageVector = if (isMuted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                        contentDescription = "เปิด/ปิดเสียง",
                        tint = Color.White
                    )
                }
                IconButton(onClick = onOpenExternal) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                        contentDescription = "เปิดด้วยแอปภายนอก",
                        tint = Color.White
                    )
                }
                IconButton(onClick = onExport) {
                    Icon(
                        imageVector = Icons.Default.Download,
                        contentDescription = "ส่งออกวิดีโอ",
                        tint = Color.White
                    )
                }
            }

            // Bottom playback controls
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.75f))
                    .padding(horizontal = 16.dp, vertical = 12.dp)
                    .align(Alignment.BottomCenter)
            ) {
                val safeDuration = durationMs.coerceAtLeast(1)
                Slider(
                    value = positionMs.coerceIn(0, safeDuration).toFloat(),
                    onValueChange = { target ->
                        positionMs = target.toInt()
                        runCatching { mediaPlayer?.seekTo(positionMs) }
                    },
                    valueRange = 0f..safeDuration.toFloat(),
                    enabled = isPrepared && durationMs > 0,
                    colors = SliderDefaults.colors(
                        thumbColor = Color(0xFF34D399),
                        activeTrackColor = Color(0xFF34D399)
                    )
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = formatDurationMs(positionMs),
                        color = Color.LightGray,
                        style = MaterialTheme.typography.labelSmall
                    )
                    Text(
                        text = formatDurationMs(durationMs),
                        color = Color.LightGray,
                        style = MaterialTheme.typography.labelSmall
                    )
                }

                Spacer(Modifier.height(6.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = { prevVideo?.let(onNavigateTo) },
                        enabled = prevVideo != null
                    ) {
                        Icon(
                            Icons.Default.ChevronLeft,
                            contentDescription = "วิดีโอก่อนหน้า",
                            tint = if (prevVideo != null) Color.White else Color.DarkGray
                        )
                    }

                    IconButton(
                        onClick = {
                            val next = (positionMs - 10_000).coerceAtLeast(0)
                            positionMs = next
                            runCatching { mediaPlayer?.seekTo(next) }
                        },
                        enabled = isPrepared
                    ) {
                        Icon(Icons.Default.Replay10, contentDescription = "ถอยหลัง 10 วิ", tint = Color.White)
                    }

                    FilledIconButton(
                        onClick = {
                            val mp = mediaPlayer ?: return@FilledIconButton
                            if (isPlaying) {
                                runCatching { mp.pause() }
                                isPlaying = false
                            } else {
                                runCatching { mp.start() }
                                isPlaying = true
                            }
                        },
                        enabled = isPrepared,
                        modifier = Modifier.size(52.dp)
                    ) {
                        Icon(
                            imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = "เล่น/หยุดชั่วคราว",
                            modifier = Modifier.size(30.dp)
                        )
                    }

                    IconButton(
                        onClick = {
                            val next = (positionMs + 10_000).coerceAtMost(durationMs)
                            positionMs = next
                            runCatching { mediaPlayer?.seekTo(next) }
                        },
                        enabled = isPrepared
                    ) {
                        Icon(Icons.Default.Forward10, contentDescription = "เดินหน้า 10 วิ", tint = Color.White)
                    }

                    IconButton(
                        onClick = { nextVideo?.let(onNavigateTo) },
                        enabled = nextVideo != null
                    ) {
                        Icon(
                            Icons.Default.ChevronRight,
                            contentDescription = "วิดีโอถัดไป",
                            tint = if (nextVideo != null) Color.White else Color.DarkGray
                        )
                    }
                }
            }
        }
    }
}

private fun formatDurationMs(ms: Int): String {
    val totalSec = (ms / 1000).coerceAtLeast(0)
    val hrs = totalSec / 3600
    val mins = (totalSec % 3600) / 60
    val secs = totalSec % 60
    return if (hrs > 0) {
        String.format(Locale.US, "%d:%02d:%02d", hrs, mins, secs)
    } else {
        String.format(Locale.US, "%02d:%02d", mins, secs)
    }
}
