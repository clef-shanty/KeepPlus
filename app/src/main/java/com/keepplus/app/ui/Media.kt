package com.keepplus.app.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Redo
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import coil3.compose.AsyncImage
import com.keepplus.app.data.Attachment
import com.keepplus.app.data.AttachmentStore
import com.keepplus.app.data.MediaKind
import com.keepplus.app.media.VoicePlayer
import com.keepplus.app.media.VoiceRecorder
import com.keepplus.app.text.Drawing
import com.keepplus.app.text.PenStroke
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.hypot

/** An image or drawing, or a note that it has not arrived yet. */
@Composable
fun AttachmentPicture(item: Attachment, files: AttachmentStore, modifier: Modifier, scale: ContentScale) {
    val file = files.file(item.file)
    if (!file.exists()) {
        MissingFile(modifier)
    } else if (item.kind == MediaKind.Image) {
        AsyncImage(file, "Image", modifier.heightIn(min = 60.dp), contentScale = scale)
    } else {
        val drawing by produceState<Drawing?>(null, item.file) {
            value = withContext(Dispatchers.IO) { runCatching { Drawing.parse(file.readText()) }.getOrNull() }
        }
        val shown = drawing
        if (shown == null) Box(modifier.heightIn(min = 60.dp))
        else Canvas(
            modifier.aspectRatio(shown.width / shown.height.toFloat()).clipToBounds().background(Color.White)
                .semantics { contentDescription = "Drawing" }
        ) { draw(shown.strokes, size.width / shown.width) }
    }
}

