package com.hippo.ehviewer

import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract.Document
import android.provider.DocumentsProvider
import java.io.File
import java.io.FileNotFoundException
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** No advertised roots. IDs are random, never paths supplied by a caller. */
class FaultDocuments : DocumentsProvider() {
    companion object {
        val root = UUID.randomUUID().toString()
        val names = linkedMapOf<String, String>()
        var fault = ""
        var afterMove: (() -> Unit)? = null
        private var pending = CountDownLatch(0)
        private val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_FLAGS)
        lateinit var directory: File

        fun create(name: String): String {
            val id = UUID.randomUUID().toString()
            check(File(directory, id).createNewFile())
            names[id] = name
            return id
        }

        fun file(id: String): File {
            check(pending.await(5, TimeUnit.SECONDS))
            if (id !in names) throw FileNotFoundException()
            return File(directory, id)
        }
    }

    override fun onCreate() = true
    override fun queryRoots(projection: Array<out String>?) = MatrixCursor(projection ?: arrayOf("root_id"))
    override fun isChildDocument(parentDocumentId: String, documentId: String) =
        parentDocumentId == root && documentId in names

    private fun MatrixCursor.row(id: String) {
        val folder = id == root
        addRow(columnNames.map {
            when (it) {
                Document.COLUMN_DOCUMENT_ID -> id
                Document.COLUMN_DISPLAY_NAME -> if (folder) "root" else names[id]
                Document.COLUMN_MIME_TYPE -> if (folder) Document.MIME_TYPE_DIR else "application/octet-stream"
                Document.COLUMN_SIZE -> if (folder) 0L else file(id).length()
                Document.COLUMN_FLAGS -> Document.FLAG_SUPPORTS_WRITE or Document.FLAG_SUPPORTS_RENAME or Document.FLAG_SUPPORTS_DELETE
                else -> null
            }
        })
    }

    override fun queryDocument(documentId: String, projection: Array<out String>?) =
        MatrixCursor(projection ?: columns).apply { if (documentId == root || documentId in names) row(documentId) }

    override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?, sortOrder: String?) =
        MatrixCursor(projection ?: columns).apply {
            check(parentDocumentId == root)
            names.keys.forEach { row(it) }
        }

    override fun createDocument(parentDocumentId: String, mimeType: String, displayName: String): String {
        check(parentDocumentId == root)
        return create(displayName)
    }

    override fun deleteDocument(documentId: String) {
        check(file(documentId).delete())
        names.remove(documentId)
    }

    override fun renameDocument(documentId: String, displayName: String): String {
        val staging = names.getValue(documentId).endsWith(".part")
        if (fault == "deny" || fault == "rollback" && !displayName.endsWith(".bak") ||
            fault == "publish" && staging || displayName in names.values) throw FileNotFoundException()
        val id = UUID.randomUUID().toString()
        check(file(documentId).renameTo(File(directory, id)))
        names.remove(documentId)
        names[id] = if (fault == "suffix" && staging) "$displayName (1)" else displayName
        if (displayName.endsWith(".bak")) afterMove?.invoke()
        return id
    }

    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        val target = file(documentId)
        if (fault == "revoked") throw SecurityException()
        if ('w' in mode && fault == "readonly") throw FileNotFoundException()
        if ('w' in mode && fault == "short") {
            val (reader, writer) = ParcelFileDescriptor.createPipe()
            val done = CountDownLatch(1)
            pending = done
            thread {
                try {
                    ParcelFileDescriptor.AutoCloseInputStream(reader).use { input ->
                        target.writeBytes(input.readBytes().take(3).toByteArray())
                    }
                } finally { done.countDown() }
            }
            return writer
        }
        if (mode == "r" && fault == "disconnect") {
            val (reader, writer) = ParcelFileDescriptor.createReliablePipe()
            java.io.FileOutputStream(writer.fileDescriptor).write(target.readBytes(), 0, 64)
            writer.closeWithError("fixture disconnect")
            return reader
        }
        return ParcelFileDescriptor.open(target, ParcelFileDescriptor.parseMode(mode))
    }
}
