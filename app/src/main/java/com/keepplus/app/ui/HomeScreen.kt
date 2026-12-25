package com.keepplus.app.ui

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridScope
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan
import androidx.compose.foundation.lazy.staggeredgrid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Label
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.CheckBox
import androidx.compose.material.icons.outlined.CheckBoxOutlineBlank
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.FolderShared
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.RestoreFromTrash
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.Unarchive
import androidx.compose.material.icons.outlined.ViewAgenda
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.keepplus.app.data.AttachmentStore
import com.keepplus.app.data.Folder
import com.keepplus.app.data.Label
import com.keepplus.app.data.MediaKind
import com.keepplus.app.data.NoteRepository
import com.keepplus.app.data.FullNote
import com.keepplus.app.text.Checklist
import kotlinx.coroutines.launch

@Composable
fun HomeScreen(vm: HomeViewModel, onOpen: (id: Long, isNew: Boolean) -> Unit, onOpenSync: () -> Unit) {
    val visible by vm.visible.collectAsStateWithLifecycle()
    val labels by vm.labels.collectAsStateWithLifecycle()
    val folders by vm.folders.collectAsStateWithLifecycle()
    val index by vm.titleIndex.collectAsStateWithLifecycle()
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val prefs = LocalContext.current.let { remember { it.getSharedPreferences("ui", Context.MODE_PRIVATE) } }
    var grid by remember { mutableStateOf(prefs.getBoolean("grid", true)) }
    var editLabels by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var pickColor by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        for (message in vm.repository.undoMessages) {
            val result = snackbar.showSnackbar(message.text, "Undo", duration = SnackbarDuration.Short)
            if (result == SnackbarResult.ActionPerformed) message.undo()
        }
    }

    // The last enabled handler wins, so these run bottom to top.
    BackHandler(vm.section != Section.Notes) { vm.show(Section.Notes) }
    BackHandler(vm.query.isNotEmpty()) { vm.query = "" }
    BackHandler(vm.selected.isNotEmpty()) { vm.clearSelection() }
    BackHandler(drawer.isOpen) { scope.launch { drawer.close() } }

    ModalNavigationDrawer(
        drawerState = drawer,
        drawerContent = {
            Drawer(
                section = vm.section,
                labels = labels,
                shared = folders.filter { it.shared },
                onOpenSync = { onOpenSync(); scope.launch { drawer.close() } },
                onShow = { vm.show(it); scope.launch { drawer.close() } },
                onEditLabels = { editLabels = true; scope.launch { drawer.close() } },
            )
        },
    ) {
        Scaffold(
            topBar = {
                if (vm.selected.isEmpty()) {
                    SearchBar(
                        query = vm.query,
                        onQuery = { vm.query = it },
                        hint = when (val s = vm.section) {
                            Section.Notes -> "Search your notes"
                            Section.Reminders -> "Search reminders"
                            Section.Archive -> "Search archive"
                            is Section.Shared -> "Search ${folders.firstOrNull { it.id == s.folderId }?.name.orEmpty()}"
                            Section.Trash -> "Search trash"
                            is Section.Labelled -> "Search ${labels.firstOrNull { it.id == s.id }?.name.orEmpty()}"
                        },
                        grid = grid,
                        onToggleGrid = { grid = !grid; prefs.edit().putBoolean("grid", grid).apply() },
                        onMenu = { scope.launch { drawer.open() } },
                    )
                } else {
                    SelectionBar(vm, visible.orEmpty(), { pickColor = true }, { confirmDelete = true })
                }
            },
            snackbarHost = { SnackbarHost(snackbar) },
            floatingActionButton = {
                if (vm.selected.isEmpty() && (vm.section == Section.Notes || vm.section is Section.Labelled)) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        SmallFloatingActionButton(
                            onClick = { vm.create(isChecklist = true) { onOpen(it, true) } },
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        ) { Icon(Icons.Outlined.CheckBox, "New list") }
                        Spacer(Modifier.height(12.dp))
                        FloatingActionButton(onClick = { vm.create(isChecklist = false) { onOpen(it, true) } }) {
                            Icon(Icons.Outlined.Add, "New note")
                        }
                    }
                }
            },
        ) { padding ->
            val notes = visible
            when {
                notes == null -> Unit
                notes.isEmpty() -> EmptyState(vm.section, vm.query.isNotBlank(), Modifier.padding(padding))
                else -> NoteGrid(
                    notes = notes,
                    splitPinned = vm.section == Section.Notes || vm.section is Section.Labelled,
                    grid = grid,
                    selected = vm.selected,
                    titles = index.keys,
                    sharedNames = folders.filter { it.shared }.associate { it.id to it.name },
                    files = vm.repository.attachments,
                    padding = padding,
                    onClick = { if (vm.selected.isEmpty()) onOpen(it, false) else vm.toggle(it) },
                    onLongClick = vm::toggle,
                )
            }
        }
    }

    if (editLabels) {
        LabelManagerDialog(labels, vm.repository) { editLabels = false }
    }
    if (pickColor) {
        ColorSheet(
            current = visible.orEmpty().filter { it.note.id in vm.selected }.map { it.note.color }.distinct().singleOrNull(),
            onPick = { color -> pickColor = false; vm.withSelection { setColor(it, color) } },
            onDismiss = { pickColor = false },
        )
    }
    if (confirmDelete) {
        ConfirmDeleteDialog(
            count = vm.selected.size,
            onConfirm = { confirmDelete = false; vm.withSelection(NoteRepository::deleteForever) },
            onDismiss = { confirmDelete = false },
        )
    }
}

