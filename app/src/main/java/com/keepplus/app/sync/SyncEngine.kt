package com.keepplus.app.sync

import com.keepplus.app.data.AttachmentStore
import com.keepplus.app.data.Folder
import com.keepplus.app.data.FullNote
import com.keepplus.app.data.NoteRepository
import com.keepplus.app.data.SyncState
import com.keepplus.app.data.newUid
import com.keepplus.app.data.toMarkdown
import com.keepplus.app.text.MarkdownNote
import com.keepplus.app.text.sha256
import kotlinx.coroutines.CancellationException
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Keeps notes and the Markdown files in a folder in step.
 *
 * Each note's last matching state is remembered, so a change on either side can be told apart from
 * a change on both. The rules never drop text: an edit beats a deletion, a deletion elsewhere only
 * moves the note to the trash, and when both sides changed, the older text is kept as a copy.
 */
class SyncEngine(
    private val repository: NoteRepository,
    private val openDir: (Folder) -> NoteDir,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val dao get() = repository.dao
    private val store get() = repository.attachments

    suspend fun sync(folder: Folder) = Pass(folder, openDir(folder)).run()

    private class Remote(val file: RemoteFile, val state: SyncState?, val hash: String, val note: MarkdownNote?)

    private inner class Pass(val folder: Folder, val dir: NoteDir) {
        private lateinit var states: MutableMap<String, SyncState>
        private lateinit var otherStates: List<SyncState>
        private lateinit var notes: MutableMap<String, FullNote>
        private val names = mutableSetOf<String>()
        private var personalId: Long? = null
        private var unreadable = 0
        private var firstPass = false

        private val remoteAttachments: MutableMap<String, RemoteFile> by lazy {
            dir.list(attachments = true).associateBy { "${AttachmentStore.FOLDER}/${it.name}" }.toMutableMap()
        }

        suspend fun run() {
            val listing = dir.list()
            repository.locked {
                val all = dao.syncStates()
                states = all.filter { it.folderId == folder.id }.associateBy { it.path }.toMutableMap()
                firstPass = states.isEmpty()
                otherStates = all.filter { it.folderId != folder.id }
                notes = dao.fullNotes().associateBy { it.note.uid }.toMutableMap()
                personalId = dao.folders().firstOrNull { !it.shared }?.id
            }
            if (listing.none { it.name == MARKER }) {
                // An unmounted or emptied folder must not look like every note being deleted.
                if (states.isNotEmpty()) throw IOException("The notes in this folder are gone. Choose the folder again.")
                dir.write(MARKER, null, false, MARKER_TEXT.byteInputStream())
            }
            listing.forEach { names += it.name.lowercase() }

            val files = listing.filter { it.name.endsWith(".md", ignoreCase = true) && !it.name.startsWith(".") }
            val present = files.map { it.name }.toSet()
            val claimed = mutableSetOf<String>()
            files.mapNotNull(::read)
                // A file that was already matched to a note keeps it if a copy of the file turns up.
                .sortedBy { r -> if (r.state != null && (r.note == null || r.note.uid == r.state.uid)) 0 else 1 }
                .forEach { handle(it, claimed) }

            states.values.toList().filter { it.path !in present && it.uid !in claimed }.forEach { fileGone(it) }

            val tracked = states.values.map { it.uid }.toSet()
            notes.values.toList().filter { it.isHere() && it.note.uid !in tracked && !it.isBlank }.forEach { push(it, null, null) }

            fetchAttachments(listing)
            if (unreadable > 0) throw IOException(if (unreadable == 1) "1 file couldn't be read" else "$unreadable files couldn't be read")
        }

        private fun FullNote.isHere() = (note.folderId ?: personalId) == folder.id
        private fun FullNote.fingerprint() = toMarkdown(folder.shared).fingerprint()

        private fun read(file: RemoteFile): Remote? {
            val state = states[file.name]
            if (state != null && !state.missing && state.fileModified == file.modified && state.fileSize == file.size) {
                return Remote(file, state, state.fileHash, null)
            }
            return try {
                load(file, state)
            } catch (e: IOException) {
                unreadable++
                null
            }
        }

        private fun load(file: RemoteFile, state: SyncState?): Remote {
            if (file.size > MAX_NOTE_BYTES) throw IOException("${file.name} is too large")
            val bytes = dir.open(file).use { it.readBytes() }
            if (bytes.size > MAX_NOTE_BYTES) throw IOException("${file.name} is too large")
            return Remote(file, state, sha256(bytes), MarkdownNote.parse(bytes.decodeToString(), stem(file.name)))
        }

        /** Works out which note a file belongs to, then brings the two together. */
        private suspend fun handle(remote: Remote, claimed: MutableSet<String>) {
            val state = remote.state
            val fileUid = remote.note?.uid
            var foreign = state?.foreign ?: false
            var uid = when {
                remote.note == null -> state!!.uid
                fileUid == null -> { foreign = true; state?.uid ?: newUid() }
                state?.foreign == true && fileUid == state.uid -> { foreign = false; fileUid }
                // Another device gave this file its id first, so use that one here too.
                state?.foreign == true && fileUid !in notes && fileUid !in claimed -> {
                    changeUid(state, fileUid)
                    foreign = false
                    fileUid
                }
                state?.foreign == true -> state.uid
                else -> { foreign = false; fileUid }
            }
            if (uid in claimed) { uid = newUid(); foreign = true }
            claimed += uid

            val base = states.values.firstOrNull { it.uid == uid }
            val local = notes[uid]
            val changed = base == null || remote.hash != base.fileHash
            when {
                local == null && !changed -> removeFile(remote, base)
                local == null -> pull(remote, uid, foreign, null, base)
                local.isHere() -> reconcile(
                    remote, foreign, local, base,
                    localChanged = base == null || local.fingerprint() != base.noteHash, remoteChanged = changed,
                )
                base != null ->
                    // Moved to another folder on this device. Someone else's newer edit is kept as its own note.
                    if (!changed) removeFile(remote, base) else pull(remote, newUid().also { claimed += it }, true, null, base)
                else -> arrivedFromElsewhere(remote, local, claimed)
            }
        }

        /**
         * A file here belongs to a note this device keeps somewhere else. Follow it only when it is
         * clear that the note was moved. An old copy turning up in a shared folder must neither
         * replace private text nor cause it to be shared.
         */
        private suspend fun arrivedFromElsewhere(remote: Remote, local: FullNote, claimed: MutableSet<String>) {
            val elsewhere = otherStates.firstOrNull { it.uid == local.note.uid }
            val print = local.toMarkdown(shared = local.note.folderId != null).fingerprint()
            val follow = when {
                // Still in its other folder. If it is on its way here, that folder will notice first.
                elsewhere != null && !elsewhere.missing -> return
                elsewhere != null -> print == elsewhere.noteHash
                // Reconnecting a folder that was disconnected before.
                else -> firstPass && remote.note!!.fingerprint() == local.toMarkdown(folder.shared).fingerprint()
            }
            if (follow) pull(remote, local.note.uid, false, local, null)
            else pull(remote, newUid().also { claimed += it }, true, null, null)
        }

        private suspend fun changeUid(state: SyncState, uid: String) {
            notes.remove(state.uid)?.let { old ->
                repository.locked { dao.note(old.note.id)?.let { dao.update(it.copy(uid = uid)) } }
                notes[uid] = old.copy(note = old.note.copy(uid = uid))
            }
            save(state.copy(uid = uid, foreign = false), null)
        }

        private suspend fun reconcile(
            remote: Remote, foreign: Boolean, local: FullNote, base: SyncState?, localChanged: Boolean, remoteChanged: Boolean,
        ) {
            if (!remoteChanged) {
                if (localChanged) push(local, base, remote)
                else if (base!!.path != remote.file.name || base.fileModified != remote.file.modified) {
                    save(state(remote.file, local.note.uid, remote.hash, base.noteHash, foreign), base)
                }
                return
            }
            val theirs = remote.note ?: load(remote.file, remote.state).note!!
            when {
                theirs.fingerprint() == local.fingerprint() -> save(state(remote.file, local.note.uid, remote.hash, local.fingerprint(), foreign), base)
                // Never change text under the user's fingers. It is sorted out once they stop editing.
                local.note.id in repository.busyNotes -> Unit
                !localChanged -> pull(remote, local.note.uid, foreign, local, base)
                theirs.title == local.note.title && theirs.body == local.note.body.trimEnd('\n') ->
                    pull(remote, local.note.uid, foreign, local, base, keep = local.attachments.map { it.name })
                (theirs.updatedAt ?: 0).coerceAtLeast(remote.file.modified) > local.note.updatedAt ->
                    if (repository.copyNote(local, conflictTitle(local.note.title))) pull(remote, local.note.uid, foreign, local, base)
                else -> {
                    repository.storeNote(
                        theirs.copy(title = conflictTitle(theirs.title)), newUid(), null, local.note.folderId, folder.shared,
                        remote.file.modified,
                    )
                    push(local, base, remote)
                }
            }
        }

        private fun conflictTitle(title: String) = "${title.ifBlank { "Untitled" }} (conflict ${
            DateTimeFormatter.ofPattern("d MMM HH.mm").withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(now()))
        })"

        /** File to note. */
        private suspend fun pull(
            remote: Remote, uid: String, foreign: Boolean, local: FullNote?, base: SyncState?, keep: List<String> = emptyList(),
        ) {
            val theirs = remote.note ?: load(remote.file, remote.state).note!!
            val folderId = folder.id.takeIf { folder.shared }
            val stored = repository.storeNote(
                theirs.copy(attachments = (theirs.attachments + keep).distinct()), uid, local, folderId, folder.shared, remote.file.modified,
            ) ?: return
            notes[uid] = stored
            // Attachments added here still have to be written out, so leave the note looking changed.
            val noteHash = if (keep.any { it !in theirs.attachments }) "" else stored.fingerprint()
            save(state(remote.file, uid, remote.hash, noteHash, foreign), base)
        }

        /** Note to file. */
        private suspend fun push(local: FullNote, base: SyncState?, remote: Remote?) {
            // A title being typed would rename the file at every pass.
            if (local.note.id in repository.busyNotes) return
            val old = remote?.let { load(it.file, it.state) }
            if (old != null && old.hash != remote.hash) return // Changed again just now. The next pass will see it.
            upload(local)
            val oldName = remote?.file?.name
            // Where only the case differs the file keeps its name, as some storage can't tell them apart.
            val stem = MarkdownNote.uniqueStem(MarkdownNote.stemFor(local.note.title)) {
                "$it.md".equals(oldName, ignoreCase = true) || "$it.md".lowercase() !in names
            }.let { if ("$it.md".equals(oldName, ignoreCase = true)) stem(oldName!!) else it }
            val md = local.toMarkdown(folder.shared)
            val name = "$stem.md"
            val inPlace = remote?.file?.takeIf { it.name == name }
            val bytes = md.render(stem).toByteArray()
            var written = dir.write(name, inPlace, false, bytes.inputStream())
            var hash = sha256(bytes)
            if (written.name != name) {
                // The folder chose another name, so the title has to be spelled out in the file.
                val again = md.render(stem(written.name)).toByteArray()
                written = dir.write(written.name, written, false, again.inputStream())
                hash = sha256(again)
            }
            names += written.name.lowercase()
            save(state(written, local.note.uid, hash, md.fingerprint(), foreign = false), base)
            if (old != null) {
                if (inPlace == null && !written.name.equals(oldName, ignoreCase = true)) {
                    dir.delete(old.file)
                    names -= old.file.name.lowercase()
                }
                deleteAttachments(old.note!!.attachments - md.attachments.toSet())
            }
        }

        private suspend fun removeFile(remote: Remote, base: SyncState?) {
            val old = load(remote.file, remote.state)
            if (old.hash != remote.hash) return
            dir.delete(remote.file)
            names -= remote.file.name.lowercase()
            deleteAttachments(old.note!!.attachments)
            base?.let { drop(it) }
        }

        private suspend fun fileGone(state: SyncState) {
            val local = notes[state.uid]
            when {
                local == null || !local.isHere() -> drop(state)
                local.fingerprint() != state.noteHash -> push(local, state, null)
                state.missing || local.note.id in repository.busyNotes -> Unit
                local.note.trashedAt != null -> { repository.deleteForever(listOf(local.note.id)); drop(state) }
                else -> {
                    val md = local.toMarkdown(folder.shared).copy(trashedAt = now())
                    val stored = repository.storeNote(md, state.uid, local, local.note.folderId, folder.shared, state.fileModified) ?: return
                    notes[state.uid] = stored
                    save(state.copy(missing = true, fileHash = "", noteHash = stored.fingerprint()), state)
                }
            }
        }

        private fun state(file: RemoteFile, uid: String, fileHash: String, noteHash: String, foreign: Boolean) =
            SyncState(folder.id, file.name, uid, fileHash, file.modified, file.size, noteHash, foreign)

        private suspend fun save(state: SyncState, replacing: SyncState?) = repository.locked {
            if (replacing != null && replacing.path != state.path && states[replacing.path]?.uid == replacing.uid) {
                dao.deleteState(folder.id, replacing.path)
                states -= replacing.path
            }
            dao.put(state)
            states[state.path] = state
        }

        private suspend fun drop(state: SyncState) = repository.locked {
            dao.deleteState(folder.id, state.path)
            states -= state.path
        }

        private fun upload(note: FullNote) {
            for (a in note.attachments) {
                val file = store.file(a.file)
                if (!AttachmentStore.isOurs(a.name) || a.name in remoteAttachments || !file.exists()) continue
                remoteAttachments[a.name] = file.inputStream().use { dir.write(a.name.substringAfter('/'), null, true, it) }
            }
        }

        private suspend fun deleteAttachments(paths: List<String>) {
            val ours = paths.filter(AttachmentStore::isOurs)
            if (ours.isEmpty()) return
            val used = repository.locked { dao.fullNotes() }.filter { it.isHere() }.flatMap { it.attachments }.map { it.name }.toSet()
            (ours - used).forEach { path -> remoteAttachments.remove(path)?.let(dir::delete) }
        }

        /** Files can arrive long after the note that uses them, so every pass looks for the ones still missing. */
        private fun fetchAttachments(listing: List<RemoteFile>) {
            val missing = notes.values.filter { it.isHere() }.flatMap { it.attachments }.filter { !store.file(it.file).exists() }
            if (missing.isEmpty()) return
            val byName = (listing + remoteAttachments.values).associateBy { it.name }
            for (a in missing) {
                val file = remoteAttachments[a.name] ?: byName[a.name.substringAfterLast('/')] ?: continue
                try {
                    dir.open(file).use { store.write(a.file, it) }
                    repository.filesChanged()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: IOException) {
                    unreadable++
                }
            }
        }
    }

    companion object {
        const val MARKER = "keepplus-folder.json"
        private const val MARKER_TEXT = "{\"app\": \"KeepPlus\", \"note\": \"Keep this file. It tells KeepPlus the folder is really there.\"}\n"
        private const val MAX_NOTE_BYTES = 1_000_000
        private fun stem(name: String) = name.dropLast(3)
    }
}
