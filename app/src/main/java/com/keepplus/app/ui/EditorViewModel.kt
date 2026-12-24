package com.keepplus.app.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.keepplus.app.data.Note
import com.keepplus.app.data.NoteRepository
import com.keepplus.app.data.NoteText
import com.keepplus.app.data.NoteWithLabels
import com.keepplus.app.text.Checklist
import com.keepplus.app.text.LinkQuery
import com.keepplus.app.text.WikiLink
import com.keepplus.app.text.WikiLinks
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class EditorItem(val id: Long, val checked: Boolean, val value: TextFieldValue)

@OptIn(FlowPreview::class)
class EditorViewModel(
    val repository: NoteRepository,
    val id: Long,
    isNew: Boolean,
) : ViewModel() {
    var loaded by mutableStateOf(false)
        private set
    var title by mutableStateOf("")
        private set
    var body by mutableStateOf(TextFieldValue())
        private set
    var isChecklist by mutableStateOf(false)
        private set
    var items by mutableStateOf(emptyList<EditorItem>())
        private set
    var editing by mutableStateOf(isNew)
        private set

    /** The field the cursor is in: [BODY], an item id, or null for the title or nothing. */
    var activeField by mutableStateOf<Long?>(null)
        private set

    /** A field that should take focus as soon as it is on screen. */
    var focusRequest by mutableStateOf<Long?>(null)
        private set

    private var nextItemId = 1L
    private var lastSaved: NoteText? = null
    private var opening = false

    /** The title other notes' links currently use for this note. */
    private var linkedTitle = ""

    /** Pin, colour, labels and so on. Text comes from the fields above. */
    val note: StateFlow<NoteWithLabels?> = repository.notes
        .map { all -> all?.firstOrNull { it.note.id == id } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val labels = repository.labels
    val titleIndex = repository.titleIndex

    /** Notes whose links lead here. */
    val backlinks: StateFlow<List<Note>> =
        combine(repository.notes, repository.titleIndex, snapshotFlow { title }) { all, index, title ->
            val key = WikiLinks.key(title)
            if (key.isEmpty() || index[key].let { it != null && it != id }) emptyList()
            else all.orEmpty().map { it.note }.filter { other ->
                other.id != id && other.trashedAt == null &&
                    WikiLinks.find(other.body).any { WikiLinks.key(it.target) == key }
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        viewModelScope.launch {
            val saved = repository.note(id) ?: return@launch
            title = saved.title
            linkedTitle = saved.title
            isChecklist = saved.isChecklist
            if (isChecklist) items = Checklist.decode(saved.body).map(::newItem)
            else body = TextFieldValue(saved.body, TextRange(saved.body.length))
            if (isNew) {
                if (isChecklist && items.isEmpty()) items = listOf(newItem())
                focusRequest = if (isChecklist) items.first().id else BODY
            }
            lastSaved = content()
            loaded = true
            launch {
                repository.renames.collect { (old, new) ->
                    body = body.renamed(old, new)
                    items = items.map { it.copy(value = it.value.renamed(old, new)) }
                }
            }
            snapshotFlow { content() }.debounce(400).collect { save() }
        }
    }

    private fun TextFieldValue.renamed(old: String, new: String): TextFieldValue {
        val text = WikiLinks.rename(this.text, old, new)
        return if (text == this.text) this else TextFieldValue(text, TextRange(selection.end.coerceAtMost(text.length)))
    }

    private fun newItem(item: Checklist.Item = Checklist.Item(false, "")) =
        EditorItem(nextItemId++, item.checked, TextFieldValue(item.text, TextRange(item.text.length)))

    private fun plainItems() = items.map { Checklist.Item(it.checked, it.value.text) }

    private fun content() =
        NoteText(title, if (isChecklist) Checklist.encode(plainItems()) else body.text, isChecklist)

    val shareText: String
        get() = listOf(title, if (isChecklist) Checklist.encode(plainItems()) else WikiLinks.render(body.text).text)
            .filter { it.isNotBlank() }.joinToString("\n\n")

    // Saving

    private fun save() {
        val now = content()
        if (!loaded || now == lastSaved) return
        lastSaved = now
        repository.saveText(id, now)
    }

    /** Saves now. Called when the screen stops being visible. */
    fun flush(closing: Boolean = false) {
        if (!loaded) return
        save()
        val old = WikiLinks.key(linkedTitle)
        val new = WikiLinks.key(title)
        if (new.isEmpty() || new == old) return
        // A half-typed title may briefly equal another note's. Moving links onto that note could not
        // be undone, so wait until the note is closed.
        if (!closing && repository.titleIndex.value[new].let { it != null && it != id }) return
        if (old.isNotEmpty()) repository.renameLinks(id, linkedTitle, title)
        linkedTitle = title
    }

    override fun onCleared() {
        if (!loaded) return
        flush(closing = true)
        if (title.isBlank() && (if (isChecklist) items.all { it.value.text.isBlank() } else body.text.isBlank())) {
            repository.deleteForever(listOf(id))
        }
    }

    // Editing

    fun changeTitle(text: String) {
        title = text.replace('\n', ' ')
    }

    fun changeBody(value: TextFieldValue) {
        body = value
    }

    fun toggleEditing() {
        editing = !editing
        activeField = null
        if (editing) focusRequest = if (isChecklist) items.firstOrNull { !it.checked }?.id else BODY
    }

    /** Moves from the title to the text below it. */
    fun leaveTitle() {
        editing = true
        focusRequest = if (isChecklist) items.firstOrNull { !it.checked }?.id else BODY
    }

    fun startEditing(field: Long, cursor: Int) {
        editing = true
        update(field) { it.copy(selection = TextRange(cursor)) }
        focusRequest = field
    }

    fun focused(field: Long?) {
        activeField = field
        if (field == focusRequest) focusRequest = null
    }

    private fun update(field: Long, change: (TextFieldValue) -> TextFieldValue) {
        if (field == BODY) body = change(body)
        else items = items.map { if (it.id == field) it.copy(value = change(it.value)) else it }
    }

    /** A line break in an item starts a new item, for typing and for pasting lists alike. */
    fun changeItem(itemId: Long, value: TextFieldValue) {
        if ('\n' !in value.text) return update(itemId) { value }
        val at = items.indexOfFirst { it.id == itemId }
        if (at < 0) return
        val lines = value.text.split('\n')
        val added = lines.drop(1).map { line ->
            newItem(Checklist.Item(items[at].checked, line)).let { it.copy(value = it.value.copy(selection = TextRange.Zero)) }
        }
        items = items.take(at) + items[at].copy(value = TextFieldValue(lines[0], TextRange(lines[0].length))) +
            added + items.drop(at + 1)
        focusRequest = added.last().id
    }

    fun checkItem(itemId: Long, checked: Boolean) {
        items = items.map { if (it.id == itemId) it.copy(checked = checked) else it }
    }

    fun addItem() {
        val item = newItem()
        editing = true
        items = items + item
        focusRequest = item.id
    }

    fun removeItem(itemId: Long) {
        val open = items.filter { !it.checked }
        val at = open.indexOfFirst { it.id == itemId }
        items = items.filter { it.id != itemId }
        if (activeField == itemId) {
            activeField = null
            focusRequest = open.getOrNull(at - 1)?.id
        }
    }

    fun toggleChecklist() {
        if (isChecklist) {
            val text = Checklist.toText(plainItems())
            body = TextFieldValue(text, TextRange(text.length))
        } else {
            items = Checklist.fromText(body.text).map(::newItem).ifEmpty { listOf(newItem()) }
        }
        isChecklist = !isChecklist
        activeField = null
        if (editing) focusRequest = if (isChecklist) items.last().id else BODY
    }

    // Links

    private val activeValue: TextFieldValue?
        get() = when (val field = activeField) {
            null -> null
            BODY -> body
            else -> items.firstOrNull { it.id == field }?.value
        }

    val linkQuery: LinkQuery?
        get() = activeValue?.takeIf { editing && it.selection.collapsed }
            ?.let { WikiLinks.queryAt(it.text, it.selection.end) }

    val linkAtCursor: WikiLink?
        get() = activeValue?.takeIf { editing && it.selection.collapsed }
            ?.let { WikiLinks.linkAt(it.text, it.selection.end) }

    /** Titles that match an unfinished link, best matches first. */
    fun suggestions(notes: List<NoteWithLabels>, query: String): List<String> {
        val key = WikiLinks.key(query)
        return notes.asSequence().map { it.note }
            .filter { it.id != id && it.trashedAt == null }
            .map { WikiLinks.targetFor(it.title) }
            .filter { it.isNotEmpty() && it.lowercase().contains(key) }
            .distinctBy { it.lowercase() }
            .sortedBy { !it.lowercase().startsWith(key) }
            .take(MAX_SUGGESTIONS).toList()
    }

    fun completeLink(target: String) {
        val query = linkQuery ?: return
        update(activeField ?: return) { it.replace(query.start, query.end, "[[${WikiLinks.targetFor(target)}]]") }
    }

    /** Starts a link at the cursor, or turns the selected words into one. */
    fun insertLink() {
        val field = activeField ?: if (isChecklist) items.lastOrNull { !it.checked }?.id ?: return else BODY
        editing = true
        update(field) {
            val picked = it.text.substring(it.selection.min, it.selection.max)
            val target = WikiLinks.targetFor(picked)
            it.replace(it.selection.min, it.selection.max, if (target.isEmpty()) "[[" else "[[$target]]")
        }
        if (activeField != field) focusRequest = field
    }

    fun openLink(target: String, onOpen: (Long, Boolean) -> Unit) {
        if (opening) return
        opening = true
        viewModelScope.launch {
            try {
                flush()
                val (noteId, created) = repository.openOrCreate(target)
                if (noteId != id) onOpen(noteId, created)
            } finally {
                opening = false
            }
        }
    }

    companion object {
        const val BODY = 0L
        const val MAX_SUGGESTIONS = 4
    }
}
