package com.titipong.verapocket.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.key
import androidx.media3.common.AudioAttributes as Media3AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.Forward5
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PermMedia
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay5
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.titipong.verapocket.fs.VaultFileEntry
import com.titipong.verapocket.fs.VaultFileReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs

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

    fun isPdf(fileName: String): Boolean = extensionOf(fileName) == "pdf"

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
 * Full-Screen In-App Photo Viewer with horizontal swipe to switch photos,
 * pinch-to-zoom, pan when zoomed, double-tap zoom, and tap-to-toggle overlay chrome.
 * Decrypted strictly in RAM — zero plaintext temp files written to disk.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun InAppImageViewerOverlay(
    entry: VaultFileEntry,
    bitmap: Bitmap,
    siblingMedia: List<VaultFileEntry>,
    onOpenExternal: (VaultFileEntry) -> Unit,
    onExport: (VaultFileEntry) -> Unit,
    onClose: () -> Unit
) {
    BackHandler(onBack = onClose)

    // Ensure the initial photo is immediately present in the shared RAM LRU cache
    remember(entry.path, bitmap) {
        VaultThumbnailLoader.putFullImage(entry, bitmap)
        true
    }

    val pages = remember(siblingMedia, entry.path) {
        if (siblingMedia.any { it.path == entry.path }) siblingMedia else listOf(entry)
    }
    val initialPage = remember(pages, entry.path) {
        pages.indexOfFirst { it.path == entry.path }.coerceAtLeast(0)
    }
    val pagerState = rememberPagerState(initialPage = initialPage, pageCount = { pages.size })
    val coroutineScope = rememberCoroutineScope()

    var showControls by remember { mutableStateOf(true) }
    var isCurrentPageZoomed by remember { mutableStateOf(false) }

    val currentPage = pagerState.currentPage.coerceIn(0, (pages.size - 1).coerceAtLeast(0))
    val activeEntry = pages[currentPage]
    val hasPrev = currentPage > 0
    val hasNext = currentPage < pages.lastIndex

    // Reset zoom lock whenever page changes, and prefetch adjacent photos in RAM before the user swipes
    LaunchedEffect(currentPage, pages) {
        isCurrentPageZoomed = false
        val prefetchOrder = listOf(currentPage + 1, currentPage - 1, currentPage + 2)
        for (idx in prefetchOrder) {
            if (idx in pages.indices) {
                val target = pages[idx]
                if (VaultThumbnailLoader.getCachedFullImage(target) == null) {
                    launch(Dispatchers.IO) {
                        VaultThumbnailLoader.loadFullImage(target)
                    }
                }
            }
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
            HorizontalPager(
                state = pagerState,
                beyondBoundsPageCount = 1,
                pageSpacing = 12.dp,
                userScrollEnabled = !isCurrentPageZoomed,
                key = { idx -> pages[idx].path },
                modifier = Modifier.fillMaxSize()
            ) { pageIndex ->
                val pageEntry = pages[pageIndex]
                val isCurrent = pageIndex == pagerState.currentPage
                ZoomablePhotoPage(
                    entry = pageEntry,
                    initialBitmap = if (pageEntry.path == entry.path) bitmap else null,
                    isCurrentPage = isCurrent,
                    onToggleControls = { showControls = !showControls },
                    onZoomStateChanged = { zoomed ->
                        if (isCurrent) {
                            isCurrentPageZoomed = zoomed
                        }
                    }
                )
            }

            // Top overlay bar
            AnimatedVisibility(
                visible = showControls,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.align(Alignment.TopCenter)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color.Black.copy(alpha = 0.65f))
                        .padding(horizontal = 8.dp, vertical = 8.dp),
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
                            text = activeEntry.name,
                            color = Color.White,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val idxLabel = if (pages.size > 1) {
                            "รูปที่ ${currentPage + 1}/${pages.size} • "
                        } else {
                            ""
                        }
                        Text(
                            text = "${idxLabel}เลื่อนซ้าย-ขวาเปลี่ยนรูป • แตะ 2 ครั้งซูม",
                            color = Color(0xFF34D399),
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(onClick = { onOpenExternal(activeEntry) }) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                            contentDescription = "เปิดด้วยแอปภายนอก",
                            tint = Color.White
                        )
                    }
                    IconButton(onClick = { onExport(activeEntry) }) {
                        Icon(
                            imageVector = Icons.Default.Download,
                            contentDescription = "ส่งออกไฟล์",
                            tint = Color.White
                        )
                    }
                }
            }

            // Prev / Next navigation bar
            AnimatedVisibility(
                visible = showControls && pages.size > 1,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.align(Alignment.BottomCenter)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color.Black.copy(alpha = 0.55f))
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(
                        onClick = {
                            if (hasPrev) {
                                coroutineScope.launch {
                                    pagerState.animateScrollToPage(currentPage - 1)
                                }
                            }
                        },
                        enabled = hasPrev
                    ) {
                        Icon(Icons.Default.ChevronLeft, contentDescription = null, tint = Color.White)
                        Text("ก่อนหน้า", color = if (hasPrev) Color.White else Color.Gray)
                    }
                    Text(
                        text = "${currentPage + 1} / ${pages.size}",
                        color = Color.LightGray,
                        style = MaterialTheme.typography.labelSmall
                    )
                    TextButton(
                        onClick = {
                            if (hasNext) {
                                coroutineScope.launch {
                                    pagerState.animateScrollToPage(currentPage + 1)
                                }
                            }
                        },
                        enabled = hasNext
                    ) {
                        Text("ถัดไป", color = if (hasNext) Color.White else Color.Gray)
                        Icon(Icons.Default.ChevronRight, contentDescription = null, tint = Color.White)
                    }
                }
            }
        }
    }
}

