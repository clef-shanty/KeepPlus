import XCTest
@testable import KeepPlusCore

/// Two devices, A and B, each with its own database, syncing through real files.
final class SyncTests: XCTestCase {
    private var temp: URL!
    private var clock: Int64 = 1_750_000_000_000

    override func setUpWithError() throws {
        temp = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: temp, withIntermediateDirectories: true)
    }

    override func tearDown() { try? FileManager.default.removeItem(at: temp) }

    private final class Device {
        let test: SyncTests
        let repo: NoteRepository
        let engine: SyncEngine

        init(_ test: SyncTests, _ name: String) throws {
            self.test = test
            repo = try NoteRepository(directory: test.folder("device-\(name)"), now: { test.clock })
            repo.onFailure = { XCTFail("\($0)") }
            engine = SyncEngine(repo, now: { test.clock }) { NoteDir(URL(fileURLWithPath: $0.location)) }
        }

        func connect(_ dir: URL, shared: Bool = false) { repo.saveFolder(Folder(name: dir.lastPathComponent, location: dir.path, shared: shared)) }
        func folder(_ dir: URL) throws -> Folder { try engine.folders().first { $0.location == dir.path }! }
        func sync() throws { for f in try engine.folders() { try engine.sync(f) } }
        var notes: [FullNote] { try! repo.snapshot().notes }
        var live: [FullNote] { notes.filter { $0.note.trashedAt == nil } }
        func find(_ title: String) -> FullNote? { notes.first { $0.note.title == title } }
        func bodies() -> Set<String> { Set(live.map(\.note.body)) }

        @discardableResult
        func add(_ title: String, _ body: String, list: Bool = false) -> Int64 {
            let id = repo.create(title: title, isChecklist: list)!
            edit(id, title, body, list: list)
            return id
        }
        func edit(_ id: Int64, _ title: String, _ body: String, list: Bool = false) {
            test.clock += 5_000
            repo.saveText(id, NoteText(title: title, body: body, isChecklist: list))
        }
        func bytes(_ title: String) -> [UInt8]? {
            find(title)?.attachments.first.flatMap { try? Data(contentsOf: repo.files.url($0.file)) }.map { [UInt8]($0) }
        }
    }

    fileprivate func folder(_ name: String) throws -> URL {
        let url = temp.appendingPathComponent(name)
        try FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
        return url
    }

    private var main: URL { get throws { try folder("main") } }
    private func names(_ dir: URL) throws -> [String] { try FileManager.default.contentsOfDirectory(atPath: dir.path).sorted() }
    private func files(_ dir: URL? = nil) throws -> [String] { try names(dir ?? main).filter { $0.hasSuffix(".md") } }
    private func text(_ name: String, in dir: URL? = nil) throws -> String { try String(contentsOf: (dir ?? main).appendingPathComponent(name), encoding: .utf8) }

    private func touch(_ url: URL, _ text: String) throws {
        clock += 5_000
        try text.write(to: url, atomically: false, encoding: .utf8)
        try FileManager.default.setAttributes([.modificationDate: Date(millis: clock)], ofItemAtPath: url.path)
    }

    private func dates(_ dir: URL) throws -> [String: Date] {
        var out: [String: Date] = [:]
        for case let path as String in FileManager.default.enumerator(atPath: dir.path)! {
            out[path] = try FileManager.default.attributesOfItem(atPath: dir.appendingPathComponent(path).path)[.modificationDate] as? Date
        }
        return out
    }

    /// A and B already sharing the main folder.
    private func pair() throws -> (Device, Device) {
        let a = try Device(self, "a"), b = try Device(self, "b")
        try a.connect(main)
        try b.connect(main)
        return (a, b)
    }

    private func settle(_ devices: Device...) throws { for _ in 0..<3 { for d in devices { try d.sync() } } }

    func testNotesTravelWithEverythingOnThem() throws {
        let (a, b) = try pair()
        let id = a.add("Trip", "[ ] Pack\n[x] Book [[Hotel]]", list: true)
        a.repo.addLabel("Travel", to: id)
        a.repo.setPinned([id], true)
        a.repo.setReminder(id, at: clock + 1_000_000, repeating: .weekly)
        XCTAssertTrue(a.repo.attach(id, .image, "jpg", Data([1, 2, 3])))
        try a.sync(); try b.sync()
        let there = b.find("Trip")!, here = a.find("Trip")!
        XCTAssertEqual(here.note.body, there.note.body)
        XCTAssertEqual(here.note.uid, there.note.uid)
        XCTAssertEqual(there.labels.map(\.name), ["Travel"])
        XCTAssertTrue(there.note.pinned && there.note.isChecklist)
        XCTAssertEqual(here.note.reminderAt! / 1000, there.note.reminderAt! / 1000)
        XCTAssertEqual(there.note.reminderRepeat, .weekly)
        XCTAssertEqual(b.bytes("Trip"), [1, 2, 3])
        XCTAssertTrue(try text("Trip.md").contains("- [x] Book [[Hotel]]"))
    }

    func testNothingIsRewrittenWhenNothingChanged() throws {
        let (a, b) = try pair()
        a.add("One", "x"); a.add("One", "same title"); a.add("What: now?", "y"); a.add("", "no title")
        try settle(a, b)
        XCTAssertEqual(b.live.count, 4)
        XCTAssertEqual(Set(b.live.map(\.note.title)), ["One", "What: now?", ""])
        let before = try dates(main)
        try settle(a, b)
        XCTAssertEqual(before, try dates(main))
    }

    func testEditsRenamesAndLinkUpdatesFollow() throws {
        let (a, b) = try pair()
        let id = a.add("Old", "x")
        a.add("Other", "see [[Old]]")
        try settle(a, b)
        a.edit(id, "New", "x2")
        a.repo.renameLinks(id, from: "Old", to: "New")
        try a.sync(); try b.sync()
        XCTAssertEqual(try files(), ["New.md", "Other.md"])
        XCTAssertEqual(b.find("New")!.note.body, "x2")
        XCTAssertEqual(b.find("Other")!.note.body, "see [[New]]")
        XCTAssertEqual(b.notes.count, 2)
        // A title freed by the rename can be used again.
        a.add("Old", "fresh")
        try settle(a, b)
        XCTAssertEqual(b.find("Old")!.note.body, "fresh")
        XCTAssertEqual(b.find("New")!.note.body, "x2")
        // Only the case differs: the note is renamed, its file is not.
        a.edit(id, "NEW", "x2")
        try settle(a, b)
        XCTAssertEqual(b.find("NEW")!.note.body, "x2")
        XCTAssertEqual(try files(), ["New.md", "Old.md", "Other.md"])
    }

    func testEditsOnBothSidesKeepBothTexts() throws {
        for aFirst in [true, false] {
            try? FileManager.default.removeItem(at: main)
            for d in ["a", "b"] { try? FileManager.default.removeItem(at: folder("device-\(d)")) }
            let (a, b) = try pair()
            let id = a.add("Plan", "base")
            try settle(a, b)
            a.edit(id, "Plan", "from a")
            b.edit(b.find("Plan")!.id, "Plan", "from b, later")
            if aFirst { try settle(a, b) } else { try settle(b, a) }
            for d in [a, b] { XCTAssertEqual(d.bodies(), ["from a", "from b, later"]) }
            XCTAssertEqual(a.find("Plan")!.note.body, b.find("Plan")!.note.body)
            try settle(a, b)
            XCTAssertEqual(a.notes.count, 2)
        }
    }

    func testDeletingMovesToTrashElsewhereButAnEditWins() throws {
        let (a, b) = try pair()
        let gone = a.add("Gone", "x"), kept = a.add("Kept", "x")
        try settle(a, b)
        a.repo.deleteForever([gone, kept])
        b.edit(b.find("Kept")!.id, "Kept", "edited")
        try b.sync(); try a.sync(); try b.sync()
        XCTAssertNotNil(b.find("Gone")!.note.trashedAt)
        XCTAssertEqual(a.find("Kept")!.note.body, "edited")
        XCTAssertNil(a.find("Gone"))
        try settle(a, b)
        XCTAssertEqual(try files(), ["Kept.md"])
        // Restoring brings the note back everywhere.
        b.repo.restore([b.find("Gone")!.id])
        try settle(b, a)
        XCTAssertNil(a.find("Gone")!.note.trashedAt)
    }

    func testTrashAndRestoreSync() throws {
        let (a, b) = try pair()
        let id = a.add("T", "x")
        try settle(a, b)
        a.repo.trash([id]); try settle(a, b)
        XCTAssertNotNil(b.find("T")!.note.trashedAt)
        a.repo.restore([id]); try settle(a, b)
        XCTAssertNil(b.find("T")!.note.trashedAt)
    }

    func testAnEmptiedFolderDeletesNothing() throws {
        let (a, _) = try pair()
        a.add("Safe", "x"); try a.sync()
        try FileManager.default.removeItem(at: main)
        XCTAssertThrowsError(try a.sync())
        XCTAssertNil(a.find("Safe")!.note.trashedAt)
        // Choosing the folder again writes everything back.
        a.repo.saveFolder(try a.folder(main))
        try a.sync()
        XCTAssertEqual(try files(), ["Safe.md"])
        // So does a folder that has gone altogether.
        try FileManager.default.removeItem(atPath: a.folder(main).location)
        XCTAssertThrowsError(try a.engine.sync(a.engine.folders()[0]))
    }

    func testAdoptsAnExistingVaultWithoutTouchingIt() throws {
        let vault = "---\naliases: [x]\n---\nHello [[There]]\n"
        let hi = try main.appendingPathComponent("Hi.md")
        try touch(hi, vault)
        let (a, b) = try pair()
        try settle(a, b)
        XCTAssertEqual(try text("Hi.md"), vault)
        XCTAssertEqual(b.find("Hi")!.note.body, "Hello [[There]]")
        a.edit(a.find("Hi")!.id, "Hi", "Changed")
        try settle(a, b)
        XCTAssertEqual(b.notes.map(\.note.body), ["Changed"])
        XCTAssertTrue(try text("Hi.md").contains("aliases: [x]"))
        try touch(hi, text("Hi.md").replacingOccurrences(of: "Changed", with: "By Obsidian"))
        try settle(a, b)
        XCTAssertEqual(a.notes.map(\.note.body), ["By Obsidian"])
    }

    func testACopyOfAFileBecomesItsOwnNote() throws {
        let (a, b) = try pair()
        a.add("Doc", "one"); try settle(a, b)
        try touch(main.appendingPathComponent("Doc.sync-conflict-1.md"), text("Doc.md").replacingOccurrences(of: "one", with: "two"))
        try settle(a, b)
        for d in [a, b] {
            XCTAssertEqual(d.bodies(), ["one", "two"])
            XCTAssertEqual(d.find("Doc")!.note.body, "one")
        }
    }

    func testANoteBeingTypedIsLeftAlone() throws {
        let (a, b) = try pair()
        let id = a.add("N", "x"); try settle(a, b)
        b.edit(b.find("N")!.id, "N", "from b"); try b.sync()
        a.repo.setBusy(id, true)
        try a.sync()
        XCTAssertEqual(a.find("N")!.note.body, "x")
        a.repo.setBusy(id, false)
        try a.sync()
        XCTAssertEqual(a.find("N")!.note.body, "from b")
    }

    func testEditingADrawingReplacesItsFile() throws {
        let (a, b) = try pair()
        let id = a.add("D", "")
        func drawing(_ x: Int) -> Drawing { Drawing(width: 10, height: 10, strokes: [PenStroke(color: 0, width: 1, points: [PenPoint(x, 0)])]) }
        a.repo.saveDrawing(id, drawing(1), replacing: nil); try settle(a, b)
        a.repo.saveDrawing(id, drawing(2), replacing: a.find("D")!.attachments[0]); try settle(a, b)
        XCTAssertEqual(Drawing.parse(String(decoding: b.bytes("D")!, as: UTF8.self)), drawing(2))
        XCTAssertEqual(try names(main.appendingPathComponent("attachments")).count, 1)
    }

    /// A and B are one person's devices. C is someone else, with only the shared folder.
    func testSharingOneNoteLeavesTheRestPrivate() throws {
        let family = try folder("family")
        let (a, b) = try pair()
        let c = try Device(self, "c")
        for d in [a, b, c] { d.connect(family, shared: true) }
        let id = a.add("Groceries", "milk")
        a.add("Diary", "secret")
        a.repo.setPinned([id], true)
        XCTAssertTrue(a.repo.attach(id, .audio, "m4a", Data([9])))
        try settle(a, b, c)
        XCTAssertEqual(c.notes.count, 0)

        a.repo.setFolder(id, try a.folder(family).id)
        try settle(a, b, c)
        XCTAssertEqual(try files(), ["Diary.md"])
        XCTAssertEqual(try files(family), ["Groceries.md"])
        XCTAssertEqual(c.notes.map(\.note.body), ["milk"])
        XCTAssertFalse(c.find("Groceries")!.note.pinned)
        XCTAssertEqual(c.bytes("Groceries"), [9])
        XCTAssertEqual(b.find("Groceries")!.note.folderId, try b.folder(family).id)
        XCTAssertEqual(b.live.count, 2)

        c.edit(c.find("Groceries")!.id, "Groceries", "milk, eggs")
        try settle(c, a, b)
        XCTAssertEqual(b.find("Groceries")!.note.body, "milk, eggs")
        XCTAssertTrue(a.find("Groceries")!.note.pinned)

        // Taking it back: it goes to C's trash and leaves nothing in the shared folder.
        a.repo.setFolder(id, nil)
        let stale = try text("Groceries.md", in: family)
        try settle(a, b, c)
        XCTAssertEqual(try files(family), [])
        XCTAssertEqual(try names(family.appendingPathComponent("attachments")), [])
        XCTAssertNotNil(c.find("Groceries")!.note.trashedAt)
        XCTAssertNil(b.find("Groceries")!.note.folderId)
        XCTAssertNil(b.find("Groceries")!.note.trashedAt)

        // An old copy reappearing in the shared folder must not pull private edits back in.
        a.edit(id, "Groceries", "private now")
        try settle(a, b)
        try touch(family.appendingPathComponent("Groceries.md"), stale)
        try settle(a, b, a)
        XCTAssertEqual(a.find("Groceries")!.note.body, "private now")
        XCTAssertNil(a.find("Groceries")!.note.folderId)
        for file in try files(family) { XCTAssertFalse(try text(file, in: family).contains("private now")) }
    }

    func testBackupRestoresAndNeverOverwrites() throws {
        let a = try Device(self, "a"), b = try Device(self, "b")
        let id = a.add("Trip", "go [[Home]]")
        a.repo.addLabel("L", to: id)
        XCTAssertTrue(a.repo.attach(id, .image, "png", Data([7])))
        a.repo.trash([a.add("Bin", "x")])
        let zip = temp.appendingPathComponent("backup.zip")
        XCTAssertEqual(try Backup(a.repo).export(to: zip), 1)

        XCTAssertEqual(try Backup(b.repo).import([zip]).added, 1)
        XCTAssertEqual(b.notes.map(\.note.body), ["go [[Home]]"])
        XCTAssertEqual(b.notes[0].labels.map(\.name), ["L"])
        XCTAssertEqual(b.bytes("Trip"), [7])
        XCTAssertEqual(try Backup(b.repo).import([zip]), .init(added: 0, alreadyHere: 1, failed: 0))
        b.edit(b.notes[0].id, "Trip", "changed since")
        XCTAssertEqual(try Backup(b.repo).import([zip]).added, 1)
        XCTAssertEqual(b.find("Trip")!.note.body, "changed since")
        XCTAssertEqual(b.find("Trip (imported)")!.note.body, "go [[Home]]")

        let loose = temp.appendingPathComponent("Loose.md"), bad = temp.appendingPathComponent("x.zip")
        try touch(loose, "- [ ] a\n")
        try touch(bad, "not a zip")
        XCTAssertEqual(try Backup(b.repo).import([loose, bad]), .init(added: 1, alreadyHere: 0, failed: 1))
        XCTAssertTrue(b.find("Loose")!.note.isChecklist)
    }

    /// Made with Python's zipfile: compressed, with folders and a picture under its Obsidian name.
    func testImportsACompressedVault() throws {
        let zip = temp.appendingPathComponent("vault.zip")
        let source = try XCTUnwrap(Bundle.module.url(forResource: "vault", withExtension: "zip"))
        try FileManager.default.copyItem(at: source, to: zip)
        let a = try Device(self, "a")
        XCTAssertEqual(try Backup(a.repo).import([zip]), .init(added: 2, alreadyHere: 0, failed: 0))
        XCTAssertEqual(a.find("Café")!.note.body, String(repeating: "See [[Trip]]. ", count: 5000) + "end")
        XCTAssertEqual(a.bytes("Trip"), Array(repeating: 5, count: 200_000))
        XCTAssertTrue(AttachmentStore.isOurs(a.find("Trip")!.attachments[0].name))

        // Damage anywhere must be reported, never crash.
        let good = [UInt8](try Data(contentsOf: zip))
        for at in stride(from: 0, to: good.count, by: max(1, good.count / 150)) {
            var bytes = good
            bytes[at] ^= 0xFF
            try Data(bytes).write(to: zip)
            _ = try Backup(a.repo).import([zip])
            try Data(good.prefix(at)).write(to: zip)
            _ = try Backup(a.repo).import([zip])
        }
    }

    func testRemindersMoveOnOnce() throws {
        let a = try Device(self, "a")
        let once = a.add("Once", "x"), daily = a.add("Daily", "x")
        a.repo.setReminder(once, at: clock - 1000, repeating: .none)
        a.repo.setReminder(daily, at: clock - 1000, repeating: .daily)
        let zone = TimeZone(identifier: "UTC")!
        let first = try XCTUnwrap(a.repo.advanceReminders(zone: zone))
        XCTAssertEqual(Set(first.due.map(\.id)), [once, daily])
        XCTAssertEqual(first.waiting.map(\.id), [daily])
        XCTAssertEqual(first.waiting[0].note.reminderAt, clock - 1000 + 86_400_000)
        XCTAssertEqual(a.repo.advanceReminders(zone: zone)?.due.count, 0)
    }

    func testCleanUpEmptiesOldTrash() throws {
        let a = try Device(self, "a")
        let old = a.add("Old", "x")
        a.repo.trash([old])
        clock += 8 * 86_400_000
        a.repo.trash([a.add("Recent", "x")])
        a.repo.cleanUp()
        XCTAssertEqual(a.notes.map(\.note.title), ["Recent"])
    }
}
