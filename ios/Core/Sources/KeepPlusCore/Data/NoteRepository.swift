import Foundation

public struct NoteText: Equatable, Sendable {
    public var title: String
    public var body: String
    public var isChecklist: Bool
}

/// Everything the screens show, read at one moment.
public struct Snapshot: Sendable {
    /// Every note, trashed ones included. Latest changes first.
    public var notes: [FullNote] = []
    public var labels: [Label] = []
    public var folders: [Folder] = []
    /// Title key to note id, for every title a link can point at.
    public var titles: [String: Int64] = [:]

    public init() {}
}

/// All reads and writes of notes go through here, one at a time. Calls return once the change is saved.
public final class NoteRepository: @unchecked Sendable {
    public static let trashDays = 7
    private static let day: Int64 = 24 * 60 * 60 * 1000

    public let files: AttachmentStore
    private let db: Database
    private let lock = NSRecursiveLock()
    private let now: () -> Int64
    private var busy = Set<Int64>()

    // Set these before use. They may be called on any thread.

    /// Something in the database, or an attachment file, changed.
    public var onChange: () -> Void = {}
    /// Links to a title were updated, so open editors should update text they are holding.
    public var onRename: (_ old: String, _ new: String) -> Void = { _, _ in }
    /// Something other than its editor changed this note's text, such as a sync.
    public var onExternalEdit: (Int64) -> Void = { _ in }
    /// A change could not be saved, for example because the storage is full.
    public var onFailure: (Error) -> Void = { _ in }

    /// `directory` holds the database and the attachments.
    public init(directory: URL, now: @escaping () -> Int64 = { Date.nowMillis }) throws {
        files = try AttachmentStore(directory.appendingPathComponent("attachments"))
        db = try Database(path: directory.appendingPathComponent("keepplus.db").path)
        self.now = now
    }

    func locked<T>(_ body: (NoteDao) throws -> T) throws -> T {
        lock.lock()
        let before = db.totalChanges
        let result = Result { try db.transaction { try body(NoteDao(db: db)) } }
        let changed = db.totalChanges != before
        lock.unlock()
        if changed { onChange() }
        return try result.get()
    }

    @discardableResult
    private func write<T>(_ body: (NoteDao) throws -> T) -> T? {
        do { return try locked(body) } catch { onFailure(error); return nil }
    }

    public func snapshot() throws -> Snapshot {
        try locked { dao in
            var all = Snapshot()
            all.notes = try dao.fullNotes()
            all.labels = try dao.labels()
            all.folders = try dao.folders()
            all.titles = Self.index(all.notes.map(\.note))
            return all
        }
    }

    /// When titles repeat, the oldest note wins so a link's destination stays put.
    static func index(_ notes: [Note]) -> [String: Int64] {
        var index: [String: Int64] = [:]
        for note in notes where note.trashedAt == nil {
            let key = WikiLinks.key(note.title)
            if !key.isEmpty { index[key] = min(index[key] ?? .max, note.id) }
        }
        return index
    }

    public func cleanUp() {
        write { dao in
            try dao.deleteTrashed(before: now() - Int64(Self.trashDays) * Self.day)
            // Blank notes are left behind only if the app was closed while one was open.
            try dao.delete(dao.fullNotes().filter { $0.isBlank && $0.note.updatedAt < now() - Self.day }.map(\.id))
            let used = Set(try dao.allAttachments().map(\.file))
            for name in try FileManager.default.contentsOfDirectory(atPath: files.dir.path) where !used.contains(name) {
                let modified = try? FileManager.default.attributesOfItem(atPath: files.url(name).path)[.modificationDate] as? Date
                if let modified, modified.millis < now() - Self.day { try? FileManager.default.removeItem(at: files.url(name)) }
            }
        }
    }

    // Notes

    public func note(_ id: Int64) -> FullNote? { write { try $0.fullNote(id: id) } ?? nil }
    public func note(uid: String) -> FullNote? { write { try $0.fullNote(uid: uid) } ?? nil }

    public func create(title: String = "", isChecklist: Bool = false, label: Int64? = nil) -> Int64? {
        write { try insert($0, title, isChecklist, label) }
    }

    /// The note a link points to, created if there is none yet.
    public func openOrCreate(_ target: String) -> (id: Int64, created: Bool)? {
        write { dao in
            if let id = Self.index(try dao.allNotes())[WikiLinks.key(target)] { return (id, false) }
            return (try insert(dao, target, false, nil), true)
        }
    }

    private func insert(_ dao: NoteDao, _ title: String, _ isChecklist: Bool, _ label: Int64?) throws -> Int64 {
        let id = try dao.insert(Note(title: title, isChecklist: isChecklist, createdAt: now(), updatedAt: now()))
        if let label { try dao.attach(label: label, to: id) }
        return id
    }

