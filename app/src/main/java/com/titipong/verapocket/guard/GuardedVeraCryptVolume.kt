package com.titipong.verapocket.guard

import com.titipong.verapocket.crypto.DecryptedHeaderInfo
import com.titipong.verapocket.crypto.KeyfileProcessor
import com.titipong.verapocket.crypto.SecureBytes
import com.titipong.verapocket.crypto.VeraCryptCipher
import com.titipong.verapocket.crypto.VeraCryptCrc32
import com.titipong.verapocket.crypto.VeraCryptHash
import com.titipong.verapocket.crypto.VeraCryptHeader
import com.titipong.verapocket.crypto.XtsEngine
import com.titipong.verapocket.fs.FatFileSystem
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.TreeMap

class InvalidCredentialsException(message: String) : IOException(message)
class ReadOnlyShieldException(message: String) : IOException(message)
class HiddenVolumeProtectedException(message: String) : IOException(message)
class UncommittedJournalException(val pendingJournal: PendingJournalInfo) : IOException(
    "พบธุรกรรมที่เขียนค้างไว้ (${pendingJournal.operationName}) กรุณาสั่ง Rollback กู้คืนก่อนแก้ไขต่อ"
)

enum class SectorWritePriority(val order: Int) {
    DATA_CLUSTER(0),
    MIRROR_FAT(1),
    PRIMARY_FAT(2),
    DIRECTORY_METADATA(3)
}

data class VolumeShieldStatus(
    val isReadOnlyShieldActive: Boolean,
    val underlyingCanWrite: Boolean,
    val openedViaBackupHeader: Boolean,
    val primaryHeaderValid: Boolean,
    val embeddedBackupHeaderValid: Boolean,
    val hiddenVolumeProtectionActive: Boolean,
    val cipher: VeraCryptCipher,
    val hash: VeraCryptHash,
    val pim: Int,
    val volumeDataSizeBytes: Long,
    val sectorSizeBytes: Int,
    val pendingJournal: PendingJournalInfo?
)

/**
 * Multi-layer anti-corruption wrapper around a VeraCrypt volume:
 * 1. Read-Only Shield ON by default.
 * 2. Dual-Header verification & automatic Embedded Backup Header fallback.
 * 3. Hidden Volume range write-lock protection.
 * 4. Atomic staged transactions backed by [WriteAheadJournal] + ordered writes + hardware `fsync` + read-back CRC check.
 */
