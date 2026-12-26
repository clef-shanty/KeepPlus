import Foundation

/// Keeps notes and the Markdown files in a folder in step.
///
/// Each note's last matching state is remembered, so a change on either side can be told apart from
/// a change on both. The rules never drop text: an edit beats a deletion, a deletion elsewhere only
/// moves the note to the trash, and when both sides changed, the older text is kept as a copy.
///
/// The Android app syncs through the same folders, so its `SyncEngine.kt` has to follow the same rules.
public final class SyncEngine: @unchecked Sendable {
    static let marker = "keepplus-folder.json"
    fileprivate static let markerText = "{\"app\": \"KeepPlus\", \"note\": \"Keep this file. It tells KeepPlus the folder is really there.\"}\n"
    static let maxNoteBytes = 1_000_000

    fileprivate let repository: NoteRepository
    private let openDir: (Folder) throws -> NoteDir
    fileprivate let now: () -> Int64

    public init(_ repository: NoteRepository, now: @escaping () -> Int64 = { Date.nowMillis }, openDir: @escaping (Folder) throws -> NoteDir) {
        self.repository = repository
        self.openDir = openDir
        self.now = now
    }

    /// Takes as long as it takes. Never call it on the main thread, and only one at a time.
    public func sync(_ folder: Folder) throws { try SyncPass(self, folder, openDir(folder)).run() }

    public func folders() throws -> [Folder] {
        // Shared folders first: a note moved between folders is then written before it is removed.
        try repository.locked { try $0.folders() }.sorted { $0.shared && !$1.shared }
    }
}

private struct Remote {
    let file: RemoteFile
    let state: SyncState?
    let hash: String
    /// Nil when the file has not changed and so was not read.
    let note: MarkdownNote?
}

private final class SyncPass {
    private let engine: SyncEngine
    private let folder: Folder
    private let dir: NoteDir
    private var repository: NoteRepository { engine.repository }
    private var files: AttachmentStore { engine.repository.files }

    /// By path.
    private var states: [String: SyncState] = [:]
    private var otherStates: [SyncState] = []
    /// By uid.
    private var notes: [String: FullNote] = [:]
    /// File names in use, in lower case.
    private var names = Set<String>()
    /// Notes that already have their file in this pass.
    private var claimed = Set<String>()
    private var personalId: Int64?
    private var unreadable = 0
    private var firstPass = false
    private var attachmentListing: [String: RemoteFile]?

    init(_ engine: SyncEngine, _ folder: Folder, _ dir: NoteDir) {
        self.engine = engine; self.folder = folder; self.dir = dir
    }

    func run() throws {
        let listing = try dir.list()
        try repository.locked { dao in
            let all = try dao.syncStates()
            states = Dictionary(all.filter { $0.folderId == folder.id }.map { ($0.path, $0) }) { $1 }
            firstPass = states.isEmpty
            otherStates = all.filter { $0.folderId != folder.id }
            notes = Dictionary(uniqueKeysWithValues: try dao.fullNotes().map { ($0.note.uid, $0) })
            personalId = try dao.folders().first { !$0.shared }?.id
        }
        if !listing.contains(where: { $0.name == SyncEngine.marker }) {
            // An unmounted or emptied folder must not look like every note being deleted.
            if !states.isEmpty { throw Problem("The notes in this folder are gone. Choose the folder again.") }
            _ = try dir.write(SyncEngine.marker, Data(SyncEngine.markerText.utf8))
        }
        names = Set(listing.map { $0.name.lowercased() })

        let notesHere = listing.filter { $0.name.lowercased().hasSuffix(".md") && !$0.name.hasPrefix(".") }.sorted { $0.name < $1.name }
        let present = Set(notesHere.map(\.name))
        let remotes = notesHere.compactMap(read)
        // A file that was already matched to a note keeps it if a copy of the file turns up.
        func isMatched(_ r: Remote) -> Bool { r.state != nil && (r.note == nil || r.note!.uid == r.state!.uid) }
        for remote in remotes.filter(isMatched) + remotes.filter({ !isMatched($0) }) { try handle(remote) }

        for state in states.values.sorted(by: { $0.path < $1.path }) where !present.contains(state.path) && !claimed.contains(state.uid) {
            try fileGone(state)
        }

        let tracked = Set(states.values.map(\.uid))
        for note in notes.values.sorted(by: { $0.id < $1.id }) where isHere(note) && !tracked.contains(note.note.uid) && !note.isBlank {
            try push(note, nil, nil)
        }

        try fetchAttachments(listing)
        if unreadable > 0 { throw Problem(unreadable == 1 ? "1 file couldn't be read" : "\(unreadable) files couldn't be read") }
    }

