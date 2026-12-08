package com.titipong.verapocket.guard

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import com.titipong.verapocket.crypto.SecureBytes
import java.io.Closeable
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.security.MessageDigest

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
    override val sourceId: String = file.canonicalPath,
    private val deleteAndWipeOnClose: Boolean = false
) : RandomAccessBlockSource {

    private val raf = RandomAccessFile(file, if (canWrite) "rw" else "r")
    private val channel: FileChannel = raf.channel
    private var closed = false

    override val sizeBytes: Long
        get() = channel.size()

    @Synchronized
    override fun readFully(offset: Long, dst: ByteArray, dstOffset: Int, length: Int) {
        val buf = ByteBuffer.wrap(dst, dstOffset, length)
        var pos = offset
        while (buf.hasRemaining()) {
            val read = channel.read(buf, pos)
            if (read < 0) {
                throw EOFException("อ่านไฟล์เกินขนาดจริงที่ตำแหน่ง $pos (ขนาดไฟล์ ${channel.size()} bytes)")
            }
            pos += read
        }
    }

    @Synchronized
    override fun writeFully(offset: Long, src: ByteArray, srcOffset: Int, length: Int) {
        if (!canWrite) throw IOException("ไฟล์ถูกเปิดในโหมดอ่านอย่างเดียว")
        val buf = ByteBuffer.wrap(src, srcOffset, length)
        var pos = offset
        while (buf.hasRemaining()) {
            val written = channel.write(buf, pos)
            if (written <= 0) {
                throw IOException("ไม่สามารถเขียนข้อมูลที่ตำแหน่ง $pos ได้")
            }
            pos += written
        }
    }

    @Synchronized
    override fun sync() {
        if (canWrite && !closed) {
            channel.force(true)
            runCatching { raf.fd.sync() }
        }
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        runCatching { if (canWrite) sync() }
        runCatching { channel.close() }
        runCatching { raf.close() }
        if (deleteAndWipeOnClose && file.exists()) {
            secureWipeAndDeleteFile(file)
        }
    }
}

/**
 * Overwrites container header regions (or the entire file if <= 4 MiB) with zeroes, fsyncs,
 * and deletes the file so no staged encrypted container copy survives lock or force-kill.
 */
internal fun secureWipeAndDeleteFile(file: File): Boolean {
    if (!file.exists()) return true
    runCatching {
        val len = file.length()
        if (len > 0L) {
            RandomAccessFile(file, "rw").use { raf ->
                val zeros = ByteArray(16 * 1024)
                if (len <= 4L * 1024L * 1024L) {
                    var remaining = len
                    raf.seek(0L)
                    while (remaining > 0L) {
                        val step = minOf(remaining, zeros.size.toLong()).toInt()
                        raf.write(zeros, 0, step)
                        remaining -= step
                    }
                } else {
                    // Destroy primary + hidden header slots (first 256 KiB)
                    var remainingHead = minOf(len, 256L * 1024L)
                    raf.seek(0L)
                    while (remainingHead > 0L) {
                        val step = minOf(remainingHead, zeros.size.toLong()).toInt()
                        raf.write(zeros, 0, step)
                        remainingHead -= step
                    }
                    // Destroy embedded backup header slots (last 128 KiB)
                    val tailLen = minOf(len, 128L * 1024L)
                    val tailStart = (len - tailLen).coerceAtLeast(0L)
                    var remainingTail = tailLen
                    raf.seek(tailStart)
                    while (remainingTail > 0L) {
                        val step = minOf(remainingTail, zeros.size.toLong()).toInt()
                        raf.write(zeros, 0, step)
                        remainingTail -= step
                    }
                }
                runCatching { raf.fd.sync() }
            }
        }
    }
    return runCatching { file.delete() }.getOrDefault(false)
}

/**
 * Direct POSIX `Os.pread` / `Os.pwrite` block source over [ParcelFileDescriptor].
 *
 * Avoids wrapping `pfd.fileDescriptor` in `FileInputStream` / `FileOutputStream`,
 * preventing Android API 29+ `fdsan` SIGABRT crashes and double-close `EBADF` errors!
 */
