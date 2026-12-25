package com.keepplus.app.text

/** A `[[target]]` or `[[target|alias]]` link found in note text. */
data class WikiLink(val target: String, val alias: String?, val start: Int, val end: Int) {
    val label: String get() = alias ?: target
}

/** An unfinished `[[query` just before the cursor. */
data class LinkQuery(val start: Int, val end: Int, val text: String)

/** Text as shown in reading mode, with the brackets hidden. */
class RenderedText(
    val text: String,
    val links: List<RenderedLink>,
    private val segments: List<Segment>,
) {
    data class RenderedLink(val start: Int, val end: Int, val link: WikiLink)
    data class Segment(val shownStart: Int, val sourceStart: Int, val length: Int)

    /** Maps a position in [text] back to the matching position in the original source. */
    fun toSource(offset: Int): Int {
        val s = segments.lastOrNull { it.shownStart <= offset } ?: return 0
        return s.sourceStart + (offset - s.shownStart).coerceAtMost(s.length)
    }
}

object WikiLinks {
    /** `![[file]]` embeds a file and is not a link. */
    private val LINK = Regex("(?<!!)\\[\\[([^\\[\\]|\\n]+)(?:\\|([^\\[\\]\\n]*))?\\]\\]")
    private val RESERVED = Regex("[\\[\\]|\\s]+")

    fun find(text: String): List<WikiLink> = LINK.findAll(text)
        .filter { it.groupValues[1].isNotBlank() }
        .map {
            WikiLink(
                target = it.groupValues[1].trim(),
                alias = it.groupValues[2].trim().ifEmpty { null },
                start = it.range.first,
                end = it.range.last + 1,
            )
        }.toList()

    /** The form of a title that can be written inside `[[ ]]`. */
    fun targetFor(title: String): String = title.replace(RESERVED, " ").trim()

    /** Titles and link targets match when their keys match: case and spacing are ignored. */
    fun key(title: String): String = targetFor(title).lowercase()

    /** Points links at [oldTitle] to [newTitle] instead, leaving aliases alone. */
    fun rename(text: String, oldTitle: String, newTitle: String): String {
        val oldKey = key(oldTitle)
        val target = targetFor(newTitle)
        if (oldKey.isEmpty() || target.isEmpty()) return text
        return LINK.replace(text) {
            if (key(it.groupValues[1]) != oldKey) it.value
            else it.groupValues[2].let { alias -> if (alias.isBlank()) "[[$target]]" else "[[$target|$alias]]" }
        }
    }

    fun queryAt(text: String, cursor: Int): LinkQuery? {
        if (cursor < 2) return null
        val start = text.lastIndexOf("[[", cursor - 2)
        if (start < 0) return null
        val query = text.substring(start + 2, cursor)
        if (query.any { it in "[]|\n" }) return null
        // Already closed further along: this is a finished link, not a query.
        val next = text.indexOfAny(charArrayOf('[', ']', '\n'), cursor)
        if (next >= 0 && text.startsWith("]]", next)) return null
        return LinkQuery(start, cursor, query)
    }

    fun linkAt(text: String, cursor: Int): WikiLink? =
        find(text).firstOrNull { cursor > it.start && cursor <= it.end }

    fun render(source: String): RenderedText {
        val out = StringBuilder()
        val links = mutableListOf<RenderedText.RenderedLink>()
        val segments = mutableListOf<RenderedText.Segment>()
        fun copy(from: Int, text: String) {
            segments += RenderedText.Segment(out.length, from, text.length)
            out.append(text)
        }
        var at = 0
        for (link in find(source)) {
            copy(at, source.substring(at, link.start))
            val shownStart = out.length
            val labelFrom = if (link.alias == null) link.start + 2 else source.indexOf('|', link.start) + 1
            copy(source.indexOf(link.label, labelFrom), link.label)
            links += RenderedText.RenderedLink(shownStart, out.length, link)
            at = link.end
        }
        copy(at, source.substring(at))
        return RenderedText(out.toString(), links, segments)
    }

    /** The line around the first link to [title], for the backlinks list. */
    fun snippet(plainText: String, title: String): String {
        val wanted = key(title)
        val line = plainText.lineSequence().firstOrNull { l -> find(l).any { key(it.target) == wanted } }
        return render(line.orEmpty().trim()).text
    }
}
