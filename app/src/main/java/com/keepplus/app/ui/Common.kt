package com.keepplus.app.ui

import android.content.Context
import android.text.format.DateUtils
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.keepplus.app.data.Label
import com.keepplus.app.data.NoteColor
import com.keepplus.app.data.NoteRepository
import com.keepplus.app.data.Repeat
import kotlin.math.abs

@Composable
fun BarButton(icon: ImageVector, description: String, enabled: Boolean = true, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled) { Icon(icon, description) }
}

@Composable
fun LabelTag(name: String, icon: ImageVector? = null, struck: Boolean = false) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.09f),
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Row(Modifier.padding(horizontal = 8.dp, vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) Icon(icon, null, Modifier.padding(end = 4.dp).size(14.dp))
            Text(
                name, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                textDecoration = if (struck) TextDecoration.LineThrough else null,
            )
        }
    }
}

/** Struck through once a one-off reminder has passed. */
@Composable
fun ReminderTag(at: Long, repeat: Repeat) = LabelTag(
    formatTime(LocalContext.current, at) + if (repeat == Repeat.None) "" else ", ${repeat.name.lowercase()}",
    Icons.Outlined.Notifications,
    struck = repeat == Repeat.None && at < System.currentTimeMillis(),
)

fun formatTime(context: Context, at: Long): String = DateUtils.formatDateTime(
    context, at,
    DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_ALL or
        // The year only matters when the date is far off.
        if (abs(at - System.currentTimeMillis()) < 300 * DateUtils.DAY_IN_MILLIS) DateUtils.FORMAT_NO_YEAR else 0,
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ColorSheet(current: NoteColor?, onPick: (NoteColor) -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Text("Colour", Modifier.padding(horizontal = 20.dp), style = MaterialTheme.typography.titleMedium)
        FlowRow(
            Modifier.padding(20.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            NoteColor.entries.forEach { color ->
                val on = color == current
                Box(
                    Modifier.size(48.dp).clip(CircleShape)
                        .clickable(role = Role.Button) { onPick(color) }
                        .semantics { contentDescription = color.name + if (on) ", selected" else "" }
                        .border(
                            if (on) 2.5.dp else 1.dp,
                            if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                            CircleShape,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Surface(Modifier.size(48.dp), color = color.background(), shape = CircleShape) {}
                    if (on) Icon(Icons.Outlined.Check, null)
                }
            }
        }
    }
}

@Composable
fun ConfirmDeleteDialog(count: Int, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (count == 1) "Delete this note forever?" else "Delete $count notes forever?") },
        text = { Text("This can't be undone.") },
        confirmButton = { TextButton(onClick = onConfirm) { Text("Delete") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Choose the labels on one note. */
@Composable
fun LabelPickerDialog(
    labels: List<Label>,
    chosen: Set<Long>,
    onToggle: (Label, Boolean) -> Unit,
    onCreate: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Labels") },
        text = {
            Column {
                NewLabelField(onCreate)
                LazyColumn(Modifier.heightIn(max = 320.dp).padding(top = 8.dp)) {
                    items(labels, key = { it.id }) { label ->
                        val on = label.id in chosen
                        Row(
                            Modifier.fillMaxWidth().clickable(role = Role.Checkbox) { onToggle(label, !on) },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(on, onCheckedChange = { onToggle(label, it) })
                            Text(label.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
    )
}

/** Create, rename and delete labels. Renames are applied when the dialog closes. */
@Composable
fun LabelManagerDialog(labels: List<Label>, repository: NoteRepository, onDismiss: () -> Unit) {
    val edits = remember { mutableStateMapOf<Long, String>() }
    fun close() {
        edits.forEach { (id, name) -> repository.renameLabel(id, name) }
        onDismiss()
    }
    AlertDialog(
        onDismissRequest = ::close,
        title = { Text("Edit labels") },
        text = {
            Column {
                NewLabelField { repository.addLabel(it) }
                LazyColumn(Modifier.heightIn(max = 320.dp).padding(top = 8.dp)) {
                    items(labels, key = { it.id }) { label ->
                        Row(Modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            OutlinedTextField(
                                value = edits[label.id] ?: label.name,
                                onValueChange = { edits[label.id] = it },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                            BarButton(Icons.Outlined.Delete, "Delete label ${label.name}") {
                                edits.remove(label.id)
                                repository.deleteLabel(label.id)
                            }
                        }
                    }
                }
                if (labels.isNotEmpty()) {
                    Text(
                        "Deleting a label keeps its notes.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = ::close) { Text("Done") } },
    )
}

@Composable
private fun NewLabelField(onCreate: (String) -> Unit) {
    var name by remember { mutableStateOf("") }
    OutlinedTextField(
        value = name,
        onValueChange = { name = it },
        label = { Text("New label") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
        trailingIcon = {
            BarButton(Icons.Outlined.Add, "Create label", enabled = name.isNotBlank()) {
                onCreate(name)
                name = ""
            }
        },
    )
}
