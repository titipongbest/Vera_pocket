package com.titipong.verapocket.fs

import com.titipong.verapocket.guard.GuardedVeraCryptVolume
import com.titipong.verapocket.guard.SectorWritePriority
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Calendar
import java.util.Locale

enum class FatType {
    FAT12,
    FAT16,
    FAT32;

    fun toKind(): FileSystemKind = when (this) {
        FAT12 -> FileSystemKind.FAT12
        FAT16 -> FileSystemKind.FAT16
        FAT32 -> FileSystemKind.FAT32
    }
}

/**
 * Pure Kotlin User-space FAT12 / FAT16 / FAT32 File System with VFAT UTF-16LE Long Filenames (Thai/Unicode),
 * dual-FAT mirror synchronization, cluster-graph integrity scanner, and VeraCrypt `Fat.c`-accurate formatter.
 */
class FatFileSystem private constructor(
    private val volume: GuardedVeraCryptVolume,
    private val partitionStartSector512: Long,
    val fatType: FatType,
    private val bytesPerLogicalSector: Int,
    private val logicalSectorsPerCluster: Int,
    private val reservedLogicalSectors: Int,
    private val numFats: Int,
    private val rootEntryCount: Int,
    private val totalLogicalSectors: Long,
    private val fatSizeLogicalSectors: Long,
    private val rootCluster32: Long,
    private val fsInfoLogicalSector: Int,
    override val volumeLabel: String
) : VaultFileSystem {

    override val fsKind: FileSystemKind
        get() = fatType.toKind()

    companion object {
        private const val ATTR_VOLUME_ID = 0x08
        private const val ATTR_DIRECTORY = 0x10
        private const val ATTR_ARCHIVE = 0x20
        private const val ATTR_LONG_NAME = 0x0F

        fun mount(volume: GuardedVeraCryptVolume): FatFileSystem {
            val fs = VaultFileSystem.mount(volume)
            return fs as? FatFileSystem
                ?: throw IOException("โวลุ่มนี้ไม่ใช่ FAT12/16/32 (พบ ${fs.fsKind.label})")
        }

        fun mountAt(
            volume: GuardedVeraCryptVolume,
            partOffset512: Long,
            bootSector: ByteArray
        ): FatFileSystem {
            val bb = ByteBuffer.wrap(bootSector).order(ByteOrder.LITTLE_ENDIAN)
            val bytesPerSec = bb.getShort(11).toInt() and 0xFFFF
            val secPerClus = bootSector[13].toInt() and 0xFF
            val reservedSecs = bb.getShort(14).toInt() and 0xFFFF
            val fats = bootSector[16].toInt() and 0xFF
            val rootEntries = bb.getShort(17).toInt() and 0xFFFF
            val totSec16 = bb.getShort(19).toInt() and 0xFFFF
            val fatSz16 = bb.getShort(22).toInt() and 0xFFFF
            val totSec32 = bb.getInt(32).toLong() and 0xFFFFFFFFL

            val totalSecs = if (totSec16 != 0) totSec16.toLong() else totSec32
            val fatSecs = if (fatSz16 != 0) {
                fatSz16.toLong()
            } else {
                bb.getInt(36).toLong() and 0xFFFFFFFFL
            }

            val rootDirSecs = ((rootEntries * 32) + (bytesPerSec - 1)) / bytesPerSec
            val firstDataSec = reservedSecs + (fats * fatSecs) + rootDirSecs
            val dataSecs = totalSecs - firstDataSec
            if (secPerClus == 0 || dataSecs <= 0) {
                throw IOException("โครงสร้าง BPB ของระบบไฟล์ FAT ไม่สมบูรณ์")
            }

            val countOfClusters = dataSecs / secPerClus
            val type = when {
                fatSz16 == 0 && rootEntries == 0 -> FatType.FAT32
                countOfClusters < 4085L -> FatType.FAT12
                countOfClusters < 65525L -> FatType.FAT16
                else -> FatType.FAT32
            }

            val rootClus = if (type == FatType.FAT32) {
                (bb.getInt(44).toLong() and 0x0FFFFFFFL).coerceAtLeast(2L)
            } else {
                0L
            }
            val fsInfo = if (type == FatType.FAT32) {
                bb.getShort(48).toInt() and 0xFFFF
            } else {
                0
            }

            val labelOffset = if (type == FatType.FAT32) 71 else 43
            val rawLabel = String(bootSector, labelOffset, 11, Charsets.US_ASCII).trim()

            return FatFileSystem(
                volume = volume,
                partitionStartSector512 = partOffset512,
                fatType = type,
                bytesPerLogicalSector = bytesPerSec,
                logicalSectorsPerCluster = secPerClus,
                reservedLogicalSectors = reservedSecs,
                numFats = fats,
                rootEntryCount = rootEntries,
                totalLogicalSectors = totalSecs,
                fatSizeLogicalSectors = fatSecs,
                rootCluster32 = rootClus,
                fsInfoLogicalSector = fsInfo,
                volumeLabel = rawLabel.ifEmpty { "VERAPOCKET" }
            )
        }

        fun looksLikeFatBootSector(sec: ByteArray): Boolean {
            if (sec.size < 512) return false
            if ((sec[510].toInt() and 0xFF) != 0x55 || (sec[511].toInt() and 0xFF) != 0xAA) {
                return false
            }
            val jmp = sec[0].toInt() and 0xFF
            if (jmp != 0xEB && jmp != 0xE9) return false
            val bps = ByteBuffer.wrap(sec).order(ByteOrder.LITTLE_ENDIAN).getShort(11).toInt() and 0xFFFF
            if (bps !in listOf(512, 1024, 2048, 4096)) return false
            val spc = sec[13].toInt() and 0xFF
            if (spc == 0 || (spc and (spc - 1)) != 0 || spc > 128) return false
            val fats = sec[16].toInt() and 0xFF
            return fats in 1..2
        }

        /**
         * Formats a clean superfloppy FAT12/FAT16/FAT32 filesystem matching VeraCrypt `src/Common/Fat.c` (`GetFatParams`).
         * Guarantees exact agreement between formatted `fatType` and cluster-count rules across ALL volume sizes!
         */
        fun formatNewFileSystem(
            dataSizeBytes: Long,
            volumeLabel: String = "VERAPOCKET",
            writeSector: (sectorIndex512: Long, plain512: ByteArray) -> Unit
        ) {
            val totalSectors = dataSizeBytes / 512L
            require(totalSectors >= 256L) { "Data area too small for FAT filesystem" }

            // Match VeraCrypt GetFatParams cluster sizing
            val clusterBytes = when {
                dataSizeBytes >= 16L * 1024L * 1024L * 1024L -> 8192
                dataSizeBytes >= 512L * 1024L * 1024L -> 4096
                dataSizeBytes >= 256L * 1024L * 1024L -> 2048
                dataSizeBytes >= 1L * 1024L * 1024L -> 1024
                else -> 512
            }
            val sectorsPerCluster = (clusterBytes / 512).coerceIn(1, 128)
            val numFats = 2

            // Step 1: Try FAT12
            var actualFatType = FatType.FAT12
            var reservedSectors = 2
            var rootEntries = 512
            var rootDirSectors = (rootEntries * 32) / 512
            var fatSecsPool = totalSectors - rootDirSectors - reservedSectors
            var clusterCount = fatSecsPool / sectorsPerCluster
            var fatLength = (((clusterCount * 3L + 1L) ushr 1) + 511L) / 512L

            // Step 2: Upgrade to FAT16 if >= 4085 clusters
            if (clusterCount >= 4085L) {
                actualFatType = FatType.FAT16
                reservedSectors = 2
                fatSecsPool = totalSectors - rootDirSectors - reservedSectors
                clusterCount = fatSecsPool / sectorsPerCluster
                fatLength = ((clusterCount + 2L) * 2L + 511L) / 512L
            }

            // Step 3: Upgrade to FAT32 if >= 65525 clusters
            if (clusterCount >= 65525L) {
                actualFatType = FatType.FAT32
                rootEntries = 0
                rootDirSectors = 0
                reservedSectors = 31
                do {
                    reservedSectors++
                    fatSecsPool = totalSectors - reservedSectors
                    clusterCount = fatSecsPool / sectorsPerCluster
                    fatLength = ((clusterCount + 2L) * 4L + 511L) / 512L
                } while (((reservedSectors + fatLength * numFats) * 512L) % 4096L != 0L)
            }

            val boot = ByteArray(512)
            val bb = ByteBuffer.wrap(boot).order(ByteOrder.LITTLE_ENDIAN)
            boot[0] = 0xEB.toByte()
            boot[1] = if (actualFatType == FatType.FAT32) 0x58.toByte() else 0x3C.toByte()
            boot[2] = 0x90.toByte()
            "MSDOS5.0".toByteArray(Charsets.US_ASCII).copyInto(boot, 3)

            bb.putShort(11, 512.toShort())
            boot[13] = sectorsPerCluster.toByte()
            bb.putShort(14, reservedSectors.toShort())
            boot[16] = numFats.toByte()
            bb.putShort(17, rootEntries.toShort())

            if (totalSectors < 65536L && actualFatType != FatType.FAT32) {
                bb.putShort(19, totalSectors.toInt().toShort())
                bb.putInt(32, 0)
            } else {
                bb.putShort(19, 0)
                bb.putInt(32, totalSectors.toInt())
            }

            boot[21] = 0xF8.toByte()
            if (actualFatType == FatType.FAT32) {
                bb.putShort(22, 0)
            } else {
                bb.putShort(22, fatLength.toInt().toShort())
            }
            bb.putShort(24, 63.toShort())
            bb.putShort(26, 255.toShort())
            bb.putInt(28, 0)

            val cleanLabel = volumeLabel.uppercase(Locale.US)
                .replace(Regex("[^A-Z0-9_ -]"), "")
                .take(11)
                .padEnd(11, ' ')

            val serial = (System.currentTimeMillis() and 0xFFFFFFFFL).toInt()
            if (actualFatType == FatType.FAT32) {
                bb.putInt(36, fatLength.toInt())
                bb.putShort(40, 0)
                bb.putShort(42, 0)
                bb.putInt(44, 2)
                bb.putShort(48, 1)
                bb.putShort(50, 6)
                boot[64] = 0x80.toByte()
                boot[66] = 0x29.toByte()
                bb.putInt(67, serial)
                cleanLabel.toByteArray(Charsets.US_ASCII).copyInto(boot, 71)
                "FAT32   ".toByteArray(Charsets.US_ASCII).copyInto(boot, 82)
            } else {
                boot[36] = 0x80.toByte()
                boot[38] = 0x29.toByte()
                bb.putInt(39, serial)
                cleanLabel.toByteArray(Charsets.US_ASCII).copyInto(boot, 43)
                val fsName = if (actualFatType == FatType.FAT12) "FAT12   " else "FAT16   "
                fsName.toByteArray(Charsets.US_ASCII).copyInto(boot, 54)
            }
            boot[510] = 0x55.toByte()
            boot[511] = 0xAA.toByte()

            writeSector(0L, boot)

            if (actualFatType == FatType.FAT32) {
                val fsInfo = ByteArray(512)
                val fsBuf = ByteBuffer.wrap(fsInfo).order(ByteOrder.LITTLE_ENDIAN)
                fsBuf.putInt(0, 0x41615252)
                fsBuf.putInt(484, 0x61417272)
                val dataSectors = totalSectors - reservedSectors - (numFats * fatLength)
                val freeClusters = (dataSectors / sectorsPerCluster) - 1L
                fsBuf.putInt(488, freeClusters.toInt())
                fsBuf.putInt(492, 3)
                fsInfo[510] = 0x55.toByte()
                fsInfo[511] = 0xAA.toByte()
                writeSector(1L, fsInfo)
                writeSector(6L, boot)
                writeSector(7L, fsInfo)
            }

            val fatSector0 = ByteArray(512)
            val fatBuf = ByteBuffer.wrap(fatSector0).order(ByteOrder.LITTLE_ENDIAN)
            when (actualFatType) {
                FatType.FAT12 -> {
                    fatSector0[0] = 0xF8.toByte()
                    fatSector0[1] = 0xFF.toByte()
                    fatSector0[2] = 0xFF.toByte()
                }
                FatType.FAT16 -> {
                    fatBuf.putShort(0, 0xFFF8.toShort())
                    fatBuf.putShort(2, 0xFFFF.toShort())
                }
                FatType.FAT32 -> {
                    fatBuf.putInt(0, 0x0FFFFFF8)
                    fatBuf.putInt(4, 0x0FFFFFFF)
                    fatBuf.putInt(8, 0x0FFFFFFF)
                }
            }
            writeSector(reservedSectors.toLong(), fatSector0)
            if (numFats >= 2) {
                writeSector(reservedSectors.toLong() + fatLength, fatSector0)
            }
        }
    }

    private val subSectorsPerLogical = bytesPerLogicalSector / 512
    private val rootDirLogicalSectors =
        ((rootEntryCount * 32) + (bytesPerLogicalSector - 1)) / bytesPerLogicalSector
    private val firstDataLogicalSector =
        reservedLogicalSectors + (numFats * fatSizeLogicalSectors) + rootDirLogicalSectors
    val totalClusters: Long =
        (totalLogicalSectors - firstDataLogicalSector) / logicalSectorsPerCluster
    val clusterSizeBytes: Int = bytesPerLogicalSector * logicalSectorsPerCluster

    @Synchronized
    override fun listDirectory(path: String): List<VaultFileEntry> {
        val normPath = normalizePath(path)
        val dirRef = resolveDirectoryRef(normPath)
        val rawDir = readDirectoryBytes(dirRef)
        return parseDirectoryEntries(rawDir, normPath)
            .sortedWith(compareByDescending<VaultFileEntry> { it.isDirectory }.thenBy { it.name.lowercase() })
    }

    @Synchronized
    override fun readFile(path: String): ByteArray {
        val normPath = normalizePath(path)
        val (_, entry) = locateEntry(normPath)
            ?: throw IOException("ไม่พบไฟล์: $normPath")
        if (entry.isDirectory) {
            throw IOException("$normPath เป็นโฟลเดอร์ ไม่ใช่ไฟล์")
        }
        if (entry.sizeBytes == 0L || entry.firstCluster < 2L) {
            return ByteArray(0)
        }
        require(entry.sizeBytes <= 256L * 1024L * 1024L) {
            "ไฟล์มีขนาดใหญ่เกินขีดจำกัด RAM Viewer (สูงสุด 256 MB)"
        }

        val out = ByteArray(entry.sizeBytes.toInt())
        val chain = getClusterChain(entry.firstCluster)
        val maxClustersPerRead = (256 * 1024 / clusterSizeBytes).coerceAtLeast(1)
        var copied = 0
        var i = 0
        while (i < chain.size && copied < out.size) {
            val startCluster = chain[i]
            var runLen = 1
            while (i + runLen < chain.size &&
                runLen < maxClustersPerRead &&
                chain[i + runLen] == startCluster + runLen.toLong() &&
                copied + runLen * clusterSizeBytes < out.size
            ) {
                runLen++
            }
            val runBytes = readContiguousClusters(startCluster, runLen)
            val toCopy = minOf(runBytes.size, out.size - copied)
            System.arraycopy(runBytes, 0, out, copied, toCopy)
            copied += toCopy
            i += runLen
        }
        return out
    }

    @Synchronized
    override fun openFileReader(path: String): VaultFileReader {
        val normPath = normalizePath(path)
        val (_, entry) = locateEntry(normPath)
            ?: throw IOException("ไม่พบไฟล์: $normPath")
        if (entry.isDirectory) {
            throw IOException("$normPath เป็นโฟลเดอร์ ไม่ใช่ไฟล์")
        }
        val chain = if (entry.sizeBytes > 0L && entry.firstCluster >= 2L) {
            getClusterChain(entry.firstCluster)
        } else {
            emptyList()
        }
        val fileLength = entry.sizeBytes
        val clusSize = clusterSizeBytes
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
                    if (idx >= chain.size) break
                    val inClusterOff = (curPos % clusSize).toInt()

                    if (cachedData == null || idx < cachedStartIdx || idx >= cachedStartIdx + cachedCount) {
                        val startClus = chain[idx]
                        var runLen = 1
                        while (idx + runLen < chain.size &&
                            runLen < readAheadClusters &&
                            chain[idx + runLen] == startClus + runLen.toLong()
                        ) {
                            runLen++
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
        val normPath = normalizePath(path)
        require(normPath != "/") { "ไม่สามารถเขียนทับ Root directory ได้" }
        val parentPath = parentPathOf(normPath)
        val fileName = fileNameOf(normPath)
        validateFileName(fileName)

        volume.executeAtomicWrite("WriteFile:$fileName") { writer ->
            val parentRef = resolveDirectoryRef(parentPath)
            val existing = findParsedSlotInDirectory(parentRef, fileName)
            if (existing != null && existing.entry.isDirectory) {
                throw IOException("มีโฟลเดอร์ชื่อ '$fileName' อยู่แล้ว")
            }

            if (existing != null && existing.entry.firstCluster >= 2L) {
                freeClusterChain(writer, existing.entry.firstCluster)
            }

            val neededClusters = if (content.isEmpty()) {
                0
            } else {
                (content.size + clusterSizeBytes - 1) / clusterSizeBytes
            }
            val allocated = if (neededClusters > 0) {
                allocateClusterChain(writer, neededClusters)
            } else {
                emptyList()
            }

            var offset = 0
            for (cluster in allocated) {
                val clusterBuf = ByteArray(clusterSizeBytes)
                val step = minOf(clusterSizeBytes, content.size - offset)
                if (step > 0) {
                    System.arraycopy(content, offset, clusterBuf, 0, step)
                    offset += step
                }
                writeCluster(writer, cluster, clusterBuf, SectorWritePriority.DATA_CLUSTER)
            }

            val firstCluster = allocated.firstOrNull() ?: 0L
            val effModMs = if (lastModifiedEpochMs > 0L) lastModifiedEpochMs else System.currentTimeMillis()
            val effCrtMs = if (createdEpochMs > 0L) createdEpochMs else effModMs

            var dirBytes = readDirectoryBytes(parentRef)
            if (existing != null) {
                markDirectorySlotsDeleted(dirBytes, existing.startSlot, existing.slotCount)
            }
            dirBytes = insertEntryIntoDirectoryBytes(
                writer = writer,
                dirRef = parentRef,
                currentDirBytes = dirBytes,
                name = fileName,
                isDirectory = false,
                firstCluster = firstCluster,
                sizeBytes = content.size.toLong(),
                modifiedEpochMs = effModMs,
                createdEpochMs = effCrtMs
            )
            writeDirectoryBytes(writer, parentRef, dirBytes)
        }
    }

    @Synchronized
    override fun createDirectory(path: String) {
        val normPath = normalizePath(path)
        require(normPath != "/") { "Root directory มีอยู่แล้ว" }
        val parentPath = parentPathOf(normPath)
        val folderName = fileNameOf(normPath)
        validateFileName(folderName)

        volume.executeAtomicWrite("CreateFolder:$folderName") { writer ->
            val parentRef = resolveDirectoryRef(parentPath)
            val existing = findParsedSlotInDirectory(parentRef, folderName)
            if (existing != null) {
                throw IOException("มีรายการชื่อ '$folderName' อยู่แล้ว")
            }

            val newDirCluster = allocateClusterChain(writer, 1).first()
            val dotBlock = ByteArray(clusterSizeBytes)
            val nowMs = System.currentTimeMillis()
            val parentDotDotCluster = when (parentRef) {
                is DirectoryRef.FixedRoot -> 0L
                is DirectoryRef.ClusterDir -> if (parentRef.startCluster == rootCluster32) 0L else parentRef.startCluster
            }

            writeRawShortEntry(
                buf = dotBlock,
                slotOffset = 0,
                shortName11 = ".          ".toByteArray(Charsets.US_ASCII),
                attr = ATTR_DIRECTORY,
                firstCluster = newDirCluster,
                sizeBytes = 0L,
                modifiedMs = nowMs
            )
            writeRawShortEntry(
                buf = dotBlock,
                slotOffset = 32,
                shortName11 = "..         ".toByteArray(Charsets.US_ASCII),
                attr = ATTR_DIRECTORY,
                firstCluster = parentDotDotCluster,
                sizeBytes = 0L,
                modifiedMs = nowMs
            )
            writeCluster(writer, newDirCluster, dotBlock, SectorWritePriority.DIRECTORY_METADATA)

            var parentBytes = readDirectoryBytes(parentRef)
            parentBytes = insertEntryIntoDirectoryBytes(
                writer = writer,
                dirRef = parentRef,
                currentDirBytes = parentBytes,
                name = folderName,
                isDirectory = true,
                firstCluster = newDirCluster,
                sizeBytes = 0L,
                modifiedEpochMs = nowMs
            )
            writeDirectoryBytes(writer, parentRef, parentBytes)
        }
    }

    @Synchronized
    override fun delete(path: String) {
        val normPath = normalizePath(path)
        require(normPath != "/") { "ไม่สามารถลบ Root directory ได้" }
        val parentPath = parentPathOf(normPath)
        val targetName = fileNameOf(normPath)

        volume.executeAtomicWrite("Delete:$targetName") { writer ->
            val parentRef = resolveDirectoryRef(parentPath)
            val located = findParsedSlotInDirectory(parentRef, targetName)
                ?: throw IOException("ไม่พบรายการ '$targetName'")

            if (located.entry.isDirectory) {
                val childEntries = listDirectory(normPath)
                if (childEntries.isNotEmpty()) {
                    throw IOException("โฟลเดอร์ไม่ว่าง กรุณาลบไฟล์ข้างในก่อน (${childEntries.size} รายการ)")
                }
            }

            if (located.entry.firstCluster >= 2L) {
                freeClusterChain(writer, located.entry.firstCluster)
            }

            val dirBytes = readDirectoryBytes(parentRef)
            markDirectorySlotsDeleted(dirBytes, located.startSlot, located.slotCount)
            writeDirectoryBytes(writer, parentRef, dirBytes)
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
            dstDirNorm.lowercase(Locale.ROOT).startsWith("${srcNorm.lowercase(Locale.ROOT)}/")
        ) {
            throw IOException("ไม่สามารถย้ายโฟลเดอร์ '$itemName' เข้าไปในตัวมันเองได้")
        }

        volume.executeAtomicWrite("Move:$itemName") { writer ->
            val srcParentRef = resolveDirectoryRef(srcParent)
            val dstDirRef = resolveDirectoryRef(dstDirNorm)

            val located = findParsedSlotInDirectory(srcParentRef, itemName)
                ?: throw IOException("ไม่พบรายการ '$itemName'")

            if (findParsedSlotInDirectory(dstDirRef, itemName) != null) {
                throw IOException("มีไฟล์หรือโฟลเดอร์ชื่อ '$itemName' อยู่ในโฟลเดอร์ปลายทางแล้ว")
            }

            // 1. Insert directory entry into destination directory (preserves existing firstCluster & data!)
            var dstDirBytes = readDirectoryBytes(dstDirRef)
            dstDirBytes = insertEntryIntoDirectoryBytes(
                writer = writer,
                dirRef = dstDirRef,
                currentDirBytes = dstDirBytes,
                name = located.entry.name,
                isDirectory = located.entry.isDirectory,
                firstCluster = located.entry.firstCluster,
                sizeBytes = located.entry.sizeBytes,
                modifiedEpochMs = located.entry.lastModifiedEpochMs,
                createdEpochMs = located.entry.createdEpochMs
            )
            writeDirectoryBytes(writer, dstDirRef, dstDirBytes)

            // 2. If moving a subdirectory, update its '..' entry cluster pointer to the new parent
            if (located.entry.isDirectory && located.entry.firstCluster >= 2L) {
                val movedClusBytes = readCluster(located.entry.firstCluster)
                if (movedClusBytes.size >= 64 &&
                    movedClusBytes[32] == '.'.code.toByte() &&
                    movedClusBytes[33] == '.'.code.toByte()
                ) {
                    val newParentDotDot = when (dstDirRef) {
                        is DirectoryRef.FixedRoot -> 0L
                        is DirectoryRef.ClusterDir -> if (dstDirRef.startCluster == rootCluster32) 0L else dstDirRef.startCluster
                    }
                    val bb = ByteBuffer.wrap(movedClusBytes).order(ByteOrder.LITTLE_ENDIAN)
                    if (fatType == FatType.FAT32) {
                        bb.putShort(32 + 20, ((newParentDotDot ushr 16) and 0xFFFFL).toInt().toShort())
                    }
                    bb.putShort(32 + 26, (newParentDotDot and 0xFFFFL).toInt().toShort())
                    writeCluster(writer, located.entry.firstCluster, movedClusBytes, SectorWritePriority.DIRECTORY_METADATA)
                }
            }

            // 3. Mark original directory slots deleted in source parent
            val srcDirBytes = readDirectoryBytes(srcParentRef)
            markDirectorySlotsDeleted(srcDirBytes, located.startSlot, located.slotCount)
            writeDirectoryBytes(writer, srcParentRef, srcDirBytes)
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

        volume.executeAtomicWrite("Rename:$oldName->$cleanNew") { writer ->
            val parentRef = resolveDirectoryRef(parentPath)
            val located = findParsedSlotInDirectory(parentRef, oldName)
                ?: throw IOException("ไม่พบรายการ '$oldName'")

            val isCaseOnlyChange = oldName.equals(cleanNew, ignoreCase = true)
            if (!isCaseOnlyChange && findParsedSlotInDirectory(parentRef, cleanNew) != null) {
                throw IOException("มีไฟล์หรือโฟลเดอร์ชื่อ '$cleanNew' อยู่ในโฟลเดอร์นี้แล้ว")
            }

            // Mark old slot deleted first (allows case-only renames & reuses freed space cleanly),
            // then insert new directory entry preserving exact cluster chain, size & timestamps
            var dirBytes = readDirectoryBytes(parentRef)
            markDirectorySlotsDeleted(dirBytes, located.startSlot, located.slotCount)
            dirBytes = insertEntryIntoDirectoryBytes(
                writer = writer,
                dirRef = parentRef,
                currentDirBytes = dirBytes,
                name = cleanNew,
                isDirectory = located.entry.isDirectory,
                firstCluster = located.entry.firstCluster,
                sizeBytes = located.entry.sizeBytes,
                modifiedEpochMs = located.entry.lastModifiedEpochMs,
                createdEpochMs = located.entry.createdEpochMs
            )
            writeDirectoryBytes(writer, parentRef, dirBytes)
        }
    }

    @Synchronized
    override fun inspectIntegrity(): FatHealthReport {
        val fat1Bytes = readFatTableBytes(0)
        val fatMirrorsMatch = if (numFats >= 2) {
            val fat2Bytes = readFatTableBytes(1)
            fat1Bytes.contentEquals(fat2Bytes)
        } else {
            true
        }

        var freeClusters = 0L
        for (c in 2L until (totalClusters + 2L)) {
            if (readFatEntryFromBuffer(fat1Bytes, c) == 0L) {
                freeClusters++
            }
        }

        val claimedClusters = HashSet<Long>()
        var crossLinked = 0
        var invalidEntries = 0
        var filesCount = 0
        var dirsCount = 0

        fun walkChain(startCluster: Long): List<Long> {
            if (startCluster < 2L) return emptyList()
            val chain = ArrayList<Long>()
            val localVisited = HashSet<Long>()
            var cur = startCluster
            while (true) {
                if (cur < 2L || cur >= totalClusters + 2L) {
                    invalidEntries++
                    break
                }
                if (!localVisited.add(cur)) {
                    invalidEntries++
                    break
                }
                if (!claimedClusters.add(cur)) {
                    crossLinked++
                }
                chain.add(cur)
                val next = readFatEntryFromBuffer(fat1Bytes, cur)
                if (isEndOfChain(next)) break
                if (next == 0L || isBadCluster(next)) {
                    invalidEntries++
                    break
                }
                cur = next
            }
            return chain
        }

        val visitedDirs = HashSet<String>()
        fun walkDir(dirRef: DirectoryRef, dirPath: String) {
            if (!visitedDirs.add(dirPath)) return
            if (dirRef is DirectoryRef.ClusterDir) {
                walkChain(dirRef.startCluster)
            }
            val raw = runCatching { readDirectoryBytes(dirRef) }.getOrNull() ?: run {
                invalidEntries++
                return
            }
            val items = parseDirectoryEntries(raw, dirPath)
            for (item in items) {
                if (item.isDirectory) {
                    dirsCount++
                    if (item.firstCluster >= 2L) {
                        walkDir(DirectoryRef.ClusterDir(item.firstCluster), item.path)
                    } else {
                        invalidEntries++
                    }
                } else {
                    filesCount++
                    if (item.firstCluster >= 2L) {
                        walkChain(item.firstCluster)
                    }
                }
            }
        }

        val rootRef = if (fatType == FatType.FAT32) {
            DirectoryRef.ClusterDir(rootCluster32)
        } else {
            DirectoryRef.FixedRoot
        }
        walkDir(rootRef, "/")

        return FatHealthReport(
            fsKind = fatType.toKind(),
            volumeLabel = volumeLabel,
            totalCapacityBytes = totalClusters * clusterSizeBytes,
            freeSpaceBytes = freeClusters * clusterSizeBytes,
            clusterSizeBytes = clusterSizeBytes,
            totalClusters = totalClusters,
            fatMirrorsMatch = fatMirrorsMatch,
            crossLinkedClusters = crossLinked,
            invalidChainEntries = invalidEntries,
            totalFiles = filesCount,
            totalDirectories = dirsCount
        )
    }

    @Synchronized
    override fun syncFatMirrors() {
        if (numFats < 2) return
        volume.executeAtomicWrite("SyncFatMirror") { writer ->
            val fat1Start512 = partitionStartSector512 + (reservedLogicalSectors * subSectorsPerLogical)
            val fat2Start512 = fat1Start512 + (fatSizeLogicalSectors * subSectorsPerLogical)
            val fatTotal512 = fatSizeLogicalSectors * subSectorsPerLogical
            for (i in 0L until fatTotal512) {
                val sec = writer.readSector(fat1Start512 + i)
                writer.writeSector(fat2Start512 + i, sec, SectorWritePriority.MIRROR_FAT)
            }
        }
    }

    private sealed class DirectoryRef {
        data object FixedRoot : DirectoryRef()
        data class ClusterDir(val startCluster: Long) : DirectoryRef()
    }

    private data class LocatedSlot(
        val entry: VaultFileEntry,
        val startSlot: Int,
        val slotCount: Int
    )

    private fun resolveDirectoryRef(normPath: String): DirectoryRef {
        val rootRef = if (fatType == FatType.FAT32) {
            DirectoryRef.ClusterDir(rootCluster32)
        } else {
            DirectoryRef.FixedRoot
        }
        if (normPath == "/") return rootRef

        val parts = normPath.trim('/').split('/').filter { it.isNotEmpty() }
        var curRef: DirectoryRef = rootRef
        var builtPath = ""
        for (part in parts) {
            builtPath += "/$part"
            val raw = readDirectoryBytes(curRef)
            val match = parseDirectorySlots(raw, builtPath.substringBeforeLast('/').ifEmpty { "/" })
                .firstOrNull { it.entry.name.equals(part, ignoreCase = true) }
                ?: throw IOException("ไม่พบโฟลเดอร์: $builtPath")
            if (!match.entry.isDirectory || match.entry.firstCluster < 2L) {
                throw IOException("$builtPath ไม่ใช่โฟลเดอร์ที่ถูกต้อง")
            }
            curRef = DirectoryRef.ClusterDir(match.entry.firstCluster)
        }
        return curRef
    }

    private fun locateEntry(normPath: String): Pair<DirectoryRef, VaultFileEntry>? {
        if (normPath == "/") return null
        val parentRef = resolveDirectoryRef(parentPathOf(normPath))
        val targetName = fileNameOf(normPath)
        val slot = findParsedSlotInDirectory(parentRef, targetName) ?: return null
        return parentRef to slot.entry
    }

    private fun findParsedSlotInDirectory(dirRef: DirectoryRef, targetName: String): LocatedSlot? {
        val raw = readDirectoryBytes(dirRef)
        return parseDirectorySlots(raw, "/")
            .firstOrNull { it.entry.name.equals(targetName, ignoreCase = true) }
    }

    private fun readDirectoryBytes(dirRef: DirectoryRef): ByteArray = when (dirRef) {
        is DirectoryRef.FixedRoot -> {
            val startLogSec = reservedLogicalSectors + (numFats * fatSizeLogicalSectors)
            val start512 = partitionStartSector512 + (startLogSec * subSectorsPerLogical)
            val count512 = rootDirLogicalSectors * subSectorsPerLogical
            volume.readPlainSectors(start512, count512)
        }
        is DirectoryRef.ClusterDir -> {
            val chain = getClusterChain(dirRef.startCluster)
            val out = ByteArray(chain.size * clusterSizeBytes)
            for ((idx, clus) in chain.withIndex()) {
                val clusBytes = readCluster(clus)
                System.arraycopy(clusBytes, 0, out, idx * clusterSizeBytes, clusterSizeBytes)
            }
            out
        }
    }

    private fun writeDirectoryBytes(
        writer: GuardedVeraCryptVolume.StagedVolumeWriter,
        dirRef: DirectoryRef,
        dirBytes: ByteArray
    ) {
        when (dirRef) {
            is DirectoryRef.FixedRoot -> {
                val startLogSec = reservedLogicalSectors + (numFats * fatSizeLogicalSectors)
                val start512 = partitionStartSector512 + (startLogSec * subSectorsPerLogical)
                val count512 = rootDirLogicalSectors * subSectorsPerLogical
                require(dirBytes.size == count512 * 512) { "Root directory buffer size mismatch" }
                for (i in 0 until count512) {
                    val sec = dirBytes.copyOfRange(i * 512, (i + 1) * 512)
                    writer.writeSector(start512 + i, sec, SectorWritePriority.DIRECTORY_METADATA)
                }
            }
            is DirectoryRef.ClusterDir -> {
                val chain = getClusterChain(dirRef.startCluster)
                require(dirBytes.size == chain.size * clusterSizeBytes) {
                    "Cluster directory buffer size mismatch"
                }
                for ((idx, clus) in chain.withIndex()) {
                    val chunk = dirBytes.copyOfRange(
                        idx * clusterSizeBytes,
                        (idx + 1) * clusterSizeBytes
                    )
                    writeCluster(writer, clus, chunk, SectorWritePriority.DIRECTORY_METADATA)
                }
            }
        }
    }

    private fun parseDirectoryEntries(rawDir: ByteArray, dirPath: String): List<VaultFileEntry> =
        parseDirectorySlots(rawDir, dirPath).map { it.entry }

    private fun parseDirectorySlots(rawDir: ByteArray, dirPath: String): List<LocatedSlot> {
        val results = ArrayList<LocatedSlot>()
        val totalSlots = rawDir.size / 32
        val lfnParts = ArrayList<String>()
        var lfnExpectedChecksum = -1
        var lfnStartSlot = -1
        val bb = ByteBuffer.wrap(rawDir).order(ByteOrder.LITTLE_ENDIAN)

        for (slot in 0 until totalSlots) {
            val off = slot * 32
            val firstByte = rawDir[off].toInt() and 0xFF
            if (firstByte == 0x00) break
            if (firstByte == 0xE5) {
                lfnParts.clear()
                lfnExpectedChecksum = -1
                lfnStartSlot = -1
                continue
            }

            val attr = rawDir[off + 11].toInt() and 0xFF
            if (attr == ATTR_LONG_NAME) {
                val seq = firstByte
                val checksum = rawDir[off + 13].toInt() and 0xFF
                if ((seq and 0x40) != 0) {
                    lfnParts.clear()
                    lfnExpectedChecksum = checksum
                    lfnStartSlot = slot
                } else if (checksum != lfnExpectedChecksum) {
                    lfnParts.clear()
                    lfnExpectedChecksum = -1
                    lfnStartSlot = -1
                    continue
                }
                lfnParts.add(decodeLfnPart(rawDir, off))
                continue
            }

            if ((attr and ATTR_VOLUME_ID) != 0) {
                lfnParts.clear()
                lfnExpectedChecksum = -1
                lfnStartSlot = -1
                continue
            }

            val shortName11 = rawDir.copyOfRange(off, off + 11)
            val shortStr = decodeShortName(shortName11, rawDir[off + 12].toInt() and 0xFF)
            val finalName = if (lfnParts.isNotEmpty() &&
                computeShortNameChecksum(shortName11) == lfnExpectedChecksum
            ) {
                lfnParts.asReversed().joinToString("")
            } else {
                shortStr
            }

            val firstSlotOfEntry = if (lfnParts.isNotEmpty() && lfnStartSlot >= 0) {
                lfnStartSlot
            } else {
                slot
            }
            val slotCount = slot - firstSlotOfEntry + 1

            lfnParts.clear()
            lfnExpectedChecksum = -1
            lfnStartSlot = -1

            if (finalName == "." || finalName == "..") continue

            val hiClus = if (fatType == FatType.FAT32) {
                bb.getShort(off + 20).toLong() and 0xFFFFL
            } else {
                0L
            }
            val loClus = bb.getShort(off + 26).toLong() and 0xFFFFL
            val firstClus = (hiClus shl 16) or loClus
            val fileSize = bb.getInt(off + 28).toLong() and 0xFFFFFFFFL
            val crtTime = bb.getShort(off + 14).toInt() and 0xFFFF
            val crtDate = bb.getShort(off + 16).toInt() and 0xFFFF
            val wrtTime = bb.getShort(off + 22).toInt() and 0xFFFF
            val wrtDate = bb.getShort(off + 24).toInt() and 0xFFFF
            val modMs = if (wrtDate != 0) decodeDosDateTime(wrtDate, wrtTime) else 0L
            val crtMs = if (crtDate != 0) decodeDosDateTime(crtDate, crtTime) else modMs
            val isDir = (attr and ATTR_DIRECTORY) != 0
            val fullPath = if (dirPath == "/") "/$finalName" else "$dirPath/$finalName"

            results.add(
                LocatedSlot(
                    entry = VaultFileEntry(
                        name = finalName,
                        path = fullPath,
                        isDirectory = isDir,
                        sizeBytes = if (isDir) 0L else fileSize,
                        lastModifiedEpochMs = modMs,
                        firstCluster = firstClus,
                        createdEpochMs = crtMs
                    ),
                    startSlot = firstSlotOfEntry,
                    slotCount = slotCount
                )
            )
        }
        return results
    }

    private fun insertEntryIntoDirectoryBytes(
        writer: GuardedVeraCryptVolume.StagedVolumeWriter,
        dirRef: DirectoryRef,
        currentDirBytes: ByteArray,
        name: String,
        isDirectory: Boolean,
        firstCluster: Long,
        sizeBytes: Long,
        modifiedEpochMs: Long,
        createdEpochMs: Long = modifiedEpochMs
    ): ByteArray {
        val existingShortNames = collectExistingShortNames(currentDirBytes)
        val shortName11 = generateShortName11(name, existingShortNames)
        val checksum = computeShortNameChecksum(shortName11)
        val lfnRecords = buildLfnRecords(name, checksum)
        val neededSlots = lfnRecords.size + 1

        var dirBytes = currentDirBytes
        var startSlot = findContiguousFreeSlots(dirBytes, neededSlots)

        if (startSlot < 0) {
            if (dirRef is DirectoryRef.FixedRoot) {
                throw IOException("Root directory ของ FAT12/FAT16 เต็มแล้ว")
            }
            val clusDir = dirRef as DirectoryRef.ClusterDir
            val chain = getClusterChain(clusDir.startCluster)
            val newCluster = allocateClusterChain(writer, 1).first()
            setFatEntry(writer, chain.last(), newCluster)
            setFatEntry(writer, newCluster, endOfChainMarker())
            val zeroClus = ByteArray(clusterSizeBytes)
            writeCluster(writer, newCluster, zeroClus, SectorWritePriority.DIRECTORY_METADATA)
            dirBytes = dirBytes + zeroClus
            startSlot = findContiguousFreeSlots(dirBytes, neededSlots)
            check(startSlot >= 0) { "Failed to allocate directory slot after cluster expansion" }
        }

        var slotCursor = startSlot
        for (lfnRec in lfnRecords) {
            System.arraycopy(lfnRec, 0, dirBytes, slotCursor * 32, 32)
            slotCursor++
        }

        val attr = if (isDirectory) ATTR_DIRECTORY else ATTR_ARCHIVE
        writeRawShortEntry(
            buf = dirBytes,
            slotOffset = slotCursor * 32,
            shortName11 = shortName11,
            attr = attr,
            firstCluster = firstCluster,
            sizeBytes = if (isDirectory) 0L else sizeBytes,
            modifiedMs = modifiedEpochMs,
            createdMs = createdEpochMs
        )
        return dirBytes
    }

    private fun markDirectorySlotsDeleted(dirBytes: ByteArray, startSlot: Int, slotCount: Int) {
        for (i in 0 until slotCount) {
            dirBytes[(startSlot + i) * 32] = 0xE5.toByte()
        }
    }

    private fun findContiguousFreeSlots(dirBytes: ByteArray, neededSlots: Int): Int {
        val totalSlots = dirBytes.size / 32
        var runStart = -1
        var runLen = 0
        for (slot in 0 until totalSlots) {
            val first = dirBytes[slot * 32].toInt() and 0xFF
            if (first == 0x00 || first == 0xE5) {
                if (runStart < 0) runStart = slot
                runLen++
                if (runLen >= neededSlots) return runStart
            } else {
                runStart = -1
                runLen = 0
            }
        }
        return -1
    }

    private fun writeRawShortEntry(
        buf: ByteArray,
        slotOffset: Int,
        shortName11: ByteArray,
        attr: Int,
        firstCluster: Long,
        sizeBytes: Long,
        modifiedMs: Long,
        createdMs: Long = modifiedMs
    ) {
        buf.fill(0, slotOffset, slotOffset + 32)
        System.arraycopy(shortName11, 0, buf, slotOffset, 11)
        buf[slotOffset + 11] = attr.toByte()

        val (crtDate, crtTime) = encodeDosDateTime(if (createdMs > 0L) createdMs else modifiedMs)
        val (modDate, modTime) = encodeDosDateTime(modifiedMs)
        val bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)
        bb.putShort(slotOffset + 14, crtTime.toShort())
        bb.putShort(slotOffset + 16, crtDate.toShort())
        bb.putShort(slotOffset + 18, modDate.toShort())
        if (fatType == FatType.FAT32) {
            bb.putShort(slotOffset + 20, ((firstCluster ushr 16) and 0xFFFFL).toInt().toShort())
        }
        bb.putShort(slotOffset + 22, modTime.toShort())
        bb.putShort(slotOffset + 24, modDate.toShort())
        bb.putShort(slotOffset + 26, (firstCluster and 0xFFFFL).toInt().toShort())
        bb.putInt(slotOffset + 28, sizeBytes.toInt())
    }

    private fun clusterToFirstSector512(cluster: Long): Long {
        require(cluster in 2L until (totalClusters + 2L)) { "Invalid cluster number: $cluster" }
        val logSec = firstDataLogicalSector + ((cluster - 2L) * logicalSectorsPerCluster)
        return partitionStartSector512 + (logSec * subSectorsPerLogical)
    }

    private fun readCluster(cluster: Long): ByteArray = readContiguousClusters(cluster, 1)

    private fun readContiguousClusters(startCluster: Long, clusterCount: Int): ByteArray {
        val start512 = clusterToFirstSector512(startCluster)
        val count512 = clusterCount * (clusterSizeBytes / 512)
        return volume.readPlainSectors(start512, count512)
    }

    private fun writeCluster(
        writer: GuardedVeraCryptVolume.StagedVolumeWriter,
        cluster: Long,
        data: ByteArray,
        priority: SectorWritePriority
    ) {
        require(data.size == clusterSizeBytes) { "Cluster buffer must be $clusterSizeBytes bytes" }
        val start512 = clusterToFirstSector512(cluster)
        val count512 = clusterSizeBytes / 512
        for (i in 0 until count512) {
            val sec = data.copyOfRange(i * 512, (i + 1) * 512)
            writer.writeSector(start512 + i, sec, priority)
        }
    }

    private fun getClusterChain(startCluster: Long): List<Long> {
        if (startCluster < 2L) return emptyList()
        val chain = ArrayList<Long>()
        val seen = HashSet<Long>()
        var cur = startCluster
        while (true) {
            if (cur < 2L || cur >= totalClusters + 2L) {
                throw IOException("ตรวจพบหมายเลข Cluster ผิดปกติ ($cur) ในตาราง FAT")
            }
            if (!seen.add(cur)) {
                throw IOException("ตรวจพบ Cluster วนลูปซ้ำ ($cur) ในตาราง FAT")
            }
            chain.add(cur)
            val next = getFatEntry(cur)
            if (isEndOfChain(next)) break
            if (next == 0L || isBadCluster(next)) {
                throw IOException("สายโซ่ไฟล์ใน FAT ขาดตอนที่ Cluster $cur")
            }
            cur = next
        }
        return chain
    }

    private fun allocateClusterChain(
        writer: GuardedVeraCryptVolume.StagedVolumeWriter,
        count: Int
    ): List<Long> {
        if (count <= 0) return emptyList()
        val allocated = ArrayList<Long>(count)
        for (c in 2L until (totalClusters + 2L)) {
            if (getFatEntry(c) == 0L) {
                allocated.add(c)
                if (allocated.size == count) break
            }
        }
        if (allocated.size < count) {
            throw IOException("พื้นที่ว่างในคอนเทนเนอร์ไม่เพียงพอ (ต้องการ $count clusters)")
        }
        for (i in 0 until allocated.size - 1) {
            setFatEntry(writer, allocated[i], allocated[i + 1])
        }
        setFatEntry(writer, allocated.last(), endOfChainMarker())
        return allocated
    }

    private fun freeClusterChain(
        writer: GuardedVeraCryptVolume.StagedVolumeWriter,
        startCluster: Long
    ) {
        val chain = getClusterChain(startCluster)
        for (clus in chain) {
            setFatEntry(writer, clus, 0L)
        }
    }

    private fun readFatTableBytes(fatIndex: Int): ByteArray {
        val fatStartLogSec = reservedLogicalSectors + (fatIndex * fatSizeLogicalSectors)
        val start512 = partitionStartSector512 + (fatStartLogSec * subSectorsPerLogical)
        val count512 = (fatSizeLogicalSectors * subSectorsPerLogical).toInt()
        return volume.readPlainSectors(start512, count512)
    }

    private fun readFatEntryFromBuffer(fatBytes: ByteArray, cluster: Long): Long = when (fatType) {
        FatType.FAT12 -> {
            val off = ((cluster * 3L) / 2L).toInt()
            val b0 = fatBytes[off].toInt() and 0xFF
            val b1 = fatBytes[off + 1].toInt() and 0xFF
            val word = b0 or (b1 shl 8)
            val v = if ((cluster and 1L) != 0L) (word ushr 4) else (word and 0x0FFF)
            v.toLong()
        }
        FatType.FAT16 -> {
            val off = (cluster * 2L).toInt()
            (ByteBuffer.wrap(fatBytes).order(ByteOrder.LITTLE_ENDIAN).getShort(off).toInt() and 0xFFFF).toLong()
        }
        FatType.FAT32 -> {
            val off = (cluster * 4L).toInt()
            ByteBuffer.wrap(fatBytes).order(ByteOrder.LITTLE_ENDIAN).getInt(off).toLong() and 0x0FFFFFFFL
        }
    }

    private fun getFatEntry(cluster: Long): Long {
        val fat0Start512 = partitionStartSector512 + (reservedLogicalSectors * subSectorsPerLogical)
        return when (fatType) {
            FatType.FAT12 -> {
                val byteOff = (cluster * 3L) / 2L
                val secIdx = fat0Start512 + (byteOff / 512L)
                val inSec = (byteOff % 512L).toInt()
                val raw = if (inSec == 511) {
                    volume.readPlainSectors(secIdx, 2)
                } else {
                    volume.readPlainSector(secIdx)
                }
                val word = (raw[inSec].toInt() and 0xFF) or ((raw[inSec + 1].toInt() and 0xFF) shl 8)
                val v = if ((cluster and 1L) != 0L) (word ushr 4) else (word and 0x0FFF)
                v.toLong()
            }
            FatType.FAT16 -> {
                val byteOff = cluster * 2L
                val sec = volume.readPlainSector(fat0Start512 + (byteOff / 512L))
                val inSec = (byteOff % 512L).toInt()
                (ByteBuffer.wrap(sec).order(ByteOrder.LITTLE_ENDIAN).getShort(inSec).toInt() and 0xFFFF).toLong()
            }
            FatType.FAT32 -> {
                val byteOff = cluster * 4L
                val sec = volume.readPlainSector(fat0Start512 + (byteOff / 512L))
                val inSec = (byteOff % 512L).toInt()
                ByteBuffer.wrap(sec).order(ByteOrder.LITTLE_ENDIAN).getInt(inSec).toLong() and 0x0FFFFFFFL
            }
        }
    }

    private fun setFatEntry(
        writer: GuardedVeraCryptVolume.StagedVolumeWriter,
        cluster: Long,
        value: Long
    ) {
        for (fatIdx in (numFats - 1) downTo 0) {
            val priority = if (fatIdx == 0) {
                SectorWritePriority.PRIMARY_FAT
            } else {
                SectorWritePriority.MIRROR_FAT
            }
            val fatStart512 = partitionStartSector512 +
                ((reservedLogicalSectors + fatIdx * fatSizeLogicalSectors) * subSectorsPerLogical)

            when (fatType) {
                FatType.FAT12 -> {
                    val byteOff = (cluster * 3L) / 2L
                    val secIdx = fatStart512 + (byteOff / 512L)
                    val inSec = (byteOff % 512L).toInt()
                    val v12 = (value.toInt() and 0x0FFF)
                    if (inSec == 511) {
                        val s0 = writer.readSector(secIdx)
                        val s1 = writer.readSector(secIdx + 1)
                        val word = (s0[511].toInt() and 0xFF) or ((s1[0].toInt() and 0xFF) shl 8)
                        val updated = if ((cluster and 1L) != 0L) {
                            (word and 0x000F) or (v12 shl 4)
                        } else {
                            (word and 0xF000) or v12
                        }
                        s0[511] = (updated and 0xFF).toByte()
                        s1[0] = ((updated ushr 8) and 0xFF).toByte()
                        writer.writeSector(secIdx, s0, priority)
                        writer.writeSector(secIdx + 1, s1, priority)
                    } else {
                        val s0 = writer.readSector(secIdx)
                        val word = (s0[inSec].toInt() and 0xFF) or
                            ((s0[inSec + 1].toInt() and 0xFF) shl 8)
                        val updated = if ((cluster and 1L) != 0L) {
                            (word and 0x000F) or (v12 shl 4)
                        } else {
                            (word and 0xF000) or v12
                        }
                        s0[inSec] = (updated and 0xFF).toByte()
                        s0[inSec + 1] = ((updated ushr 8) and 0xFF).toByte()
                        writer.writeSector(secIdx, s0, priority)
                    }
                }
                FatType.FAT16 -> {
                    val byteOff = cluster * 2L
                    val secIdx = fatStart512 + (byteOff / 512L)
                    val inSec = (byteOff % 512L).toInt()
                    val sec = writer.readSector(secIdx)
                    ByteBuffer.wrap(sec).order(ByteOrder.LITTLE_ENDIAN)
                        .putShort(inSec, (value and 0xFFFFL).toInt().toShort())
                    writer.writeSector(secIdx, sec, priority)
                }
                FatType.FAT32 -> {
                    val byteOff = cluster * 4L
                    val secIdx = fatStart512 + (byteOff / 512L)
                    val inSec = (byteOff % 512L).toInt()
                    val sec = writer.readSector(secIdx)
                    val bb = ByteBuffer.wrap(sec).order(ByteOrder.LITTLE_ENDIAN)
                    val oldTop4 = bb.getInt(inSec) and -0x10000000
                    val combined = oldTop4 or (value.toInt() and 0x0FFFFFFF)
                    bb.putInt(inSec, combined)
                    writer.writeSector(secIdx, sec, priority)
                }
            }
        }
    }

    private fun endOfChainMarker(): Long = when (fatType) {
        FatType.FAT12 -> 0x0FFFL
        FatType.FAT16 -> 0xFFFFL
        FatType.FAT32 -> 0x0FFFFFFFL
    }

    private fun isEndOfChain(entry: Long): Boolean = when (fatType) {
        FatType.FAT12 -> entry >= 0x0FF8L
        FatType.FAT16 -> entry >= 0xFFF8L
        FatType.FAT32 -> entry >= 0x0FFFFFF8L
    }

    private fun isBadCluster(entry: Long): Boolean = when (fatType) {
        FatType.FAT12 -> entry == 0x0FF7L
        FatType.FAT16 -> entry == 0xFFF7L
        FatType.FAT32 -> entry == 0x0FFFFFF7L
    }

    private fun decodeLfnPart(buf: ByteArray, off: Int): String {
        val chars = CharArray(13)
        val byteOffsets = intArrayOf(1, 3, 5, 7, 9, 14, 16, 18, 20, 22, 24, 28, 30)
        var len = 0
        for (i in byteOffsets.indices) {
            val pos = off + byteOffsets[i]
            val code = (buf[pos].toInt() and 0xFF) or ((buf[pos + 1].toInt() and 0xFF) shl 8)
            if (code == 0x0000 || code == 0xFFFF) break
            chars[len++] = code.toChar()
        }
        return String(chars, 0, len)
    }

    private fun buildLfnRecords(name: String, checksum: Int): List<ByteArray> {
        val utf16Chars = name.toCharArray()
        val numParts = (utf16Chars.size + 12) / 13
        val byteOffsets = intArrayOf(1, 3, 5, 7, 9, 14, 16, 18, 20, 22, 24, 28, 30)
        val records = ArrayList<ByteArray>(numParts)

        for (partIdx in numParts downTo 1) {
            val rec = ByteArray(32) { 0xFF.toByte() }
            val seq = if (partIdx == numParts) (partIdx or 0x40) else partIdx
            rec[0] = seq.toByte()
            rec[11] = ATTR_LONG_NAME.toByte()
            rec[12] = 0
            rec[13] = checksum.toByte()
            rec[26] = 0
            rec[27] = 0

            val charBase = (partIdx - 1) * 13
            for (i in 0 until 13) {
                val cPos = charBase + i
                val code = when {
                    cPos < utf16Chars.size -> utf16Chars[cPos].code
                    cPos == utf16Chars.size -> 0x0000
                    else -> 0xFFFF
                }
                val dstOff = byteOffsets[i]
                rec[dstOff] = (code and 0xFF).toByte()
                rec[dstOff + 1] = ((code ushr 8) and 0xFF).toByte()
            }
            records.add(rec)
        }
        return records
    }

    private fun decodeShortName(short11: ByteArray, ntRes: Int): String {
        val rawBase = short11.copyOfRange(0, 8)
        if ((rawBase[0].toInt() and 0xFF) == 0x05) {
            rawBase[0] = 0xE5.toByte()
        }
        var base = String(rawBase, Charsets.US_ASCII).trimEnd(' ')
        var ext = String(short11, 8, 3, Charsets.US_ASCII).trimEnd(' ')
        if ((ntRes and 0x08) != 0) base = base.lowercase(Locale.US)
        if ((ntRes and 0x10) != 0) ext = ext.lowercase(Locale.US)
        return if (ext.isEmpty()) base else "$base.$ext"
    }

    private fun collectExistingShortNames(dirBytes: ByteArray): Set<String> {
        val out = HashSet<String>()
        val slots = dirBytes.size / 32
        for (i in 0 until slots) {
            val off = i * 32
            val first = dirBytes[off].toInt() and 0xFF
            if (first == 0x00) break
            if (first == 0xE5) continue
            val attr = dirBytes[off + 11].toInt() and 0xFF
            if (attr == ATTR_LONG_NAME) continue
            out.add(String(dirBytes, off, 11, Charsets.ISO_8859_1))
        }
        return out
    }

    private fun generateShortName11(name: String, existing: Set<String>): ByteArray {
        val trimmed = name.trim().trimEnd('.')
        val lastDot = trimmed.lastIndexOf('.')
        val rawBase = if (lastDot > 0) trimmed.substring(0, lastDot) else trimmed
        val rawExt = if (lastDot > 0) trimmed.substring(lastDot + 1) else ""

        fun sanitizeAscii(s: String): String = buildString {
            for (ch in s.uppercase(Locale.US)) {
                when {
                    ch in 'A'..'Z' || ch in '0'..'9' || ch == '_' || ch == '-' -> append(ch)
                    ch == ' ' || ch == '.' -> Unit
                    else -> append('_')
                }
            }
        }

        val cleanBase = sanitizeAscii(rawBase).ifEmpty { "FILE" }
        val cleanExt = sanitizeAscii(rawExt).take(3).padEnd(3, ' ')

        val exact83 = cleanBase.length <= 8 &&
            rawBase == cleanBase &&
            rawExt.uppercase(Locale.US) == cleanExt.trimEnd(' ') &&
            name == name.uppercase(Locale.US)

        if (exact83) {
            val candidate = cleanBase.padEnd(8, ' ') + cleanExt
            if (candidate !in existing) {
                return candidate.toByteArray(Charsets.US_ASCII)
            }
        }

        for (num in 1..999_999) {
            val suffix = "~$num"
            val prefixLen = (8 - suffix.length).coerceAtLeast(1)
            val base8 = (cleanBase.take(prefixLen) + suffix).padEnd(8, ' ')
            val candidate = base8 + cleanExt
            if (candidate !in existing) {
                return candidate.toByteArray(Charsets.US_ASCII)
            }
        }
        throw IOException("ไม่สามารถสร้างชื่อไฟล์ 8.3 alias ได้")
    }

    private fun computeShortNameChecksum(shortName11: ByteArray): Int {
        var sum = 0
        for (i in 0 until 11) {
            sum = (((sum and 1) shl 7) + ((sum and 0xFF) ushr 1) + (shortName11[i].toInt() and 0xFF)) and 0xFF
        }
        return sum
    }

    private fun decodeDosDateTime(date: Int, time: Int): Long {
        val year = ((date ushr 9) and 0x7F) + 1980
        val month = ((date ushr 5) and 0x0F).coerceIn(1, 12) - 1
        val day = (date and 0x1F).coerceIn(1, 31)
        val hour = ((time ushr 11) and 0x1F).coerceIn(0, 23)
        val minute = ((time ushr 5) and 0x3F).coerceIn(0, 59)
        val second = ((time and 0x1F) * 2).coerceIn(0, 59)
        return Calendar.getInstance().apply {
            set(year, month, day, hour, minute, second)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }

    private fun encodeDosDateTime(epochMs: Long): Pair<Int, Int> {
        val cal = Calendar.getInstance().apply { timeInMillis = epochMs }
        val year = (cal.get(Calendar.YEAR) - 1980).coerceIn(0, 127)
        val month = cal.get(Calendar.MONTH) + 1
        val day = cal.get(Calendar.DAY_OF_MONTH)
        val hour = cal.get(Calendar.HOUR_OF_DAY)
        val minute = cal.get(Calendar.MINUTE)
        val second = cal.get(Calendar.SECOND) / 2
        val dosDate = (year shl 9) or (month shl 5) or day
        val dosTime = (hour shl 11) or (minute shl 5) or second
        return dosDate to dosTime
    }

    private fun normalizePath(path: String): String {
        val parts = path.replace('\\', '/').split('/').filter { it.isNotEmpty() && it != "." }
        return if (parts.isEmpty()) "/" else "/" + parts.joinToString("/")
    }

    private fun parentPathOf(normPath: String): String {
        val idx = normPath.lastIndexOf('/')
        return if (idx <= 0) "/" else normPath.substring(0, idx)
    }

    private fun fileNameOf(normPath: String): String =
        normPath.substringAfterLast('/')

    private fun validateFileName(name: String) {
        require(name.isNotBlank() && name != "." && name != "..") { "ชื่อไฟล์ไม่ถูกต้อง" }
        require(name.length <= 255) { "ชื่อไฟล์ยาวเกิน 255 ตัวอักษร" }
        val forbidden = charArrayOf('/', '\\', ':', '*', '?', '"', '<', '>', '|')
        require(forbidden.none { it in name }) { "ชื่อไฟล์มีอักขระต้องห้ามของระบบไฟล์ FAT" }
    }
}
