package com.keepplus.app.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.text.format.DateUtils
import android.widget.Toast
import androidx.activity.compose.ManagedActivityResultLauncher
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderShared
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.keepplus.app.KeepPlusApp
import com.keepplus.app.data.Folder
import com.keepplus.app.sync.SyncStatus
import kotlinx.coroutines.launch
import java.time.LocalDate

/** Asks for a folder, connects it, and starts a sync. */
@Composable
fun rememberFolderPicker(app: KeepPlusApp): (Folder) -> Unit {
    val context = LocalContext.current
    // Kept in saved state: the app may be closed while the picker is open.
    var id by rememberSaveable { mutableLongStateOf(0) }
    var shared by rememberSaveable { mutableStateOf(false) }
    val launcher: ManagedActivityResultLauncher<Uri?, Uri?> =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            val taken = app.repository.folders.value.any { it.uri == uri.toString() && it.id != id }
            if (taken) {
                Toast.makeText(context, "That folder is already connected", Toast.LENGTH_LONG).show()
                return@rememberLauncherForActivityResult
            }
            app.scope.launch {
                runCatching {
                    context.contentResolver.takePersistableUriPermission(
                        uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                    )
                }
                app.repository.saveFolder(Folder(id, folderName(context, uri), uri.toString(), shared))
                app.sync.syncAll()
            }
        }
    return { folder ->
        id = folder.id
        shared = folder.shared
        runCatching { launcher.launch(null) }
            .onFailure { Toast.makeText(context, "This phone has no folder picker", Toast.LENGTH_LONG).show() }
    }
}

private fun folderName(context: Context, tree: Uri): String = runCatching {
    val uri = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
    context.contentResolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)
        ?.use { if (it.moveToFirst()) it.getString(0) else null }
}.getOrNull() ?: "Folder"

@Composable
fun SyncScreen(app: KeepPlusApp, onClose: () -> Unit) {
    val context = LocalContext.current
    val folders by app.repository.folders.collectAsStateWithLifecycle()
    val status by app.sync.status.collectAsStateWithLifecycle()
    val pick = rememberFolderPicker(app)
    var working by remember { mutableStateOf(false) }
    var disconnect by remember { mutableStateOf<Folder?>(null) }
    val own = folders.firstOrNull { !it.shared }

    // In the app's scope, so leaving this screen does not cut a backup short.
    fun run(action: suspend () -> String) {
        working = true
        app.scope.launch {
            val message = runCatching { action() }.getOrElse { "That didn't work: ${it.message}" }
            ContextCompat.getMainExecutor(context).execute {
                working = false
                Toast.makeText(app, message, Toast.LENGTH_LONG).show()
            }
        }
    }

    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) run {
            val out = app.contentResolver.openOutputStream(uri, "wt") ?: error("the file can't be written")
            val count = app.backup.export(out)
            "Backed up $count ${if (count == 1) "note" else "notes"}"
        }
    }
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) run {
            val result = app.backup.import(uris.map { uri -> fileName(app, uri) to { app.contentResolver.openInputStream(uri) } })
            listOfNotNull(
                "Imported ${result.added} ${if (result.added == 1) "note" else "notes"}",
                "${result.alreadyHere} already here".takeIf { result.alreadyHere > 0 },
                "${result.failed} couldn't be read".takeIf { result.failed > 0 },
            ).joinToString(", ")
        }
    }

    Scaffold(topBar = {
        Row(Modifier.statusBarsPadding().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            BarButton(Icons.AutoMirrored.Outlined.ArrowBack, "Back", onClick = onClose)
            Text("Sync and backup", Modifier.padding(start = 8.dp), style = MaterialTheme.typography.titleLarge)
        }
    }) { padding ->
        Column(
            Modifier.padding(padding).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Heading("Your devices")
            Body(
                "Your notes are kept as Markdown files in a folder you choose. An app such as Syncthing or Nextcloud " +
                    "copies that folder between your devices. Choose the same folder in KeepPlus on each one."
            )
            if (own == null) FilledTonalButton(onClick = { pick(Folder(name = "", uri = "", shared = false)) }) { Text("Choose a folder") }
            else FolderCard(own, status[own.id], { pick(own) }, { disconnect = own })

            Heading("Shared with other people")
            Body(
                "Share a folder with people in your sync app, then connect it here. Notes you put in it can be read and " +
                    "changed by everyone who has the folder. Pins, archiving and reminders stay private to you."
            )
            folders.filter { it.shared }.forEach { f -> FolderCard(f, status[f.id], { pick(f) }, { disconnect = f }) }
            OutlinedButton(onClick = { pick(Folder(name = "", uri = "", shared = true)) }) { Text("Add a shared folder") }
            if (folders.isNotEmpty()) FilledTonalButton(onClick = app.sync::syncNow, enabled = status.values.none { it.running }) { Text("Sync now") }

            Heading("Backup")
            Body("Saves every note outside the trash as Markdown, with its images, drawings and voice notes, in one ZIP file.")
            FilledTonalButton(enabled = !working, onClick = { export.launch("KeepPlus ${LocalDate.now()}.zip") }) { Text("Back up to Markdown") }

            Heading("Import")
            Body("Takes a KeepPlus backup, Markdown files, or a ZIP of them, such as an Obsidian vault. Your current notes are never overwritten.")
            FilledTonalButton(enabled = !working, onClick = { import.launch(arrayOf("*/*")) }) { Text("Import Markdown") }
        }
    }

    disconnect?.let { folder ->
        AlertDialog(
            onDismissRequest = { disconnect = null },
            title = { Text("Disconnect ${folder.name}?") },
            text = {
                Text(
                    "The notes stay on this phone and the files stay in the folder, but changes no longer sync." +
                        if (folder.shared) " Its notes become your own private notes." else ""
                )
            },
            confirmButton = {
                TextButton(onClick = { disconnect = null; app.scope.launch { app.repository.forgetFolder(folder.id) } }) { Text("Disconnect") }
            },
            dismissButton = { TextButton(onClick = { disconnect = null }) { Text("Cancel") } },
        )
    }
}

