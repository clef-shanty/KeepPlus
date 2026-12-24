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
import com.keepplus.app.text.Checklist
import kotlinx.coroutines.flow.Flow

enum class NoteColor { Default, Coral, Peach, Sand, Mint, Sage, Fog, Storm, Dusk, Blossom, Clay, Chalk }

@Entity(tableName = "notes")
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
) {
    /** The body without checkbox markers. */
    val plainText: String get() = if (isChecklist) Checklist.toText(Checklist.decode(body)) else body
    val isBlank: Boolean get() = title.isBlank() && plainText.isBlank()
}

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

data class NoteWithLabels(
    @Embedded val note: Note,
    @Relation(
        parentColumn = "id",
        entityColumn = "id",
        associateBy = Junction(NoteLabel::class, parentColumn = "noteId", entityColumn = "labelId"),
    )
    val labels: List<Label>,
)

@Dao
interface NoteDao {
    @Transaction
    @Query("SELECT * FROM notes ORDER BY updatedAt DESC, id DESC")
    fun observeNotes(): Flow<List<NoteWithLabels>>

    @Query("SELECT * FROM notes")
    suspend fun allNotes(): List<Note>

    @Query("SELECT * FROM notes WHERE id = :id")
    suspend fun note(id: Long): Note?

    @Insert
    suspend fun insert(note: Note): Long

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
}

@Database(entities = [Note::class, Label::class, NoteLabel::class], version = 1)
abstract class AppDatabase : RoomDatabase() {
    abstract fun notes(): NoteDao
}