@Composable
private fun MissingFile(modifier: Modifier) {
    Box(modifier.heightIn(min = 60.dp).padding(16.dp), contentAlignment = Alignment.Center) {
        Text(
            "This file hasn't arrived from the synced folder yet",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private fun DrawScope.draw(strokes: List<PenStroke>, by: Float) = scale(by, Offset.Zero) {
    for (s in strokes) {
        val path = Path().apply {
            moveTo(s.points[0].toFloat(), s.points[1].toFloat())
            lineTo(s.points[0].toFloat(), s.points[1].toFloat())
            for (i in 2 until s.points.size step 2) lineTo(s.points[i].toFloat(), s.points[i + 1].toFloat())
        }
        drawPath(path, Color(s.color), style = Stroke(s.width.toFloat(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

private val Pens = listOf(
    "Black" to 0xFF1C1C1E, "Red" to 0xFFD32F2F, "Orange" to 0xFFF57C00, "Green" to 0xFF388E3C,
    "Blue" to 0xFF1976D2, "Purple" to 0xFF7B1FA2, "Yellow" to 0xFFFFD54F,
)

private enum class Tool(val label: String, val width: Int) {
    Pen("Pen", 6), Marker("Marker", 18), Highlighter("Broad", 44), Eraser("Eraser", 0)
}

/** Full-screen drawing. [initial] is null for a new one. */
@Composable
fun DrawingDialog(initial: Drawing?, onSave: (Drawing) -> Unit, onDismiss: () -> Unit) {
    var strokes by remember { mutableStateOf(initial?.strokes.orEmpty()) }
    var past by remember { mutableStateOf(emptyList<List<PenStroke>>()) }
    var future by remember { mutableStateOf(emptyList<List<PenStroke>>()) }
    var current by remember { mutableStateOf<PenStroke?>(null) }
    var pen by remember { mutableStateOf(Pens[0]) }
    var tool by remember { mutableStateOf(Tool.Pen) }
    var paper by remember { mutableStateOf(initial?.let { it.width to it.height }) }
    var askDiscard by remember { mutableStateOf(false) }

    fun commit(next: List<PenStroke>) {
        if (next == strokes) return
        past = past + listOf(strokes)
        future = emptyList()
        strokes = next
    }
    fun leave() { if (past.isEmpty()) onDismiss() else askDiscard = true }

    Dialog(onDismissRequest = ::leave, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.statusBarsPadding().navigationBarsPadding()) {
                Row(Modifier.padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    BarButton(Icons.Outlined.Close, "Discard drawing", onClick = ::leave)
                    Spacer(Modifier.weight(1f))
                    BarButton(Icons.AutoMirrored.Outlined.Undo, "Undo", past.isNotEmpty()) {
                        future = future + listOf(strokes); strokes = past.last(); past = past.dropLast(1)
                    }
                    BarButton(Icons.AutoMirrored.Outlined.Redo, "Redo", future.isNotEmpty()) {
                        past = past + listOf(strokes); strokes = future.last(); future = future.dropLast(1)
                    }
                    BarButton(Icons.Outlined.Check, "Save drawing", strokes.isNotEmpty()) {
                        val (w, h) = paper ?: return@BarButton
                        onSave(Drawing(w, h, strokes))
                    }
                }
                BoxWithConstraints(
                    Modifier.weight(1f).fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerHighest),
                    contentAlignment = Alignment.Center,
                ) {
                    val (w, h) = paper ?: (Drawing.WIDTH to (Drawing.WIDTH * (maxHeight / maxWidth)).toInt().coerceIn(200, 5000))
                    LaunchedEffect(Unit) { if (paper == null) paper = w to h }
                    val fitHeight = maxHeight / maxWidth < h / w.toFloat()
                    Canvas(
                        Modifier.aspectRatio(w / h.toFloat(), matchHeightConstraintsFirst = fitHeight)
                            .clipToBounds().background(Color.White)
                            .semantics { contentDescription = "Drawing area" }
                            .pointerInput(w, h) {
                                awaitEachGesture {
                                    val unit = w / size.width.toFloat()
                                    val down = awaitFirstDown()
                                    down.consume()
                                    var at = down.position * unit
                                    var kept = strokes
                                    val points = mutableListOf(at.x.toInt(), at.y.toInt())
                                    val color = pen.second.toInt()
                                    val using = tool
                                    fun step() {
                                        if (using == Tool.Eraser) {
                                            kept = kept.filterNot { it.touches(at) }
                                            strokes = kept
                                        } else {
                                            current = PenStroke(color, using.width, points.toList())
                                        }
                                    }
                                    val before = strokes
                                    step()
                                    while (true) {
                                        val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                                        if (!change.pressed) break
                                        if (change.positionChange() != Offset.Zero) {
                                            // Fast strokes arrive as several points per frame.
                                            (change.historical.map { it.position } + change.position).forEach {
                                                at = it * unit
                                                points += at.x.toInt()
                                                points += at.y.toInt()
                                            }
                                            step()
                                            change.consume()
                                        }
                                    }
                                    if (using == Tool.Eraser) { strokes = before; commit(kept) }
                                    else current?.let { commit(strokes + it) }
                                    current = null
                                }
                            }
                    ) { draw(strokes + listOfNotNull(current), size.width / w) }
                }
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp)) {
                    Tool.entries.forEach {
                        FilterChip(tool == it, { tool = it }, { Text(it.label) }, Modifier.padding(end = 8.dp))
                    }
                }
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 4.dp)) {
                    Pens.forEach { choice ->
                        val on = choice == pen && tool != Tool.Eraser
                        Box(
                            Modifier.size(48.dp).clip(CircleShape)
                                .clickable(role = Role.Button) { pen = choice; if (tool == Tool.Eraser) tool = Tool.Pen }
                                .semantics { contentDescription = choice.first; selected = on },
                            contentAlignment = Alignment.Center,
                        ) { Box(Modifier.size(if (on) 38.dp else 26.dp).background(Color(choice.second), CircleShape)) }
                    }
                }
            }
        }
    }
    if (askDiscard) {
        AlertDialog(
            onDismissRequest = { askDiscard = false },
            title = { Text("Discard your changes?") },
            confirmButton = { TextButton(onClick = onDismiss) { Text("Discard") } },
            dismissButton = { TextButton(onClick = { askDiscard = false }) { Text("Keep drawing") } },
        )
    }
}

private fun PenStroke.touches(at: Offset): Boolean {
    val reach = width / 2f + 14f
    fun distance(ax: Float, ay: Float, bx: Float, by: Float): Float {
        val length = (bx - ax) * (bx - ax) + (by - ay) * (by - ay)
        val t = if (length == 0f) 0f else (((at.x - ax) * (bx - ax) + (at.y - ay) * (by - ay)) / length).coerceIn(0f, 1f)
        return hypot(at.x - ax - t * (bx - ax), at.y - ay - t * (by - ay))
    }
    val p = points.map { it.toFloat() }
    if (p.size == 2) return distance(p[0], p[1], p[0], p[1]) < reach
    return (0..p.size - 4 step 2).any { distance(p[it], p[it + 1], p[it + 2], p[it + 3]) < reach }
}

/** One image at full size. Pinch to zoom. */
@Composable
fun ImageDialog(file: File, readOnly: Boolean, onShare: () -> Unit, onDelete: () -> Unit, onDismiss: () -> Unit) {
    var zoom by remember { mutableStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize(), color = Color.Black, contentColor = Color.White) {
            Column(Modifier.statusBarsPadding().navigationBarsPadding()) {
                Row {
                    BarButton(Icons.AutoMirrored.Outlined.ArrowBack, "Close image", onClick = onDismiss)
                    Spacer(Modifier.weight(1f))
                    BarButton(Icons.Outlined.Share, "Share image", onClick = onShare)
                    if (!readOnly) BarButton(Icons.Outlined.Delete, "Remove image", onClick = onDelete)
                }
                AsyncImage(
                    file, "Image",
                    Modifier.fillMaxSize().clipToBounds().pointerInput(Unit) {
                        detectTransformGestures { _, move, by, _ ->
                            zoom = (zoom * by).coerceIn(1f, 6f)
                            val limit = Offset(size.width * (zoom - 1) / 2, size.height * (zoom - 1) / 2)
                            pan = Offset((pan.x + move.x).coerceIn(-limit.x, limit.x), (pan.y + move.y).coerceIn(-limit.y, limit.y))
                        }
                    }.graphicsLayer { scaleX = zoom; scaleY = zoom; translationX = pan.x; translationY = pan.y },
                    contentScale = ContentScale.Fit,
                )
            }
        }
    }
}

