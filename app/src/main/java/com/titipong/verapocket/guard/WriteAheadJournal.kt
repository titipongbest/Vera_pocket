package com.titipong.verapocket.guard

import com.titipong.verapocket.crypto.SecureBytes
import com.titipong.verapocket.crypto.VeraCryptCrc32
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/**
 * Atomic Pre-Image Rollback Journal (.vpjournal).
 *
 * Before ANY sector of a VeraCrypt container is overwritten, the original ciphertext sectors
 * are written into a CRC-verified journal file and fsynced to private storage.
 * If Android kills the app, battery dies, or a USB OTG drive disconnects mid-write,
 * [rollback] restores the exact original encrypted sectors so the container is never corrupted.
 */
data class PendingJournalInfo(
    val journalFile: File,
    val operationName: String,
    val timestampEpochMs: Long,
    val containerSizeBytes: Long,
    val sectorCount: Int
)

object WriteAheadJournal {
    private const val MAGIC_VPJN = 0x56504A4E // "VPJN"
    private const val FORMAT_VERSION = 1
    private const val STATE_PREPARED: Byte = 0x5A
    private const val SECTOR_BYTES = 512
    private const val MAX_OPERATION_NAME_BYTES = 64
    private const val FIXED_HEADER_SIZE = 4 + 4 + 1 + 8 + 8 + 4 + 4 + MAX_OPERATION_NAME_BYTES // 97 bytes

    data class OriginalSectorRecord(
        val hostByteOffset: Long,
        val originalCiphertext512: ByteArray
    )

    fun journalFileFor(journalDir: File, sourceId: String): File {
        journalDir.mkdirs()
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(sourceId.toByteArray(Charsets.UTF_8))
        val hex = digest.joinToString("") { "%02x".format(it) }.take(24)
        return File(journalDir, "vault_$hex.vpjournal")
    }

    fun inspectPendingJournal(journalDir: File, sourceId: String): PendingJournalInfo? {
        val file = journalFileFor(journalDir, sourceId)
        if (!file.exists() || file.length() < FIXED_HEADER_SIZE) return null
        return runCatching {
            val parsed = readAndVerifyJournal(file) ?: return null
            PendingJournalInfo(
                journalFile = file,
                operationName = parsed.first.operationName,
                timestampEpochMs = parsed.first.timestampEpochMs,
                containerSizeBytes = parsed.first.containerSizeBytes,
                sectorCount = parsed.second.size
            )
        }.getOrNull()
    }

    /**
     * Step 1 of Atomic Write: writes all original ciphertext sectors to `.vpjournal.tmp`,
     * forces hardware fsync, and atomically renames to `.vpjournal`.
     */
    fun writePreparedJournal(
        journalDir: File,
        sourceId: String,
        operationName: String,
        containerSizeBytes: Long,
        records: List<OriginalSectorRecord>
    ): File {
        require(records.isNotEmpty()) { "Journal requires at least one sector record" }
        journalDir.mkdirs()
        val targetFile = journalFileFor(journalDir, sourceId)
        val tempFile = File(journalDir, "${targetFile.name}.tmp")

        val opBytes = operationName.toByteArray(Charsets.UTF_8)
        val clampedOpLen = opBytes.size.coerceAtMost(MAX_OPERATION_NAME_BYTES)
        val payloadRecordSize = 8 + SECTOR_BYTES
        val totalPayloadSize = records.size * payloadRecordSize
        val payloadBytes = ByteArray(totalPayloadSize)

        val payloadBuf = ByteBuffer.wrap(payloadBytes).order(ByteOrder.BIG_ENDIAN)
        for (rec in records) {
            require(rec.originalCiphertext512.size == SECTOR_BYTES) {
                "Each journal record must be exactly 512 bytes"
            }
            payloadBuf.putLong(rec.hostByteOffset)
            payloadBuf.put(rec.originalCiphertext512)
        }

        val payloadCrc = VeraCryptCrc32.compute(payloadBytes)
        val headerBytes = ByteArray(FIXED_HEADER_SIZE)
        val headerBuf = ByteBuffer.wrap(headerBytes).order(ByteOrder.BIG_ENDIAN)
        headerBuf.putInt(MAGIC_VPJN)
        headerBuf.putInt(FORMAT_VERSION)
        headerBuf.put(STATE_PREPARED)
        headerBuf.putLong(System.currentTimeMillis())
        headerBuf.putLong(containerSizeBytes)
        headerBuf.putInt(records.size)
        headerBuf.putInt(payloadCrc)
        val opField = ByteArray(MAX_OPERATION_NAME_BYTES)
        System.arraycopy(opBytes, 0, opField, 0, clampedOpLen)
        headerBuf.put(opField)

        RandomAccessFile(tempFile, "rw").use { raf ->
            raf.setLength(0L)
            raf.write(headerBytes)
            raf.write(payloadBytes)
            raf.channel.force(true)
            raf.fd.sync()
        }

        if (targetFile.exists() && !targetFile.delete()) {
            throw IOException("Failed to clear old journal file ${targetFile.name}")
        }
        if (!tempFile.renameTo(targetFile)) {
            throw IOException("Failed to finalize prepared journal ${targetFile.name}")
        }
        return targetFile
    }