@Composable
private fun ZoomablePhotoPage(
    entry: VaultFileEntry,
    initialBitmap: Bitmap?,
    isCurrentPage: Boolean,
    onToggleControls: () -> Unit,
    onZoomStateChanged: (Boolean) -> Unit
) {
    val cachedFull = remember(entry.path) {
        initialBitmap ?: VaultThumbnailLoader.getCachedFullImage(entry)
    }
    val cachedThumb = remember(entry.path) {
        VaultThumbnailLoader.getCachedImage(entry)
    }
    val fullBitmap by produceState<Bitmap?>(initialValue = cachedFull, key1 = entry.path) {
        if (value == null) {
            value = VaultThumbnailLoader.loadFullImage(entry)
        }
    }

    var targetScale by remember(entry.path) { mutableFloatStateOf(1f) }
    var isPinching by remember(entry.path) { mutableStateOf(false) }
    var panOffset by remember(entry.path) { mutableStateOf(Offset.Zero) }

    val animatedScale by animateFloatAsState(
        targetValue = targetScale,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "photoZoom"
    )
    val effectiveScale = if (isPinching) targetScale else animatedScale

    LaunchedEffect(isCurrentPage) {
        if (!isCurrentPage && targetScale > 1.01f) {
            targetScale = 1f
            panOffset = Offset.Zero
        }
    }
    LaunchedEffect(targetScale > 1.02f, isCurrentPage) {
        if (isCurrentPage) {
            onZoomStateChanged(targetScale > 1.02f)
        }
    }

    val latestToggleControls by rememberUpdatedState(onToggleControls)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(entry.path) {
                detectTapGestures(
                    onTap = { latestToggleControls() },
                    onDoubleTap = {
                        if (targetScale > 1.2f) {
                            targetScale = 1f
                            panOffset = Offset.Zero
                        } else {
                            targetScale = 2.5f
                        }
                    }
                )
            }
            .pointerInput(entry.path) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        val pressedCount = event.changes.count { it.pressed }
                        if (pressedCount == 0) break

                        val zoomChange = event.calculateZoom()
                        val panChange = event.calculatePan()

                        if (pressedCount >= 2 || targetScale > 1.02f) {
                            isPinching = pressedCount >= 2
                            val nextScale = (targetScale * zoomChange).coerceIn(1f, 5f)
                            targetScale = nextScale
                            if (nextScale > 1.02f) {
                                val maxX = (size.width * (nextScale - 1f) / 2f).coerceAtLeast(0f)
                                val maxY = (size.height * (nextScale - 1f) / 2f).coerceAtLeast(0f)
                                panOffset = Offset(
                                    x = (panOffset.x + panChange.x).coerceIn(-maxX, maxX),
                                    y = (panOffset.y + panChange.y).coerceIn(-maxY, maxY)
                                )
                            } else {
                                panOffset = Offset.Zero
                            }
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                        // When scale == 1f and single finger: DO NOT consume so HorizontalPager
                        // handles horizontal swipe & fling natively at 60/120 FPS!
                    } while (event.changes.any { it.pressed })
                    isPinching = false
                    if (targetScale <= 1.02f) {
                        targetScale = 1f
                        panOffset = Offset.Zero
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        val displayBmp = fullBitmap ?: cachedThumb
        if (displayBmp != null) {
            val imageBitmap = remember(displayBmp) { displayBmp.asImageBitmap() }
            Image(
                bitmap = imageBitmap,
                contentDescription = entry.name,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = effectiveScale
                        scaleY = effectiveScale
                        translationX = panOffset.x
                        translationY = panOffset.y
                    }
            )
            if (fullBitmap == null) {
                CircularProgressIndicator(
                    color = Color.White.copy(alpha = 0.7f),
                    strokeWidth = 2.dp,
                    modifier = Modifier
                        .size(26.dp)
                        .align(Alignment.BottomEnd)
                        .padding(16.dp)
                )
            }
        } else {
            CircularProgressIndicator(color = Color.White)
        }
    }
}

