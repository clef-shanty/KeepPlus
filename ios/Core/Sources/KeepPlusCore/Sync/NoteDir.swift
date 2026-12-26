import Foundation

struct RemoteFile {
    let name: String
    let size: Int64
    let modified: Int64
    let url: URL
}

/// A folder of notes with an attachments folder inside it. It may belong to another app, such as iCloud Drive,
/// so everything goes through file coordination, which also downloads files that are not on the device yet.
public final class NoteDir {
    private let root: URL
    private let release: () -> Void

    /// `release` runs when the folder is no longer needed.
    public init(_ root: URL, release: @escaping () -> Void = {}) {
        self.root = root
        self.release = release
    }

    deinit { release() }

    private var attachmentsDir: URL { root.appendingPathComponent(AttachmentStore.folder, isDirectory: true) }

    /// The files directly in the folder, or directly in its attachments folder.
    func list(attachments: Bool = false) throws -> [RemoteFile] {
        let dir = attachments ? attachmentsDir : root
        if attachments, !FileManager.default.fileExists(atPath: dir.path) { return [] }
        return try coordinate(reading: dir) { dir in
            guard let names = try? FileManager.default.contentsOfDirectory(atPath: dir.path) else {
                throw Problem("The folder can't be read. Choose it again if this goes on.")
            }
            return try names.compactMap { name in
                // iCloud may show a file that is not downloaded yet as ".name.icloud".
                if name.hasPrefix("."), name.hasSuffix(".icloud"), name.count > 8 {
                    let real = String(name.dropFirst().dropLast(7))
                    return RemoteFile(name: real, size: -1, modified: -1, url: dir.appendingPathComponent(real))
                }
                return try describe(dir.appendingPathComponent(name))
            }
        }
    }

    /// Nil for folders, and for files that have just gone.
    private func describe(_ url: URL) throws -> RemoteFile? {
        guard FileManager.default.fileExists(atPath: url.path) else { return nil }
        let info = try FileManager.default.attributesOfItem(atPath: url.path)
        guard info[.type] as? FileAttributeType == .typeRegular else { return nil }
        return RemoteFile(
            name: url.lastPathComponent, size: (info[.size] as? NSNumber)?.int64Value ?? 0,
            modified: (info[.modificationDate] as? Date)?.millis ?? 0, url: url
        )
    }

    /// Nil if the file is longer than `limit`.
    func read(_ file: RemoteFile, limit: Int) throws -> Data? {
        try coordinate(reading: file.url) { url in
            let handle = try FileHandle(forReadingFrom: url)
            defer { try? handle.close() }
            let data = try handle.read(upToCount: limit + 1) ?? Data()
            return data.count > limit ? nil : data
        }
    }

    func copy(_ file: RemoteFile, to target: URL) throws {
        try coordinate(reading: file.url) { try FileManager.default.copyItem(at: $0, to: target) }
    }

    func write(_ name: String, _ data: Data) throws -> RemoteFile {
        try write(to: root.appendingPathComponent(name)) { try data.write(to: $0, options: .atomic) }
    }

    func add(attachment name: String, copying source: URL) throws -> RemoteFile {
        try FileManager.default.createDirectory(at: attachmentsDir, withIntermediateDirectories: true)
        return try write(to: attachmentsDir.appendingPathComponent(name)) { url in
            try? FileManager.default.removeItem(at: url)
            try FileManager.default.copyItem(at: source, to: url)
        }
    }

    private func write(to url: URL, _ body: (URL) throws -> Void) throws -> RemoteFile {
        try coordinate(writing: url, deleting: false) { url in
            try body(url)
            guard let written = try describe(url) else { throw Problem("Can't read back \(url.lastPathComponent)") }
            return written
        }
    }

    func delete(_ file: RemoteFile) throws {
        try coordinate(writing: file.url, deleting: true) { url in
            if FileManager.default.fileExists(atPath: url.path) { try FileManager.default.removeItem(at: url) }
        }
    }

    // File coordination does not exist on Linux, where only the tests run.

    private func coordinate<T>(reading url: URL, _ body: (URL) throws -> T) throws -> T {
        #if canImport(Darwin)
        return try coordinate(body) { NSFileCoordinator().coordinate(readingItemAt: url, options: [], error: $0, byAccessor: $1) }
        #else
        return try body(url)
        #endif
    }

    private func coordinate<T>(writing url: URL, deleting: Bool, _ body: (URL) throws -> T) throws -> T {
        #if canImport(Darwin)
        return try coordinate(body) {
            NSFileCoordinator().coordinate(writingItemAt: url, options: deleting ? .forDeleting : .forReplacing, error: $0, byAccessor: $1)
        }
        #else
        return try body(url)
        #endif
    }

    #if canImport(Darwin)
    private func coordinate<T>(_ body: (URL) throws -> T, _ start: (NSErrorPointer, (URL) -> Void) -> Void) throws -> T {
        var result: Result<T, Error>?
        var failure: NSError?
        start(&failure) { url in result = Result { try body(url) } }
        if let result { return try result.get() }
        throw failure ?? Problem("The folder can't be reached")
    }
    #endif
}
