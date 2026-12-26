import XCTest
@testable import KeepPlusCore

final class FormatTests: XCTestCase {
    private var full: MarkdownNote {
        var n = MarkdownNote(uid: "0123456789abcdef", title: "A \"b\" \\ c: [d], e", body: "---\nnot meta\n\n[[Link]] # x")
        n.labels = ["To, do", "it's"]
        n.color = "mint"
        n.pinned = true
        n.archived = true
        n.trashedAt = 1_000_000_000_000
        n.reminderAt = 1_800_000_000_000
        n.repeating = "weekly"
        n.createdAt = 1_000
        n.updatedAt = 1_700_000_000_000
        n.attachments = ["attachments/a.jpg", "b c.svg"]
        n.extraMeta = "aliases:\n  - x\ncssclass: y\n"
        return n
    }

    func testMarkdownRoundTrips() {
        XCTAssertEqual(full, .parse(full.render(stem: "other"), stem: "other"))
        var list = MarkdownNote(uid: "0123456789abcdef", title: "T", body: Checklist.encode([.init(true, "a"), .init(false, ""), .init(false, "[x] b")]))
        list.isChecklist = true
        XCTAssertEqual(list, .parse(list.render(stem: "T"), stem: "T"))
        XCTAssertFalse(list.render(stem: "T").contains("title"))
        var empty = MarkdownNote(uid: "0123456789abcdef", title: "", body: "")
        empty.attachments = ["a.m4a"]
        XCTAssertEqual(empty, .parse(empty.render(stem: "Untitled"), stem: "Untitled"))
    }

    /// Byte for byte what the Android app writes, so the two never rewrite each other's files.
    func testMatchesTheAndroidFormat() {
        XCTAssertEqual(full.render(stem: "other"), """
        ---
        keepplus-id: 0123456789abcdef
        title: "A \\"b\\" \\\\ c: [d], e"
        created: 1970-01-01T00:00:01Z
        updated: 2023-11-14T22:13:20Z
        labels: ["To, do", "it's"]
        color: mint
        pinned: true
        archived: true
        trashed: 2001-09-09T01:46:40Z
        reminder: 2027-01-15T08:00:00Z
        repeat: weekly
        aliases:
          - x
        cssclass: y
        ---
        ---
        not meta

        [[Link]] # x

        ![[attachments/a.jpg]]
        ![[b c.svg]]

        """)
    }

    func testReadsFilesFromOtherApps() {
        let note = MarkdownNote.parse(
            "---\r\ntags:\r\n- trip\r\n- \"home\"\r\ncreated: someday\r\n---\r\nHi\r\n![[pic.png|300]]\r\n![x](my%20song.mp3)\r\n![web](https://a.b/c.png)\r\n",
            stem: "My note"
        )
        XCTAssertEqual(note.title, "My note")
        XCTAssertEqual(note.body, "Hi\n![web](https://a.b/c.png)")
        XCTAssertEqual(note.labels, ["trip", "home"])
        XCTAssertEqual(note.attachments, ["pic.png", "my song.mp3"])
        XCTAssertTrue(note.extraMeta.contains("tags:") && note.extraMeta.contains("created: someday"))
        XCTAssertEqual(note, .parse(note.render(stem: "My note"), stem: "My note"))

        let tasks = MarkdownNote.parse("- [ ] a\n\n* [X] b\n", stem: "L")
        XCTAssertTrue(tasks.isChecklist)
        XCTAssertEqual(tasks.body, "[ ] a\n[x] b")
        XCTAssertEqual(MarkdownNote.parse("just --- text", stem: "x").body, "just --- text")
        XCTAssertEqual(MarkdownNote.parse("---\nopen", stem: "x").body, "---\nopen")
        XCTAssertEqual(MarkdownNote.parse("---\n---\nbody", stem: "x").body, "body")
        XCTAssertEqual(MarkdownNote.parse("", stem: "x").title, "x")
    }

    func testReadsDates() {
        func updated(_ text: String) -> Int64? { MarkdownNote.parse("---\nupdated: \(text)\n---\n", stem: "x").updatedAt }
        XCTAssertEqual(updated("2023-11-14T22:13:20Z"), 1_700_000_000_000)
        XCTAssertEqual(updated("2023-11-14T22:13:20.5Z"), 1_700_000_000_500)
        XCTAssertEqual(updated("2023-11-15T00:13:20+02:00"), 1_700_000_000_000)
        XCTAssertNotNil(updated("2023-11-14"))
        XCTAssertNil(updated("2023-02-30"))
        XCTAssertNil(updated("2023-13-01T00:00:00Z"))
        XCTAssertNil(updated("yesterday"))
    }

    func testFileNamesAreSafe() {
        XCTAssertEqual(MarkdownNote.stem(for: "../a/b:c?"), "a b c")
        XCTAssertEqual(MarkdownNote.stem(for: "???"), "Untitled")
        XCTAssertEqual(MarkdownNote.stem(for: "x" + String(repeating: "😀", count: 60)).utf16.count, 79)
        let used: Set = ["a", "a 2"]
        XCTAssertEqual(MarkdownNote.uniqueStem("a") { !used.contains($0) }, "a 3")
    }

    func testDrawingRoundTrips() {
        let drawing = Drawing(width: 1000, height: 1500, strokes: [
            PenStroke(color: 0xD32F2F, width: 6, points: [PenPoint(1, 2)]),
            PenStroke(color: 0x1C1C1E, width: 18, points: [PenPoint(-5, 6), PenPoint(7, 8)]),
        ])
        XCTAssertEqual(drawing, Drawing.parse(drawing.toSVG()))
        XCTAssertTrue(drawing.toSVG().contains("<polyline points=\"-5,6 -5,6 7,8\" stroke=\"#1c1c1e\" stroke-width=\"18\"/>"))
        XCTAssertNil(Drawing.parse("<svg viewBox=\"0 0 10 10\"><circle/></svg>"))
        XCTAssertTrue(drawing.strokes[1].touches(PenPoint(1, 20)))
        XCTAssertFalse(drawing.strokes[1].touches(PenPoint(1, 40)))
    }

    func testRepeatsKeepLocalTimeAndSkipShortMonths() {
        let zone = TimeZone(identifier: "Europe/Lisbon")!
        func at(_ text: String) -> Int64 {
            let format = DateFormatter()
            format.locale = Locale(identifier: "en_US_POSIX")
            format.timeZone = zone
            format.dateFormat = "yyyy-MM-dd'T'HH:mm"
            return format.date(from: text)!.millis
        }
        func next(_ from: String, _ repeating: Repeat, now: String) -> Int64? {
            ReminderTimes.next(after: at(now), from: at(from), repeating: repeating, zone: zone)
        }
        // Clocks go forward on 29 March 2026.
        XCTAssertEqual(next("2026-03-28T09:00", .daily, now: "2026-03-28T09:00"), at("2026-03-29T09:00"))
        XCTAssertEqual(next("2026-01-31T09:00", .monthly, now: "2026-01-31T09:00"), at("2026-03-31T09:00"))
        XCTAssertEqual(next("2026-01-01T09:00", .weekly, now: "2026-01-16T09:00"), at("2026-01-22T09:00"))
        XCTAssertEqual(next("2024-02-29T09:00", .yearly, now: "2024-02-29T09:00"), at("2028-02-29T09:00"))
        XCTAssertNil(next("2026-01-01T09:00", .none, now: "2026-01-16T09:00"))
    }

    func testHash() {
        XCTAssertEqual(sha256(Data("abc".utf8)), "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")
    }
}
