import Foundation

// Raw values are what the database holds. In Markdown files they are written in lower case.
public enum NoteColor: String, CaseIterable, Sendable {
    case standard = "Default", coral = "Coral", peach = "Peach", sand = "Sand", mint = "Mint", sage = "Sage", fog = "Fog"
    case storm = "Storm", dusk = "Dusk", blossom = "Blossom", clay = "Clay", chalk = "Chalk"
}

public enum Repeat: String, CaseIterable, Sendable {
    case none = "None", daily = "Daily", weekly = "Weekly", monthly = "Monthly", yearly = "Yearly"
}

public enum MediaKind: String, Sendable {
    case image = "Image", drawing = "Drawing", audio = "Audio"

    /// Judged by extension. Nil for files a note can't show.
    public init?(path: String) {
        switch path.fileExtension.lowercased() {
        case "jpg", "jpeg", "png", "webp", "gif", "heic", "heif", "bmp": self = .image
        case "svg": self = .drawing
        case "m4a", "mp3", "ogg", "wav", "aac", "3gp", "flac", "opus": self = .audio
        default: return nil
        }
    }
}

func newUid() -> String { UUID().uuidString.replacingOccurrences(of: "-", with: "").lowercased() }

public struct Note: Equatable, Identifiable, Sendable {
    public var id: Int64 = 0
    public var title = ""
    public var body = ""
    public var isChecklist = false
    public var color = NoteColor.standard
    public var pinned = false
    public var archived = false
    public var trashedAt: Int64?
    public var createdAt: Int64
    public var updatedAt: Int64
    /// The same on every device, unlike `id`.
    public var uid = newUid()
    public var reminderAt: Int64?
    public var reminderRepeat = Repeat.none
    /// The `reminderAt` this device has already dealt with. Never synced.
    public var reminderNotified: Int64?
    /// The shared folder this note lives in, or nil for the user's own notes.
    public var folderId: Int64?
    /// Front matter written by other apps, kept word for word.
    public var extraMeta = ""

    /// The body without checkbox markers.
    public var plainText: String { isChecklist ? Checklist.toText(Checklist.decode(body)) : body }
}

public struct Attachment: Equatable, Identifiable, Sendable {
    public var id: Int64 = 0
    public var noteId: Int64
    public var kind: MediaKind
    /// The path written in the Markdown file.
    public var name: String
    /// The file in this app's attachment store. It may not have arrived from the folder yet.
    public var file: String
}

/// A folder kept in step with notes: the user's own (at most one) or one shared with others.
public struct Folder: Equatable, Identifiable, Sendable {
    public var id: Int64
    public var name: String
    /// How to find the folder again: a bookmark in the app, a plain path in tests.
    public var location: String
    public var shared: Bool

    public init(id: Int64 = 0, name: String = "", location: String = "", shared: Bool) {
        self.id = id; self.name = name; self.location = location; self.shared = shared
    }
}

public struct Label: Equatable, Identifiable, Sendable {
    public var id: Int64
    public var name: String
}

/// What a note and its file looked like when they last matched.
struct SyncState: Equatable {
    var folderId: Int64
    var path: String
    var uid: String
    var fileHash: String
    var fileModified: Int64
    var fileSize: Int64
    var noteHash: String
    /// The file does not carry `uid` itself, so only its path identifies it.
    var foreign: Bool
    /// The file was deleted elsewhere and the note was put in the trash because of it.
    var missing = false
}

public struct FullNote: Equatable, Identifiable, Sendable {
    public var note: Note
    public var labels: [Label]
    /// In the order they were added.
    public var attachments: [Attachment]

    public var id: Int64 { note.id }
    public var isBlank: Bool { note.title.isBlank && note.plainText.isBlank && attachments.isEmpty }
}

/// Something that went wrong in a way worth telling the user about, in words they can use.
public struct Problem: LocalizedError, Equatable {
    public let text: String
    public init(_ text: String) { self.text = text }
    public var errorDescription: String? { text }
}