/**
 * Zero-temp-file Media3 [DataSource] streaming encrypted video on-the-fly directly from
 * VeraCrypt XTS sectors in RAM via [VaultFileReader].
 */
@OptIn(UnstableApi::class)
private class VaultExoDataSource(
    private val reader: VaultFileReader
) : BaseDataSource(/* isNetwork = */ false) {
    private var openedUri: Uri? = null
    private var position: Long = 0L
    private var bytesRemaining: Long = 0L
    private var opened: Boolean = false

    override fun open(dataSpec: DataSpec): Long {
        openedUri = dataSpec.uri
        transferInitializing(dataSpec)
        val totalSize = reader.sizeBytes
        if (dataSpec.position > totalSize) {
            throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        }
        position = dataSpec.position
        val available = totalSize - position
        bytesRemaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
            minOf(dataSpec.length, available)
        } else {
            available
        }
        opened = true
        transferStarted(dataSpec)
        return bytesRemaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining <= 0L) return C.RESULT_END_OF_INPUT
        val toRead = minOf(length.toLong(), bytesRemaining).toInt()
        val read = reader.readAt(position, buffer, offset, toRead)
        if (read <= 0) return C.RESULT_END_OF_INPUT
        position += read.toLong()
        bytesRemaining -= read.toLong()
        bytesTransferred(read)
        return read
    }

    override fun getUri(): Uri? = openedUri

    override fun close() {
        openedUri = null
        if (opened) {
            opened = false
            transferEnded()
        }
        // Keep `reader` open because ExoPlayer closes & reopens DataSource on seeks;
        // `reader` is closed cleanly by InAppVideoPlayerOverlay's DisposableEffect.
    }
}

private enum class GestureFeedbackZone {
    LEFT,
    CENTER,
    RIGHT
}

private data class VideoGestureFeedback(
    val zone: GestureFeedbackZone,
    val label: String,
    val isPlayPause: Boolean = false,
    val isNowPlaying: Boolean = false,
    val id: Long = System.nanoTime()
)

/**
 * Full-Screen In-App Video Player powered by AndroidX Media3 ExoPlayer + SurfaceView,
 * streaming directly from VeraCrypt XTS sectors in RAM (zero plaintext temp files).
 *
 * Fixes black-screen/audio-only HDR/HEVC/AV1 videos, missing duration, and unseekable
 * MKV/WebM/fMP4/MOV/TS streams while preserving all pro gestures:
 * - Single tap anywhere: show/hide top & bottom controls (with auto-hide while playing)
 * - Double tap left: rewind 5s (stacks on rapid double-taps)
 * - Double tap right: forward 5s (stacks on rapid double-taps)
 * - Double tap center: toggle play / pause
 * - Horizontal drag anywhere: fast real-time scrubbing with live keyframe updates
 */
