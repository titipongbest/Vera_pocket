package com.titipong.verapocket.fs

import com.titipong.verapocket.guard.GuardedVeraCryptVolume
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

enum class FileSystemKind(val label: String) {
    FAT12("FAT12"),
    FAT16("FAT16"),
    FAT32("FAT32"),
    EXFAT("exFAT")
}

data class VaultFileEntry(
    val name: String,
    val path: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val lastModifiedEpochMs: Long,
    val firstCluster: Long,
    val createdEpochMs: Long = lastModifiedEpochMs
)

data class FatHealthReport(
    val fsKind: FileSystemKind,
    val volumeLabel: String,
    val totalCapacityBytes: Long,
    val freeSpaceBytes: Long,
    val clusterSizeBytes: Int,
    val totalClusters: Long,
    val fatMirrorsMatch: Boolean,
    val crossLinkedClusters: Int,
    val invalidChainEntries: Int,
    val totalFiles: Int,
    val totalDirectories: Int
) {
    val isHealthy: Boolean
        get() = fatMirrorsMatch && crossLinkedClusters == 0 && invalidChainEntries == 0
}

interface VaultFileReader : java.io.Closeable {
    val sizeBytes: Long
    fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int
}

interface VaultFileSystem {
    val fsKind: FileSystemKind
    val volumeLabel: String

    fun listDirectory(path: String): List<VaultFileEntry>
    fun readFile(path: String): ByteArray
    fun openFileReader(path: String): VaultFileReader
    fun writeFile(
        path: String,
        content: ByteArray,
        lastModifiedEpochMs: Long = System.currentTimeMillis(),
        createdEpochMs: Long = lastModifiedEpochMs
    )
    fun createDirectory(path: String)
    fun delete(path: String)
    fun move(sourcePath: String, targetDirPath: String)
    fun rename(sourcePath: String, newName: String)
    fun inspectIntegrity(): FatHealthReport
    fun syncFatMirrors()

    fun deleteRecursive(path: String) {
        val norm = if (path.startsWith("/")) path.trimEnd('/').ifEmpty { "/" } else "/${path.trimEnd('/')}"
        require(norm != "/") { "ไม่สามารถลบ Root directory ได้" }
        val parent = norm.substringBeforeLast('/').ifEmpty { "/" }
        val name = norm.substringAfterLast('/')
        val entry = listDirectory(parent).firstOrNull { it.name.equals(name, ignoreCase = true) }
            ?: throw IOException("ไม่พบรายการ '$name'")
        if (entry.isDirectory) {
            val children = listDirectory(entry.path)
            for (child in children) {
                deleteRecursive(child.path)
            }
        }
        delete(entry.path)
    }

    companion object {
        /**
         * Auto-detects superfloppy or MBR-partitioned FAT12/FAT16/FAT32 and exFAT inside [volume].
         */
        fun mount(volume: GuardedVeraCryptVolume): VaultFileSystem {
            val sector0 = volume.readPlainSector(0L)
            detectAtSector(volume, 0L, sector0)?.let { return it }

            // Check MBR partition table entries #1..#4 if sector 0 is an MBR
            val hasBootSig = (sector0[510].toInt() and 0xFF) == 0x55 &&
                (sector0[511].toInt() and 0xFF) == 0xAA
            if (hasBootSig) {
                for (slot in 0 until 4) {
                    val off = 446 + slot * 16
                    val partType = sector0[off + 4].toInt() and 0xFF
                    val lbaStart = ByteBuffer.wrap(sector0, off + 8, 4)
                        .order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFFFFFFL
                    if (partType != 0 && lbaStart > 0L && lbaStart < volume.totalSectorCount) {
                        val partSec = volume.readPlainSector(lbaStart)
                        detectAtSector(volume, lbaStart, partSec)?.let { return it }
                    }
                }
            }

            // Helpful diagnostics for unsupported desktop filesystems
            val oem = String(sector0, 3, 8, Charsets.US_ASCII)
            if (oem == "NTFS    ") {
                throw IOException(
                    "คอนเทนเนอร์นี้ฟอร์แมตด้วยระบบไฟล์ NTFS (แอปบนมือถือรองรับ FAT12/FAT16/FAT32 และ exFAT)"
                )
            }
            if (volume.totalSectorCount > 3) {
                val sec2 = volume.readPlainSector(2L)
                val extMagic = ByteBuffer.wrap(sec2).order(ByteOrder.LITTLE_ENDIAN).getShort(56).toInt() and 0xFFFF
                if (extMagic == 0xEF53) {
                    throw IOException(
                        "คอนเทนเนอร์นี้ฟอร์แมตด้วยระบบไฟล์ Linux ext2/ext3/ext4 (ปัจจุบันรองรับ FAT และ exFAT)"
                    )
                }
            }

            throw IOException("ไม่พบระบบไฟล์ FAT12/FAT16/FAT32 หรือ exFAT ที่ถูกต้องในคอนเทนเนอร์นี้")
        }

        private fun detectAtSector(
            volume: GuardedVeraCryptVolume,
            partOffset512: Long,
            bootSector: ByteArray
        ): VaultFileSystem? {
            if (ExFatFileSystem.looksLikeExFatBootSector(bootSector)) {
                return ExFatFileSystem.mountAt(volume, partOffset512, bootSector)
            }
            if (FatFileSystem.looksLikeFatBootSector(bootSector)) {
                return FatFileSystem.mountAt(volume, partOffset512, bootSector)
            }
            return null
        }
    }
}