/** Records straight away. Leaving the app or the dialog keeps what was recorded; only Discard throws it away. */
@Composable
fun RecordingDialog(onDone: (File?) -> Unit, onFailed: () -> Unit) {
    val context = LocalContext.current
    val done by rememberUpdatedState(onDone)
    val failed by rememberUpdatedState(onFailed)
    var recorder by remember { mutableStateOf<VoiceRecorder?>(null) }
    var seconds by remember { mutableLongStateOf(0) }

    fun finish(keep: Boolean) {
        val active = recorder ?: return
        recorder = null
        val file = active.stop()
        if (!keep) file?.delete()
        done(file.takeIf { keep })
    }

    DisposableEffect(Unit) {
        val next = VoiceRecorder(context)
        if (next.start()) recorder = next else failed()
        onDispose { finish(keep = true) }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { finish(keep = true) }
    LaunchedEffect(Unit) { while (true) { delay(1000); seconds++ } }

    AlertDialog(
        onDismissRequest = { finish(keep = true) },
        icon = { Icon(Icons.Outlined.Mic, null) },
        title = { Text("Recording") },
        text = { Text(clock(seconds * 1000), style = MaterialTheme.typography.headlineMedium) },
        confirmButton = { TextButton(onClick = { finish(keep = true) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = { finish(keep = false) }) { Text("Discard") } },
    )
}

private fun clock(millis: Long) = "%d:%02d".format(millis / 60_000, millis / 1000 % 60)

@Composable
fun VoiceRow(file: File, readOnly: Boolean, onShare: () -> Unit, onDelete: () -> Unit) {
    var playing by remember { mutableStateOf(false) }
    var position by remember { mutableIntStateOf(0) }
    val player = remember { VoicePlayer { playing = false; position = 0 } }
    val length by produceState(0, file, file.exists()) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                android.media.MediaMetadataRetriever().run {
                    setDataSource(file.path)
                    extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toInt().also { release() }
                }
            }.getOrDefault(0)
        }
    }
    fun stop() { position = player.position.takeIf { playing } ?: position; player.stop(); playing = false }

    DisposableEffect(Unit) { onDispose { player.stop() } }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { stop() }
    LaunchedEffect(playing) {
        while (playing) {
            delay(200)
            if (playing) position = player.position
        }
    }

    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f),
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        if (!file.exists()) MissingFile(Modifier.fillMaxWidth())
        else Row(verticalAlignment = Alignment.CenterVertically) {
            if (playing) BarButton(Icons.Outlined.Pause, "Pause", onClick = ::stop)
            else BarButton(Icons.Outlined.PlayArrow, "Play voice note") { playing = player.play(file, position) }
            Slider(
                value = position.toFloat().coerceAtMost(length.toFloat()),
                onValueChange = { stop(); position = it.toInt() },
                valueRange = 0f..length.coerceAtLeast(1).toFloat(),
                modifier = Modifier.weight(1f).semantics { contentDescription = "Position" },
            )
            Text(clock((if (position > 0) position else length).toLong()), Modifier.padding(start = 8.dp), style = MaterialTheme.typography.labelMedium)
            BarButton(Icons.Outlined.Share, "Share voice note", onClick = onShare)
            if (!readOnly) BarButton(Icons.Outlined.Delete, "Remove voice note", onClick = onDelete)
        }
    }
}