class ParcelFileDescriptorBlockSource(
    private val pfd: ParcelFileDescriptor,
    override val sourceId: String,
    override val canWrite: Boolean
) : RandomAccessBlockSource {

    private var closed = false

    override val sizeBytes: Long
        get() {
            try {
                val st = Os.fstat(pfd.fileDescriptor)
                if (st.st_size >= 0L) return st.st_size
            } catch (_: ErrnoException) {
            }
            val stat = pfd.statSize
            if (stat >= 0L) return stat
            throw IOException("ไม่สามารถอ่านขนาดไฟล์จากผู้ให้บริการจัดเก็บข้อมูลนี้ได้")
        }

    @Synchronized
    override fun readFully(offset: Long, dst: ByteArray, dstOffset: Int, length: Int) {
        check(!closed) { "แหล่งข้อมูลถูกปิดแล้ว" }
        var remaining = length
        var curDst = dstOffset
        var curOff = offset
        while (remaining > 0) {
            val read = try {
                Os.pread(pfd.fileDescriptor, dst, curDst, remaining, curOff)
            } catch (e: ErrnoException) {
                if (e.errno == OsConstants.EINTR) continue
                throw IOException("อ่านข้อมูลคอนเทนเนอร์ล้มเหลวที่ offset $curOff: ${e.message}", e)
            }
            if (read <= 0) {
                throw EOFException("พบจุดสิ้นสุดไฟล์ก่อนกำหนดที่ offset $curOff")
            }
            curDst += read
            curOff += read.toLong()
            remaining -= read
        }
    }

    @Synchronized
    override fun writeFully(offset: Long, src: ByteArray, srcOffset: Int, length: Int) {
        check(!closed) { "แหล่งข้อมูลถูกปิดแล้ว" }
        if (!canWrite) {
            throw IOException("คอนเทนเนอร์ถูกเปิดแบบอ่านอย่างเดียว (ไม่มีสิทธิ์เขียน)")
        }
        var remaining = length
        var curSrc = srcOffset
        var curOff = offset
        while (remaining > 0) {
            val written = try {
                Os.pwrite(pfd.fileDescriptor, src, curSrc, remaining, curOff)
            } catch (e: ErrnoException) {
                if (e.errno == OsConstants.EINTR) continue
                throw IOException("เขียนข้อมูลคอนเทนเนอร์ล้มเหลวที่ offset $curOff: ${e.message}", e)
            }
            if (written <= 0) {
                throw IOException("การเขียนข้อมูลหยุดชะงักที่ offset $curOff (อุปกรณ์ USB อาจหลุด)")
            }
            curSrc += written
            curOff += written.toLong()
            remaining -= written
        }
    }

    @Synchronized
    override fun sync() {
        if (!canWrite || closed) return
        try {
            Os.fsync(pfd.fileDescriptor)
        } catch (e: ErrnoException) {
            // Some Android FUSE/SAF providers return EINVAL/ENOSYS/EROFS on fsync even after flushing
            if (e.errno != OsConstants.EINVAL &&
                e.errno != OsConstants.ENOSYS &&
                e.errno != OsConstants.EROFS
            ) {
                throw IOException("fsync ล้มเหลว: ${e.message}", e)
            }
        }
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        runCatching { if (canWrite) sync() }
        runCatching { pfd.close() }
    }
}

object AndroidContentBlockSource {

    private const val STAGED_DIR_NAME = "staged_containers"

    /**
     * Securely wipes and deletes any leftover staged container copies inside `noBackupFilesDir/staged_containers`
     * (for example, if the process was previously force-killed while a stream-only cloud container was open).
     */
    fun purgeStagedContainers(context: Context): Int {
        val stageDir = File(context.noBackupFilesDir, STAGED_DIR_NAME)
        if (!stageDir.exists() || !stageDir.isDirectory) return 0
        var removed = 0
        stageDir.listFiles()?.forEach { child ->
            if (child.isFile) {
                if (secureWipeAndDeleteFile(child)) {
                    removed++
                }
            }
        }
        return removed
    }