    private func isHere(_ note: FullNote) -> Bool { (note.note.folderId ?? personalId) == folder.id }
    private func fingerprint(_ note: FullNote) -> String { note.toMarkdown(shared: folder.shared).fingerprint() }
    private static func stem(_ name: String) -> String { String(name.dropLast(3)) }

    // Reading files

    private func read(_ file: RemoteFile) -> Remote? {
        let state = states[file.name]
        if let state, !state.missing, state.fileModified == file.modified, state.fileSize == file.size {
            return Remote(file: file, state: state, hash: state.fileHash, note: nil)
        }
        do { return try load(file, state) } catch { unreadable += 1; return nil }
    }

    private func load(_ file: RemoteFile, _ state: SyncState?) throws -> Remote {
        guard file.size <= SyncEngine.maxNoteBytes, let data = try dir.read(file, limit: SyncEngine.maxNoteBytes) else {
            throw Problem("\(file.name) is too large")
        }
        let note = MarkdownNote.parse(String(decoding: data, as: UTF8.self), stem: Self.stem(file.name))
        return Remote(file: file, state: state, hash: sha256(data), note: note)
    }

    private func content(_ remote: Remote) throws -> MarkdownNote { try remote.note ?? load(remote.file, remote.state).note! }

    // Deciding

    /// Works out which note a file belongs to, then brings the two together.
    private func handle(_ remote: Remote) throws {
        var foreign = false
        var uid: String
        if let note = remote.note {
            if let own = note.uid {
                if let state = remote.state, state.foreign, own != state.uid {
                    if notes[own] == nil, !claimed.contains(own) {
                        // Another device gave this file its id first, so use that one here too.
                        try changeUid(state, own)
                        uid = own
                    } else {
                        uid = state.uid
                        foreign = true
                    }
                } else {
                    uid = own
                }
            } else {
                uid = remote.state?.uid ?? newUid()
                foreign = true
            }
        } else {
            uid = remote.state!.uid
            foreign = remote.state!.foreign
        }
        if claimed.contains(uid) { uid = newUid(); foreign = true }
        claimed.insert(uid)

        let base = states.values.first { $0.uid == uid }
        let changed = base == nil || remote.hash != base!.fileHash
        guard let local = notes[uid] else {
            if changed { try pull(remote, uid, foreign, nil, base) } else { try removeFile(remote, base) }
            return
        }
        if isHere(local) {
            let localChanged = base == nil || fingerprint(local) != base!.noteHash
            try reconcile(remote, foreign, local, base, localChanged: localChanged, remoteChanged: changed)
        } else if let base {
            // Moved to another folder on this device. Someone else's newer edit is kept as its own note.
            if changed { try pull(remote, claimNew(), true, nil, base) } else { try removeFile(remote, base) }
        } else {
            try arrivedFromElsewhere(remote, local)
        }
    }

    private func claimNew() -> String {
        let uid = newUid()
        claimed.insert(uid)
        return uid
    }

    /// A file here belongs to a note this device keeps somewhere else. Follow it only when it is
    /// clear that the note was moved. An old copy turning up in a shared folder must neither
    /// replace private text nor cause it to be shared.
    private func arrivedFromElsewhere(_ remote: Remote, _ local: FullNote) throws {
        let follow: Bool
        if let elsewhere = otherStates.first(where: { $0.uid == local.note.uid }) {
            // Still in its other folder. If it is on its way here, that folder will notice first.
            if !elsewhere.missing { return }
            follow = local.toMarkdown(shared: local.note.folderId != nil).fingerprint() == elsewhere.noteHash
        } else {
            // Reconnecting a folder that was disconnected before.
            follow = try firstPass && content(remote).fingerprint() == fingerprint(local)
        }
        if follow { try pull(remote, local.note.uid, false, local, nil) } else { try pull(remote, claimNew(), true, nil, nil) }
    }

