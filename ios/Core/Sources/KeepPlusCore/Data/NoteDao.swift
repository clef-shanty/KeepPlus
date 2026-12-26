import Foundation

/// The queries. Only reachable through `NoteRepository.locked`.
struct NoteDao {
    let db: Database

    // Notes

    private static let columns = "id, title, body, isChecklist, color, pinned, archived, trashedAt, createdAt, updatedAt, uid, "
        + "reminderAt, reminderRepeat, reminderNotified, folderId, extraMeta"

    private static func note(_ r: Database.Row) -> Note {
        Note(
            id: r.int(0), title: r.text(1), body: r.text(2), isChecklist: r.bool(3), color: NoteColor(rawValue: r.text(4)) ?? .standard,
            pinned: r.bool(5), archived: r.bool(6), trashedAt: r.optional(7), createdAt: r.int(8), updatedAt: r.int(9), uid: r.text(10),
            reminderAt: r.optional(11), reminderRepeat: Repeat(rawValue: r.text(12)) ?? .none, reminderNotified: r.optional(13),
            folderId: r.optional(14), extraMeta: r.text(15)
        )
    }

    /// Latest changes first.
    func allNotes() throws -> [Note] {
        try db.query("SELECT \(Self.columns) FROM notes ORDER BY updatedAt DESC, id DESC", [], Self.note)
    }

    func note(_ id: Int64) throws -> Note? { try db.query("SELECT \(Self.columns) FROM notes WHERE id = ?", [id], Self.note).first }

    func fullNotes() throws -> [FullNote] {
        let labels = Dictionary(uniqueKeysWithValues: try self.labels().map { ($0.id, $0) })
        let links = try db.query("SELECT noteId, labelId FROM note_labels ORDER BY labelId") { ($0.int(0), $0.int(1)) }
        let byNote = Dictionary(grouping: links) { $0.0 }.mapValues { $0.compactMap { labels[$0.1] } }
        let attachments = Dictionary(grouping: try allAttachments()) { $0.noteId }
        return try allNotes().map { FullNote(note: $0, labels: byNote[$0.id] ?? [], attachments: attachments[$0.id] ?? []) }
    }

    private func full(_ note: Note) throws -> FullNote {
        FullNote(
            note: note,
            labels: try db.query("SELECT id, name FROM labels JOIN note_labels ON labelId = id WHERE noteId = ? ORDER BY id", [note.id], Self.label),
            attachments: try db.query("SELECT id, noteId, kind, name, file FROM attachments WHERE noteId = ? ORDER BY id", [note.id], Self.attachment)
        )
    }

    func fullNote(id: Int64) throws -> FullNote? { try note(id).map(full) }

    func fullNote(uid: String) throws -> FullNote? {
        try db.query("SELECT \(Self.columns) FROM notes WHERE uid = ?", [uid], Self.note).first.map(full)
    }

    func insert(_ n: Note) throws -> Int64 {
        try db.insert(
            "INSERT INTO notes (\(Self.columns)) VALUES (NULL, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            n.title, n.body, n.isChecklist, n.color.rawValue, n.pinned, n.archived, n.trashedAt, n.createdAt, n.updatedAt, n.uid,
            n.reminderAt, n.reminderRepeat.rawValue, n.reminderNotified, n.folderId, n.extraMeta
        )
    }

    func update(_ n: Note) throws {
        try db.run(
            """
            UPDATE notes SET title = ?, body = ?, isChecklist = ?, color = ?, pinned = ?, archived = ?, trashedAt = ?, createdAt = ?,
            updatedAt = ?, uid = ?, reminderAt = ?, reminderRepeat = ?, reminderNotified = ?, folderId = ?, extraMeta = ? WHERE id = ?
            """,
            n.title, n.body, n.isChecklist, n.color.rawValue, n.pinned, n.archived, n.trashedAt, n.createdAt, n.updatedAt, n.uid,
            n.reminderAt, n.reminderRepeat.rawValue, n.reminderNotified, n.folderId, n.extraMeta, n.id
        )
    }

    /// Loads, changes and saves each note that still exists.
    func change(_ ids: some Sequence<Int64>, _ change: (inout Note) -> Void) throws {
        for id in ids {
            guard let old = try note(id) else { continue }
            var new = old
            change(&new)
            if new != old { try update(new) }
        }
    }

    func delete(_ ids: some Sequence<Int64>) throws { for id in ids { try db.run("DELETE FROM notes WHERE id = ?", id) } }
    func deleteTrashed(before: Int64) throws { try db.run("DELETE FROM notes WHERE trashedAt < ?", before) }