@Composable
private fun SearchBar(
    query: String,
    onQuery: (String) -> Unit,
    hint: String,
    grid: Boolean,
    onToggleGrid: () -> Unit,
    onMenu: () -> Unit,
) {
    Surface(
        Modifier.statusBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp).fillMaxWidth().heightIn(min = 52.dp),
        shape = RoundedCornerShape(26.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            BarButton(Icons.Outlined.Menu, "Open menu", onClick = onMenu)
            val style = MaterialTheme.typography.bodyLarge
            BasicTextField(
                value = query,
                onValueChange = onQuery,
                modifier = Modifier.weight(1f).semantics { contentDescription = "Search" },
                singleLine = true,
                textStyle = style.copy(color = MaterialTheme.colorScheme.onSurface),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                decorationBox = { field ->
                    Box {
                        if (query.isEmpty()) Placeholder(hint, style)
                        field()
                    }
                },
            )
            if (query.isNotEmpty()) BarButton(Icons.Outlined.Close, "Clear search") { onQuery("") }
            else if (grid) BarButton(Icons.Outlined.ViewAgenda, "Show as list", onClick = onToggleGrid)
            else BarButton(Icons.Outlined.GridView, "Show as grid", onClick = onToggleGrid)
        }
    }
}

@Composable
private fun SelectionBar(
    vm: HomeViewModel,
    notes: List<FullNote>,
    onPickColor: () -> Unit,
    onDeleteForever: () -> Unit,
) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(
            Modifier.statusBarsPadding().fillMaxWidth().heightIn(min = 68.dp).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BarButton(Icons.Outlined.Close, "Clear selection", onClick = vm::clearSelection)
            Text("${vm.selected.size}", Modifier.weight(1f).padding(start = 8.dp), style = MaterialTheme.typography.titleLarge)
            if (vm.section == Section.Trash) {
                BarButton(Icons.Outlined.RestoreFromTrash, "Restore") { vm.withSelection(NoteRepository::restore) }
                BarButton(Icons.Outlined.DeleteForever, "Delete forever", onClick = onDeleteForever)
            } else {
                val picked = notes.filter { it.note.id in vm.selected }
                val pin = picked.any { !it.note.pinned }
                val archive = picked.any { !it.note.archived }
                BarButton(Icons.Outlined.PushPin, if (pin) "Pin" else "Unpin") { vm.withSelection { setPinned(it, pin) } }
                BarButton(Icons.Outlined.Palette, "Colour", onClick = onPickColor)
                BarButton(
                    if (archive) Icons.Outlined.Archive else Icons.Outlined.Unarchive,
                    if (archive) "Archive" else "Unarchive",
                ) { vm.withSelection { setArchived(it, archive) } }
                BarButton(Icons.Outlined.Delete, "Delete") { vm.withSelection(NoteRepository::trash) }
            }
        }
    }
}

