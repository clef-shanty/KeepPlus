package com.keepplus.app

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performFirstLinkClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import com.keepplus.app.data.Note
import com.keepplus.app.data.NoteColor
import com.keepplus.app.data.NoteText
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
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

    @Test fun searchFindsBodyText() {
        add("One", "apples")
        add("Two", "pears")
        untilShown("One")
        button("Search").performTextInput("PEAR")
        until { ui.onAllNodesWithText("One").fetchSemanticsNodes().isEmpty() }
        ui.onNodeWithText("Two").assertIsDisplayed()
    }
}
