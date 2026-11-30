package com.titipong.verapocket.provider

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.system.OsConstants
import android.webkit.MimeTypeMap
import com.titipong.verapocket.fs.VaultFileEntry
import com.titipong.verapocket.fs.VaultFileReader
import com.titipong.verapocket.service.VaultSessionManager
import java.io.FileNotFoundException
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/**
 * Zero-Disk-Write ContentProvider for opening decrypted files in external Android apps
 * (VLC, MX Player, Google Photos, PDF viewers, Office apps, etc.).
 *
 * Uses Android's `StorageManager.openProxyFileDescriptor` (API 26+) to provide a TRUE
 * random-access seekable ParcelFileDescriptor backed directly by VeraCrypt XTS sectors in RAM!
 * All tokens are revoked immediately when the vault locks.
 */
class VaultExternalFileProvider : ContentProvider() {

    private data class ExposedEntry(
        val sessionUnlockedAt: Long,
        val vaultPath: String,
        val displayName: String,
        val sizeBytes: Long,
        val mimeType: String
    )

    companion object {
        const val AUTHORITY = "com.titipong.verapocket.external"

        private val tokenMap = ConcurrentHashMap<String, ExposedEntry>()

        private val proxyIoHandler: Handler by lazy {
            val ht = HandlerThread("VeraPocketExternalProxyIO").apply { start() }
            Handler(ht.looper)
        }

        fun createExternalUri(entry: VaultFileEntry): Pair<Uri, String>? {
            val session = VaultSessionManager.activeSession.value ?: return null
            val mime = guessMimeType(entry.name)
            val token = UUID.randomUUID().toString()
            tokenMap[token] = ExposedEntry(
                sessionUnlockedAt = session.unlockedAtEpochMs,
                vaultPath = entry.path,
                displayName = entry.name,
                sizeBytes = entry.sizeBytes,
                mimeType = mime
            )
            // Include encoded filename in last path segment so external apps that inspect URI path see the extension
            val uri = Uri.Builder()
                .scheme("content")
                .authority(AUTHORITY)
                .appendPath(token)
                .appendPath(entry.name)
                .build()
            return uri to mime
        }

        fun revokeAllTokens() {
            tokenMap.clear()
        }

        fun guessMimeType(fileName: String): String {
            val ext = fileName.substringAfterLast('.', "").lowercase(Locale.US)
            return when (ext) {
                "jpg", "jpeg" -> "image/jpeg"
                "png" -> "image/png"
                "webp" -> "image/webp"
                "gif" -> "image/gif"
                "bmp" -> "image/bmp"
                "heic", "heif" -> "image/heic"
                "mp4", "m4v" -> "video/mp4"
                "mkv" -> "video/x-matroska"
                "webm" -> "video/webm"
                "mov" -> "video/quicktime"
                "3gp" -> "video/3gpp"
                "avi" -> "video/x-msvideo"
                "mp3" -> "audio/mpeg"
                "m4a" -> "audio/mp4"
                "wav" -> "audio/wav"
                "flac" -> "audio/flac"
                "ogg" -> "audio/ogg"
                "pdf" -> "application/pdf"
                "txt", "log", "md" -> "text/plain"
                "json" -> "application/json"
                "zip" -> "application/zip"
                else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
                    ?: "application/octet-stream"
            }
        }

        /**
         * Returns a MIME type that matches Android's [MimeTypeMap] for [fileName]'s exact extension.
         *
         * AOSP's `FileUtils.splitFileName` (used by both SAF `DocumentsContract.createDocument` and
         * `MediaStore.Downloads.insert`) compares the caller's MIME type against
         * `MimeTypeMap.getMimeTypeFromExtension(ext)` (defaulting to `"application/octet-stream"` when
         * unknown). Passing a mismatched MIME type causes Android to append a duplicate extension or
         * `.bin` (e.g. `photo.jpg.bin`). Returning the system-recognized MIME for the file's extension
         * guarantees the exported filename and extension stay 100% identical to the original.
         */
        fun exportSafeMimeType(fileName: String): String {
            val dotIdx = fileName.lastIndexOf('.')
            if (dotIdx > 0 && dotIdx < fileName.length - 1) {
                val ext = fileName.substring(dotIdx + 1).lowercase(Locale.US)
                val systemMime = runCatching {
                    MimeTypeMap.getSingleton()?.getMimeTypeFromExtension(ext)
                }.getOrNull()
                if (!systemMime.isNullOrBlank()) {
                    return systemMime
                }
            }
            return "application/octet-stream"
        }
    }

    override fun onCreate(): Boolean = true

