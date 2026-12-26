import XCTest
@testable import KeepPlusCore

final class EditorTests: XCTestCase {
    private var temp: URL!
    private var repo: NoteRepository!

    override func setUp() async throws {
        temp = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        repo = try NoteRepository(directory: temp)
    }

    override func tearDown() async throws { try? FileManager.default.removeItem(at: temp) }

    private func add(_ title: String, _ body: String, list: Bool = false) -> Int64 {
        let id = repo.create(title: title, isChecklist: list)!
        repo.saveText(id, NoteText(title: title, body: body, isChecklist: list))
        return id
    }
    private func body(_ id: Int64) -> String? { repo.note(id)?.note.body }

    @MainActor func testTypingBracketsSuggestsNotesAndCompletes() async throws {
        for title in ["Lisbon trip", "Packing for Lisbon", "Garden"] { _ = add(title, "x") }
        let id = repo.create()!
        let editor = EditorModel(repo, id: id, isNew: true)!
        XCTAssertEqual(editor.focusRequest, .body)
        editor.focused(.body)
        editor.changeTitle("Plans")
        editor.changeBody(FieldText("Go to [[lis"))
        XCTAssertEqual(editor.suggestions(try repo.snapshot().notes, editor.linkQuery!.text), ["Lisbon trip", "Packing for Lisbon"])
        editor.completeLink("Lisbon trip")
        XCTAssertEqual(editor.body, FieldText("Go to [[Lisbon trip]]"))
        XCTAssertEqual(editor.linkAtCursor?.target, "Lisbon trip")
        XCTAssertNil(editor.linkQuery)
        editor.flush()
        XCTAssertEqual(body(id), "Go to [[Lisbon trip]]")
    }

    @MainActor func testLinkButtonWrapsTheSelection() async throws {
        let editor = EditorModel(repo, id: add("A", "see 😀 trip now"))!
        editor.startEditing(.body, cursor: 0)
        editor.focused(.body)
        editor.changeBody(FieldText("see 😀 trip now", selection: NSRange(location: 7, length: 4)))
        editor.insertLink()
        XCTAssertEqual(editor.body.text, "see 😀 [[trip]] now")
    }

    @MainActor func testMissingLinkCreatesTheNoteOnce() async throws {
        let ideas = add("Ideas", "[[Garden plan]]")
        let editor = EditorModel(repo, id: ideas)!
        let made = try XCTUnwrap(editor.follow("Garden plan"))
        XCTAssertTrue(made.created)
        XCTAssertEqual(editor.follow("garden  PLAN")?.id, made.id)
        XCTAssertNil(editor.follow("Ideas"))
        let there = EditorModel(repo, id: made.id)!
        XCTAssertEqual(there.backlinks(try repo.snapshot()).map(\.id), [ideas])
    }

    /// The first note stays open underneath, so its editor must not write the old link back.
    @MainActor func testRenamingALinkedNoteUpdatesOpenAndClosedNotes() async throws {
        let target = add("Target", "x"), closed = add("Closed", "[[Target|t]]"), source = add("Source", "go [[Target]]")
        let below = EditorModel(repo, id: source)!, top = EditorModel(repo, id: target)!
        repo.onRename = { old, new in MainActor.assumeIsolated { for e in [below, top] { e.linksRenamed(from: old, to: new) } } }
        top.changeTitle("Destination")
        top.close()
        XCTAssertEqual(below.body.text, "go [[Destination]]")
        below.close()
        try await Task.sleep(for: .milliseconds(600))
        XCTAssertEqual(body(source), "go [[Destination]]")
        XCTAssertEqual(body(closed), "[[Destination|t]]")
    }

    @MainActor func testAPassingClashOfTitlesDoesNotMergeLinks() async throws {
        let a = add("Trip", "x"), link = add("Link", "[[Tr]]")
        let editor = EditorModel(repo, id: add("Tr", "y"))!
        editor.changeTitle("Trip")
        editor.setVisible(false)
        XCTAssertEqual(body(link), "[[Tr]]")
        editor.changeTitle("Trips")
        editor.close()
        XCTAssertEqual(body(link), "[[Trips]]")
        XCTAssertNotNil(repo.note(a))
    }

    @MainActor func testLineBreaksMakeChecklistItems() async throws {
        let id = repo.create(title: "Shop", isChecklist: true)!
        let editor = EditorModel(repo, id: id, isNew: true)!
        let first = editor.items[0].id
        editor.changeItem(first, FieldText("Milk\r\nEggs"))
        XCTAssertEqual(editor.items.map(\.value.text), ["Milk", "Eggs"])
        XCTAssertEqual(editor.focusRequest, .item(editor.items[1].id))
        editor.checkItem(first, true)
        editor.focused(.item(editor.items[1].id))
        editor.flush()
        XCTAssertEqual(body(id), "[x] Milk\n[ ] Eggs")
        editor.toggleChecklist()
        XCTAssertEqual(editor.body.text, "Milk\nEggs")
    }

    @MainActor func testBlankNotesAreDiscardedOnClose() async throws {
        let id = repo.create()!
        EditorModel(repo, id: id, isNew: true)!.close()
        XCTAssertNil(repo.note(id))
    }

    @MainActor func testSavesAfterAPauseAndIsBusyUntilThen() async throws {
        let id = add("N", "x")
        let editor = EditorModel(repo, id: id)!
        XCTAssertFalse(repo.isBusy(id))
        editor.changeTitle("N2")
        XCTAssertTrue(repo.isBusy(id))
        try await Task.sleep(for: .milliseconds(800))
        XCTAssertEqual(repo.note(id)?.note.title, "N2")
        XCTAssertFalse(repo.isBusy(id))
        // Nothing unsaved, so a change from elsewhere shows up.
        repo.saveText(id, NoteText(title: "N3", body: "y", isChecklist: false))
        editor.reload()
        XCTAssertEqual(editor.title, "N3")
    }

    @MainActor func testSearchAndSections() async throws {
        let id = add("One", "red [[Apples|fruit]]")
        repo.addLabel("Food", to: id)
        let note = repo.note(id)!
        for query in ["", "FRUIT", "apples one", "food"] { XCTAssertTrue(note.matches(query), query) }
        XCTAssertFalse(note.matches("one pears"))
        XCTAssertTrue(note.isIn(.notes) && note.isIn(.labelled(note.labels[0].id)))
        XCTAssertFalse(note.isIn(.trash) || note.isIn(.archive) || note.isIn(.reminders))
    }
}
