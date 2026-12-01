package com.titipong.verapocket.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.system.ErrnoException
import android.system.OsConstants
import android.util.LruCache
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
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
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.titipong.verapocket.fs.VaultFileEntry
import com.titipong.verapocket.fs.VaultFileReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import kotlin.math.roundToInt

private data class PdfRenderSlice(
    val sliceIndex: Int,
    val pageIndex: Int,
    val scale: Float,
    val widthPx: Int,
    val topPx: Int,
    val heightPx: Int,
    val isFirstSliceOfPage: Boolean,
    val isLastSliceOfPage: Boolean
)

private class ZeroTempPdfSession(
    private val reader: VaultFileReader,
    private val proxyThread: HandlerThread,
    private val pfd: ParcelFileDescriptor,
    private val renderer: PdfRenderer,
    val slices: List<PdfRenderSlice>,
    private val pageStartSliceIndices: IntArray
) {
    val pageCount: Int = renderer.pageCount
    private val renderMutex = Mutex()
    private val sliceCache = object : LruCache<Int, Bitmap>(40 * 1024) {
        override fun sizeOf(key: Int, value: Bitmap): Int = (value.byteCount / 1024).coerceAtLeast(1)
    }
    @Volatile
    private var closed = false

    fun getCachedSlice(sliceIndex: Int): Bitmap? = sliceCache.get(sliceIndex)

    fun firstSliceIndexForPage(pageIndex: Int): Int {
        if (pageStartSliceIndices.isEmpty()) return 0
        return pageStartSliceIndices[pageIndex.coerceIn(0, pageStartSliceIndices.lastIndex)]
    }

    suspend fun renderSlice(slice: PdfRenderSlice): Bitmap? {
        if (closed || slice.pageIndex !in 0 until pageCount) return null
        sliceCache.get(slice.sliceIndex)?.let { return it }

        return renderMutex.withLock {
            if (closed) return@withLock null
            sliceCache.get(slice.sliceIndex)?.let { return@withLock it }
            withContext(Dispatchers.IO) {
                if (closed) return@withContext null
                runCatching {
                    renderer.openPage(slice.pageIndex).use { page ->
                        val bmp = Bitmap.createBitmap(
                            slice.widthPx.coerceAtLeast(1),
                            slice.heightPx.coerceAtLeast(1),
                            Bitmap.Config.ARGB_8888
                        )
                        Canvas(bmp).drawColor(android.graphics.Color.WHITE)
                        // Strict uniform X/Y scaling + vertical offset so tall or ultra-wide pages
                        // never get squished or stretched, and stay well within GPU texture limits.
                        val matrix = Matrix().apply {
                            setScale(slice.scale, slice.scale)
                            if (slice.topPx > 0) {
                                postTranslate(0f, -slice.topPx.toFloat())
                            }
                        }
                        page.render(bmp, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        if (!closed) {
                            sliceCache.put(slice.sliceIndex, bmp)
                        }
                        bmp
                    }
                }.getOrNull()
            }
        }
    }

    fun close() {
        if (closed) return
        closed = true
        sliceCache.evictAll()
        runCatching { renderer.close() }
        runCatching { pfd.close() }
        runCatching { reader.close() }
        runCatching { proxyThread.quitSafely() }
    }

    companion object {
        private const val NORMAL_TARGET_WIDTH_PX = 1440f
        private const val TALL_TARGET_WIDTH_PX = 1280f
        private const val NORMAL_MAX_TILE_HEIGHT_PX = 2400
        private const val TALL_MAX_TILE_HEIGHT_PX = 2048
        private const val MAX_TILES_PER_PAGE = 64

        fun open(context: Context, reader: VaultFileReader): ZeroTempPdfSession {
            val storageManager = context.getSystemService(Context.STORAGE_SERVICE) as? StorageManager
                ?: throw IOException("StorageManager ไม่พร้อมใช้งาน")
            val thread = HandlerThread("VeraPocketPdfProxyIO").apply { start() }
            val handler = Handler(thread.looper)
            val callback = object : ProxyFileDescriptorCallback() {
                override fun onGetSize(): Long = reader.sizeBytes

                override fun onRead(offset: Long, size: Int, data: ByteArray): Int {
                    if (offset < 0L) throw ErrnoException("onRead", OsConstants.EINVAL)
                    if (offset >= reader.sizeBytes || size <= 0) return 0
                    return try {
                        val n = reader.readAt(offset, data, 0, size)
                        if (n <= 0) 0 else n
                    } catch (_: Throwable) {
                        throw ErrnoException("onRead", OsConstants.EIO)
                    }
                }

                override fun onRelease() {
                    runCatching { reader.close() }
                }
            }
            val pfd = try {
                storageManager.openProxyFileDescriptor(
                    ParcelFileDescriptor.MODE_READ_ONLY,
                    callback,
                    handler
                )
            } catch (e: Throwable) {
                runCatching { thread.quitSafely() }
                throw e
            }
            val renderer = try {
                PdfRenderer(pfd)
            } catch (e: Throwable) {
                runCatching { pfd.close() }
                runCatching { thread.quitSafely() }
                throw e
            }

            // Inspect native page bounds once (fast metadata only, no pixels rendered) and
            // split any tall page into seamless vertical tiles with identical X/Y uniform scale.
            val totalPages = renderer.pageCount
            val slices = ArrayList<PdfRenderSlice>(totalPages.coerceAtLeast(1))
            val pageStarts = IntArray(totalPages)
            try {
                for (pageIdx in 0 until totalPages) {
                    pageStarts[pageIdx] = slices.size
                    val (pw, ph) = renderer.openPage(pageIdx).use { page ->
                        page.width.coerceAtLeast(1) to page.height.coerceAtLeast(1)
                    }
                    val isTallPage = ph.toFloat() / pw.toFloat() > 2.2f
                    val maxTileH = if (isTallPage) TALL_MAX_TILE_HEIGHT_PX else NORMAL_MAX_TILE_HEIGHT_PX
                    val maxTotalH = maxTileH * MAX_TILES_PER_PAGE
                    val desiredW = if (isTallPage) TALL_TARGET_WIDTH_PX else NORMAL_TARGET_WIDTH_PX
                    var scale = desiredW / pw.toFloat()
                    if (ph.toFloat() * scale > maxTotalH) {
                        scale = maxTotalH.toFloat() / ph.toFloat()
                    }
                    val outW = (pw.toFloat() * scale).roundToInt().coerceAtLeast(1)
                    val exactScale = outW.toFloat() / pw.toFloat()
                    val totalH = (ph.toFloat() * exactScale).roundToInt().coerceAtLeast(1)

                    var top = 0
                    while (top < totalH) {
                        val tileH = minOf(maxTileH, totalH - top)
                        slices.add(
                            PdfRenderSlice(
                                sliceIndex = slices.size,
                                pageIndex = pageIdx,
                                scale = exactScale,
                                widthPx = outW,
                                topPx = top,
                                heightPx = tileH,
                                isFirstSliceOfPage = (top == 0),
                                isLastSliceOfPage = (top + tileH >= totalH)
                            )
                        )
                        top += tileH
                    }
                }
            } catch (e: Throwable) {
                runCatching { renderer.close() }
                runCatching { pfd.close() }
                runCatching { thread.quitSafely() }
                throw e
            }

            return ZeroTempPdfSession(reader, thread, pfd, renderer, slices, pageStarts)
        }
    }
}

/**
 * Full-Screen Zero-Temp-File In-App PDF Viewer backed directly by encrypted VeraCrypt XTS sectors
 * via Android's seekable `StorageManager.openProxyFileDescriptor` + `PdfRenderer`.
 */
@Composable
fun InAppPdfViewerOverlay(
    entry: VaultFileEntry,
    reader: VaultFileReader,
    onOpenExternal: () -> Unit,
    onExport: () -> Unit,
    onClose: () -> Unit
) {
    BackHandler(onBack = onClose)

    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    var pdfSession by remember(entry.path, reader) { mutableStateOf<ZeroTempPdfSession?>(null) }
    var openError by remember(entry.path, reader) { mutableStateOf<String?>(null) }
    var isLoading by remember(entry.path, reader) { mutableStateOf(true) }
    var controlsVisible by remember(entry.path) { mutableStateOf(true) }

    // Pinch-to-zoom & double-tap zoom for crisp small text reading
    var targetScale by remember(entry.path) { mutableFloatStateOf(1f) }
    var isPinching by remember(entry.path) { mutableStateOf(false) }
    var panOffset by remember(entry.path) { mutableStateOf(Offset.Zero) }
    val animatedScale by animateFloatAsState(
        targetValue = targetScale,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "pdfZoom"
    )
    val effectiveScale = if (isPinching) targetScale else animatedScale
    val isZoomed = targetScale > 1.02f

    LaunchedEffect(entry.path, reader) {
        isLoading = true
        openError = null
        val opened = withContext(Dispatchers.IO) {
            runCatching { ZeroTempPdfSession.open(context, reader) }
        }
        opened.onSuccess { session ->
            if (session.pageCount <= 0 || session.slices.isEmpty()) {
                session.close()
                openError = "ไฟล์ PDF นี้ไม่มีหน้าเอกสารที่แสดงได้"
            } else {
                pdfSession = session
            }
        }.onFailure { err ->
            runCatching { reader.close() }
            openError = when (err) {
                is SecurityException -> "ไฟล์ PDF นี้มีการใส่รหัสผ่านป้องกัน กรุณาเปิดด้วยแอปอ่าน PDF ภายนอก"
                else -> "ไม่สามารถเปิดไฟล์ PDF ในแอปได้ (${err.message ?: "รูปแบบไม่รองรับ"})"
            }
        }
        isLoading = false
    }

    DisposableEffect(entry.path, reader) {
        onDispose {
            pdfSession?.close()
            pdfSession = null
            runCatching { reader.close() }
        }
    }

    val totalPages = pdfSession?.pageCount ?: 0
    val totalSlices = pdfSession?.slices?.size ?: 0
    val currentSliceIndex by remember(totalSlices) {
        derivedStateOf { listState.firstVisibleItemIndex.coerceIn(0, (totalSlices - 1).coerceAtLeast(0)) }
    }
    val currentPageIndex = pdfSession?.slices?.getOrNull(currentSliceIndex)?.pageIndex ?: 0
    var sliderDragPage by remember(entry.path) { mutableIntStateOf(-1) }

    // Prefetch adjacent slices in RAM for silky continuous scrolling on both normal & very tall pages
    LaunchedEffect(pdfSession, currentSliceIndex) {
        val session = pdfSession ?: return@LaunchedEffect
        for (idx in listOf(currentSliceIndex + 1, currentSliceIndex + 2, currentSliceIndex - 1)) {
            if (idx in session.slices.indices && session.getCachedSlice(idx) == null) {
                val slice = session.slices[idx]
                launch(Dispatchers.IO) {
                    session.renderSlice(slice)
                }
            }
        }
    }

    Surface(
        color = Color(0xFF14171A),
        modifier = Modifier.fillMaxSize()
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
        ) {
            when {
                isLoading -> {
                    Column(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        CircularProgressIndicator(color = Color(0xFF34D399))
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = "กำลังเปิดเอกสาร PDF ใน RAM (Zero Temp File)...",
                            color = Color.White,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
                openError != null -> {
                    ElevatedCard(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(24.dp)
                    ) {
                        Column(
                            modifier = Modifier.padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = openError ?: "",
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Spacer(Modifier.height(12.dp))
                            TextButton(onClick = onOpenExternal) {
                                Text("เปิดด้วยแอป PDF ภายนอก")
                            }
                            TextButton(onClick = onExport) {
                                Text("ส่งออกไฟล์ PDF")
                            }
                        }
                    }
                }
                pdfSession != null -> {
                    val session = pdfSession!!
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .pointerInput(entry.path) {
                                detectTapGestures(
                                    onTap = { controlsVisible = !controlsVisible },
                                    onDoubleTap = {
                                        if (targetScale > 1.2f) {
                                            targetScale = 1f
                                            panOffset = Offset.Zero
                                        } else {
                                            targetScale = 2.2f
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
                                            val nextScale = (targetScale * zoomChange).coerceIn(1f, 4f)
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
                                    } while (event.changes.any { it.pressed })
                                    isPinching = false
                                    if (targetScale <= 1.02f) {
                                        targetScale = 1f
                                        panOffset = Offset.Zero
                                    }
                                }
                            }
                    ) {
                        LazyColumn(
                            state = listState,
                            userScrollEnabled = !isZoomed,
                            contentPadding = PaddingValues(
                                start = 10.dp,
                                end = 10.dp,
                                top = 68.dp,
                                bottom = if (totalPages > 1) 112.dp else 24.dp
                            ),
                            verticalArrangement = Arrangement.Top,
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    scaleX = effectiveScale
                                    scaleY = effectiveScale
                                    translationX = panOffset.x
                                    translationY = panOffset.y
                                }
                        ) {
                            items(count = session.slices.size, key = { session.slices[it].sliceIndex }) { idx ->
                                PdfSliceCard(session = session, slice = session.slices[idx])
                            }
                        }
                    }
                }
            }

            // Top bar
            AnimatedVisibility(
                visible = controlsVisible || openError != null,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.align(Alignment.TopCenter)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color.Black.copy(alpha = 0.78f))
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
                            text = entry.name,
                            color = Color.White,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val pageLabel = if (totalPages > 0) {
                            "หน้า ${currentPageIndex + 1}/$totalPages • แตะ 2 ครั้งหรือจีบนิ้วเพื่อซูม"
                        } else {
                            "PDF Viewer ใน RAM (Zero Temp File)"
                        }
                        Text(
                            text = pageLabel,
                            color = Color(0xFF34D399),
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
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
                            contentDescription = "ส่งออกไฟล์ PDF",
                            tint = Color.White
                        )
                    }
                }
            }

            // Bottom page navigator bar (for multi-page PDFs)
            AnimatedVisibility(
                visible = controlsVisible && totalPages > 1 && openError == null,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.align(Alignment.BottomCenter)
            ) {
                val activeDisplayPage = if (sliderDragPage >= 0) sliderDragPage else currentPageIndex
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color.Black.copy(alpha = 0.78f))
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                ) {
                    Slider(
                        value = activeDisplayPage.toFloat(),
                        onValueChange = { v ->
                            sliderDragPage = v.roundToInt().coerceIn(0, totalPages - 1)
                        },
                        onValueChangeFinished = {
                            val targetPage = sliderDragPage.coerceIn(0, totalPages - 1)
                            sliderDragPage = -1
                            val targetSlice = pdfSession?.firstSliceIndexForPage(targetPage) ?: 0
                            coroutineScope.launch {
                                listState.scrollToItem(targetSlice)
                            }
                        },
                        valueRange = 0f..(totalPages - 1).toFloat(),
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
                        TextButton(
                            enabled = currentPageIndex > 0,
                            onClick = {
                                val targetSlice = pdfSession?.firstSliceIndexForPage(
                                    (currentPageIndex - 1).coerceAtLeast(0)
                                ) ?: 0
                                coroutineScope.launch {
                                    listState.animateScrollToItem(targetSlice)
                                }
                            }
                        ) {
                            Icon(Icons.Default.ChevronLeft, contentDescription = null, tint = Color.White)
                            Text("หน้าก่อน", color = if (currentPageIndex > 0) Color.White else Color.Gray)
                        }
                        Text(
                            text = "หน้า ${activeDisplayPage + 1} / $totalPages",
                            color = Color.White,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        TextButton(
                            enabled = currentPageIndex < totalPages - 1,
                            onClick = {
                                val targetSlice = pdfSession?.firstSliceIndexForPage(
                                    (currentPageIndex + 1).coerceAtMost(totalPages - 1)
                                ) ?: 0
                                coroutineScope.launch {
                                    listState.animateScrollToItem(targetSlice)
                                }
                            }
                        ) {
                            Text("หน้าถัดไป", color = if (currentPageIndex < totalPages - 1) Color.White else Color.Gray)
                            Icon(Icons.Default.ChevronRight, contentDescription = null, tint = Color.White)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PdfSliceCard(
    session: ZeroTempPdfSession,
    slice: PdfRenderSlice
) {
    val sliceBmp by produceState<Bitmap?>(
        initialValue = session.getCachedSlice(slice.sliceIndex),
        key1 = session,
        key2 = slice.sliceIndex
    ) {
        if (value == null) {
            value = session.renderSlice(slice)
        }
    }

    // Exact natural aspect ratio of this slice — never clamped to arbitrary 0.4..2.5 bounds!
    val exactAspect = remember(slice.widthPx, slice.heightPx) {
        (slice.widthPx.toFloat() / slice.heightPx.coerceAtLeast(1).toFloat()).coerceAtLeast(0.05f)
    }
    val shape = remember(slice.isFirstSliceOfPage, slice.isLastSliceOfPage) {
        RoundedCornerShape(
            topStart = if (slice.isFirstSliceOfPage) 6.dp else 0.dp,
            topEnd = if (slice.isFirstSliceOfPage) 6.dp else 0.dp,
            bottomStart = if (slice.isLastSliceOfPage) 6.dp else 0.dp,
            bottomEnd = if (slice.isLastSliceOfPage) 6.dp else 0.dp
        )
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = if (slice.isLastSliceOfPage) 10.dp else 0.dp)
    ) {
        Surface(
            shape = shape,
            color = Color.White,
            shadowElevation = if (slice.isFirstSliceOfPage && slice.isLastSliceOfPage) 3.dp else 0.dp,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(exactAspect)
                .clip(shape)
        ) {
            val bmp = sliceBmp
            if (bmp != null) {
                val imageBitmap = remember(bmp) { bmp.asImageBitmap() }
                Box(Modifier.fillMaxSize()) {
                    Image(
                        bitmap = imageBitmap,
                        contentDescription = "หน้า ${slice.pageIndex + 1}",
                        contentScale = ContentScale.FillBounds,
                        modifier = Modifier.fillMaxSize()
                    )
                    if (slice.isLastSliceOfPage) {
                        Surface(
                            color = Color.Black.copy(alpha = 0.55f),
                            shape = RoundedCornerShape(4.dp),
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(6.dp)
                        ) {
                            Text(
                                text = "${slice.pageIndex + 1}",
                                color = Color.White,
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
            } else {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(
                        color = MaterialTheme.colorScheme.primary,
                        strokeWidth = 2.5.dp,
                        modifier = Modifier.size(28.dp)
                    )
                }
            }
        }
    }
}