    override fun getType(uri: Uri): String? {
        val exposed = resolveExposed(uri) ?: return null
        return exposed.mimeType
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? {
        val exposed = resolveExposed(uri) ?: return null
        val cols = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val cursor = MatrixCursor(cols, 1)
        val row = Array<Any?>(cols.size) { null }
        for (i in cols.indices) {
            when (cols[i]) {
                OpenableColumns.DISPLAY_NAME -> row[i] = exposed.displayName
                OpenableColumns.SIZE -> row[i] = exposed.sizeBytes
            }
        }
        cursor.addRow(row)
        return cursor
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode.contains('w') || mode.contains('t')) {
            throw SecurityException("External app access is strictly Read-Only to protect container integrity")
        }
        val exposed = resolveExposed(uri)
            ?: throw FileNotFoundException("Vault is locked or link expired")
        val session = VaultSessionManager.activeSession.value
            ?: throw FileNotFoundException("Vault is locked")
        if (session.unlockedAtEpochMs != exposed.sessionUnlockedAt || session.volume.isClosed) {
            throw FileNotFoundException("Vault session expired")
        }

        val reader = try {
            session.fileSystem.openFileReader(exposed.vaultPath)
        } catch (e: Exception) {
            throw FileNotFoundException("Failed to open encrypted file: ${e.message}")
        }

        val ctx = context
        val storageManager = ctx?.getSystemService(Context.STORAGE_SERVICE) as? StorageManager
        if (storageManager != null) {
            val proxyResult = runCatching {
                openSeekableProxyFd(storageManager, reader, exposed.sessionUnlockedAt)
            }
            if (proxyResult.isSuccess) {
                return proxyResult.getOrThrow()
            }
        }

        // Fallback to streaming pipe if StorageManager proxy FD is unavailable
        return openStreamingPipeFallback(reader)
    }

    private fun openSeekableProxyFd(
        storageManager: StorageManager,
        reader: VaultFileReader,
        sessionUnlockedAt: Long
    ): ParcelFileDescriptor {
        val callback = object : ProxyFileDescriptorCallback() {
            override fun onGetSize(): Long {
                ensureSessionStillActive(sessionUnlockedAt)
                return reader.sizeBytes
            }

            override fun onRead(offset: Long, size: Int, data: ByteArray): Int {
                ensureSessionStillActive(sessionUnlockedAt)
                if (offset < 0L) throw ErrnoException("onRead", OsConstants.EINVAL)
                if (offset >= reader.sizeBytes || size <= 0) return 0
                return try {
                    val read = reader.readAt(offset, data, 0, size)
                    if (read <= 0) 0 else read
                } catch (_: Throwable) {
                    throw ErrnoException("onRead", OsConstants.EIO)
                }
            }

            override fun onRelease() {
                runCatching { reader.close() }
            }
        }
        return storageManager.openProxyFileDescriptor(
            ParcelFileDescriptor.MODE_READ_ONLY,
            callback,
            proxyIoHandler
        )
    }

    private fun ensureSessionStillActive(expectedUnlockedAt: Long) {
        val active = VaultSessionManager.activeSession.value
        if (active == null || active.unlockedAtEpochMs != expectedUnlockedAt || active.volume.isClosed) {
            throw ErrnoException("vaultLocked", OsConstants.EIO)
        }
    }

    private fun openStreamingPipeFallback(reader: VaultFileReader): ParcelFileDescriptor {
        val pipe = ParcelFileDescriptor.createReliablePipe()
        val readSide = pipe[0]
        val writeSide = pipe[1]
        thread(name = "VeraPocketExtPipe") {
            reader.use { r ->
                ParcelFileDescriptor.AutoCloseOutputStream(writeSide).use { out ->
                    runCatching {
                        val buf = ByteArray(64 * 1024)
                        var pos = 0L
                        while (pos < r.sizeBytes) {
                            val n = r.readAt(pos, buf, 0, buf.size)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                            pos += n.toLong()
                        }
                        out.flush()
                    }.onFailure { err ->
                        runCatching { writeSide.closeWithError(err.message ?: "Pipe error") }
                    }
                }
            }
        }
        return readSide
    }

    private fun resolveExposed(uri: Uri): ExposedEntry? {
        val token = uri.pathSegments.firstOrNull() ?: return null
        val entry = tokenMap[token] ?: return null
        val active = VaultSessionManager.activeSession.value ?: return null
        if (active.unlockedAtEpochMs != entry.sessionUnlockedAt || active.volume.isClosed) {
            tokenMap.remove(token)
            return null
        }
        return entry
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