class GuardedVeraCryptVolume private constructor(
    private val blockSource: RandomAccessBlockSource,
    private val headerInfo: DecryptedHeaderInfo,
    private val dataXts: XtsEngine,
    private val journalDir: File,
    val openedViaBackupHeader: Boolean,
    private var primaryHeaderValid: Boolean,
    private var embeddedBackupHeaderValid: Boolean,
    private val protectedHostRange: LongRange?,
    readOnlyByDefault: Boolean,
    private val testOverrideIterations: Int? = null
) : Closeable {

    companion object {
        const val DATA_UNIT_BYTES = 512
        const val EXTERNAL_HEADER_BACKUP_BYTES = 131_072 // 64 KiB normal + 64 KiB hidden slot

        fun open(
            blockSource: RandomAccessBlockSource,
            password: CharArray,
            journalDir: File,
            pim: Int = 0,
            keyfiles: List<() -> InputStream> = emptyList(),
            preferredHash: VeraCryptHash? = null,
            preferredCipher: VeraCryptCipher? = null,
            readOnlyShield: Boolean = true,
            forceUseBackupHeader: Boolean = false,
            openHiddenVolume: Boolean = false,
            protectHiddenPassword: CharArray? = null,
            protectHiddenPim: Int = 0,
            overrideIterations: Int? = null
        ): GuardedVeraCryptVolume {
            require(blockSource.sizeBytes >= 262_144L + 512L) {
                "ไฟล์มีขนาดเล็กกว่ามาตรฐาน VeraCrypt container ขั้นต่ำ"
            }

            val pwUtf8 = SecureBytes.encodePasswordUtf8(password)
            val effectivePassword = KeyfileProcessor.applyKeyfiles(pwUtf8, keyfiles)
            SecureBytes.wipe(pwUtf8)

            try {
                val primaryOffset = if (openHiddenVolume) {
                    VeraCryptHeader.HIDDEN_HEADER_OFFSET
                } else {
                    VeraCryptHeader.PRIMARY_HEADER_OFFSET
                }
                val backupOffset = blockSource.sizeBytes - if (openHiddenVolume) {
                    VeraCryptHeader.BACKUP_HIDDEN_OFFSET_FROM_END
                } else {
                    VeraCryptHeader.BACKUP_PRIMARY_OFFSET_FROM_END
                }

                val primaryHeaderBytes = ByteArray(VeraCryptHeader.HEADER_EFFECTIVE_SIZE)
                val backupHeaderBytes = ByteArray(VeraCryptHeader.HEADER_EFFECTIVE_SIZE)
                blockSource.readFully(primaryOffset, primaryHeaderBytes)
                blockSource.readFully(backupOffset, backupHeaderBytes)

                val primaryDecoded = if (!forceUseBackupHeader) {
                    VeraCryptHeader.tryDecryptHeader(
                        encryptedHeader512 = primaryHeaderBytes,
                        effectivePasswordBytes = effectivePassword,
                        pim = pim,
                        preferredHash = preferredHash,
                        preferredCipher = preferredCipher,
                        overrideIterations = overrideIterations
                    )
                } else {
                    null
                }

                val backupDecoded = VeraCryptHeader.tryDecryptHeader(
                    encryptedHeader512 = backupHeaderBytes,
                    effectivePasswordBytes = effectivePassword,
                    pim = pim,
                    preferredHash = primaryDecoded?.hash ?: preferredHash,
                    preferredCipher = primaryDecoded?.cipher ?: preferredCipher,
                    overrideIterations = overrideIterations
                )

                val activeHeader = primaryDecoded ?: backupDecoded
                    ?: throw InvalidCredentialsException(
                        "รหัสผ่าน, PIM, Keyfile ไม่ถูกต้อง หรือ Header เสียหายทั้งคู่"
                    )

                val usedBackup = (primaryDecoded == null)
                val primaryOk = if (forceUseBackupHeader) {
                    VeraCryptHeader.tryDecryptHeader(
                        encryptedHeader512 = primaryHeaderBytes,
                        effectivePasswordBytes = effectivePassword,
                        pim = pim,
                        preferredHash = activeHeader.hash,
                        preferredCipher = activeHeader.cipher,
                        overrideIterations = overrideIterations
                    )?.also { it.wipeSecrets() } != null
                } else {
                    primaryDecoded != null
                }
                val backupOk = backupDecoded != null
                if (primaryDecoded != null && backupDecoded != null) {
                    backupDecoded.wipeSecrets()
                }

                // Optional Hidden Volume write protection when mounting outer volume
                var protectedRange: LongRange? = null
                if (!openHiddenVolume && protectHiddenPassword != null && protectHiddenPassword.isNotEmpty()) {
                    val hiddenPwUtf8 = SecureBytes.encodePasswordUtf8(protectHiddenPassword)
                    try {
                        val hiddenHeaderBuf = ByteArray(VeraCryptHeader.HEADER_EFFECTIVE_SIZE)
                        blockSource.readFully(VeraCryptHeader.HIDDEN_HEADER_OFFSET, hiddenHeaderBuf)
                        val hiddenInfo = VeraCryptHeader.tryDecryptHeader(
                            encryptedHeader512 = hiddenHeaderBuf,
                            effectivePasswordBytes = hiddenPwUtf8,
                            pim = protectHiddenPim,
                            overrideIterations = overrideIterations
                        ) ?: throw InvalidCredentialsException(
                            "รหัสผ่านป้องกัน Hidden Volume ไม่ถูกต้อง (ยกเลิกการ Mount เพื่อความปลอดภัย)"
                        )
                        protectedRange = hiddenInfo.encryptedAreaStart until
                            (hiddenInfo.encryptedAreaStart + hiddenInfo.encryptedAreaLength)
                        hiddenInfo.wipeSecrets()
                    } finally {
                        SecureBytes.wipe(hiddenPwUtf8)
                    }
                }

                val xts = XtsEngine(activeHeader.cipher, activeHeader.masterKeyData)
                return GuardedVeraCryptVolume(
                    blockSource = blockSource,
                    headerInfo = activeHeader,
                    dataXts = xts,
                    journalDir = journalDir,
                    openedViaBackupHeader = usedBackup,
                    primaryHeaderValid = primaryOk,
                    embeddedBackupHeaderValid = backupOk,
                    protectedHostRange = protectedRange,
                    readOnlyByDefault = readOnlyShield || !blockSource.canWrite,
                    testOverrideIterations = overrideIterations
                )
            } finally {
                SecureBytes.wipe(effectivePassword)
            }
        }

        /**
         * Creates and formats a brand-new standard VeraCrypt v5 container with:
         * - Primary Header at offset 0 (independent CSPRNG 64-byte salt)
         * - Random-filled Hidden Header slot at offset 65,536
         * - Clean FAT12/FAT16/FAT32 filesystem inside XTS-encrypted Master Data Area
         * - Embedded Backup Header at offset S - 131,072 (independent CSPRNG 64-byte salt)
         * - Random-filled Backup Hidden Header slot at offset S - 65,536
         */
        fun createContainer(
            blockSource: RandomAccessBlockSource,
            totalContainerBytes: Long,
            password: CharArray,
            cipher: VeraCryptCipher = VeraCryptCipher.AES_256,
            hash: VeraCryptHash = VeraCryptHash.SHA_512,
            pim: Int = 0,
            keyfiles: List<() -> InputStream> = emptyList(),
            volumeLabel: String = "VERAPOCKET",
            onProgress: ((Float) -> Unit)? = null,
            overrideIterations: Int? = null
        ) {
            require(blockSource.canWrite) { "Target container file is not writable" }
            val minTotalBytes = 262_144L + (512L * 256L) // Headers (256 KiB) + min 128 KiB FAT area
            require(totalContainerBytes >= minTotalBytes && totalContainerBytes % 512L == 0L) {
                "ขนาดคอนเทนเนอร์ต้องไม่น้อยกว่า ${minTotalBytes / 1024} KB และหาร 512 ลงตัว"
            }

            val dataAreaBytes = totalContainerBytes - 262_144L
            val pwUtf8 = SecureBytes.encodePasswordUtf8(password)
            val effectivePassword = KeyfileProcessor.applyKeyfiles(pwUtf8, keyfiles)
            SecureBytes.wipe(pwUtf8)

            // Generate non-identical primary + secondary XTS master keys
            var masterKeyData: ByteArray
            while (true) {
                masterKeyData = SecureBytes.randomBytes(cipher.xtsTotalKeyBytes)
                val half = cipher.keySizeBytes
                if (!SecureBytes.constantTimeEquals(
                        masterKeyData.copyOfRange(0, half),
                        masterKeyData.copyOfRange(half, half * 2)
                    )
                ) break
                SecureBytes.wipe(masterKeyData)
            }

            try {
                onProgress?.invoke(0.05f)
                val primaryHeaderSlot = VeraCryptHeader.buildEncryptedHeaderSlot(
                    effectivePasswordBytes = effectivePassword,
                    cipher = cipher,
                    hash = hash,
                    pim = pim,
                    masterKeyData64 = masterKeyData,
                    volumeDataSize = dataAreaBytes,
                    encryptedAreaStart = VeraCryptHeader.STANDARD_DATA_AREA_OFFSET,
                    encryptedAreaLength = dataAreaBytes,
                    overrideIterations = overrideIterations
                )
                val hiddenRandomSlot = SecureBytes.randomBytes(VeraCryptHeader.HEADER_SLOT_SIZE)

                val backupHeaderSlot = VeraCryptHeader.buildEncryptedHeaderSlot(
                    effectivePasswordBytes = effectivePassword,
                    cipher = cipher,
                    hash = hash,
                    pim = pim,
                    masterKeyData64 = masterKeyData,
                    volumeDataSize = dataAreaBytes,
                    encryptedAreaStart = VeraCryptHeader.STANDARD_DATA_AREA_OFFSET,
                    encryptedAreaLength = dataAreaBytes,
                    overrideIterations = overrideIterations
                )
                val backupHiddenRandomSlot = SecureBytes.randomBytes(VeraCryptHeader.HEADER_SLOT_SIZE)

                // Write headers and pre-fill encrypted data area with XTS-encrypted zero blocks
                // using a throwaway random key per VeraCrypt quick/secure format design
                blockSource.writeFully(0L, primaryHeaderSlot)
                blockSource.writeFully(VeraCryptHeader.HIDDEN_HEADER_OFFSET, hiddenRandomSlot)

                XtsEngine(cipher, masterKeyData).use { dataXts ->
                    val chunkBytes = 64 * 1024
                    val zeroChunk = ByteArray(chunkBytes)
                    var written = 0L
                    while (written < dataAreaBytes) {
                        val step = minOf(chunkBytes.toLong(), dataAreaBytes - written).toInt()
                        val buf = if (step == chunkBytes) {
                            zeroChunk.fill(0)
                            zeroChunk
                        } else {
                            ByteArray(step)
                        }
                        val hostOffset = VeraCryptHeader.STANDARD_DATA_AREA_OFFSET + written
                        dataXts.encryptBuffer(buf, 0, step, hostOffset / DATA_UNIT_BYTES)
                        blockSource.writeFully(hostOffset, buf, 0, step)
                        written += step
                        onProgress?.invoke(0.10f + 0.75f * (written.toFloat() / dataAreaBytes.toFloat()))
                    }

                    val backupPrimaryOffset = totalContainerBytes - VeraCryptHeader.BACKUP_PRIMARY_OFFSET_FROM_END
                    val backupHiddenOffset = totalContainerBytes - VeraCryptHeader.BACKUP_HIDDEN_OFFSET_FROM_END
                    blockSource.writeFully(backupPrimaryOffset, backupHeaderSlot)
                    blockSource.writeFully(backupHiddenOffset, backupHiddenRandomSlot)
                    blockSource.sync()

                    // Format clean FAT12/16/32 filesystem directly inside the newly created volume
                    FatFileSystem.formatNewFileSystem(
                        dataSizeBytes = dataAreaBytes,
                        volumeLabel = volumeLabel
                    ) { dataSectorIndex, plainSector512 ->
                        val enc = plainSector512.copyOf()
                        val hostOff = VeraCryptHeader.STANDARD_DATA_AREA_OFFSET + (dataSectorIndex * 512L)
                        dataXts.encryptBuffer(enc, 0, 512, hostOff / DATA_UNIT_BYTES)
                        blockSource.writeFully(hostOff, enc)
                    }
                    blockSource.sync()
                }
                onProgress?.invoke(1.0f)
            } finally {
                SecureBytes.wipe(effectivePassword)
                SecureBytes.wipe(masterKeyData)
            }
        }
    }

    @Volatile
    var isReadOnlyShieldActive: Boolean = readOnlyByDefault
        private set

    @Volatile
    var isClosed: Boolean = false
        private set

    private data class StagedSector(
        val plain512: ByteArray,
        var priority: SectorWritePriority
    )

    private var activeStagedSectors: TreeMap<Long, StagedSector>? = null

    val dataSizeBytes: Long get() = headerInfo.volumeDataSize
    val totalSectorCount: Long get() = headerInfo.volumeDataSize / DATA_UNIT_BYTES
    val sourceId: String get() = blockSource.sourceId

    fun getShieldStatus(): VolumeShieldStatus = VolumeShieldStatus(
        isReadOnlyShieldActive = isReadOnlyShieldActive,
        underlyingCanWrite = blockSource.canWrite,
        openedViaBackupHeader = openedViaBackupHeader,
        primaryHeaderValid = primaryHeaderValid,
        embeddedBackupHeaderValid = embeddedBackupHeaderValid,
        hiddenVolumeProtectionActive = protectedHostRange != null,
        cipher = headerInfo.cipher,
        hash = headerInfo.hash,
        pim = headerInfo.pim,
        volumeDataSizeBytes = headerInfo.volumeDataSize,
        sectorSizeBytes = headerInfo.sectorSize,
        pendingJournal = WriteAheadJournal.inspectPendingJournal(journalDir, blockSource.sourceId)
    )

    @Synchronized
    fun setReadOnlyShield(enabled: Boolean) {
        checkNotClosed()
        if (!enabled && !blockSource.canWrite) {
            throw ReadOnlyShieldException("ไฟล์นี้ถูกเปิดแบบอ่านอย่างเดียวจากระบบ Android SAF")
        }
        if (!enabled) {
            val pending = WriteAheadJournal.inspectPendingJournal(journalDir, blockSource.sourceId)
            if (pending != null) {
                throw UncommittedJournalException(pending)
            }
        }
        isReadOnlyShieldActive = enabled
    }

    /**
     * Rolls back an interrupted `.vpjournal` transaction and clears the dirty warning.
     */
    @Synchronized
    fun rollbackInterruptedJournal(): Int {
        checkNotClosed()
        if (!blockSource.canWrite) {
            throw ReadOnlyShieldException("ไม่สามารถ Rollback ได้เพราะไฟล์ไม่ได้รับสิทธิ์เขียน")
        }
        val pending = WriteAheadJournal.inspectPendingJournal(journalDir, blockSource.sourceId)
            ?: return 0
        return WriteAheadJournal.rollback(pending.journalFile, blockSource)
    }

    @Synchronized
    fun readPlainSector(dataSectorIndex: Long): ByteArray {
        return readPlainSectors(dataSectorIndex, 1)
    }

    @Synchronized
    fun readPlainSectors(startDataSectorIndex: Long, sectorCount: Int): ByteArray {
        checkNotClosed()
        require(sectorCount > 0) { "sectorCount must be > 0" }
        require(startDataSectorIndex >= 0L && startDataSectorIndex + sectorCount <= totalSectorCount) {
            "Sector read out of range: start=$startDataSectorIndex count=$sectorCount max=$totalSectorCount"
        }

        val totalBytes = sectorCount * DATA_UNIT_BYTES
        val hostOffset = headerInfo.encryptedAreaStart + (startDataSectorIndex * DATA_UNIT_BYTES)
        val out = ByteArray(totalBytes)
        blockSource.readFully(hostOffset, out, 0, totalBytes)
        dataXts.decryptBuffer(out, 0, totalBytes, hostOffset / DATA_UNIT_BYTES)

        // Overlay any uncommitted staged sectors within an active atomic transaction
        val staged = activeStagedSectors
        if (staged != null && staged.isNotEmpty()) {
            for (i in 0 until sectorCount) {
                val secIdx = startDataSectorIndex + i
                val stagedEntry = staged[secIdx]
                if (stagedEntry != null) {
                    System.arraycopy(
                        stagedEntry.plain512,
                        0,
                        out,
                        i * DATA_UNIT_BYTES,
                        DATA_UNIT_BYTES
                    )
                }
            }
        }
        return out
    }

    interface StagedVolumeWriter {
        fun readSector(dataSectorIndex: Long): ByteArray
        fun writeSector(
            dataSectorIndex: Long,
            plain512: ByteArray,
            priority: SectorWritePriority = SectorWritePriority.DATA_CLUSTER
        )
    }

    /**
     * Executes a multi-sector write transaction with full crash & unplug protection:
     * 1. Collects all modified 512-byte sectors in RAM (if [block] fails, zero bytes touch disk).
     * 2. Snapshots pre-image ciphertext from disk into `.vpjournal` and fsyncs `.vpjournal`.
     * 3. Writes new encrypted sectors in safe order: DATA -> MIRROR_FAT -> PRIMARY_FAT -> DIRECTORY_METADATA.
     * 4. Calls `blockSource.sync()` (`fsync`) and verifies read-back ciphertext CRC-32.
     * 5. Securely wipes and removes `.vpjournal`.
     */
    @Synchronized
    fun <T> executeAtomicWrite(operationName: String, block: (StagedVolumeWriter) -> T): T {
        checkNotClosed()
        if (isReadOnlyShieldActive) {
            throw ReadOnlyShieldException(
                "ระบบป้องกันไฟล์พัง (Read-Only Shield) เปิดอยู่ กรุณาสลับเป็นโหมด Safe Write ก่อนแก้ไข"
            )
        }
        if (!blockSource.canWrite) {
            throw ReadOnlyShieldException("ไม่มีสิทธิ์เขียนลงไฟล์คอนเทนเนอร์ต้นทาง")
        }
        val existingJournal = WriteAheadJournal.inspectPendingJournal(journalDir, blockSource.sourceId)
        if (existingJournal != null) {
            throw UncommittedJournalException(existingJournal)
        }
        check(activeStagedSectors == null) { "Nested atomic write transactions are not allowed" }

        val stagedMap = TreeMap<Long, StagedSector>()
        activeStagedSectors = stagedMap

        val writer = object : StagedVolumeWriter {
            override fun readSector(dataSectorIndex: Long): ByteArray =
                readPlainSector(dataSectorIndex)

            override fun writeSector(
                dataSectorIndex: Long,
                plain512: ByteArray,
                priority: SectorWritePriority
            ) {
                require(plain512.size == DATA_UNIT_BYTES) { "Sector must be 512 bytes" }
                require(dataSectorIndex in 0 until totalSectorCount) {
                    "Sector index $dataSectorIndex out of range (0..${totalSectorCount - 1})"
                }
                val hostOffset = headerInfo.encryptedAreaStart + (dataSectorIndex * DATA_UNIT_BYTES)
                val prot = protectedHostRange
                if (prot != null && hostOffset < prot.last + 1 && (hostOffset + DATA_UNIT_BYTES - 1) >= prot.first) {
                    throw HiddenVolumeProtectedException(
                        "ระงับการเขียนอัตโนมัติ: พื้นที่ชนกับ Hidden Volume ที่ได้รับการป้องกัน!"
                    )
                }

                val existing = stagedMap[dataSectorIndex]
                val mergedPriority = if (existing != null && existing.priority.order > priority.order) {
                    existing.priority
                } else {
                    priority
                }
                stagedMap[dataSectorIndex] = StagedSector(plain512.copyOf(), mergedPriority)
            }
        }

        var journalFile: File? = null
        try {
            val result = block(writer)
            if (stagedMap.isEmpty()) {
                return result
            }

            // 1. Read original ciphertext sectors & write pre-image rollback journal
            val originalRecords = ArrayList<WriteAheadJournal.OriginalSectorRecord>(stagedMap.size)
            for (dataSectorIndex in stagedMap.keys) {
                val hostOffset = headerInfo.encryptedAreaStart + (dataSectorIndex * DATA_UNIT_BYTES)
                val origCipher = ByteArray(DATA_UNIT_BYTES)
                blockSource.readFully(hostOffset, origCipher)
                originalRecords.add(
                    WriteAheadJournal.OriginalSectorRecord(hostOffset, origCipher)
                )
            }

            journalFile = WriteAheadJournal.writePreparedJournal(
                journalDir = journalDir,
                sourceId = blockSource.sourceId,
                operationName = operationName,
                containerSizeBytes = blockSource.sizeBytes,
                records = originalRecords
            )

            // 2. Encrypt staged sectors and write in safe metadata order
            val orderedEntries = stagedMap.entries.sortedWith(
                compareBy<Map.Entry<Long, StagedSector>> { it.value.priority.order }
                    .thenBy { it.key }
            )

            val verifyExpectations = ArrayList<Pair<Long, Int>>(orderedEntries.size)
            val cipherBuf = ByteArray(DATA_UNIT_BYTES)

            for ((dataSectorIndex, staged) in orderedEntries) {
                val hostOffset = headerInfo.encryptedAreaStart + (dataSectorIndex * DATA_UNIT_BYTES)
                System.arraycopy(staged.plain512, 0, cipherBuf, 0, DATA_UNIT_BYTES)
                dataXts.encryptBuffer(cipherBuf, 0, DATA_UNIT_BYTES, hostOffset / DATA_UNIT_BYTES)
                blockSource.writeFully(hostOffset, cipherBuf)

                if (staged.priority != SectorWritePriority.DATA_CLUSTER || orderedEntries.size <= 32) {
                    verifyExpectations.add(hostOffset to VeraCryptCrc32.compute(cipherBuf))
                }
            }
            SecureBytes.wipe(cipherBuf)

            // 3. Hardware fsync barrier
            blockSource.sync()

            // 4. Post-write read-back CRC verification on metadata / written sectors
            val verifyBuf = ByteArray(DATA_UNIT_BYTES)
            for ((hostOffset, expectedCrc) in verifyExpectations) {
                blockSource.readFully(hostOffset, verifyBuf)
                val actualCrc = VeraCryptCrc32.compute(verifyBuf)
                if (actualCrc != expectedCrc) {
                    throw IOException(
                        "ตรวจพบข้อมูลเขียนไม่ตรงหลัง fsync ที่ offset $hostOffset (สื่อบันทึกอาจหลุดหรือชำรุด)"
                    )
                }
            }
            SecureBytes.wipe(verifyBuf)

            // 5. Transaction durable & verified: wipe and remove rollback journal
            WriteAheadJournal.secureDeleteJournal(journalFile)
            return result
        } finally {
            for (entry in stagedMap.values) {
                SecureBytes.wipe(entry.plain512)
            }
            stagedMap.clear()
            activeStagedSectors = null
        }
    }

    /**
     * Repairs BOTH Primary and Embedded Backup headers using fresh CSPRNG salts and the active Master Key.
     * Used when a container was rescued via its Embedded Backup Header after Primary Header corruption.
     */
    @Synchronized
    fun repairBothVolumeHeaders(
        password: CharArray,
        pim: Int = headerInfo.pim,
        keyfiles: List<() -> InputStream> = emptyList()
    ) {
        checkNotClosed()
        if (isReadOnlyShieldActive || !blockSource.canWrite) {
            throw ReadOnlyShieldException("ต้องเปิดโหมด Safe Write ก่อนซ่อมแซม Volume Header")
        }

        val pwUtf8 = SecureBytes.encodePasswordUtf8(password)
        val effectivePw = KeyfileProcessor.applyKeyfiles(pwUtf8, keyfiles)
        SecureBytes.wipe(pwUtf8)

        try {
            val newPrimarySlot = VeraCryptHeader.buildEncryptedHeaderSlot(
                effectivePasswordBytes = effectivePw,
                cipher = headerInfo.cipher,
                hash = headerInfo.hash,
                pim = pim,
                masterKeyData64 = headerInfo.masterKeyData,
                volumeDataSize = headerInfo.volumeDataSize,
                encryptedAreaStart = headerInfo.encryptedAreaStart,
                encryptedAreaLength = headerInfo.encryptedAreaLength,
                hiddenVolumeSize = headerInfo.hiddenVolumeSize,
                sectorSize = headerInfo.sectorSize,
                flags = headerInfo.flags,
                overrideIterations = testOverrideIterations
            )
            val newBackupSlot = VeraCryptHeader.buildEncryptedHeaderSlot(
                effectivePasswordBytes = effectivePw,
                cipher = headerInfo.cipher,
                hash = headerInfo.hash,
                pim = pim,
                masterKeyData64 = headerInfo.masterKeyData,
                volumeDataSize = headerInfo.volumeDataSize,
                encryptedAreaStart = headerInfo.encryptedAreaStart,
                encryptedAreaLength = headerInfo.encryptedAreaLength,
                hiddenVolumeSize = headerInfo.hiddenVolumeSize,
                sectorSize = headerInfo.sectorSize,
                flags = headerInfo.flags,
                overrideIterations = testOverrideIterations
            )

            val primaryOff = if (headerInfo.isHiddenVolume) {
                VeraCryptHeader.HIDDEN_HEADER_OFFSET
            } else {
                VeraCryptHeader.PRIMARY_HEADER_OFFSET
            }
            val backupOff = blockSource.sizeBytes - if (headerInfo.isHiddenVolume) {
                VeraCryptHeader.BACKUP_HIDDEN_OFFSET_FROM_END
            } else {
                VeraCryptHeader.BACKUP_PRIMARY_OFFSET_FROM_END
            }

            // Record pre-image of first 512 bytes of both headers in journal before rewriting
            val origPrimary512 = ByteArray(512)
            val origBackup512 = ByteArray(512)
            blockSource.readFully(primaryOff, origPrimary512)
            blockSource.readFully(backupOff, origBackup512)

            val jf = WriteAheadJournal.writePreparedJournal(
                journalDir = journalDir,
                sourceId = blockSource.sourceId,
                operationName = "RepairVolumeHeaders",
                containerSizeBytes = blockSource.sizeBytes,
                records = listOf(
                    WriteAheadJournal.OriginalSectorRecord(primaryOff, origPrimary512),
                    WriteAheadJournal.OriginalSectorRecord(backupOff, origBackup512)
                )
            )

            blockSource.writeFully(primaryOff, newPrimarySlot)
            blockSource.writeFully(backupOff, newBackupSlot)
            blockSource.sync()
            WriteAheadJournal.secureDeleteJournal(jf)

            primaryHeaderValid = true
            embeddedBackupHeaderValid = true
        } finally {
            SecureBytes.wipe(effectivePw)
        }
    }

    /**
     * Generates a VeraCrypt-compatible 128 KiB External Header Backup (.vcbak) with fresh salt.
     */
    @Synchronized
    fun exportExternalHeaderBackup(
        password: CharArray,
        pim: Int = headerInfo.pim,
        keyfiles: List<() -> InputStream> = emptyList()
    ): ByteArray {
        checkNotClosed()
        val pwUtf8 = SecureBytes.encodePasswordUtf8(password)
        val effectivePw = KeyfileProcessor.applyKeyfiles(pwUtf8, keyfiles)
        SecureBytes.wipe(pwUtf8)

        try {
            val freshSlot = VeraCryptHeader.buildEncryptedHeaderSlot(
                effectivePasswordBytes = effectivePw,
                cipher = headerInfo.cipher,
                hash = headerInfo.hash,
                pim = pim,
                masterKeyData64 = headerInfo.masterKeyData,
                volumeDataSize = headerInfo.volumeDataSize,
                encryptedAreaStart = headerInfo.encryptedAreaStart,
                encryptedAreaLength = headerInfo.encryptedAreaLength,
                hiddenVolumeSize = headerInfo.hiddenVolumeSize,
                sectorSize = headerInfo.sectorSize,
                flags = headerInfo.flags,
                overrideIterations = testOverrideIterations
            )
            val secondSlot = SecureBytes.randomBytes(VeraCryptHeader.HEADER_SLOT_SIZE)
            val out = ByteArray(EXTERNAL_HEADER_BACKUP_BYTES)
            if (headerInfo.isHiddenVolume) {
                System.arraycopy(secondSlot, 0, out, 0, VeraCryptHeader.HEADER_SLOT_SIZE)
                System.arraycopy(
                    freshSlot,
                    0,
                    out,
                    VeraCryptHeader.HEADER_SLOT_SIZE,
                    VeraCryptHeader.HEADER_SLOT_SIZE
                )
            } else {
                System.arraycopy(freshSlot, 0, out, 0, VeraCryptHeader.HEADER_SLOT_SIZE)
                System.arraycopy(
                    secondSlot,
                    0,
                    out,
                    VeraCryptHeader.HEADER_SLOT_SIZE,
                    VeraCryptHeader.HEADER_SLOT_SIZE
                )
            }
            return out
        } finally {
            SecureBytes.wipe(effectivePw)
        }
    }

    private fun checkNotClosed() {
        check(!isClosed) { "โวลุ่มถูกล็อกและล้างกุญแจออกจากหน่วยความจำแล้ว" }
    }

    @Synchronized
    override fun close() {
        if (!isClosed) {
            isClosed = true
            runCatching { dataXts.close() }
            headerInfo.wipeSecrets()
            runCatching { blockSource.close() }
        }
    }
}
