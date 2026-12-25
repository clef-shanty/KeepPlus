package com.keepplus.app

import android.database.Cursor
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract.Document
import android.provider.DocumentsProvider
import com.keepplus.app.data.AttachmentStore
import com.keepplus.app.sync.NoteDir
import com.keepplus.app.sync.RemoteFile
import java.io.File
import java.io.IOException
import java.io.InputStream

/** An ordinary directory. */
class FileDir(private val root: File) : NoteDir {
    private fun dir(attachments: Boolean) = if (attachments) File(root, AttachmentStore.FOLDER) else root
    private fun describe(f: File) = RemoteFile(f.name, f.length(), f.lastModified(), f.path)

    override fun list(attachments: Boolean): List<RemoteFile> {
        val files = dir(attachments).listFiles()
        if (files == null && !attachments) throw IOException("The folder can't be read")
        return files.orEmpty().filter { it.isFile }.map(::describe)
    }

    override fun open(file: RemoteFile) = File(file.ref).inputStream()

    override fun write(name: String, existing: RemoteFile?, attachments: Boolean, source: InputStream): RemoteFile {
        val target = existing?.let { File(it.ref) } ?: File(dir(attachments).apply { mkdirs() }, name)
        target.outputStream().use { source.copyTo(it) }
        return describe(target)
    }

    override fun delete(file: RemoteFile) {
        File(file.ref).delete()
    }
}

/** A folder offered to other apps the way Nextcloud or the phone's own storage does it. */
class TestProvider : DocumentsProvider() {
    override fun onCreate() = true
    private fun file(id: String) = if (id == "root") root else File(root, id)
    private fun id(f: File) = if (f == root) "root" else f.relativeTo(root).path

    private fun MatrixCursor.add(f: File) = newRow()
        .add(Document.COLUMN_DOCUMENT_ID, id(f)).add(Document.COLUMN_DISPLAY_NAME, f.name).add(Document.COLUMN_SIZE, f.length())
        .add(Document.COLUMN_LAST_MODIFIED, f.lastModified())
        .add(Document.COLUMN_MIME_TYPE, if (f.isDirectory) Document.MIME_TYPE_DIR else "application/octet-stream")

    override fun queryRoots(projection: Array<out String>?): Cursor = MatrixCursor(arrayOf("root_id"))
    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor =
        MatrixCursor(projection!!).apply { add(file(documentId)) }
    override fun queryChildDocuments(parent: String, projection: Array<out String>?, sortOrder: String?): Cursor =
        MatrixCursor(projection!!).apply { file(parent).listFiles()!!.forEach { add(it) } }
    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor =
        ParcelFileDescriptor.open(file(documentId), ParcelFileDescriptor.parseMode(mode))
    override fun createDocument(parent: String, mimeType: String, displayName: String): String {
        val f = File(file(parent), displayName)
        check(if (mimeType == Document.MIME_TYPE_DIR) f.mkdir() else f.createNewFile())
        return id(f)
    }
    override fun deleteDocument(documentId: String) { check(file(documentId).delete()) }
    override fun isChildDocument(parent: String, documentId: String) = true

    companion object {
        lateinit var root: File
    }
}