private fun fileName(context: Context, uri: Uri): String = runCatching {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        ?.use { if (it.moveToFirst()) it.getString(0) else null }
}.getOrNull() ?: uri.lastPathSegment.orEmpty()

@Composable
private fun Heading(text: String) = Text(text, Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleMedium)

@Composable
private fun Body(text: String) =
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun FolderCard(folder: Folder, status: SyncStatus?, onChange: () -> Unit, onDisconnect: () -> Unit) {
    Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(if (folder.shared) Icons.Outlined.FolderShared else Icons.Outlined.Folder, null)
                Column(Modifier.padding(start = 12.dp)) {
                    Text(folder.name, style = MaterialTheme.typography.titleSmall)
                    val error = status?.error
                    Text(
                        when {
                            status?.running == true -> "Syncing…"
                            error != null -> error
                            status?.lastSync != null -> "Synced ${DateUtils.formatDateTime(LocalContext.current, status.lastSync, DateUtils.FORMAT_SHOW_TIME)}"
                            else -> "Waiting to sync"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Row(Modifier.padding(top = 4.dp)) {
                TextButton(onClick = onChange) { Text("Choose again") }
                TextButton(onClick = onDisconnect) { Text("Disconnect") }
            }
        }
    }
}

/** Who can see a note. */
@Composable
fun ShareDialog(
    current: Long?,
    shared: List<Folder>,
    onMove: (Long?) -> Unit,
    onAddFolder: () -> Unit,
    onSendCopy: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Share note") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                ShareRow("Only me", null, current == null) { onMove(null) }
                shared.forEach { ShareRow(it.name, "Everyone with this folder can read and change the note", current == it.id) { onMove(it.id) } }
                TextButton(onClick = onAddFolder) { Text("Add a shared folder") }
                TextButton(onClick = onSendCopy) { Text("Send a copy to another app") }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
    )
}

@Composable
private fun ShareRow(name: String, detail: String?, on: Boolean, onClick: () -> Unit) {
    Surface(onClick = onClick, color = androidx.compose.ui.graphics.Color.Transparent) {
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            androidx.compose.material3.RadioButton(on, onClick = null, modifier = Modifier.padding(end = 12.dp))
            Column {
                Text(name)
                if (detail != null) Body(detail)
            }
        }
    }
}
