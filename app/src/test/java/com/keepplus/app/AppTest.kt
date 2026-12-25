package com.keepplus.app

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationManager
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performFirstLinkClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import com.keepplus.app.data.Note
import com.keepplus.app.data.NoteColor
import com.keepplus.app.data.NoteText
import com.keepplus.app.data.Repeat
import com.keepplus.app.text.Drawing
import com.keepplus.app.text.PenStroke
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Drives the real activity and database. Screenshots go to app/build/screenshots. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h820dp-xhdpi")
class AppTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private val repo get() = (ui.activity.application as KeepPlusApp).repository

    private fun note(title: String): Note? = repo.notes.value.orEmpty().map { it.note }.firstOrNull { it.title == title }

    private fun add(title: String, body: String, list: Boolean = false, color: NoteColor = NoteColor.Default): Long {
        val id = runBlocking { repo.create(title, list) }
        repo.saveText(id, NoteText(title, body, list))
        repo.setColor(listOf(id), color)
        until { note(title)?.let { it.body == body && it.color == color } == true }
        return id
    }

    private fun until(condition: () -> Boolean) = ui.waitUntil(10_000) { condition() }
    private fun untilShown(text: String, part: Boolean = false) = until { ui.onAllNodesWithText(text, substring = part).fetchSemanticsNodes().isNotEmpty() }
    private fun button(name: String) = ui.onNodeWithContentDescription(name)

    private fun shot(name: String) {
        ui.waitForIdle()
        val file = File("build/screenshots/$name.png").apply { parentFile!!.mkdirs() }
        // captureToImage waits for a redraw that never comes under Robolectric.
        ui.runOnUiThread {
            val view = ui.activity.window.decorView
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    private fun sample() {
        add("Packing", "[ ] Passport\n[ ] Read [[Lisbon trip]]\n[x] Charger", list = true, color = NoteColor.Mint)
        add("Restaurants", "Book the place in Alfama for night two of [[Lisbon trip]].", color = NoteColor.Peach)
        add("Ideas", "Write up [[Garden plan]] this weekend")
        val trip = add("Lisbon trip", "Flights are booked. See [[Packing]] and [[Restaurants|where to eat]].\n\nStill to do: [[Day trips]]", color = NoteColor.Fog)
        repo.setPinned(listOf(trip), true)
        repo.addLabel("Travel", trip)
        until { repo.notes.value!!.any { it.note.pinned && it.labels.isNotEmpty() } }
    }

    @Test fun followsLinksAndShowsBacklinks() {
        sample()
        untilShown("Pinned")
        shot("home")
        ui.onNodeWithText("Lisbon trip").performClick()
        untilShown("Linked from 2 notes")
        shot("note")
        ui.onNode(hasText("Flights are booked", substring = true)).performFirstLinkClick()
        untilShown("Passport")
        shot("checklist")
        button("Back").performClick()
        untilShown("Linked from 2 notes")
    }

    @Test @Config(qualifiers = "+night") fun darkTheme() {
        sample()
        untilShown("Pinned")
        shot("home-dark")
    }

    @Test fun typingBracketsSuggestsNotesAndCompletes() {
        sample()
        button("New note").performClick()
        until { ui.onAllNodesWithText("Title").fetchSemanticsNodes().isNotEmpty() }
        button("Title").performTextInput("Plans")
        button("Note").performTextInput("Go to [[lis")
        untilShown("Lisbon trip")
        shot("suggestions")
        ui.onNodeWithText("Lisbon trip").performClick()
        until { note("Plans")?.body == "Go to [[Lisbon trip]]" }
        ui.onNodeWithText("Open \"Lisbon trip\"").assertIsDisplayed()
    }

    @Test fun missingLinkCreatesTheNote() {
        add("Ideas", "[[Garden plan]]")
        untilShown("Ideas")
        ui.onNodeWithText("Ideas").performClick()
        untilShown("Edited", part = true)
        ui.onAllNodesWithText("Garden plan").onFirst().performFirstLinkClick()
        until { note("Garden plan") != null }
        untilShown("Linked from 1 note")
    }

    /** The first note stays open underneath, so its editor must not write the old link back. */
    @Test fun renamingALinkedNoteUpdatesOpenAndClosedNotes() {
        add("Target", "x")
        add("Closed", "[[Target|t]]")
        add("Source", "go [[Target]]")
        untilShown("Source")
        ui.onNodeWithText("Source").performClick()
        untilShown("go Target")
        ui.onNodeWithText("go Target").performFirstLinkClick()
        untilShown("Linked from 2 notes")
        button("Title").performTextReplacement("Destination")
        button("Back").performClick()
        untilShown("go Destination")
        button("Back").performClick()
        untilShown("Closed")
        until { note("Source")?.body == "go [[Destination]]" && note("Closed")?.body == "[[Destination|t]]" }
        Thread.sleep(600)
        ui.waitForIdle()
        assertEquals("go [[Destination]]", runBlocking { repo.note(note("Source")!!.id) }!!.body)
    }

    @Test fun emptyNoteIsDiscarded() {
        button("New note").performClick()
        until { repo.notes.value.orEmpty().size == 1 }
        until { ui.onAllNodesWithText("Title").fetchSemanticsNodes().isNotEmpty() }
        button("Back").performClick()
        until { repo.notes.value!!.isEmpty() }
    }

    @Test fun enterAddsChecklistItems() {
        button("New list").performClick()
        until { ui.onAllNodesWithText("Title").fetchSemanticsNodes().isNotEmpty() }
        button("Title").performTextInput("Shop")
        button("List item").performTextInput("Milk\nEggs")
        until { note("Shop")?.body == "[ ] Milk\n[ ] Eggs" }
        button("Done: Milk").performClick()
        until { note("Shop")?.body == "[x] Milk\n[ ] Eggs" }
    }

    @Test fun trashAndUndo() {
        add("Bin me", "x")
        untilShown("Bin me")
        ui.onNodeWithText("Bin me").performTouchInput { longClick() }
        button("Delete").performClick()
        until { note("Bin me")?.trashedAt != null }
        untilShown("Undo")
        ui.onNode(hasText("Undo") and hasClickAction()).performClick()
        until { note("Bin me")?.trashedAt == null }
        untilShown("Bin me")
    }

    @Test fun drawingIsSavedAndCanBeEditedAgain() {
        add("Sketch", "")
        untilShown("Sketch")
        ui.onNodeWithText("Sketch").performClick()
        untilShown("Edited", part = true)
        button("Add to note").performClick()
        untilShown("Drawing")
        ui.onNodeWithText("Drawing").performClick()
        until { ui.onAllNodesWithContentDescription("Drawing area").fetchSemanticsNodes().isNotEmpty() }
        fun line(fromX: Float, toX: Float, y: Float) = button("Drawing area").performTouchInput {
            swipe(Offset(width * fromX, height * y), Offset(width * toX, height * y))
        }
        line(0.2f, 0.8f, 0.3f)
        line(0.2f, 0.8f, 0.6f)
        ui.onNodeWithText("Eraser").performClick()
        button("Drawing area").performTouchInput { swipe(Offset(width * .5f, height * .5f), Offset(width * .5f, height * .7f)) }
        button("Save drawing").performClick()
        fun drawing() = repo.notes.value!!.first { it.note.title == "Sketch" }.attachments.singleOrNull()
            ?.let { Drawing.parse(repo.attachments.file(it.file).readText()) }
        until { drawing() != null }
        assertEquals(1, drawing()!!.strokes.size)
        until { ui.onAllNodesWithContentDescription("Drawing").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithContentDescription("Drawing").performClick()
        until { ui.onAllNodesWithContentDescription("Drawing area").fetchSemanticsNodes().isNotEmpty() }
        line(0.2f, 0.8f, 0.8f)
        button("Save drawing").performClick()
        until { drawing()?.strokes?.size == 2 }
    }

    @Test fun reminderShowsNotificationOnce() {
        val id = add("Call home", "About [[Lisbon trip]]")
        shadowOf(ui.activity.application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val shown = shadowOf(ui.activity.getSystemService(NotificationManager::class.java))
        repo.setReminder(id, System.currentTimeMillis() - 1000, Repeat.None)
        until { shown.allNotifications.size == 1 }
        until { note("Call home")!!.let { it.reminderNotified == it.reminderAt } }
        shown.setNotificationsEnabled(true)
        ui.activity.getSystemService(NotificationManager::class.java).cancelAll()
        runBlocking { (ui.activity.application as KeepPlusApp).reminders.refresh() }
        assertEquals(0, shown.allNotifications.size)

        val later = System.currentTimeMillis() + 3_600_000
        repo.setReminder(id, later, Repeat.Daily)
        val alarms = shadowOf(ui.activity.getSystemService(AlarmManager::class.java))
        until { alarms.scheduledAlarms.any { it.triggerAtMs == later } }
    }

    @Test fun newScreens() {
        sample()
        val id = note("Lisbon trip")!!.id
        val points = (0..60).flatMap { listOf(150 + it * 11, (250 + 120 * kotlin.math.sin(it / 6.0)).toInt()) }
        repo.saveDrawing(id, Drawing(1000, 450, listOf(PenStroke(0xFF1976D2.toInt(), 18, points))).toSvg(), null)
        repo.setReminder(id, System.currentTimeMillis() + 86_400_000, Repeat.Weekly)
        until { repo.notes.value!!.first { it.note.id == id }.let { it.attachments.isNotEmpty() && it.note.reminderAt != null } }
        until { ui.onAllNodesWithContentDescription("Drawing").fetchSemanticsNodes().isNotEmpty() }
        shot("home-media")
        ui.onNodeWithText("Lisbon trip").performClick()
        untilShown("Linked from 2 notes")
        Thread.sleep(300)
        shot("note-media")
        button("Reminder").performClick()
        untilShown("Tomorrow morning")
        ui.onNodeWithText("Cancel").performClick()
        button("Share").performClick()
        untilShown("Only me")
        ui.onNodeWithText("Done").performClick()
        button("Back").performClick()
        untilShown("Pinned")
        button("Open menu").performClick()
        shot("drawer")
        ui.onNodeWithText("Sync and backup").performClick()
        untilShown("Your devices")
        shot("sync")
    }

    @Test fun searchFindsBodyText() {
        add("One", "apples")
        add("Two", "pears")
        untilShown("One")
        button("Search").performTextInput("PEAR")
        until { ui.onAllNodesWithText("One").fetchSemanticsNodes().isEmpty() }
        ui.onNodeWithText("Two").assertIsDisplayed()
    }
}