@OptIn(UnstableApi::class)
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
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    var isLandscapeFullscreen by remember { mutableStateOf(false) }
    var isLandscapeVideo by remember(entry.path) { mutableStateOf(false) }

    BackHandler {
        if (isLandscapeFullscreen) {
            isLandscapeFullscreen = false
        } else {
            onClose()
        }
    }

    // Apply landscape orientation & immersive system bars when toggled to fullscreen
    LaunchedEffect(isLandscapeFullscreen, activity) {
        val act = activity ?: return@LaunchedEffect
        val window = act.window
        val insetsController = WindowCompat.getInsetsController(window, window.decorView)
        if (isLandscapeFullscreen) {
            act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            insetsController.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            insetsController.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            insetsController.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    // Always restore orientation & system bars when leaving the video player
    DisposableEffect(activity) {
        onDispose {
            val act = activity ?: return@onDispose
            runCatching {
                act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                WindowCompat.getInsetsController(act.window, act.window.decorView)
                    .show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    val currentIndex = siblingVideos.indexOfFirst { it.path == entry.path }
    val prevVideo = if (currentIndex > 0) siblingVideos[currentIndex - 1] else null
    val nextVideo = if (currentIndex in 0 until siblingVideos.lastIndex) siblingVideos[currentIndex + 1] else null

    var isPrepared by remember(entry.path) { mutableStateOf(false) }
    var isBuffering by remember(entry.path) { mutableStateOf(true) }
    var isPlaying by remember(entry.path) { mutableStateOf(false) }
    var isMuted by remember(entry.path) { mutableStateOf(false) }
    var durationMs by remember(entry.path) { mutableLongStateOf(0L) }
    var positionMs by remember(entry.path) { mutableLongStateOf(0L) }
    var playerError by remember(entry.path) { mutableStateOf<String?>(null) }

    // Controls visibility & auto-hide timer
    var controlsVisible by remember(entry.path) { mutableStateOf(true) }
    var controlsInteractTick by remember(entry.path) { mutableIntStateOf(0) }

    // Horizontal drag real-time scrubbing state
    var isScrubbing by remember(entry.path) { mutableStateOf(false) }
    var scrubStartPosMs by remember(entry.path) { mutableLongStateOf(0L) }
    var scrubTargetMs by remember(entry.path) { mutableLongStateOf(0L) }
    var isSliderDragging by remember(entry.path) { mutableStateOf(false) }
    var lastSliderLiveSeekMs by remember(entry.path) { mutableLongStateOf(0L) }

    // Double-tap visual feedback badge state (with rapid-tap accumulation)
    var gestureFeedback by remember(entry.path) { mutableStateOf<VideoGestureFeedback?>(null) }
    var cumulativeSkipSec by remember(entry.path) { mutableIntStateOf(0) }
    var lastSkipZone by remember(entry.path) { mutableStateOf<GestureFeedbackZone?>(null) }
    var lastSkipAtMs by remember(entry.path) { mutableLongStateOf(0L) }

    val exoPlayer = remember(entry.path, reader) {
        val renderersFactory = DefaultRenderersFactory(context)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            .setEnableDecoderFallback(true)
        val audioAttrs = Media3AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()
        val dataSourceFactory = DataSource.Factory { VaultExoDataSource(reader) }
        val extractorsFactory = DefaultExtractorsFactory()
            .setConstantBitrateSeekingEnabled(true)
        val mediaUri = Uri.parse("verapocket://vault/${Uri.encode(entry.name)}")
        val mediaSource = ProgressiveMediaSource.Factory(dataSourceFactory, extractorsFactory)
            .createMediaSource(MediaItem.fromUri(mediaUri))

        ExoPlayer.Builder(context, renderersFactory)
            .setAudioAttributes(audioAttrs, /* handleAudioFocus = */ true)
            .build()
            .apply {
                setMediaSource(mediaSource)
                playWhenReady = true
                prepare()
            }
    }

    DisposableEffect(exoPlayer) {
        val listener = object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    isLandscapeVideo = videoSize.width > videoSize.height
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                when (playbackState) {
                    Player.STATE_READY -> {
                        isPrepared = true
                        isBuffering = false
                        val d = exoPlayer.duration
                        if (d != C.TIME_UNSET && d > 0L) {
                            durationMs = d
                        }
                    }
                    Player.STATE_BUFFERING -> {
                        isBuffering = true
                    }
                    Player.STATE_ENDED -> {
                        isBuffering = false
                        isPlaying = false
                        val d = exoPlayer.duration
                        if (d != C.TIME_UNSET && d > 0L) {
                            durationMs = d
                            positionMs = d
                        }
                        controlsVisible = true
                    }
                    Player.STATE_IDLE -> {
                        isBuffering = false
                    }
                }
            }

            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
            }

            override fun onPlayerError(error: PlaybackException) {
                isBuffering = false
                isPlaying = false
                playerError = "ไม่สามารถเล่นวิดีโอนี้ในแอปได้ (${error.errorCodeName})"
                controlsVisible = true
            }
        }
        exoPlayer.addListener(listener)
        onDispose {
            exoPlayer.removeListener(listener)
            runCatching { exoPlayer.release() }
            runCatching { reader.close() }
        }
    }

    // Auto-clear gesture feedback pill after 750 ms
    LaunchedEffect(gestureFeedback?.id) {
        val current = gestureFeedback ?: return@LaunchedEffect
        delay(750L)
        if (gestureFeedback?.id == current.id) {
            gestureFeedback = null
        }
    }

    // Auto-hide controls after 3.5 seconds while playing
    LaunchedEffect(controlsVisible, isPlaying, isScrubbing, isSliderDragging, controlsInteractTick) {
        if (controlsVisible && isPlaying && !isScrubbing && !isSliderDragging && playerError == null) {
            delay(3500L)
            controlsVisible = false
        }
    }

    // Poll playback position & duration while active (paused during drag/scrub to prevent flicker)
    LaunchedEffect(exoPlayer, isPrepared, isPlaying, isScrubbing, isSliderDragging) {
        while (true) {
            if (isPrepared && !isScrubbing && !isSliderDragging) {
                val pos = exoPlayer.currentPosition.coerceAtLeast(0L)
                positionMs = pos
                val d = exoPlayer.duration
                if (d != C.TIME_UNSET && d > 0L && d != durationMs) {
                    durationMs = d
                }
            }
            delay(200L)
        }
    }

    fun seekExact(targetMs: Long) {
        val maxDur = if (durationMs > 0L) durationMs else Long.MAX_VALUE
        val clamped = targetMs.coerceIn(0L, maxDur)
        positionMs = clamped
        exoPlayer.setSeekParameters(SeekParameters.EXACT)
        exoPlayer.seekTo(clamped)
    }

    fun seekLiveKeyframe(targetMs: Long) {
        val maxDur = if (durationMs > 0L) durationMs else Long.MAX_VALUE
        val clamped = targetMs.coerceIn(0L, maxDur)
        positionMs = clamped
        exoPlayer.setSeekParameters(SeekParameters.CLOSEST_SYNC)
        exoPlayer.seekTo(clamped)
    }

    fun togglePlayPause() {
        if (!isPrepared) return
        if (exoPlayer.playbackState == Player.STATE_ENDED) {
            exoPlayer.seekTo(0L)
            exoPlayer.play()
        } else if (exoPlayer.isPlaying) {
            exoPlayer.pause()
        } else {
            exoPlayer.play()
        }
    }

    Surface(
        color = Color.Black,
        modifier = Modifier.fillMaxSize()
    ) {
        Box(
            modifier = if (isLandscapeFullscreen) {
                Modifier.fillMaxSize()
            } else {
                Modifier
                    .fillMaxSize()
                    .safeDrawingPadding()
            }
        ) {
            // SurfaceView-backed ExoPlayer PlayerView + full gesture overlay
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(entry.path) {
                        detectTapGestures(
                            onTap = {
                                controlsVisible = !controlsVisible
                                controlsInteractTick++
                            },
                            onDoubleTap = { tapOffset ->
                                if (!isPrepared) return@detectTapGestures
                                val third = size.width / 3f
                                val now = System.currentTimeMillis()
                                when {
                                    tapOffset.x < third -> {
                                        val curPos = exoPlayer.currentPosition.coerceAtLeast(0L)
                                        val target = (curPos - 5_000L).coerceAtLeast(0L)
                                        seekExact(target)
                                        if (lastSkipZone == GestureFeedbackZone.LEFT && now - lastSkipAtMs < 1100L) {
                                            cumulativeSkipSec -= 5
                                        } else {
                                            cumulativeSkipSec = -5
                                        }
                                        lastSkipZone = GestureFeedbackZone.LEFT
                                        lastSkipAtMs = now
                                        gestureFeedback = VideoGestureFeedback(
                                            zone = GestureFeedbackZone.LEFT,
                                            label = "$cumulativeSkipSec วิ"
                                        )
                                    }
                                    tapOffset.x > third * 2f -> {
                                        val curPos = exoPlayer.currentPosition.coerceAtLeast(0L)
                                        val upper = if (durationMs > 0L) durationMs else curPos + 5_000L
                                        val target = (curPos + 5_000L).coerceAtMost(upper)
                                        seekExact(target)
                                        if (lastSkipZone == GestureFeedbackZone.RIGHT && now - lastSkipAtMs < 1100L) {
                                            cumulativeSkipSec += 5
                                        } else {
                                            cumulativeSkipSec = 5
                                        }
                                        lastSkipZone = GestureFeedbackZone.RIGHT
                                        lastSkipAtMs = now
                                        gestureFeedback = VideoGestureFeedback(
                                            zone = GestureFeedbackZone.RIGHT,
                                            label = "+$cumulativeSkipSec วิ"
                                        )
                                    }
                                    else -> {
                                        val willPlay = !exoPlayer.isPlaying || exoPlayer.playbackState == Player.STATE_ENDED
                                        togglePlayPause()
                                        gestureFeedback = VideoGestureFeedback(
                                            zone = GestureFeedbackZone.CENTER,
                                            label = if (willPlay) "เล่นต่อ" else "หยุดชั่วคราว",
                                            isPlayPause = true,
                                            isNowPlaying = willPlay
                                        )
                                    }
                                }
                            }
                        )
                    }
                    .pointerInput(entry.path) {
                        var accumulatedPx = 0f
                        var lastSeekWallMs = 0L
                        var lastSeekVideoMs = 0L
                        detectHorizontalDragGestures(
                            onDragStart = {
                                if (!isPrepared || durationMs <= 0L) return@detectHorizontalDragGestures
                                val cur = exoPlayer.currentPosition.coerceIn(0L, durationMs)
                                accumulatedPx = 0f
                                scrubStartPosMs = cur
                                scrubTargetMs = cur
                                lastSeekWallMs = 0L
                                lastSeekVideoMs = cur
                                isScrubbing = true
                            },
                            onHorizontalDrag = { change, dragAmount ->
                                if (!isScrubbing || !isPrepared || durationMs <= 0L) return@detectHorizontalDragGestures
                                change.consume()
                                accumulatedPx += dragAmount
                                val widthPx = size.width.toFloat().coerceAtLeast(1f)
                                val fullSweepMs = (durationMs.toFloat() * 0.6f).coerceIn(15_000f, 120_000f)
                                val deltaMs = ((accumulatedPx / widthPx) * fullSweepMs).toLong()
                                val target = (scrubStartPosMs + deltaMs).coerceIn(0L, durationMs)
                                scrubTargetMs = target
                                positionMs = target

                                val now = System.currentTimeMillis()
                                if (now - lastSeekWallMs >= 90L && abs(target - lastSeekVideoMs) >= 200L) {
                                    lastSeekWallMs = now
                                    lastSeekVideoMs = target
                                    seekLiveKeyframe(target)
                                }
                            },
                            onDragEnd = {
                                if (isScrubbing) {
                                    seekExact(scrubTargetMs)
                                    isScrubbing = false
                                }
                            },
                            onDragCancel = {
                                if (isScrubbing) {
                                    seekExact(scrubTargetMs)
                                    isScrubbing = false
                                }
                            }
                        )
                    },
                contentAlignment = Alignment.Center
            ) {
                key(entry.path) {
                    AndroidView(
                        factory = { ctx ->
                            PlayerView(ctx).apply {
                                useController = false
                                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                                setShutterBackgroundColor(android.graphics.Color.BLACK)
                                keepScreenOn = true
                                player = exoPlayer
                            }
                        },
                        update = { view ->
                            if (view.player !== exoPlayer) {
                                view.player = exoPlayer
                            }
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                }

                if ((!isPrepared || isBuffering) && playerError == null && !isScrubbing) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(color = Color(0xFF34D399))
                        if (!isPrepared) {
                            Spacer(Modifier.height(10.dp))
                            Text(
                                text = "กำลังถอดรหัสสตรีมวิดีโอ On-the-fly...",
                                color = Color.White,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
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

            // Real-time horizontal scrub HUD overlay
            AnimatedVisibility(
                visible = isScrubbing && durationMs > 0L,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.align(Alignment.Center)
            ) {
                val deltaSec = (scrubTargetMs - scrubStartPosMs) / 1000L
                val deltaText = if (deltaSec >= 0L) "+${deltaSec} วิ" else "${deltaSec} วิ"
                val progress = (scrubTargetMs.toFloat() / durationMs.coerceAtLeast(1L).toFloat()).coerceIn(0f, 1f)
                Surface(
                    color = Color.Black.copy(alpha = 0.78f),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .width(196.dp)
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = "${formatDurationMs(scrubTargetMs)} / ${formatDurationMs(durationMs)}",
                            color = Color.White,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = deltaText,
                            color = if (deltaSec >= 0L) Color(0xFF34D399) else Color(0xFFFBBF24),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(Modifier.height(8.dp))
                        LinearProgressIndicator(
                            progress = { progress },
                            color = Color(0xFF34D399),
                            trackColor = Color.White.copy(alpha = 0.25f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(4.dp)
                                .clip(RoundedCornerShape(2.dp))
                        )
                    }
                }
            }

            // Double-tap feedback pill (Left -5s / Center Play-Pause / Right +5s)
            val fb = gestureFeedback
            if (fb != null && !isScrubbing) {
                val alignment = when (fb.zone) {
                    GestureFeedbackZone.LEFT -> Alignment.CenterStart
                    GestureFeedbackZone.CENTER -> Alignment.Center
                    GestureFeedbackZone.RIGHT -> Alignment.CenterEnd
                }
                Box(
                    modifier = Modifier
                        .align(alignment)
                        .padding(horizontal = 28.dp)
                ) {
                    Surface(
                        color = Color.Black.copy(alpha = 0.72f),
                        shape = if (fb.isPlayPause) CircleShape else RoundedCornerShape(24.dp)
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Icon(
                                imageVector = when {
                                    fb.isPlayPause && fb.isNowPlaying -> Icons.Default.PlayArrow
                                    fb.isPlayPause -> Icons.Default.Pause
                                    fb.zone == GestureFeedbackZone.LEFT -> Icons.Default.FastRewind
                                    else -> Icons.Default.FastForward
                                },
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(30.dp)
                            )
                            Text(
                                text = fb.label,
                                color = Color.White,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }

            // Top overlay bar (toggled on single tap)
            AnimatedVisibility(
                visible = controlsVisible,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.align(Alignment.TopCenter)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color.Black.copy(alpha = 0.7f))
                        .then(if (isLandscapeFullscreen) Modifier.displayCutoutPadding() else Modifier)
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = {
                        if (isLandscapeFullscreen) {
                            isLandscapeFullscreen = false
                        }
                        onClose()
                    }) {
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
                            text = "แตะ 2 ครั้งซ้าย/กลาง/ขวา • รูดซ้าย-ขวาเพื่อกรอ",
                            color = Color(0xFF34D399),
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(
                        onClick = {
                            controlsInteractTick++
                            isMuted = !isMuted
                            exoPlayer.volume = if (isMuted) 0f else 1f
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
            }

            // Bottom playback controls (toggled on single tap)
            AnimatedVisibility(
                visible = controlsVisible,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.align(Alignment.BottomCenter)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color.Black.copy(alpha = 0.75f))
                        .then(if (isLandscapeFullscreen) Modifier.displayCutoutPadding() else Modifier)
                        .padding(horizontal = 16.dp, vertical = if (isLandscapeFullscreen) 6.dp else 12.dp)
                ) {
                    val safeDuration = durationMs.coerceAtLeast(1L)
                    Slider(
                        value = positionMs.coerceIn(0L, safeDuration).toFloat(),
                        onValueChange = { target ->
                            isSliderDragging = true
                            controlsInteractTick++
                            val targetLong = target.toLong()
                            positionMs = targetLong
                            val now = System.currentTimeMillis()
                            if (now - lastSliderLiveSeekMs >= 90L) {
                                lastSliderLiveSeekMs = now
                                seekLiveKeyframe(targetLong)
                            }
                        },
                        onValueChangeFinished = {
                            seekExact(positionMs)
                            isSliderDragging = false
                            controlsInteractTick++
                        },
                        valueRange = 0f..safeDuration.toFloat(),
                        enabled = isPrepared && durationMs > 0L,
                        colors = SliderDefaults.colors(
                            thumbColor = Color(0xFF34D399),
                            activeTrackColor = Color(0xFF34D399)
                        )
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${formatDurationMs(positionMs)} / ${formatDurationMs(durationMs)}",
                            color = Color.LightGray,
                            style = MaterialTheme.typography.labelSmall
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(
                                onClick = {
                                    controlsInteractTick++
                                    isLandscapeFullscreen = !isLandscapeFullscreen
                                },
                                modifier = Modifier.size(34.dp)
                            ) {
                                Icon(
                                    imageVector = if (isLandscapeFullscreen) {
                                        Icons.Default.FullscreenExit
                                    } else {
                                        Icons.Default.Fullscreen
                                    },
                                    contentDescription = if (isLandscapeFullscreen) {
                                        "ออกจากเต็มจอแนวนอน"
                                    } else {
                                        "เต็มจอแนวนอน"
                                    },
                                    tint = if (isLandscapeFullscreen || isLandscapeVideo) {
                                        Color(0xFF34D399)
                                    } else {
                                        Color.White
                                    },
                                    modifier = Modifier.size(24.dp)
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(if (isLandscapeFullscreen) 2.dp else 6.dp))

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
                                controlsInteractTick++
                                seekExact((positionMs - 5_000L).coerceAtLeast(0L))
                            },
                            enabled = isPrepared
                        ) {
                            Icon(Icons.Default.Replay5, contentDescription = "ถอยหลัง 5 วิ", tint = Color.White)
                        }

                        FilledIconButton(
                            onClick = {
                                controlsInteractTick++
                                togglePlayPause()
                            },
                            enabled = isPrepared,
                            modifier = Modifier.size(if (isLandscapeFullscreen) 46.dp else 52.dp)
                        ) {
                            Icon(
                                imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                contentDescription = "เล่น/หยุดชั่วคราว",
                                modifier = Modifier.size(if (isLandscapeFullscreen) 26.dp else 30.dp)
                            )
                        }

                        IconButton(
                            onClick = {
                                controlsInteractTick++
                                val upper = if (durationMs > 0L) durationMs else positionMs + 5_000L
                                seekExact((positionMs + 5_000L).coerceAtMost(upper))
                            },
                            enabled = isPrepared
                        ) {
                            Icon(Icons.Default.Forward5, contentDescription = "เดินหน้า 5 วิ", tint = Color.White)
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
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private fun formatDurationMs(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val hrs = totalSec / 3600L
    val mins = (totalSec % 3600L) / 60L
    val secs = totalSec % 60L
    return if (hrs > 0L) {
        String.format(Locale.US, "%d:%02d:%02d", hrs, mins, secs)
    } else {
        String.format(Locale.US, "%02d:%02d", mins, secs)
    }
}