    /**
     * Rolls back an interrupted write transaction by restoring every pre-image ciphertext sector
     * back into [blockSource], calling `sync()`, and securely deleting the journal.
     */
    fun rollback(journalFile: File, blockSource: RandomAccessBlockSource): Int {
        if (!blockSource.canWrite) {
            throw IOException("Cannot rollback journal while container is opened read-only")
        }
        val parsed = readAndVerifyJournal(journalFile)
            ?: throw IOException("Journal file is corrupted or incomplete; cannot rollback")

        val (meta, records) = parsed
        if (meta.containerSizeBytes != blockSource.sizeBytes) {
            throw IOException(
                "Container size mismatch: journal expects ${meta.containerSizeBytes}, got ${blockSource.sizeBytes}"
            )
        }

        for (rec in records) {
            blockSource.writeFully(rec.hostByteOffset, rec.originalCiphertext512)
        }
        blockSource.sync()

        // Verify restored sectors match pre-image CRC
        val checkBuf = ByteArray(SECTOR_BYTES)
        for (rec in records) {
            blockSource.readFully(rec.hostByteOffset, checkBuf)
            if (!checkBuf.contentEquals(rec.originalCiphertext512)) {
                throw IOException("Rollback verification failed at offset ${rec.hostByteOffset}")
            }
        }
        SecureBytes.wipe(checkBuf)
        secureDeleteJournal(journalFile)
        return records.size
    }

    fun secureDeleteJournal(journalFile: File) {
        if (!journalFile.exists()) return
        runCatching {
            val len = journalFile.length().toInt().coerceIn(0, 16 * 1024 * 1024)
            if (len > 0) {
                RandomAccessFile(journalFile, "rw").use { raf ->
                    val zeros = ByteArray(minOf(len, 8192))
                    var remaining = len
                    raf.seek(0L)
                    while (remaining > 0) {
                        val step = minOf(remaining, zeros.size)
                        raf.write(zeros, 0, step)
                        remaining -= step
                    }
                    raf.channel.force(true)
                    raf.fd.sync()
                }
            }
        }
        journalFile.delete()
    }

    private data class JournalHeaderMeta(
        val timestampEpochMs: Long,
        val containerSizeBytes: Long,
        val operationName: String
    )

    private fun readAndVerifyJournal(
        journalFile: File
    ): Pair<JournalHeaderMeta, List<OriginalSectorRecord>>? {
        val allBytes = journalFile.readBytes()
        if (allBytes.size < FIXED_HEADER_SIZE) return null

        val headerBuf = ByteBuffer.wrap(allBytes, 0, FIXED_HEADER_SIZE).order(ByteOrder.BIG_ENDIAN)
        val magic = headerBuf.int
        val version = headerBuf.int
        val state = headerBuf.get()
        if (magic != MAGIC_VPJN || version != FORMAT_VERSION || state != STATE_PREPARED) {
            return null
        }

        val timestamp = headerBuf.long
        val containerSize = headerBuf.long
        val recordCount = headerBuf.int
        val expectedPayloadCrc = headerBuf.int
        if (recordCount <= 0 || recordCount > 262_144) return null

        val opField = ByteArray(MAX_OPERATION_NAME_BYTES)
        headerBuf.get(opField)
        val opLen = opField.indexOf(0.toByte()).let { if (it < 0) opField.size else it }
        val opName = String(opField, 0, opLen, Charsets.UTF_8)

        val expectedPayloadBytes = recordCount * (8 + SECTOR_BYTES)
        if (allBytes.size != FIXED_HEADER_SIZE + expectedPayloadBytes) return null

        val actualCrc = VeraCryptCrc32.compute(allBytes, FIXED_HEADER_SIZE, expectedPayloadBytes)
        if (actualCrc != expectedPayloadCrc) return null

        val payloadBuf = ByteBuffer.wrap(
            allBytes,
            FIXED_HEADER_SIZE,
            expectedPayloadBytes
        ).order(ByteOrder.BIG_ENDIAN)

        val records = ArrayList<OriginalSectorRecord>(recordCount)
        repeat(recordCount) {
            val offset = payloadBuf.long
            val sector = ByteArray(SECTOR_BYTES)
            payloadBuf.get(sector)
            records.add(OriginalSectorRecord(offset, sector))
        }
        return JournalHeaderMeta(timestamp, containerSize, opName) to records
    }
}
