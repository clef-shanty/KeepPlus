package com.keepplus.app.sync

import com.keepplus.app.data.AttachmentStore
import com.keepplus.app.data.NoteRepository
import com.keepplus.app.data.newUid
import com.keepplus.app.data.toMarkdown
import com.keepplus.app.text.MarkdownNote
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class ImportResult(val added: Int, val alreadyHere: Int, val failed: Int)

/** Backups are a ZIP of the same Markdown files that sync writes. Import takes those or any others. */
class Backup(private val repository: NoteRepository, private val cacheDir: File) {
    private val store get() = repository.attachments

    /** Writes every note outside the trash and returns how many there were. */
    suspend fun export(out: OutputStream): Int = withContext(Dispatchers.IO) {
        val notes = repository.locked { repository.dao.fullNotes() }.filter { it.note.trashedAt == null && !it.isBlank }
        val names = mutableSetOf<String>()
        ZipOutputStream(out.buffered()).use { zip ->
            for (note in notes) {
                val stem = MarkdownNote.uniqueStem(MarkdownNote.stemFor(note.note.title)) { names.add(it.lowercase()) }
                zip.putNextEntry(ZipEntry("$stem.md").apply { time = note.note.updatedAt })
                zip.write(note.toMarkdown(shared = false).render(stem).toByteArray())
                zip.closeEntry()
            }
            for (a in notes.flatMap { it.attachments }.distinctBy { it.name.lowercase() }) {
                val file = store.file(a.file).takeIf { it.exists() } ?: continue
                zip.putNextEntry(ZipEntry(a.name))
                file.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
        notes.size
    }

    private class Source(val stem: String, val text: String, val time: Long)

    /** Each file is a name and a way to open it. ZIP files are looked into; the rest should be Markdown. */
    suspend fun import(files: List<Pair<String, () -> InputStream?>>): ImportResult = withContext(Dispatchers.IO) {
        val temp = File(cacheDir, "import-${newUid()}").apply { mkdirs() }
        try {
            val sources = mutableListOf<Source>()
            // Kept under numbers, never under the names in the ZIP, which could point anywhere.
            val media = mutableMapOf<String, File>()
            var failed = 0

            fun take(path: String, input: InputStream, time: Long) {
                val name = path.replace('\\', '/').substringAfterLast('/')
                if (name.startsWith(".") || "__MACOSX/" in path) return
                if (name.endsWith(".md", true) || name.endsWith(".markdown", true)) {
                    val bytes = input.readUpTo(MAX_NOTE_BYTES)
                    if (bytes == null) failed++ else sources += Source(name.substringBeforeLast('.'), bytes.decodeToString(), time)
                } else if (com.keepplus.app.text.mediaKind(name) != null) {
                    val file = File(temp, media.size.toString())
                    file.outputStream().use { input.copyTo(it) }
                    media[name.lowercase()] = file
                }
            }

            for ((name, open) in files) {
                try {
                    val input = open() ?: throw java.io.IOException("Can't open $name")
                    input.use {
                        if (name.endsWith(".zip", ignoreCase = true)) {
                            ZipInputStream(it.buffered()).use { zip ->
                                generateSequence { zip.nextEntry }.filter { e -> !e.isDirectory }
                                    .forEach { e -> take(e.name, zip, e.time.takeIf { t -> t > 0 } ?: System.currentTimeMillis()) }
                            }
                        } else take(name, it, System.currentTimeMillis())
                    }
                } catch (e: java.io.IOException) {
                    failed++
                }
            }

            var added = 0
            var same = 0
            val here = repository.locked { repository.dao.fullNotes() }
            val uids = here.map { it.note.uid }.toMutableSet()
            val prints = here.filter { it.note.trashedAt == null }.map { it.toMarkdown(false).fingerprint() }.toMutableSet()
            for (source in sources) {
                val md = MarkdownNote.parse(source.text, source.stem)
                if (md.fingerprint() in prints) { same++; continue }
                val renamed = md.attachments.associateWith { path ->
                    val found = media[path.substringAfterLast('/').lowercase()]
                    if (found == null || AttachmentStore.isOurs(path)) path
                    else AttachmentStore.remoteName(store.newName(path.substringAfterLast('.')))
                }
                val uid = md.uid?.takeIf { it !in uids } ?: newUid()
                // Never overwrite: a note that has changed since the backup gets the old version beside it.
                val title = if (md.uid != null && uid != md.uid) "${md.title.ifBlank { "Untitled" }} (imported)" else md.title
                val stored = repository.storeNote(
                    md.copy(title = title, trashedAt = null, attachments = renamed.values.toList()),
                    uid, null, null, shared = false, source.time,
                ) ?: continue
                for (a in stored.attachments) {
                    val original = renamed.entries.first { it.value == a.name }.key
                    media[original.substringAfterLast('/').lowercase()]?.inputStream()?.use { store.write(a.file, it) }
                }
                uids += uid
                prints += md.fingerprint()
                added++
            }
            repository.filesChanged()
            ImportResult(added, same, failed)
        } finally {
            temp.deleteRecursively()
        }
    }

    private fun InputStream.readUpTo(limit: Int): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val n = read(buffer)
            if (n < 0) return out.toByteArray()
            out.write(buffer, 0, n)
            if (out.size() > limit) return null
        }
    }

    private companion object {
        const val MAX_NOTE_BYTES = 1_000_000
    }
}
