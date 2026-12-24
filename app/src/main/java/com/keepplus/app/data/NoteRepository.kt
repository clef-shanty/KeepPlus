package com.keepplus.app.data

import androidx.room.withTransaction
import com.keepplus.app.text.WikiLinks
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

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
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val dao = db.notes()
    private val lock = Mutex()

    /** Every note, trashed ones included. Null until the first load. */
    val notes: StateFlow<List<NoteWithLabels>?> =
        dao.observeNotes().stateIn(scope, SharingStarted.Eagerly, null)

    val labels: StateFlow<List<Label>> =
        dao.observeLabels().stateIn(scope, SharingStarted.Eagerly, emptyList())

    /** Title key to note id, for every title a link can point at. */
    val titleIndex: StateFlow<Map<String, Long>> =
        notes.map { all -> index(all.orEmpty().map { it.note }) }
            .stateIn(scope, SharingStarted.Eagerly, emptyMap())

    /** Tells open editors to update links in text they are holding. */
    val renames = MutableSharedFlow<Rename>(extraBufferCapacity = 16)

    val undoMessages = Channel<UndoMessage>(Channel.CONFLATED)

    private fun write(block: suspend () -> Unit) {
        scope.launch(start = CoroutineStart.UNDISPATCHED) { lock.withLock { block() } }
    }

    fun cleanUp() = write {
        dao.deleteTrashedBefore(now() - TRASH_DAYS * DAY)
        // Blank notes are left behind only if the app was killed while one was open.
        dao.delete(dao.allNotes().filter { it.isBlank && it.updatedAt < now() - DAY }.map { it.id })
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