    /**
     * Opens any `file://` or `content://` URI reliably on Android:
     * - Uses direct `FileChannelBlockSource` for `file://` URIs.
     * - Uses `Os.pread` / `Os.pwrite` `ParcelFileDescriptorBlockSource` for seekable SAF files.
     * - Automatically falls back to staging stream-only / pipe `content://` URIs (e.g. Cloud / Share providers)
     *   in private `noBackupFilesDir` for Read-Only mounting instead of failing with `ESPIPE`!
     */
    fun openExisting(
        context: Context,
        uri: Uri,
        wantWrite: Boolean
    ): RandomAccessBlockSource {
        if (uri.scheme == "file") {
            val path = uri.path ?: throw IOException("พาธไฟล์ไม่ถูกต้อง: $uri")
            val f = File(path)
            val writable = wantWrite && f.canWrite()
            return FileChannelBlockSource(f, canWrite = writable, sourceId = uri.toString())
        }

        val resolver = context.contentResolver
        val rwPfd = if (wantWrite) {
            runCatching { resolver.openFileDescriptor(uri, "rw") }.getOrNull()
        } else {
            runCatching { resolver.openFileDescriptor(uri, "rw") }.getOrNull()
        }
        val canWrite = rwPfd != null
        val pfd = rwPfd ?: runCatching { resolver.openFileDescriptor(uri, "r") }.getOrNull()

        if (pfd != null) {
            val seekable = isSeekableRegularDescriptor(pfd)
            if (seekable) {
                return ParcelFileDescriptorBlockSource(
                    pfd = pfd,
                    sourceId = uri.toString(),
                    canWrite = canWrite
                )
            }
            runCatching { pfd.close() }
        }

        if (wantWrite) {
            throw IOException(
                "ผู้ให้บริการไฟล์นี้ไม่รองรับการเขียนแบบสุ่ม (Random-Access) กรุณาเปิดในโหมด Read-Only หรือย้ายไฟล์มาไว้ในความจำเครื่อง"
            )
        }

        // Stream-only provider fallback (Read-Only)
        val stageDir = File(context.noBackupFilesDir, "staged_containers").apply { mkdirs() }
        val hash = MessageDigest.getInstance("SHA-256")
            .digest(uri.toString().toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
            .take(16)
        val stageFile = File(stageDir, "ro_$hash.hc")

        resolver.openInputStream(uri)?.use { input ->
            FileOutputStream(stageFile).use { output ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val r = input.read(buf)
                    if (r <= 0) break
                    output.write(buf, 0, r)
                }
                output.flush()
                SecureBytes.wipe(buf)
            }
        } ?: throw IOException("ไม่สามารถเปิดอ่านสตรีมของไฟล์คอนเทนเนอร์นี้ได้")

        return FileChannelBlockSource(
            file = stageFile,
            canWrite = false,
            sourceId = uri.toString(),
            deleteAndWipeOnClose = true
        )
    }

    fun openForCreation(context: Context, uri: Uri): RandomAccessBlockSource {
        if (uri.scheme == "file") {
            val f = File(uri.path ?: throw IOException("พาธไฟล์ไม่ถูกต้อง"))
            f.parentFile?.mkdirs()
            return FileChannelBlockSource(f, canWrite = true, sourceId = uri.toString())
        }
        val pfd = context.contentResolver.openFileDescriptor(uri, "rw")
            ?: throw IOException("ไม่สามารถเปิดไฟล์ปลายทางแบบเขียน (rw) ได้")
        return ParcelFileDescriptorBlockSource(
            pfd = pfd,
            sourceId = uri.toString(),
            canWrite = true
        )
    }

    private fun isSeekableRegularDescriptor(pfd: ParcelFileDescriptor): Boolean {
        return try {
            val st = Os.fstat(pfd.fileDescriptor)
            if (!OsConstants.S_ISREG(st.st_mode) || st.st_size <= 0L) {
                false
            } else {
                val probe = ByteArray(1)
                val r = Os.pread(pfd.fileDescriptor, probe, 0, 1, 0L)
                r == 1
            }
        } catch (_: Throwable) {
            false
        }
    }
}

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
