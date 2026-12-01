package com.titipong.verapocket.ui

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.Settings
import android.util.LruCache
import android.util.Size
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Deselect
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.PermMedia
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.titipong.verapocket.provider.VaultExternalFileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private data class DeviceMediaItem(
    val key: String,
    val mediaId: Long,
    val contentUri: Uri,
    val displayName: String,
    val sizeBytes: Long,
    val mimeType: String?,
    val dateModifiedSec: Long,
    val dateTakenMs: Long = 0L,
    val bucketName: String,
    val durationMs: Long,
    val isVideo: Boolean
)

private enum class MediaPickerTab {
    ALL, PHOTOS, VIDEOS
}

private enum class MediaAccessLevel {
    NONE, PARTIAL, FULL
}

private object DeviceThumbnailCache {
    private val cache = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }
    private val decodeGate = Semaphore(4)

    fun get(key: String): Bitmap? = cache.get(key)

    suspend fun load(context: Context, item: DeviceMediaItem): Bitmap? {
        cache.get(item.key)?.let { return it }
        return decodeGate.withPermit {
            cache.get(item.key)?.let { return@withPermit it }
            withContext(Dispatchers.IO) {
                val bmp = runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        context.contentResolver.loadThumbnail(item.contentUri, Size(256, 256), null)
                    } else {
                        @Suppress("DEPRECATION")
                        if (item.isVideo) {
                            MediaStore.Video.Thumbnails.getThumbnail(
                                context.contentResolver,
                                item.mediaId,
                                MediaStore.Video.Thumbnails.MINI_KIND,
                                null
                            )
                        } else {
                            MediaStore.Images.Thumbnails.getThumbnail(
                                context.contentResolver,
                                item.mediaId,
                                MediaStore.Images.Thumbnails.MINI_KIND,
                                null
                            )
                        }
                    }
                }.getOrNull()
                if (bmp != null) {
                    cache.put(item.key, bmp)
                }
                bmp
            }
        }
    }
}

private fun checkMediaAccessLevel(context: Context): MediaAccessLevel {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        val img = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_IMAGES) ==
            PackageManager.PERMISSION_GRANTED
        val vid = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_VIDEO) ==
            PackageManager.PERMISSION_GRANTED
        if (img && vid) {
            MediaAccessLevel.FULL
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            MediaAccessLevel.PARTIAL
        } else if (img || vid) {
            MediaAccessLevel.PARTIAL
        } else {
            MediaAccessLevel.NONE
        }
    } else {
        val read = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE) ==
            PackageManager.PERMISSION_GRANTED
        if (read) MediaAccessLevel.FULL else MediaAccessLevel.NONE
    }
}

private fun requiredMediaPermissions(): Array<String> {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
    } else {
        arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }
}

private fun hasAllFilesAccess(context: Context): Boolean {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        Environment.isExternalStorageManager()
    } else {
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE) ==
            PackageManager.PERMISSION_GRANTED
    }
}

private suspend fun queryDeviceMedia(context: Context): List<DeviceMediaItem> = withContext(Dispatchers.IO) {
    val result = ArrayList<DeviceMediaItem>(256)
    val resolver = context.contentResolver

    // Query images
    val imgProj = arrayOf(
        MediaStore.Images.Media._ID,
        MediaStore.Images.Media.DISPLAY_NAME,
        MediaStore.Images.Media.SIZE,
        MediaStore.Images.Media.MIME_TYPE,
        MediaStore.Images.Media.DATE_MODIFIED,
        MediaStore.Images.Media.DATE_TAKEN,
        MediaStore.Images.Media.BUCKET_DISPLAY_NAME
    )
    runCatching {
        resolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            imgProj,
            null,
            null,
            "${MediaStore.Images.Media.DATE_MODIFIED} DESC"
        )?.use { c ->
            val idCol = c.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
            val nameCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
            val sizeCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.SIZE)
            val mimeCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.MIME_TYPE)
            val dateCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_MODIFIED)
            val takenCol = c.getColumnIndex(MediaStore.Images.Media.DATE_TAKEN)
            val bucketCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.BUCKET_DISPLAY_NAME)
            while (c.moveToNext()) {
                val id = c.getLong(idCol)
                val name = c.getString(nameCol)?.takeIf { it.isNotBlank() } ?: continue
                val size = c.getLong(sizeCol)
                if (size <= 0L) continue
                val mime = c.getString(mimeCol)
                val date = c.getLong(dateCol)
                val takenMs = if (takenCol >= 0 && !c.isNull(takenCol)) c.getLong(takenCol) else 0L
                val bucket = c.getString(bucketCol)?.takeIf { it.isNotBlank() } ?: "รูปภาพ"
                val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
                result.add(
                    DeviceMediaItem(
                        key = "img:$id",
                        mediaId = id,
                        contentUri = uri,
                        displayName = name,
                        sizeBytes = size,
                        mimeType = mime,
                        dateModifiedSec = date,
                        dateTakenMs = takenMs,
                        bucketName = bucket,
                        durationMs = 0L,
                        isVideo = false
                    )
                )
            }
        }
    }

    // Query videos
    val vidProj = arrayOf(
        MediaStore.Video.Media._ID,
        MediaStore.Video.Media.DISPLAY_NAME,
        MediaStore.Video.Media.SIZE,
        MediaStore.Video.Media.MIME_TYPE,
        MediaStore.Video.Media.DATE_MODIFIED,
        MediaStore.Video.Media.DATE_TAKEN,
        MediaStore.Video.Media.BUCKET_DISPLAY_NAME,
        MediaStore.Video.Media.DURATION
    )
    runCatching {
        resolver.query(
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            vidProj,
            null,
            null,
            "${MediaStore.Video.Media.DATE_MODIFIED} DESC"
        )?.use { c ->
            val idCol = c.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
            val nameCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
            val sizeCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
            val mimeCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.MIME_TYPE)
            val dateCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_MODIFIED)
            val takenCol = c.getColumnIndex(MediaStore.Video.Media.DATE_TAKEN)
            val bucketCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.BUCKET_DISPLAY_NAME)
            val durCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
            while (c.moveToNext()) {
                val id = c.getLong(idCol)
                val name = c.getString(nameCol)?.takeIf { it.isNotBlank() } ?: continue
                val size = c.getLong(sizeCol)
                if (size <= 0L) continue
                val mime = c.getString(mimeCol)
                val date = c.getLong(dateCol)
                val takenMs = if (takenCol >= 0 && !c.isNull(takenCol)) c.getLong(takenCol) else 0L
                val bucket = c.getString(bucketCol)?.takeIf { it.isNotBlank() } ?: "วิดีโอ"
                val duration = c.getLong(durCol).coerceAtLeast(0L)
                val uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id)
                result.add(
                    DeviceMediaItem(
                        key = "vid:$id",
                        mediaId = id,
                        contentUri = uri,
                        displayName = name,
                        sizeBytes = size,
                        mimeType = mime,
                        dateModifiedSec = date,
                        dateTakenMs = takenMs,
                        bucketName = bucket,
                        durationMs = duration,
                        isVideo = true
                    )
                )
            }
        }
    }

    result.sortByDescending { it.dateModifiedSec }
    result
}