    private func changeUid(_ state: SyncState, _ uid: String) throws {
        if var note = notes.removeValue(forKey: state.uid) {
            try repository.locked { try $0.change([note.id]) { $0.uid = uid } }
            note.note.uid = uid
            notes[uid] = note
        }
        var state = state
        state.uid = uid
        state.foreign = false
        try save(state, nil)
    }

    private func reconcile(
        _ remote: Remote, _ foreign: Bool, _ local: FullNote, _ base: SyncState?, localChanged: Bool, remoteChanged: Bool
    ) throws {
        if !remoteChanged, let base {
            if localChanged {
                try push(local, base, remote)
            } else if base.path != remote.file.name || base.fileModified != remote.file.modified || base.fileSize != remote.file.size {
                try save(state(remote.file, local.note.uid, remote.hash, base.noteHash, foreign), base)
            }
            return
        }
        var theirs = try content(remote)
        if theirs.fingerprint() == fingerprint(local) {
            try save(state(remote.file, local.note.uid, remote.hash, fingerprint(local), foreign), base)
        } else if repository.isBusy(local.id) {
            // Never change text under the user's fingers. It is sorted out once they stop editing.
        } else if !localChanged {
            try pull(remote, local.note.uid, foreign, local, base)
        } else if theirs.title == local.note.title, theirs.body == local.note.body.trimmingEnd(10) {
            try pull(remote, local.note.uid, foreign, local, base, keep: local.attachments.map(\.name))
        } else if max(theirs.updatedAt ?? 0, remote.file.modified) > local.note.updatedAt {
            // Both or neither, or the copy would be made again at the next pass.
            try repository.locked { _ in
                guard !repository.isBusy(local.id), try repository.copyNote(local, title: conflictTitle(local.note.title)) else { return }
                try pull(remote, local.note.uid, foreign, local, base)
            }
        } else {
            theirs.title = conflictTitle(theirs.title)
            _ = try repository.storeNote(
                theirs, uid: newUid(), existing: nil, folderId: local.note.folderId, shared: folder.shared, fileTime: remote.file.modified
            )
            try push(local, base, remote)
        }
    }

    private func conflictTitle(_ title: String) -> String {
        let format = DateFormatter()
        format.dateFormat = "d MMM HH.mm"
        return "\(title.isBlank ? "Untitled" : title) (conflict \(format.string(from: Date(millis: engine.now()))))"
    }

    // Doing

    /// File to note.
    private func pull(_ remote: Remote, _ uid: String, _ foreign: Bool, _ local: FullNote?, _ base: SyncState?, keep: [String] = []) throws {
        var theirs = try content(remote)
        let added = keep.filter { !theirs.attachments.contains($0) }
        theirs.attachments += added
        guard let stored = try repository.storeNote(
            theirs, uid: uid, existing: local, folderId: folder.shared ? folder.id : nil, shared: folder.shared, fileTime: remote.file.modified
        ) else { return }
        notes[uid] = stored
        // Attachments added here still have to be written out, so leave the note looking changed.
        try save(state(remote.file, uid, remote.hash, added.isEmpty ? fingerprint(stored) : "", foreign), base)
    }

    /// Note to file.
    private func push(_ local: FullNote, _ base: SyncState?, _ remote: Remote?) throws {
        // A title being typed would rename the file at every pass.
        if repository.isBusy(local.id) { return }
        let old = try remote.map { try load($0.file, $0.state) }
        if let old, old.hash != remote!.hash { return } // Changed again just now. The next pass will see it.
        try upload(local)
        let oldName = remote?.file.name
        func isOld(_ name: String) -> Bool { name.lowercased() == oldName?.lowercased() }
        var stem = MarkdownNote.uniqueStem(MarkdownNote.stem(for: local.note.title)) { isOld("\($0).md") || !names.contains("\($0).md".lowercased()) }
        // Where only the case differs the file keeps its name, as some storage can't tell them apart.
        if let oldName, isOld("\(stem).md") { stem = Self.stem(oldName) }
        let md = local.toMarkdown(shared: folder.shared)
        let data = Data(md.render(stem: stem).utf8)
        let written = try dir.write("\(stem).md", data)
        names.insert(written.name.lowercased())
        try save(state(written, local.note.uid, sha256(data), md.fingerprint(), false), base)
        if let old {
            if !isOld(written.name) {
                try dir.delete(old.file)
                names.remove(old.file.name.lowercased())
            }
            try deleteAttachments(old.note!.attachments.filter { !md.attachments.contains($0) })
        }
    }

