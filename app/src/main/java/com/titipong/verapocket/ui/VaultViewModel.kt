package com.titipong.verapocket.ui

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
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

    data class BinarySummary(
        val entry: VaultFileEntry,
        val sha256Hex: String,
        val headHex: String,
        val rawBytes: ByteArray
    ) : InMemoryPreviewContent()
}

data class VaultUiState(
    val recentContainers: List<RecentContainerItem> = emptyList(),
    val flagSecureEnabled: Boolean = true,
    val autoLockScreenOff: Boolean = true,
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
    val directoryEntries: List<VaultFileEntry> = emptyList(),
    val shieldStatus: VolumeShieldStatus? = null,
    val healthReport: FatHealthReport? = null,
    val showHealthDialog: Boolean = false,
    val previewContent: InMemoryPreviewContent? = null,
    val pendingExportEntry: VaultFileEntry? = null
)

class VaultViewModel(application: Application) : AndroidViewModel(application) {

    private val _uiState = MutableStateFlow(VaultUiState())
    val uiState: StateFlow<VaultUiState> = _uiState.asStateFlow()

    private var unlockAbortFlag: java.util.concurrent.atomic.AtomicBoolean? = null
    private var unlockJob: kotlinx.coroutines.Job? = null

    init {
        refreshHomeState()
        viewModelScope.launch {
            VaultSessionManager.activeSession.collect { session ->
                if (session == null) {
                    _uiState.update {
                        it.copy(
                            isVaultUnlocked = false,
                            activeVaultName = "",
                            currentPath = "/",
                            directoryEntries = emptyList(),
                            shieldStatus = null,
                            healthReport = null,
                            showHealthDialog = false,
                            previewContent = null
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
                autoLockScreenOff = VaultSessionManager.isAutoLockOnScreenOff(ctx)
            )
        }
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

    fun importExternalFile(sourceUri: Uri) {
        val session = VaultSessionManager.activeSession.value ?: return
        val ctx = getApplication<Application>()
        val base = _uiState.value.currentPath
        val fileName = resolveDisplayName(sourceUri)
        val targetPath = if (base == "/") "/$fileName" else "$base/$fileName"

        viewModelScope.launch {
            setBusy(true, "กำลังเข้ารหัสและนำเข้า '$fileName' แบบ Atomic Transaction...")
            runCatching {
                withContext(Dispatchers.IO) {
                    val bytes = ctx.contentResolver.openInputStream(sourceUri)?.use { it.readBytes() }
                        ?: throw IOException("ไม่สามารถอ่านไฟล์ต้นทางได้")
                    session.fileSystem.writeFile(targetPath, bytes)
                }
            }.onSuccess {
                refreshUnlockedDirectory(base)
                _uiState.update {
                    it.copy(isBusy = false, statusBanner = "นำเข้าไฟล์ '$fileName' สำเร็จและปลอดภัย")
                }
            }.onFailure { err ->
                _uiState.update { it.copy(isBusy = false, errorMessage = err.message) }
            }
        }
    }

    fun deleteEntry(entry: VaultFileEntry) {
        val session = VaultSessionManager.activeSession.value ?: return
        val base = _uiState.value.currentPath
        viewModelScope.launch {
            setBusy(true, "กำลังลบ '${entry.name}'...")
            runCatching {
                withContext(Dispatchers.IO) {
                    session.fileSystem.delete(entry.path)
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

    fun openEntryInMemory(entry: VaultFileEntry) {
        if (entry.isDirectory) {
            navigateToDirectory(entry.path)
            return
        }
        val session = VaultSessionManager.activeSession.value ?: return
        viewModelScope.launch {
            setBusy(true, "กำลังถอดรหัส '${entry.name}' ในหน่วยความจำ (Zero Temp File)...")
            runCatching {
                withContext(Dispatchers.IO) {
                    val bytes = session.fileSystem.readFile(entry.path)
                    val ext = entry.name.substringAfterLast('.', "").lowercase()
                    when {
                        ext in setOf("png", "jpg", "jpeg", "webp", "bmp", "gif") -> {
                            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                                ?: throw IOException("ไม่สามารถถอดรหัสรูปภาพได้")
                            InMemoryPreviewContent.ImagePreview(entry, bmp)
                        }
                        ext in setOf("txt", "md", "json", "csv", "log", "xml", "yaml", "yml", "ini", "kt", "py") ||
                            (bytes.size <= 256 * 1024 && looksLikeUtf8Text(bytes)) -> {
                            InMemoryPreviewContent.TextDocument(
                                entry = entry,
                                text = String(bytes, Charsets.UTF_8)
                            )
                        }
                        else -> {
                            val sha = MessageDigest.getInstance("SHA-256").digest(bytes)
                                .joinToString("") { "%02x".format(it) }
                            val headHex = bytes.take(64).chunked(16).joinToString("\n") { line ->
                                line.joinToString(" ") { "%02X".format(it) }
                            }
                            InMemoryPreviewContent.BinarySummary(entry, sha, headHex, bytes)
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
        _uiState.update { it.copy(previewContent = null) }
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
                    val bytes = session.fileSystem.readFile(entry.path)
                    ctx.contentResolver.openOutputStream(targetUri, "wt")?.use { out ->
                        out.write(bytes)
                        out.flush()
                    } ?: throw IOException("ไม่สามารถเขียนไฟล์ปลายทางได้")
                }
            }.onSuccess {
                _uiState.update {
                    it.copy(isBusy = false, statusBanner = "ส่งออก '${entry.name}' สำเร็จ")
                }
            }.onFailure { err ->
                _uiState.update { it.copy(isBusy = false, errorMessage = err.message) }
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
                _uiState.update {
                    it.copy(
                        isVaultUnlocked = true,
                        activeVaultName = session.displayName,
                        currentPath = path,
                        directoryEntries = items,
                        shieldStatus = shield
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
        val resolver = getApplication<Application>().contentResolver
        runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) {
                            val name = cursor.getString(idx)
                            if (!name.isNullOrBlank()) return name
                        }
                    }
                }
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { "vault.hc" } ?: "vault.hc"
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

    private fun looksLikeUtf8Text(bytes: ByteArray): Boolean {
        if (bytes.isEmpty()) return true
        for (b in bytes) {
            if (b.toInt() == 0) return false
        }
        return true
    }
}