private fun formatDurationShort(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return if (h > 0L) {
        String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    } else {
        String.format(Locale.US, "%02d:%02d", m, s)
    }
}

private fun formatPickerBytes(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024.0) return String.format(Locale.US, "%.1f MB", mb)
    val gb = mb / 1024.0
    return String.format(Locale.US, "%.2f GB", gb)
}

/**
 * Built-in In-App Photo & Video Picker with Multi-Select enabled by default.
 * Queries MediaStore directly so 100% of original filenames are preserved without using the system picker.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InAppMediaPickerOverlay(
    onDismiss: () -> Unit,
    onImportSelected: (List<LocalImportCandidate>) -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var accessLevel by remember { mutableStateOf(checkMediaAccessLevel(context)) }
    var reloadNonce by remember { mutableIntStateOf(0) }
    var isLoading by remember { mutableStateOf(false) }
    var mediaItems by remember { mutableStateOf<List<DeviceMediaItem>>(emptyList()) }
    var activeTab by remember { mutableStateOf(MediaPickerTab.ALL) }
    var selectedAlbum by remember { mutableStateOf<String?>(null) }
    var isSearchOpen by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    val searchFocusRequester = remember { FocusRequester() }

    // Ordered list of selected item keys for numbered multi-select badges (1, 2, 3...)
    val selectedKeys = remember { mutableStateListOf<String>() }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        accessLevel = checkMediaAccessLevel(context)
        reloadNonce++
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val updated = checkMediaAccessLevel(context)
                if (updated != accessLevel) {
                    accessLevel = updated
                    reloadNonce++
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(Unit) {
        if (accessLevel == MediaAccessLevel.NONE) {
            permissionLauncher.launch(requiredMediaPermissions())
        }
    }

    LaunchedEffect(accessLevel, reloadNonce) {
        if (accessLevel != MediaAccessLevel.NONE) {
            isLoading = true
            mediaItems = queryDeviceMedia(context)
            isLoading = false
        } else {
            mediaItems = emptyList()
        }
    }

    LaunchedEffect(isSearchOpen) {
        if (isSearchOpen) {
            runCatching { searchFocusRequester.requestFocus() }
        }
    }

    BackHandler {
        if (isSearchOpen) {
            isSearchOpen = false
            searchQuery = ""
        } else {
            onDismiss()
        }
    }

    val photoCount = remember(mediaItems) { mediaItems.count { !it.isVideo } }
    val videoCount = remember(mediaItems) { mediaItems.count { it.isVideo } }

    val tabFiltered = remember(mediaItems, activeTab) {
        when (activeTab) {
            MediaPickerTab.ALL -> mediaItems
            MediaPickerTab.PHOTOS -> mediaItems.filter { !it.isVideo }
            MediaPickerTab.VIDEOS -> mediaItems.filter { it.isVideo }
        }
    }

    val albums = remember(tabFiltered) {
        tabFiltered
            .groupingBy { it.bucketName }
            .eachCount()
            .entries
            .sortedByDescending { it.value }
    }

    val trimmedQuery = searchQuery.trim()
    val visibleItems = remember(tabFiltered, selectedAlbum, trimmedQuery) {
        tabFiltered.filter { item ->
            (selectedAlbum == null || item.bucketName == selectedAlbum) &&
                (trimmedQuery.isEmpty() ||
                    item.displayName.contains(trimmedQuery, ignoreCase = true) ||
                    item.bucketName.contains(trimmedQuery, ignoreCase = true))
        }
    }

    val itemsByKey = remember(mediaItems) { mediaItems.associateBy { it.key } }
    val selectedKeySet = remember(selectedKeys.size) { selectedKeys.toSet() }
    val allVisibleSelected = remember(visibleItems, selectedKeySet) {
        visibleItems.isNotEmpty() && visibleItems.all { it.key in selectedKeySet }
    }
    val selectedTotalBytes = remember(selectedKeys.size, itemsByKey) {
        selectedKeys.sumOf { itemsByKey[it]?.sizeBytes ?: 0L }
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    navigationIcon = {
                        IconButton(onClick = {
                            if (isSearchOpen) {
                                isSearchOpen = false
                                searchQuery = ""
                            } else {
                                onDismiss()
                            }
                        }) {
                            Icon(
                                imageVector = if (isSearchOpen) Icons.AutoMirrored.Filled.ArrowBack else Icons.Default.Close,
                                contentDescription = "ปิด"
                            )
                        }
                    },
                    title = {
                        if (isSearchOpen) {
                            TextField(
                                value = searchQuery,
                                onValueChange = { searchQuery = it },
                                placeholder = { Text("ค้นหาชื่อรูป/วิดีโอ หรืออัลบั้ม...", maxLines = 1) },
                                singleLine = true,
                                colors = TextFieldDefaults.colors(
                                    focusedContainerColor = Color.Transparent,
                                    unfocusedContainerColor = Color.Transparent,
                                    focusedIndicatorColor = Color.Transparent,
                                    unfocusedIndicatorColor = Color.Transparent
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .focusRequester(searchFocusRequester)
                            )
                        } else {
                            Column {
                                Text(
                                    text = if (selectedKeys.isNotEmpty()) {
                                        "เลือกแล้ว ${selectedKeys.size} รายการ"
                                    } else {
                                        "เลือกรูป / วิดีโอ (เลือกได้หลายรายการ)"
                                    },
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "แตะเพื่อเลือกหลายไฟล์ได้ทันที • ชื่อไฟล์เดิมครบถ้วน",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    },
                    actions = {
                        if (isSearchOpen) {
                            if (searchQuery.isNotEmpty()) {
                                IconButton(onClick = { searchQuery = "" }) {
                                    Icon(Icons.Default.Close, contentDescription = "ล้างคำค้น")
                                }
                            }
                        } else if (accessLevel != MediaAccessLevel.NONE) {
                            IconButton(onClick = { isSearchOpen = true }) {
                                Icon(Icons.Default.Search, contentDescription = "ค้นหา")
                            }
                            IconButton(
                                onClick = {
                                    if (allVisibleSelected) {
                                        val visibleSet = visibleItems.mapTo(HashSet()) { it.key }
                                        selectedKeys.removeAll { it in visibleSet }
                                    } else {
                                        val existing = selectedKeys.toHashSet()
                                        for (item in visibleItems) {
                                            if (existing.add(item.key)) {
                                                selectedKeys.add(item.key)
                                            }
                                        }
                                    }
                                },
                                enabled = visibleItems.isNotEmpty()
                            ) {
                                Icon(
                                    imageVector = if (allVisibleSelected) Icons.Default.Deselect else Icons.Default.SelectAll,
                                    contentDescription = if (allVisibleSelected) "ยกเลิกที่เลือก" else "เลือกทั้งหมด"
                                )
                            }
                        }
                    }
                )
            },
            bottomBar = {
                if (accessLevel != MediaAccessLevel.NONE) {
                    Surface(
                        tonalElevation = 6.dp,
                        shadowElevation = 8.dp
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .navigationBarsPadding()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = if (selectedKeys.isEmpty()) {
                                        "ยังไม่ได้เลือกรายการ"
                                    } else {
                                        "เลือก ${selectedKeys.size} รายการ"
                                    },
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (selectedKeys.isNotEmpty()) {
                                    Text(
                                        text = "ขนาดรวม ${formatPickerBytes(selectedTotalBytes)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1
                                    )
                                }
                            }
                            if (selectedKeys.isNotEmpty()) {
                                TextButton(onClick = { selectedKeys.clear() }) {
                                    Text("ล้าง", maxLines = 1, softWrap = false)
                                }
                            }
                            Button(
                                enabled = selectedKeys.isNotEmpty(),
                                onClick = {
                                    val chosen = selectedKeys.mapNotNull { key ->
                                        itemsByKey[key]?.let { item ->
                                            val modMs = (item.dateModifiedSec * 1000L).takeIf { it > 0L }
                                            val crtMs = item.dateTakenMs.takeIf { it > 0L } ?: modMs
                                            LocalImportCandidate(
                                                displayName = item.displayName,
                                                mimeType = item.mimeType,
                                                contentUri = item.contentUri,
                                                lastModifiedEpochMs = modMs,
                                                createdEpochMs = crtMs
                                            )
                                        }
                                    }
                                    if (chosen.isNotEmpty()) {
                                        onImportSelected(chosen)
                                    }
                                }
                            ) {
                                Text(
                                    text = if (selectedKeys.isEmpty()) "นำเข้า" else "นำเข้า (${selectedKeys.size})",
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }
                }
            }
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (accessLevel == MediaAccessLevel.NONE) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.PermMedia,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(56.dp)
                            )
                            Text(
                                text = "ต้องการสิทธิ์เข้าถึงรูปภาพและวิดีโอ",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "เพื่อให้ VeraPocket เลือกรูป/วิดีโอภายในแอปได้โดยตรง พร้อมเก็บชื่อไฟล์ต้นฉบับจริง 100% (ทำงานออฟไลน์ทั้งหมด ไม่เชื่อมต่ออินเทอร์เน็ต)",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Button(onClick = { permissionLauncher.launch(requiredMediaPermissions()) }) {
                                Text("อนุญาตเข้าถึงรูปและวิดีโอ")
                            }
                            TextButton(
                                onClick = {
                                    val intent = Intent(
                                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                        Uri.parse("package:${context.packageName}")
                                    )
                                    runCatching { context.startActivity(intent) }
                                }
                            ) {
                                Text("เปิดหน้าตั้งค่าสิทธิ์แอป")
                            }
                        }
                    }
                } else {
                    if (accessLevel == MediaAccessLevel.PARTIAL) {
                        Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { permissionLauncher.launch(requiredMediaPermissions()) }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "อนุญาตเข้าถึงเฉพาะบางรูป • แตะเพื่อเลือกเพิ่มหรืออนุญาตทั้งหมด",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    // Filter Row 1: All / Photos / Videos
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilterChip(
                            selected = activeTab == MediaPickerTab.ALL,
                            onClick = { activeTab = MediaPickerTab.ALL },
                            label = { Text("ทั้งหมด (${mediaItems.size})", maxLines = 1, softWrap = false) }
                        )
                        FilterChip(
                            selected = activeTab == MediaPickerTab.PHOTOS,
                            onClick = { activeTab = MediaPickerTab.PHOTOS },
                            label = { Text("รูปภาพ ($photoCount)", maxLines = 1, softWrap = false) }
                        )
                        FilterChip(
                            selected = activeTab == MediaPickerTab.VIDEOS,
                            onClick = { activeTab = MediaPickerTab.VIDEOS },
                            label = { Text("วิดีโอ ($videoCount)", maxLines = 1, softWrap = false) }
                        )
                    }

                    // Filter Row 2: Album chips
                    if (albums.size > 1) {
                        LazyRow(
                            modifier = Modifier.fillMaxWidth(),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            item {
                                FilterChip(
                                    selected = selectedAlbum == null,
                                    onClick = { selectedAlbum = null },
                                    label = { Text("ทุกอัลบั้ม", maxLines = 1, softWrap = false) }
                                )
                            }
                            items(albums, key = { it.key }) { (albumName, count) ->
                                FilterChip(
                                    selected = selectedAlbum == albumName,
                                    onClick = {
                                        selectedAlbum = if (selectedAlbum == albumName) null else albumName
                                    },
                                    label = { Text("$albumName ($count)", maxLines = 1, softWrap = false) }
                                )
                            }
                        }
                    }

                    HorizontalDivider(modifier = Modifier.padding(top = 4.dp))

                    when {
                        isLoading -> {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator()
                            }
                        }
                        visibleItems.isEmpty() -> {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text(
                                    text = if (trimmedQuery.isNotEmpty()) {
                                        "ไม่พบรูปหรือวิดีโอที่ตรงกับ \"$trimmedQuery\""
                                    } else {
                                        "ไม่พบรูปภาพหรือวิดีโอในเครื่อง"
                                    },
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        else -> {
                            LazyVerticalGrid(
                                columns = GridCells.Fixed(3),
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(6.dp),
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                items(visibleItems, key = { it.key }) { item ->
                                    val selIndex = selectedKeys.indexOf(item.key)
                                    val isSelected = selIndex >= 0
                                    MediaPickerGridTile(
                                        item = item,
                                        selectionNumber = if (isSelected) selIndex + 1 else null,
                                        onToggle = {
                                            if (isSelected) {
                                                selectedKeys.remove(item.key)
                                            } else {
                                                selectedKeys.add(item.key)
                                            }
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MediaPickerGridTile(
    item: DeviceMediaItem,
    selectionNumber: Int?,
    onToggle: () -> Unit
) {
    val context = LocalContext.current
    val isSelected = selectionNumber != null
    val thumb by produceState<Bitmap?>(initialValue = DeviceThumbnailCache.get(item.key), key1 = item.key) {
        if (value == null) {
            value = DeviceThumbnailCache.load(context, item)
        }
    }

    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(6.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .then(
                if (isSelected) {
                    Modifier.border(
                        BorderStroke(3.dp, MaterialTheme.colorScheme.primary),
                        RoundedCornerShape(6.dp)
                    )
                } else {
                    Modifier
                }
            )
            .clickable(onClick = onToggle)
    ) {
        if (thumb != null) {
            Image(
                bitmap = thumb!!.asImageBitmap(),
                contentDescription = item.displayName,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Icon(
                imageVector = if (item.isVideo) Icons.Default.VideoFile else Icons.Default.Image,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .size(32.dp)
                    .align(Alignment.Center)
            )
        }

        if (isSelected) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.22f))
            )
        }

        // Top-right multi-select badge (always visible so multi-select default is clear)
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(5.dp)
                .size(24.dp)
                .clip(CircleShape)
                .background(
                    if (isSelected) MaterialTheme.colorScheme.primary else Color.Black.copy(alpha = 0.42f)
                )
                .border(1.5.dp, Color.White, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            if (selectionNumber != null) {
                Text(
                    text = selectionNumber.toString(),
                    color = MaterialTheme.colorScheme.onPrimary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        // Video duration pill
        if (item.isVideo) {
            Row(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(4.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(Color.Black.copy(alpha = 0.65f))
                    .padding(horizontal = 4.dp, vertical = 1.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.PlayArrow,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(12.dp)
                )
                if (item.durationMs > 0L) {
                    Text(
                        text = formatDurationShort(item.durationMs),
                        color = Color.White,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }

        // Bottom filename scrim so original filename is visible
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(Color.Black.copy(alpha = 0.55f))
                .padding(horizontal = 4.dp, vertical = 2.dp)
        ) {
            Text(
                text = item.displayName,
                color = Color.White,
                fontSize = 10.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Built-in In-App File Browser with Multi-Select enabled by default (even across multiple folders).
 * Browses device storage directly inside VeraPocket without launching the external system file manager.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InAppFileBrowserOverlay(
    onDismiss: () -> Unit,
    onImportSelected: (List<LocalImportCandidate>) -> Unit,
    onFallbackSystemPicker: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val rootStorageDir = remember { Environment.getExternalStorageDirectory() }
    var hasAccess by remember { mutableStateOf(hasAllFilesAccess(context)) }
    var currentDir by remember { mutableStateOf(rootStorageDir) }
    var showHidden by remember { mutableStateOf(false) }
    var isSearchOpen by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    val searchFocusRequester = remember { FocusRequester() }
    var reloadNonce by remember { mutableIntStateOf(0) }
    var isLoading by remember { mutableStateOf(false) }
    var dirChildren by remember { mutableStateOf<List<File>>(emptyList()) }

    // Multi-select across folders keyed by absolute path
    val selectedFiles = remember { mutableStateMapOf<String, File>() }

    val legacyPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        hasAccess = hasAllFilesAccess(context)
        reloadNonce++
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val updated = hasAllFilesAccess(context)
                if (updated != hasAccess) {
                    hasAccess = updated
                    reloadNonce++
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(hasAccess, currentDir, showHidden, reloadNonce) {
        if (!hasAccess) {
            dirChildren = emptyList()
            return@LaunchedEffect
        }
        isLoading = true
        dirChildren = withContext(Dispatchers.IO) {
            val raw = runCatching { currentDir.listFiles()?.toList() }.getOrNull().orEmpty()
            raw.filter { showHidden || !it.name.startsWith(".") }
                .sortedWith(
                    compareByDescending<File> { it.isDirectory }
                        .thenComparator { a, b ->
                            if (a.isDirectory && b.isDirectory) {
                                a.name.lowercase(Locale.ROOT).compareTo(b.name.lowercase(Locale.ROOT))
                            } else {
                                b.lastModified().compareTo(a.lastModified())
                            }
                        }
                )
        }
        isLoading = false
    }

    LaunchedEffect(isSearchOpen) {
        if (isSearchOpen) {
            runCatching { searchFocusRequester.requestFocus() }
        }
    }

    val isAtRoot = currentDir.absolutePath == rootStorageDir.absolutePath
    BackHandler {
        when {
            isSearchOpen -> {
                isSearchOpen = false
                searchQuery = ""
            }
            !isAtRoot -> {
                val parent = currentDir.parentFile
                if (parent != null && parent.absolutePath.startsWith(rootStorageDir.absolutePath)) {
                    currentDir = parent
                } else {
                    currentDir = rootStorageDir
                }
            }
            else -> onDismiss()
        }
    }

    val trimmedQuery = searchQuery.trim()
    val visibleEntries = remember(dirChildren, trimmedQuery) {
        if (trimmedQuery.isEmpty()) {
            dirChildren
        } else {
            dirChildren.filter { it.name.contains(trimmedQuery, ignoreCase = true) }
        }
    }
    val visibleFilesOnly = remember(visibleEntries) { visibleEntries.filter { it.isFile } }
    val allVisibleFilesSelected = remember(visibleFilesOnly, selectedFiles.size) {
        visibleFilesOnly.isNotEmpty() && visibleFilesOnly.all { it.absolutePath in selectedFiles }
    }
    val selectedTotalBytes = remember(selectedFiles.size) {
        selectedFiles.values.sumOf { runCatching { it.length() }.getOrDefault(0L) }
    }

    val quickShortcuts = remember(rootStorageDir) {
        listOf(
            "หน่วยความจำ" to rootStorageDir,
            "Download" to File(rootStorageDir, "Download"),
            "Documents" to File(rootStorageDir, "Documents"),
            "DCIM" to File(rootStorageDir, "DCIM"),
            "Pictures" to File(rootStorageDir, "Pictures"),
            "Movies" to File(rootStorageDir, "Movies")
        ).filter { (_, f) -> f.exists() && f.isDirectory }
    }

    val dateFormatter = remember { SimpleDateFormat("dd/MM/yy HH:mm", Locale.getDefault()) }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    navigationIcon = {
                        IconButton(onClick = {
                            when {
                                isSearchOpen -> {
                                    isSearchOpen = false
                                    searchQuery = ""
                                }
                                !isAtRoot -> {
                                    val parent = currentDir.parentFile
                                    currentDir = if (parent != null && parent.absolutePath.startsWith(rootStorageDir.absolutePath)) {
                                        parent
                                    } else {
                                        rootStorageDir
                                    }
                                }
                                else -> onDismiss()
                            }
                        }) {
                            Icon(
                                imageVector = if (isSearchOpen || !isAtRoot) {
                                    Icons.AutoMirrored.Filled.ArrowBack
                                } else {
                                    Icons.Default.Close
                                },
                                contentDescription = "กลับ/ปิด"
                            )
                        }
                    },
                    title = {
                        if (isSearchOpen) {
                            TextField(
                                value = searchQuery,
                                onValueChange = { searchQuery = it },
                                placeholder = { Text("ค้นหาไฟล์ในโฟลเดอร์นี้...", maxLines = 1) },
                                singleLine = true,
                                colors = TextFieldDefaults.colors(
                                    focusedContainerColor = Color.Transparent,
                                    unfocusedContainerColor = Color.Transparent,
                                    focusedIndicatorColor = Color.Transparent,
                                    unfocusedIndicatorColor = Color.Transparent
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .focusRequester(searchFocusRequester)
                            )
                        } else {
                            Column {
                                Text(
                                    text = if (selectedFiles.isNotEmpty()) {
                                        "เลือกแล้ว ${selectedFiles.size} ไฟล์"
                                    } else {
                                        "เลือกไฟล์ในเครื่อง (เลือกได้หลายไฟล์)"
                                    },
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "แตะไฟล์เพื่อเลือกหลายรายการ • แตะโฟลเดอร์เพื่อเปิด",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    },
                    actions = {
                        if (isSearchOpen) {
                            if (searchQuery.isNotEmpty()) {
                                IconButton(onClick = { searchQuery = "" }) {
                                    Icon(Icons.Default.Close, contentDescription = "ล้างคำค้น")
                                }
                            }
                        } else if (hasAccess) {
                            IconButton(onClick = { isSearchOpen = true }) {
                                Icon(Icons.Default.Search, contentDescription = "ค้นหา")
                            }
                            IconButton(onClick = { showHidden = !showHidden }) {
                                Icon(
                                    imageVector = if (showHidden) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                                    contentDescription = if (showHidden) "ซ่อนไฟล์ระบบ" else "แสดงไฟล์ซ่อน"
                                )
                            }
                            IconButton(
                                enabled = visibleFilesOnly.isNotEmpty(),
                                onClick = {
                                    if (allVisibleFilesSelected) {
                                        for (f in visibleFilesOnly) {
                                            selectedFiles.remove(f.absolutePath)
                                        }
                                    } else {
                                        for (f in visibleFilesOnly) {
                                            selectedFiles[f.absolutePath] = f
                                        }
                                    }
                                }
                            ) {
                                Icon(
                                    imageVector = if (allVisibleFilesSelected) Icons.Default.Deselect else Icons.Default.SelectAll,
                                    contentDescription = if (allVisibleFilesSelected) "ยกเลิกไฟล์หน้านี้" else "เลือกไฟล์ทั้งหมดหน้านี้"
                                )
                            }
                        }
                    }
                )
            },
            bottomBar = {
                if (hasAccess) {
                    Surface(
                        tonalElevation = 6.dp,
                        shadowElevation = 8.dp
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .navigationBarsPadding()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = if (selectedFiles.isEmpty()) {
                                        "ยังไม่ได้เลือกไฟล์"
                                    } else {
                                        "เลือก ${selectedFiles.size} ไฟล์"
                                    },
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (selectedFiles.isNotEmpty()) {
                                    Text(
                                        text = "ขนาดรวม ${formatPickerBytes(selectedTotalBytes)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1
                                    )
                                }
                            }
                            if (selectedFiles.isNotEmpty()) {
                                TextButton(onClick = { selectedFiles.clear() }) {
                                    Text("ล้าง", maxLines = 1, softWrap = false)
                                }
                            }
                            Button(
                                enabled = selectedFiles.isNotEmpty(),
                                onClick = {
                                    val chosen = selectedFiles.values.map { file ->
                                        val modMs = file.lastModified().takeIf { it > 0L }
                                        val crtMs = runCatching {
                                            java.nio.file.Files.readAttributes(
                                                file.toPath(),
                                                java.nio.file.attribute.BasicFileAttributes::class.java
                                            ).creationTime().toMillis()
                                        }.getOrNull()?.takeIf { it > 0L } ?: modMs
                                        LocalImportCandidate(
                                            displayName = file.name,
                                            mimeType = VaultExternalFileProvider.guessMimeType(file.name),
                                            contentUri = null,
                                            filePath = file.absolutePath,
                                            lastModifiedEpochMs = modMs,
                                            createdEpochMs = crtMs
                                        )
                                    }
                                    if (chosen.isNotEmpty()) {
                                        onImportSelected(chosen)
                                    }
                                }
                            ) {
                                Text(
                                    text = if (selectedFiles.isEmpty()) "นำเข้า" else "นำเข้า (${selectedFiles.size})",
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }
                }
            }
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (!hasAccess) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.FolderOpen,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(56.dp)
                            )
                            Text(
                                text = "เปิดสิทธิ์เลือกไฟล์ภายในแอป",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "อนุญาตสิทธิ์เข้าถึงไฟล์ในเครื่อง เพื่อให้ VeraPocket เปิดดูโฟลเดอร์ Download, Documents และเลือกหลายไฟล์ได้โดยตรงภายในแอป พร้อมชื่อไฟล์เดิมครบถ้วน (ทำงานออฟไลน์ 100%)",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Button(
                                onClick = {
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                        val intent = Intent(
                                            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                            Uri.parse("package:${context.packageName}")
                                        )
                                        runCatching { context.startActivity(intent) }.onFailure {
                                            runCatching {
                                                context.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                                            }
                                        }
                                    } else {
                                        legacyPermissionLauncher.launch(
                                            arrayOf(
                                                Manifest.permission.READ_EXTERNAL_STORAGE,
                                                Manifest.permission.WRITE_EXTERNAL_STORAGE
                                            )
                                        )
                                    }
                                }
                            ) {
                                Text("อนุญาตเข้าถึงไฟล์ในเครื่อง")
                            }
                            OutlinedButton(onClick = onFallbackSystemPicker) {
                                Icon(Icons.Default.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("ใช้ตัวเลือกไฟล์ระบบชั่วคราว")
                            }
                        }
                    }
                } else {
                    // Quick-jump folder chips
                    LazyRow(
                        modifier = Modifier.fillMaxWidth(),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(quickShortcuts, key = { it.second.absolutePath }) { (label, dir) ->
                            FilterChip(
                                selected = currentDir.absolutePath == dir.absolutePath,
                                onClick = {
                                    currentDir = dir
                                    searchQuery = ""
                                },
                                label = { Text(label, maxLines = 1, softWrap = false) }
                            )
                        }
                    }

                    // Slim breadcrumb bar
                    val relPath = currentDir.absolutePath
                        .removePrefix(rootStorageDir.absolutePath)
                        .trim('/')
                    val segments = if (relPath.isEmpty()) emptyList() else relPath.split('/')
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "หน่วยความจำ",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (segments.isEmpty()) FontWeight.Bold else FontWeight.Medium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .clickable { currentDir = rootStorageDir }
                                .padding(horizontal = 4.dp, vertical = 2.dp)
                        )
                        var acc = rootStorageDir
                        for ((i, seg) in segments.withIndex()) {
                            acc = File(acc, seg)
                            val targetDir = acc
                            Text(
                                text = " / ",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = seg,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = if (i == segments.lastIndex) FontWeight.Bold else FontWeight.Medium,
                                color = if (i == segments.lastIndex) {
                                    MaterialTheme.colorScheme.onSurface
                                } else {
                                    MaterialTheme.colorScheme.primary
                                },
                                modifier = Modifier
                                    .clip(RoundedCornerShape(4.dp))
                                    .clickable { currentDir = targetDir }
                                    .padding(horizontal = 4.dp, vertical = 2.dp)
                            )
                        }
                    }

                    HorizontalDivider()

                    when {
                        isLoading -> {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator()
                            }
                        }
                        visibleEntries.isEmpty() -> {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text(
                                    text = if (trimmedQuery.isNotEmpty()) {
                                        "ไม่พบไฟล์ที่ตรงกับ \"$trimmedQuery\""
                                    } else {
                                        "โฟลเดอร์นี้ว่างเปล่า"
                                    },
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        else -> {
                            LazyColumn(
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(vertical = 4.dp)
                            ) {
                                items(visibleEntries, key = { it.absolutePath }) { file ->
                                    val isDir = file.isDirectory
                                    val isSelected = !isDir && (file.absolutePath in selectedFiles)
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .background(
                                                if (isSelected) {
                                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                                                } else {
                                                    Color.Transparent
                                                }
                                            )
                                            .clickable {
                                                if (isDir) {
                                                    currentDir = file
                                                    searchQuery = ""
                                                } else {
                                                    if (isSelected) {
                                                        selectedFiles.remove(file.absolutePath)
                                                    } else {
                                                        selectedFiles[file.absolutePath] = file
                                                    }
                                                }
                                            }
                                            .padding(horizontal = 12.dp, vertical = 9.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        val icon = when {
                                            isDir -> Icons.Default.Folder
                                            MediaFileClassifier.isImage(file.name) -> Icons.Default.Image
                                            MediaFileClassifier.isVideo(file.name) -> Icons.Default.VideoFile
                                            file.extension.lowercase(Locale.US) in setOf("mp3", "m4a", "wav", "flac", "ogg") ->
                                                Icons.Default.AudioFile
                                            else -> Icons.AutoMirrored.Filled.InsertDriveFile
                                        }
                                        Icon(
                                            imageVector = icon,
                                            contentDescription = null,
                                            tint = if (isDir) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            },
                                            modifier = Modifier.size(28.dp)
                                        )
                                        Spacer(Modifier.width(12.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = file.name,
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = if (isDir || isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            val subtitle = if (isDir) {
                                                "โฟลเดอร์ • ${dateFormatter.format(Date(file.lastModified()))}"
                                            } else {
                                                "${formatPickerBytes(file.length())} • ${dateFormatter.format(Date(file.lastModified()))}"
                                            }
                                            Text(
                                                text = subtitle,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        if (!isDir) {
                                            Checkbox(
                                                checked = isSelected,
                                                onCheckedChange = { checked ->
                                                    if (checked) {
                                                        selectedFiles[file.absolutePath] = file
                                                    } else {
                                                        selectedFiles.remove(file.absolutePath)
                                                    }
                                                }
                                            )
                                        }
                                    }
                                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Built-in In-App Destination Folder Picker for Exporting files/folders out of the vault.
 * Browses internal storage directly inside VeraPocket (supports Root, Downloads, DCIM, Pictures,
 * creating new folders, etc.) without launching Android's external file manager or hitting
 * Android 11+ OpenDocumentTree root/Downloads restrictions.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InAppFolderPickerOverlay(
    exportCount: Int,
    onDismiss: () -> Unit,
    onSelectFolder: (File) -> Unit,
    onFallbackSystemPicker: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val rootStorageDir = remember { Environment.getExternalStorageDirectory() }
    var hasAccess by remember { mutableStateOf(hasAllFilesAccess(context)) }
    var currentDir by remember { mutableStateOf(rootStorageDir) }
    var showHidden by remember { mutableStateOf(false) }
    var isSearchOpen by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    val searchFocusRequester = remember { FocusRequester() }
    var reloadNonce by remember { mutableIntStateOf(0) }
    var isLoading by remember { mutableStateOf(false) }
    var subFolders by remember { mutableStateOf<List<File>>(emptyList()) }
    var showCreateFolderDialog by remember { mutableStateOf(false) }
    var newFolderName by remember { mutableStateOf("") }
    var createFolderError by remember { mutableStateOf<String?>(null) }

    val legacyPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        hasAccess = hasAllFilesAccess(context)
        reloadNonce++
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val updated = hasAllFilesAccess(context)
                if (updated != hasAccess) {
                    hasAccess = updated
                    reloadNonce++
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(hasAccess, currentDir, showHidden, reloadNonce) {
        if (!hasAccess) {
            subFolders = emptyList()
            return@LaunchedEffect
        }
        isLoading = true
        subFolders = withContext(Dispatchers.IO) {
            val raw = runCatching { currentDir.listFiles()?.toList() }.getOrNull().orEmpty()
            raw.filter { it.isDirectory && (showHidden || !it.name.startsWith(".")) }
                .sortedBy { it.name.lowercase(Locale.ROOT) }
        }
        isLoading = false
    }

    LaunchedEffect(isSearchOpen) {
        if (isSearchOpen) {
            runCatching { searchFocusRequester.requestFocus() }
        }
    }

    val isAtRoot = currentDir.absolutePath == rootStorageDir.absolutePath
    BackHandler {
        when {
            isSearchOpen -> {
                isSearchOpen = false
                searchQuery = ""
            }
            !isAtRoot -> {
                val parent = currentDir.parentFile
                currentDir = if (parent != null && parent.absolutePath.startsWith(rootStorageDir.absolutePath)) {
                    parent
                } else {
                    rootStorageDir
                }
            }
            else -> onDismiss()
        }
    }

    val trimmedQuery = searchQuery.trim()
    val visibleFolders = remember(subFolders, trimmedQuery) {
        if (trimmedQuery.isEmpty()) {
            subFolders
        } else {
            subFolders.filter { it.name.contains(trimmedQuery, ignoreCase = true) }
        }
    }

    val quickShortcuts = remember(rootStorageDir) {
        listOf(
            "หน่วยความจำ" to rootStorageDir,
            "Download" to File(rootStorageDir, "Download"),
            "Documents" to File(rootStorageDir, "Documents"),
            "DCIM" to File(rootStorageDir, "DCIM"),
            "Pictures" to File(rootStorageDir, "Pictures"),
            "Movies" to File(rootStorageDir, "Movies")
        ).filter { (_, f) -> f.exists() && f.isDirectory }
    }

    val dateFormatter = remember { SimpleDateFormat("dd/MM/yy HH:mm", Locale.getDefault()) }
    val relPath = currentDir.absolutePath
        .removePrefix(rootStorageDir.absolutePath)
        .trim('/')
    val displayTargetPath = if (relPath.isEmpty()) "หน่วยความจำ (/)" else "หน่วยความจำ/$relPath"

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    navigationIcon = {
                        IconButton(onClick = {
                            when {
                                isSearchOpen -> {
                                    isSearchOpen = false
                                    searchQuery = ""
                                }
                                !isAtRoot -> {
                                    val parent = currentDir.parentFile
                                    currentDir = if (parent != null && parent.absolutePath.startsWith(rootStorageDir.absolutePath)) {
                                        parent
                                    } else {
                                        rootStorageDir
                                    }
                                }
                                else -> onDismiss()
                            }
                        }) {
                            Icon(
                                imageVector = if (isSearchOpen || !isAtRoot) {
                                    Icons.AutoMirrored.Filled.ArrowBack
                                } else {
                                    Icons.Default.Close
                                },
                                contentDescription = "กลับ/ปิด"
                            )
                        }
                    },
                    title = {
                        if (isSearchOpen) {
                            TextField(
                                value = searchQuery,
                                onValueChange = { searchQuery = it },
                                placeholder = { Text("ค้นหาโฟลเดอร์ปลายทาง...", maxLines = 1) },
                                singleLine = true,
                                colors = TextFieldDefaults.colors(
                                    focusedContainerColor = Color.Transparent,
                                    unfocusedContainerColor = Color.Transparent,
                                    focusedIndicatorColor = Color.Transparent,
                                    unfocusedIndicatorColor = Color.Transparent
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .focusRequester(searchFocusRequester)
                            )
                        } else {
                            Column {
                                Text(
                                    text = "เลือกโฟลเดอร์ปลายทาง ($exportCount รายการ)",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "ระบบไฟล์ภายในแอป • เลือกได้ทุกโฟลเดอร์ไม่ติดบล็อก",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    },
                    actions = {
                        if (isSearchOpen) {
                            if (searchQuery.isNotEmpty()) {
                                IconButton(onClick = { searchQuery = "" }) {
                                    Icon(Icons.Default.Close, contentDescription = "ล้างคำค้น")
                                }
                            }
                        } else if (hasAccess) {
                            IconButton(onClick = { isSearchOpen = true }) {
                                Icon(Icons.Default.Search, contentDescription = "ค้นหาโฟลเดอร์")
                            }
                            IconButton(
                                onClick = {
                                    newFolderName = ""
                                    createFolderError = null
                                    showCreateFolderDialog = true
                                }
                            ) {
                                Icon(Icons.Default.CreateNewFolder, contentDescription = "สร้างโฟลเดอร์ใหม่")
                            }
                            IconButton(onClick = { showHidden = !showHidden }) {
                                Icon(
                                    imageVector = if (showHidden) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                                    contentDescription = if (showHidden) "ซ่อนโฟลเดอร์ระบบ" else "แสดงโฟลเดอร์ซ่อน"
                                )
                            }
                        }
                    }
                )
            },
            bottomBar = {
                if (hasAccess) {
                    Surface(
                        tonalElevation = 6.dp,
                        shadowElevation = 8.dp
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .navigationBarsPadding()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "ปลายทางส่งออก",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1
                                )
                                Text(
                                    text = displayTargetPath,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Button(
                                onClick = { onSelectFolder(currentDir) }
                            ) {
                                Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("ส่งออกที่นี่", maxLines = 1, softWrap = false)
                            }
                        }
                    }
                }
            }
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (!hasAccess) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.FolderOpen,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(56.dp)
                            )
                            Text(
                                text = "เปิดสิทธิ์เลือกโฟลเดอร์ปลายทางภายในแอป",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "อนุญาตสิทธิ์เข้าถึงไฟล์ในเครื่อง เพื่อให้ส่งออกไปยังโฟลเดอร์ใดก็ได้ในเครื่องผ่านระบบไฟล์ของแอปโดยตรง (ทำงานออฟไลน์ 100%)",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Button(
                                onClick = {
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                        val intent = Intent(
                                            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                            Uri.parse("package:${context.packageName}")
                                        )
                                        runCatching { context.startActivity(intent) }.onFailure {
                                            runCatching {
                                                context.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                                            }
                                        }
                                    } else {
                                        legacyPermissionLauncher.launch(
                                            arrayOf(
                                                Manifest.permission.READ_EXTERNAL_STORAGE,
                                                Manifest.permission.WRITE_EXTERNAL_STORAGE
                                            )
                                        )
                                    }
                                }
                            ) {
                                Text("อนุญาตเข้าถึงไฟล์ในเครื่อง")
                            }
                            OutlinedButton(onClick = onFallbackSystemPicker) {
                                Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("ใช้ตัวเลือกโฟลเดอร์ระบบชั่วคราว")
                            }
                        }
                    }
                } else {
                    // Quick-jump folder chips
                    LazyRow(
                        modifier = Modifier.fillMaxWidth(),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(quickShortcuts, key = { it.second.absolutePath }) { (label, dir) ->
                            FilterChip(
                                selected = currentDir.absolutePath == dir.absolutePath,
                                onClick = {
                                    currentDir = dir
                                    searchQuery = ""
                                },
                                label = { Text(label, maxLines = 1, softWrap = false) }
                            )
                        }
                    }

                    // Slim breadcrumb bar
                    val segments = if (relPath.isEmpty()) emptyList() else relPath.split('/')
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "หน่วยความจำ",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (segments.isEmpty()) FontWeight.Bold else FontWeight.Medium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .clickable { currentDir = rootStorageDir }
                                .padding(horizontal = 4.dp, vertical = 2.dp)
                        )
                        var acc = rootStorageDir
                        for ((i, seg) in segments.withIndex()) {
                            acc = File(acc, seg)
                            val targetDir = acc
                            Text(
                                text = " / ",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = seg,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = if (i == segments.lastIndex) FontWeight.Bold else FontWeight.Medium,
                                color = if (i == segments.lastIndex) {
                                    MaterialTheme.colorScheme.onSurface
                                } else {
                                    MaterialTheme.colorScheme.primary
                                },
                                modifier = Modifier
                                    .clip(RoundedCornerShape(4.dp))
                                    .clickable { currentDir = targetDir }
                                    .padding(horizontal = 4.dp, vertical = 2.dp)
                            )
                        }
                    }

                    HorizontalDivider()

                    when {
                        isLoading -> {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator()
                            }
                        }
                        visibleFolders.isEmpty() -> {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(24.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(
                                        text = if (trimmedQuery.isNotEmpty()) {
                                            "ไม่พบโฟลเดอร์ที่ตรงกับ \"$trimmedQuery\""
                                        } else {
                                            "ไม่มีโฟลเดอร์ย่อยในตำแหน่งนี้"
                                        },
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Text(
                                        text = "กด \"ส่งออกที่นี่\" ด้านล่างเพื่อบันทึกไฟล์ลงโฟลเดอร์นี้ หรือกดปุ่ม + ด้านบนเพื่อสร้างโฟลเดอร์ใหม่",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                        else -> {
                            LazyColumn(
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(vertical = 4.dp)
                            ) {
                                items(visibleFolders, key = { it.absolutePath }) { folder ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                currentDir = folder
                                                searchQuery = ""
                                            }
                                            .padding(horizontal = 14.dp, vertical = 11.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Folder,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(28.dp)
                                        )
                                        Spacer(Modifier.width(12.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = folder.name,
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = "แก้ไขล่าสุด ${dateFormatter.format(Date(folder.lastModified()))}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1
                                            )
                                        }
                                    }
                                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                                }
                            }
                        }
                    }
                }
            }
        }

        if (showCreateFolderDialog) {
            AlertDialog(
                onDismissRequest = { showCreateFolderDialog = false },
                title = { Text("สร้างโฟลเดอร์ใหม่", fontWeight = FontWeight.Bold) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "สร้างภายใน: $displayTargetPath",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedTextField(
                            value = newFolderName,
                            onValueChange = {
                                newFolderName = it
                                createFolderError = null
                            },
                            label = { Text("ชื่อโฟลเดอร์") },
                            singleLine = true,
                            isError = createFolderError != null,
                            modifier = Modifier.fillMaxWidth()
                        )
                        if (createFolderError != null) {
                            Text(
                                text = createFolderError!!,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                },
                confirmButton = {
                    Button(
                        enabled = newFolderName.isNotBlank(),
                        onClick = {
                            val clean = newFolderName.trim().replace(Regex("[/\\\\:*?\"<>|\\p{Cntrl}]"), "_")
                            if (clean.isBlank() || clean == "." || clean == "..") {
                                createFolderError = "ชื่อโฟลเดอร์ไม่ถูกต้อง"
                                return@Button
                            }
                            val target = File(currentDir, clean)
                            val ok = runCatching { target.exists() && target.isDirectory || target.mkdirs() }
                                .getOrDefault(false)
                            if (ok) {
                                showCreateFolderDialog = false
                                currentDir = target
                                reloadNonce++
                            } else {
                                createFolderError = "ไม่สามารถสร้างโฟลเดอร์ '$clean' ได้"
                            }
                        }
                    ) {
                        Text("สร้าง")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showCreateFolderDialog = false }) { Text("ยกเลิก") }
                }
            )
        }
    }
}

