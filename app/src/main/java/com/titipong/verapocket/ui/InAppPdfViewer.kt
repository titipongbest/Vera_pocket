package com.titipong.verapocket.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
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

private class ZeroTempPdfSession(
    private val reader: VaultFileReader,
    private val proxyThread: HandlerThread,
    private val pfd: ParcelFileDescriptor,
    private val renderer: PdfRenderer
) {
    val pageCount: Int = renderer.pageCount
    private val renderMutex = Mutex()
    private val pageCache = object : LruCache<Int, Bitmap>(32 * 1024) {
        override fun sizeOf(key: Int, value: Bitmap): Int = (value.byteCount / 1024).coerceAtLeast(1)
    }
    private val aspectRatios = HashMap<Int, Float>()
    @Volatile
    private var closed = false

    fun getCachedPage(index: Int): Bitmap? = pageCache.get(index)

    fun getKnownAspectRatio(index: Int): Float = aspectRatios[index] ?: (1f / 1.414f)

    suspend fun renderPage(index: Int, targetWidthPx: Int = 1440): Bitmap? {
        if (closed || index !in 0 until pageCount) return null
        pageCache.get(index)?.let { return it }

        return renderMutex.withLock {
            if (closed) return@withLock null
            pageCache.get(index)?.let { return@withLock it }
            withContext(Dispatchers.IO) {
                if (closed) return@withContext null
                runCatching {
                    renderer.openPage(index).use { page ->
                        val pw = page.width.coerceAtLeast(1)
                        val ph = page.height.coerceAtLeast(1)
                        val ratio = pw.toFloat() / ph.toFloat()
                        aspectRatios[index] = ratio

                        val outW = targetWidthPx.coerceIn(720, 1800)
                        val outH = (outW / ratio).roundToInt().coerceIn(320, 3200)
                        val bmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
                        Canvas(bmp).drawColor(android.graphics.Color.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        if (!closed) {
                            pageCache.put(index, bmp)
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
        pageCache.evictAll()
        runCatching { renderer.close() }
        runCatching { pfd.close() }
        runCatching { reader.close() }
        runCatching { proxyThread.quitSafely() }
    }

    companion object {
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
            return ZeroTempPdfSession(reader, thread, pfd, renderer)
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
            if (session.pageCount <= 0) {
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
    val currentPageIndex by remember {
        derivedStateOf { listState.firstVisibleItemIndex.coerceIn(0, (totalPages - 1).coerceAtLeast(0)) }
    }
    var sliderDragPage by remember(entry.path) { mutableIntStateOf(-1) }

    // Prefetch next & previous PDF page in RAM for smooth continuous scrolling
    LaunchedEffect(pdfSession, currentPageIndex) {
        val session = pdfSession ?: return@LaunchedEffect
        for (idx in listOf(currentPageIndex + 1, currentPageIndex + 2, currentPageIndex - 1)) {
            if (idx in 0 until session.pageCount && session.getCachedPage(idx) == null) {
                launch(Dispatchers.IO) {
                    session.renderPage(idx)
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
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    scaleX = effectiveScale
                                    scaleY = effectiveScale
                                    translationX = panOffset.x
                                    translationY = panOffset.y
                                }
                        ) {
                            items(count = session.pageCount, key = { it }) { pageIdx ->
                                PdfPageCard(session = session, pageIndex = pageIdx)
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
                            val target = sliderDragPage.coerceIn(0, totalPages - 1)
                            sliderDragPage = -1
                            coroutineScope.launch {
                                listState.scrollToItem(target)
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
                                coroutineScope.launch {
                                    listState.animateScrollToItem((currentPageIndex - 1).coerceAtLeast(0))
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
                                coroutineScope.launch {
                                    listState.animateScrollToItem((currentPageIndex + 1).coerceAtMost(totalPages - 1))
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
private fun PdfPageCard(
    session: ZeroTempPdfSession,
    pageIndex: Int
) {
    val pageBmp by produceState<Bitmap?>(
        initialValue = session.getCachedPage(pageIndex),
        key1 = session,
        key2 = pageIndex
    ) {
        if (value == null) {
            value = session.renderPage(pageIndex)
        }
    }

    val aspect = remember(pageBmp, pageIndex) {
        val bmp = pageBmp
        if (bmp != null && bmp.height > 0) {
            (bmp.width.toFloat() / bmp.height.toFloat()).coerceIn(0.4f, 2.5f)
        } else {
            session.getKnownAspectRatio(pageIndex).coerceIn(0.4f, 2.5f)
        }
    }

    Surface(
        shape = RoundedCornerShape(6.dp),
        color = Color.White,
        shadowElevation = 3.dp,
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(aspect)
            .clip(RoundedCornerShape(6.dp))
    ) {
        val bmp = pageBmp
        if (bmp != null) {
            val imageBitmap = remember(bmp) { bmp.asImageBitmap() }
            Box(Modifier.fillMaxSize()) {
                Image(
                    bitmap = imageBitmap,
                    contentDescription = "หน้า ${pageIndex + 1}",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize()
                )
                Surface(
                    color = Color.Black.copy(alpha = 0.55f),
                    shape = RoundedCornerShape(4.dp),
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(6.dp)
                ) {
                    Text(
                        text = "${pageIndex + 1}",
                        color = Color.White,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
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
