package com.titipong.verapocket.provider

import android.database.Cursor
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import android.webkit.MimeTypeMap
import com.titipong.verapocket.R
import com.titipong.verapocket.service.VaultSessionManager
import java.io.FileNotFoundException
import kotlin.concurrent.thread

/**
 * Exposes the unlocked VeraCrypt container directly to Android's Storage Access Framework (SAF)
 * using zero-disk-write in-memory pipe streaming.
 */
class VeraPocketDocumentsProvider : DocumentsProvider() {

    companion object {
        const val AUTHORITY = "com.titipong.verapocket.documents"
        private const val ROOT_ID = "verapocket_active_root"

        private val DEFAULT_ROOT_PROJECTION = arrayOf(
            Root.COLUMN_ROOT_ID,
            Root.COLUMN_FLAGS,
            Root.COLUMN_ICON,
            Root.COLUMN_TITLE,
            Root.COLUMN_SUMMARY,
            Root.COLUMN_DOCUMENT_ID
        )

        private val DEFAULT_DOCUMENT_PROJECTION = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_LAST_MODIFIED,
            Document.COLUMN_FLAGS,
            Document.COLUMN_SIZE
        )
    }

    override fun onCreate(): Boolean = true

    override fun queryRoots(projection: Array<out String>?): Cursor {
        val result = MatrixCursor(projection ?: DEFAULT_ROOT_PROJECTION)
        val session = VaultSessionManager.activeSession.value ?: return result

        result.newRow().apply {
            add(Root.COLUMN_ROOT_ID, ROOT_ID)
            add(Root.COLUMN_FLAGS, Root.FLAG_LOCAL_ONLY)
            add(Root.COLUMN_ICON, R.drawable.ic_vault_shield)
            add(Root.COLUMN_TITLE, "VeraPocket")
            add(Root.COLUMN_SUMMARY, session.displayName)
            add(Root.COLUMN_DOCUMENT_ID, "/")
        }
        return result
    }

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor {
        val result = MatrixCursor(projection ?: DEFAULT_DOCUMENT_PROJECTION)
        val session = VaultSessionManager.activeSession.value
            ?: throw FileNotFoundException("Vault is locked")

        if (documentId == "/") {
            result.newRow().apply {
                add(Document.COLUMN_DOCUMENT_ID, "/")
                add(Document.COLUMN_MIME_TYPE, Document.MIME_TYPE_DIR)
                add(Document.COLUMN_DISPLAY_NAME, session.displayName)
                add(Document.COLUMN_LAST_MODIFIED, session.unlockedAtEpochMs)
                add(Document.COLUMN_FLAGS, 0)
                add(Document.COLUMN_SIZE, 0L)
            }
            return result
        }

        val parent = documentId.substringBeforeLast('/').ifEmpty { "/" }
        val name = documentId.substringAfterLast('/')
        val entry = session.fileSystem.listDirectory(parent)
            .firstOrNull { it.name == name }
            ?: throw FileNotFoundException("Not found: $documentId")

        appendEntryRow(result, entry.path, entry.name, entry.isDirectory, entry.sizeBytes, entry.lastModifiedEpochMs)
        return result
    }

    override fun queryChildDocuments(
        parentDocumentId: String,
        projection: Array<out String>?,
        sortOrder: String?
    ): Cursor {
        val result = MatrixCursor(projection ?: DEFAULT_DOCUMENT_PROJECTION)
        val session = VaultSessionManager.activeSession.value
            ?: throw FileNotFoundException("Vault is locked")

        for (entry in session.fileSystem.listDirectory(parentDocumentId)) {
            appendEntryRow(
                result,
                entry.path,
                entry.name,
                entry.isDirectory,
                entry.sizeBytes,
                entry.lastModifiedEpochMs
            )
        }
        return result
    }

    override fun openDocument(
        documentId: String,
        mode: String,
        signal: CancellationSignal?
    ): ParcelFileDescriptor {
        val session = VaultSessionManager.activeSession.value
            ?: throw FileNotFoundException("Vault is locked")

        val bytes = session.fileSystem.readFile(documentId)
        val pipe = ParcelFileDescriptor.createReliablePipe()
        val readSide = pipe[0]
        val writeSide = pipe[1]

        thread(name = "VeraPocketPipeStream") {
            ParcelFileDescriptor.AutoCloseOutputStream(writeSide).use { out ->
                runCatching {
                    out.write(bytes)
                    out.flush()
                }.onFailure { err ->
                    runCatching { writeSide.closeWithError(err.message ?: "Stream error") }
                }
            }
        }
        return readSide
    }

    private fun appendEntryRow(
        cursor: MatrixCursor,
        docId: String,
        name: String,
        isDir: Boolean,
        size: Long,
        lastModified: Long
    ) {
        val mime = if (isDir) {
            Document.MIME_TYPE_DIR
        } else {
            val ext = name.substringAfterLast('.', "").lowercase()
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
        }
        cursor.newRow().apply {
            add(Document.COLUMN_DOCUMENT_ID, docId)
            add(Document.COLUMN_MIME_TYPE, mime)
            add(Document.COLUMN_DISPLAY_NAME, name)
            add(Document.COLUMN_LAST_MODIFIED, lastModified)
            add(Document.COLUMN_FLAGS, 0)
            add(Document.COLUMN_SIZE, size)
        }
    }
}
