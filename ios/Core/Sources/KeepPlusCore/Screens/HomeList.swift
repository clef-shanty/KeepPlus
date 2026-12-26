import Foundation

/// What the home screen can show.
public enum Section: Hashable, Sendable {
    case notes, reminders, archive, trash
    case shared(Int64)
    case labelled(Int64)
}

extension FullNote {
    public func isIn(_ section: Section) -> Bool {
        if isBlank || (note.trashedAt != nil) != (section == .trash) { return false }
        switch section {
        case .trash: return true
        case .archive: return note.archived
        case .notes: return !note.archived
        case .reminders: return note.reminderAt != nil
        case .shared(let folder): return note.folderId == folder
        case .labelled(let label): return labels.contains { $0.id == label }
        }
    }

    /// Every word has to be somewhere in the note.
    public func matches(_ query: String) -> Bool {
        let words = query.split(whereSeparator: \.isWhitespace)
        if words.isEmpty { return true }
        let text = ([note.title, WikiLinks.render(note.plainText).text, note.plainText] + labels.map(\.name)).joined(separator: "\n")
        return words.allSatisfy { text.range(of: $0, options: .caseInsensitive) != nil }
    }
}
