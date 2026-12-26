import Foundation

/// Backups are a ZIP of the same Markdown files that sync writes. Import takes those or any others.
/// These can take a while, so keep them off the main thread.
public struct Backup: Sendable {
    public struct ImportResult: Equatable, Sendable {
        public var added = 0
        public var alreadyHere = 0
        public var failed = 0
    }

    private let repository: NoteRepository
    private var files: AttachmentStore { repository.files }

    public init(_ repository: NoteRepository) { self.repository = repository }

    /// Writes every note outside the trash and returns how many there were.
    public func export(to url: URL) throws -> Int {
        let notes = try repository.locked { try $0.fullNotes() }.filter { $0.note.trashedAt == nil && !$0.isBlank }
        let zip = try ZipWriter(url)
        var names = Set<String>()
        for note in notes {
            let stem = MarkdownNote.uniqueStem(MarkdownNote.stem(for: note.note.title)) { names.insert($0.lowercased()).inserted }
            try zip.add("\(stem).md", Data(note.toMarkdown(shared: false).render(stem: stem).utf8), modified: note.note.updatedAt)
        }
        for a in notes.flatMap(\.attachments).unique({ $0.name.lowercased() }) where files.exists(a.file) {
            try zip.add(a.name, Data(contentsOf: files.url(a.file), options: .mappedIfSafe), modified: Date.nowMillis)
        }
        try zip.finish()
        return notes.count
    }

    private struct Source { let stem: String, text: String, time: Int64 }

    /// ZIP files are looked into; the rest should be Markdown.
    public func `import`(_ urls: [URL]) throws -> ImportResult {
        let temp = FileManager.default.temporaryDirectory.appendingPathComponent("import-\(newUid())")
        try FileManager.default.createDirectory(at: temp, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: temp) }

        var result = ImportResult()
        var sources: [Source] = []
        // Kept under numbers, never under the names in the ZIP, which could point anywhere.
        var media: [String: URL] = [:]
        var count = 0

        func take(_ path: String, _ time: Int64, read: (Int) throws -> Data?, extract: (URL) throws -> Void) {
            let name = path.replacingOccurrences(of: "\\", with: "/").lastPathPart
            if name.isEmpty || name.hasPrefix(".") || path.contains("__MACOSX/") { return }
            do {
                if ["md", "markdown"].contains(name.fileExtension.lowercased()) {
                    guard let data = try read(SyncEngine.maxNoteBytes) else { result.failed += 1; return }
                    sources.append(Source(stem: String(name.dropLast(name.fileExtension.count + 1)), text: String(decoding: data, as: UTF8.self), time: time))
                } else if MediaKind(path: name) != nil {
                    count += 1
                    let file = temp.appendingPathComponent("\(count)")
                    try extract(file)
                    media[name.lowercased()] = file
                }
            } catch {
                result.failed += 1
            }
        }

        for url in urls {
            if url.pathExtension.lowercased() == "zip" {
                guard let zip = try? ZipReader(url) else { result.failed += 1; continue }
                for entry in zip.entries where !entry.name.hasSuffix("/") {
                    take(entry.name, entry.modified ?? Date.nowMillis, read: { try zip.read(entry, limit: $0) }, extract: { try zip.extract(entry, to: $0) })
                }
            } else {
                take(url.lastPathComponent, Date.nowMillis, read: { limit in
                    let data = try Data(contentsOf: url, options: .mappedIfSafe)
                    return data.count > limit ? nil : data
                }, extract: { try FileManager.default.copyItem(at: url, to: $0) })
            }
        }

        let here = try repository.locked { try $0.fullNotes() }
        var uids = Set(here.map(\.note.uid))
        var prints = Set(here.filter { $0.note.trashedAt == nil }.map { $0.toMarkdown(shared: false).fingerprint() })
        for source in sources {
            var md = MarkdownNote.parse(source.text, stem: source.stem)
            let print = md.fingerprint()
            if prints.contains(print) { result.alreadyHere += 1; continue }

            // Attachments with another app's names get ours, so that they can be synced.
            var found: [String: URL] = [:]
            md.attachments = md.attachments.map { path in
                guard let file = media[path.lastPathPart.lowercased()] else { return path }
                let name = AttachmentStore.isOurs(path) ? path : AttachmentStore.remoteName(files.newName(path.fileExtension))
                found[name] = file
                return name
            }
            let original = md.uid
            let uid = original.flatMap { uids.contains($0) ? nil : $0 } ?? newUid()
            // Never overwrite: a note that has changed since the backup gets the old version beside it.
            if original != nil, uid != original { md.title = "\(md.title.isBlank ? "Untitled" : md.title) (imported)" }
            md.trashedAt = nil
            guard let stored = try repository.storeNote(md, uid: uid, existing: nil, folderId: nil, shared: false, fileTime: source.time) else { continue }
            for a in stored.attachments {
                if let file = found[a.name] { try files.write(a.file) { try FileManager.default.copyItem(at: file, to: $0) } }
            }
            uids.insert(uid)
            prints.insert(print)
            result.added += 1
        }
        repository.filesChanged()
        return result
    }
}
