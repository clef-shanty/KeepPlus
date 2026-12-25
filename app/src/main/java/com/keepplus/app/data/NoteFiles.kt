package com.keepplus.app.data

import com.keepplus.app.text.MarkdownNote
import com.keepplus.app.text.mediaKind
import java.io.File
import java.io.InputStream

/** Attachment files on this device. A file never changes once written; an edit makes a new one. */
class AttachmentStore(val dir: File) {
    init { dir.mkdirs() }

    fun file(name: String) = File(dir, name)

    fun newName(extension: String) = "kp-${newUid()}.${extension.lowercase().filter { it.isLetterOrDigit() }.take(5)}"

    /** Copies in full or not at all. */
    fun write(name: String, source: InputStream) {
        val part = File(dir, "$name.part")
        try {
            part.outputStream().use { source.copyTo(it) }
            check(part.renameTo(file(name))) { "Could not save the file" }
        } finally {
            part.delete()
        }
    }

    companion object {
        const val FOLDER = "attachments"
        fun remoteName(file: String) = "$FOLDER/$file"
        /** Whether this app made the file and so may delete it from a synced folder. */
        fun isOurs(remoteName: String) = Regex("$FOLDER/kp-[0-9a-f]{32}\\.[a-z0-9]{1,5}").matches(remoteName)
    }
}

/** In a shared folder, pins, archiving and reminders stay private to each person. */
fun FullNote.toMarkdown(shared: Boolean) = MarkdownNote(
    uid = note.uid,
    title = note.title,
    body = note.body,
    isChecklist = note.isChecklist,
    labels = labels.map { it.name },
    color = note.color.takeIf { it != NoteColor.Default }?.name?.lowercase(),
    pinned = note.pinned && !shared,
    archived = note.archived && !shared,
    trashedAt = note.trashedAt,
    reminderAt = note.reminderAt.takeIf { !shared },
    repeat = note.reminderRepeat.takeIf { !shared && note.reminderAt != null && it != Repeat.None }?.name?.lowercase(),
    createdAt = note.createdAt,
    updatedAt = note.updatedAt,
    attachments = attachments.sortedBy { it.id }.map { it.name },
    extraMeta = note.extraMeta,
)

/** Writes [md] over [existing], or as a new note, and returns the note's id. Call in a transaction. */
suspend fun NoteDao.store(
    md: MarkdownNote,
    uid: String,
    existing: FullNote?,
    folderId: Long?,
    shared: Boolean,
    fileTime: Long,
    now: Long,
    store: AttachmentStore,
): Long {
    val old = existing?.note
    val textChanged = old != null && (old.title != md.title || old.body != md.body)
    val updated = md.updatedAt ?: fileTime
    val reminder = if (shared) old?.reminderAt else md.reminderAt
    val note = Note(
        id = old?.id ?: 0,
        uid = uid,
        title = md.title.replace('\n', ' '),
        body = md.body,
        isChecklist = md.isChecklist,
        color = NoteColor.entries.firstOrNull { it.name.equals(md.color, ignoreCase = true) } ?: NoteColor.Default,
        pinned = if (shared) old?.pinned ?: false else md.pinned,
        archived = if (shared) old?.archived ?: false else md.archived,
        trashedAt = md.trashedAt,
        createdAt = md.createdAt ?: old?.createdAt ?: updated,
        // Other editors do not update the date in the front matter, so fall back to the file's own.
        updatedAt = if (textChanged && updated <= old.updatedAt) maxOf(fileTime, old.updatedAt) else updated,
        reminderAt = reminder,
        reminderRepeat = if (shared) old?.reminderRepeat ?: Repeat.None
        else Repeat.entries.firstOrNull { it.name.equals(md.repeat, ignoreCase = true) } ?: Repeat.None,
        // A reminder that passed well before this note arrived is history, not something to announce.
        reminderNotified = if (reminder != old?.reminderAt && reminder != null && reminder < now - 60 * 60 * 1000) reminder
        else old?.reminderNotified,
        folderId = folderId,
        extraMeta = md.extraMeta,
    )
    val id = if (old == null) insert(note) else { update(note); note.id }

    detachAll(id)
    md.labels.forEach { attach(NoteLabel(id, label(it)?.id ?: insert(Label(name = it)))) }

    val current = existing?.attachments.orEmpty()
    current.filter { it.name !in md.attachments }.forEach { deleteAttachment(it.id) }
    md.attachments.distinct().filter { name -> current.none { it.name == name } }.forEach { name ->
        val kind = mediaKind(name) ?: return@forEach
        insert(Attachment(noteId = id, kind = MediaKind.valueOf(kind), name = name, file = store.newName(name.substringAfterLast('.'))))
    }
    return id
}
