package com.titipong.verapocket.ui

import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.core.content.ContextCompat
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.titipong.verapocket.crypto.SecureBytes
import com.titipong.verapocket.crypto.VeraCryptCipher
import com.titipong.verapocket.crypto.VeraCryptHash
import com.titipong.verapocket.fs.FatHealthReport
import com.titipong.verapocket.fs.VaultFileEntry
import com.titipong.verapocket.fs.VaultFileSystem
import com.titipong.verapocket.guard.AndroidContentBlockSource
import com.titipong.verapocket.guard.GuardedVeraCryptVolume
import com.titipong.verapocket.guard.VolumeShieldStatus
import com.titipong.verapocket.guard.WriteAheadJournal
import com.titipong.verapocket.provider.VaultExternalFileProvider
import com.titipong.verapocket.provider.VeraPocketDocumentsProvider
import com.titipong.verapocket.service.ActiveVaultSession
import com.titipong.verapocket.service.RecentContainerItem
import com.titipong.verapocket.service.VaultSessionManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.media.MediaScannerConnection
import android.webkit.MimeTypeMap
import com.titipong.verapocket.fs.VaultFileReader
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest

sealed class InMemoryPreviewContent {
    data class TextDocument(
        val entry: VaultFileEntry,
        val text: String
    ) : InMemoryPreviewContent()

    data class ImagePreview(
        val entry: VaultFileEntry,
        val bitmap: Bitmap
    ) : InMemoryPreviewContent()

    data class VideoStream(
        val entry: VaultFileEntry,
        val reader: VaultFileReader
    ) : InMemoryPreviewContent()

    data class PdfStream(
        val entry: VaultFileEntry,
        val reader: VaultFileReader
    ) : InMemoryPreviewContent()

    data class BinarySummary(
        val entry: VaultFileEntry,
        val sha256Hex: String,
        val headHex: String,
        val rawBytes: ByteArray
    ) : InMemoryPreviewContent()
}

data class LocalImportCandidate(
    val displayName: String,
    val mimeType: String? = null,
    val contentUri: Uri? = null,
    val filePath: String? = null,
    val lastModifiedEpochMs: Long? = null,
    val createdEpochMs: Long? = null
)

data class ImportedSourceItem(
    val uri: Uri? = null,
    val fileName: String,
    val mimeType: String?,
    val filePath: String? = null
)

data class VaultEntryDetails(
    val entry: VaultFileEntry,
    val fsKindLabel: String,
    val mimeType: String,
    val typeLabel: String,
    val folderFileCount: Int? = null,
    val folderDirCount: Int? = null,
    val folderTotalBytes: Long? = null,
    val mediaResolution: String? = null,
    val videoDurationMs: Long? = null,
    val videoBitrateBps: Long? = null,
    val exifDateTaken: String? = null,
    val exifCameraModel: String? = null
)

data class VaultUiState(
    val recentContainers: List<RecentContainerItem> = emptyList(),
    val flagSecureEnabled: Boolean = true,
    val autoLockScreenOff: Boolean = true,
    val notificationPermissionGranted: Boolean = true,
    val selectedUnlockUri: Uri? = null,
    val selectedUnlockName: String = "",
    val isBusy: Boolean = false,
    val canCancelBusy: Boolean = false,
    val busyMessage: String = "",
    val createProgress: Float? = null,
    val statusBanner: String? = null,
    val errorMessage: String? = null,
    val isVaultUnlocked: Boolean = false,
    val activeVaultName: String = "",
    val currentPath: String = "/",
    val activeMediaFilter: MediaFilter = MediaFilter.ALL,
    val directoryEntries: List<VaultFileEntry> = emptyList(),
    val shieldStatus: VolumeShieldStatus? = null,
    val healthReport: FatHealthReport? = null,
    val showHealthDialog: Boolean = false,
    val previewContent: InMemoryPreviewContent? = null,
    val pendingExportEntry: VaultFileEntry? = null,
    val selectedPaths: Set<String> = emptySet(),
    val pendingBatchExportPaths: List<String> = emptyList(),
    val postExportDeletePromptPaths: List<String> = emptyList(),
    val postExportSummary: String = "",
    val postImportDeletePromptItems: List<ImportedSourceItem> = emptyList(),
    val postImportSummary: String = "",
    val pendingSystemDeleteIntentSender: IntentSender? = null
)

class VaultViewModel(application: Application) : AndroidViewModel(application) {

    private val _uiState = MutableStateFlow(VaultUiState())
    val uiState: StateFlow<VaultUiState> = _uiState.asStateFlow()

    private var unlockAbortFlag: java.util.concurrent.atomic.AtomicBoolean? = null
    private var unlockJob: kotlinx.coroutines.Job? = null
    private var pendingSystemDeleteCount: Int = 0
    private var pendingDirectDeletedCount: Int = 0

    init {
        refreshHomeState()
        viewModelScope.launch {
            VaultSessionManager.activeSession.collect { session ->
                if (session == null) {
                    closeActivePreviewReader(_uiState.value.previewContent)
                    _uiState.update {
                        it.copy(
                            isVaultUnlocked = false,
                            activeVaultName = "",
                            currentPath = "/",
                            activeMediaFilter = MediaFilter.ALL,
                            directoryEntries = emptyList(),
                            shieldStatus = null,
                            healthReport = null,
                            showHealthDialog = false,
                            previewContent = null,
                            selectedPaths = emptySet(),
                            pendingBatchExportPaths = emptyList(),
                            postExportDeletePromptPaths = emptyList(),
                            postExportSummary = "",
                            postImportDeletePromptItems = emptyList(),
                            postImportSummary = "",
                            pendingSystemDeleteIntentSender = null
                        )
                    }
                    refreshHomeState()
                } else {
                    refreshUnlockedDirectory("/")
                }
            }
        }
    }

    fun refreshHomeState() {
        val ctx = getApplication<Application>()
        _uiState.update {
            it.copy(
                recentContainers = VaultSessionManager.loadRecentContainers(ctx),
                flagSecureEnabled = VaultSessionManager.isFlagSecureEnabled(ctx),
                autoLockScreenOff = VaultSessionManager.isAutoLockOnScreenOff(ctx),
                notificationPermissionGranted = isNotificationPermissionGranted(ctx)
            )
        }
    }

    fun refreshNotificationPermission() {
        val ctx = getApplication<Application>()
        val granted = isNotificationPermissionGranted(ctx)
        _uiState.update { it.copy(notificationPermissionGranted = granted) }
        if (granted) {
            com.titipong.verapocket.service.VaultGuardService.ensureNotificationVisible(ctx)
        }
    }

    private fun isNotificationPermissionGranted(context: Context): Boolean {
        return com.titipong.verapocket.service.VaultGuardService.isNotificationFullyEnabled(context)
    }

    fun clearMessages() {
        _uiState.update { it.copy(errorMessage = null, statusBanner = null) }
    }

    fun setFlagSecure(enabled: Boolean) {
        val ctx = getApplication<Application>()
        VaultSessionManager.setFlagSecureEnabled(ctx, enabled)
        _uiState.update { it.copy(flagSecureEnabled = enabled) }
    }

    fun setAutoLockOnScreenOff(enabled: Boolean) {
        val ctx = getApplication<Application>()
        VaultSessionManager.setAutoLockOnScreenOff(ctx, enabled)
        _uiState.update { it.copy(autoLockScreenOff = enabled) }
    }

    fun prepareUnlockUri(uri: Uri) {
        val ctx = getApplication<Application>()
        persistSafPermission(uri)
        val name = resolveDisplayName(uri)
        _uiState.update {
            it.copy(
                selectedUnlockUri = uri,
                selectedUnlockName = name,
                errorMessage = null
            )
        }
        VaultSessionManager.addOrUpdateRecentContainer(ctx, uri.toString(), name)
        refreshHomeState()
    }

    fun cancelUnlockSelection() {
        _uiState.update { it.copy(selectedUnlockUri = null, selectedUnlockName = "") }
    }

    fun removeRecent(uriString: String) {
        VaultSessionManager.removeRecentContainer(getApplication(), uriString)
        refreshHomeState()
    }