    /// False if the text could not be saved.
    @discardableResult
    public func saveText(_ id: Int64, _ text: NoteText) -> Bool {
        write { dao in
            guard var note = try dao.note(id), NoteText(title: note.title, body: note.body, isChecklist: note.isChecklist) != text else { return }
            note.title = text.title
            note.body = text.body
            note.isChecklist = text.isChecklist
            note.updatedAt = now()
            try dao.update(note)
        } != nil
    }

    /// Updates links everywhere after note `id` changed title.
    public func renameLinks(_ id: Int64, from old: String, to new: String) {
        let renamed = write { dao in
            let all = try dao.allNotes()
            // If another note still has the old title, those links go on working and now mean that note.
            if all.contains(where: { $0.id != id && $0.trashedAt == nil && WikiLinks.key($0.title) == WikiLinks.key(old) }) { return false }
            for var note in all {
                let body = WikiLinks.rename(note.body, from: old, to: new)
                if body != note.body { note.body = body; try dao.update(note) }
            }
            return true
        }
        if renamed == true { onRename(old, new) }
    }

    public func setColor(_ ids: Set<Int64>, _ color: NoteColor) { write { try $0.change(ids) { $0.color = color } } }

    public func setPinned(_ ids: Set<Int64>, _ pinned: Bool) {
        write { try $0.change(ids) { $0.pinned = pinned; if pinned { $0.archived = false } } }
    }

    public func setArchived(_ ids: Set<Int64>, _ archived: Bool) { write { try $0.change(ids) { $0.archived = archived } } }
    public func trash(_ ids: Set<Int64>) { write { try $0.change(ids) { $0.trashedAt = now() } } }
    public func restore(_ ids: Set<Int64>) { write { try $0.change(ids) { $0.trashedAt = nil } } }
    public func deleteForever(_ ids: Set<Int64>) { write { try $0.delete(ids) } }

    public func discardIfBlank(_ id: Int64) {
        write { if try $0.fullNote(id: id)?.isBlank == true { try $0.delete([id]) } }
    }

    // Reminders

    public func setReminder(_ id: Int64, at: Int64?, repeating: Repeat) {
        write { try $0.change([id]) { $0.reminderAt = at; $0.reminderRepeat = repeating; $0.reminderNotified = nil } }
    }

    /// Marks reminders that have come due as dealt with, moving repeating ones on to their next time.
    /// Returns the notes as they were, for those that were due, and every note still waiting.
    public func advanceReminders(zone: TimeZone = .current) -> (due: [FullNote], waiting: [FullNote])? {
        write { dao in
            let time = now()
            func waiting() throws -> [FullNote] {
                try dao.fullNotes().filter { $0.note.trashedAt == nil && $0.note.reminderAt != nil && $0.note.reminderAt != $0.note.reminderNotified }
            }
            let due = try waiting().filter { $0.note.reminderAt! <= time }
            for item in due {
                let next = ReminderTimes.next(after: time, from: item.note.reminderAt!, repeating: item.note.reminderRepeat, zone: zone)
                try dao.change([item.id]) { if let next { $0.reminderAt = next } else { $0.reminderNotified = $0.reminderAt } }
            }
            return (due, try waiting())
        }
    }

    // Attachments

    /// Copies a file in as a new attachment. False if it could not be read.
    public func attach(_ noteId: Int64, _ kind: MediaKind, copying source: URL) -> Bool {
        attach(noteId, kind, source.pathExtension) { try FileManager.default.copyItem(at: source, to: $0) }
    }

    public func attach(_ noteId: Int64, _ kind: MediaKind, _ fileExtension: String, _ data: Data) -> Bool {
        attach(noteId, kind, fileExtension) { try data.write(to: $0) }
    }

    private func attach(_ noteId: Int64, _ kind: MediaKind, _ fileExtension: String, fill: (URL) throws -> Void) -> Bool {
        let file = files.newName(fileExtension)
        do { try files.write(file, fill: fill) } catch { return false }
        return write { dao in
            guard try dao.note(noteId) != nil else { return false }
            try dao.insert(Attachment(noteId: noteId, kind: kind, name: AttachmentStore.remoteName(file), file: file))
            return true
        } ?? false
    }

    /// Saves a drawing, in place of `replacing` if given.
    public func saveDrawing(_ noteId: Int64, _ drawing: Drawing, replacing: Attachment?) {
        let file = files.newName("svg")
        write { dao in
            guard try dao.note(noteId) != nil else { return }
            try files.write(file) { try Data(drawing.toSVG().utf8).write(to: $0) }
            var item = replacing ?? Attachment(noteId: noteId, kind: .drawing, name: "", file: "")
            item.name = AttachmentStore.remoteName(file)
            item.file = file
            if replacing == nil { try dao.insert(item) } else { try dao.update(item) }
        }
    }

