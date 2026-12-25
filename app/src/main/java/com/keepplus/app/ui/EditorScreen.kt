package com.keepplus.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.text.format.DateUtils
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Label
import androidx.compose.material.icons.automirrored.outlined.Notes
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AddBox
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Brush
import androidx.compose.material.icons.outlined.CheckBox
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DataArray
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.FolderShared
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.NoteAdd
import androidx.compose.material.icons.outlined.NotificationAdd
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.RestoreFromTrash
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Unarchive
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.keepplus.app.KeepPlusApp
import com.keepplus.app.data.Attachment
import com.keepplus.app.data.AttachmentStore
import com.keepplus.app.data.Folder
import com.keepplus.app.data.MediaKind
import com.keepplus.app.data.Note
import com.keepplus.app.data.NoteColor
import com.keepplus.app.text.Drawing
import com.keepplus.app.text.WikiLinks
import com.keepplus.app.text.mediaKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EditorScreen(vm: EditorViewModel, onOpen: (id: Long, isNew: Boolean) -> Unit, onClose: () -> Unit) {
    val stored by vm.note.collectAsStateWithLifecycle()
    val labels by vm.labels.collectAsStateWithLifecycle()
    val index by vm.titleIndex.collectAsStateWithLifecycle()
    val backlinks by vm.backlinks.collectAsStateWithLifecycle()
    val note = stored?.note
    val trashed = note?.trashedAt != null
    val editing = vm.editing && !trashed
    var pickColor by remember { mutableStateOf(false) }
    var pickLabels by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val background by animateColorAsState((note?.color ?: NoteColor.Default).background(), label = "note colour")
    val openLink = { target: String -> vm.openLink(target, onOpen) }

    val context = LocalContext.current
    val app = context.applicationContext as KeepPlusApp
    val scope = rememberCoroutineScope()
    val files = vm.repository.attachments
    val folders by vm.repository.folders.collectAsStateWithLifecycle()
    val sharedFolder = folders.firstOrNull { it.id == note?.folderId }
    val pickFolder = rememberFolderPicker(app)
    // Reading this redraws attachments when a missing file arrives.
    val fileChanges by vm.repository.fileChanges.collectAsStateWithLifecycle()
    var pickReminder by remember { mutableStateOf(false) }
    var share by remember { mutableStateOf(false) }
    var add by remember { mutableStateOf(false) }
    var recording by remember { mutableStateOf(false) }
    var viewing by remember { mutableStateOf<Attachment?>(null) }
    var drawing by remember { mutableStateOf<Pair<Drawing?, Attachment?>?>(null) }

    fun say(text: String) = Toast.makeText(context, text, Toast.LENGTH_LONG).show()
    fun send(text: String, attachments: List<Attachment>) {
        scope.launch { runCatching { shareOut(context, text, attachments, files) }.onFailure { say("Nothing here can share this") } }
    }

    val pickImages = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        uris.forEach { uri ->
            val type = context.contentResolver.getType(uri)
            val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(type)?.takeIf { mediaKind("x.$it") == "Image" } ?: "jpg"
            vm.attach(MediaKind.Image, extension, { app.contentResolver.openInputStream(uri) }) { if (!it) say("That image can't be read") }
        }
    }
    var photo by rememberSaveable { mutableStateOf<String?>(null) }
    val takePhoto = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { taken ->
        photo?.let(::File)?.let { file ->
            if (taken) vm.attach(MediaKind.Image, "jpg", { file.inputStream() }) { file.delete(); if (!it) say("The photo can't be read") }
            else file.delete()
        }
    }
    val askMicrophone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) recording = true else say("Voice notes need the microphone permission")
    }

    LifecycleEventEffect(Lifecycle.Event.ON_START) { vm.onShown() }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { vm.onHidden() }

    Scaffold(
        containerColor = background,
        topBar = {
            Row(
                Modifier.statusBarsPadding().fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BarButton(Icons.AutoMirrored.Outlined.ArrowBack, "Back", onClick = onClose)
                Spacer(Modifier.weight(1f))
                if (note == null) Unit
                else if (trashed) {
                    BarButton(Icons.Outlined.RestoreFromTrash, "Restore") { vm.repository.restore(listOf(vm.id)) }
                    BarButton(Icons.Outlined.DeleteForever, "Delete forever") { confirmDelete = true }
                } else {
                    if (editing) BarButton(Icons.Outlined.Visibility, "Finish editing", onClick = vm::toggleEditing)
                    else BarButton(Icons.Outlined.Edit, "Edit", onClick = vm::toggleEditing)
                    BarButton(
                        if (note.pinned) Icons.Filled.PushPin else Icons.Outlined.PushPin,
                        if (note.pinned) "Unpin" else "Pin",
                    ) { vm.repository.setPinned(listOf(vm.id), !note.pinned) }
                    BarButton(
                        if (note.reminderAt != null) Icons.Filled.Notifications else Icons.Outlined.NotificationAdd, "Reminder",
                    ) { pickReminder = true }
                    BarButton(
                        if (note.archived) Icons.Outlined.Unarchive else Icons.Outlined.Archive,
                        if (note.archived) "Unarchive" else "Archive",
                    ) { vm.repository.setArchived(listOf(vm.id), !note.archived); onClose() }
                }
            }
        },
        bottomBar = {
            if (note != null && !trashed) {
                Column(Modifier.imePadding().navigationBarsPadding()) {
                    LinkBar(vm, index.keys, openLink)
                    EditorToolbar(vm, { add = true }, { pickColor = true }, { pickLabels = true }, { share = true }, onClose)
                }
            }
        },
    ) { padding ->
        if (!vm.loaded) return@Scaffold
        Column(
            Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
        ) {
            if (trashed) {
                Text(
                    "In trash. Restore this note to edit it.",
                    Modifier.padding(vertical = 8.dp),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val attachments = stored?.attachments.orEmpty().sortedBy { it.id }
            key(fileChanges) {
                Pictures(attachments.filter { it.kind != MediaKind.Audio }, files) { item ->
                    if (!files.file(item.file).exists()) return@Pictures
                    if (item.kind == MediaKind.Image) viewing = item
                    else if (!trashed) scope.launch {
                        val found = withContext(Dispatchers.IO) { runCatching { Drawing.parse(files.file(item.file).readText()) }.getOrNull() }
                        if (found != null) drawing = found to item else say("Only drawings made in KeepPlus can be edited")
                    }
                }
            }
            TitleField(vm, readOnly = trashed)
            Spacer(Modifier.height(12.dp))
            if (vm.isChecklist) {
                ChecklistEditor(vm, editing, trashed, index.keys, openLink)
            } else {
                NoteTextField(
                    vm, EditorViewModel.BODY, editing, trashed, index.keys, openLink,
                    description = "Note",
                    placeholder = "Note",
                    modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp),
                )
            }
            key(fileChanges) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    attachments.filter { it.kind == MediaKind.Audio }.forEach { item ->
                        key(item.id) {
                            VoiceRow(files.file(item.file), trashed, { send("", listOf(item)) }, { vm.repository.removeAttachment(item.id) })
                        }
                    }
                }
            }
            if (note?.reminderAt != null || sharedFolder != null) {
                FlowRow(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    note?.reminderAt?.let { at ->
                        Box(Modifier.clickable(enabled = !trashed, onClickLabel = "Change reminder") { pickReminder = true }) {
                            ReminderTag(at, note.reminderRepeat)
                        }
                    }
                    sharedFolder?.let { LabelTag(it.name, Icons.Outlined.FolderShared) }
                }
            }
            NoteLabels(stored?.labels.orEmpty().map { it.name }) { if (!trashed) pickLabels = true }
            Backlinks(vm.title, backlinks) { onOpen(it, false) }
            if (note != null) {
                Text(
                    "Edited " + editedWhen(note.updatedAt),
                    Modifier.padding(vertical = 24.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    if (pickColor && note != null) {
        ColorSheet(
            current = note.color,
            onPick = { pickColor = false; vm.repository.setColor(listOf(vm.id), it) },
            onDismiss = { pickColor = false },
        )
    }
    if (pickLabels) {
        LabelPickerDialog(
            labels = labels,
            chosen = stored?.labels.orEmpty().map { it.id }.toSet(),
            onToggle = { label, on -> vm.repository.setLabel(vm.id, label.id, on) },
            onCreate = { vm.repository.addLabel(it, vm.id) },
            onDismiss = { pickLabels = false },
        )
    }
    if (pickReminder && note != null) {
        ReminderDialog(
            note.reminderAt, note.reminderRepeat,
            onSet = { at, repeat -> pickReminder = false; vm.repository.setReminder(vm.id, at, repeat) },
            onDismiss = { pickReminder = false },
        )
    }
    if (share && note != null) {
        ShareDialog(
            current = note.folderId,
            shared = folders.filter { it.shared },
            onMove = { if (it != note.folderId) vm.repository.setFolder(vm.id, it) },
            onAddFolder = { pickFolder(Folder(name = "", uri = "", shared = true)) },
            onSendCopy = { share = false; send(vm.shareText, stored?.attachments.orEmpty()) },
            onDismiss = { share = false },
        )
    }
    if (add) {
        AddSheet(
            onDismiss = { add = false },
            onPhoto = {
                val file = File(context.cacheDir, "camera").apply { mkdirs() }.let { File(it, "${System.currentTimeMillis()}.jpg") }
                photo = file.path
                runCatching { takePhoto.launch(FileProvider.getUriForFile(context, "${context.packageName}.files", file)) }
                    .onFailure { say("No camera app found") }
            },
            onImage = { pickImages.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
            onDrawing = { drawing = null to null },
            onVoice = {
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) recording = true
                else askMicrophone.launch(Manifest.permission.RECORD_AUDIO)
            },
        )
    }
    if (recording) {
        RecordingDialog(
            onDone = { file ->
                recording = false
                if (file != null) vm.attach(MediaKind.Audio, "m4a", { file.inputStream() }) { file.delete() }
            },
            onFailed = { recording = false; say("The microphone isn't available") },
        )
    }
    drawing?.let { (existing, item) ->
        DrawingDialog(existing, onSave = { drawing = null; vm.saveDrawing(it.toSvg(), item) }, onDismiss = { drawing = null })
    }
    viewing?.let { item ->
        ImageDialog(
            files.file(item.file), trashed,
            onShare = { send("", listOf(item)) },
            onDelete = { viewing = null; vm.repository.removeAttachment(item.id) },
            onDismiss = { viewing = null },
        )
    }
    if (confirmDelete) {
        ConfirmDeleteDialog(
            count = 1,
            onConfirm = { confirmDelete = false; vm.repository.deleteForever(listOf(vm.id)); onClose() },
            onDismiss = { confirmDelete = false },
        )
    }
}

@Composable
private fun TitleField(vm: EditorViewModel, readOnly: Boolean) {
    val style = MaterialTheme.typography.headlineSmall.copy(
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurface,
    )
    BasicTextField(
        value = vm.title,
        onValueChange = vm::changeTitle,
        readOnly = readOnly,
        modifier = Modifier.fillMaxWidth()
            .onFocusChanged { if (it.isFocused) vm.focused(null) }
            .semantics { contentDescription = "Title" },
        textStyle = style,
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences, imeAction = ImeAction.Next),
        keyboardActions = KeyboardActions(onNext = { vm.leaveTitle() }),
        decorationBox = { field ->
            Box {
                if (vm.title.isEmpty()) Placeholder("Title", style)
                field()
            }
        },
    )
}

@Composable
private fun Pictures(items: List<Attachment>, files: AttachmentStore, onOpen: (Attachment) -> Unit) {
    items.forEach { item ->
        key(item.id) {
            AttachmentPicture(
                item, files,
                Modifier.fillMaxWidth().padding(bottom = 12.dp).clip(RoundedCornerShape(12.dp))
                    .clickable(onClickLabel = if (item.kind == MediaKind.Image) "Open image" else "Edit drawing") { onOpen(item) },
                ContentScale.FillWidth,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddSheet(onDismiss: () -> Unit, onPhoto: () -> Unit, onImage: () -> Unit, onDrawing: () -> Unit, onVoice: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(horizontal = 8.dp).padding(bottom = 16.dp)) {
            BarRow(Icons.Outlined.PhotoCamera, "Take photo") { onDismiss(); onPhoto() }
            BarRow(Icons.Outlined.Image, "Add image") { onDismiss(); onImage() }
            BarRow(Icons.Outlined.Brush, "Drawing") { onDismiss(); onDrawing() }
            BarRow(Icons.Outlined.Mic, "Voice note") { onDismiss(); onVoice() }
        }
    }
}

/** The note body or one checklist item, wired to the view model's focus tracking. */
@Composable
private fun NoteTextField(
    vm: EditorViewModel,
    field: Long,
    editing: Boolean,
    readOnly: Boolean,
    titles: Set<String>,
    onOpenLink: (String) -> Unit,
    description: String,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    style: TextStyle = MaterialTheme.typography.bodyLarge,
) {
    val focus = remember { FocusRequester() }
    WikiField(
        value = if (field == EditorViewModel.BODY) vm.body else vm.items.firstOrNull { it.id == field }?.value ?: return,
        onValueChange = { if (field == EditorViewModel.BODY) vm.changeBody(it) else vm.changeItem(field, it) },
        editing = editing,
        onEdit = { if (!readOnly) vm.startEditing(field, it) },
        onOpenLink = onOpenLink,
        titles = titles,
        description = description,
        placeholder = placeholder,
        style = style,
        color = if (style.textDecoration == null) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.focusRequester(focus).onFocusChanged { if (it.isFocused) vm.focused(field) },
    )
    val wanted = editing && vm.focusRequest == field
    LaunchedEffect(wanted) { if (wanted) focus.requestFocus() }
}

@Composable
private fun ChecklistEditor(
    vm: EditorViewModel,
    editing: Boolean,
    readOnly: Boolean,
    titles: Set<String>,
    onOpenLink: (String) -> Unit,
) {
    var showChecked by rememberSaveable { mutableStateOf(true) }
    val (checked, open) = vm.items.partition { it.checked }

    @Composable
    fun row(item: EditorItem) = key(item.id) {
        val base = MaterialTheme.typography.bodyLarge
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Checkbox(
                item.checked,
                onCheckedChange = { vm.checkItem(item.id, it) },
                enabled = !readOnly,
                modifier = Modifier.semantics { contentDescription = "Done: ${item.value.text}" },
            )
            NoteTextField(
                vm, item.id, editing, readOnly, titles, onOpenLink,
                description = "List item",
                style = if (item.checked) base.copy(textDecoration = TextDecoration.LineThrough) else base,
                modifier = Modifier.weight(1f).padding(vertical = 6.dp).onPreviewKeyEvent {
                    val erase = it.key == Key.Backspace && it.type == KeyEventType.KeyDown && item.value.text.isEmpty()
                    if (erase) vm.removeItem(item.id)
                    erase
                },
            )
            if (editing) BarButton(Icons.Outlined.Close, "Remove item") { vm.removeItem(item.id) }
        }
    }

    open.forEach { row(it) }
    if (!readOnly) BarRow(Icons.Outlined.Add, "List item", onClick = vm::addItem)
    if (checked.isNotEmpty()) {
        HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.15f))
        BarRow(
            if (showChecked) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
            if (checked.size == 1) "1 checked item" else "${checked.size} checked items",
        ) { showChecked = !showChecked }
        if (showChecked) checked.forEach { row(it) }
    }
}

@Composable
private fun BarRow(icon: ImageVector, text: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(text, Modifier.padding(start = 12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NoteLabels(names: List<String>, onClick: () -> Unit) {
    if (names.isEmpty()) return
    FlowRow(
        Modifier.padding(top = 16.dp).clickable(onClickLabel = "Change labels", onClick = onClick),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) { names.forEach { LabelTag(it) } }
}

@Composable
private fun Backlinks(title: String, notes: List<Note>, onOpen: (Long) -> Unit) {
    if (notes.isEmpty()) return
    Column(Modifier.padding(top = 28.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            if (notes.size == 1) "Linked from 1 note" else "Linked from ${notes.size} notes",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        notes.forEach { note ->
            Surface(
                onClick = { onOpen(note.id) },
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f),
                contentColor = MaterialTheme.colorScheme.onSurface,
            ) {
                Column(Modifier.fillMaxWidth().padding(12.dp)) {
                    Text(
                        note.title.ifBlank { "Untitled note" }, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        WikiLinks.snippet(note.plainText, title), maxLines = 2, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }
    }
}

/** Suggestions while a link is being typed, or a way to open the link under the cursor. */
@Composable
private fun LinkBar(vm: EditorViewModel, titles: Set<String>, onOpenLink: (String) -> Unit) {
    val query = vm.linkQuery
    val link = vm.linkAtCursor
    if (query == null && link == null) return
    val all by vm.repository.notes.collectAsStateWithLifecycle()

    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, contentColor = MaterialTheme.colorScheme.onSurface) {
        Column(Modifier.fillMaxWidth()) {
            if (query != null) {
                val typed = WikiLinks.targetFor(query.text)
                val matches = remember(all, query.text) { vm.suggestions(all.orEmpty(), query.text) }
                matches.forEach { LinkRow(Icons.Outlined.Link, it) { vm.completeLink(it) } }
                if (typed.isNotEmpty() && WikiLinks.key(typed) !in titles) {
                    LinkRow(Icons.Outlined.NoteAdd, "Link to new note \"$typed\"") { vm.completeLink(typed) }
                } else if (matches.isEmpty()) {
                    Text(
                        "Type the title of the note to link",
                        Modifier.padding(16.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else if (link != null) {
                val exists = WikiLinks.key(link.target) in titles
                LinkRow(
                    if (exists) Icons.AutoMirrored.Outlined.OpenInNew else Icons.Outlined.NoteAdd,
                    if (exists) "Open \"${link.target}\"" else "Create \"${link.target}\"",
                ) { onOpenLink(link.target) }
            }
        }
    }
}

@Composable
private fun LinkRow(icon: ImageVector, text: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(text, Modifier.padding(start = 12.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun EditorToolbar(
    vm: EditorViewModel,
    onAdd: () -> Unit,
    onPickColor: () -> Unit,
    onPickLabels: () -> Unit,
    onShare: () -> Unit,
    onClose: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        BarButton(Icons.Outlined.AddBox, "Add to note", onClick = onAdd)
        BarButton(Icons.Outlined.DataArray, "Insert note link", onClick = vm::insertLink)
        BarButton(Icons.Outlined.Palette, "Colour", onClick = onPickColor)
        BarButton(Icons.AutoMirrored.Outlined.Label, "Labels", onClick = onPickLabels)
        if (vm.isChecklist) BarButton(Icons.AutoMirrored.Outlined.Notes, "Turn into text", onClick = vm::toggleChecklist)
        else BarButton(Icons.Outlined.CheckBox, "Turn into checklist", onClick = vm::toggleChecklist)
        Spacer(Modifier.weight(1f))
        BarButton(Icons.Outlined.Share, "Share", onClick = onShare)
        BarButton(Icons.Outlined.Delete, "Delete") { vm.repository.trash(listOf(vm.id)); onClose() }
    }
}

private fun editedWhen(time: Long): CharSequence {
    val now = System.currentTimeMillis()
    return if (now - time < DateUtils.MINUTE_IN_MILLIS) "just now"
    else DateUtils.getRelativeTimeSpanString(time, now, DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE)
}
