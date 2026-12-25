package com.keepplus.app.data

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.Junction
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Relation
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.keepplus.app.text.Checklist
import kotlinx.coroutines.flow.Flow
import java.util.UUID

enum class NoteColor { Default, Coral, Peach, Sand, Mint, Sage, Fog, Storm, Dusk, Blossom, Clay, Chalk }

enum class Repeat { None, Daily, Weekly, Monthly, Yearly }

enum class MediaKind { Image, Drawing, Audio }

fun newUid(): String = UUID.randomUUID().toString().replace("-", "")

@Entity(tableName = "notes", indices = [Index("uid", unique = true)])
data class Note(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String = "",
    val body: String = "",
    val isChecklist: Boolean = false,
    val color: NoteColor = NoteColor.Default,
    val pinned: Boolean = false,
    val archived: Boolean = false,
    val trashedAt: Long? = null,
    val createdAt: Long,
    val updatedAt: Long,
    /** The same on every device, unlike [id]. */
    val uid: String = newUid(),
    val reminderAt: Long? = null,
    val reminderRepeat: Repeat = Repeat.None,
    /** The [reminderAt] this device has already dealt with. Never synced. */
    val reminderNotified: Long? = null,
    /** The shared folder this note lives in, or null for the user's own notes. */
    val folderId: Long? = null,
    /** Front matter written by other apps, kept word for word. */
    val extraMeta: String = "",
) {
    /** The body without checkbox markers. */
    val plainText: String get() = if (isChecklist) Checklist.toText(Checklist.decode(body)) else body
}

@Entity(
    tableName = "attachments",
    indices = [Index("noteId")],
    foreignKeys = [ForeignKey(Note::class, ["id"], ["noteId"], onDelete = ForeignKey.CASCADE)],
)
data class Attachment(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val noteId: Long,
    val kind: MediaKind,
    /** The path written in the Markdown file. */
    val name: String,
    /** The file in this app's attachment store. It may not have arrived from the folder yet. */
    val file: String,
)

/** A folder kept in step with notes: the user's own (at most one) or one shared with others. */
@Entity(tableName = "folders")
data class Folder(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val uri: String,
    val shared: Boolean,
)

/** What a note and its file looked like when they last matched. */
@Entity(tableName = "sync_state", primaryKeys = ["folderId", "path"])
data class SyncState(
    val folderId: Long,
    val path: String,
    val uid: String,
    val fileHash: String,
    val fileModified: Long,
    val fileSize: Long,
    val noteHash: String,
    /** The file does not carry [uid] itself, so only its path identifies it. */
    val foreign: Boolean,
    /** The file was deleted elsewhere and the note was put in the trash because of it. */
    val missing: Boolean = false,
)

@Entity(tableName = "labels", indices = [Index("name", unique = true)])
data class Label(@PrimaryKey(autoGenerate = true) val id: Long = 0, val name: String)