/** Offers text and files to other apps. Drawings go out as PNG, which more apps can open. */
suspend fun shareOut(context: Context, text: String, attachments: List<Attachment>, files: AttachmentStore) {
    val uris = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "share")
        dir.deleteRecursively()
        dir.mkdirs()
        attachments.filter { files.file(it.file).exists() }.mapNotNull { a ->
            val source = files.file(a.file)
            val shared = if (a.kind != MediaKind.Drawing) source else {
                val drawing = Drawing.parse(source.readText()) ?: return@mapNotNull null
                File(dir, a.file.substringBeforeLast('.') + ".png").apply {
                    outputStream().use { drawing.toBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
                }
            }
            FileProvider.getUriForFile(context, "${context.packageName}.files", shared)
        }
    }
    val types = attachments.map { if (it.kind == MediaKind.Audio) "audio/*" else "image/*" }.distinct()
    val intent = Intent(if (uris.size > 1) Intent.ACTION_SEND_MULTIPLE else Intent.ACTION_SEND)
        .setType(if (uris.isEmpty()) "text/plain" else types.singleOrNull() ?: "*/*")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    if (text.isNotEmpty()) intent.putExtra(Intent.EXTRA_TEXT, text)
    if (uris.size == 1) intent.putExtra(Intent.EXTRA_STREAM, uris[0])
    if (uris.size > 1) intent.putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
    context.startActivity(Intent.createChooser(intent, null))
}

private fun Drawing.toBitmap(): Bitmap {
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(bitmap)
    canvas.drawColor(Color.White.toArgb())
    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        style = android.graphics.Paint.Style.STROKE
        strokeCap = android.graphics.Paint.Cap.ROUND
        strokeJoin = android.graphics.Paint.Join.ROUND
    }
    for (s in strokes) {
        paint.color = s.color
        paint.strokeWidth = s.width.toFloat()
        val path = android.graphics.Path()
        path.moveTo(s.points[0].toFloat(), s.points[1].toFloat())
        for (i in 0 until s.points.size step 2) path.lineTo(s.points[i].toFloat(), s.points[i + 1].toFloat())
        canvas.drawPath(path, paint)
    }
    return bitmap
}
