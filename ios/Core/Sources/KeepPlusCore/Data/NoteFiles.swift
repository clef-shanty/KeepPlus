import Foundation

/// Attachment files on this device. A file never changes once written; an edit makes a new one.
public final class AttachmentStore: Sendable {
    static let folder = "attachments"
    let dir: URL

    init(_ dir: URL) throws {
        self.dir = dir
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
    }

    public func url(_ file: String) -> URL { dir.appendingPathComponent(file) }
    public func exists(_ file: String) -> Bool { FileManager.default.fileExists(atPath: url(file).path) }

    func newName(_ fileExtension: String) -> String {
        let clean = fileExtension.lowercased().unicodeScalars.filter { ("a"..."z").contains($0) || ("0"..."9").contains($0) }
        return "kp-\(newUid())." + String(String.UnicodeScalarView(clean.prefix(5)))
    }

    /// Copies in full or not at all: `fill` writes to a temporary place first.
    func write(_ file: String, fill: (URL) throws -> Void) throws {
        let part = url(file + ".part")
        defer { try? FileManager.default.removeItem(at: part) }
        try fill(part)
        try FileManager.default.moveItem(at: part, to: url(file))
    }

    static func remoteName(_ file: String) -> String { "\(folder)/\(file)" }

    private static let ours = Pattern("attachments/kp-[0-9a-f]{32}\\.[a-z0-9]{1,5}")
    /// Whether KeepPlus made the file and so may delete it from a synced folder.
    static func isOurs(_ remoteName: String) -> Bool { ours.matchesAll(of: remoteName) }
}

extension FullNote {
    /// In a shared folder, pins, archiving and reminders stay private to each person.
    func toMarkdown(shared: Bool) -> MarkdownNote {
        var md = MarkdownNote(uid: note.uid, title: note.title, body: note.body)
        md.isChecklist = note.isChecklist
        md.labels = labels.map(\.name)
        md.color = note.color == .standard ? nil : note.color.rawValue.lowercased()
        md.pinned = note.pinned && !shared
        md.archived = note.archived && !shared
        md.trashedAt = note.trashedAt
        md.reminderAt = shared ? nil : note.reminderAt
        md.repeating = shared || note.reminderAt == nil || note.reminderRepeat == .none ? nil : note.reminderRepeat.rawValue.lowercased()
        md.createdAt = note.createdAt
        md.updatedAt = note.updatedAt
        md.attachments = attachments.map(\.name)
        md.extraMeta = note.extraMeta
        return md
    }
}

extension NoteDao {
    /// Writes `md` over `existing`, or as a new note, and returns the note's id.
    func store(
        _ md: MarkdownNote, uid: String, existing: FullNote?, folderId: Int64?, shared: Bool, fileTime: Int64, now: Int64, files: AttachmentStore
    ) throws -> Int64 {
        let old = existing?.note
        let updated = md.updatedAt ?? fileTime
        var note = old ?? Note(createdAt: updated, updatedAt: updated)
        note.uid = uid
        note.title = md.title.lines.joined(separator: " ")
        note.body = md.body
        note.isChecklist = md.isChecklist
        note.color = NoteColor.allCases.first { $0.rawValue.lowercased() == md.color?.lowercased() } ?? .standard
        note.trashedAt = md.trashedAt
        note.createdAt = md.createdAt ?? note.createdAt
        // Other editors do not update the date in the front matter, so fall back to the file's own.
        if let old, old.title != md.title || old.body != md.body, updated <= old.updatedAt { note.updatedAt = max(fileTime, old.updatedAt) }
        else { note.updatedAt = updated }
        if !shared {
            note.pinned = md.pinned
            note.archived = md.archived
            note.reminderAt = md.reminderAt
            note.reminderRepeat = Repeat.allCases.first { $0.rawValue.lowercased() == md.repeating?.lowercased() } ?? .none
            // A reminder that passed well before this note arrived is history, not something to announce.
            if let at = md.reminderAt, at != old?.reminderAt, at < now - 60 * 60 * 1000 { note.reminderNotified = at }
        }
        note.folderId = folderId
        note.extraMeta = md.extraMeta

        let id: Int64
        if old == nil { id = try insert(note) } else { try update(note); id = note.id }

        try detachAll(id)
        for name in md.labels { try attach(label: labelId(named: name), to: id) }

        let current = existing?.attachments ?? []
        for a in current where !md.attachments.contains(a.name) { try deleteAttachment(a.id) }
        for name in md.attachments.unique() where !current.contains(where: { $0.name == name }) {
            guard let kind = MediaKind(path: name) else { continue }
            try insert(Attachment(noteId: id, kind: kind, name: name, file: files.newName(name.fileExtension)))
        }
        return id
    }
}