@Composable
private fun Drawer(
    section: Section,
    labels: List<Label>,
    shared: List<Folder>,
    onShow: (Section) -> Unit,
    onEditLabels: () -> Unit,
    onOpenSync: () -> Unit,
) {
    ModalDrawerSheet {
        @Composable
        fun entry(icon: ImageVector, name: String, selected: Boolean, onClick: () -> Unit) = NavigationDrawerItem(
            label = { Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            icon = { Icon(icon, null) },
            selected = selected,
            onClick = onClick,
            modifier = Modifier.padding(horizontal = 12.dp),
        )
        LazyColumn(contentPadding = PaddingValues(vertical = 12.dp)) {
            item {
                Text("KeepPlus", Modifier.padding(horizontal = 28.dp, vertical = 16.dp), style = MaterialTheme.typography.titleLarge)
                entry(Icons.Outlined.Lightbulb, "Notes", section == Section.Notes) { onShow(Section.Notes) }
                entry(Icons.Outlined.Notifications, "Reminders", section == Section.Reminders) { onShow(Section.Reminders) }
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
            }
            items(shared, key = { "folder ${it.id}" }) { folder ->
                val target = Section.Shared(folder.id)
                entry(Icons.Outlined.FolderShared, folder.name, section == target) { onShow(target) }
            }
            items(labels, key = { it.id }) { label ->
                val target = Section.Labelled(label.id)
                entry(Icons.AutoMirrored.Outlined.Label, label.name, section == target) { onShow(target) }
            }
            item {
                entry(Icons.Outlined.Edit, if (labels.isEmpty()) "Create a label" else "Edit labels", false, onEditLabels)
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                entry(Icons.Outlined.Archive, "Archive", section == Section.Archive) { onShow(Section.Archive) }
                entry(Icons.Outlined.Delete, "Trash", section == Section.Trash) { onShow(Section.Trash) }
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                entry(Icons.Outlined.Sync, "Sync and backup", false, onOpenSync)
            }
        }
    }
}

@Composable
private fun EmptyState(section: Section, searching: Boolean, modifier: Modifier) {
    Box(modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
        Text(
            when {
                searching -> "No matching notes"
                section == Section.Archive -> "Archived notes appear here"
                section == Section.Trash -> "Trash is empty. Deleted notes stay here for ${NoteRepository.TRASH_DAYS} days."
                section == Section.Reminders -> "Notes with reminders appear here"
                section is Section.Shared -> "No notes in this shared folder yet.\nOpen a note and choose Share to add it."
                section is Section.Labelled -> "No notes with this label yet"
                else -> "Notes you add appear here.\nType [[ in a note to link it to another."
            },
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
    }
}

@Composable
private fun NoteGrid(
    notes: List<FullNote>,
    splitPinned: Boolean,
    grid: Boolean,
    selected: Set<Long>,
    titles: Set<String>,
    sharedNames: Map<Long, String>,
    files: AttachmentStore,
    padding: PaddingValues,
    onClick: (Long) -> Unit,
    onLongClick: (Long) -> Unit,
) {
    fun LazyStaggeredGridScope.cards(list: List<FullNote>) = items(list, key = { it.note.id }) { note ->
        NoteCard(note, note.note.id in selected, titles, sharedNames[note.note.folderId], files, { onClick(note.note.id) }, { onLongClick(note.note.id) })
    }

    fun LazyStaggeredGridScope.heading(text: String) = item(key = text, span = StaggeredGridItemSpan.FullLine) {
        Text(
            text,
            Modifier.padding(start = 8.dp, top = 8.dp),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    val (pinned, others) = notes.partition { splitPinned && it.note.pinned }
    LazyVerticalStaggeredGrid(
        columns = if (grid) StaggeredGridCells.Adaptive(160.dp) else StaggeredGridCells.Fixed(1),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 12.dp, end = 12.dp,
            top = padding.calculateTopPadding() + 4.dp,
            // Room to scroll the last card clear of the buttons.
            bottom = padding.calculateBottomPadding() + 140.dp,
        ),
        verticalItemSpacing = 8.dp,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (pinned.isNotEmpty()) {
            heading("Pinned")
            cards(pinned)
            if (others.isNotEmpty()) heading("Others")
        }
        cards(others)
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
private fun NoteCard(
    item: FullNote,
    isSelected: Boolean,
    titles: Set<String>,
    sharedWith: String?,
    files: AttachmentStore,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val note = item.note
    val shape = RoundedCornerShape(12.dp)
    val background = note.color.background()
    Surface(
        shape = shape,
        color = background,
        border = when {
            isSelected -> BorderStroke(2.5.dp, MaterialTheme.colorScheme.primary)
            background == MaterialTheme.colorScheme.background -> BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            else -> null
        },
    ) {
        Column(
            Modifier.fillMaxWidth()
                .combinedClickable(onClick = onClick, onLongClick = onLongClick, onLongClickLabel = "Select")
                .semantics { selected = isSelected },
        ) {
            val pictures = item.attachments.filter { it.kind != MediaKind.Audio }
            pictures.firstOrNull()?.let {
                AttachmentPicture(it, files, Modifier.fillMaxWidth().heightIn(max = 220.dp), ContentScale.Crop)
            }
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (note.title.isNotBlank()) {
                Text(
                    note.title, maxLines = 4, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                )
            }
            if (note.isChecklist) {
                ChecklistPreview(note.body, titles)
            } else if (note.body.isNotBlank()) {
                Text(
                    wikiPreview(note.body.trim(), titles), maxLines = 10, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            val voices = item.attachments.size - pictures.size
            if (note.reminderAt != null || sharedWith != null || pictures.size > 1 || voices > 0 || item.labels.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    note.reminderAt?.let { ReminderTag(it, note.reminderRepeat) }
                    if (sharedWith != null) LabelTag(sharedWith, Icons.Outlined.FolderShared)
                    if (pictures.size > 1) LabelTag("${pictures.size}", Icons.Outlined.Image)
                    if (voices > 0) LabelTag("$voices", Icons.Outlined.Mic)
                    item.labels.forEach { LabelTag(it.name) }
                }
            }
            }
        }
    }
}

@Composable
private fun ChecklistPreview(body: String, titles: Set<String>) {
    val items = remember(body) { Checklist.decode(body) }
    val open = items.filter { !it.checked && it.text.isNotBlank() }
    val checked = items.count { it.checked }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        open.take(8).forEach {
            Row {
                Icon(
                    Icons.Outlined.CheckBoxOutlineBlank, null,
                    Modifier.padding(top = 2.dp, end = 8.dp).size(16.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    wikiPreview(it.text, titles), maxLines = 3, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        val more = listOfNotNull(
            (open.size - 8).takeIf { it > 0 }?.let { "$it more" },
            checked.takeIf { it > 0 }?.let { "$it checked" },
        )
        if (more.isNotEmpty()) {
            Text(
                "+ " + more.joinToString(", "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
