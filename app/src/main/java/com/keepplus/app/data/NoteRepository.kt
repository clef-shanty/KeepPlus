package com.keepplus.app.data

import androidx.room.withTransaction
import com.keepplus.app.text.MarkdownNote
import com.keepplus.app.text.WikiLinks
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap

data class UndoMessage(val text: String, val undo: () -> Unit)
data class Rename(val oldTitle: String, val newTitle: String)
data class NoteText(val title: String, val body: String, val isChecklist: Boolean)

/**
 * All writes go through one fair lock in the order they were requested, and run in the app's
 * scope so leaving a screen never cancels a save.
 */
class NoteRepository(
    private val db: AppDatabase,
    private val scope: CoroutineScope,
    val attachments: AttachmentStore,
    private val now: () -> Long = System::currentTimeMillis,
) {
    internal val dao = db.notes()
    private val lock = Mutex()

    /** Every note, trashed ones included. Null until the first load. */
    val notes: StateFlow<List<FullNote>?> =
        dao.observeNotes().stateIn(scope, SharingStarted.Eagerly, null)

    val labels: StateFlow<List<Label>> =
        dao.observeLabels().stateIn(scope, SharingStarted.Eagerly, emptyList())

    /** Title key to note id, for every title a link can point at. */
    val titleIndex: StateFlow<Map<String, Long>> =
        notes.map { all -> index(all.orEmpty().map { it.note }) }
            .stateIn(scope, SharingStarted.Eagerly, emptyMap())

    /** Tells open editors to update links in text they are holding. */
    val renames = MutableSharedFlow<Rename>(extraBufferCapacity = 16)

    /** Notes whose text something other than their editor has changed, such as a sync. */
    val externalEdits = MutableSharedFlow<Long>(extraBufferCapacity = 64)

    /** Notes being typed in right now. Sync leaves these alone. */
    val busyNotes: MutableSet<Long> = ConcurrentHashMap.newKeySet()

    val folders: StateFlow<List<Folder>> =
        dao.observeFolders().stateIn(scope, SharingStarted.Eagerly, emptyList())

    /** Goes up when attachment files arrive, so screens showing a missing one look again. */
    val fileChanges = MutableStateFlow(0)

    val undoMessages = Channel<UndoMessage>(Channel.CONFLATED)

    private fun write(block: suspend () -> Unit) {
        scope.launch(start = CoroutineStart.UNDISPATCHED) { lock.withLock { block() } }
    }

    fun cleanUp() = write {
        dao.deleteTrashedBefore(now() - TRASH_DAYS * DAY)
        // Blank notes are left behind only if the app was killed while one was open.
        dao.delete(dao.fullNotes().filter { it.isBlank && it.note.updatedAt < now() - DAY }.map { it.note.id })
        val used = dao.allAttachments().map { it.file }.toSet()
        attachments.dir.listFiles().orEmpty()
            .filter { it.name !in used && it.lastModified() < now() - DAY }.forEach { it.delete() }
    }

    suspend fun note(id: Long): Note? = lock.withLock { dao.note(id) }

    suspend fun create(title: String = "", isChecklist: Boolean = false, labelId: Long? = null): Long =
        lock.withLock { insert(title, isChecklist, labelId) }

    /** The note a link points to, created if there is none yet. The flag is true when created. */
    suspend fun openOrCreate(target: String): Pair<Long, Boolean> = lock.withLock {
        index(dao.allNotes())[WikiLinks.key(target)]?.let { it to false }
            ?: (insert(target, false, null) to true)
    }

    private suspend fun insert(title: String, isChecklist: Boolean, labelId: Long?): Long = db.withTransaction {
        val time = now()
        val id = dao.insert(Note(title = title, isChecklist = isChecklist, createdAt = time, updatedAt = time))
        labelId?.let { dao.attach(NoteLabel(id, it)) }
        id
    }

    fun saveText(id: Long, text: NoteText) = write {
        val old = dao.note(id) ?: return@write
        if (NoteText(old.title, old.body, old.isChecklist) != text) {
            dao.setText(id, text.title, text.body, text.isChecklist, now())
        }
    }

    /** Updates links everywhere after note [id] changed title. */
    fun renameLinks(id: Long, oldTitle: String, newTitle: String) = write {
        val all = dao.allNotes()
        // If another note still has the old title, those links go on working and now mean that note.
        if (all.any { it.id != id && it.trashedAt == null && WikiLinks.key(it.title) == WikiLinks.key(oldTitle) }) {
            return@write
        }
        db.withTransaction {
            for (note in all) {
                val body = WikiLinks.rename(note.body, oldTitle, newTitle)
                if (body != note.body) dao.setBody(note.id, body)
            }
        }
        renames.emit(Rename(oldTitle, newTitle))
    }

    fun setColor(ids: Collection<Long>, color: NoteColor) = write { dao.setColor(ids, color) }

    fun setPinned(ids: Collection<Long>, pinned: Boolean) = write {
        db.withTransaction {
            dao.setPinned(ids, pinned)
            if (pinned) dao.setArchived(ids, false)
        }
    }

    fun setArchived(ids: Collection<Long>, archived: Boolean) {
        write { dao.setArchived(ids, archived) }
        undoMessages.trySend(
            UndoMessage(describe(ids, if (archived) "archived" else "unarchived")) {
                write { dao.setArchived(ids, !archived) }
            }
        )
    }

    fun trash(ids: Collection<Long>) {
        write { dao.setTrashed(ids, now()) }
        undoMessages.trySend(UndoMessage(describe(ids, "moved to trash")) { restore(ids) })
    }

    fun restore(ids: Collection<Long>) = write { dao.setTrashed(ids, null) }

    fun discardIfBlank(id: Long) = write {
        val note = dao.fullNotes().firstOrNull { it.note.id == id }
        if (note?.isBlank == true) dao.delete(listOf(id))
    }

    fun setReminder(id: Long, at: Long?, repeat: Repeat) = write { dao.setReminder(id, at, repeat, null) }

    // Attachments

    /** Copies [source] in as a new attachment. False if it could not be read. */
    suspend fun attach(noteId: Long, kind: MediaKind, extension: String, source: () -> InputStream?): Boolean =
        withContext(Dispatchers.IO) {
            val file = attachments.newName(extension)
            val copied = runCatching { source()?.let { attachments.write(file, it) } != null }.getOrDefault(false)
            copied && lock.withLock {
                (dao.note(noteId) != null).also {
                    if (it) dao.insert(Attachment(noteId = noteId, kind = kind, name = AttachmentStore.remoteName(file), file = file))
                    else attachments.file(file).delete()
                }
            }
        }

    /** Saves a drawing, in place of [replacing] if given. */
    fun saveDrawing(noteId: Long, svg: String, replacing: Attachment?) = write {
        val file = attachments.newName("svg")
        withContext(Dispatchers.IO) { attachments.write(file, svg.byteInputStream()) }
        val name = AttachmentStore.remoteName(file)
        when {
            dao.note(noteId) == null -> Unit
            replacing != null -> dao.update(replacing.copy(name = name, file = file))
            else -> dao.insert(Attachment(noteId = noteId, kind = MediaKind.Drawing, name = name, file = file))
        }
    }

    // The file itself goes at the next clean-up, so a sync that is copying it can finish.
    fun removeAttachment(id: Long) = write { dao.deleteAttachment(id) }

    // Folders

    /** Adds a folder, or points an existing one somewhere else. */
    suspend fun saveFolder(folder: Folder) = locked {
        // What was matched in the old place says nothing about the new one.
        if (folder.id != 0L) dao.deleteStates(folder.id)
        dao.put(folder)
    }

    /** Stops syncing. The notes stay here, and the files stay in the folder. */
    suspend fun forgetFolder(id: Long) = locked {
        dao.releaseNotes(id)
        dao.deleteStates(id)
        dao.deleteFolder(id)
    }

    /** Moves a note into a shared folder, or back to the user's own notes when [folderId] is null. */
    fun setFolder(noteId: Long, folderId: Long?) = write { db.withTransaction { move(noteId, folderId) } }

    private suspend fun move(noteId: Long, folderId: Long?) {
        dao.setFolder(noteId, folderId)
        // Files another app named are found only in the old folder, so take them along under our own names.
        dao.allAttachments().filter { it.noteId == noteId && !AttachmentStore.isOurs(it.name) && attachments.file(it.file).exists() }
            .forEach { dao.update(it.copy(name = AttachmentStore.remoteName(it.file))) }
    }

    // Used by sync and import

    suspend fun <T> locked(block: suspend () -> T): T = lock.withLock { db.withTransaction { block() } }

    /**
     * Writes a note that came from a file. When it replaces [existing], nothing is written and null
     * is returned if that note has changed since it was read.
     */
    suspend fun storeNote(
        md: MarkdownNote, uid: String, existing: FullNote?, folderId: Long?, shared: Boolean, fileTime: Long,
    ): FullNote? {
        val stored = locked {
            val current = dao.fullNote(uid)
            if (existing != null && current != existing) null
            else {
                dao.store(md, uid, existing, folderId, shared, fileTime, now(), attachments)
                dao.fullNote(uid)
            }
        }
        if (stored != null && existing != null) externalEdits.emit(stored.note.id)
        return stored
    }

    /** Keeps a second copy of a note under a new title. False if the note has changed since it was read. */
    suspend fun copyNote(source: FullNote, title: String): Boolean = locked {
        if (dao.fullNote(source.note.uid) != source) return@locked false
        val id = dao.insert(source.note.copy(id = 0, uid = newUid(), title = title, reminderAt = null))
        source.labels.forEach { dao.attach(NoteLabel(id, it.id)) }
        source.attachments.sortedBy { it.id }.forEach { a ->
            val file = attachments.newName(a.file.substringAfterLast('.'))
            val original = attachments.file(a.file)
            val here = original.exists()
            if (here) original.inputStream().use { attachments.write(file, it) }
            dao.insert(a.copy(id = 0, noteId = id, file = file, name = if (here) AttachmentStore.remoteName(file) else a.name))
        }
        true
    }

    fun filesChanged() = fileChanges.update { it + 1 }

    fun deleteForever(ids: Collection<Long>) = write { dao.delete(ids) }

    /** Creates the label if needed, then puts it on [noteId] when one is given. */
    fun addLabel(name: String, noteId: Long? = null) = write {
        val clean = name.trim()
        if (clean.isNotEmpty()) {
            val labelId = dao.label(clean)?.id ?: dao.insert(Label(name = clean))
            if (noteId != null) dao.attach(NoteLabel(noteId, labelId))
        }
    }

    fun setLabel(noteId: Long, labelId: Long, on: Boolean) = write {
        if (on) dao.attach(NoteLabel(noteId, labelId)) else dao.detach(noteId, labelId)
    }

    fun renameLabel(id: Long, name: String) = write {
        val clean = name.trim()
        val taken = dao.label(clean)?.let { it.id != id } ?: false
        if (clean.isNotEmpty() && !taken) dao.renameLabel(id, clean)
    }

    fun deleteLabel(id: Long) = write { dao.deleteLabel(id) }

    private fun describe(ids: Collection<Long>, what: String) =
        if (ids.size == 1) "Note $what" else "${ids.size} notes $what"

    companion object {
        const val TRASH_DAYS = 7
        private const val DAY = 24 * 60 * 60 * 1000L

        /** When titles repeat, the oldest note wins so a link's destination stays put. */
        fun index(notes: List<Note>): Map<String, Long> = notes
            .filter { it.trashedAt == null && WikiLinks.key(it.title).isNotEmpty() }
            .sortedByDescending { it.id }
            .associate { WikiLinks.key(it.title) to it.id }
    }
}
