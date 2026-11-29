package com.titipong.verapocket.guard

import android.os.ParcelFileDescriptor
import java.io.Closeable
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

interface RandomAccessBlockSource : Closeable {
    val sourceId: String
    val sizeBytes: Long
    val canWrite: Boolean

    fun readFully(offset: Long, dst: ByteArray, dstOffset: Int = 0, length: Int = dst.size - dstOffset)
    fun writeFully(offset: Long, src: ByteArray, srcOffset: Int = 0, length: Int = src.size - srcOffset)
    fun sync()
}

class FileChannelBlockSource(
    private val file: File,
    override val canWrite: Boolean,
    override val sourceId: String = file.canonicalPath
) : RandomAccessBlockSource {

    private val raf = RandomAccessFile(file, if (canWrite) "rw" else "r")
    private val channel: FileChannel = raf.channel

    override val sizeBytes: Long
        get() = channel.size()

    @Synchronized
    override fun readFully(offset: Long, dst: ByteArray, dstOffset: Int, length: Int) {
        val buf = ByteBuffer.wrap(dst, dstOffset, length)
        var pos = offset
        while (buf.hasRemaining()) {
            val read = channel.read(buf, pos)
            if (read < 0) {
                throw EOFException("Unexpected EOF at offset $pos (file size ${channel.size()})")
            }
            pos += read
        }
    }

    @Synchronized
    override fun writeFully(offset: Long, src: ByteArray, srcOffset: Int, length: Int) {
        if (!canWrite) throw IOException("Block source is opened read-only")
        val buf = ByteBuffer.wrap(src, srcOffset, length)
        var pos = offset
        while (buf.hasRemaining()) {
            val written = channel.write(buf, pos)
            if (written <= 0) {
                throw IOException("Zero bytes written at offset $pos")
            }
            pos += written
        }
    }

    @Synchronized
    override fun sync() {
        if (canWrite) {
            channel.force(true)
            raf.fd.sync()
        }
    }

    override fun close() {
        runCatching { if (canWrite) sync() }
        channel.close()
        raf.close()
    }
}

class ParcelFileDescriptorBlockSource(
    private val pfd: ParcelFileDescriptor,
    override val sourceId: String,
    override val canWrite: Boolean
) : RandomAccessBlockSource {

    private val inputStream = FileInputStream(pfd.fileDescriptor)
    private val outputStream = if (canWrite) FileOutputStream(pfd.fileDescriptor) else null
    private val readChannel: FileChannel = inputStream.channel
    private val writeChannel: FileChannel? = outputStream?.channel

    override val sizeBytes: Long
        get() {
            val stat = pfd.statSize
            return if (stat >= 0L) stat else readChannel.size()
        }

    @Synchronized
    override fun readFully(offset: Long, dst: ByteArray, dstOffset: Int, length: Int) {
        val buf = ByteBuffer.wrap(dst, dstOffset, length)
        var pos = offset
        while (buf.hasRemaining()) {
            val read = readChannel.read(buf, pos)
            if (read < 0) {
                throw EOFException("Unexpected EOF reading container at $pos")
            }
            pos += read
        }
    }

    @Synchronized
    override fun writeFully(offset: Long, src: ByteArray, srcOffset: Int, length: Int) {
        val wc = writeChannel ?: throw IOException("Container URI was opened in Read-Only mode")
        val buf = ByteBuffer.wrap(src, srcOffset, length)
        var pos = offset
        while (buf.hasRemaining()) {
            val written = wc.write(buf, pos)
            if (written <= 0) {
                throw IOException("Container write stalled at offset $pos (USB/storage disconnected?)")
            }
            pos += written
        }
    }

    @Synchronized
    override fun sync() {
        if (canWrite) {
            writeChannel?.force(true)
            pfd.fileDescriptor.sync()
        }
    }

    override fun close() {
        runCatching { if (canWrite) sync() }
        runCatching { writeChannel?.close() }
        runCatching { readChannel.close() }
        runCatching { outputStream?.close() }
        runCatching { inputStream.close() }
        pfd.close()
    }
}

/**
 * In-memory block source with optional fault injection hook for testing crash/unplug resilience.
 */
class InMemoryBlockSource(
    private val data: ByteArray,
    override val sourceId: String = "memory://vault.hc",
    override val canWrite: Boolean = true,
    var failAfterSectorWrites: Int? = null
) : RandomAccessBlockSource {

    var syncCount: Int = 0
        private set

    private var writesPerformed: Int = 0

    override val sizeBytes: Long
        get() = data.size.toLong()

    @Synchronized
    override fun readFully(offset: Long, dst: ByteArray, dstOffset: Int, length: Int) {
        require(offset >= 0L && offset + length <= data.size) {
            "Read out of bounds: offset=$offset len=$length size=${data.size}"
        }
        System.arraycopy(data, offset.toInt(), dst, dstOffset, length)
    }

    @Synchronized
    override fun writeFully(offset: Long, src: ByteArray, srcOffset: Int, length: Int) {
        if (!canWrite) throw IOException("Read-only InMemoryBlockSource")
        require(offset >= 0L && offset + length <= data.size) {
            "Write out of bounds: offset=$offset len=$length size=${data.size}"
        }
        val sectors = (length + 511) / 512
        val limit = failAfterSectorWrites
        if (limit != null && writesPerformed + sectors > limit) {
            val allowedBytes = ((limit - writesPerformed).coerceAtLeast(0)) * 512
            if (allowedBytes > 0 && allowedBytes <= length) {
                System.arraycopy(src, srcOffset, data, offset.toInt(), allowedBytes)
            }
            writesPerformed = limit
            throw IOException("Simulated power loss / USB OTG disconnect mid-write!")
        }
        System.arraycopy(src, srcOffset, data, offset.toInt(), length)
        writesPerformed += sectors
    }

    @Synchronized
    override fun sync() {
        syncCount++
    }

    fun rawBytes(): ByteArray = data

    override fun close() = Unit
}