    /**
     * Performs pre-unlock atomic rollback on a container with an interrupted `.vpjournal`!
     * Because `.vpjournal` stores pre-image encrypted sectors, recovery works even before entering password.
     */
    fun rollbackContainerFromHome(item: RecentContainerItem) {
        val pending = item.pendingJournal ?: return
        val uri = Uri.parse(item.uriString)
        viewModelScope.launch {
            setBusy(true, "กำลังกู้คืนเซกเตอร์ต้นฉบับจาก Write-Ahead Journal...")
            runCatching {
                withContext(Dispatchers.IO) {
                    val ctx = getApplication<Application>()
                    AndroidContentBlockSource.openExisting(ctx, uri, wantWrite = true).use { source ->
                        if (!source.canWrite) {
                            throw IOException("ไม่สามารถเปิดไฟล์แบบเขียนเพื่อ Rollback ได้ กรุณาเลือกไฟล์ผ่านปุ่มเปิดไฟล์อีกครั้ง")
                        }
                        WriteAheadJournal.rollback(pending.journalFile, source)
                    }
                }
            }.onSuccess { restoredCount ->
                refreshHomeState()
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        statusBanner = "กู้คืนคอนเทนเนอร์สำเร็จ ($restoredCount เซกเตอร์กลับสู่สถานะสมบูรณ์ก่อนไฟดับ/สายหลุด)"
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        errorMessage = "Rollback ไม่สำเร็จ: ${err.message}"
                    )
                }
            }
        }
    }

    fun cancelActiveUnlock() {
        unlockAbortFlag?.set(true)
        unlockJob?.cancel()
        unlockJob = null
        _uiState.update {
            it.copy(
                isBusy = false,
                canCancelBusy = false,
                busyMessage = "",
                statusBanner = "ยกเลิกการปลดล็อกแล้ว"
            )
        }
    }

    fun unlockContainer(
        uri: Uri,
        passwordChars: CharArray,
        pim: Int,
        keyfileUris: List<Uri>,
        preferredHash: VeraCryptHash?,
        preferredCipher: VeraCryptCipher?,
        readOnlyShield: Boolean,
        forceBackupHeader: Boolean,
        openHiddenVolume: Boolean,
        protectHiddenPasswordChars: CharArray?
    ) {
        unlockAbortFlag?.set(true)
        unlockJob?.cancel()
        val abortFlag = java.util.concurrent.atomic.AtomicBoolean(false)
        unlockAbortFlag = abortFlag

        // Dismiss the password dialog IMMEDIATELY so BusyOverlay is clearly visible on top!
        _uiState.update {
            it.copy(
                selectedUnlockUri = null,
                selectedUnlockName = "",
                isBusy = true,
                canCancelBusy = true,
                busyMessage = "กำลังถอดรหัส VeraCrypt Header...",
                errorMessage = null,
                statusBanner = null
            )
        }

        unlockJob = viewModelScope.launch {
            val ctx = getApplication<Application>()
            val displayName = resolveDisplayName(uri)

            runCatching {
                withContext(Dispatchers.IO) {
                    val resolver = ctx.contentResolver
                    val source = AndroidContentBlockSource.openExisting(
                        context = ctx,
                        uri = uri,
                        wantWrite = !readOnlyShield
                    )

                    try {
                        val keyfileProviders = keyfileUris.map { kfUri ->
                            {
                                resolver.openInputStream(kfUri)
                                    ?: throw IOException("ไม่สามารถอ่าน Keyfile: $kfUri")
                            }
                        }

                        val volume = GuardedVeraCryptVolume.open(
                            blockSource = source,
                            password = passwordChars,
                            journalDir = VaultSessionManager.journalDirectory(ctx),
                            pim = pim,
                            keyfiles = keyfileProviders,
                            preferredHash = preferredHash,
                            preferredCipher = preferredCipher,
                            readOnlyShield = readOnlyShield || !source.canWrite,
                            forceUseBackupHeader = forceBackupHeader,
                            openHiddenVolume = openHiddenVolume,
                            protectHiddenPassword = protectHiddenPasswordChars,
                            abortFlag = abortFlag
                        )

                        try {
                            val fs = VaultFileSystem.mount(volume)
                            val rootEntries = fs.listDirectory("/")
                            val shield = volume.getShieldStatus()
                            Triple(
                                ActiveVaultSession(
                                    uri = uri,
                                    displayName = displayName,
                                    volume = volume,
                                    fileSystem = fs
                                ),
                                rootEntries,
                                shield
                            )
                        } catch (fsErr: Throwable) {
                            volume.close()
                            throw fsErr
                        }
                    } catch (err: Throwable) {
                        runCatching { source.close() }
                        throw err
                    }
                }
            }.also {
                SecureBytes.wipe(passwordChars)
                SecureBytes.wipe(protectHiddenPasswordChars)
            }.onSuccess { (session, rootEntries, shield) ->
                VaultSessionManager.addOrUpdateRecentContainer(ctx, uri.toString(), displayName)
                VaultSessionManager.setUnlockedSession(ctx, session)
                notifyDocumentsProviderRootsChanged()
                val banner = if (session.volume.openedViaBackupHeader) {
                    "กู้ชีพสำเร็จผ่าน Embedded Backup Header! แนะนำให้กด 'ซ่อมแซม Header' ในเมนูสุขภาพโวลุ่ม"
                } else {
                    null
                }
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        canCancelBusy = false,
                        isVaultUnlocked = true,
                        activeVaultName = displayName,
                        currentPath = "/",
                        directoryEntries = rootEntries,
                        shieldStatus = shield,
                        selectedUnlockUri = null,
                        selectedUnlockName = "",
                        statusBanner = banner,
                        errorMessage = null
                    )
                }
            }.onFailure { err ->
                if (err is kotlinx.coroutines.CancellationException || abortFlag.get()) {
                    _uiState.update {
                        it.copy(
                            isBusy = false,
                            canCancelBusy = false,
                            busyMessage = ""
                        )
                    }
                } else {
                    _uiState.update {
                        it.copy(
                            isBusy = false,
                            canCancelBusy = false,
                            selectedUnlockUri = null,
                            selectedUnlockName = "",
                            errorMessage = err.message ?: "ไม่สามารถปลดล็อกคอนเทนเนอร์ได้"
                        )
                    }
                }
            }
        }
    }

    fun createNewContainer(
        targetUri: Uri,
        sizeMegabytes: Int,
        passwordChars: CharArray,
        cipher: VeraCryptCipher,
        hash: VeraCryptHash,
        pim: Int,
        volumeLabel: String
    ) {
        viewModelScope.launch {
            val ctx = getApplication<Application>()
            persistSafPermission(targetUri)
            val totalBytes = sizeMegabytes.toLong() * 1024L * 1024L
            val displayName = resolveDisplayName(targetUri)
            _uiState.update {
                it.copy(
                    isBusy = true,
                    busyMessage = "กำลังสร้างและเข้ารหัสคอนเทนเนอร์ $displayName ($sizeMegabytes MB)...",
                    createProgress = 0.02f,
                    errorMessage = null
                )
            }

            runCatching {
                withContext(Dispatchers.IO) {
                    require(passwordChars.isNotEmpty()) { "กรุณากำหนดรหัสผ่านคอนเทนเนอร์" }
                    AndroidContentBlockSource.openForCreation(ctx, targetUri).use { source ->
                        GuardedVeraCryptVolume.createContainer(
                            blockSource = source,
                            totalContainerBytes = totalBytes,
                            password = passwordChars,
                            cipher = cipher,
                            hash = hash,
                            pim = pim,
                            volumeLabel = volumeLabel,
                            onProgress = { pct ->
                                _uiState.update { state -> state.copy(createProgress = pct) }
                            }
                        )
                    }
                }
            }.also {
                SecureBytes.wipe(passwordChars)
            }.onSuccess {
                VaultSessionManager.addOrUpdateRecentContainer(ctx, targetUri.toString(), displayName)
                refreshHomeState()
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        createProgress = null,
                        selectedUnlockUri = targetUri,
                        selectedUnlockName = displayName,
                        statusBanner = "สร้างคอนเทนเนอร์ $displayName สำเร็จ พร้อมระบบ Backup Header & FAT Mirror!"
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        createProgress = null,
                        errorMessage = "สร้างคอนเทนเนอร์ไม่สำเร็จ: ${err.message}"
                    )
                }
            }
        }
    }

    fun lockVault() {
        val ctx = getApplication<Application>()
        VaultSessionManager.lockCurrentSession(ctx)
        notifyDocumentsProviderRootsChanged()
    }

    fun toggleReadOnlyShield(enableReadOnly: Boolean) {
        val session = VaultSessionManager.activeSession.value ?: return
        runCatching {
            session.volume.setReadOnlyShield(enableReadOnly)
            VaultSessionManager.notifyShieldModeChanged(getApplication())
            _uiState.update {
                it.copy(
                    shieldStatus = session.volume.getShieldStatus(),
                    statusBanner = if (enableReadOnly) {
                        "เปิดโหมดป้องกันไฟล์พัง (Read-Only Shield) แล้ว"
                    } else {
                        "เปิดโหมดเขียนปลอดภัย (Safe Write + Pre-Image Journal) แล้ว"
                    }
                )
            }
        }.onFailure { err ->
            _uiState.update { it.copy(errorMessage = err.message) }
        }
    }

    fun navigateToDirectory(path: String) {
        refreshUnlockedDirectory(path)
    }

    fun navigateUp(): Boolean {
        val cur = _uiState.value.currentPath
        if (cur == "/") return false
        val parent = cur.substringBeforeLast('/').ifEmpty { "/" }
        refreshUnlockedDirectory(parent)
        return true
    }

    fun createFolder(folderName: String) {
        val session = VaultSessionManager.activeSession.value ?: return
        val base = _uiState.value.currentPath
        val newPath = if (base == "/") "/$folderName" else "$base/$folderName"

        viewModelScope.launch {
            setBusy(true, "กำลังสร้างโฟลเดอร์แบบ Atomic Journal...")
            runCatching {
                withContext(Dispatchers.IO) {
                    session.fileSystem.createDirectory(newPath)
                }
            }.onSuccess {
                refreshUnlockedDirectory(base)
                _uiState.update {
                    it.copy(isBusy = false, statusBanner = "สร้างโฟลเดอร์ '$folderName' สำเร็จ")
                }
            }.onFailure { err ->
                _uiState.update { it.copy(isBusy = false, errorMessage = err.message) }
            }
        }
    }

    fun saveTextNote(fileName: String, contentText: String) {
        val session = VaultSessionManager.activeSession.value ?: return
        val base = _uiState.value.currentPath
        val fullPath = if (fileName.startsWith("/")) {
            fileName
        } else if (base == "/") {
            "/$fileName"
        } else {
            "$base/$fileName"
        }

        viewModelScope.launch {
            setBusy(true, "กำลังบันทึกและ fsync ลงคอนเทนเนอร์...")
            runCatching {
                withContext(Dispatchers.IO) {
                    session.fileSystem.writeFile(fullPath, contentText.toByteArray(Charsets.UTF_8))
                }
            }.onSuccess {
                refreshUnlockedDirectory(_uiState.value.currentPath)
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        previewContent = null,
                        statusBanner = "บันทึกไฟล์ '${fullPath.substringAfterLast('/')}' เรียบร้อย (ตรวจสอบ CRC ผ่าน)"
                    )
                }
            }.onFailure { err ->
                _uiState.update { it.copy(isBusy = false, errorMessage = err.message) }
            }
        }
    }

    fun setMediaFilter(filter: MediaFilter) {
        _uiState.update { it.copy(activeMediaFilter = filter) }
    }

    fun importLocalCandidates(candidates: List<LocalImportCandidate>) {
        if (candidates.isEmpty()) return
        val session = VaultSessionManager.activeSession.value ?: return
        val ctx = getApplication<Application>()
        val base = _uiState.value.currentPath

        viewModelScope.launch {
            val total = candidates.size
            _uiState.update {
                it.copy(
                    isBusy = true,
                    busyMessage = "กำลังเข้ารหัสและนำเข้า (1/$total)...",
                    createProgress = 0.02f,
                    errorMessage = null
                )
            }

            runCatching {
                withContext(Dispatchers.IO) {
                    val importedItems = ArrayList<ImportedSourceItem>(total)
                    for ((idx, item) in candidates.withIndex()) {
                        val cleaned = item.displayName
                            .replace(Regex("[/\\\\:*?\"<>|\\p{Cntrl}]"), "_")
                            .trim()
                            .trimEnd('.')
                        val fileName = cleaned.ifBlank {
                            item.contentUri?.let { resolveMediaSafeFileName(it, idx + 1) } ?: "file_${idx + 1}"
                        }
                        val mimeType = item.mimeType
                            ?: item.contentUri?.let { runCatching { ctx.contentResolver.getType(it) }.getOrNull() }
                            ?: VaultExternalFileProvider.guessMimeType(fileName)

                        _uiState.update {
                            it.copy(
                                busyMessage = "กำลังเข้ารหัสและนำเข้า (${idx + 1}/$total): $fileName",
                                createProgress = idx.toFloat() / total.toFloat()
                            )
                        }
                        val targetPath = if (base == "/") "/$fileName" else "$base/$fileName"
                        val bytes = when {
                            item.contentUri != null ->
                                ctx.contentResolver.openInputStream(item.contentUri)?.use { it.readBytes() }
                                    ?: item.filePath?.let { File(it).takeIf { f -> f.canRead() }?.readBytes() }
                            item.filePath != null ->
                                File(item.filePath).takeIf { it.exists() && it.canRead() }?.readBytes()
                            else -> null
                        } ?: throw IOException("ไม่สามารถอ่านไฟล์ '$fileName' ได้")

                        val nowMs = System.currentTimeMillis()
                        val resolvedPair = if (item.lastModifiedEpochMs == null || item.createdEpochMs == null) {
                            item.contentUri?.let { resolveUriTimestamps(it) }
                        } else {
                            null
                        }
                        val localFileModMs = item.filePath?.let { File(it).lastModified().takeIf { ts -> ts > 0L } }
                        val modMs = item.lastModifiedEpochMs?.takeIf { it > 0L }
                            ?: localFileModMs
                            ?: resolvedPair?.first?.takeIf { it > 0L }
                            ?: nowMs
                        val crtMs = item.createdEpochMs?.takeIf { it > 0L }
                            ?: resolvedPair?.second?.takeIf { it > 0L }
                            ?: modMs

                        try {
                            session.fileSystem.writeFile(
                                path = targetPath,
                                content = bytes,
                                lastModifiedEpochMs = modMs,
                                createdEpochMs = crtMs
                            )
                        } finally {
                            SecureBytes.wipe(bytes)
                        }
                        importedItems.add(
                            ImportedSourceItem(
                                uri = item.contentUri,
                                fileName = fileName,
                                mimeType = mimeType,
                                filePath = item.filePath
                            )
                        )
                        _uiState.update {
                            it.copy(createProgress = (idx + 1).toFloat() / total.toFloat())
                        }
                    }
                    importedItems
                }
            }.onSuccess { importedItems ->
                refreshUnlockedDirectory(base)
                val count = importedItems.size
                val msg = if (count == 1) {
                    "นำเข้าไฟล์ '${importedItems[0].fileName}' สำเร็จและปลอดภัย"
                } else {
                    "นำเข้าสื่อ/ไฟล์ทั้งหมด $count รายการสำเร็จและปลอดภัย"
                }
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        createProgress = null,
                        statusBanner = msg,
                        postImportDeletePromptItems = importedItems,
                        postImportSummary = msg
                    )
                }
            }.onFailure { err ->
                refreshUnlockedDirectory(base)
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        createProgress = null,
                        errorMessage = "นำเข้าไฟล์ไม่สำเร็จ: ${err.message}"
                    )
                }
            }
        }
    }

    fun importExternalFile(sourceUri: Uri) {
        importExternalFiles(listOf(sourceUri))
    }

    fun importExternalFiles(sourceUris: List<Uri>) {
        if (sourceUris.isEmpty()) return
        val session = VaultSessionManager.activeSession.value ?: return
        val ctx = getApplication<Application>()
        val base = _uiState.value.currentPath

        viewModelScope.launch {
            val total = sourceUris.size
            _uiState.update {
                it.copy(
                    isBusy = true,
                    busyMessage = "กำลังเข้ารหัสและนำเข้า (1/$total)...",
                    createProgress = 0.02f,
                    errorMessage = null
                )
            }

            runCatching {
                withContext(Dispatchers.IO) {
                    val importedItems = ArrayList<ImportedSourceItem>(total)
                    for ((idx, uri) in sourceUris.withIndex()) {
                        val fileName = resolveMediaSafeFileName(uri, idx + 1)
                        val mimeType = runCatching { ctx.contentResolver.getType(uri) }.getOrNull()
                        _uiState.update {
                            it.copy(
                                busyMessage = "กำลังเข้ารหัสและนำเข้า (${idx + 1}/$total): $fileName",
                                createProgress = idx.toFloat() / total.toFloat()
                            )
                        }
                        val targetPath = if (base == "/") "/$fileName" else "$base/$fileName"
                        val (modMs, crtMs) = resolveUriTimestamps(uri)
                        val bytes = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                            ?: throw IOException("ไม่สามารถอ่านไฟล์ '$fileName' ได้")
                        try {
                            session.fileSystem.writeFile(
                                path = targetPath,
                                content = bytes,
                                lastModifiedEpochMs = modMs,
                                createdEpochMs = crtMs
                            )
                        } finally {
                            SecureBytes.wipe(bytes)
                        }
                        importedItems.add(ImportedSourceItem(uri = uri, fileName = fileName, mimeType = mimeType))
                        _uiState.update {
                            it.copy(createProgress = (idx + 1).toFloat() / total.toFloat())
                        }
                    }
                    importedItems
                }
            }.onSuccess { importedItems ->
                refreshUnlockedDirectory(base)
                val count = importedItems.size
                val msg = if (count == 1) {
                    "นำเข้าไฟล์ '${importedItems[0].fileName}' สำเร็จและปลอดภัย"
                } else {
                    "นำเข้าสื่อ/ไฟล์ทั้งหมด $count รายการสำเร็จและปลอดภัย"
                }
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        createProgress = null,
                        statusBanner = msg,
                        postImportDeletePromptItems = importedItems,
                        postImportSummary = msg
                    )
                }
            }.onFailure { err ->
                refreshUnlockedDirectory(base)
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        createProgress = null,
                        errorMessage = "นำเข้าไฟล์ไม่สำเร็จ: ${err.message}"
                    )
                }
            }
        }
    }

    fun dismissPostImportDeletePrompt() {
        _uiState.update {
            it.copy(postImportDeletePromptItems = emptyList(), postImportSummary = "")
        }
    }

    fun consumePendingSystemDeleteIntentSender() {
        _uiState.update { it.copy(pendingSystemDeleteIntentSender = null) }
    }

    fun onSystemDeleteResult(confirmed: Boolean) {
        val requested = pendingSystemDeleteCount
        val direct = pendingDirectDeletedCount
        pendingSystemDeleteCount = 0
        pendingDirectDeletedCount = 0
        if (confirmed) {
            val totalDeleted = direct + requested
            _uiState.update {
                it.copy(statusBanner = "ลบไฟล์ต้นทางออกจากเครื่องเรียบร้อยแล้ว ($totalDeleted รายการ)")
            }
        } else if (direct > 0) {
            _uiState.update {
                it.copy(statusBanner = "ลบไฟล์ต้นทางได้ $direct รายการ (ยกเลิกการลบสื่อ $requested รายการ)")
            }
        } else {
            _uiState.update {
                it.copy(statusBanner = "เก็บไฟล์ต้นทางไว้บนเครื่องตามเดิม")
            }
        }
    }

    fun confirmDeleteImportedOriginals() {
        val items = _uiState.value.postImportDeletePromptItems
        _uiState.update {
            it.copy(postImportDeletePromptItems = emptyList(), postImportSummary = "")
        }
        if (items.isEmpty()) return
        val ctx = getApplication<Application>()

        viewModelScope.launch {
            setBusy(true, "กำลังลบไฟล์ต้นทางออกจากเครื่อง...")
            runCatching {
                withContext(Dispatchers.IO) {
                    val resolver = ctx.contentResolver
                    var directDeleted = 0
                    var failedCount = 0
                    val mediaStoreUrisToRequest = ArrayList<Uri>()

                    for (item in items) {
                        // 1. Direct File path deletion (works immediately for In-App File Browser with All Files Access)
                        if (item.filePath != null && item.uri == null) {
                            val file = File(item.filePath)
                            val deleted = runCatching { !file.exists() || file.delete() }.getOrDefault(false)
                            if (deleted) {
                                directDeleted++
                                runCatching {
                                    MediaScannerConnection.scanFile(ctx, arrayOf(item.filePath), null, null)
                                }
                            } else {
                                failedCount++
                            }
                            continue
                        }

                        val uri = item.uri
                        if (uri == null) {
                            failedCount++
                            continue
                        }

                        val isMediaOrPicker = uri.authority == "media" ||
                            uri.path.orEmpty().contains("/picker")

                        if (isMediaOrPicker) {
                            val mediaUri = resolveMediaStoreUri(ctx, item)
                            if (mediaUri != null) {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                    mediaStoreUrisToRequest.add(mediaUri)
                                } else {
                                    val rows = runCatching { resolver.delete(mediaUri, null, null) }.getOrDefault(0)
                                    if (rows > 0) directDeleted++ else failedCount++
                                }
                            } else {
                                failedCount++
                            }
                        } else {
                            // SAF Document URI (from OpenMultipleDocuments fallback)
                            val deletedViaSaf = runCatching {
                                DocumentsContract.deleteDocument(resolver, uri)
                            }.getOrDefault(false) || runCatching {
                                DocumentFile.fromSingleUri(ctx, uri)?.delete() == true
                            }.getOrDefault(false)

                            if (deletedViaSaf) {
                                directDeleted++
                            } else {
                                val mappedMediaUri = resolveMediaStoreUri(ctx, item)
                                if (mappedMediaUri != null) {
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                        mediaStoreUrisToRequest.add(mappedMediaUri)
                                    } else {
                                        val rows = runCatching { resolver.delete(mappedMediaUri, null, null) }.getOrDefault(0)
                                        if (rows > 0) directDeleted++ else failedCount++
                                    }
                                } else {
                                    failedCount++
                                }
                            }
                        }
                    }

                    val pendingSender = if (mediaStoreUrisToRequest.isNotEmpty() &&
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                    ) {
                        MediaStore.createDeleteRequest(resolver, mediaStoreUrisToRequest).intentSender
                    } else {
                        null
                    }

                    Triple(directDeleted, failedCount, pendingSender to mediaStoreUrisToRequest.size)
                }
            }.onSuccess { (directDeleted, failedCount, senderPair) ->
                val (pendingSender, systemCount) = senderPair
                if (pendingSender != null) {
                    pendingDirectDeletedCount = directDeleted
                    pendingSystemDeleteCount = systemCount
                    _uiState.update {
                        it.copy(
                            isBusy = false,
                            pendingSystemDeleteIntentSender = pendingSender
                        )
                    }
                } else {
                    val banner = when {
                        directDeleted > 0 && failedCount == 0 ->
                            "ลบไฟล์ต้นทางออกจากเครื่องแล้ว ($directDeleted รายการ)"
                        directDeleted > 0 && failedCount > 0 ->
                            "ลบไฟล์ต้นทางได้ $directDeleted รายการ (ลบไม่ได้ $failedCount รายการ)"
                        else -> null
                    }
                    val err = if (directDeleted == 0) {
                        "ไม่สามารถลบไฟล์ต้นทางอัตโนมัติได้ (ระบบ Android จำกัดสิทธิ์โฟลเดอร์นี้ กรุณาลบเองในแอปไฟล์/แกลเลอรี)"
                    } else {
                        null
                    }
                    _uiState.update {
                        it.copy(
                            isBusy = false,
                            statusBanner = banner,
                            errorMessage = err
                        )
                    }
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        errorMessage = "ลบไฟล์ต้นทางไม่สำเร็จ: ${err.message}"
                    )
                }
            }
        }
    }

    private fun resolveMediaStoreUri(context: Context, item: ImportedSourceItem): Uri? {
        val uri = item.uri ?: return null
        val path = uri.path.orEmpty()
        // Already a direct MediaStore URI (not a Photo Picker proxy URI)
        if (uri.authority == "media" && !path.contains("picker")) {
            return uri
        }
        // Try official MediaStore mapping first (handles MediaDocumentsProvider & ExternalStorageProvider on API 29+)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val mapped = runCatching { MediaStore.getMediaUri(context, uri) }.getOrNull()
            if (mapped != null) return mapped
        }
        // Parse com.android.providers.media.documents IDs like "image:1000338827", "video:1000338827"
        if (uri.authority == "com.android.providers.media.documents" && DocumentsContract.isDocumentUri(context, uri)) {
            val docId = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull().orEmpty()
            val parts = docId.split(':', limit = 2)
            if (parts.size == 2) {
                val id = parts[1].toLongOrNull()
                if (id != null) {
                    val collection = when (parts[0]) {
                        "image" -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                        "video" -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                        "audio" -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                        else -> MediaStore.Files.getContentUri("external")
                    }
                    return ContentUris.withAppendedId(collection, id)
                }
            }
        }
        // Photo Picker URI: content://media/picker/.../media/<numeric_id>
        val numericId = uri.lastPathSegment?.toLongOrNull()
        if (numericId != null) {
            val mime = item.mimeType.orEmpty()
            val collection = when {
                mime.startsWith("image/") || MediaFileClassifier.isImage(item.fileName) ->
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                mime.startsWith("video/") || MediaFileClassifier.isVideo(item.fileName) ->
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                else ->
                    MediaStore.Files.getContentUri("external")
            }
            return ContentUris.withAppendedId(collection, numericId)
        }
        return null
    }

    fun deleteEntry(entry: VaultFileEntry) {
        val session = VaultSessionManager.activeSession.value ?: return
        val base = _uiState.value.currentPath
        viewModelScope.launch {
            setBusy(true, "กำลังลบ '${entry.name}'...")
            runCatching {
                withContext(Dispatchers.IO) {
                    session.fileSystem.deleteRecursive(entry.path)
                }
            }.onSuccess {
                refreshUnlockedDirectory(base)
                _uiState.update {
                    it.copy(isBusy = false, statusBanner = "ลบ '${entry.name}' สำเร็จ")
                }
            }.onFailure { err ->
                _uiState.update { it.copy(isBusy = false, errorMessage = err.message) }
            }
        }
    }

    fun renameEntry(entry: VaultFileEntry, newName: String) {
        val session = VaultSessionManager.activeSession.value ?: return
        val base = _uiState.value.currentPath
        val trimmed = newName.trim()
        if (trimmed.isEmpty() || trimmed == entry.name) return

        viewModelScope.launch {
            setBusy(true, "กำลังเปลี่ยนชื่อ '${entry.name}' เป็น '$trimmed'...")
            runCatching {
                withContext(Dispatchers.IO) {
                    session.fileSystem.rename(entry.path, trimmed)
                }
            }.onSuccess {
                refreshUnlockedDirectory(base)
                _uiState.update {
                    it.copy(isBusy = false, statusBanner = "เปลี่ยนชื่อเป็น '$trimmed' สำเร็จ")
                }
            }.onFailure { err ->
                _uiState.update { it.copy(isBusy = false, errorMessage = "เปลี่ยนชื่อไม่สำเร็จ: ${err.message}") }
            }
        }
    }

    suspend fun inspectEntryDetails(entry: VaultFileEntry): VaultEntryDetails? {
        val session = VaultSessionManager.activeSession.value ?: return null
        return withContext(Dispatchers.IO) {
            val fsLabel = session.fileSystem.fsKind.label
            val mime = if (entry.isDirectory) {
                "inode/directory"
            } else {
                VaultExternalFileProvider.guessMimeType(entry.name)
            }
            val typeLabel = when {
                entry.isDirectory -> "โฟลเดอร์"
                MediaFileClassifier.isImage(entry.name) -> "รูปภาพ"
                MediaFileClassifier.isVideo(entry.name) -> "วิดีโอ"
                MediaFileClassifier.isPdf(entry.name) -> "เอกสาร PDF"
                else -> {
                    val ext = MediaFileClassifier.extensionOf(entry.name).uppercase()
                    if (ext.isNotEmpty()) "ไฟล์ .$ext" else "ไฟล์ทั่วไป"
                }
            }

            if (entry.isDirectory) {
                var files = 0
                var dirs = 0
                var totalBytes = 0L
                val visited = HashSet<String>()
                fun walk(dirPath: String) {
                    if (!visited.add(dirPath)) return
                    val children = runCatching { session.fileSystem.listDirectory(dirPath) }.getOrDefault(emptyList())
                    for (child in children) {
                        if (child.isDirectory) {
                            dirs++
                            walk(child.path)
                        } else {
                            files++
                            totalBytes += child.sizeBytes
                        }
                    }
                }
                walk(entry.path)
                return@withContext VaultEntryDetails(
                    entry = entry,
                    fsKindLabel = fsLabel,
                    mimeType = mime,
                    typeLabel = typeLabel,
                    folderFileCount = files,
                    folderDirCount = dirs,
                    folderTotalBytes = totalBytes
                )
            }

            var resolution: String? = null
            var videoDurMs: Long? = null
            var videoBitrate: Long? = null
            var exifDate: String? = null
            var exifModel: String? = null

            if (MediaFileClassifier.isImage(entry.name) && entry.sizeBytes in 1L..(40L * 1024L * 1024L)) {
                val bytes = runCatching { session.fileSystem.readFile(entry.path) }.getOrNull()
                if (bytes != null) {
                    try {
                        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                        var w = bounds.outWidth
                        var h = bounds.outHeight
                        runCatching {
                            val exif = android.media.ExifInterface(java.io.ByteArrayInputStream(bytes))
                            val orient = exif.getAttributeInt(
                                android.media.ExifInterface.TAG_ORIENTATION,
                                android.media.ExifInterface.ORIENTATION_NORMAL
                            )
                            if (orient == android.media.ExifInterface.ORIENTATION_ROTATE_90 ||
                                orient == android.media.ExifInterface.ORIENTATION_ROTATE_270
                            ) {
                                val tmp = w
                                w = h
                                h = tmp
                            }
                            exifDate = exif.getAttribute(android.media.ExifInterface.TAG_DATETIME_ORIGINAL)
                                ?: exif.getAttribute(android.media.ExifInterface.TAG_DATETIME)
                            val make = exif.getAttribute(android.media.ExifInterface.TAG_MAKE)?.trim().orEmpty()
                            val model = exif.getAttribute(android.media.ExifInterface.TAG_MODEL)?.trim().orEmpty()
                            exifModel = when {
                                model.isNotEmpty() && make.isNotEmpty() && !model.startsWith(make, ignoreCase = true) ->
                                    "$make $model"
                                model.isNotEmpty() -> model
                                make.isNotEmpty() -> make
                                else -> null
                            }
                        }
                        if (w > 0 && h > 0) {
                            resolution = "$w × $h px"
                        }
                    } finally {
                        SecureBytes.wipe(bytes)
                    }
                }
            } else if (MediaFileClassifier.isVideo(entry.name) && entry.sizeBytes > 0L) {
                runCatching {
                    session.fileSystem.openFileReader(entry.path).use { reader ->
                        val retriever = android.media.MediaMetadataRetriever()
                        try {
                            retriever.setDataSource(object : android.media.MediaDataSource() {
                                override fun getSize(): Long = reader.sizeBytes
                                override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int =
                                    reader.readAt(position, buffer, offset, size)
                                override fun close() = Unit
                            })
                            var w = retriever.extractMetadata(
                                android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH
                            )?.toIntOrNull() ?: 0
                            var h = retriever.extractMetadata(
                                android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT
                            )?.toIntOrNull() ?: 0
                            val rot = retriever.extractMetadata(
                                android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION
                            )?.toIntOrNull() ?: 0
                            if (rot == 90 || rot == 270) {
                                val tmp = w
                                w = h
                                h = tmp
                            }
                            if (w > 0 && h > 0) {
                                resolution = "$w × $h px"
                            }
                            videoDurMs = retriever.extractMetadata(
                                android.media.MediaMetadataRetriever.METADATA_KEY_DURATION
                            )?.toLongOrNull()?.takeIf { it > 0L }
                            videoBitrate = retriever.extractMetadata(
                                android.media.MediaMetadataRetriever.METADATA_KEY_BITRATE
                            )?.toLongOrNull()?.takeIf { it > 0L }
                        } finally {
                            runCatching { retriever.release() }
                        }
                    }
                }
            }

            VaultEntryDetails(
                entry = entry,
                fsKindLabel = fsLabel,
                mimeType = mime,
                typeLabel = typeLabel,
                mediaResolution = resolution,
                videoDurationMs = videoDurMs,
                videoBitrateBps = videoBitrate,
                exifDateTaken = exifDate,
                exifCameraModel = exifModel
            )
        }
    }

    suspend fun computeEntrySha256(entry: VaultFileEntry): String? {
        if (entry.isDirectory) return null
        val session = VaultSessionManager.activeSession.value ?: return null
        return withContext(Dispatchers.IO) {
            runCatching {
                val digest = MessageDigest.getInstance("SHA-256")
                val buf = ByteArray(64 * 1024)
                try {
                    session.fileSystem.openFileReader(entry.path).use { reader ->
                        var pos = 0L
                        while (pos < reader.sizeBytes) {
                            val n = reader.readAt(pos, buf, 0, buf.size)
                            if (n <= 0) break
                            digest.update(buf, 0, n)
                            pos += n.toLong()
                        }
                    }
                    digest.digest().joinToString("") { "%02x".format(it) }
                } finally {
                    SecureBytes.wipe(buf)
                }
            }.getOrNull()
        }
    }

    fun openEntryInMemory(entry: VaultFileEntry) {
        if (entry.isDirectory) {
            navigateToDirectory(entry.path)
            return
        }
        val session = VaultSessionManager.activeSession.value ?: return
        val cachedPhoto = if (MediaFileClassifier.isImage(entry.name)) {
            VaultThumbnailLoader.getCachedFullImage(entry)
        } else {
            null
        }
        if (cachedPhoto != null) {
            closeActivePreviewReader(_uiState.value.previewContent)
            _uiState.update {
                it.copy(isBusy = false, previewContent = InMemoryPreviewContent.ImagePreview(entry, cachedPhoto))
            }
            return
        }

        val switchingPhoto = _uiState.value.previewContent is InMemoryPreviewContent.ImagePreview &&
            MediaFileClassifier.isImage(entry.name)
        closeActivePreviewReader(_uiState.value.previewContent)

        viewModelScope.launch {
            if (!switchingPhoto) {
                setBusy(true, "กำลังเปิด '${entry.name}' ในแอป (Zero Temp File)...")
            }
            runCatching {
                withContext(Dispatchers.IO) {
                    when {
                        MediaFileClassifier.isVideo(entry.name) -> {
                            // Stream directly from VeraCrypt XTS sectors without temp file or loading whole video into RAM
                            val reader = session.fileSystem.openFileReader(entry.path)
                            InMemoryPreviewContent.VideoStream(entry, reader)
                        }
                        MediaFileClassifier.isPdf(entry.name) -> {
                            // Stream directly from VeraCrypt XTS sectors into PdfRenderer via seekable proxy FD
                            val reader = session.fileSystem.openFileReader(entry.path)
                            InMemoryPreviewContent.PdfStream(entry, reader)
                        }
                        MediaFileClassifier.isImage(entry.name) -> {
                            val bmp = VaultThumbnailLoader.loadFullImage(entry)
                                ?: throw IOException("ไม่สามารถถอดรหัสรูปภาพ '${entry.name}' ได้")
                            InMemoryPreviewContent.ImagePreview(entry, bmp)
                        }
                        else -> {
                            val bytes = session.fileSystem.readFile(entry.path)
                            val ext = MediaFileClassifier.extensionOf(entry.name)
                            if (ext in setOf("txt", "md", "json", "csv", "log", "xml", "yaml", "yml", "ini", "kt", "py") ||
                                (bytes.size <= 256 * 1024 && looksLikeUtf8Text(bytes))
                            ) {
                                InMemoryPreviewContent.TextDocument(
                                    entry = entry,
                                    text = String(bytes, Charsets.UTF_8)
                                )
                            } else {
                                val sha = MessageDigest.getInstance("SHA-256").digest(bytes)
                                    .joinToString("") { "%02x".format(it) }
                                val headHex = bytes.take(64).chunked(16).joinToString("\n") { line ->
                                    line.joinToString(" ") { "%02X".format(it) }
                                }
                                InMemoryPreviewContent.BinarySummary(entry, sha, headHex, bytes)
                            }
                        }
                    }
                }
            }.onSuccess { content ->
                _uiState.update { it.copy(isBusy = false, previewContent = content) }
            }.onFailure { err ->
                _uiState.update { it.copy(isBusy = false, errorMessage = err.message) }
            }
        }
    }

    fun closePreview() {
        closeActivePreviewReader(_uiState.value.previewContent)
        _uiState.update { it.copy(previewContent = null) }
    }

    /**
     * Opens an encrypted file in an external Android app (VLC, MX Player, Photos, PDF viewer, etc.)
     * using [VaultExternalFileProvider]'s seekable proxy FD — zero plaintext temp files on disk!
     */
    fun openEntryExternally(context: Context, entry: VaultFileEntry) {
        if (entry.isDirectory) return
        if (_uiState.value.previewContent is InMemoryPreviewContent.VideoStream) {
            closePreview()
        }
        val pair = VaultExternalFileProvider.createExternalUri(entry)
        if (pair == null) {
            _uiState.update { it.copy(errorMessage = "โวลุ่มถูกล็อกแล้ว ไม่สามารถเปิดไฟล์ภายนอกได้") }
            return
        }
        val (uri, mime) = pair
        val viewIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            clipData = ClipData.newRawUri(entry.name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(viewIntent, "เปิด '${entry.name}' ด้วยแอปอื่น").apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (context !is Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        try {
            context.startActivity(chooser)
        } catch (_: ActivityNotFoundException) {
            _uiState.update {
                it.copy(errorMessage = "ไม่พบแอปบนเครื่องที่รองรับไฟล์ชนิดนี้ (${entry.name})")
            }
        } catch (err: Throwable) {
            _uiState.update {
                it.copy(errorMessage = "ไม่สามารถเปิดไฟล์ด้วยแอปอื่นได้: ${err.message}")
            }
        }
    }

    fun requestExportEntry(entry: VaultFileEntry) {
        _uiState.update { it.copy(pendingExportEntry = entry) }
    }

    fun completeExportEntry(targetUri: Uri?) {
        val entry = _uiState.value.pendingExportEntry
        _uiState.update { it.copy(pendingExportEntry = null) }
        if (targetUri == null || entry == null) return

        val session = VaultSessionManager.activeSession.value ?: return
        val ctx = getApplication<Application>()
        viewModelScope.launch {
            setBusy(true, "กำลังส่งออก '${entry.name}'...")
            runCatching {
                withContext(Dispatchers.IO) {
                    session.fileSystem.openFileReader(entry.path).use { reader ->
                        ctx.contentResolver.openOutputStream(targetUri, "wt")?.use { out ->
                            val buf = ByteArray(64 * 1024)
                            var pos = 0L
                            while (pos < reader.sizeBytes) {
                                val read = reader.readAt(pos, buf, 0, buf.size)
                                if (read <= 0) break
                                out.write(buf, 0, read)
                                pos += read.toLong()
                            }
                            out.flush()
                            SecureBytes.wipe(buf)
                        } ?: throw IOException("ไม่สามารถเขียนไฟล์ปลายทางได้")
                    }
                }
            }.onSuccess {
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        statusBanner = "ส่งออก '${entry.name}' สำเร็จ",
                        postExportDeletePromptPaths = listOf(entry.path),
                        postExportSummary = "ส่งออก '${entry.name}' สำเร็จแล้ว"
                    )
                }
            }.onFailure { err ->
                _uiState.update { it.copy(isBusy = false, errorMessage = err.message) }
            }
        }
    }

    // ==================== Multi-Select & Batch Operations ====================

    fun startSelection(path: String) {
        _uiState.update { it.copy(selectedPaths = it.selectedPaths + path) }
    }

    fun toggleEntrySelection(path: String) {
        _uiState.update { state ->
            val updated = if (path in state.selectedPaths) {
                state.selectedPaths - path
            } else {
                state.selectedPaths + path
            }
            state.copy(selectedPaths = updated)
        }
    }

    fun selectAllVisible(paths: List<String>) {
        _uiState.update { state ->
            val allSelected = paths.isNotEmpty() && paths.all { it in state.selectedPaths }
            state.copy(selectedPaths = if (allSelected) emptySet() else paths.toSet())
        }
    }

    fun clearSelection() {
        _uiState.update { it.copy(selectedPaths = emptySet()) }
    }

    fun requestBatchExport(pathsOverride: List<String>? = null) {
        val paths = pathsOverride ?: _uiState.value.selectedPaths.toList()
        if (paths.isEmpty()) return
        _uiState.update { it.copy(pendingBatchExportPaths = paths) }
    }

    /**
     * Direct Scoped Storage export to `Downloads` or `Downloads/<subFolder>` on Android 10+ (API 29+).
     * Completely bypasses Android 11+'s `OpenDocumentTree` restriction that blocks picking Root or Downloads!
     */
    fun exportSelectedToDownloads(subFolder: String? = "VeraPocket") {
        val paths = _uiState.value.selectedPaths.toList()
        if (paths.isEmpty()) return
        val entriesByPath = _uiState.value.directoryEntries.associateBy { it.path }
        val selectedEntries = paths.mapNotNull { entriesByPath[it] }
        exportEntriesToDownloads(selectedEntries, subFolder)
    }

    fun exportEntriesToDownloads(
        entries: List<VaultFileEntry>,
        subFolder: String? = "VeraPocket"
    ) {
        if (entries.isEmpty()) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            val baseDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            val targetDir = if (subFolder.isNullOrBlank()) baseDir else File(baseDir, subFolder)
            exportEntriesToLocalFolder(entries, targetDir.absolutePath)
            return
        }
        val session = VaultSessionManager.activeSession.value ?: return
        val ctx = getApplication<Application>()

        val baseRelDir = if (subFolder.isNullOrBlank()) {
            Environment.DIRECTORY_DOWNLOADS
        } else {
            "${Environment.DIRECTORY_DOWNLOADS}/$subFolder"
        }

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isBusy = true,
                    busyMessage = "กำลังเตรียมส่งออกไปที่ $baseRelDir...",
                    createProgress = 0.02f,
                    errorMessage = null
                )
            }

            runCatching {
                withContext(Dispatchers.IO) {
                    data class ExportTask(
                        val vaultPath: String,
                        val relativeSegments: List<String>,
                        val fileName: String,
                        val lastModifiedEpochMs: Long
                    )
                    val fileTasks = ArrayList<ExportTask>()

                    fun collect(entry: VaultFileEntry, parentSegments: List<String>) {
                        if (entry.isDirectory) {
                            val dirSegments = parentSegments + entry.name
                            val children = session.fileSystem.listDirectory(entry.path)
                            for (child in children) {
                                collect(child, dirSegments)
                            }
                        } else {
                            fileTasks.add(ExportTask(entry.path, parentSegments, entry.name, entry.lastModifiedEpochMs))
                        }
                    }

                    for (entry in entries) {
                        collect(entry, emptyList())
                    }

                    if (fileTasks.isEmpty()) {
                        throw IOException("ไม่พบไฟล์ภายในรายการที่เลือก (โฟลเดอร์ว่าง)")
                    }

                    val resolver = ctx.contentResolver
                    val total = fileTasks.size
                    val buf = ByteArray(64 * 1024)
                    try {
                        for ((idx, task) in fileTasks.withIndex()) {
                            _uiState.update {
                                it.copy(
                                    busyMessage = "กำลังส่งออก (${idx + 1}/$total): ${task.fileName}",
                                    createProgress = idx.toFloat() / total.toFloat()
                                )
                            }
                            val relPath = if (task.relativeSegments.isEmpty()) {
                                baseRelDir
                            } else {
                                "$baseRelDir/${task.relativeSegments.joinToString("/")}"
                            }
                            val mime = VaultExternalFileProvider.exportSafeMimeType(task.fileName)
                            val values = ContentValues().apply {
                                put(MediaStore.MediaColumns.DISPLAY_NAME, task.fileName)
                                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                                put(MediaStore.MediaColumns.RELATIVE_PATH, relPath)
                                put(MediaStore.MediaColumns.IS_PENDING, 1)
                            }
                            val itemUri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                                ?: throw IOException("ไม่สามารถสร้างไฟล์ '${task.fileName}' ใน $relPath ได้")

                            try {
                                session.fileSystem.openFileReader(task.vaultPath).use { reader ->
                                    resolver.openOutputStream(itemUri, "w")?.use { out ->
                                        var pos = 0L
                                        while (pos < reader.sizeBytes) {
                                            val read = reader.readAt(pos, buf, 0, buf.size)
                                            if (read <= 0) break
                                            out.write(buf, 0, read)
                                            pos += read.toLong()
                                        }
                                        out.flush()
                                    } ?: throw IOException("ไม่สามารถเปิดสตรีมเขียน '${task.fileName}' ได้")
                                }
                                val doneValues = ContentValues().apply {
                                    put(MediaStore.MediaColumns.IS_PENDING, 0)
                                    if (task.lastModifiedEpochMs > 0L) {
                                        put(MediaStore.MediaColumns.DATE_MODIFIED, task.lastModifiedEpochMs / 1000L)
                                    }
                                }
                                resolver.update(itemUri, doneValues, null, null)
                                if (task.lastModifiedEpochMs > 0L) {
                                    runCatching {
                                        @Suppress("DEPRECATION")
                                        resolver.query(
                                            itemUri,
                                            arrayOf(MediaStore.MediaColumns.DATA),
                                            null,
                                            null,
                                            null
                                        )?.use { c ->
                                            if (c.moveToFirst()) {
                                                val path = c.getString(0)
                                                if (!path.isNullOrBlank()) {
                                                    File(path).setLastModified(task.lastModifiedEpochMs)
                                                }
                                            }
                                        }
                                    }
                                }
                            } catch (writeErr: Throwable) {
                                runCatching { resolver.delete(itemUri, null, null) }
                                throw writeErr
                            }

                            _uiState.update {
                                it.copy(createProgress = (idx + 1).toFloat() / total.toFloat())
                            }
                        }
                    } finally {
                        SecureBytes.wipe(buf)
                    }
                    fileTasks.size
                }
            }.onSuccess { fileCount ->
                val msg = if (fileCount == 1 && entries.size == 1 && !entries[0].isDirectory) {
                    "ส่งออก '${entries[0].name}' ไปยัง $baseRelDir สำเร็จ"
                } else {
                    "ส่งออกสำเร็จ $fileCount ไฟล์ไปยังโฟลเดอร์ $baseRelDir แล้ว"
                }
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        createProgress = null,
                        selectedPaths = emptySet(),
                        statusBanner = msg,
                        postExportDeletePromptPaths = entries.map { e -> e.path },
                        postExportSummary = msg
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        createProgress = null,
                        errorMessage = "ส่งออกไม่สำเร็จ: ${err.message}"
                    )
                }
            }
        }
    }

    /**
     * Direct export to any local folder chosen via VeraPocket's built-in InAppFolderPickerOverlay.
     * Preserves 100% exact original filenames & extensions, works on Root/Downloads/any subfolder,
     * and notifies Android MediaScanner immediately so photos/videos appear in Gallery.
     */
    fun exportEntriesToLocalFolder(
        entries: List<VaultFileEntry>,
        targetDirPath: String
    ) {
        if (entries.isEmpty()) return
        val session = VaultSessionManager.activeSession.value ?: return
        val ctx = getApplication<Application>()

        val rootStorage = Environment.getExternalStorageDirectory().absolutePath
        val prettyDest = targetDirPath.removePrefix(rootStorage).trim('/').let {
            if (it.isEmpty()) "หน่วยความจำ (/)" else it
        }

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isBusy = true,
                    busyMessage = "กำลังเตรียมส่งออกไปที่ $prettyDest...",
                    createProgress = 0.02f,
                    errorMessage = null
                )
            }

            runCatching {
                withContext(Dispatchers.IO) {
                    val targetRoot = File(targetDirPath)
                    if (!targetRoot.exists() && !targetRoot.mkdirs()) {
                        throw IOException("ไม่สามารถสร้างโฟลเดอร์ปลายทาง '$prettyDest' ได้")
                    }
                    if (!targetRoot.isDirectory || !targetRoot.canWrite()) {
                        throw IOException("ไม่มีสิทธิ์เขียนลงโฟลเดอร์ '$prettyDest'")
                    }

                    data class ExportTask(
                        val vaultPath: String,
                        val relativeSegments: List<String>,
                        val fileName: String,
                        val lastModifiedEpochMs: Long
                    )
                    val fileTasks = ArrayList<ExportTask>()
                    val emptyDirs = ArrayList<List<String>>()

                    fun collect(entry: VaultFileEntry, parentSegments: List<String>) {
                        if (entry.isDirectory) {
                            val dirSegments = parentSegments + entry.name
                            val children = session.fileSystem.listDirectory(entry.path)
                            if (children.isEmpty()) {
                                emptyDirs.add(dirSegments)
                            } else {
                                for (child in children) {
                                    collect(child, dirSegments)
                                }
                            }
                        } else {
                            fileTasks.add(ExportTask(entry.path, parentSegments, entry.name, entry.lastModifiedEpochMs))
                        }
                    }

                    for (entry in entries) {
                        collect(entry, emptyList())
                    }

                    for (emptyDir in emptyDirs) {
                        val dir = emptyDir.fold(targetRoot) { acc, seg -> File(acc, seg) }
                        if (!dir.exists() && !dir.mkdirs()) {
                            throw IOException("ไม่สามารถสร้างโฟลเดอร์ '${dir.name}' ได้")
                        }
                    }

                    fun resolveUniqueDestination(parent: File, originalName: String): File {
                        val direct = File(parent, originalName)
                        if (!direct.exists()) return direct
                        val dotIdx = originalName.lastIndexOf('.')
                        val stem = if (dotIdx > 0) originalName.substring(0, dotIdx) else originalName
                        val ext = if (dotIdx > 0) originalName.substring(dotIdx) else ""
                        var n = 1
                        while (true) {
                            val candidate = File(parent, "$stem ($n)$ext")
                            if (!candidate.exists()) return candidate
                            n++
                        }
                    }

                    val total = fileTasks.size.coerceAtLeast(1)
                    val buf = ByteArray(64 * 1024)
                    val exportedPaths = ArrayList<String>(fileTasks.size)
                    try {
                        for ((idx, task) in fileTasks.withIndex()) {
                            _uiState.update {
                                it.copy(
                                    busyMessage = "กำลังส่งออก (${idx + 1}/${fileTasks.size}): ${task.fileName}",
                                    createProgress = idx.toFloat() / total.toFloat()
                                )
                            }
                            val destParent = task.relativeSegments.fold(targetRoot) { acc, seg -> File(acc, seg) }
                            if (!destParent.exists() && !destParent.mkdirs()) {
                                throw IOException("ไม่สามารถสร้างโฟลเดอร์ '${destParent.name}' ได้")
                            }
                            val destFile = resolveUniqueDestination(destParent, task.fileName)
                            try {
                                session.fileSystem.openFileReader(task.vaultPath).use { reader ->
                                    FileOutputStream(destFile).use { out ->
                                        var pos = 0L
                                        while (pos < reader.sizeBytes) {
                                            val read = reader.readAt(pos, buf, 0, buf.size)
                                            if (read <= 0) break
                                            out.write(buf, 0, read)
                                            pos += read.toLong()
                                        }
                                        out.flush()
                                    }
                                }
                                if (task.lastModifiedEpochMs > 0L) {
                                    runCatching { destFile.setLastModified(task.lastModifiedEpochMs) }
                                }
                                exportedPaths.add(destFile.absolutePath)
                            } catch (writeErr: Throwable) {
                                runCatching { destFile.delete() }
                                throw writeErr
                            }
                            _uiState.update {
                                it.copy(createProgress = (idx + 1).toFloat() / total.toFloat())
                            }
                        }
                    } finally {
                        SecureBytes.wipe(buf)
                    }

                    if (exportedPaths.isNotEmpty()) {
                        runCatching {
                            MediaScannerConnection.scanFile(ctx, exportedPaths.toTypedArray(), null, null)
                        }
                    }
                    fileTasks.size to emptyDirs.size
                }
            }.onSuccess { (fileCount, emptyDirCount) ->
                val msg = when {
                    fileCount == 1 && entries.size == 1 && !entries[0].isDirectory ->
                        "ส่งออก '${entries[0].name}' ไปยัง $prettyDest สำเร็จ"
                    fileCount > 0 ->
                        "ส่งออกสำเร็จทั้งหมด $fileCount ไฟล์ไปยัง $prettyDest แล้ว"
                    else ->
                        "ส่งออกโฟลเดอร์สำเร็จ ($emptyDirCount โฟลเดอร์) ไปยัง $prettyDest"
                }
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        createProgress = null,
                        selectedPaths = emptySet(),
                        statusBanner = msg,
                        postExportDeletePromptPaths = entries.map { e -> e.path },
                        postExportSummary = msg
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        createProgress = null,
                        errorMessage = "ส่งออกไม่สำเร็จ: ${err.message}"
                    )
                }
            }
        }
    }

    fun completeBatchExport(treeUri: Uri?) {
        val paths = _uiState.value.pendingBatchExportPaths
        _uiState.update { it.copy(pendingBatchExportPaths = emptyList()) }
        if (treeUri == null || paths.isEmpty()) return

        val session = VaultSessionManager.activeSession.value ?: return
        val ctx = getApplication<Application>()
        val entriesByPath = _uiState.value.directoryEntries.associateBy { it.path }
        val selectedEntries = paths.mapNotNull { entriesByPath[it] }
        if (selectedEntries.isEmpty()) return

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isBusy = true,
                    busyMessage = "กำลังเตรียมส่งออก ${selectedEntries.size} รายการ...",
                    createProgress = 0.02f,
                    errorMessage = null
                )
            }

            runCatching {
                withContext(Dispatchers.IO) {
                    val rootDoc = DocumentFile.fromTreeUri(ctx, treeUri)
                        ?: throw IOException("ไม่สามารถเข้าถึงโฟลเดอร์ปลายทางที่เลือกได้")
                    if (!rootDoc.canWrite()) {
                        throw IOException("ไม่มีสิทธิ์เขียนลงโฟลเดอร์ปลายทางที่เลือก")
                    }

                    // Flatten files and subdirectories to export with accurate progress
                    data class ExportTask(val vaultPath: String, val relativeSegments: List<String>, val fileName: String)
                    val fileTasks = ArrayList<ExportTask>()
                    val emptyDirs = ArrayList<List<String>>()

                    fun collect(entry: VaultFileEntry, parentSegments: List<String>) {
                        if (entry.isDirectory) {
                            val dirSegments = parentSegments + entry.name
                            val children = session.fileSystem.listDirectory(entry.path)
                            if (children.isEmpty()) {
                                emptyDirs.add(dirSegments)
                            } else {
                                for (child in children) {
                                    collect(child, dirSegments)
                                }
                            }
                        } else {
                            fileTasks.add(ExportTask(entry.path, parentSegments, entry.name))
                        }
                    }

                    for (entry in selectedEntries) {
                        collect(entry, emptyList())
                    }

                    fun ensureSubdir(base: DocumentFile, segments: List<String>): DocumentFile {
                        var cur = base
                        for (seg in segments) {
                            val existing = cur.findFile(seg)?.takeIf { it.isDirectory }
                            cur = existing ?: cur.createDirectory(seg)
                                ?: throw IOException("ไม่สามารถสร้างโฟลเดอร์ '$seg' ในปลายทางได้")
                        }
                        return cur
                    }

                    for (emptyDir in emptyDirs) {
                        ensureSubdir(rootDoc, emptyDir)
                    }

                    val total = fileTasks.size.coerceAtLeast(1)
                    val buf = ByteArray(64 * 1024)
                    try {
                        for ((idx, task) in fileTasks.withIndex()) {
                            _uiState.update {
                                it.copy(
                                    busyMessage = "กำลังส่งออก (${idx + 1}/${fileTasks.size}): ${task.fileName}",
                                    createProgress = idx.toFloat() / total.toFloat()
                                )
                            }
                            val targetParent = ensureSubdir(rootDoc, task.relativeSegments)
                            val mime = VaultExternalFileProvider.exportSafeMimeType(task.fileName)
                            val created = targetParent.createFile(mime, task.fileName)
                                ?: throw IOException("ไม่สามารถสร้างไฟล์ '${task.fileName}' ในปลายทางได้")

                            session.fileSystem.openFileReader(task.vaultPath).use { reader ->
                                ctx.contentResolver.openOutputStream(created.uri, "wt")?.use { out ->
                                    var pos = 0L
                                    while (pos < reader.sizeBytes) {
                                        val read = reader.readAt(pos, buf, 0, buf.size)
                                        if (read <= 0) break
                                        out.write(buf, 0, read)
                                        pos += read.toLong()
                                    }
                                    out.flush()
                                } ?: throw IOException("ไม่สามารถเปิดสตรีมเขียน '${task.fileName}' ได้")
                            }
                            _uiState.update {
                                it.copy(createProgress = (idx + 1).toFloat() / total.toFloat())
                            }
                        }
                    } finally {
                        SecureBytes.wipe(buf)
                    }
                    fileTasks.size to emptyDirs.size
                }
            }.onSuccess { (fileCount, emptyDirCount) ->
                val msg = if (fileCount > 0) {
                    "ส่งออกสำเร็จทั้งหมด $fileCount ไฟล์ไปยังโฟลเดอร์ที่เลือกแล้ว"
                } else {
                    "ส่งออกโฟลเดอร์สำเร็จ ($emptyDirCount โฟลเดอร์)"
                }
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        createProgress = null,
                        selectedPaths = emptySet(),
                        statusBanner = msg,
                        postExportDeletePromptPaths = selectedEntries.map { e -> e.path },
                        postExportSummary = msg
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        createProgress = null,
                        errorMessage = "ส่งออกไม่สำเร็จ: ${err.message}"
                    )
                }
            }
        }
    }

    fun dismissPostExportDeletePrompt() {
        _uiState.update {
            it.copy(postExportDeletePromptPaths = emptyList(), postExportSummary = "")
        }
    }

    fun confirmDeleteAfterExport() {
        val paths = _uiState.value.postExportDeletePromptPaths
        _uiState.update {
            it.copy(postExportDeletePromptPaths = emptyList(), postExportSummary = "")
        }
        if (paths.isEmpty()) return
        val session = VaultSessionManager.activeSession.value ?: return
        val base = _uiState.value.currentPath
        closePreview()

        viewModelScope.launch {
            val total = paths.size
            _uiState.update {
                it.copy(
                    isBusy = true,
                    busyMessage = "กำลังลบไฟล์ต้นฉบับในตู้ (1/$total)...",
                    createProgress = 0.02f,
                    errorMessage = null
                )
            }
            runCatching {
                withContext(Dispatchers.IO) {
                    val wasReadOnly = session.volume.getShieldStatus().isReadOnlyShieldActive
                    if (wasReadOnly) {
                        session.volume.setReadOnlyShield(false)
                    }
                    try {
                        var deleted = 0
                        for ((idx, path) in paths.withIndex()) {
                            val name = path.substringAfterLast('/')
                            _uiState.update {
                                it.copy(
                                    busyMessage = "กำลังลบไฟล์ต้นฉบับ (${idx + 1}/$total): $name",
                                    createProgress = idx.toFloat() / total.toFloat()
                                )
                            }
                            session.fileSystem.deleteRecursive(path)
                            deleted++
                            _uiState.update {
                                it.copy(createProgress = (idx + 1).toFloat() / total.toFloat())
                            }
                        }
                        deleted
                    } finally {
                        if (wasReadOnly) {
                            runCatching { session.volume.setReadOnlyShield(true) }
                        }
                    }
                }
            }.onSuccess { count ->
                refreshUnlockedDirectory(base)
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        createProgress = null,
                        statusBanner = "ส่งออกและลบไฟล์ต้นฉบับในตู้แล้ว ($count รายการ)"
                    )
                }
            }.onFailure { err ->
                refreshUnlockedDirectory(base)
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        createProgress = null,
                        errorMessage = "ส่งออกแล้ว แต่ลบไฟล์ในตู้ไม่สำเร็จ: ${err.message}"
                    )
                }
            }
        }
    }

    fun deleteSelectedEntries() {
        val session = VaultSessionManager.activeSession.value ?: return
        val base = _uiState.value.currentPath
        val paths = _uiState.value.selectedPaths.toList()
        if (paths.isEmpty()) return

        viewModelScope.launch {
            val total = paths.size
            _uiState.update {
                it.copy(
                    isBusy = true,
                    busyMessage = "กำลังลบ (1/$total)...",
                    createProgress = 0.02f,
                    errorMessage = null
                )
            }
            runCatching {
                withContext(Dispatchers.IO) {
                    var deleted = 0
                    for ((idx, path) in paths.withIndex()) {
                        val name = path.substringAfterLast('/')
                        _uiState.update {
                            it.copy(
                                busyMessage = "กำลังลบ (${idx + 1}/$total): $name",
                                createProgress = idx.toFloat() / total.toFloat()
                            )
                        }
                        session.fileSystem.deleteRecursive(path)
                        deleted++
                        _uiState.update {
                            it.copy(createProgress = (idx + 1).toFloat() / total.toFloat())
                        }
                    }
                    deleted
                }
            }.onSuccess { count ->
                refreshUnlockedDirectory(base)
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        createProgress = null,
                        selectedPaths = emptySet(),
                        statusBanner = "ลบสำเร็จ $count รายการ"
                    )
                }
            }.onFailure { err ->
                refreshUnlockedDirectory(base)
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        createProgress = null,
                        selectedPaths = emptySet(),
                        errorMessage = "ลบไม่สมบูรณ์: ${err.message}"
                    )
                }
            }
        }
    }

    suspend fun listSubdirectoriesForPicker(dirPath: String): List<VaultFileEntry> {
        val session = VaultSessionManager.activeSession.value ?: return emptyList()
        return withContext(Dispatchers.IO) {
            runCatching {
                session.fileSystem.listDirectory(dirPath).filter { it.isDirectory }
            }.getOrDefault(emptyList())
        }
    }

    suspend fun searchEntriesInVault(query: String): List<VaultFileEntry> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()
        val session = VaultSessionManager.activeSession.value ?: return emptyList()
        return withContext(Dispatchers.IO) {
            val matches = ArrayList<VaultFileEntry>()
            val visited = HashSet<String>()
            fun walk(dirPath: String) {
                if (!visited.add(dirPath)) return
                val entries = runCatching { session.fileSystem.listDirectory(dirPath) }.getOrDefault(emptyList())
                for (entry in entries) {
                    if (entry.name.contains(trimmed, ignoreCase = true)) {
                        matches.add(entry)
                    }
                    if (entry.isDirectory) {
                        walk(entry.path)
                    }
                }
            }
            walk("/")
            matches.sortedWith(compareByDescending<VaultFileEntry> { it.isDirectory }.thenBy { it.name.lowercase() })
        }
    }

    suspend fun createFolderInPicker(parentPath: String, folderName: String): Result<String> {
        val session = VaultSessionManager.activeSession.value
            ?: return Result.failure(IOException("โวลุ่มถูกล็อกแล้ว"))
        val cleanName = folderName.trim()
        val newPath = if (parentPath == "/") "/$cleanName" else "$parentPath/$cleanName"
        return withContext(Dispatchers.IO) {
            runCatching {
                session.fileSystem.createDirectory(newPath)
                newPath
            }
        }
    }

    fun moveSelectedEntries(targetDirPath: String) {
        val session = VaultSessionManager.activeSession.value ?: return
        val base = _uiState.value.currentPath
        val paths = _uiState.value.selectedPaths.toList()
        if (paths.isEmpty()) return

        viewModelScope.launch {
            val total = paths.size
            _uiState.update {
                it.copy(
                    isBusy = true,
                    busyMessage = "กำลังย้าย (1/$total)...",
                    createProgress = 0.02f,
                    errorMessage = null
                )
            }
            runCatching {
                withContext(Dispatchers.IO) {
                    var moved = 0
                    for ((idx, path) in paths.withIndex()) {
                        val name = path.substringAfterLast('/')
                        _uiState.update {
                            it.copy(
                                busyMessage = "กำลังย้าย (${idx + 1}/$total): $name",
                                createProgress = idx.toFloat() / total.toFloat()
                            )
                        }
                        session.fileSystem.move(path, targetDirPath)
                        moved++
                        _uiState.update {
                            it.copy(createProgress = (idx + 1).toFloat() / total.toFloat())
                        }
                    }
                    moved
                }
            }.onSuccess { count ->
                refreshUnlockedDirectory(base)
                val destLabel = if (targetDirPath == "/") "Root (/)" else targetDirPath
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        createProgress = null,
                        selectedPaths = emptySet(),
                        statusBanner = "ย้าย $count รายการไปยัง '$destLabel' สำเร็จ"
                    )
                }
            }.onFailure { err ->
                refreshUnlockedDirectory(base)
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        createProgress = null,
                        selectedPaths = emptySet(),
                        errorMessage = "ย้ายไม่สมบูรณ์: ${err.message}"
                    )
                }
            }
        }
    }

    fun openHealthInspector() {
        val session = VaultSessionManager.activeSession.value ?: return
        viewModelScope.launch {
            setBusy(true, "กำลังสแกนตาราง FAT1/FAT2 และตรวจสอบสุขภาพคอนเทนเนอร์...")
            runCatching {
                withContext(Dispatchers.IO) {
                    session.volume.getShieldStatus() to session.fileSystem.inspectIntegrity()
                }
            }.onSuccess { (shield, report) ->
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        shieldStatus = shield,
                        healthReport = report,
                        showHealthDialog = true
                    )
                }
            }.onFailure { err ->
                _uiState.update { it.copy(isBusy = false, errorMessage = err.message) }
            }
        }
    }

    fun closeHealthInspector() {
        _uiState.update { it.copy(showHealthDialog = false) }
    }

    fun rollbackActiveVolumeJournal() {
        val session = VaultSessionManager.activeSession.value ?: return
        viewModelScope.launch {
            setBusy(true, "กำลัง Rollback ธุรกรรมที่ค้างอยู่...")
            runCatching {
                withContext(Dispatchers.IO) {
                    val count = session.volume.rollbackInterruptedJournal()
                    count to session.fileSystem.inspectIntegrity()
                }
            }.onSuccess { (count, report) ->
                refreshUnlockedDirectory(_uiState.value.currentPath)
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        healthReport = report,
                        shieldStatus = session.volume.getShieldStatus(),
                        statusBanner = "Rollback สำเร็จ ($count เซกเตอร์กลับสู่สถานะปลอดภัย)"
                    )
                }
            }.onFailure { err ->
                _uiState.update { it.copy(isBusy = false, errorMessage = err.message) }
            }
        }
    }

    fun syncMirrorFatTables() {
        val session = VaultSessionManager.activeSession.value ?: return
        viewModelScope.launch {
            setBusy(true, "กำลังซิงก์ตารางสำรอง FAT2 ให้ตรงกับ FAT1...")
            runCatching {
                withContext(Dispatchers.IO) {
                    session.fileSystem.syncFatMirrors()
                    session.fileSystem.inspectIntegrity()
                }
            }.onSuccess { report ->
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        healthReport = report,
                        statusBanner = "ซ่อมแซมตารางสำรอง FAT1 == FAT2 เรียบร้อยแล้ว"
                    )
                }
            }.onFailure { err ->
                _uiState.update { it.copy(isBusy = false, errorMessage = err.message) }
            }
        }
    }

    fun repairHeadersWithPassword(passwordChars: CharArray) {
        val session = VaultSessionManager.activeSession.value ?: return
        viewModelScope.launch {
            setBusy(true, "กำลังสร้าง Salt ใหม่และซ่อมแซมทั้ง Primary & Backup Header...")
            runCatching {
                withContext(Dispatchers.IO) {
                    session.volume.repairBothVolumeHeaders(passwordChars)
                    session.volume.getShieldStatus()
                }
            }.also {
                SecureBytes.wipe(passwordChars)
            }.onSuccess { updatedShield ->
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        shieldStatus = updatedShield,
                        statusBanner = "ซ่อมแซม Primary & Embedded Backup Header สมบูรณ์แล้ว"
                    )
                }
            }.onFailure { err ->
                _uiState.update { it.copy(isBusy = false, errorMessage = err.message) }
            }
        }
    }

    fun exportHeaderBackup(targetUri: Uri, passwordChars: CharArray) {
        val session = VaultSessionManager.activeSession.value ?: return
        val ctx = getApplication<Application>()
        viewModelScope.launch {
            setBusy(true, "กำลังสร้างไฟล์สำรอง Header (.vcbak 128 KB)...")
            runCatching {
                withContext(Dispatchers.IO) {
                    val backupBytes = session.volume.exportExternalHeaderBackup(passwordChars)
                    ctx.contentResolver.openOutputStream(targetUri, "wt")?.use { out ->
                        out.write(backupBytes)
                        out.flush()
                    } ?: throw IOException("ไม่สามารถเขียนไฟล์สำรอง Header ได้")
                }
            }.also {
                SecureBytes.wipe(passwordChars)
            }.onSuccess {
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        statusBanner = "สำรอง Volume Header (128 KB .vcbak) สำเร็จ"
                    )
                }
            }.onFailure { err ->
                _uiState.update { it.copy(isBusy = false, errorMessage = err.message) }
            }
        }
    }

    private fun refreshUnlockedDirectory(path: String) {
        val session = VaultSessionManager.activeSession.value ?: return
        viewModelScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val items = session.fileSystem.listDirectory(path)
                    val shield = session.volume.getShieldStatus()
                    items to shield
                }
            }.onSuccess { (items, shield) ->
                val validPaths = items.mapTo(HashSet()) { it.path }
                _uiState.update { state ->
                    val nextSelected = if (state.currentPath == path) {
                        state.selectedPaths.filterTo(HashSet()) { it in validPaths }
                    } else {
                        emptySet()
                    }
                    state.copy(
                        isVaultUnlocked = true,
                        activeVaultName = session.displayName,
                        currentPath = path,
                        directoryEntries = items,
                        shieldStatus = shield,
                        selectedPaths = nextSelected
                    )
                }
            }.onFailure { err ->
                _uiState.update { it.copy(errorMessage = err.message) }
            }
        }
    }

    private fun setBusy(busy: Boolean, message: String = "") {
        _uiState.update { it.copy(isBusy = busy, busyMessage = message, errorMessage = null) }
    }

    private fun persistSafPermission(uri: Uri) {
        val resolver = getApplication<Application>().contentResolver
        runCatching {
            resolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        }.onFailure {
            runCatching {
                resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
    }

    private fun resolveDisplayName(uri: Uri): String {
        return resolveDisplayNameOrNull(uri)?.ifBlank { "vault.hc" } ?: "vault.hc"
    }

    private fun resolveDisplayNameOrNull(uri: Uri): String? {
        val ctx = getApplication<Application>()
        val resolver = ctx.contentResolver
        var candidate: String? = null

        // 1. Standard OpenableColumns.DISPLAY_NAME query
        runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) {
                            candidate = cursor.getString(idx)?.takeIf { it.isNotBlank() }
                        }
                    }
                }
        }

        // 2. Fallback to DocumentFile display name
        if (candidate.isNullOrBlank()) {
            candidate = runCatching { DocumentFile.fromSingleUri(ctx, uri)?.name }
                .getOrNull()
                ?.takeIf { it.isNotBlank() }
        }

        // 3. If the provider returned a redacted numeric Media ID (e.g. "1000338827.jpg") or doc ID
        //    (e.g. "image:1000338827"), try resolving the real original DISPLAY_NAME from MediaStore
        if (candidate.isNullOrBlank() || looksLikeNumericMediaId(candidate!!)) {
            val mediaUri = resolveMediaStoreUriForNameLookup(ctx, uri)
            if (mediaUri != null) {
                val realMediaName = runCatching {
                    resolver.query(mediaUri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)
                        ?.use { cursor ->
                            if (cursor.moveToFirst()) {
                                val idx = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                                if (idx >= 0) cursor.getString(idx)?.takeIf { it.isNotBlank() } else null
                            } else {
                                null
                            }
                        }
                }.getOrNull()
                if (!realMediaName.isNullOrBlank() && !looksLikeNumericMediaId(realMediaName)) {
                    return realMediaName
                }
            }
        }

        if (!candidate.isNullOrBlank()) {
            return candidate
        }

        // 4. Last-resort fallback from URI path segment (stripping SAF prefixes like "primary:DCIM/...")
        return uri.lastPathSegment
            ?.substringAfterLast('/')
            ?.substringAfterLast(':')
            ?.takeIf { it.isNotBlank() }
    }

    private fun looksLikeNumericMediaId(name: String): Boolean {
        val trimmed = name.trim()
        if (trimmed.contains(':') && trimmed.substringAfter(':').all { it.isDigit() }) return true
        val stem = if (trimmed.contains('.')) trimmed.substringBeforeLast('.') else trimmed
        return stem.length >= 6 && stem.all { it.isDigit() }
    }

    private fun resolveMediaStoreUriForNameLookup(context: Context, uri: Uri): Uri? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val mapped = runCatching { MediaStore.getMediaUri(context, uri) }.getOrNull()
            if (mapped != null) return mapped
        }
        if (uri.authority == "com.android.providers.media.documents" && DocumentsContract.isDocumentUri(context, uri)) {
            val docId = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull().orEmpty()
            val parts = docId.split(':', limit = 2)
            if (parts.size == 2) {
                val id = parts[1].toLongOrNull()
                if (id != null) {
                    val collection = when (parts[0]) {
                        "image" -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                        "video" -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                        "audio" -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                        else -> MediaStore.Files.getContentUri("external")
                    }
                    return ContentUris.withAppendedId(collection, id)
                }
            }
        }
        return null
    }

    private fun notifyDocumentsProviderRootsChanged() {
        val ctx = getApplication<Application>()
        runCatching {
            ctx.contentResolver.notifyChange(
                DocumentsContract.buildRootsUri(VeraPocketDocumentsProvider.AUTHORITY),
                null
            )
        }
    }

    private fun resolveMediaSafeFileName(uri: Uri, index: Int): String {
        val rawName = resolveDisplayNameOrNull(uri)
            ?.replace(Regex("[/\\\\:*?\"<>|\\p{Cntrl}]"), "_")
            ?.trim()
            ?.trimEnd('.')
            .orEmpty()
        if (rawName.isNotBlank()) {
            val dotIdx = rawName.lastIndexOf('.')
            if (dotIdx > 0 && dotIdx < rawName.length - 1) {
                val ext = rawName.substring(dotIdx + 1)
                if (ext.length in 1..12 && ext.all { it.isLetterOrDigit() }) {
                    return rawName
                }
            }
        }
        val mime = getApplication<Application>().contentResolver.getType(uri)
        val ext = mime?.let { MimeTypeMap.getSingleton().getExtensionFromMimeType(it) }
            ?: when {
                mime?.startsWith("image/") == true -> "jpg"
                mime?.startsWith("video/") == true -> "mp4"
                else -> null
            }
        val cleanBase = rawName.ifBlank { "file_$index" }
        return if (ext != null) "$cleanBase.$ext" else cleanBase
    }

    /**
     * Resolves original (lastModifiedEpochMs, createdEpochMs) for a content URI (MediaStore / SAF / File)
     * so imported files retain their real dates instead of being stamped with the import time.
     */
    private fun resolveUriTimestamps(uri: Uri): Pair<Long, Long> {
        val ctx = getApplication<Application>()
        val resolver = ctx.contentResolver
        var modMs = 0L
        var crtMs = 0L

        if (uri.scheme == "file") {
            uri.path?.let { p ->
                val f = File(p)
                modMs = f.lastModified().coerceAtLeast(0L)
                crtMs = runCatching {
                    java.nio.file.Files.readAttributes(
                        f.toPath(),
                        java.nio.file.attribute.BasicFileAttributes::class.java
                    ).creationTime().toMillis()
                }.getOrDefault(0L).coerceAtLeast(0L)
            }
        } else {
            // Try querying MediaStore / SAF columns directly
            runCatching {
                resolver.query(
                    uri,
                    arrayOf(
                        DocumentsContract.Document.COLUMN_LAST_MODIFIED,
                        MediaStore.MediaColumns.DATE_MODIFIED,
                        MediaStore.Images.Media.DATE_TAKEN
                    ),
                    null,
                    null,
                    null
                )?.use { c ->
                    if (c.moveToFirst()) {
                        val docModIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                        if (docModIdx >= 0 && !c.isNull(docModIdx)) {
                            val v = c.getLong(docModIdx)
                            if (v > 0L) modMs = v
                        }
                        val msModIdx = c.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
                        if (modMs <= 0L && msModIdx >= 0 && !c.isNull(msModIdx)) {
                            val sec = c.getLong(msModIdx)
                            if (sec > 0L) modMs = sec * 1000L
                        }
                        val takenIdx = c.getColumnIndex(MediaStore.Images.Media.DATE_TAKEN)
                        if (takenIdx >= 0 && !c.isNull(takenIdx)) {
                            val taken = c.getLong(takenIdx)
                            if (taken > 0L) crtMs = taken
                        }
                    }
                }
            }
            // Fallback to DocumentFile lastModified (handles providers that reject multi-column queries)
            if (modMs <= 0L) {
                modMs = runCatching { DocumentFile.fromSingleUri(ctx, uri)?.lastModified() ?: 0L }
                    .getOrDefault(0L)
                    .coerceAtLeast(0L)
            }
        }

        val now = System.currentTimeMillis()
        val finalMod = if (modMs > 0L) modMs else if (crtMs > 0L) crtMs else now
        val finalCrt = if (crtMs > 0L) crtMs else finalMod
        return finalMod to finalCrt
    }

    private fun decodeBitmapSafely(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val maxEdge = 3072
        var sampleSize = 1
        while (bounds.outWidth / sampleSize > maxEdge || bounds.outHeight / sampleSize > maxEdge) {
            sampleSize *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
        val orientation = runCatching {
            android.media.ExifInterface(java.io.ByteArrayInputStream(bytes)).getAttributeInt(
                android.media.ExifInterface.TAG_ORIENTATION,
                android.media.ExifInterface.ORIENTATION_NORMAL
            )
        }.getOrDefault(android.media.ExifInterface.ORIENTATION_NORMAL)
        val degrees = when (orientation) {
            android.media.ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            android.media.ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            android.media.ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> return decoded
        }
        val matrix = android.graphics.Matrix().apply { postRotate(degrees) }
        val rotated = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
        if (rotated != decoded) decoded.recycle()
        return rotated
    }

    private fun closeActivePreviewReader(content: InMemoryPreviewContent?) {
        when (content) {
            is InMemoryPreviewContent.VideoStream -> runCatching { content.reader.close() }
            is InMemoryPreviewContent.PdfStream -> runCatching { content.reader.close() }
            else -> Unit
        }
    }

    private fun looksLikeUtf8Text(bytes: ByteArray): Boolean {
        if (bytes.isEmpty()) return true
        for (b in bytes) {
            if (b.toInt() == 0) return false
        }
        return true
    }
}
