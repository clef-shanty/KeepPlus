package com.keepplus.app

import com.keepplus.app.data.Repeat
import com.keepplus.app.reminders.ReminderTimes
import com.keepplus.app.text.Checklist
import com.keepplus.app.text.Drawing
import com.keepplus.app.text.MarkdownNote
import com.keepplus.app.text.PenStroke
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class FormatTest {
    private val full = MarkdownNote(
        uid = "0123456789abcdef", title = "A \"b\" \\ c: [d], e", body = "---\nnot meta\n\n[[Link]] # x", labels = listOf("To, do", "it's"),
        color = "mint", pinned = true, archived = true, trashedAt = 1_000_000_000_000, reminderAt = 1_800_000_000_000, repeat = "weekly",
        createdAt = 1_000, updatedAt = 1_700_000_000_000, attachments = listOf("attachments/a.jpg", "b c.svg"), extraMeta = "aliases:\n  - x\ncssclass: y\n",
    )

    @Test fun markdownRoundTrips() {
        assertEquals(full, MarkdownNote.parse(full.render("other"), "other"))
        val list = MarkdownNote("0123456789abcdef", "T", Checklist.encode(listOf(Checklist.Item(true, "a"), Checklist.Item(false, ""), Checklist.Item(false, "[x] b"))), true)
        assertEquals(list, MarkdownNote.parse(list.render("T"), "T"))
        assertFalse("title" in list.render("T"))
        val empty = MarkdownNote("0123456789abcdef", "", "", attachments = listOf("a.m4a"))
        assertEquals(empty, MarkdownNote.parse(empty.render("Untitled"), "Untitled"))
    }

    @Test fun readsFilesFromOtherApps() {
        val note = MarkdownNote.parse(
            "---\r\ntags:\r\n- trip\r\n- \"home\"\r\ncreated: someday\r\n---\r\nHi\r\n![[pic.png|300]]\r\n![x](my%20song.mp3)\r\n![web](https://a.b/c.png)\r\n", "My note",
        )
        assertEquals("My note", note.title)
        assertEquals("Hi\n![web](https://a.b/c.png)", note.body)
        assertEquals(listOf("trip", "home"), note.labels)
        assertEquals(listOf("pic.png", "my song.mp3"), note.attachments)
        assertTrue("tags:" in note.extraMeta && "created: someday" in note.extraMeta)
        assertEquals(note.copy(labels = note.labels), MarkdownNote.parse(note.render("My note"), "My note"))

        val tasks = MarkdownNote.parse("- [ ] a\n\n* [X] b\n", "L")
        assertTrue(tasks.isChecklist)
        assertEquals("[ ] a\n[x] b", tasks.body)
        assertEquals("just --- text", MarkdownNote.parse("just --- text", "x").body)
        assertEquals("---\nopen", MarkdownNote.parse("---\nopen", "x").body)
    }

    @Test fun fileNamesAreSafe() {
        assertEquals("a b c", MarkdownNote.stemFor("../a/b:c?"))
        assertEquals("Untitled", MarkdownNote.stemFor("???"))
        val used = mutableSetOf("a", "a 2")
        assertEquals("a 3", MarkdownNote.uniqueStem("a") { it !in used })
    }

    @Test fun drawingRoundTrips() {
        val drawing = Drawing(1000, 1500, listOf(PenStroke(0xFFD32F2F.toInt(), 6, listOf(1, 2)), PenStroke(0xFF1C1C1E.toInt(), 18, listOf(-5, 6, 7, 8))))
        assertEquals(drawing, Drawing.parse(drawing.toSvg()))
        assertNull(Drawing.parse("<svg viewBox=\"0 0 10 10\"><circle/></svg>"))
    }

    @Test fun repeatsKeepLocalTimeAndSkipShortMonths() {
        val zone = ZoneId.of("Europe/Lisbon")
        fun at(text: String) = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()
        // Clocks go forward on 29 March 2026.
        assertEquals(at("2026-03-29T09:00"), ReminderTimes.next(at("2026-03-28T09:00"), Repeat.Daily, at("2026-03-28T09:00"), zone))
        assertEquals(at("2026-03-31T09:00"), ReminderTimes.next(at("2026-01-31T09:00"), Repeat.Monthly, at("2026-01-31T09:00"), zone))
        assertEquals(at("2026-01-22T09:00"), ReminderTimes.next(at("2026-01-01T09:00"), Repeat.Weekly, at("2026-01-16T09:00"), zone))
        assertNull(ReminderTimes.next(0, Repeat.None, 1, zone))
    }
}
