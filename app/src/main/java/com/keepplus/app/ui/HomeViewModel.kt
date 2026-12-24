package com.keepplus.app.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.keepplus.app.data.NoteRepository
import com.keepplus.app.data.NoteWithLabels
import com.keepplus.app.text.WikiLinks
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

sealed interface Section {
    data object Notes : Section
    data object Archive : Section
    data object Trash : Section
    data class Labelled(val id: Long) : Section
}

class HomeViewModel(val repository: NoteRepository) : ViewModel() {
    var section by mutableStateOf<Section>(Section.Notes)
        private set
    var query by mutableStateOf("")
    var selected by mutableStateOf(emptySet<Long>())
        private set
    private var creating = false

    val labels = repository.labels
    val titleIndex = repository.titleIndex

    /** Null while loading. */
    val visible: StateFlow<List<NoteWithLabels>?> =
        combine(repository.notes, snapshotFlow { section to query }) { notes, (section, query) ->
            notes?.filter { it.isIn(section) && it.matches(query) }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun show(section: Section) {
        this.section = section
        selected = emptySet()
    }

    fun toggle(id: Long) {
        selected = if (id in selected) selected - id else selected + id
    }

    fun clearSelection() {
        selected = emptySet()
    }

    /** Runs an action on the selected notes, then ends the selection. */
    fun withSelection(action: NoteRepository.(Set<Long>) -> Unit) {
        val ids = selected
        selected = emptySet()
        if (ids.isNotEmpty()) repository.action(ids)
    }

    fun create(isChecklist: Boolean, onCreated: (Long) -> Unit) {
        if (creating) return
        creating = true
        viewModelScope.launch {
            try {
                onCreated(repository.create(isChecklist = isChecklist, labelId = (section as? Section.Labelled)?.id))
            } finally {
                creating = false
            }
        }
    }
}

private fun NoteWithLabels.isIn(section: Section): Boolean = !note.isBlank && when (section) {
    Section.Trash -> note.trashedAt != null
    Section.Archive -> note.trashedAt == null && note.archived
    Section.Notes -> note.trashedAt == null && !note.archived
    is Section.Labelled -> note.trashedAt == null && labels.any { it.id == section.id }
}

private fun NoteWithLabels.matches(query: String): Boolean {
    val words = query.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (words.isEmpty()) return true
    val haystack = (listOf(note.title, WikiLinks.render(note.plainText).text, note.plainText) + labels.map { it.name })
        .joinToString("\n")
    return words.all { haystack.contains(it, ignoreCase = true) }
}