    // Labels

    private static func label(_ r: Database.Row) -> Label { Label(id: r.int(0), name: r.text(1)) }
    func labels() throws -> [Label] { try db.query("SELECT id, name FROM labels ORDER BY name COLLATE NOCASE", [], Self.label) }
    func label(named name: String) throws -> Label? {
        try db.query("SELECT id, name FROM labels WHERE name = ? COLLATE NOCASE LIMIT 1", [name], Self.label).first
    }
    func labelId(named name: String) throws -> Int64 {
        try label(named: name)?.id ?? db.insert("INSERT INTO labels (name) VALUES (?)", name)
    }
    func renameLabel(_ id: Int64, _ name: String) throws { try db.run("UPDATE labels SET name = ? WHERE id = ?", name, id) }
    func deleteLabel(_ id: Int64) throws { try db.run("DELETE FROM labels WHERE id = ?", id) }
    func attach(label: Int64, to note: Int64) throws { try db.run("INSERT OR IGNORE INTO note_labels (noteId, labelId) VALUES (?, ?)", note, label) }
    func detach(label: Int64, from note: Int64) throws { try db.run("DELETE FROM note_labels WHERE noteId = ? AND labelId = ?", note, label) }
    func detachAll(_ note: Int64) throws { try db.run("DELETE FROM note_labels WHERE noteId = ?", note) }

    // Attachments

    private static func attachment(_ r: Database.Row) -> Attachment {
        Attachment(id: r.int(0), noteId: r.int(1), kind: MediaKind(rawValue: r.text(2)) ?? .image, name: r.text(3), file: r.text(4))
    }
    func allAttachments() throws -> [Attachment] {
        try db.query("SELECT id, noteId, kind, name, file FROM attachments ORDER BY id", [], Self.attachment)
    }
    func insert(_ a: Attachment) throws {
        try db.run("INSERT INTO attachments (noteId, kind, name, file) VALUES (?, ?, ?, ?)", a.noteId, a.kind.rawValue, a.name, a.file)
    }
    func update(_ a: Attachment) throws { try db.run("UPDATE attachments SET name = ?, file = ? WHERE id = ?", a.name, a.file, a.id) }
    func deleteAttachment(_ id: Int64) throws { try db.run("DELETE FROM attachments WHERE id = ?", id) }

    // Folders

    func folders() throws -> [Folder] {
        try db.query("SELECT id, name, location, shared FROM folders ORDER BY shared, name COLLATE NOCASE, id") {
            Folder(id: $0.int(0), name: $0.text(1), location: $0.text(2), shared: $0.bool(3))
        }
    }
    func put(_ f: Folder) throws {
        if f.id == 0 { try db.run("INSERT INTO folders (name, location, shared) VALUES (?, ?, ?)", f.name, f.location, f.shared) }
        else { try db.run("UPDATE folders SET name = ?, location = ?, shared = ? WHERE id = ?", f.name, f.location, f.shared, f.id) }
    }
    func deleteFolder(_ id: Int64) throws { try db.run("DELETE FROM folders WHERE id = ?", id) }
    func releaseNotes(_ folder: Int64) throws { try db.run("UPDATE notes SET folderId = NULL WHERE folderId = ?", folder) }

    // What sync remembers

    func syncStates() throws -> [SyncState] {
        try db.query("SELECT folderId, path, uid, fileHash, fileModified, fileSize, noteHash, \"foreign\", missing FROM sync_state ORDER BY rowid") {
            SyncState(
                folderId: $0.int(0), path: $0.text(1), uid: $0.text(2), fileHash: $0.text(3), fileModified: $0.int(4),
                fileSize: $0.int(5), noteHash: $0.text(6), foreign: $0.bool(7), missing: $0.bool(8)
            )
        }
    }
    func put(_ s: SyncState) throws {
        try db.run(
            "INSERT OR REPLACE INTO sync_state (folderId, path, uid, fileHash, fileModified, fileSize, noteHash, \"foreign\", missing) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
            s.folderId, s.path, s.uid, s.fileHash, s.fileModified, s.fileSize, s.noteHash, s.foreign, s.missing
        )
    }
    func deleteState(_ folder: Int64, _ path: String) throws { try db.run("DELETE FROM sync_state WHERE folderId = ? AND path = ?", folder, path) }
    func deleteStates(_ folder: Int64) throws { try db.run("DELETE FROM sync_state WHERE folderId = ?", folder) }
}
