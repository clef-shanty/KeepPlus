package com.keepplus.app.text

import java.net.URLDecoder
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/**
 * A note as a Markdown file: YAML front matter, the text, then one `![[file]]` line per attachment.
 * Sync, backup and import all use this one format.
 */
data class MarkdownNote(
    val uid: String? = null,
    val title: String,
    /** As stored by the app, so checklists are in [Checklist] form. */
    val body: String,
    val isChecklist: Boolean = false,
    val labels: List<String> = emptyList(),
    val color: String? = null,
    val pinned: Boolean = false,
    val archived: Boolean = false,
    val trashedAt: Long? = null,
    val reminderAt: Long? = null,
    val repeat: String? = null,
    val createdAt: Long? = null,
    val updatedAt: Long? = null,
    val attachments: List<String> = emptyList(),
    val extraMeta: String = "",
) {
    /** [stem] is the file name without `.md`. The title is written out only when they differ. */
    fun render(stem: String): String = render(stem, forComparison = false)

    /** Equal for two notes whose synced content is equal, wherever they are stored. */
    fun fingerprint(): String = sha256(
        copy(labels = labels.sorted(), attachments = attachments.distinct().sorted())
            .render(stem = null, forComparison = true).toByteArray()
    )

    private fun render(stem: String?, forComparison: Boolean): String = buildString {
        val taken = blocks(extraMeta).map { it.key }.toSet()
        fun meta(key: String, value: String?) {
            if (value != null && key !in taken) append(key).append(": ").append(value).append('\n')
        }
        append("---\n")
        if (!forComparison) meta(UID, uid)
        meta("title", if (title == stem) null else quote(title))
        if (!forComparison) {
            meta("created", createdAt?.let(::date))
            meta("updated", updatedAt?.let(::date))
        }
        meta("labels", labels.takeIf { it.isNotEmpty() }?.joinToString(", ", "[", "]", transform = ::quote))
        meta("color", color)
        meta("checklist", "true".takeIf { isChecklist })
        meta("pinned", "true".takeIf { pinned })
        meta("archived", "true".takeIf { archived })
        meta("trashed", trashedAt?.let(::date))
        meta("reminder", reminderAt?.let(::date))
        meta("repeat", repeat)
        if (extraMeta.isNotEmpty()) append(extraMeta.trimEnd('\n')).append('\n')
        append("---\n")
        val text = if (!isChecklist) body else
            Checklist.decode(body).joinToString("\n") { (if (it.checked) "- [x] " else "- [ ] ") + it.text }
        append(text.trimEnd('\n')).append('\n')
        if (attachments.isNotEmpty()) append('\n')
        attachments.forEach { append("![[").append(it).append("]]\n") }
    }

    companion object {
        private const val UID = "keepplus-id"
        private val TASK = Regex("^\\s*[-*+] \\[([ xX])\\] ?(.*)$")
        private val WIKI_EMBED = Regex("^\\s*!\\[\\[([^\\[\\]|]+)(?:\\|[^\\]]*)?\\]\\]\\s*$")
        private val MD_EMBED = Regex("^\\s*!\\[[^\\]]*\\]\\(<?([^()<>]+?)>?\\)\\s*$")

        fun parse(source: String, stem: String): MarkdownNote {
            val text = source.removePrefix("\uFEFF").replace("\r\n", "\n")
            var meta = ""
            var rest = text
            if (text.startsWith("---\n")) {
                val end = if (text.startsWith("---\n---")) 4 else text.indexOf("\n---", 3).let { if (it < 0) -1 else it + 1 }
                val after = end + 3
                if (end >= 0 && (after == text.length || text[after] == '\n')) {
                    meta = text.substring(4, end)
                    rest = text.substring((after + 1).coerceAtMost(text.length))
                }
            }

            val known = mutableMapOf<String, List<String>>()
            val extra = StringBuilder()
            for (block in blocks(meta)) {
                val ok = when (block.key) {
                    UID -> block.values.singleOrNull()?.matches(Regex("[0-9A-Za-z-]{8,64}")) == true
                    "title", "labels", "color", "repeat" -> true
                    "checklist", "pinned", "archived" -> block.values.singleOrNull() in setOf("true", "false")
                    "created", "updated", "trashed", "reminder" -> block.values.singleOrNull()?.let(::time) != null
                    else -> false
                }
                if (ok && block.key !in known) known[block.key] = block.values else extra.append(block.raw)
            }
            fun one(key: String) = known[key]?.firstOrNull()
            fun flag(key: String) = one(key) == "true"

            val attachments = mutableListOf<String>()
            val lines = rest.split('\n').filter { line ->
                val path = WIKI_EMBED.find(line)?.groupValues?.get(1)?.trim()
                    ?: MD_EMBED.find(line)?.groupValues?.get(1)?.trim()?.let(::decodePath)
                if (path != null && "://" !in path && mediaKind(path) != null) attachments.add(path).let { false } else true
            }
            val body = lines.joinToString("\n").trimEnd('\n')
            val filled = lines.filter { it.isNotBlank() }
            // Files from other apps have no flag, so a file of nothing but tasks counts as a checklist.
            val isChecklist = if (UID in known) flag("checklist")
            else flag("checklist") || filled.isNotEmpty() && filled.all { TASK.matches(it) }

            return MarkdownNote(
                uid = one(UID),
                title = one("title") ?: if ("title" in known) "" else stem,
                body = if (!isChecklist) body else Checklist.encode(filled.map { line ->
                    TASK.find(line)?.let { Checklist.Item(it.groupValues[1] != " ", it.groupValues[2]) }
                        ?: Checklist.Item(false, line.trim().removePrefix("- "))
                }),
                isChecklist = isChecklist,
                labels = (known["labels"] ?: blocks(meta).firstOrNull { it.key == "tags" }?.values.orEmpty())
                    .map { it.trim().removePrefix("#") }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() },
                color = one("color"),
                pinned = flag("pinned"),
                archived = flag("archived"),
                trashedAt = one("trashed")?.let(::time),
                reminderAt = one("reminder")?.let(::time),
                repeat = one("repeat"),
                createdAt = one("created")?.let(::time),
                updatedAt = one("updated")?.let(::time),
                attachments = attachments.distinct(),
                extraMeta = extra.toString(),
            )
        }

        /** A file name for [title] that every common file system, and Obsidian, accepts. */
        fun stemFor(title: String): String {
            val clean = title.replace(Regex("[\\\\/:*?\"<>|#^\\[\\]\\p{Cntrl}\\s]+"), " ").trim(' ', '.')
            val cut = clean.take(80).let { if (it.lastOrNull()?.isHighSurrogate() == true) it.dropLast(1) else it }.trim(' ', '.')
            return cut.ifEmpty { "Untitled" }
        }

        /** Adds a number to [stem] until [free] accepts it. */
        fun uniqueStem(stem: String, free: (String) -> Boolean): String =
            generateSequence(1) { it + 1 }.map { if (it == 1) stem else "$stem $it" }.first(free)

        // A small part of YAML: top-level keys with a plain, quoted, or list value.

        private class Block(val key: String, val raw: String, val values: List<String>)

        private fun blocks(meta: String): List<Block> {
            val groups = mutableListOf<MutableList<String>>()
            for (line in meta.split('\n').dropLastWhile { it.isEmpty() }) {
                val continues = line.isBlank() || line[0].isWhitespace() || line[0] == '-' || line[0] == '#'
                if (continues && groups.isNotEmpty()) groups.last() += line else groups += mutableListOf(line)
            }
            return groups.map { lines ->
                val key = lines[0].substringBefore(':').trim()
                val inline = lines[0].substringAfter(':', "").trim()
                val values = when {
                    inline.startsWith("[") -> items(inline.removePrefix("[").removeSuffix("]"))
                    inline.isNotEmpty() -> listOf(unquote(inline))
                    else -> lines.drop(1).map { it.trim() }.filter { it.startsWith("- ") }.map { unquote(it.drop(2).trim()) }
                }
                Block(key, lines.joinToString("\n", postfix = "\n"), values)
            }
        }

        private fun items(list: String): List<String> =
            Regex("\"(?:\\\\.|[^\"\\\\])*\"|'(?:''|[^'])*'|[^,]+").findAll(list)
                .map { unquote(it.value.trim()) }.filter { it.isNotEmpty() }.toList()

        private fun quote(text: String) =
            "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ") + "\""

        private fun unquote(text: String): String = when {
            text.length >= 2 && text.first() == '"' && text.last() == '"' ->
                text.substring(1, text.length - 1).replace(Regex("\\\\(.)")) { it.groupValues[1] }
            text.length >= 2 && text.first() == '\'' && text.last() == '\'' ->
                text.substring(1, text.length - 1).replace("''", "'")
            else -> text
        }

        private fun date(millis: Long) = Instant.ofEpochMilli(millis).truncatedTo(ChronoUnit.SECONDS).toString()

        private fun time(text: String): Long? = runCatching { Instant.parse(text) }
            .recoverCatching { LocalDateTime.parse(text).atZone(ZoneId.systemDefault()).toInstant() }
            .recoverCatching { LocalDate.parse(text).atStartOfDay(ZoneId.systemDefault()).toInstant() }
            .mapCatching { it.toEpochMilli() }.getOrNull()

        private fun decodePath(path: String) =
            runCatching { URLDecoder.decode(path.replace("+", "%2B"), "UTF-8") }.getOrDefault(path)
    }
}

/** "Image", "Drawing" or "Audio", judged by extension, or null for anything else. */
fun mediaKind(path: String): String? = when (path.substringAfterLast('.', "").lowercase()) {
    "jpg", "jpeg", "png", "webp", "gif", "heic", "heif", "bmp" -> "Image"
    "svg" -> "Drawing"
    "m4a", "mp3", "ogg", "wav", "aac", "3gp", "flac", "opus" -> "Audio"
    else -> null
}

fun sha256(bytes: ByteArray): String =
    java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(java.util.Locale.ROOT, it) }