@Entity(
    tableName = "note_labels",
    primaryKeys = ["noteId", "labelId"],
    indices = [Index("labelId")],
    foreignKeys = [
        ForeignKey(Note::class, ["id"], ["noteId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(Label::class, ["id"], ["labelId"], onDelete = ForeignKey.CASCADE),
    ],
)
data class NoteLabel(val noteId: Long, val labelId: Long)

data class FullNote(
    @Embedded val note: Note,
    @Relation(
        parentColumn = "id",
        entityColumn = "id",
        associateBy = Junction(NoteLabel::class, parentColumn = "noteId", entityColumn = "labelId"),
    )
    val labels: List<Label>,
    @Relation(parentColumn = "id", entityColumn = "noteId")
    val attachments: List<Attachment>,
) {
    val isBlank: Boolean get() = note.title.isBlank() && note.plainText.isBlank() && attachments.isEmpty()
}

@Dao
interface NoteDao {
    @Transaction
    @Query("SELECT * FROM notes ORDER BY updatedAt DESC, id DESC")
    fun observeNotes(): Flow<List<FullNote>>

    @Transaction
    @Query("SELECT * FROM notes")
    suspend fun fullNotes(): List<FullNote>

    @Transaction
    @Query("SELECT * FROM notes WHERE uid = :uid")
    suspend fun fullNote(uid: String): FullNote?

    @Query("SELECT * FROM notes")
    suspend fun allNotes(): List<Note>

    @Query("SELECT * FROM notes WHERE id = :id")
    suspend fun note(id: Long): Note?

    @Insert
    suspend fun insert(note: Note): Long

    @Update
    suspend fun update(note: Note)

    @Query("UPDATE notes SET reminderAt = :at, reminderRepeat = :repeat, reminderNotified = :notified WHERE id = :id")
    suspend fun setReminder(id: Long, at: Long?, repeat: Repeat, notified: Long?)

    @Query("UPDATE notes SET folderId = :folderId WHERE id = :id")
    suspend fun setFolder(id: Long, folderId: Long?)

    @Query("UPDATE notes SET title = :title, body = :body, isChecklist = :isChecklist, updatedAt = :now WHERE id = :id")
    suspend fun setText(id: Long, title: String, body: String, isChecklist: Boolean, now: Long)

    @Query("UPDATE notes SET body = :body WHERE id = :id")
    suspend fun setBody(id: Long, body: String)

    @Query("UPDATE notes SET color = :color WHERE id IN (:ids)")
    suspend fun setColor(ids: Collection<Long>, color: NoteColor)

    @Query("UPDATE notes SET pinned = :pinned WHERE id IN (:ids)")
    suspend fun setPinned(ids: Collection<Long>, pinned: Boolean)

    @Query("UPDATE notes SET archived = :archived WHERE id IN (:ids)")
    suspend fun setArchived(ids: Collection<Long>, archived: Boolean)

    @Query("UPDATE notes SET trashedAt = :trashedAt WHERE id IN (:ids)")
    suspend fun setTrashed(ids: Collection<Long>, trashedAt: Long?)

    @Query("DELETE FROM notes WHERE id IN (:ids)")
    suspend fun delete(ids: Collection<Long>)

    @Query("DELETE FROM notes WHERE trashedAt IS NOT NULL AND trashedAt < :before")
    suspend fun deleteTrashedBefore(before: Long)

    @Query("SELECT * FROM labels ORDER BY name COLLATE NOCASE")
    fun observeLabels(): Flow<List<Label>>

    @Query("SELECT * FROM labels WHERE name = :name COLLATE NOCASE LIMIT 1")
    suspend fun label(name: String): Label?

    @Insert
    suspend fun insert(label: Label): Long

    @Query("UPDATE labels SET name = :name WHERE id = :id")
    suspend fun renameLabel(id: Long, name: String)

    @Query("DELETE FROM labels WHERE id = :id")
    suspend fun deleteLabel(id: Long)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun attach(link: NoteLabel)

    @Query("DELETE FROM note_labels WHERE noteId = :noteId AND labelId = :labelId")
    suspend fun detach(noteId: Long, labelId: Long)

    @Query("DELETE FROM note_labels WHERE noteId = :noteId")
    suspend fun detachAll(noteId: Long)

    @Insert
    suspend fun insert(attachment: Attachment): Long

    @Update
    suspend fun update(attachment: Attachment)

    @Query("SELECT * FROM attachments")
    suspend fun allAttachments(): List<Attachment>

    @Query("DELETE FROM attachments WHERE id = :id")
    suspend fun deleteAttachment(id: Long)

    @Query("SELECT * FROM folders ORDER BY shared, name COLLATE NOCASE")
    fun observeFolders(): Flow<List<Folder>>

    @Query("SELECT * FROM folders ORDER BY id")
    suspend fun folders(): List<Folder>

    @Upsert
    suspend fun put(folder: Folder)

    @Query("DELETE FROM folders WHERE id = :id")
    suspend fun deleteFolder(id: Long)

    @Query("UPDATE notes SET folderId = NULL WHERE folderId = :id")
    suspend fun releaseNotes(id: Long)

    @Query("SELECT * FROM sync_state")
    suspend fun syncStates(): List<SyncState>

    @Upsert
    suspend fun put(state: SyncState)

    @Query("DELETE FROM sync_state WHERE folderId = :folderId AND path = :path")
    suspend fun deleteState(folderId: Long, path: String)

    @Query("DELETE FROM sync_state WHERE folderId = :folderId")
    suspend fun deleteStates(folderId: Long)
}

@Database(
    entities = [Note::class, Label::class, NoteLabel::class, Attachment::class, Folder::class, SyncState::class],
    version = 2,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun notes(): NoteDao
}

val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        listOf(
            "ALTER TABLE notes ADD COLUMN uid TEXT NOT NULL DEFAULT ''",
            "UPDATE notes SET uid = lower(hex(randomblob(16)))",
            "ALTER TABLE notes ADD COLUMN reminderAt INTEGER",
            "ALTER TABLE notes ADD COLUMN reminderRepeat TEXT NOT NULL DEFAULT 'None'",
            "ALTER TABLE notes ADD COLUMN reminderNotified INTEGER",
            "ALTER TABLE notes ADD COLUMN folderId INTEGER",
            "ALTER TABLE notes ADD COLUMN extraMeta TEXT NOT NULL DEFAULT ''",
            "CREATE UNIQUE INDEX index_notes_uid ON notes (uid)",
            "CREATE TABLE attachments (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, noteId INTEGER NOT NULL, " +
                "kind TEXT NOT NULL, name TEXT NOT NULL, file TEXT NOT NULL, " +
                "FOREIGN KEY(noteId) REFERENCES notes(id) ON UPDATE NO ACTION ON DELETE CASCADE)",
            "CREATE INDEX index_attachments_noteId ON attachments (noteId)",
            "CREATE TABLE folders (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, name TEXT NOT NULL, " +
                "uri TEXT NOT NULL, shared INTEGER NOT NULL)",
            "CREATE TABLE sync_state (folderId INTEGER NOT NULL, path TEXT NOT NULL, uid TEXT NOT NULL, " +
                "fileHash TEXT NOT NULL, fileModified INTEGER NOT NULL, fileSize INTEGER NOT NULL, " +
                "noteHash TEXT NOT NULL, `foreign` INTEGER NOT NULL, missing INTEGER NOT NULL, " +
                "PRIMARY KEY(folderId, path))",
        ).forEach(db::execSQL)
    }
}