    private func removeFile(_ remote: Remote, _ base: SyncState?) throws {
        let old = try load(remote.file, remote.state)
        guard old.hash == remote.hash else { return }
        try dir.delete(remote.file)
        names.remove(remote.file.name.lowercased())
        try deleteAttachments(old.note!.attachments)
        if let base { try drop(base) }
    }

    private func fileGone(_ state: SyncState) throws {
        guard let local = notes[state.uid], isHere(local) else { return try drop(state) }
        if fingerprint(local) != state.noteHash { return try push(local, state, nil) }
        if state.missing || repository.isBusy(local.id) { return }
        if local.note.trashedAt != nil {
            repository.deleteForever([local.id])
            return try drop(state)
        }
        var md = local.toMarkdown(shared: folder.shared)
        md.trashedAt = engine.now()
        guard let stored = try repository.storeNote(
            md, uid: state.uid, existing: local, folderId: local.note.folderId, shared: folder.shared, fileTime: state.fileModified
        ) else { return }
        notes[state.uid] = stored
        var gone = state
        gone.missing = true
        gone.fileHash = ""
        gone.noteHash = fingerprint(stored)
        try save(gone, state)
    }

    // Remembering

    private func state(_ file: RemoteFile, _ uid: String, _ fileHash: String, _ noteHash: String, _ foreign: Bool) -> SyncState {
        SyncState(
            folderId: folder.id, path: file.name, uid: uid, fileHash: fileHash, fileModified: file.modified, fileSize: file.size,
            noteHash: noteHash, foreign: foreign
        )
    }

    private func save(_ state: SyncState, _ replacing: SyncState?) throws {
        try repository.locked { dao in
            if let replacing, replacing.path != state.path, states[replacing.path]?.uid == replacing.uid {
                try dao.deleteState(folder.id, replacing.path)
                states[replacing.path] = nil
            }
            try dao.put(state)
            states[state.path] = state
        }
    }

    private func drop(_ state: SyncState) throws {
        try repository.locked { try $0.deleteState(folder.id, state.path) }
        states[state.path] = nil
    }

    // Attachments

    private func remoteAttachments() throws -> [String: RemoteFile] {
        if let attachmentListing { return attachmentListing }
        let found = Dictionary(try dir.list(attachments: true).map { (AttachmentStore.remoteName($0.name), $0) }) { $1 }
        attachmentListing = found
        return found
    }

    private func upload(_ note: FullNote) throws {
        for a in note.attachments where AttachmentStore.isOurs(a.name) && files.exists(a.file) {
            if try remoteAttachments()[a.name] == nil {
                attachmentListing?[a.name] = try dir.add(attachment: a.name.lastPathPart, copying: files.url(a.file))
            }
        }
    }

    private func deleteAttachments(_ paths: [String]) throws {
        let ours = paths.filter(AttachmentStore.isOurs)
        if ours.isEmpty { return }
        let used = Set(try repository.locked { try $0.fullNotes() }.filter(isHere).flatMap(\.attachments).map(\.name))
        for path in ours where !used.contains(path) {
            if let file = try remoteAttachments()[path] {
                try dir.delete(file)
                attachmentListing?[path] = nil
            }
        }
    }

    /// Files can arrive long after the note that uses them, so every pass looks for the ones still missing.
    private func fetchAttachments(_ listing: [RemoteFile]) throws {
        let missing = notes.values.filter(isHere).flatMap(\.attachments).filter { !files.exists($0.file) }
        if missing.isEmpty { return }
        let remote = try remoteAttachments()
        let byName = Dictionary((listing + remote.values).map { ($0.name, $0) }) { $1 }
        for a in missing {
            guard let file = remote[a.name] ?? byName[a.name.lastPathPart] else { continue }
            do {
                try files.write(a.file) { try dir.copy(file, to: $0) }
                repository.filesChanged()
            } catch {
                unreadable += 1
            }
        }
    }
}