    // The file itself goes at the next clean-up, so a sync that is copying it can finish.
    public func removeAttachment(_ id: Int64) { write { try $0.deleteAttachment(id) } }

    // Labels

    /// Creates the label if needed, then puts it on `noteId` when one is given.
    public func addLabel(_ name: String, to noteId: Int64? = nil) {
        guard !name.isBlank else { return }
        write { dao in
            let id = try dao.labelId(named: name.trimmed)
            if let noteId { try dao.attach(label: id, to: noteId) }
        }
    }

    public func setLabel(_ label: Int64, on noteId: Int64, _ on: Bool) {
        write { if on { try $0.attach(label: label, to: noteId) } else { try $0.detach(label: label, from: noteId) } }
    }

    public func renameLabel(_ id: Int64, _ name: String) {
        guard !name.isBlank else { return }
        write { if try $0.label(named: name.trimmed).map({ $0.id == id }) ?? true { try $0.renameLabel(id, name.trimmed) } }
    }

    public func deleteLabel(_ id: Int64) { write { try $0.deleteLabel(id) } }

    // Folders

    /// Adds a folder, or points an existing one somewhere else.
    public func saveFolder(_ folder: Folder) {
        write { dao in
            // What was matched in the old place says nothing about the new one.
            if folder.id != 0 { try dao.deleteStates(folder.id) }
            try dao.put(folder)
        }
    }

    /// The same folder, with a newer way to find it.
    public func refreshLocation(_ folder: Folder) { write { try $0.put(folder) } }

    /// Stops syncing. The notes stay here, and the files stay in the folder.
    public func forgetFolder(_ id: Int64) {
        write { dao in
            try dao.releaseNotes(id)
            try dao.deleteStates(id)
            try dao.deleteFolder(id)
        }
    }

    /// Moves a note into a shared folder, or back to the user's own notes when `folderId` is nil.
    public func setFolder(_ noteId: Int64, _ folderId: Int64?) {
        write { dao in
            try dao.change([noteId]) { $0.folderId = folderId }
            // Files another app named are found only in the old folder, so take them along under our own names.
            for var a in try dao.allAttachments() where a.noteId == noteId && !AttachmentStore.isOurs(a.name) && files.exists(a.file) {
                a.name = AttachmentStore.remoteName(a.file)
                try dao.update(a)
            }
        }
    }

    // Used by sync and import

    /// Notes being typed in right now. Sync leaves these alone.
    public func setBusy(_ id: Int64, _ on: Bool) {
        lock.withLock { if on { _ = busy.insert(id) } else { busy.remove(id) } }
    }
    func isBusy(_ id: Int64) -> Bool { lock.withLock { busy.contains(id) } }

    /// Writes a note that came from a file. When it replaces `existing`, nothing is written and nil
    /// is returned if that note has changed since it was read.
    func storeNote(
        _ md: MarkdownNote, uid: String, existing: FullNote?, folderId: Int64?, shared: Bool, fileTime: Int64
    ) throws -> FullNote? {
        let stored = try locked { dao -> FullNote? in
            if let existing {
                // Typing may also have started since then.
                guard try dao.fullNote(uid: uid) == existing, !busy.contains(existing.id) else { return nil }
            }
            return try dao.fullNote(id: dao.store(
                md, uid: uid, existing: existing, folderId: folderId, shared: shared, fileTime: fileTime, now: now(), files: files
            ))
        }
        if let stored, existing != nil { onExternalEdit(stored.id) }
        return stored
    }

    /// Keeps a second copy of a note under a new title. False if the note has changed since it was read.
    func copyNote(_ source: FullNote, title: String) throws -> Bool {
        try locked { dao in
            guard try dao.fullNote(uid: source.note.uid) == source else { return false }
            var copy = source.note
            copy.uid = newUid()
            copy.title = title
            copy.reminderAt = nil
            let id = try dao.insert(copy)
            for label in source.labels { try dao.attach(label: label.id, to: id) }
            for var a in source.attachments {
                let file = files.newName(a.file.fileExtension)
                if files.exists(a.file) {
                    try files.write(file) { try FileManager.default.copyItem(at: files.url(a.file), to: $0) }
                    a.name = AttachmentStore.remoteName(file)
                }
                a.noteId = id
                a.file = file
                try dao.insert(a)
            }
            return true
        }
    }

    /// Attachment files arrived, so screens showing a missing one should look again.
    func filesChanged() { onChange() }
}
