package com.keepplus.app.sync

import android.content.ContentResolver
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import com.keepplus.app.data.AttachmentStore
import java.io.IOException
import java.io.InputStream

data class RemoteFile(val name: String, val size: Long, val modified: Long, val ref: String, val isDir: Boolean = false)

/** A folder of notes with an attachments folder inside it. Failures are thrown as [IOException]. */
interface NoteDir {
    /** The files directly in the folder, or directly in its attachments folder. */
    fun list(attachments: Boolean = false): List<RemoteFile>
    fun open(file: RemoteFile): InputStream
    /** Overwrites [existing], or creates [name]. The result carries the name actually used. */
    fun write(name: String, existing: RemoteFile?, attachments: Boolean, source: InputStream): RemoteFile
    fun delete(file: RemoteFile)
}

/** A folder the user picked, which may belong to any app that offers one, such as Nextcloud. */
class PickedDir(private val resolver: ContentResolver, private val tree: Uri) : NoteDir {
    private val root = DocumentsContract.getTreeDocumentId(tree)
    private var attachmentsId: String? = null

    override fun list(attachments: Boolean): List<RemoteFile> {
        val parent = if (attachments) findAttachments() ?: return emptyList() else root
        return guard { children(parent) }.filter { !it.isDir }
    }

    private fun children(parent: String): List<RemoteFile> =
        query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, parent))

    private fun query(uri: Uri): List<RemoteFile> {
        val columns = arrayOf(
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_SIZE,
            Document.COLUMN_LAST_MODIFIED, Document.COLUMN_MIME_TYPE,
        )
        val cursor = resolver.query(uri, columns, null as Bundle?, null) ?: throw IOException("The folder can't be read")
        return cursor.use {
            // A partial list would look as if notes had been deleted.
            if (it.extras?.getBoolean(DocumentsContract.EXTRA_LOADING) == true) throw IOException("The folder is still loading")
            it.extras?.getString(DocumentsContract.EXTRA_ERROR)?.let { error -> throw IOException(error) }
            buildList {
                while (it.moveToNext()) add(
                    RemoteFile(
                        name = it.getString(1).orEmpty(),
                        size = it.getLong(2),
                        modified = it.getLong(3),
                        ref = it.getString(0),
                        isDir = it.getString(4) == Document.MIME_TYPE_DIR,
                    )
                )
            }
        }
    }

    private fun findAttachments(): String? = attachmentsId
        ?: guard { children(root) }.firstOrNull { it.isDir && it.name == AttachmentStore.FOLDER }?.ref.also { attachmentsId = it }

    private fun uri(id: String) = DocumentsContract.buildDocumentUriUsingTree(tree, id)

    override fun open(file: RemoteFile): InputStream =
        guard { resolver.openInputStream(uri(file.ref)) } ?: throw IOException("Can't open ${file.name}")

    override fun write(name: String, existing: RemoteFile?, attachments: Boolean, source: InputStream): RemoteFile = guard {
        val target = if (existing != null) uri(existing.ref) else {
            val parent = if (!attachments) root else findAttachments() ?: DocumentsContract.getDocumentId(
                create(root, Document.MIME_TYPE_DIR, AttachmentStore.FOLDER)
            ).also { attachmentsId = it }
            // This type keeps the name exactly as given; others may get a second extension.
            create(parent, "application/octet-stream", name)
        }
        (resolver.openOutputStream(target, "wt") ?: throw IOException("Can't write $name")).use { source.copyTo(it) }
        query(target).firstOrNull() ?: throw IOException("Can't read back $name")
    }

    private fun create(parent: String, type: String, name: String): Uri =
        DocumentsContract.createDocument(resolver, uri(parent), type, name) ?: throw IOException("Can't create $name")

    override fun delete(file: RemoteFile) {
        guard { DocumentsContract.deleteDocument(resolver, uri(file.ref)) }
    }

    /** Other apps' folders can fail in any way they like, including with unchecked exceptions. */
    private fun <T> guard(block: () -> T): T = try {
        block()
    } catch (e: SecurityException) {
        throw IOException("KeepPlus no longer has access to this folder. Choose it again.", e)
    } catch (e: RuntimeException) {
        throw IOException(e.message ?: "The folder can't be reached", e)
    }
}
