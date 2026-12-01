package com.titipong.verapocket.fs

import com.titipong.verapocket.guard.GuardedVeraCryptVolume
import com.titipong.verapocket.guard.SectorWritePriority
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Calendar

/**
 * Pure Kotlin User-space Microsoft exFAT File System driver.
 * Supports reading & writing VeraCrypt containers > 4 GB formatted as exFAT on Windows/macOS/Linux,
 * including contiguous (`NoFatChain`) and FAT-chained files, UTF-16LE Thai/Unicode names,
 * Allocation Bitmap management, and Boot Sector vs Backup Boot Sector (sector 12) health checks.
 */
class ExFatFileSystem private constructor(
    private val volume: GuardedVeraCryptVolume,
    private val partitionStartSector512: Long,
    private val bytesPerLogicalSector: Int,
    private val logicalSectorsPerCluster: Int,
    private val fatOffsetLogSec: Long,
    private val fatLengthLogSec: Long,
    private val clusterHeapOffsetLogSec: Long,
    val totalClusters: Long,
    private val rootDirCluster: Long
) : VaultFileSystem {

    companion object {
        private const val ENTRY_BITMAP = 0x81
        private const val ENTRY_UPCASE = 0x82
        private const val ENTRY_VOLUME_LABEL = 0x83
        private const val ENTRY_FILE = 0x85
        private const val ENTRY_STREAM_EXT = 0xC0
        private const val ENTRY_FILE_NAME = 0xC1

        private const val ATTR_DIRECTORY = 0x0010
        private const val ATTR_ARCHIVE = 0x0020
        private const val FLAG_ALLOC_POSSIBLE = 0x01
        private const val FLAG_NO_FAT_CHAIN = 0x02

        fun looksLikeExFatBootSector(sec: ByteArray): Boolean {
            if (sec.size < 512) return false
            if ((sec[510].toInt() and 0xFF) != 0x55 || (sec[511].toInt() and 0xFF) != 0xAA) {
                return false
            }
            val oem = String(sec, 3, 8, Charsets.US_ASCII)
            if (oem != "EXFAT   ") return false
            val bpsShift = sec[108].toInt() and 0xFF
            val spcShift = sec[109].toInt() and 0xFF
            return bpsShift in 9..12 && (bpsShift + spcShift) <= 25
        }

        fun mountAt(
            volume: GuardedVeraCryptVolume,
            partitionStartSector512: Long,
            bootSector: ByteArray
        ): ExFatFileSystem {
            val bb = ByteBuffer.wrap(bootSector).order(ByteOrder.LITTLE_ENDIAN)
            val bpsShift = bootSector[108].toInt() and 0xFF
            val spcShift = bootSector[109].toInt() and 0xFF
            val bytesPerSec = 1 shl bpsShift
            val secPerClus = 1 shl spcShift

            val fatOffset = bb.getInt(80).toLong() and 0xFFFFFFFFL
            val fatLength = bb.getInt(84).toLong() and 0xFFFFFFFFL
            val heapOffset = bb.getInt(88).toLong() and 0xFFFFFFFFL
            val clusterCount = bb.getInt(92).toLong() and 0xFFFFFFFFL
            val rootCluster = bb.getInt(96).toLong() and 0xFFFFFFFFL

            if (clusterCount <= 0L || rootCluster < 2L) {
                throw IOException("โครงสร้าง Boot Sector ของ exFAT ไม่สมบูรณ์")
            }

            return ExFatFileSystem(
                volume = volume,
                partitionStartSector512 = partitionStartSector512,
                bytesPerLogicalSector = bytesPerSec,
                logicalSectorsPerCluster = secPerClus,
                fatOffsetLogSec = fatOffset,
                fatLengthLogSec = fatLength,
                clusterHeapOffsetLogSec = heapOffset,
                totalClusters = clusterCount,
                rootDirCluster = rootCluster
            )
        }
    }

    override val fsKind: FileSystemKind = FileSystemKind.EXFAT
    private val subSectorsPerLogical = bytesPerLogicalSector / 512
    val clusterSizeBytes: Int = bytesPerLogicalSector * logicalSectorsPerCluster

    private data class BitmapMeta(val firstCluster: Long, val byteLength: Long, val noFatChain: Boolean)

    private var cachedVolumeLabel: String = "EXFAT_VAULT"
    private var cachedBitmapMeta: BitmapMeta? = null

    init {
        scanRootMetadata()
    }

    override val volumeLabel: String
        get() = cachedVolumeLabel

    private data class ExFatSlotItem(
        val entry: VaultFileEntry,
        val startSlot: Int,
        val slotCount: Int,
        val noFatChain: Boolean
    )

    private fun scanRootMetadata() {
        val raw = readStreamBytes(rootDirCluster, noFatChain = false, maxBytes = null)
        val slots = raw.size / 32
        for (i in 0 until slots) {
            val off = i * 32
            when (raw[off].toInt() and 0xFF) {
                0x00 -> break
                ENTRY_VOLUME_LABEL -> {
                    val charCount = (raw[off + 1].toInt() and 0xFF).coerceIn(0, 11)
                    if (charCount > 0) {
                        val chars = CharArray(charCount)
                        val bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
                        for (c in 0 until charCount) {
                            chars[c] = bb.getShort(off + 2 + c * 2).toInt().toChar()
                        }
                        cachedVolumeLabel = String(chars).ifBlank { "EXFAT_VAULT" }
                    }
                }
                ENTRY_BITMAP -> {
                    val flags = raw[off + 1].toInt() and 0xFF
                    if ((flags and 0x01) == 0) { // First allocation bitmap
                        val bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
                        val firstClus = bb.getInt(off + 20).toLong() and 0xFFFFFFFFL
                        val dataLen = bb.getLong(off + 24)
                        if (firstClus >= 2L && dataLen > 0L) {
                            cachedBitmapMeta = BitmapMeta(firstClus, dataLen, noFatChain = true)
                        }
                    }
                }
            }
        }
    }

    @Synchronized
    override fun listDirectory(path: String): List<VaultFileEntry> {
        val norm = normalizePath(path)
        val (dirCluster, dirNoFatChain) = resolveDirectoryCluster(norm)
        val raw = readStreamBytes(dirCluster, dirNoFatChain, maxBytes = null)
        return parseDirectory(raw, norm)
            .map { it.entry }
            .sortedWith(compareByDescending<VaultFileEntry> { it.isDirectory }.thenBy { it.name.lowercase() })
    }

    @Synchronized
    override fun readFile(path: String): ByteArray {
        val norm = normalizePath(path)
        val (_, item) = locateItem(norm) ?: throw IOException("ไม่พบไฟล์: $norm")
        if (item.entry.isDirectory) throw IOException("$norm เป็นโฟลเดอร์ ไม่ใช่ไฟล์")
        if (item.entry.sizeBytes == 0L || item.entry.firstCluster < 2L) return ByteArray(0)
        require(item.entry.sizeBytes <= 256L * 1024L * 1024L) {
            "ไฟล์ใหญ่เกินขีดจำกัด RAM Viewer (256 MB)"
        }
        return readStreamBytes(
            startCluster = item.entry.firstCluster,
            noFatChain = item.noFatChain,
            maxBytes = item.entry.sizeBytes.toInt()
        )
    }

    @Synchronized
    override fun openFileReader(path: String): VaultFileReader {
        val norm = normalizePath(path)
        val (_, item) = locateItem(norm) ?: throw IOException("ไม่พบไฟล์: $norm")
        if (item.entry.isDirectory) throw IOException("$norm เป็นโฟลเดอร์ ไม่ใช่ไฟล์")
        val fileLength = item.entry.sizeBytes
        val clusSize = clusterSizeBytes
        val firstClus = item.entry.firstCluster
        val contiguous = item.noFatChain
        val chain = if (!contiguous && fileLength > 0L && firstClus >= 2L) {
            getFatClusterChain(firstClus)
        } else {
            emptyList()
        }
        val totalClusterCount = if (contiguous && fileLength > 0L) {
            ((fileLength + clusSize - 1L) / clusSize).toInt()
        } else {
            chain.size
        }
        val readAheadClusters = (64 * 1024 / clusSize).coerceIn(1, 64)
        return object : VaultFileReader {
            override val sizeBytes: Long = fileLength
            private var cachedStartIdx: Int = -1
            private var cachedCount: Int = 0
            private var cachedData: ByteArray? = null
            @Volatile
            private var closed = false

            @Synchronized
            override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
                if (closed || position < 0L || position >= fileLength) return -1
                if (size <= 0) return 0
                val maxToRead = minOf(size.toLong(), fileLength - position).toInt()
                var totalRead = 0
                var curPos = position
                while (totalRead < maxToRead) {
                    val idx = (curPos / clusSize).toInt()
                    if (idx >= totalClusterCount) break
                    val inClusterOff = (curPos % clusSize).toInt()

                    if (cachedData == null || idx < cachedStartIdx || idx >= cachedStartIdx + cachedCount) {
                        val startClus = if (contiguous) firstClus + idx.toLong() else chain[idx]
                        val runLen = if (contiguous) {
                            minOf(readAheadClusters, totalClusterCount - idx)
                        } else {
                            var r = 1
                            while (idx + r < chain.size &&
                                r < readAheadClusters &&
                                chain[idx + r] == startClus + r.toLong()
                            ) {
                                r++
                            }
                            r
                        }
                        val fresh = readContiguousClusters(startClus, runLen)
                        cachedData?.let { com.titipong.verapocket.crypto.SecureBytes.wipe(it) }
                        cachedStartIdx = idx
                        cachedCount = runLen
                        cachedData = fresh
                    }

                    val data = cachedData!!
                    val baseInCache = (idx - cachedStartIdx) * clusSize + inClusterOff
                    val availInCache = data.size - baseInCache
                    val step = minOf(maxToRead - totalRead, availInCache)
                    System.arraycopy(data, baseInCache, buffer, offset + totalRead, step)
                    totalRead += step
                    curPos += step.toLong()
                }
                return if (totalRead == 0) -1 else totalRead
            }

            @Synchronized
            override fun close() {
                closed = true
                cachedData?.let { com.titipong.verapocket.crypto.SecureBytes.wipe(it) }
                cachedData = null
                cachedStartIdx = -1
                cachedCount = 0
            }
        }
    }

    @Synchronized
    override fun writeFile(
        path: String,
        content: ByteArray,
        lastModifiedEpochMs: Long,
        createdEpochMs: Long
    ) {
        val norm = normalizePath(path)
        require(norm != "/") { "ไม่สามารถเขียนทับ Root directory ได้" }
        val parentPath = parentPathOf(norm)
        val fileName = fileNameOf(norm)
        validateFileName(fileName)

        volume.executeAtomicWrite("ExFatWrite:$fileName") { writer ->
            val (parentClus, parentNoFat) = resolveDirectoryCluster(parentPath)
            val existing = findItemInDirectory(parentClus, parentNoFat, fileName)
            if (existing != null && existing.entry.isDirectory) {
                throw IOException("มีโฟลเดอร์ชื่อ '$fileName' อยู่แล้ว")
            }

            val bitmapMeta = cachedBitmapMeta
                ?: throw IOException("ไม่พบตาราง Allocation Bitmap ของ exFAT")
            val bitmapBytes = readStreamBytes(
                bitmapMeta.firstCluster,
                noFatChain = true,
                maxBytes = bitmapMeta.byteLength.toInt()
            )

            // Free previous clusters if overwriting
            if (existing != null && existing.entry.firstCluster >= 2L && existing.entry.sizeBytes > 0L) {
                val oldClusters = resolveStreamClusters(
                    existing.entry.firstCluster,
                    existing.noFatChain,
                    existing.entry.sizeBytes
                )
                for (c in oldClusters) {
                    setBitmapAllocated(bitmapBytes, c, false)
                    if (!existing.noFatChain) {
                        setFatEntry(writer, c, 0L)
                    }
                }
            }

            val neededClusters = if (content.isEmpty()) {
                0
            } else {
                (content.size + clusterSizeBytes - 1) / clusterSizeBytes
            }
            val (allocatedClusters, isContiguous) = allocateExFatClusters(
                writer = writer,
                bitmapBytes = bitmapBytes,
                count = neededClusters
            )

            // 1. Write file data clusters first
            var pos = 0
            for (c in allocatedClusters) {
                val clusBuf = ByteArray(clusterSizeBytes)
                val step = minOf(clusterSizeBytes, content.size - pos)
                if (step > 0) {
                    System.arraycopy(content, pos, clusBuf, 0, step)
                    pos += step
                }
                writeCluster(writer, c, clusBuf, SectorWritePriority.DATA_CLUSTER)
            }

            // 2. Write updated Allocation Bitmap
            writeContiguousStream(
                writer = writer,
                startCluster = bitmapMeta.firstCluster,
                data = bitmapBytes,
                priority = SectorWritePriority.PRIMARY_FAT
            )

            // 3. Update parent directory entry set
            var dirBytes = readStreamBytes(parentClus, parentNoFat, maxBytes = null)
            if (existing != null) {
                markExFatSlotsDeleted(dirBytes, existing.startSlot, existing.slotCount)
            }

            val effModMs = if (lastModifiedEpochMs > 0L) lastModifiedEpochMs else System.currentTimeMillis()
            val effCrtMs = if (createdEpochMs > 0L) createdEpochMs else effModMs
            val entrySet = buildExFatEntrySet(
                name = fileName,
                isDirectory = false,
                firstCluster = allocatedClusters.firstOrNull() ?: 0L,
                sizeBytes = content.size.toLong(),
                noFatChain = isContiguous || allocatedClusters.isEmpty(),
                modifiedMs = effModMs,
                createdMs = effCrtMs
            )
            dirBytes = insertExFatEntrySet(
                writer = writer,
                bitmapMeta = bitmapMeta,
                bitmapBytes = bitmapBytes,
                dirCluster = parentClus,
                dirNoFatChain = parentNoFat,
                dirBytes = dirBytes,
                entrySet = entrySet
            )
            writeDirectoryStream(writer, parentClus, parentNoFat, dirBytes)
        }
    }

    @Synchronized
    override fun createDirectory(path: String) {
        val norm = normalizePath(path)
        require(norm != "/") { "Root directory มีอยู่แล้ว" }
        val parentPath = parentPathOf(norm)
        val folderName = fileNameOf(norm)
        validateFileName(folderName)

        volume.executeAtomicWrite("ExFatMkdir:$folderName") { writer ->
            val (parentClus, parentNoFat) = resolveDirectoryCluster(parentPath)
            if (findItemInDirectory(parentClus, parentNoFat, folderName) != null) {
                throw IOException("มีรายการชื่อ '$folderName' อยู่แล้ว")
            }

            val bitmapMeta = cachedBitmapMeta
                ?: throw IOException("ไม่พบตาราง Allocation Bitmap ของ exFAT")
            val bitmapBytes = readStreamBytes(
                bitmapMeta.firstCluster,
                noFatChain = true,
                maxBytes = bitmapMeta.byteLength.toInt()
            )

            val (allocated, _) = allocateExFatClusters(
                writer = writer,
                bitmapBytes = bitmapBytes,
                count = 1,
                forceFatChain = true
            )
            val newDirCluster = allocated.first()
            writeCluster(writer, newDirCluster, ByteArray(clusterSizeBytes), SectorWritePriority.DIRECTORY_METADATA)

            val entrySet = buildExFatEntrySet(
                name = folderName,
                isDirectory = true,
                firstCluster = newDirCluster,
                sizeBytes = clusterSizeBytes.toLong(),
                noFatChain = false, // Using FAT chain allows growing directory smoothly
                modifiedMs = System.currentTimeMillis()
            )

            var dirBytes = readStreamBytes(parentClus, parentNoFat, maxBytes = null)
            dirBytes = insertExFatEntrySet(
                writer = writer,
                bitmapMeta = bitmapMeta,
                bitmapBytes = bitmapBytes,
                dirCluster = parentClus,
                dirNoFatChain = parentNoFat,
                dirBytes = dirBytes,
                entrySet = entrySet
            )
            writeContiguousStream(
                writer = writer,
                startCluster = bitmapMeta.firstCluster,
                data = bitmapBytes,
                priority = SectorWritePriority.PRIMARY_FAT
            )
            writeDirectoryStream(writer, parentClus, parentNoFat, dirBytes)
        }
    }

    @Synchronized
    override fun delete(path: String) {
        val norm = normalizePath(path)
        require(norm != "/") { "ไม่สามารถลบ Root directory ได้" }
        val parentPath = parentPathOf(norm)
        val name = fileNameOf(norm)

        volume.executeAtomicWrite("ExFatDelete:$name") { writer ->
            val (parentClus, parentNoFat) = resolveDirectoryCluster(parentPath)
            val item = findItemInDirectory(parentClus, parentNoFat, name)
                ?: throw IOException("ไม่พบรายการ '$name'")

            if (item.entry.isDirectory && listDirectory(norm).isNotEmpty()) {
                throw IOException("โฟลเดอร์ไม่ว่าง กรุณาลบไฟล์ด้านในก่อน")
            }

            val bitmapMeta = cachedBitmapMeta
                ?: throw IOException("ไม่พบตาราง Allocation Bitmap ของ exFAT")
            val bitmapBytes = readStreamBytes(
                bitmapMeta.firstCluster,
                noFatChain = true,
                maxBytes = bitmapMeta.byteLength.toInt()
            )

            if (item.entry.firstCluster >= 2L) {
                val lenHint = if (item.entry.isDirectory) clusterSizeBytes.toLong() else item.entry.sizeBytes
                if (lenHint > 0L || !item.noFatChain) {
                    val clusters = resolveStreamClusters(item.entry.firstCluster, item.noFatChain, lenHint)
                    for (c in clusters) {
                        setBitmapAllocated(bitmapBytes, c, false)
                        if (!item.noFatChain) {
                            setFatEntry(writer, c, 0L)
                        }
                    }
                }
            }

            writeContiguousStream(
                writer = writer,
                startCluster = bitmapMeta.firstCluster,
                data = bitmapBytes,
                priority = SectorWritePriority.PRIMARY_FAT
            )

            val dirBytes = readStreamBytes(parentClus, parentNoFat, maxBytes = null)
            markExFatSlotsDeleted(dirBytes, item.startSlot, item.slotCount)
            writeDirectoryStream(writer, parentClus, parentNoFat, dirBytes)
        }
    }

    @Synchronized
    override fun move(sourcePath: String, targetDirPath: String) {
        val srcNorm = normalizePath(sourcePath)
        val dstDirNorm = normalizePath(targetDirPath)
        require(srcNorm != "/") { "ไม่สามารถย้าย Root directory ได้" }
        val srcParent = parentPathOf(srcNorm)
        val itemName = fileNameOf(srcNorm)
        if (srcParent.equals(dstDirNorm, ignoreCase = true)) {
            return
        }
        if (dstDirNorm.equals(srcNorm, ignoreCase = true) ||
            dstDirNorm.lowercase().startsWith("${srcNorm.lowercase()}/")
        ) {
            throw IOException("ไม่สามารถย้ายโฟลเดอร์ '$itemName' เข้าไปในตัวมันเองได้")
        }

        volume.executeAtomicWrite("ExFatMove:$itemName") { writer ->
            val (srcParentClus, srcParentNoFat) = resolveDirectoryCluster(srcParent)
            val (dstDirClus, dstDirNoFat) = resolveDirectoryCluster(dstDirNorm)

            val item = findItemInDirectory(srcParentClus, srcParentNoFat, itemName)
                ?: throw IOException("ไม่พบรายการ '$itemName'")

            if (findItemInDirectory(dstDirClus, dstDirNoFat, itemName) != null) {
                throw IOException("มีไฟล์หรือโฟลเดอร์ชื่อ '$itemName' อยู่ในโฟลเดอร์ปลายทางแล้ว")
            }

            val bitmapMeta = cachedBitmapMeta
                ?: throw IOException("ไม่พบตาราง Allocation Bitmap ของ exFAT")
            val bitmapBytes = readStreamBytes(
                bitmapMeta.firstCluster,
                noFatChain = true,
                maxBytes = bitmapMeta.byteLength.toInt()
            )

            // Copy exact raw exFAT directory entry set (preserves timestamps, flags, dataLen, validDataLen, checksum)
            val srcDirBytes = readStreamBytes(srcParentClus, srcParentNoFat, maxBytes = null)
            val rawEntrySet = srcDirBytes.copyOfRange(
                item.startSlot * 32,
                (item.startSlot + item.slotCount) * 32
            )

            // 1. Insert entry set into destination directory
            var dstDirBytes = readStreamBytes(dstDirClus, dstDirNoFat, maxBytes = null)
            dstDirBytes = insertExFatEntrySet(
                writer = writer,
                bitmapMeta = bitmapMeta,
                bitmapBytes = bitmapBytes,
                dirCluster = dstDirClus,
                dirNoFatChain = dstDirNoFat,
                dirBytes = dstDirBytes,
                entrySet = rawEntrySet
            )
            writeDirectoryStream(writer, dstDirClus, dstDirNoFat, dstDirBytes)

            // 2. Mark old entry set deleted in source parent
            markExFatSlotsDeleted(srcDirBytes, item.startSlot, item.slotCount)
            writeDirectoryStream(writer, srcParentClus, srcParentNoFat, srcDirBytes)
        }
    }

    @Synchronized
    override fun rename(sourcePath: String, newName: String) {
        val srcNorm = normalizePath(sourcePath)
        require(srcNorm != "/") { "ไม่สามารถเปลี่ยนชื่อ Root directory ได้" }
        val cleanNew = newName.trim()
        require(cleanNew.isNotEmpty() && cleanNew != "." && cleanNew != "..") {
            "ชื่อใหม่ไม่ถูกต้อง"
        }
        require(cleanNew.length <= 255) { "ชื่อไฟล์ต้องไม่เกิน 255 ตัวอักษร" }
        require(!cleanNew.any { it in "/\\:*?\"<>|" || it.code < 0x20 }) {
            "ชื่อไฟล์มีอักขระต้องห้าม (/ \\ : * ? \" < > |)"
        }

        val parentPath = parentPathOf(srcNorm)
        val oldName = fileNameOf(srcNorm)
        if (oldName == cleanNew) return

        volume.executeAtomicWrite("ExFatRename:$oldName->$cleanNew") { writer ->
            val (parentClus, parentNoFat) = resolveDirectoryCluster(parentPath)
            val item = findItemInDirectory(parentClus, parentNoFat, oldName)
                ?: throw IOException("ไม่พบรายการ '$oldName'")

            val isCaseOnlyChange = oldName.equals(cleanNew, ignoreCase = true)
            if (!isCaseOnlyChange && findItemInDirectory(parentClus, parentNoFat, cleanNew) != null) {
                throw IOException("มีไฟล์หรือโฟลเดอร์ชื่อ '$cleanNew' อยู่ในโฟลเดอร์นี้แล้ว")
            }

            val bitmapMeta = cachedBitmapMeta
                ?: throw IOException("ไม่พบตาราง Allocation Bitmap ของ exFAT")
            val bitmapBytes = readStreamBytes(
                bitmapMeta.firstCluster,
                noFatChain = true,
                maxBytes = bitmapMeta.byteLength.toInt()
            )

            var dirBytes = readStreamBytes(parentClus, parentNoFat, maxBytes = null)
            markExFatSlotsDeleted(dirBytes, item.startSlot, item.slotCount)

            val newEntrySet = buildExFatEntrySet(
                name = cleanNew,
                isDirectory = item.entry.isDirectory,
                firstCluster = item.entry.firstCluster,
                sizeBytes = item.entry.sizeBytes,
                noFatChain = item.noFatChain,
                modifiedMs = item.entry.lastModifiedEpochMs,
                createdMs = item.entry.createdEpochMs
            )
            dirBytes = insertExFatEntrySet(
                writer = writer,
                bitmapMeta = bitmapMeta,
                bitmapBytes = bitmapBytes,
                dirCluster = parentClus,
                dirNoFatChain = parentNoFat,
                dirBytes = dirBytes,
                entrySet = newEntrySet
            )
            writeDirectoryStream(writer, parentClus, parentNoFat, dirBytes)
        }
    }

    @Synchronized
    override fun inspectIntegrity(): FatHealthReport {
        // Verify Primary Boot Region (sector 0) matches Backup Boot Region (logical sector 12)
        val boot0 = volume.readPlainSector(partitionStartSector512)
        val backupBoot512 = partitionStartSector512 + (12L * subSectorsPerLogical)
        val boot12 = volume.readPlainSector(backupBoot512)
        val bootMirrorsMatch = boot0.contentEquals(boot12)

        val bitmapMeta = cachedBitmapMeta
        var freeClusters = 0L
        if (bitmapMeta != null) {
            val bm = readStreamBytes(bitmapMeta.firstCluster, true, bitmapMeta.byteLength.toInt())
            for (c in 2L until (totalClusters + 2L)) {
                if (!isBitmapAllocated(bm, c)) freeClusters++
            }
        }

        var filesCount = 0
        var dirsCount = 0
        var invalidChains = 0
        val visited = HashSet<String>()

        fun walk(dirClus: Long, noFat: Boolean, path: String) {
            if (!visited.add(path)) return
            val raw = runCatching { readStreamBytes(dirClus, noFat, null) }.getOrNull() ?: run {
                invalidChains++
                return
            }
            for (item in parseDirectory(raw, path)) {
                if (item.entry.isDirectory) {
                    dirsCount++
                    walk(item.entry.firstCluster, item.noFatChain, item.entry.path)
                } else {
                    filesCount++
                }
            }
        }
        walk(rootDirCluster, false, "/")

        return FatHealthReport(
            fsKind = FileSystemKind.EXFAT,
            volumeLabel = cachedVolumeLabel,
            totalCapacityBytes = totalClusters * clusterSizeBytes,
            freeSpaceBytes = freeClusters * clusterSizeBytes,
            clusterSizeBytes = clusterSizeBytes,
            totalClusters = totalClusters,
            fatMirrorsMatch = bootMirrorsMatch,
            crossLinkedClusters = 0,
            invalidChainEntries = invalidChains,
            totalFiles = filesCount,
            totalDirectories = dirsCount
        )
    }

    @Synchronized
    override fun syncFatMirrors() {
        volume.executeAtomicWrite("SyncExFatBackupBoot") { writer ->
            val bootRegion512 = 12 * subSectorsPerLogical
            for (i in 0 until bootRegion512) {
                val sec = writer.readSector(partitionStartSector512 + i)
                writer.writeSector(
                    partitionStartSector512 + bootRegion512 + i,
                    sec,
                    SectorWritePriority.MIRROR_FAT
                )
            }
        }
    }

    // ---- Internal ExFAT Helpers ----

    private fun resolveDirectoryCluster(normPath: String): Pair<Long, Boolean> {
        if (normPath == "/") return rootDirCluster to false
        val parts = normPath.trim('/').split('/').filter { it.isNotEmpty() }
        var curClus = rootDirCluster
        var curNoFat = false
        var built = ""
        for (part in parts) {
            built += "/$part"
            val found = findItemInDirectory(curClus, curNoFat, part)
                ?: throw IOException("ไม่พบโฟลเดอร์: $built")
            if (!found.entry.isDirectory || found.entry.firstCluster < 2L) {
                throw IOException("$built ไม่ใช่โฟลเดอร์")
            }
            curClus = found.entry.firstCluster
            curNoFat = found.noFatChain
        }
        return curClus to curNoFat
    }

    private fun locateItem(normPath: String): Pair<Pair<Long, Boolean>, ExFatSlotItem>? {
        if (normPath == "/") return null
        val parentRef = resolveDirectoryCluster(parentPathOf(normPath))
        val item = findItemInDirectory(parentRef.first, parentRef.second, fileNameOf(normPath))
            ?: return null
        return parentRef to item
    }

    private fun findItemInDirectory(
        dirCluster: Long,
        noFatChain: Boolean,
        targetName: String
    ): ExFatSlotItem? {
        val raw = readStreamBytes(dirCluster, noFatChain, maxBytes = null)
        return parseDirectory(raw, "/")
            .firstOrNull { it.entry.name.equals(targetName, ignoreCase = true) }
    }

    private fun parseDirectory(rawDir: ByteArray, dirPath: String): List<ExFatSlotItem> {
        val out = ArrayList<ExFatSlotItem>()
        val totalSlots = rawDir.size / 32
        val bb = ByteBuffer.wrap(rawDir).order(ByteOrder.LITTLE_ENDIAN)
        var slot = 0

        while (slot < totalSlots) {
            val off = slot * 32
            val type = rawDir[off].toInt() and 0xFF
            if (type == 0x00) break
            if (type != ENTRY_FILE) {
                slot++
                continue
            }

            val secondaryCount = rawDir[off + 1].toInt() and 0xFF
            if (secondaryCount < 2 || slot + secondaryCount >= totalSlots) {
                slot++
                continue
            }

            val streamOff = (slot + 1) * 32
            if ((rawDir[streamOff].toInt() and 0xFF) != ENTRY_STREAM_EXT) {
                slot++
                continue
            }

            val attr = bb.getShort(off + 4).toInt() and 0xFFFF
            val createTimestamp = bb.getInt(off + 8)
            val modTimestamp = bb.getInt(off + 12)
            val secFlags = rawDir[streamOff + 1].toInt() and 0xFF
            val nameLen = rawDir[streamOff + 3].toInt() and 0xFF
            val validDataLen = bb.getLong(streamOff + 8)
            val firstClus = bb.getInt(streamOff + 20).toLong() and 0xFFFFFFFFL
            val dataLen = bb.getLong(streamOff + 24)

            val nameBuilder = StringBuilder(nameLen)
            for (s in 2..secondaryCount) {
                val fnOff = (slot + s) * 32
                if ((rawDir[fnOff].toInt() and 0xFF) != ENTRY_FILE_NAME) break
                for (c in 0 until 15) {
                    if (nameBuilder.length >= nameLen) break
                    val ch = bb.getShort(fnOff + 2 + c * 2).toInt().toChar()
                    if (ch == '\u0000') break
                    nameBuilder.append(ch)
                }
            }

            val finalName = nameBuilder.toString()
            if (finalName.isNotEmpty()) {
                val isDir = (attr and ATTR_DIRECTORY) != 0
                val fullPath = if (dirPath == "/") "/$finalName" else "$dirPath/$finalName"
                val noFat = (secFlags and FLAG_NO_FAT_CHAIN) != 0
                val modMs = if (modTimestamp != 0) decodeExFatTimestamp(modTimestamp) else 0L
                val crtMs = if (createTimestamp != 0) decodeExFatTimestamp(createTimestamp) else modMs
                out.add(
                    ExFatSlotItem(
                        entry = VaultFileEntry(
                            name = finalName,
                            path = fullPath,
                            isDirectory = isDir,
                            sizeBytes = if (isDir) dataLen else validDataLen,
                            lastModifiedEpochMs = modMs,
                            firstCluster = firstClus,
                            createdEpochMs = crtMs
                        ),
                        startSlot = slot,
                        slotCount = secondaryCount + 1,
                        noFatChain = noFat
                    )
                )
            }
            slot += secondaryCount + 1
        }
        return out
    }

    private fun buildExFatEntrySet(
        name: String,
        isDirectory: Boolean,
        firstCluster: Long,
        sizeBytes: Long,
        noFatChain: Boolean,
        modifiedMs: Long,
        createdMs: Long = modifiedMs
    ): ByteArray {
        val chars = name.toCharArray()
        val nameSlots = (chars.size + 14) / 15
        val secondaryCount = 1 + nameSlots
        val totalSlots = 1 + secondaryCount
        val setBytes = ByteArray(totalSlots * 32)
        val bb = ByteBuffer.wrap(setBytes).order(ByteOrder.LITTLE_ENDIAN)

        // Slot 0: File Directory Entry (0x85)
        setBytes[0] = ENTRY_FILE.toByte()
        setBytes[1] = secondaryCount.toByte()
        bb.putShort(4, (if (isDirectory) ATTR_DIRECTORY else ATTR_ARCHIVE).toShort())
        val crtTs = encodeExFatTimestamp(if (createdMs > 0L) createdMs else modifiedMs)
        val modTs = encodeExFatTimestamp(modifiedMs)
        bb.putInt(8, crtTs)
        bb.putInt(12, modTs)
        bb.putInt(16, modTs)

        // Slot 1: Stream Extension (0xC0)
        val sOff = 32
        setBytes[sOff] = ENTRY_STREAM_EXT.toByte()
        val flags = if (sizeBytes == 0L && !isDirectory) {
            0
        } else if (noFatChain) {
            FLAG_ALLOC_POSSIBLE or FLAG_NO_FAT_CHAIN
        } else {
            FLAG_ALLOC_POSSIBLE
        }
        setBytes[sOff + 1] = flags.toByte()
        setBytes[sOff + 3] = chars.size.toByte()
        bb.putShort(sOff + 4, computeExFatNameHash(chars).toShort())
        bb.putLong(sOff + 8, sizeBytes)
        bb.putInt(sOff + 20, if (sizeBytes == 0L && !isDirectory) 0 else firstCluster.toInt())
        bb.putLong(sOff + 24, sizeBytes)

        // Slots 2..N: File Name Extension (0xC1)
        var charIdx = 0
        for (n in 0 until nameSlots) {
            val nOff = (2 + n) * 32
            setBytes[nOff] = ENTRY_FILE_NAME.toByte()
            setBytes[nOff + 1] = 0
            for (c in 0 until 15) {
                val code = if (charIdx < chars.size) chars[charIdx++].code else 0x0000
                bb.putShort(nOff + 2 + c * 2, code.toShort())
            }
        }

        // Compute SetChecksum over all bytes skipping bytes 2..3 of Slot 0
        val setChecksum = computeEntrySetChecksum(setBytes)
        bb.putShort(2, setChecksum.toShort())
        return setBytes
    }

    private fun insertExFatEntrySet(
        writer: GuardedVeraCryptVolume.StagedVolumeWriter,
        bitmapMeta: BitmapMeta,
        bitmapBytes: ByteArray,
        dirCluster: Long,
        dirNoFatChain: Boolean,
        dirBytes: ByteArray,
        entrySet: ByteArray
    ): ByteArray {
        val neededSlots = entrySet.size / 32
        var working = dirBytes
        var startSlot = findFreeExFatSlots(working, neededSlots)

        if (startSlot < 0) {
            if (dirNoFatChain) {
                throw IOException("โฟลเดอร์ exFAT แบบ Contiguous เต็มแล้ว")
            }
            val chain = getFatClusterChain(dirCluster)
            val (newAlloc, _) = allocateExFatClusters(writer, bitmapBytes, 1, forceFatChain = true)
            val nextClus = newAlloc.first()
            setFatEntry(writer, chain.last(), nextClus)
            setFatEntry(writer, nextClus, 0xFFFFFFFFL)
            val zeroClus = ByteArray(clusterSizeBytes)
            writeCluster(writer, nextClus, zeroClus, SectorWritePriority.DIRECTORY_METADATA)
            writeContiguousStream(
                writer = writer,
                startCluster = bitmapMeta.firstCluster,
                data = bitmapBytes,
                priority = SectorWritePriority.PRIMARY_FAT
            )
            working = working + zeroClus
            startSlot = findFreeExFatSlots(working, neededSlots)
            check(startSlot >= 0)
        }

        System.arraycopy(entrySet, 0, working, startSlot * 32, entrySet.size)
        return working
    }

    private fun findFreeExFatSlots(dirBytes: ByteArray, neededSlots: Int): Int {
        val totalSlots = dirBytes.size / 32
        var runStart = -1
        var runLen = 0
        for (i in 0 until totalSlots) {
            val type = dirBytes[i * 32].toInt() and 0xFF
            if (type == 0x00 || (type and 0x80) == 0) { // Unused (0x00) or deleted (high bit 0)
                if (runStart < 0) runStart = i
                runLen++
                if (runLen >= neededSlots) return runStart
            } else {
                runStart = -1
                runLen = 0
            }
        }
        return -1
    }

    private fun markExFatSlotsDeleted(dirBytes: ByteArray, startSlot: Int, slotCount: Int) {
        for (i in 0 until slotCount) {
            val off = (startSlot + i) * 32
            dirBytes[off] = (dirBytes[off].toInt() and 0x7F).toByte()
        }
    }

    private fun readStreamBytes(startCluster: Long, noFatChain: Boolean, maxBytes: Int?): ByteArray {
        val clusters = if (noFatChain) {
            val bytesToRead = maxBytes ?: clusterSizeBytes
            val count = ((bytesToRead + clusterSizeBytes - 1) / clusterSizeBytes).coerceAtLeast(1)
            (0 until count).map { startCluster + it }
        } else {
            getFatClusterChain(startCluster)
        }

        val totalBufBytes = maxBytes ?: (clusters.size * clusterSizeBytes)
        val out = ByteArray(totalBufBytes)
        val maxClustersPerRead = (256 * 1024 / clusterSizeBytes).coerceAtLeast(1)
        var copied = 0
        var i = 0
        while (i < clusters.size && copied < out.size) {
            val startClus = clusters[i]
            var runLen = 1
            while (i + runLen < clusters.size &&
                runLen < maxClustersPerRead &&
                clusters[i + runLen] == startClus + runLen.toLong() &&
                copied + runLen * clusterSizeBytes < out.size
            ) {
                runLen++
            }
            val runData = readContiguousClusters(startClus, runLen)
            val step = minOf(runData.size, out.size - copied)
            System.arraycopy(runData, 0, out, copied, step)
            copied += step
            i += runLen
        }
        return out
    }

    private fun resolveStreamClusters(startCluster: Long, noFatChain: Boolean, byteLength: Long): List<Long> {
        if (startCluster < 2L) return emptyList()
        return if (noFatChain) {
            val count = ((byteLength + clusterSizeBytes - 1L) / clusterSizeBytes).toInt()
            (0 until count).map { startCluster + it }
        } else {
            getFatClusterChain(startCluster)
        }
    }

    private fun writeContiguousStream(
        writer: GuardedVeraCryptVolume.StagedVolumeWriter,
        startCluster: Long,
        data: ByteArray,
        priority: SectorWritePriority
    ) {
        val clusterCount = (data.size + clusterSizeBytes - 1) / clusterSizeBytes
        for (i in 0 until clusterCount) {
            val clusBuf = ByteArray(clusterSizeBytes)
            val off = i * clusterSizeBytes
            val len = minOf(clusterSizeBytes, data.size - off)
            if (len > 0) System.arraycopy(data, off, clusBuf, 0, len)
            writeCluster(writer, startCluster + i, clusBuf, priority)
        }
    }

    private fun writeDirectoryStream(
        writer: GuardedVeraCryptVolume.StagedVolumeWriter,
        dirCluster: Long,
        noFatChain: Boolean,
        dirBytes: ByteArray
    ) {
        val clusters = if (noFatChain) {
            val count = dirBytes.size / clusterSizeBytes
            (0 until count).map { dirCluster + it }
        } else {
            getFatClusterChain(dirCluster)
        }
        require(dirBytes.size == clusters.size * clusterSizeBytes)
        for ((idx, c) in clusters.withIndex()) {
            val chunk = dirBytes.copyOfRange(idx * clusterSizeBytes, (idx + 1) * clusterSizeBytes)
            writeCluster(writer, c, chunk, SectorWritePriority.DIRECTORY_METADATA)
        }
    }

    private fun allocateExFatClusters(
        writer: GuardedVeraCryptVolume.StagedVolumeWriter,
        bitmapBytes: ByteArray,
        count: Int,
        forceFatChain: Boolean = false
    ): Pair<List<Long>, Boolean> {
        if (count <= 0) return emptyList<Long>() to true
        val allocated = ArrayList<Long>(count)
        for (c in 2L until (totalClusters + 2L)) {
            if (!isBitmapAllocated(bitmapBytes, c)) {
                allocated.add(c)
                if (allocated.size == count) break
            }
        }
        if (allocated.size < count) {
            throw IOException("พื้นที่ว่างในคอนเทนเนอร์ exFAT ไม่เพียงพอ")
        }

        for (c in allocated) {
            setBitmapAllocated(bitmapBytes, c, true)
        }

        var contiguous = !forceFatChain
        for (i in 0 until allocated.size - 1) {
            if (allocated[i + 1] != allocated[i] + 1L) {
                contiguous = false
                break
            }
        }

        if (!contiguous) {
            for (i in 0 until allocated.size - 1) {
                setFatEntry(writer, allocated[i], allocated[i + 1])
            }
            setFatEntry(writer, allocated.last(), 0xFFFFFFFFL)
        } else if (forceFatChain) {
            setFatEntry(writer, allocated.last(), 0xFFFFFFFFL)
        }
        return allocated to contiguous
    }

    private fun isBitmapAllocated(bitmap: ByteArray, cluster: Long): Boolean {
        val bitIndex = (cluster - 2L).toInt()
        val byteIdx = bitIndex ushr 3
        val bitMask = 1 shl (bitIndex and 7)
        if (byteIdx >= bitmap.size) return true
        return (bitmap[byteIdx].toInt() and bitMask) != 0
    }

    private fun setBitmapAllocated(bitmap: ByteArray, cluster: Long, allocated: Boolean) {
        val bitIndex = (cluster - 2L).toInt()
        val byteIdx = bitIndex ushr 3
        val bitMask = 1 shl (bitIndex and 7)
        if (byteIdx < bitmap.size) {
            bitmap[byteIdx] = if (allocated) {
                (bitmap[byteIdx].toInt() or bitMask).toByte()
            } else {
                (bitmap[byteIdx].toInt() and bitMask.inv()).toByte()
            }
        }
    }

    private fun clusterToFirstSector512(cluster: Long): Long {
        require(cluster in 2L until (totalClusters + 2L)) { "Invalid exFAT cluster $cluster" }
        val logSec = clusterHeapOffsetLogSec + ((cluster - 2L) * logicalSectorsPerCluster)
        return partitionStartSector512 + (logSec * subSectorsPerLogical)
    }

    private fun readCluster(cluster: Long): ByteArray = readContiguousClusters(cluster, 1)

    private fun readContiguousClusters(startCluster: Long, clusterCount: Int): ByteArray {
        val start512 = clusterToFirstSector512(startCluster)
        return volume.readPlainSectors(start512, clusterCount * (clusterSizeBytes / 512))
    }

    private fun writeCluster(
        writer: GuardedVeraCryptVolume.StagedVolumeWriter,
        cluster: Long,
        data: ByteArray,
        priority: SectorWritePriority
    ) {
        val start512 = clusterToFirstSector512(cluster)
        val sectors = clusterSizeBytes / 512
        for (i in 0 until sectors) {
            writer.writeSector(start512 + i, data.copyOfRange(i * 512, (i + 1) * 512), priority)
        }
    }

    private fun getFatClusterChain(startCluster: Long): List<Long> {
        val chain = ArrayList<Long>()
        val seen = HashSet<Long>()
        var cur = startCluster
        val fatBase512 = partitionStartSector512 + (fatOffsetLogSec * subSectorsPerLogical)
        while (true) {
            if (cur < 2L || cur >= totalClusters + 2L) {
                throw IOException("exFAT cluster out of bounds: $cur")
            }
            if (!seen.add(cur)) throw IOException("exFAT cluster loop at $cur")
            chain.add(cur)

            val byteOff = cur * 4L
            val sec = volume.readPlainSector(fatBase512 + (byteOff / 512L))
            val inSec = (byteOff % 512L).toInt()
            val next = ByteBuffer.wrap(sec).order(ByteOrder.LITTLE_ENDIAN).getInt(inSec).toLong() and 0xFFFFFFFFL
            if (next >= 0xFFFFFFF8L) break
            if (next == 0L || next == 0xFFFFFFF7L) {
                throw IOException("exFAT broken chain at $cur -> $next")
            }
            cur = next
        }
        return chain
    }

    private fun setFatEntry(
        writer: GuardedVeraCryptVolume.StagedVolumeWriter,
        cluster: Long,
        value: Long
    ) {
        val fatBase512 = partitionStartSector512 + (fatOffsetLogSec * subSectorsPerLogical)
        val byteOff = cluster * 4L
        val secIdx = fatBase512 + (byteOff / 512L)
        val inSec = (byteOff % 512L).toInt()
        val sec = writer.readSector(secIdx)
        ByteBuffer.wrap(sec).order(ByteOrder.LITTLE_ENDIAN).putInt(inSec, value.toInt())
        writer.writeSector(secIdx, sec, SectorWritePriority.PRIMARY_FAT)
    }

    private fun computeEntrySetChecksum(entrySet: ByteArray): Int {
        var checksum = 0
        for (i in entrySet.indices) {
            if (i == 2 || i == 3) continue
            val b = entrySet[i].toInt() and 0xFF
            checksum = (((checksum and 1) shl 15) or (checksum ushr 1)) + b
            checksum = checksum and 0xFFFF
        }
        return checksum
    }

    /**
     * Standard ASCII/Latin case-insensitive hash for exFAT NameHash; preserves non-ASCII (e.g. Thai) code units directly.
     */
    private fun computeExFatNameHash(chars: CharArray): Int {
        var hash = 0
        for (ch in chars) {
            val upper = if (ch in 'a'..'z') (ch.code - 32) else ch.uppercaseChar().code
            val lo = upper and 0xFF
            val hi = (upper ushr 8) and 0xFF
            hash = (((hash and 1) shl 15) or (hash ushr 1)) + lo
            hash = hash and 0xFFFF
            hash = (((hash and 1) shl 15) or (hash ushr 1)) + hi
            hash = hash and 0xFFFF
        }
        return hash
    }

    private fun decodeExFatTimestamp(ts: Int): Long {
        val second = (ts and 0x1F) * 2
        val minute = (ts ushr 5) and 0x3F
        val hour = (ts ushr 11) and 0x1F
        val day = ((ts ushr 16) and 0x1F).coerceIn(1, 31)
        val month = (((ts ushr 21) and 0x0F).coerceIn(1, 12)) - 1
        val year = ((ts ushr 25) and 0x7F) + 1980
        return Calendar.getInstance().apply {
            set(year, month, day, hour.coerceIn(0, 23), minute.coerceIn(0, 59), second.coerceIn(0, 59))
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }

    private fun encodeExFatTimestamp(epochMs: Long): Int {
        val cal = Calendar.getInstance().apply { timeInMillis = epochMs }
        val year = (cal.get(Calendar.YEAR) - 1980).coerceIn(0, 127)
        val month = cal.get(Calendar.MONTH) + 1
        val day = cal.get(Calendar.DAY_OF_MONTH)
        val hour = cal.get(Calendar.HOUR_OF_DAY)
        val minute = cal.get(Calendar.MINUTE)
        val second = cal.get(Calendar.SECOND) / 2
        return (year shl 25) or (month shl 21) or (day shl 16) or (hour shl 11) or (minute shl 5) or second
    }

    private fun normalizePath(path: String): String {
        val parts = path.replace('\\', '/').split('/').filter { it.isNotEmpty() && it != "." }
        return if (parts.isEmpty()) "/" else "/" + parts.joinToString("/")
    }

    private fun parentPathOf(normPath: String): String {
        val idx = normPath.lastIndexOf('/')
        return if (idx <= 0) "/" else normPath.substring(0, idx)
    }

    private fun fileNameOf(normPath: String): String = normPath.substringAfterLast('/')

    private fun validateFileName(name: String) {
        require(name.isNotBlank() && name != "." && name != "..") { "ชื่อไฟล์ไม่ถูกต้อง" }
        require(name.length <= 255) { "ชื่อไฟล์ยาวเกิน 255 ตัวอักษร" }
        val forbidden = charArrayOf('/', '\\', ':', '*', '?', '"', '<', '>', '|')
        require(forbidden.none { it in name }) { "ชื่อไฟล์มีอักขระต้องห้าม" }
    }
}
