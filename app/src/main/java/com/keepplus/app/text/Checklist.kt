package com.keepplus.app.text

/**
 * Checklists live in the note body as one `[ ] item` or `[x] item` per line, so links and
 * search work the same way for both kinds of note.
 */
object Checklist {
    data class Item(val checked: Boolean, val text: String)

    fun decode(body: String): List<Item> =
        if (body.isEmpty()) emptyList()
        else body.split('\n').map {
            when {
                it.startsWith("[x] ") -> Item(true, it.substring(4))
                it.startsWith("[ ] ") -> Item(false, it.substring(4))
                else -> Item(false, it)
            }
        }

    fun encode(items: List<Item>): String =
        items.joinToString("\n") { (if (it.checked) "[x] " else "[ ] ") + it.text.replace('\n', ' ') }

    fun toText(items: List<Item>): String = items.joinToString("\n") { it.text }

    fun fromText(text: String): List<Item> =
        text.split('\n').filter { it.isNotBlank() }.map { Item(false, it) }
}
